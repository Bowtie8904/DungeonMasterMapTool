package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.log.Log;
import dmmt.online.dice.DiceDesigns;
import dmmt.online.dice.DiceTable;
import dmmt.online.dice.DieDesign;
import dmmt.online.dice.ThrowBook;
import dmmt.online.protocol.ServerMessage;
import io.javalin.http.Context;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * The physical (3D tray) dice: the DM's table switch, which browsers can simulate throws ({@code diceReady}), the throws the
 * host schedules instead of rolling ({@code diceThrow}) and the faces the browsers report when the dice stopped
 * ({@code diceResult}). {@link DiceService} decides per roll whether it is thrown ({@link PhysicalDice}) and resolves it
 * with the faces {@link ThrowBook} settles on.
 *
 * <p>The DM app simulates the dice itself from the relayed throws; only while it cannot (its physics still loading, or
 * failed) does it want a stream ({@link #setDmDiceWanted}): then, while the table has physical dice, one
 * ready page (the streamer) sends the motion of its tray ({@code diceFrames}); the host relays those and every throw to
 * {@link OnlineSessionServer.Host#diceTray}.
 *
 * <p>Locking: {@link #book}, {@link #seq} and changes of {@link #streamer} are guarded by the shared lock, under which every
 * throw is started, settled and resolved. {@link #readySessions} is a concurrent map; {@link #clock}, {@link #streamer},
 * {@link #dmDiceWanted} and {@link #trayRelay} are volatile.
 *
 * <p>The roller is a player, not one connection: a player's detached character sheet has no dice tray, so its rolls are
 * thrown when another page of that player (the map page) simulates the dice, and that page's report counts.
 */
final class DiceThrowService extends SessionService {
    // Concurrent map: the game connections whose browser can simulate throws, to their player id.
    private final Map<String, String> readySessions = new ConcurrentHashMap<>();
    // Concurrent set: the ready connections whose page is hidden (minimized or in a background tab); the browser throttles
    // their timers, so they make a poor streamer.
    private final Set<String> hiddenSessions = ConcurrentHashMap.newKeySet();
    // Guarded by the shared lock.
    private final ThrowBook<Pending> book = new ThrowBook<>();
    // Guarded by the shared lock.
    private long seq;
    // Used under the shared lock.
    private final Random spawnRandom = new Random();
    /** The host clock in milliseconds; tests move it. */
    volatile LongSupplier clock = System::currentTimeMillis;
    /** Whether the DM app shows the physical dice and wants the tray streamed. */
    private volatile boolean dmDiceWanted;
    /** The game connection that streams its tray ({@code diceStream} on), or null. Changed under the shared lock. */
    private volatile String streamer;
    /** Runs the {@code diceTray} calls in order, off the caller's thread (the DM app's own calls run on its UI thread); set while hosting. */
    volatile ExecutorService trayRelay;

    /** Most frames, dice per frame and impacts per frame one {@code diceFrames} message may carry. */
    static final int MAX_STREAM_FRAMES = 15;
    static final int MAX_STREAM_DICE = 64;
    static final int MAX_STREAM_IMPACTS = 64;
    static final int MAX_STREAM_KEY = 80;
    private static final Set<String> IMPACT_KINDS = Set.of("floor", "wall", "die");
    private static final Set<String> FINISHES = Set.of("matte", "gloss", "metal", "glass");

    /** A scheduled throw: its message (no die hidden) and who may see its numbers. */
    record Pending(ServerMessage.DiceThrow message, String rollerId, String toId, boolean secret) {
        /** Some player sees no numbers: a DM secret roll or a whisper (the DM app marks its dice). */
        boolean hiddenForSomePlayer() {
            return secret || toId != null;
        }

        /** Players see no numbers on a DM secret roll or a whisper they are not part of; the DM's own sheet views see all. */
        boolean hiddenFor(OnlineClient client) {
            if (client.dmActorId != null) return false;
            if (secret) return true;
            return toId != null && !client.playerId.equals(rollerId) && !client.playerId.equals(toId);
        }
    }

    DiceThrowService(ServerContext session) {
        super(session);
    }

    /** True while the DM's table switch is on. */
    boolean enabled() {
        Campaign c = campaign();
        return c != null && c.isPhysicalDice();
    }

    /** The DM turned the table's physical dice on or off: saved with the campaign and sent to every player connection. */
    void setEnabled(boolean enabled) throws IOException {
        synchronized (lock) {
            Campaign c = campaign();
            if (c == null || c.isPhysicalDice() == enabled) return;
            c.setPhysicalDice(enabled);
            try {
                store.save(c);
            } catch (IOException e) {
                c.setPhysicalDice(!enabled);
                throw e;
            }
            LOG.info("DM turned physical dice {}", enabled ? "on" : "off");
            channels().broadcast(messageJson(new ServerMessage.DiceTableState(enabled)));
            // Browsers stop simulating when the table is turned off: post the waiting rolls now instead of after the timeout.
            if (!enabled) book.finishAll(clock.getAsLong());
            if (!enabled) relay(messageTree(new ServerMessage.DiceTableState(false)));
            pickStreamer();
        }
    }

    /** The DM app shows the physical dice (true) or stopped (false): a ready page streams its tray while it does. */
    void setDmDiceWanted(boolean wanted) {
        dmDiceWanted = wanted;
        pickStreamer();
    }

    /**
     * Keeps one ready connection streaming while the DM app wants the dice and the table has them, preferring a visible page
     * (a hidden page's throttled timers send the frames late and in bursts): the current one while it stays connected and
     * ready and is visible or no other page is, otherwise another one (told {@code diceStream} on; the one it replaces is
     * told off).
     */
    void pickStreamer() {
        synchronized (lock) {
            String current = streamer;
            boolean streaming = dmDiceWanted && enabled();
            List<String> ready = streaming
                    ? channels().clients.keySet().stream().filter(readySessions::containsKey).toList() : List.of();
            String visible = ready.stream().filter(session -> !hiddenSessions.contains(session)).findFirst().orElse(null);
            String next;
            if (current != null && ready.contains(current) && (visible == null || !hiddenSessions.contains(current))) next = current;
            else next = visible != null ? visible : ready.isEmpty() ? null : ready.get(0);
            if (Objects.equals(current, next)) return;
            streamer = next;
            if (current != null) sendStream(current, false);
            if (next != null) sendStream(next, true);
            OnlineClient picked = next == null ? null : channels().clients.get(next);
            LOG.info("Dice tray streaming for the DM app: {}", picked == null ? "off" : picked.logLabel());
        }
    }

    private void sendStream(String sessionId, boolean on) {
        OnlineClient client = channels().clients.get(sessionId);
        if (client != null) channels().sendTo(client.ctx, messageJson(new ServerMessage.DiceStream(on)));
    }

    /** {@code diceFrames}: the streamer's tray motion, relayed to the DM app as it came; others' and malformed ones are ignored. */
    void onFrames(OnlineClient client, JsonNode msg) {
        if (!client.ctx.sessionId().equals(streamer)) {
            LOG.debug("Ignored dice frames from {}: not the streaming page", client.logLabel());
            return;
        }
        if (!validFrames(msg)) {
            LOG.debug("Ignored malformed dice frames from {}", client.logLabel());
            return;
        }
        relay(msg);
    }

    /** True for a {@code diceFrames} message in the shape the DM app reads, within the limits and with finite numbers only. */
    static boolean validFrames(JsonNode msg) {
        JsonNode frames = msg.path("frames");
        if (!frames.isArray() || frames.isEmpty() || frames.size() > MAX_STREAM_FRAMES) return false;
        for (JsonNode frame : frames) {
            JsonNode dice = frame.path("d"), impacts = frame.path("i");
            if (!frame.path("t").isIntegralNumber() || !dice.isArray() || dice.size() > MAX_STREAM_DICE
                    || !impacts.isArray() || impacts.size() > MAX_STREAM_IMPACTS) return false;
            for (JsonNode die : dice) {
                // Nine entries, or ten with a duality glow code (1 gold, 2 purple, 3 critical).
                if (!die.isArray() || die.size() < 9 || die.size() > 10 || !die.get(0).isTextual()
                        || die.get(0).asText().length() > MAX_STREAM_KEY || !finiteNumbers(die, 1, 9)
                        || die.size() == 10 && !(die.get(9).isInt() && die.get(9).asInt() >= 1 && die.get(9).asInt() <= 3)) return false;
            }
            for (JsonNode impact : impacts) {
                if (!impact.isArray() || impact.size() != 5 || !IMPACT_KINDS.contains(impact.get(0).asText())
                        || !finiteNumbers(impact, 1, 3) || !FINISHES.contains(impact.get(3).asText())
                        || !finiteNumbers(impact, 4, 5)) return false;
            }
        }
        return true;
    }

    private static boolean finiteNumbers(JsonNode array, int from, int to) {
        for (int i = from; i < to; i++) if (!array.get(i).isNumber() || !Double.isFinite(array.get(i).asDouble())) return false;
        return true;
    }

    /** Hands a message to the DM app's {@code diceTray}, in order on the relay thread; dropped once hosting stopped. */
    private void relay(JsonNode message) {
        ExecutorService relay = trayRelay;
        if (relay == null) return;
        try {
            relay.execute(() -> {
                try {
                    host.diceTray(message);
                } catch (RuntimeException e) {
                    LOG.warn("The DM app could not take a {} message", message.path("type").asText(), e);
                }
            });
        } catch (RejectedExecutionException stopped) {
            LOG.debug("Dropped a {} message for the DM app: hosting stopped", message.path("type").asText());
        }
    }

    /**
     * {@code diceReady}: the connection's browser loaded the physics (true) or cannot simulate throws (false); a ready page
     * sends it again when it is hidden or shown ({@code visible}, true when missing).
     */
    void onReady(OnlineClient client, JsonNode msg) {
        String sessionId = client.ctx.sessionId();
        if (msg.path("ready").asBoolean(false)) {
            readySessions.put(sessionId, client.playerId);
            if (msg.path("visible").asBoolean(true)) hiddenSessions.remove(sessionId);
            else hiddenSessions.add(sessionId);
        } else {
            readySessions.remove(sessionId);
            hiddenSessions.remove(sessionId);
        }
        pickStreamer();
    }

    /** {@code diceResult}: a browser's faces of a stopped throw. Invalid or late reports are ignored. */
    void onResult(OnlineClient client, JsonNode msg) {
        String throwId = msg.path("throwId").asText("");
        List<Integer> values = new ArrayList<>();
        for (JsonNode value : msg.path("values")) values.add(value.isInt() ? value.asInt() : null);
        if (throwId.isEmpty() || !msg.path("values").isArray()) {
            LOG.debug("Ignored a malformed dice result from {}", client.logLabel());
            return;
        }
        synchronized (lock) {
            try {
                book.report(throwId, client.playerId, values, clock.getAsLong());
            } catch (IllegalArgumentException e) {
                LOG.info("Ignored a dice result of throw {} from {}: {}", Log.clean(throwId), client.logLabel(), e.getMessage());
            }
        }
    }

    /** Who the DM app's own tray reports as: it settles a DM roll, and counts for a player's throw only once the roller left. */
    static final String DM_APP_REPORTER = "dm-app";

    /** The faces the DM app's own tray read for a stopped throw (as {@link #onResult}); invalid or late ones are ignored. */
    void onDmResult(String throwId, List<Integer> values) {
        if (throwId == null || throwId.isEmpty() || values == null) return;
        synchronized (lock) {
            try {
                book.report(throwId, DM_APP_REPORTER, values, clock.getAsLong());
            } catch (IllegalArgumentException e) {
                LOG.info("Ignored the DM app's dice result of throw {}: {}", Log.clean(throwId), e.getMessage());
            }
        }
    }

    /**
     * A game connection closed: it is no longer ready. When it was its player's last page that simulates the dice, that
     * player's throws fall back to the other clients' reports.
     */
    void disconnected(String sessionId) {
        String playerId = readySessions.remove(sessionId);
        hiddenSessions.remove(sessionId);
        if (sessionId.equals(streamer)) pickStreamer();
        if (playerId == null || playerReady(playerId)) return;
        synchronized (lock) {
            book.disconnected(playerId, clock.getAsLong());
        }
    }

    /** Whether a page of the player simulates the dice. */
    boolean playerReady(String playerId) {
        return readySessions.containsValue(playerId);
    }

    /** Rolls the throws no usable report arrived for in time with the host's dice (runs every second; never throws). */
    void expire() {
        synchronized (lock) {
            try {
                book.expire(clock.getAsLong());
            } catch (RuntimeException e) {
                LOG.warn("Could not expire the dice throws", e);
            }
        }
    }

    /** Sends a (re)connecting connection every throw that is still rolling or stopped moments ago. */
    void sendRecent(OnlineClient client) {
        synchronized (lock) {
            for (Pending pending : book.recent(clock.getAsLong()))
                channels().sendTo(client.ctx, messageJson(pending.message().seenBy(pending.hiddenFor(client))));
        }
    }

    /** The throw plan of a player's roll, or null when it is rolled instantly (table off, roller's browser not ready, other dice). */
    PhysicalDice.Plan playerPlan(OnlineClient client, JsonNode msg) {
        if (!throwsFor(client)) return null;
        return PhysicalDice.playerPlan(msg, config.maxDice());
    }

    /**
     * True when the player's rolls are thrown: the table has physical dice and a page of theirs simulates them. A DM's
     * sheet view (its page in the DM app cannot simulate) is also thrown while the DM app's own tray runs.
     */
    boolean throwsFor(OnlineClient client) {
        return enabled() && (playerReady(client.playerId) || client.dmActorId != null && host.dmDiceReady());
    }

    /**
     * Whose report settles a throw of {@code playerId}'s sheet: that player's while a page of theirs simulates, else (a DM's
     * sheet view thrown by the DM app's tray) the first report of anyone.
     */
    private String settlingRoller(String playerId) {
        return playerReady(playerId) ? playerId : null;
    }

    /**
     * True when something reports the faces of a DM throw: a ready player page, or the DM app's own tray
     * ({@link OnlineSessionServer.Host#dmDiceReady}). A DM throw settles with the first report of either.
     */
    boolean dmThrowsSimulated() {
        return channels().clients.keySet().stream().anyMatch(readySessions::containsKey) || host.dmDiceReady();
    }

    /** The throw plan of a DM roll, or null when it is rolled instantly (table off, nothing simulates the dice, other dice). */
    PhysicalDice.Plan dmPlan(String expression) {
        if (!enabled() || !dmThrowsSimulated()) return null;
        return PhysicalDice.dmPlan(expression, config.maxDice());
    }

    /**
     * A player's throw, settled by the roller's own report. Players throw from their seat by their place in the roster with
     * their own designs; a DM's sheet view throws from the DM's seat with the DM's dice.
     */
    void startPlayerThrow(String throwId, PhysicalDice.Plan plan, OnlineClient client, String toId,
                          Consumer<List<Integer>> completion) {
        startPlayerThrow(throwId, plan, client, toId, Map.of(), completion);
    }

    /**
     * A player's throw ({@link #startPlayerThrow(String, PhysicalDice.Plan, OnlineClient, String, Consumer)}) whose dice at
     * the indices of {@code helpers} are Help an Ally dice, thrown in the design of the player owning that helper character
     * (the roller's design when a DM or nobody owns it).
     */
    void startPlayerThrow(String throwId, PhysicalDice.Plan plan, OnlineClient client, String toId, Map<Integer, String> helpers,
                          Consumer<List<Integer>> completion) {
        DiceDesigns designs = DiceDesigns.DM_DESIGNS;
        DiceTable.Seat seat = DiceTable.Seat.TOP;
        if (client.dmActorId == null) {
            int index = Math.max(0, rosterOrder().indexOf(client.playerId));
            Campaign.Player player = campaign().player(client.playerId);
            designs = DiceDesigns.orDefault(player == null ? null : player.getDiceDesigns());
            seat = DiceTable.playerSeat(index);
        }
        start(throwId, plan, client.playerId, chat().chatName(client.playerId, client.playerName), settlingRoller(client.playerId),
                designs, helperDesigns(helpers), seat, toId, false, completion);
    }

    /** The designs of Help an Ally dice by die index: each helper's owner's other-die design, when a player owns the helper. */
    private Map<Integer, DieDesign> helperDesigns(Map<Integer, String> helpers) {
        Map<Integer, DieDesign> designs = new java.util.HashMap<>();
        helpers.forEach((index, actorId) -> {
            Campaign.Actor helper = campaign().actor(actorId);
            Campaign.Player owner = helper == null || helper.getOwnerId() == null ? null : campaign().player(helper.getOwnerId());
            if (owner != null) designs.put(index, DiceDesigns.orDefault(owner.getDiceDesigns()).other());
        });
        return designs;
    }

    /** A DM roll's throw: any browser's first report settles it. */
    void startDmThrow(String throwId, PhysicalDice.Plan plan, String toId, boolean secret, Consumer<List<Integer>> completion) {
        start(throwId, plan, "dm", "DM", null, DiceDesigns.DM_DESIGNS, Map.of(), DiceTable.Seat.TOP, toId, secret, completion);
    }

    /**
     * Throws dice for any roll that is not a roll request: {@code faces} gets one face per entry of {@code sides}, in order.
     * The dice are thrown on the tray when the table has physical dice, every die is a tray die (at most
     * {@link DiceTable#MAX_THROW_DICE}) and a page of the roller simulates (for the DM, {@code rollerPlayerId} null, any page
     * or the DM app's own tray; for a DM's sheet view, {@code dmSeat}, also the DM app's tray, whose report then counts);
     * then {@code faces} runs once the roller's dice stopped (under the lock, in its own sheet operation), with the host's
     * dice after the timeout. Otherwise the host rolls at once and {@code faces} runs before this returns.
     *
     * @param dmSeat throw from the DM's seat with the DM's dice (the DM, or a DM's sheet view)
     */
    void throwDice(String rollerPlayerId, boolean dmSeat, List<Integer> sides, List<String> roles, Consumer<List<Integer>> faces) {
        boolean thrown = enabled() && trayDice(sides)
                && (rollerPlayerId == null ? dmThrowsSimulated()
                    : playerReady(rollerPlayerId) || dmSeat && host.dmDiceReady());
        if (!thrown) {
            faces.accept(hostFaces(sides));
            return;
        }
        List<String> dieRoles = roles != null && roles.size() == sides.size() ? roles : java.util.Collections.nCopies(sides.size(), "other");
        PhysicalDice.Plan plan = new PhysicalDice.Plan(List.copyOf(sides), List.copyOf(dieRoles));
        Consumer<List<Integer>> settled = reported -> faces.accept(reported == null ? hostFaces(sides) : reported);
        if (rollerPlayerId == null) {
            start(newThrowId(), plan, "dm", "DM", null, DiceDesigns.DM_DESIGNS, Map.of(), DiceTable.Seat.TOP, null, false, settled);
            return;
        }
        Campaign.Player player = campaign().player(rollerPlayerId);
        String name = chat().chatName(rollerPlayerId, player == null ? rollerPlayerId : player.getName());
        DiceDesigns designs = dmSeat ? DiceDesigns.DM_DESIGNS : DiceDesigns.orDefault(player == null ? null : player.getDiceDesigns());
        DiceTable.Seat seat = dmSeat ? DiceTable.Seat.TOP : DiceTable.playerSeat(Math.max(0, rosterOrder().indexOf(rollerPlayerId)));
        start(newThrowId(), plan, rollerPlayerId, name, settlingRoller(rollerPlayerId), designs, Map.of(), seat, null, false, settled);
    }

    /**
     * Throws the dice a host action rolls and runs the action with their faces ({@link PhysicalDice.Thrown}): once the dice
     * stopped (under the lock, in its own sheet operation, acting for the same person), or before this returns when they are
     * not thrown (host dice). Nothing is shown before the faces arrived; the action re-reads and re-checks the state it changes.
     */
    void throwFor(String rollerPlayerId, boolean dmSeat, List<Integer> sides, List<String> roles, Consumer<Random> action) {
        String acting = ActingPerson.current();
        throwDice(rollerPlayerId, dmSeat, sides, roles, faces -> {
            String outer = ActingPerson.current();
            ActingPerson.set(acting);
            try {
                action.accept(new PhysicalDice.Thrown(sides, faces, dice().diceRandom));
            } finally {
                ActingPerson.set(outer);
            }
        });
    }

    /**
     * {@link #throwFor} for an HTTP request: the response is held ({@code ctx.future}) until {@code action}, which writes it,
     * ran with the faces. A DM sheet page (bearer token) throws from the DM's seat with the DM's dice.
     */
    void throwForRequest(Context ctx, String rollerPlayerId, List<Integer> sides, List<String> roles, Consumer<Random> action) {
        String authorization = ctx.header("Authorization");
        boolean dmSeat = authorization != null && authorization.startsWith("Bearer ");
        CompletableFuture<Void> answered = new CompletableFuture<>();
        throwFor(rollerPlayerId, dmSeat, sides, roles, random -> {
            try {
                action.accept(random);
            } finally {
                answered.complete(null);
            }
        });
        if (!answered.isDone()) ctx.future(() -> answered);
    }

    /**
     * {@code throwRequest}: a page asks for dice it rolls itself (automation, rests, damage reduction...). The answer
     * {@code throwResult} carries the faces: those of the thrown dice once they stopped, or the host's at once.
     */
    void onThrowRequest(OnlineClient client, JsonNode msg) {
        String requestId = msg.path("requestId").asText("");
        List<Integer> sides = new ArrayList<>();
        for (JsonNode side : msg.path("sides")) sides.add(side.isInt() ? side.asInt() : 0);
        List<String> roles = new ArrayList<>();
        for (JsonNode role : msg.path("roles")) roles.add(List.of("hope", "fear").contains(role.asText()) ? role.asText() : "other");
        if (requestId.isEmpty() || sides.isEmpty() || sides.size() > config.maxDice() || sides.stream().anyMatch(s -> s < 2 || s > 1000)) {
            LOG.debug("Ignored a malformed dice request from {}", client.logLabel());
            return;
        }
        throwDice(client.playerId, client.dmActorId != null, sides, roles, faces ->
                channels().sendTo(client.ctx, messageJson(new ServerMessage.ThrowResult(requestId, faces))));
    }

    /** True when every die can be thrown on the tray (a d100 as two d10s) and there are not too many of them. */
    static boolean trayDice(List<Integer> sides) {
        return PhysicalDice.throwable(sides);
    }

    private List<Integer> hostFaces(List<Integer> sides) {
        List<Integer> faces = new ArrayList<>();
        for (int side : sides) faces.add(1 + dice().diceRandom.nextInt(side));
        return faces;
    }

    /** The players in roster order (PlayerSessions.roster), without reading their sheets. */
    private List<String> rosterOrder() {
        return channels().clients.values().stream().filter(connected -> connected.dmActorId == null)
                .map(connected -> connected.playerId).distinct().filter(id -> campaign().player(id) != null).toList();
    }

    static String newThrowId() {
        return UUID.randomUUID().toString();
    }

    private void start(String throwId, PhysicalDice.Plan plan, String rollerId, String rollerName, String rollerSession,
                       DiceDesigns designs, Map<Integer, DieDesign> overrides, DiceTable.Seat seat, String toId, boolean secret,
                       Consumer<List<Integer>> completion) {
        synchronized (lock) {
            long now = clock.getAsLong();
            List<Long> roundTrips = new ArrayList<>();
            for (OnlineClient connected : channels().clients.values())
                if (readySessions.containsKey(connected.ctx.sessionId())) roundTrips.add(connected.rttMs);
            long startMs = now + DiceTable.leadMs(roundTrips);
            // A d100 lies on the tray as its tens and units d10; their faces are read together before the roll resolves.
            PhysicalDice.Tray tray = PhysicalDice.onTray(plan);
            PhysicalDice.Plan thrown = tray.plan();
            List<DiceTable.DieStart> starts = DiceTable.spawn(seat, thrown.sides(), spawnRandom);
            List<ServerMessage.DiceThrow.Die> dice = new ArrayList<>();
            for (int i = 0; i < thrown.sides().size(); i++) {
                // A dice preset's die prints its side texts instead of the numbers.
                List<String> faces = thrown.facesOf(i);
                dice.add(new ServerMessage.DiceThrow.Die(thrown.sides().get(i), thrown.roles().get(i),
                        overrides.getOrDefault(tray.origin().get(i), designs.forRole(thrown.roles().get(i))), null, faces,
                        starts.get(i)));
            }
            Pending pending = new Pending(new ServerMessage.DiceThrow(throwId, ++seq, DiceTable.tickAt(startMs), rollerId,
                    rollerName, dice), rollerId, toId, secret);
            book.add(throwId, pending, thrown.sides(), rollerSession, startMs,
                    faces -> complete(throwId, tray.faces(faces, plan.sides()), completion));
            for (OnlineClient client : channels().clients.values())
                channels().sendTo(client.ctx, messageJson(pending.message().seenBy(pending.hiddenFor(client))));
            relay(messageTree(pending.message().seenBy(pending.hiddenForSomePlayer())));
        }
    }

    /** Resolves a settled throw (under the lock, on the thread that settled it) without letting a failure reach that caller. */
    private void complete(String throwId, List<Integer> faces, Consumer<List<Integer>> completion) {
        boolean ownOperation = sheets().sheetOperation.get() == null;
        if (ownOperation) sheets().sheetOperation.set(new SheetStore.SheetOperation());
        try {
            if (faces == null) LOG.info("Throw {} got no dice result in time; the host rolls it", throwId);
            completion.accept(faces);
        } catch (RuntimeException e) {
            LOG.warn("Could not resolve throw {}", throwId, e);
        } finally {
            if (ownOperation) sheets().sheetOperation.remove();
        }
    }
}
