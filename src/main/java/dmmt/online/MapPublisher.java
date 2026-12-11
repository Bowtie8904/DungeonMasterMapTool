package dmmt.online;

import dmmt.log.Log;
import dmmt.log.Timings;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.protocol.ServerMessage;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.BitSet;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * The published table: one channel per published map with its sequence numbers, delta log and measurements, the map each
 * player sees, snapshots and resyncs, the pause and audio state, and the map commands players send (token moves, pings,
 * drawing, portals, conditions, measurements, explored fog).
 *
 * <p>Locking: {@link #channels}, {@link #playerMapKeys}, {@link #defaultMapKey}, {@link #dmMapKey} and {@link #seqHigh} are
 * guarded by the shared lock; {@link #paused} and {@link #audioJson} are volatile, written under the lock. Map commands that
 * the application validates ({@link OnlineSessionServer.Host#moveToken} and the like) are dispatched without the lock and
 * take it again for their reply. The DM app reads the published keys, player maps and measurements from {@link #view}, a
 * copy refreshed under the lock after every change, so its JavaFX thread does not wait on the lock while it draws.
 */
final class MapPublisher extends SessionService {
    private static final List<String> DIFF_CATEGORIES = List.of("images", "walls", "doors", "lights", "lighting",
            "weather", "dmFog", "fogGrid", "actors", "grid", "overlays", "texts", "view", "pings", "indoor",
            "effectTextures", "penWidthCells", "fear", "countdowns", "tagTeams", "groupActions", "reactionRolls", "potionProjects");
    private static final int MAX_FOG_BYTES = 4 * 1024 * 1024;

    // Volatile: written under the shared lock, read anywhere.
    volatile boolean paused;

    // Volatile: the last audio state, written under the shared lock, read on connect.
    volatile String audioJson;

    // Guarded by the shared lock.
    final Map<String, MapChannel> channels = new LinkedHashMap<>();

    /**
     * Explicit player map assignments; players without one (or whose map is not published) use {@link #defaultMapKey}.
     * Guarded by the shared lock.
     */
    final Map<String, String> playerMapKeys = new HashMap<>();

    // Guarded by the shared lock.
    String defaultMapKey;

    /** The DM's open map; DM measurement edits target its channel. Guarded by the shared lock. */
    String dmMapKey;

    /**
     * Highest sequence number handed out so far; new channels continue above it. Guarded by the shared lock (publish, and publishDelta,
     * which publish and patchAllMaps call).
     */
    private long seqHigh;

    MapPublisher(ServerContext session) {
        super(session);
    }

    /** Published state of one map; players assigned to the same map share its sequence, delta log and measurements. */
    static final class MapChannel {
        final String key;
        ObjectNode current;
        long seq;
        final Deque<long[]> logSeqs = new ArrayDeque<>();
        final Deque<String> logJson = new ArrayDeque<>();
        final Map<String, OnlineMeasurement> measurements = new LinkedHashMap<>();

        MapChannel(String key, ObjectNode state, long seq) {
            this.key = key;
            this.current = state;
            this.seq = seq;
        }
    }

    boolean isPaused() {
        return paused;
    }

    /** Publishes the music and effects state to every browser; late joiners receive the latest one on connect. */
    void publishAudio(ObjectNode audio) {
        synchronized (lock) {
            audioJson = messageJson(new ServerMessage.Audio(audio));
            channels().broadcast(audioJson);
        }
    }

    void setPaused(boolean paused) {
        synchronized (lock) {
            if (this.paused != paused) LOG.info(paused ? "Online session paused" : "Online session resumed");
            this.paused = paused;
            for (MapChannel channel : channels.values()) channel.current.put("paused", paused);
            channels().broadcast(messageJson(new ServerMessage.Pause(paused)));
        }
    }

    /** Sequence of the DM's open map (or the default map when the DM's map has no players). */
    long seq() {
        synchronized (lock) {
            MapChannel channel = channels.get(dmMapKey);
            if (channel == null) channel = channels.get(defaultMapKey);
            return channel == null ? 0 : channel.seq;
        }
    }

    long seq(OnlineClient client) {
        synchronized (lock) {
            MapChannel channel = channelOf(client);
            return channel == null ? 0 : channel.seq;
        }
    }

    /** Map keys currently published to at least one assigned player or the default map. */
    Set<String> publishedMapKeys() {
        synchronized (lock) {
            return Set.copyOf(channels.keySet());
        }
    }

    /**
     * What the DM app reads while it draws and while it answers map commands: the published map keys, the player
     * assignments and the DM's measurements, copied under the shared lock after each change ({@link #refreshView}) and read
     * without it, so a long request holding the lock never stalls the DM's JavaFX thread.
     */
    private record View(Set<String> published, Map<String, String> playerMapKeys, String defaultMapKey,
                        List<OnlineMeasurement> dmMeasurements) {
        static final View EMPTY = new View(Set.of(), Map.of(), null, List.of());
    }

    // Volatile: replaced under the shared lock (refreshView), read anywhere.
    private volatile View view = View.EMPTY;

    /** Copies the state the DM app reads ({@link View}); called under the shared lock after a change to it. */
    void refreshView() {
        synchronized (lock) {
            Map<String, String> assigned = new HashMap<>();
            playerMapKeys.forEach((player, key) -> {
                if (player != null && key != null) assigned.put(player, key);
            });
            MapChannel dm = dmMapKey == null ? null : channels.get(dmMapKey);
            view = new View(Set.copyOf(channels.keySet()), Map.copyOf(assigned), defaultMapKey,
                    dm == null ? List.of() : List.copyOf(dm.measurements.values()));
        }
    }

    /** True when players can currently see the given map, so DM measurements on it are shared. Does not take the lock. */
    boolean isPublished(String mapKey) {
        return mapKey != null && view.published().contains(mapKey);
    }

    /** {@link #mapKeyOf} for the DM app: from the last {@link #refreshView} copy, without the lock. */
    String publishedMapKeyOf(String playerId) {
        View current = view;
        String assigned = playerId == null ? null : current.playerMapKeys().get(playerId);
        if (assigned != null && current.published().contains(assigned)) return assigned;
        String fallback = current.defaultMapKey();
        return fallback != null && current.published().contains(fallback) ? fallback : null;
    }

    /** Key of the map the given player currently sees, or null before anything is published. */
    String mapKeyOf(String playerId) {
        synchronized (lock) {
            String assigned = playerId == null ? null : playerMapKeys.get(playerId);
            if (assigned != null && channels.containsKey(assigned)) return assigned;
            return channels.containsKey(defaultMapKey) ? defaultMapKey : null;
        }
    }

    /**
     * Publishes the latest host state of a single map that all players share. A different map key sends fresh
     * snapshots; otherwise the changes against the previous state are serialised once and broadcast as one delta.
     */
    void publish(ObjectNode state, String mapKey) {
        synchronized (lock) {
            publishMaps(Map.of(mapKey, state), Map.of(), mapKey, mapKey);
        }
    }

    /**
     * Publishes every map players are on. {@code assignments} maps player ids to map keys; unassigned players, and
     * players whose map is not in {@code states}, see {@code defaultKey}. Players whose map changes receive a fresh
     * snapshot; players that stay receive deltas of their own map only.
     */
    void publishMaps(Map<String, ObjectNode> states, Map<String, String> assignments,
                                         String defaultKey, String dmKey) {
        long waiting = Timings.start();
        synchronized (lock) {
            Timings.record("fx lock wait (publish)", waiting);
            if (!states.containsKey(defaultKey)) throw new IllegalArgumentException("The default map must be published.");
            Map<OnlineClient, String> before = new HashMap<>();
            for (OnlineClient client : channels().clients.values()) before.put(client, channelKey(client));
            playerMapKeys.clear();
            playerMapKeys.putAll(assignments);
            defaultMapKey = defaultKey;
            String previousDmKey = dmMapKey;
            dmMapKey = dmKey;
            boolean measurementsChanged = !Objects.equals(previousDmKey, dmKey);
            if (channels.keySet().retainAll(states.keySet())) measurementsChanged = true;
            List<MapChannel> created = new ArrayList<>();
            for (var entry : states.entrySet()) {
                ObjectNode state = entry.getValue();
                state.put("paused", paused);
                if (!channels.containsKey(entry.getKey())) {
                    MapChannel channel = new MapChannel(entry.getKey(), state, ++seqHigh);
                    channels.put(entry.getKey(), channel);
                    created.add(channel);
                    measurementsChanged = true;
                }
            }
            Set<OnlineClient> moved = new HashSet<>();
            for (OnlineClient client : channels().clients.values()) {
                if (!Objects.equals(before.get(client), channelKey(client))) moved.add(client);
            }
            for (var entry : states.entrySet()) {
                MapChannel channel = channels.get(entry.getKey());
                if (!created.contains(channel)) publishDelta(channel, entry.getValue(), moved);
            }
            for (OnlineClient client : moved) {
                LOG.info("{} moved to map {} (was {})", client.logLabel(), channelKey(client), before.get(client));
                channels().sendTo(client.ctx, snapshotJson(client));
                channels().sendTo(client.ctx, measurementsJson(channelOf(client)));
            }
            refreshView();
            if (measurementsChanged) host.measurementsChanged();
        }
    }

    /** Applies a campaign-wide change (fear, countdowns, Tag Team Rolls) to every published map. */
    void patchAllMaps(Consumer<ObjectNode> patch) {
        synchronized (lock) {
            for (MapChannel channel : List.copyOf(channels.values())) {
                ObjectNode next = channel.current.deepCopy();
                patch.accept(next);
                publishDelta(channel, next, Set.of());
            }
        }
    }

    private void publishDelta(MapChannel channel, ObjectNode state, Set<OnlineClient> excluded) {
        ArrayNode ops = MAPPER.createArrayNode();
        for (String category : DIFF_CATEGORIES) {
            JsonNode before = channel.current.get(category);
            JsonNode after = state.get(category);
            if (before == null ? after != null : !before.equals(after)) {
                ObjectNode op = ops.addObject();
                op.put("op", "set").put("path", category);
                op.set("value", after == null ? MAPPER.nullNode() : after);
            }
        }
        ObjectNode tokenOp = diffTokens(channel.current.get("tokens"), state.get("tokens"));
        if (tokenOp != null) {
            ops.add(tokenOp);
        }
        channel.current = state;
        if (ops.isEmpty()) {
            return;
        }
        channel.seq++;
        seqHigh = Math.max(seqHigh, channel.seq);
        String json = messageJson(new ServerMessage.Delta(channel.seq, ops));
        channel.logSeqs.addLast(new long[]{channel.seq});
        channel.logJson.addLast(json);
        while (channel.logJson.size() > Math.max(1, config.changeLogSize())) {
            channel.logSeqs.removeFirst();
            channel.logJson.removeFirst();
        }
        for (OnlineClient client : channels().clients.values()) {
            if (!excluded.contains(client) && channel.key.equals(channelKey(client))) channels().sendTo(client.ctx, json);
        }
    }

    /** Key of the published map a connection sees, or null before anything is published. */
    private String channelKey(OnlineClient client) {
        return mapKeyOf(client.playerId);
    }

    MapChannel channelOf(OnlineClient client) {
        String key = channelKey(client);
        return key == null ? null : channels.get(key);
    }

    private void sendToChannel(MapChannel channel, String json) {
        for (OnlineClient client : channels().clients.values()) {
            if (channel.key.equals(channelKey(client))) channels().sendTo(client.ctx, json);
        }
    }

    private static ObjectNode diffTokens(JsonNode before, JsonNode after) {
        Map<String, JsonNode> old = new HashMap<>();
        if (before != null) {
            before.forEach(t -> old.put(t.path("id").asText(), t));
        }
        ArrayNode upsert = MAPPER.createArrayNode();
        Set<String> seen = new LinkedHashSet<>();
        if (after != null) {
            for (JsonNode token : after) {
                String id = token.path("id").asText();
                seen.add(id);
                if (!token.equals(old.get(id))) {
                    upsert.add(token);
                }
            }
        }
        ArrayNode remove = MAPPER.createArrayNode();
        old.keySet().stream().filter(id -> !seen.contains(id)).sorted().forEach(remove::add);
        if (upsert.isEmpty() && remove.isEmpty()) {
            return null;
        }
        ObjectNode op = MAPPER.createObjectNode();
        op.put("op", "tokens");
        op.set("upsert", upsert);
        op.set("remove", remove);
        return op;
    }

    String snapshotJson(OnlineClient client) {
        MapChannel channel = channelOf(client);
        ObjectNode state = channel.current.deepCopy();
        state.put("paused", paused);
        Campaign c = campaign();
        if (c != null) {
            ArrayNode tail = state.putArray("chatTail");
            for (JsonNode entry : store.historyTail(c.getId(), 50)) {
                String to = entry.path("toId").asText("");
                if (to.isEmpty() || client.playerId.equals(to) || client.playerId.equals(entry.path("fromId").asText())) {
                    chat().registerChatArtwork(entry);
                    tail.add(ChatService.playerView(entry));
                }
            }
        }
        String mapId = state.path("mapId").asText();
        String levelId = state.path("levelId").asText();
        if (c != null && CampaignStore.safeId(mapId) && CampaignStore.safeId(levelId)) {
            BitSet memory = store.loadFog(c.getId(), client.playerId, mapId, levelId);
            if (!memory.isEmpty()) {
                state.putObject("fogMemory").put("cells", encodeBits(memory));
            }
        }
        return messageJson(new ServerMessage.Snapshot(channel.seq, state));
    }

    /** Measurements on the DM's open map; empty while no players are on it. Does not take the lock. */
    List<OnlineMeasurement> measurements() {
        return view.dmMeasurements();
    }

    /** DM edits bypass player ownership, but still target only the DM's open map. */
    void dmMeasurement(OnlineMeasurement value, boolean delete) {
        synchronized (lock) {
            MapChannel channel = channels.get(dmMapKey);
            if (channel == null || !channel.measurements.containsKey(value.id())) return;
            if (delete) channel.measurements.remove(value.id());
            else channel.measurements.put(value.id(), value);
            publishMeasurements(channel);
            refreshView();
            host.measurementsChanged();
        }
    }

    /** DM-created measurement (new or updated); returns false when the map has no players or the limit is reached. */
    boolean dmMeasurementUpsert(OnlineMeasurement value) {
        synchronized (lock) {
            MapChannel channel = channels.get(dmMapKey);
            if (channel == null) return false;
            if (!channel.measurements.containsKey(value.id()) && channel.measurements.size() >= 500) return false;
            channel.measurements.put(value.id(), value);
            publishMeasurements(channel);
            refreshView();
            host.measurementsChanged();
            return true;
        }
    }

    private void publishMeasurements(MapChannel channel) {
        synchronized (lock) {
            sendToChannel(channel, measurementsJson(channel));
        }
    }

    String measurementsJson(MapChannel channel) {
        return messageJson(new ServerMessage.Measurements(channel == null ? null : channel.key,
                channel == null ? List.of() : channel.measurements.values()));
    }

    void onMeasurement(OnlineClient client, JsonNode msg) {
        synchronized (lock) {
            String cmdId = msg.path("cmdId").asText("");
            MapChannel channel = channelOf(client);
            try {
                if (paused) throw new IllegalArgumentException("paused");
                if (channel == null || !channel.key.equals(msg.path("mapKey").asText())) {
                    throw new IllegalArgumentException("Map changed");
                }
                Map<String, OnlineMeasurement> measurements = channel.measurements;
                String id = msg.path("id").asText("");
                OnlineMeasurement before = measurements.get(id);
                if (before != null && !before.ownerId().equals(client.playerId)) {
                    throw new IllegalArgumentException("Only the owner or DM may edit this measurement");
                }
                String action = msg.path("action").asText("");
                if ("delete".equals(action)) {
                    if (before == null) throw new IllegalArgumentException("Measurement not found");
                    measurements.remove(id);
                } else if ("upsert".equals(action)) {
                    if (before == null && measurements.size() >= 500) {
                        throw new IllegalArgumentException("Measurement limit reached; delete old measurements");
                    }
                    measurements.put(id, OnlineMeasurement.parse(msg, client.playerId,
                            before == null ? campaign().player(client.playerId).getColor() : before.color()));
                } else throw new IllegalArgumentException("Unknown measurement action");
                publishMeasurements(channel);
                refreshView();
                host.measurementsChanged();
            } catch (IllegalArgumentException ex) {
                channels().sendTo(client.ctx, reject(cmdId, ex.getMessage(), null));
                channels().sendTo(client.ctx, measurementsJson(channel));
            }
        }
    }

    /** A player's map command, run by its {@code kind}. */
    @FunctionalInterface
    private interface MapCommand {
        void run(OnlineClient client, JsonNode msg, String cmdId);
    }

    /** The map commands by {@code kind}; another kind is refused as unknown. */
    /** When the socket thread received the command it is handling, and its kind, for its round-trip timing. */
    private final ThreadLocal<Long> commandStart = ThreadLocal.withInitial(System::nanoTime);
    private final ThreadLocal<String> commandKind = ThreadLocal.withInitial(() -> "?");

    private final Map<String, MapCommand> commands = Map.of(
            "mapPing", this::mapPing,
            "setTokenCondition", this::setTokenCondition,
            "togglePortal", this::togglePortal,
            "toggleLight", this::toggleLight,
            "rotateToken", this::rotateToken,
            "drawing", this::editDrawing,
            "moveToken", this::moveToken);

    void onCommand(OnlineClient client, JsonNode msg) {
        commandStart.set(Timings.start());
        commandKind.set(Log.clean(msg.path("kind").asText(), 30));
        String cmdId = msg.path("cmdId").asText("");
        MapCommand command = commands.get(msg.path("kind").asText());
        if (command == null) {
            channels().sendTo(client.ctx, reject(cmdId, "unknown command", null));
            return;
        }
        command.run(client, msg, cmdId);
    }

    /**
     * Answers a command the host carries out: an ack when it succeeds, else a rejection with the host's reason, or with
     * {@code failure} when it failed or did not answer within 5 seconds.
     */
    private void answerHostCommand(OnlineClient client, String cmdId, CompletableFuture<OnlineSessionServer.MoveResult> pending,
                                   String failure) {
        long begun = commandStart.get();
        String kind = commandKind.get();
        pending.orTimeout(5, TimeUnit.SECONDS).whenComplete((result, error) -> {
            Timings.record("command round trip " + kind, begun);
            if (error != null || result == null || !result.ok()) {
                channels().sendTo(client.ctx, reject(cmdId, error != null || result == null ? failure : result.reason(), null));
            } else {
                channels().sendTo(client.ctx, messageJson(new ServerMessage.Ack(cmdId, seq(client))));
            }
        });
    }

    /** Whether a command names a map and a level ({@code mapId}, {@code levelId}: non-blank text). */
    private static boolean namesMapLevel(JsonNode msg) {
        return msg.path("mapId").isTextual() && !msg.path("mapId").asText().isBlank()
                && msg.path("levelId").isTextual() && !msg.path("levelId").asText().isBlank();
    }

    private void mapPing(OnlineClient client, JsonNode msg, String cmdId) {
        double x = msg.path("x").asDouble(Double.NaN);
        double y = msg.path("y").asDouble(Double.NaN);
        if (paused || !msg.path("x").isNumber() || !msg.path("y").isNumber()
                || !Double.isFinite(x) || !Double.isFinite(y) || !namesMapLevel(msg)) {
            channels().sendTo(client.ctx, reject(cmdId, paused ? "paused" : "Invalid or unsupported map ping", null));
            return;
        }
        answerHostCommand(client, cmdId, host.mapPing(client.playerId, msg.path("mapId").asText(), msg.path("levelId").asText(), x, y),
                "Map ping failed");
    }

    private void setTokenCondition(OnlineClient client, JsonNode msg, String cmdId) {
        String tokenId = msg.path("tokenId").asText("");
        String type = msg.path("condition").path("type").asText("");
        String name = msg.path("condition").path("name").asText("");
        String conditionId = msg.path("condition").path("id").asText("");
        String iconId = msg.path("condition").path("iconId").asText(null);
        boolean enabled = msg.path("enabled").asBoolean(false);
        if (paused || tokenId.isBlank()
                || msg.path("condition").isMissingNode() || msg.path("condition").isNull()
                || !namesMapLevel(msg) || !msg.path("enabled").isBoolean()) {
            channels().sendTo(client.ctx, reject(cmdId, paused ? "paused" : "Invalid or unsupported token condition", null));
            return;
        }
        answerHostCommand(client, cmdId, host.setTokenCondition(client.playerId, tokenId, msg.path("mapId").asText(),
                msg.path("levelId").asText(), type, name, conditionId, iconId, enabled), "Condition update failed");
    }

    private void togglePortal(OnlineClient client, JsonNode msg, String cmdId) {
        if (paused || !msg.path("id").isTextual() || msg.path("id").asText().isBlank() || !namesMapLevel(msg)) {
            channels().sendTo(client.ctx, reject(cmdId, paused ? "paused" : "Invalid or unsupported portal interaction", null));
            return;
        }
        answerHostCommand(client, cmdId, host.togglePortal(client.playerId, msg.path("id").asText(), msg.path("mapId").asText(),
                msg.path("levelId").asText()), "Portal interaction failed");
    }

    private void toggleLight(OnlineClient client, JsonNode msg, String cmdId) {
        if (paused || !msg.path("id").isTextual() || msg.path("id").asText().isBlank() || !namesMapLevel(msg)) {
            channels().sendTo(client.ctx, reject(cmdId, paused ? "paused" : "Invalid or unsupported light interaction", null));
            return;
        }
        answerHostCommand(client, cmdId, host.toggleLight(client.playerId, msg.path("id").asText(), msg.path("mapId").asText(),
                msg.path("levelId").asText()), "Light interaction failed");
    }

    private void rotateToken(OnlineClient client, JsonNode msg, String cmdId) {
        String tokenId = msg.path("tokenId").asText("");
        double rotation = msg.path("rotationDeg").asDouble(Double.NaN);
        if (paused || tokenId.isEmpty() || !msg.path("rotationDeg").isNumber()
                || !Double.isFinite(rotation) || msg.path("mapId").asText("").isEmpty()
                || msg.path("levelId").asText("").isEmpty()) {
            channels().sendTo(client.ctx, reject(cmdId, paused ? "paused" : "Invalid or unsupported token rotation", null));
            return;
        }
        answerHostCommand(client, cmdId, host.rotateToken(client.playerId, tokenId, msg.path("mapId").asText(),
                msg.path("levelId").asText(), rotation), "Rotation failed");
    }

    private void editDrawing(OnlineClient client, JsonNode msg, String cmdId) {
        if (paused) {
            channels().sendTo(client.ctx, reject(cmdId, "paused", null));
            return;
        }
        answerHostCommand(client, cmdId, host.editDrawing(client.playerId, msg), "Drawing failed");
    }

    private void moveToken(OnlineClient client, JsonNode msg, String cmdId) {
        String tokenId = msg.path("tokenId").asText("");
        double x = msg.path("x").asDouble(Double.NaN);
        double y = msg.path("y").asDouble(Double.NaN);
        String moveMapKey = lockedChannelKey(client);
        if (paused) {
            channels().sendTo(client.ctx, reject(cmdId, "paused", tokenId, moveMapKey));
            return;
        }
        if (tokenId.isEmpty() || !Double.isFinite(x) || !Double.isFinite(y)) {
            channels().sendTo(client.ctx, reject(cmdId, "invalid", tokenId, moveMapKey));
            return;
        }
        if (moveMapKey == null || msg.has("mapKey") && (!msg.path("mapKey").isTextual()
                || !Objects.equals(moveMapKey, msg.path("mapKey").asText()))) {
            channels().sendTo(client.ctx, reject(cmdId, "Map changed", null));
            return;
        }
        long begun = commandStart.get();
        host.moveToken(client.playerId, tokenId, x, y, moveMapKey).orTimeout(5, TimeUnit.SECONDS).whenComplete((result, error) -> {
            Timings.record("command round trip moveToken", begun);
            if (error != null || result == null) {
                channels().sendTo(client.ctx, reject(cmdId, "failed", tokenId, moveMapKey));
            } else if (result.ok()) {
                channels().sendTo(client.ctx, messageJson(new ServerMessage.Ack(cmdId, seq(client))));
                relayTokenMove(client, tokenId, x, y, moveMapKey);
            } else {
                channels().sendTo(client.ctx, reject(cmdId, result.reason(), tokenId, result.x(), result.y(), moveMapKey));
            }
        });
    }

    private String lockedChannelKey(OnlineClient client) {
        synchronized (lock) {
            return channelKey(client);
        }
    }

    /**
     * Forwards an accepted move to the other browser connections on the same map at once instead of waiting for the
     * next published delta. Only tokens in the published player state are relayed, so hidden tokens never leak; the
     * authoritative position still arrives with the next delta.
     */
    private void relayTokenMove(OnlineClient sender, String tokenId, double x, double y, String moveMapKey) {
        synchronized (lock) {
            MapChannel channel = moveMapKey == null ? null : channels.get(moveMapKey);
            if (channel == null) {
                return;
            }
            boolean published = false;
            for (JsonNode token : channel.current.path("tokens")) {
                if (tokenId.equals(token.path("id").asText())) {
                    published = true;
                    break;
                }
            }
            if (!published) {
                return;
            }
            String json = messageJson(new ServerMessage.TokenMoved(channel.key, tokenId, x, y));
            for (OnlineClient other : channels().clients.values()) {
                if (other != sender && channel.key.equals(channelKey(other))) {
                    channels().sendLatestTo(other.ctx, moveMapKey.length() + ":" + moveMapKey + tokenId, json);
                }
            }
        }
    }

    private String reject(String cmdId, String reason, String tokenId) {
        return reject(cmdId, reason, tokenId, Double.NaN, Double.NaN, null);
    }

    private String reject(String cmdId, String reason, String tokenId, String mapKey) {
        return reject(cmdId, reason, tokenId, Double.NaN, Double.NaN, mapKey);
    }

    private String reject(String cmdId, String reason, String tokenId, double hostX, double hostY, String mapKey) {
        ServerMessage.Reject.Token position = null;
        if (tokenId != null && Double.isFinite(hostX) && Double.isFinite(hostY)) {
            position = new ServerMessage.Reject.Token(tokenId, hostX, hostY);
        } else if (tokenId != null) {
            synchronized (lock) {
                MapChannel channel = mapKey == null ? null : channels.get(mapKey);
                if (channel != null) {
                    for (JsonNode token : channel.current.path("tokens")) {
                        if (tokenId.equals(token.path("id").asText()))
                            position = new ServerMessage.Reject.Token(tokenId, token.path("x").asDouble(), token.path("y").asDouble());
                    }
                }
            }
        }
        return messageJson(new ServerMessage.Reject(cmdId, reason, position));
    }

    void onFogExplored(OnlineClient client, JsonNode msg) {
        Campaign c = campaign();
        String mapId = msg.path("mapId").asText("");
        String levelId = msg.path("levelId").asText("");
        if (c == null || !CampaignStore.safeId(mapId) || !CampaignStore.safeId(levelId)) {
            return;
        }
        BitSet cells = decodeBits(msg.path("cells").asText(""));
        if (cells == null || cells.isEmpty()) {
            return;
        }
        try {
            store.mergeFog(c.getId(), client.playerId, mapId, levelId, cells);
        } catch (IOException e) {
            // Fog memory is best effort; the client keeps its own copy for the session.
            LOG.warn("Could not store the fog memory of player " + client.playerId, e);
        }
    }

    void onResync(OnlineClient client, long lastSeq) {
        synchronized (lock) {
            MapChannel channel = channelOf(client);
            if (channel == null) {
                return;
            }
            long seq = channel.seq;
            if (lastSeq == seq) {
                return;
            }
            long first = lastSeq + 1;
            boolean contiguous = lastSeq > 0 && lastSeq < seq && !channel.logSeqs.isEmpty()
                    && channel.logSeqs.peekFirst()[0] <= first;
            if (!contiguous) {
                channels().sendTo(client.ctx, snapshotJson(client));
                return;
            }
            Iterator<long[]> s = channel.logSeqs.iterator();
            Iterator<String> j = channel.logJson.iterator();
            while (s.hasNext()) {
                long n = s.next()[0];
                String json = j.next();
                if (n >= first) {
                    channels().sendTo(client.ctx, json);
                }
            }
        }
    }

    String resyncSnapshot(String sessionId) {
        synchronized (lock) {
            OnlineClient client = channels().clients.get(sessionId);
            return client == null || channelOf(client) == null ? null : snapshotJson(client);
        }
    }

    static String encodeBits(BitSet bits) {
        byte[] raw = bits.toByteArray();
        Deflater deflater = new Deflater(Deflater.BEST_SPEED);
        deflater.setInput(raw);
        deflater.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        while (!deflater.finished()) {
            out.write(buffer, 0, deflater.deflate(buffer));
        }
        deflater.end();
        return Base64.getEncoder().encodeToString(out.toByteArray());
    }

    static BitSet decodeBits(String encoded) {
        if (encoded == null || encoded.isEmpty()) {
            return new BitSet();
        }
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(Base64.getDecoder().decode(encoded));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            while (!inflater.finished()) {
                int n = inflater.inflate(buffer);
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
                    break;
                }
                out.write(buffer, 0, n);
                if (out.size() > MAX_FOG_BYTES) {
                    return null;
                }
            }
            return BitSet.valueOf(out.toByteArray());
        } catch (IllegalArgumentException | DataFormatException e) {
            return null;
        } finally {
            inflater.end();
        }
    }
}
