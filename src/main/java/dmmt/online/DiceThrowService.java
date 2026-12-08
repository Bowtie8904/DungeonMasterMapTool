package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.log.Log;
import dmmt.online.dice.DiceDesigns;
import dmmt.online.dice.DiceTable;
import dmmt.online.dice.ThrowBook;
import dmmt.online.protocol.ServerMessage;
import io.javalin.http.Context;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * The physical (3D tray) dice: the DM's table switch, which browsers can simulate throws ({@code diceReady}), the throws the
 * host schedules instead of rolling ({@code diceThrow}) and the faces the browsers report when the dice stopped
 * ({@code diceResult}). {@link DiceService} decides per roll whether it is thrown ({@link PhysicalDice}) and resolves it
 * with the faces {@link ThrowBook} settles on.
 *
 * <p>Locking: {@link #book} and {@link #seq} are guarded by the shared lock, under which every throw is started, settled and
 * resolved. {@link #readySessions} is a concurrent map; {@link #clock} is volatile.
 *
 * <p>The roller is a player, not one connection: a player's detached character sheet has no dice tray, so its rolls are
 * thrown when another page of that player (the map page) simulates the dice, and that page's report counts.
 */
final class DiceThrowService extends SessionService {
    // Concurrent map: the game connections whose browser can simulate throws, to their player id.
    private final Map<String, String> readySessions = new ConcurrentHashMap<>();
    // Guarded by the shared lock.
    private final ThrowBook<Pending> book = new ThrowBook<>();
    // Guarded by the shared lock.
    private long seq;
    // Used under the shared lock.
    private final Random spawnRandom = new Random();
    /** The host clock in milliseconds; tests move it. */
    volatile LongSupplier clock = System::currentTimeMillis;

    /** A scheduled throw: its message (no die hidden) and who may see its numbers. */
    record Pending(ServerMessage.DiceThrow message, String rollerId, String toId, boolean secret) {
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
        }
    }

    /** {@code diceReady}: the connection's browser loaded the physics (true) or cannot simulate throws (false). */
    void onReady(OnlineClient client, JsonNode msg) {
        if (msg.path("ready").asBoolean(false)) readySessions.put(client.ctx.sessionId(), client.playerId);
        else readySessions.remove(client.ctx.sessionId());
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

    /**
     * A game connection closed: it is no longer ready. When it was its player's last page that simulates the dice, that
     * player's throws fall back to the other clients' reports.
     */
    void disconnected(String sessionId) {
        String playerId = readySessions.remove(sessionId);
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

    /** True when the player's rolls are thrown: the table has physical dice and a page of theirs simulates them. */
    boolean throwsFor(OnlineClient client) {
        return enabled() && playerReady(client.playerId);
    }

    /** The throw plan of a DM roll, or null when it is rolled instantly (table off, no browser ready, other dice). */
    PhysicalDice.Plan dmPlan(String expression) {
        if (!enabled() || channels().clients.keySet().stream().noneMatch(readySessions::containsKey)) return null;
        return PhysicalDice.dmPlan(expression, config.maxDice());
    }

    /**
     * A player's throw, settled by the roller's own report. Players throw from their seat by their place in the roster with
     * their own designs; a DM's sheet view throws from the DM's seat with the DM's dice.
     */
    void startPlayerThrow(String throwId, PhysicalDice.Plan plan, OnlineClient client, String toId,
                          Consumer<List<Integer>> completion) {
        DiceDesigns designs = DiceDesigns.DM_DESIGNS;
        DiceTable.Seat seat = DiceTable.Seat.TOP;
        if (client.dmActorId == null) {
            int index = Math.max(0, rosterOrder().indexOf(client.playerId));
            Campaign.Player player = campaign().player(client.playerId);
            designs = DiceDesigns.orDefault(player == null ? null : player.getDiceDesigns());
            seat = DiceTable.playerSeat(index);
        }
        start(throwId, plan, client.playerId, chat().chatName(client.playerId, client.playerName), client.playerId,
                designs, seat, toId, false, completion);
    }

    /** A DM roll's throw: any browser's first report settles it. */
    void startDmThrow(String throwId, PhysicalDice.Plan plan, String toId, boolean secret, Consumer<List<Integer>> completion) {
        start(throwId, plan, "dm", "DM", null, DiceDesigns.DM_DESIGNS, DiceTable.Seat.TOP, toId, secret, completion);
    }

    /**
     * Throws dice for any roll that is not a roll request: {@code faces} gets one face per entry of {@code sides}, in order.
     * The dice are thrown on the tray when the table has physical dice, every die is a tray die (at most
     * {@link DiceTable#MAX_THROW_DICE}) and a page of the roller simulates (for the DM, {@code rollerPlayerId} null, any page);
     * then {@code faces} runs once the roller's dice stopped (under the lock, in its own sheet operation), with the host's
     * dice after the timeout. Otherwise the host rolls at once and {@code faces} runs before this returns.
     *
     * @param dmSeat throw from the DM's seat with the DM's dice (the DM, or a DM's sheet view)
     */
    void throwDice(String rollerPlayerId, boolean dmSeat, List<Integer> sides, List<String> roles, Consumer<List<Integer>> faces) {
        boolean thrown = enabled() && trayDice(sides)
                && (rollerPlayerId == null ? channels().clients.keySet().stream().anyMatch(readySessions::containsKey)
                    : playerReady(rollerPlayerId));
        if (!thrown) {
            faces.accept(hostFaces(sides));
            return;
        }
        List<String> dieRoles = roles != null && roles.size() == sides.size() ? roles : java.util.Collections.nCopies(sides.size(), "other");
        PhysicalDice.Plan plan = new PhysicalDice.Plan(List.copyOf(sides), List.copyOf(dieRoles));
        Consumer<List<Integer>> settled = reported -> faces.accept(reported == null ? hostFaces(sides) : reported);
        if (rollerPlayerId == null) {
            start(newThrowId(), plan, "dm", "DM", null, DiceDesigns.DM_DESIGNS, DiceTable.Seat.TOP, null, false, settled);
            return;
        }
        Campaign.Player player = campaign().player(rollerPlayerId);
        String name = chat().chatName(rollerPlayerId, player == null ? rollerPlayerId : player.getName());
        DiceDesigns designs = dmSeat ? DiceDesigns.DM_DESIGNS : DiceDesigns.orDefault(player == null ? null : player.getDiceDesigns());
        DiceTable.Seat seat = dmSeat ? DiceTable.Seat.TOP : DiceTable.playerSeat(Math.max(0, rosterOrder().indexOf(rollerPlayerId)));
        start(newThrowId(), plan, rollerPlayerId, name, rollerPlayerId, designs, seat, null, false, settled);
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

    /** True when every die can be thrown on the tray and there are not too many of them. */
    static boolean trayDice(List<Integer> sides) {
        return !sides.isEmpty() && sides.size() <= DiceTable.MAX_THROW_DICE && DiceTable.TRAY_SIDES.containsAll(sides);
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
                       DiceDesigns designs, DiceTable.Seat seat, String toId, boolean secret, Consumer<List<Integer>> completion) {
        synchronized (lock) {
            long now = clock.getAsLong();
            List<Long> roundTrips = new ArrayList<>();
            for (OnlineClient connected : channels().clients.values())
                if (readySessions.containsKey(connected.ctx.sessionId())) roundTrips.add(connected.rttMs);
            long startMs = now + DiceTable.leadMs(roundTrips);
            List<DiceTable.DieStart> starts = DiceTable.spawn(seat, plan.sides().size(), spawnRandom);
            List<ServerMessage.DiceThrow.Die> dice = new ArrayList<>();
            for (int i = 0; i < plan.sides().size(); i++)
                dice.add(new ServerMessage.DiceThrow.Die(plan.sides().get(i), plan.roles().get(i),
                        designs.forRole(plan.roles().get(i)), null, starts.get(i)));
            Pending pending = new Pending(new ServerMessage.DiceThrow(throwId, ++seq, DiceTable.tickAt(startMs), rollerId,
                    rollerName, dice), rollerId, toId, secret);
            book.add(throwId, pending, plan.sides(), rollerSession, startMs, faces -> complete(throwId, faces, completion));
            for (OnlineClient client : channels().clients.values())
                channels().sendTo(client.ctx, messageJson(pending.message().seenBy(pending.hiddenFor(client))));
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
