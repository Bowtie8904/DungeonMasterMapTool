package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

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
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;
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
 * take it again for their reply.
 */
final class MapPublisher extends SessionService {
    private static final List<String> DIFF_CATEGORIES = List.of("images", "walls", "doors", "lights", "lighting",
            "weather", "dmFog", "fogGrid", "actors", "grid", "overlays", "texts", "view", "pings", "indoor",
            "effectTextures", "penWidthCells", "fear", "countdowns");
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

    MapPublisher(SessionContext session) {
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
            ObjectNode message = audio.deepCopy();
            message.put("type", "audio");
            audioJson = message.toString();
            session.channels.broadcast(audioJson);
        }
    }

    void setPaused(boolean paused) {
        synchronized (lock) {
            this.paused = paused;
            for (MapChannel channel : channels.values()) channel.current.put("paused", paused);
            session.channels.broadcast("{\"type\":\"pause\",\"paused\":" + paused + "}");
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

    /** True when players can currently see the given map, so DM measurements on it are shared. */
    boolean isPublished(String mapKey) {
        synchronized (lock) {
            return mapKey != null && channels.containsKey(mapKey);
        }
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
        synchronized (lock) {
            if (!states.containsKey(defaultKey)) throw new IllegalArgumentException("The default map must be published.");
            Map<OnlineClient, String> before = new HashMap<>();
            for (OnlineClient client : session.channels.clients.values()) before.put(client, channelKey(client));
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
            for (OnlineClient client : session.channels.clients.values()) {
                if (!Objects.equals(before.get(client), channelKey(client))) moved.add(client);
            }
            for (var entry : states.entrySet()) {
                MapChannel channel = channels.get(entry.getKey());
                if (!created.contains(channel)) publishDelta(channel, entry.getValue(), moved);
            }
            for (OnlineClient client : moved) {
                session.channels.sendTo(client.ctx, snapshotJson(client));
                session.channels.sendTo(client.ctx, measurementsJson(channelOf(client)));
            }
            if (measurementsChanged) host.measurementsChanged();
        }
    }

    /** Applies a campaign-wide change (fear, countdowns) to every published map. */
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
        ObjectNode delta = MAPPER.createObjectNode();
        delta.put("type", "delta").put("seq", channel.seq);
        delta.set("ops", ops);
        String json = delta.toString();
        channel.logSeqs.addLast(new long[]{channel.seq});
        channel.logJson.addLast(json);
        while (channel.logJson.size() > Math.max(1, config.changeLogSize())) {
            channel.logSeqs.removeFirst();
            channel.logJson.removeFirst();
        }
        for (OnlineClient client : session.channels.clients.values()) {
            if (!excluded.contains(client) && channel.key.equals(channelKey(client))) session.channels.sendTo(client.ctx, json);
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
        for (OnlineClient client : session.channels.clients.values()) {
            if (channel.key.equals(channelKey(client))) session.channels.sendTo(client.ctx, json);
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
        ObjectNode message = MAPPER.createObjectNode();
        message.put("type", "snapshot").put("seq", channel.seq);
        message.set("state", state);
        return message.toString();
    }

    /** Measurements on the DM's open map; empty while no players are on it. */
    List<OnlineMeasurement> measurements() {
        synchronized (lock) {
            MapChannel channel = channels.get(dmMapKey);
            return channel == null ? List.of() : List.copyOf(channel.measurements.values());
        }
    }

    /** DM edits bypass player ownership, but still target only the DM's open map. */
    void dmMeasurement(OnlineMeasurement value, boolean delete) {
        synchronized (lock) {
            MapChannel channel = channels.get(dmMapKey);
            if (channel == null || !channel.measurements.containsKey(value.id())) return;
            if (delete) channel.measurements.remove(value.id());
            else channel.measurements.put(value.id(), value);
            publishMeasurements(channel);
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
        ObjectNode out = MAPPER.createObjectNode().put("type", "measurements")
                .put("mapKey", channel == null ? null : channel.key);
        out.set("items", MAPPER.valueToTree(channel == null ? List.of() : channel.measurements.values()));
        return out.toString();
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
                host.measurementsChanged();
            } catch (IllegalArgumentException ex) {
                session.channels.sendTo(client.ctx, reject(cmdId, ex.getMessage(), null));
                session.channels.sendTo(client.ctx, measurementsJson(channel));
            }
        }
    }

    void onCommand(OnlineClient client, JsonNode msg) {
        String cmdId = msg.path("cmdId").asText("");
        if ("mapPing".equals(msg.path("kind").asText())) {
            double x = msg.path("x").asDouble(Double.NaN);
            double y = msg.path("y").asDouble(Double.NaN);
            if (paused || !msg.path("x").isNumber() || !msg.path("y").isNumber()
                    || !Double.isFinite(x) || !Double.isFinite(y)
                    || !msg.path("mapId").isTextual() || msg.path("mapId").asText().isBlank()
                    || !msg.path("levelId").isTextual() || msg.path("levelId").asText().isBlank()) {
                session.channels.sendTo(client.ctx, reject(cmdId, paused ? "paused" : "Invalid or unsupported map ping", null));
                return;
            }
            host.mapPing(client.playerId, msg.path("mapId").asText(), msg.path("levelId").asText(), x, y)
                    .orTimeout(5, TimeUnit.SECONDS).whenComplete((result, error) -> {
                        if (error != null || result == null || !result.ok()) {
                            session.channels.sendTo(client.ctx, reject(cmdId, error != null || result == null ? "Map ping failed" : result.reason(), null));
                        } else {
                            session.channels.sendTo(client.ctx, MAPPER.createObjectNode().put("type", "ack").put("cmdId", cmdId).put("seq", seq(client)).toString());
                        }
                    });
            return;
        }
        if ("setTokenCondition".equals(msg.path("kind").asText())) {
            String tokenId = msg.path("tokenId").asText("");
            String type = msg.path("condition").path("type").asText("");
            String name = msg.path("condition").path("name").asText("");
            String conditionId = msg.path("condition").path("id").asText("");
            String iconId = msg.path("condition").path("iconId").asText(null);
            boolean enabled = msg.path("enabled").asBoolean(false);
            if (paused || tokenId.isBlank()
                    || msg.path("condition").isMissingNode() || msg.path("condition").isNull()
                    || !msg.path("mapId").isTextual() || msg.path("mapId").asText().isBlank()
                    || !msg.path("levelId").isTextual() || msg.path("levelId").asText().isBlank()
                    || !msg.path("enabled").isBoolean()) {
                session.channels.sendTo(client.ctx, reject(cmdId, paused ? "paused" : "Invalid or unsupported token condition", null));
                return;
            }
            host.setTokenCondition(client.playerId, tokenId, msg.path("mapId").asText(),
                    msg.path("levelId").asText(), type, name, conditionId, iconId, enabled)
                    .orTimeout(5, TimeUnit.SECONDS).whenComplete((result, error) -> {
                        if (error != null || result == null || !result.ok()) {
                            session.channels.sendTo(client.ctx, reject(cmdId,
                                    error != null || result == null ? "Condition update failed" : result.reason(), null));
                        } else {
                            session.channels.sendTo(client.ctx, MAPPER.createObjectNode().put("type", "ack")
                                    .put("cmdId", cmdId).put("seq", seq(client)).toString());
                        }
                    });
            return;
        }
        if ("togglePortal".equals(msg.path("kind").asText())) {
            if (paused
                    || !msg.path("id").isTextual() || msg.path("id").asText().isBlank()
                    || !msg.path("mapId").isTextual() || msg.path("mapId").asText().isBlank()
                    || !msg.path("levelId").isTextual() || msg.path("levelId").asText().isBlank()) {
                session.channels.sendTo(client.ctx, reject(cmdId, paused ? "paused" : "Invalid or unsupported portal interaction", null));
                return;
            }
            host.togglePortal(client.playerId, msg.path("id").asText(), msg.path("mapId").asText(), msg.path("levelId").asText())
                    .orTimeout(5, TimeUnit.SECONDS).whenComplete((result, error) -> {
                        if (error != null || result == null || !result.ok()) {
                            session.channels.sendTo(client.ctx, reject(cmdId, error != null || result == null ? "Portal interaction failed" : result.reason(), null));
                        } else {
                            session.channels.sendTo(client.ctx, MAPPER.createObjectNode().put("type", "ack").put("cmdId", cmdId).put("seq", seq(client)).toString());
                        }
                    });
            return;
        }
        if ("rotateToken".equals(msg.path("kind").asText())) {
            String tokenId = msg.path("tokenId").asText("");
            double rotation = msg.path("rotationDeg").asDouble(Double.NaN);
            if (paused || tokenId.isEmpty() || !msg.path("rotationDeg").isNumber()
                    || !Double.isFinite(rotation) || msg.path("mapId").asText("").isEmpty()
                    || msg.path("levelId").asText("").isEmpty()) {
                session.channels.sendTo(client.ctx, reject(cmdId, paused ? "paused" : "Invalid or unsupported token rotation", null));
                return;
            }
            host.rotateToken(client.playerId, tokenId, msg.path("mapId").asText(), msg.path("levelId").asText(), rotation)
                    .orTimeout(5, TimeUnit.SECONDS).whenComplete((result, error) -> {
                        if (error != null || result == null || !result.ok()) {
                            session.channels.sendTo(client.ctx, reject(cmdId, error != null || result == null ? "Rotation failed" : result.reason(), null));
                        } else {
                            session.channels.sendTo(client.ctx, MAPPER.createObjectNode().put("type", "ack").put("cmdId", cmdId).put("seq", seq(client)).toString());
                        }
                    });
            return;
        }
        if ("drawing".equals(msg.path("kind").asText())) {
            if (paused) {
                session.channels.sendTo(client.ctx, reject(cmdId, "paused", null));
                return;
            }
            host.editDrawing(client.playerId, msg).orTimeout(5, TimeUnit.SECONDS).whenComplete((result, error) -> {
                if (error != null || result == null || !result.ok()) {
                    session.channels.sendTo(client.ctx, reject(cmdId, error != null || result == null ? "Drawing failed" : result.reason(), null));
                } else {
                    session.channels.sendTo(client.ctx, MAPPER.createObjectNode().put("type", "ack").put("cmdId", cmdId).put("seq", seq(client)).toString());
                }
            });
            return;
        }
        if (!"moveToken".equals(msg.path("kind").asText())) {
            session.channels.sendTo(client.ctx, reject(cmdId, "unknown command", null));
            return;
        }
        String tokenId = msg.path("tokenId").asText("");
        double x = msg.path("x").asDouble(Double.NaN);
        double y = msg.path("y").asDouble(Double.NaN);
        String moveMapKey = lockedChannelKey(client);
        if (paused) {
            session.channels.sendTo(client.ctx, reject(cmdId, "paused", tokenId, moveMapKey));
            return;
        }
        if (tokenId.isEmpty() || !Double.isFinite(x) || !Double.isFinite(y)) {
            session.channels.sendTo(client.ctx, reject(cmdId, "invalid", tokenId, moveMapKey));
            return;
        }
        if (moveMapKey == null || msg.has("mapKey") && (!msg.path("mapKey").isTextual()
                || !Objects.equals(moveMapKey, msg.path("mapKey").asText()))) {
            session.channels.sendTo(client.ctx, reject(cmdId, "Map changed", null));
            return;
        }
        host.moveToken(client.playerId, tokenId, x, y, moveMapKey).orTimeout(5, TimeUnit.SECONDS).whenComplete((result, error) -> {
            if (error != null || result == null) {
                session.channels.sendTo(client.ctx, reject(cmdId, "failed", tokenId, moveMapKey));
            } else if (result.ok()) {
                ObjectNode ack = MAPPER.createObjectNode();
                ack.put("type", "ack").put("cmdId", cmdId).put("seq", seq(client));
                session.channels.sendTo(client.ctx, ack.toString());
                relayTokenMove(client, tokenId, x, y, moveMapKey);
            } else {
                session.channels.sendTo(client.ctx, reject(cmdId, result.reason(), tokenId, result.x(), result.y(), moveMapKey));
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
            String json = MAPPER.createObjectNode().put("type", "tokenMoved").put("mapKey", channel.key)
                    .put("id", tokenId).put("x", x).put("y", y).toString();
            for (OnlineClient other : session.channels.clients.values()) {
                if (other != sender && channel.key.equals(channelKey(other))) {
                    session.channels.sendLatestTo(other.ctx, moveMapKey.length() + ":" + moveMapKey + tokenId, json);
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
        ObjectNode out = MAPPER.createObjectNode();
        out.put("type", "reject").put("cmdId", cmdId).put("reason", reason);
        if (tokenId != null && Double.isFinite(hostX) && Double.isFinite(hostY)) {
            ObjectNode state = MAPPER.createObjectNode();
            state.put("id", tokenId).put("x", hostX).put("y", hostY);
            out.set("token", state);
        } else if (tokenId != null) {
            ObjectNode state = null;
            synchronized (lock) {
                MapChannel channel = mapKey == null ? null : channels.get(mapKey);
                if (channel != null) {
                    for (JsonNode token : channel.current.path("tokens")) {
                        if (tokenId.equals(token.path("id").asText())) {
                            state = MAPPER.createObjectNode();
                            state.put("id", tokenId).put("x", token.path("x").asDouble()).put("y", token.path("y").asDouble());
                        }
                    }
                }
            }
            if (state != null) {
                out.set("token", state);
            }
        }
        return out.toString();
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
            LOG.log(Level.WARNING, "Could not store the fog memory of player " + client.playerId, e);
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
                session.channels.sendTo(client.ctx, snapshotJson(client));
                return;
            }
            Iterator<long[]> s = channel.logSeqs.iterator();
            Iterator<String> j = channel.logJson.iterator();
            while (s.hasNext()) {
                long n = s.next()[0];
                String json = j.next();
                if (n >= first) {
                    session.channels.sendTo(client.ctx, json);
                }
            }
        }
    }

    String resyncSnapshot(String sessionId) {
        synchronized (lock) {
            OnlineClient client = session.channels.clients.get(sessionId);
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
