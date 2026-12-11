package dmmt.online;

import dmmt.log.Log;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.dice.DiceDesigns;
import dmmt.online.protocol.ServerMessage;
import io.javalin.Javalin;
import io.javalin.http.Context;
import jakarta.servlet.http.HttpServletRequest;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Who may use the server: player login with rate limiting and session cookies, the short reservation a login holds until
 * its socket connects, the DM's local-only capabilities (sheet grants, the chat page and the compendium window), player
 * preferences, kicks and disconnects, and the roster with each player's ping.
 *
 * <p>Locking: {@link #loginClaims}, {@link #publishedRosterPing} and {@link #pingCounter} are guarded by the shared lock.
 * {@link #sessions} and {@link #dmSheetGrants} are concurrent maps whose compound updates happen under the lock;
 * {@link #dmChatToken} and {@link #loginReservationMillis} are volatile. The login handler runs without the lock and
 * takes it only for its claim check, so a slow password hash never blocks the game.
 */
final class PlayerSessions extends SessionService {
    final LoginRateLimiter limiter;
    private final SecureRandom secureRandom = new SecureRandom();
    private final String dmCompendiumToken = UUID.randomUUID() + "-" + UUID.randomUUID();

    // Concurrent map; compound updates happen under the shared lock.
    final Map<String, String> sessions = new ConcurrentHashMap<>();

    // Guarded by the shared lock (handleLogin, onConnect, onDisconnect, kick, stop).
    final Map<String, LoginClaim> loginClaims = new HashMap<>();

    /** How long an unconnected login keeps its player reserved; volatile, tests shorten it instead of waiting the full time. */
    volatile long loginReservationMillis = LOGIN_RESERVATION_MILLIS;

    // Guarded by the shared lock.
    private final Map<String, Long> publishedRosterPing = new HashMap<>();

    // Concurrent map; grants are created and revoked under the shared lock.
    final Map<String, DmSheetGrant> dmSheetGrants = new ConcurrentHashMap<>();

    /**
     * The DM's own chat page (docs/DM_CHAT.md). One random token per hosting session, created on start and
     * dropped on stop; only loopback connections that present it are accepted. Its connections are kept apart from
     * {@link ClientChannels#clients}: they are no player, so they never count for the roster, {@code maxPlayers} or login claims.
     * Volatile: set when hosting starts, cleared by stop().
     */
    volatile String dmChatToken;

    // Guarded by the shared lock (pingClients).
    private long pingCounter;
    static final long LOGIN_RESERVATION_MILLIS = 30_000;
    static final long PING_INTERVAL_SECONDS = 3;

    PlayerSessions(ServerContext session) {
        super(session);
        limiter = new LoginRateLimiter(config.loginMaxFailures(), config.loginLockoutSeconds() * 1000L);
    }

    @Override
    void registerRoutes(Javalin app) {
        app.get("/api/session", this::handleSession);
        app.post("/api/login", this::handleLogin);
        app.post("/api/logout", this::handleLogout);
        app.get("/api/preferences", ctx -> handlePreferences(ctx, false));
        app.put("/api/preferences", ctx -> handlePreferences(ctx, true));
        app.post("/api/client-log", this::handleClientLog);
        app.post("/api/client-actions", this::handleClientActions);
        app.post("/api/client-timings", this::handleClientTimings);
    }

    /** Buttons a page may report per minute; a page that reports more is cut off until the next minute. */
    static final int CLIENT_ACTIONS_PER_MINUTE = 120;

    /**
     * Who sent a request, by name: the logged-in player's name, "DM (sheet of <character>)" for the DM's view of a
     * character sheet, "DM" for the DM chat page; {@code null} when the request carries none of these.
     */
    String requesterName(Context ctx) {
        String playerId = playerOf(ctx.cookie(OnlineProtocol.COOKIE));
        if (playerId != null) return playerName(playerId);
        String authorization = ctx.header("Authorization");
        if (authorization == null || !authorization.startsWith("Bearer ")) return null;
        String bearer = authorization.substring(7);
        String address = ctx.req().getRemoteAddr();
        DmSheetGrant grant = dmSheetGrant(address, bearer);
        if (grant != null) return "DM (sheet of " + actorName(grant.actorId()) + ")";
        return dmChatAuthorized(address, bearer) ? "DM" : null;
    }

    /** A player's name for log lines; the id only when the player is no longer in the campaign. */
    String playerName(String playerId) {
        Campaign c = campaign();
        Campaign.Player player = c == null || playerId == null ? null : c.player(playerId);
        return player == null ? String.valueOf(playerId) : player.getName();
    }

    /** A character's name for log lines; the id only when the character is no longer in the campaign. */
    String actorName(String actorId) {
        Campaign c = campaign();
        Campaign.Actor actor = c == null || actorId == null ? null : c.actor(actorId);
        return actor == null ? String.valueOf(actorId) : actor.getName();
    }

    /** Counts one more line from {@code key} in its current minute; false when the key is over {@code limit}. */
    private boolean withinClientLimit(String key, int limit) {
        long now = System.currentTimeMillis();
        if (clientLogWindows.size() > 1000) clientLogWindows.values().removeIf(window -> now - window[0] > 60_000);
        long[] window = clientLogWindows.computeIfAbsent(key, k -> new long[] {now, 0});
        synchronized (window) {
            if (now - window[0] > 60_000) {
                window[0] = now;
                window[1] = 0;
            }
            if (++window[1] <= limit) return true;
            if (window[1] == limit + 1)
                LOG.warn("{}: more than {} browser reports this minute; dropping the rest", key, limit);
            return false;
        }
    }

    /**
     * The buttons a player pressed in the browser ({@code {page, actions: [{label, context}]}}, sent in small batches),
     * logged one line each so the host log shows who did what. Fire and forget for the page.
     */
    void handleClientActions(Context ctx) {
        String who = requesterName(ctx);
        if (who == null) {
            ctx.status(401);
            return;
        }
        JsonNode body;
        try {
            body = MAPPER.readTree(ctx.body());
        } catch (IOException e) {
            ctx.status(400);
            return;
        }
        String page = Log.clean(body.path("page").asText(""), 40);
        for (JsonNode action : body.path("actions")) {
            if (!withinClientLimit("actions:" + who, CLIENT_ACTIONS_PER_MINUTE)) {
                ctx.status(429);
                return;
            }
            String label = Log.clean(action.path("label").asText(""), 80);
            String context = Log.clean(action.path("context").asText(""), 80);
            if (label.isBlank()) continue;
            if (context.isBlank()) LOG.info("{} pressed '{}' ({})", who, label, page);
            else LOG.info("{} pressed '{}' in {} ({})", who, label, context, page);
        }
        ctx.status(204);
    }

    /** Client log lines a page may send per minute; more are dropped, so a page in an error loop cannot flood the log. */
    static final int CLIENT_LOG_LINES_PER_MINUTE = 30;
    /** Per page source: the start of its current minute and the lines it sent in it. */
    private final Map<String, long[]> clientLogWindows = new ConcurrentHashMap<>();

    /**
     * A warning or error a page reported ({@code {level, message, page}}), written to the host log so the DM sees what
     * went wrong in a player's browser. Accepted from logged-in players and the DM's sheet and chat pages; fire and forget
     * for the page (204, or 429 when it sent too much).
     */
    void handleClientLog(Context ctx) {
        String source = requesterName(ctx);
        if (source == null) {
            ctx.status(401);
            return;
        }
        if (!withinClientLimit("log:" + source, CLIENT_LOG_LINES_PER_MINUTE)) {
            ctx.status(429);
            return;
        }
        JsonNode body;
        try {
            body = MAPPER.readTree(ctx.body());
        } catch (IOException e) {
            ctx.status(400);
            return;
        }
        String message = Log.clean(body.path("message").asText(""), 1000);
        String page = Log.clean(body.path("page").asText(""), 120);
        if ("error".equals(body.path("level").asText())) LOG.error("Client error ({}, {}): {}", source, page, message);
        else LOG.warn("Client warning ({}, {}): {}", source, page, message);
        ctx.status(204);
    }

    /** Timing reports a page may send per minute (it sends about one). */
    static final int CLIENT_TIMINGS_PER_MINUTE = 3;

    /**
     * A page's timings of the last minute ({@code client-timings.ts}: main-thread stalls, server messages, sheet commits),
     * logged at INFO as one block next to the host's own timings. Fire and forget for the page (204, or 429).
     */
    void handleClientTimings(Context ctx) {
        String source = requesterName(ctx);
        if (source == null) {
            ctx.status(401);
            return;
        }
        if (!withinClientLimit("timings:" + source, CLIENT_TIMINGS_PER_MINUTE)) {
            ctx.status(429);
            return;
        }
        JsonNode body;
        try {
            body = MAPPER.readTree(ctx.body());
        } catch (IOException e) {
            ctx.status(400);
            return;
        }
        LOG.info("{}", clientTimingsText(source, body));
        ctx.status(204);
    }

    /** The log block of a page's timing report: one line per operation (count, avg, max, total ms), then the slowest samples. */
    static String clientTimingsText(String source, JsonNode body) {
        StringBuilder out = new StringBuilder("Browser timings of ").append(source).append(" (")
                .append(Log.clean(body.path("page").asText(""), 40)).append("), last ").append(body.path("seconds").asLong())
                .append(" s (count, avg, max, total ms):");
        var ops = new java.util.TreeMap<String, JsonNode>();
        body.path("ops").fields().forEachRemaining(entry -> {
            if (ops.size() < 60) ops.put(Log.clean(entry.getKey(), 60), entry.getValue());
        });
        for (var entry : ops.entrySet()) {
            long count = Math.max(1, entry.getValue().path("count").asLong());
            long total = entry.getValue().path("total").asLong();
            out.append(System.lineSeparator()).append("  ").append(entry.getKey()).append(": ").append(count).append(", ")
                    .append(String.format(Locale.ROOT, "%.1f", (double) total / count)).append(", ")
                    .append(entry.getValue().path("max").asLong()).append(", ").append(total);
        }
        StringBuilder slow = new StringBuilder();
        int listed = 0;
        for (JsonNode sample : body.path("slow")) {
            if (listed++ == 10) break;
            if (!slow.isEmpty()) slow.append(", ");
            slow.append(Log.clean(sample.path("name").asText(""), 60)).append(' ').append(sample.path("ms").asLong()).append(" ms");
        }
        if (!slow.isEmpty()) out.append(System.lineSeparator()).append("  slowest: ").append(slow);
        return out.toString();
    }

    record LoginClaim(String token, long expiresAt) {
    }

    record DmSheetGrant(String actorId, String ownerId) { }

    String dmSheetUrl(String actorId) {
        synchronized (lock) {
            Campaign.Actor actor = campaign() == null ? null : campaign().actor(actorId);
            if (!server().isRunning() || actor == null || campaign().player(actor.getOwnerId()) == null)
                throw new IllegalArgumentException("Start hosting this actor's campaign and assign it to a player before opening its sheet.");
            String token = UUID.randomUUID().toString();
            dmSheetGrants.put(token, new DmSheetGrant(actorId, actor.getOwnerId()));
            return "http://127.0.0.1:" + server().port() + "/sheet/" + actorId + "?dm-sheet=1#" + token;
        }
    }

    void revokeDmSheet(String url) {
        synchronized (lock) {
            String token = URI.create(url).getFragment();
            DmSheetGrant grant = dmSheetGrants.remove(token);
            if (grant == null) return;
            for (OnlineClient client : new ArrayList<>(channels().clients.values()))
                if (token.equals(client.dmToken)) channels().closeAfterFlush(client.ctx, 1001, "DM sheet closed");
        }
    }

    DmSheetGrant dmSheetGrant(String address, String token) {
        if (!("127.0.0.1".equals(address) || "::1".equals(address) || "0:0:0:0:0:0:0:1".equals(address)))
            return null;
        DmSheetGrant grant = token == null ? null : dmSheetGrants.get(token);
        Campaign.Actor actor = grant == null || campaign() == null ? null : campaign().actor(grant.actorId());
        return actor != null && grant.ownerId().equals(actor.getOwnerId())
                && campaign().player(grant.ownerId()) != null ? grant : null;
    }

    /** A local-only capability for the DM's embedded chat page; never include this URL in invite links or snapshots. */
    String dmChatUrl() {
        String token = dmChatToken;
        if (!server().isRunning() || token == null) throw new IllegalStateException("Start hosting a campaign before opening the chat.");
        return "http://127.0.0.1:" + server().port() + "/?dm-chat=1#" + token;
    }

    /** The DM's party inventory page, authorized by the DM chat token; local-only like {@link #dmChatUrl()}. */
    String dmPartyInventoryUrl() {
        String token = dmChatToken;
        if (!server().isRunning() || token == null) throw new IllegalStateException("Start hosting a campaign before opening the party inventory.");
        return "http://127.0.0.1:" + server().port() + "/?dm-party=1#" + token;
    }

    /**
     * The DM's Apply damage page for one player damage roll ({@code roll}: the page's JSON request), authorized by the DM
     * chat token; local-only like {@link #dmChatUrl()}.
     */
    String dmApplyDamageUrl(String roll) {
        String token = dmChatToken;
        if (!server().isRunning() || token == null) throw new IllegalStateException("Start hosting a campaign before applying damage.");
        return "http://127.0.0.1:" + server().port() + "/?dm-damage=1&roll="
                + java.net.URLEncoder.encode(roll, java.nio.charset.StandardCharsets.UTF_8) + "#" + token;
    }

    String dmPresetsUrl() {
        String token = dmChatToken;
        if (!server().isRunning() || token == null) throw new IllegalStateException("Start hosting a campaign before opening the dice presets.");
        return "http://127.0.0.1:" + server().port() + "/?dm-presets=1#" + token;
    }

    /** Whether a connection from {@code address} presenting {@code token} is the hosting DM's chat page. */
    boolean dmChatAuthorized(String address, String token) {
        String expected = dmChatToken;
        if (expected == null || token == null || address == null) return false;
        if (!("127.0.0.1".equals(address) || "::1".equals(address) || "0:0:0:0:0:0:0:1".equals(address))) return false;
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8));
    }

    boolean isDmChat(Context ctx) {
        String authorization = ctx.header("Authorization");
        return authorization != null && authorization.startsWith("Bearer ")
                && dmChatAuthorized(ctx.req().getRemoteAddr(), authorization.substring(7));
    }

    String newDmChatToken() {
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Sends an application-level ping; the browser answers with {@code pong} so the DM sees each player's latency. */
    void pingClients() {
        synchronized (lock) {
            for (OnlineClient client : channels().clients.values()) {
                long id = ++pingCounter;
                client.pingId = id;
                client.pingSentNanos = System.nanoTime();
                channels().sendTo(client.ctx, messageJson(new ServerMessage.Ping(id)));
            }
            // Keeps the DM chat page's socket from idling out; it needs no answer.
            channels().sendToDmChat(messageJson(new ServerMessage.Ping(0)));
        }
    }

    void onPong(OnlineClient client, long id) {
        synchronized (lock) {
            if (id != 0 && id == client.pingId && client.pingSentNanos != 0) {
                client.rttMs = Math.max(0, (System.nanoTime() - client.pingSentNanos) / 1_000_000L);
                client.pingSentNanos = 0;
                publishRosterIfPingChanged();
            }
        }
    }

    /** A local-only capability for the embedded DM window; never include this URL in invite links or snapshots. */
    String dmCompendiumUrl() {
        if (!server().isRunning()) throw new IllegalStateException("Start hosting a campaign before opening the compendium.");
        return "http://127.0.0.1:" + server().port() + "/?dm-compendium=1#" + dmCompendiumToken;
    }

    boolean isDmCompendium(Context ctx) {
        String address = ctx.req().getRemoteAddr();
        return ("127.0.0.1".equals(address) || "::1".equals(address)
                || "0:0:0:0:0:0:0:1".equals(address))
                && ("Bearer " + dmCompendiumToken).equals(ctx.header("Authorization"));
    }

    boolean requireDmCompendium(Context ctx) {
        if (isDmCompendium(ctx)) return true;
        json(ctx, 403, errorBody("Only the hosting DM can use this compendium control."));
        return false;
    }

    List<OnlineSessionServer.RosterEntry> roster() {
        Map<String, long[]> stats = new LinkedHashMap<>();
        Map<String, String> names = new HashMap<>();
        for (OnlineClient client : channels().clients.values()) {
            if (client.dmActorId != null) continue;
            long[] s = stats.computeIfAbsent(client.playerId, k -> new long[]{0, -1});
            s[0]++;
            if (client.rttMs >= 0 && (s[1] < 0 || client.rttMs < s[1])) {
                s[1] = client.rttMs;
            }
            names.put(client.playerId, client.playerName);
        }
        List<OnlineSessionServer.RosterEntry> result = new ArrayList<>();
        stats.forEach((id, s) -> {
            Campaign.Player player = campaign().player(id);
            if (player != null) {
                Campaign.Actor actor = chat().chatActor(id);
                result.add(new OnlineSessionServer.RosterEntry(id, names.get(id), (int) s[0], s[1],
                        actor == null ? "" : actor.getName(), player.getColor(), rosterPronouns(actor)));
            }
        });
        return result;
    }

    private String rosterPronouns(Campaign.Actor actor) {
        if (actor == null) return "";
        try {
            String stored = store.loadSheet(campaign().getId(), actor.getId());
            return stored == null ? "" : sheetPronouns(MAPPER.readTree(stored));
        } catch (IOException e) {
            LOG.warn("Could not read pronouns for actor " + actor.getId(), e);
            return "";
        }
    }

    static String sheetPronouns(JsonNode sheet) {
        if (sheet == null) return "";
        JsonNode description = sheet.path("description").path("Pronouns");
        String background = description.isTextual() ? description.asText() : "";
        if (!background.isBlank()) return background;
        JsonNode pronouns = sheet.path("pronouns");
        String value = pronouns.isTextual() ? pronouns.asText() : "";
        return value.isBlank() ? "" : value;
    }

    void publishRoster() {
        synchronized (lock) {
            List<OnlineSessionServer.RosterEntry> entries = roster();
            String roster = messageJson(new ServerMessage.Roster(campaign().getDmColor(), entries));
            publishedRosterPing.clear();
            for (OnlineSessionServer.RosterEntry entry : entries) publishedRosterPing.put(entry.playerId(), entry.pingMs());
            channels().broadcast(roster);
            channels().sendToDmChat(roster);
        }
    }

    private void publishRosterIfPingChanged() {
        Map<String, Long> currentPing = new HashMap<>();
        for (OnlineClient connected : channels().clients.values()) {
            if (connected.dmActorId != null) continue;
            currentPing.merge(connected.playerId, connected.rttMs,
                    (before, next) -> before < 0 || next >= 0 && next < before ? next : before);
        }
        for (Map.Entry<String, Long> entry : currentPing.entrySet()) {
            Long previous = publishedRosterPing.get(entry.getKey());
            if (previous == null || rosterPingChanged(previous, entry.getValue())) {
                publishRoster();
                return;
            }
        }
    }

    static boolean rosterPingChanged(long previous, long current) {
        if ((previous < 0) != (current < 0)) return true;
        return previous >= 0 && Math.abs(previous - current) >= 20;
    }

    /** Ends all connections and login sessions of a player (kick, password reset). */
    void kick(String playerId, String reason) {
        synchronized (lock) {
            LOG.info("Ending the connections of {}: {}", playerName(playerId), reason);
            sessions.values().removeIf(playerId::equals);
            loginClaims.remove(playerId);
            for (OnlineClient client : new ArrayList<>(channels().clients.values())) {
                if (client.dmActorId == null && client.playerId.equals(playerId)) {
                    channels().sendTo(client.ctx, messageJson(new ServerMessage.Kicked(reason)));
                    channels().clients.remove(client.ctx.sessionId());
                    channels().closeAfterFlush(client.ctx, 1008, reason);
                }
            }
            host.rosterChanged();
            publishRoster();
        }
    }

    static String cookieValue(String header) {
        if (header == null) {
            return null;
        }
        for (String part : header.split(";")) {
            String trimmed = part.trim();
            if (trimmed.startsWith(OnlineProtocol.COOKIE + "=")) {
                return trimmed.substring(OnlineProtocol.COOKIE.length() + 1);
            }
        }
        return null;
    }

    /** Whether a socket request may connect: a logged-in player, a DM sheet grant or the DM chat page. */
    boolean maySocketConnect(HttpServletRequest request) {
        return playerOf(cookieValue(request.getHeader("Cookie"))) != null
                || dmSheetGrant(request.getRemoteAddr(), request.getParameter("dm-sheet")) != null
                || dmChatAuthorized(request.getRemoteAddr(), request.getParameter("dm-chat"));
    }

    String playerOf(String token) {
        return token == null ? null : sessions.get(token);
    }

    LoginClaim loginClaim(String playerId) {
        LoginClaim claim = loginClaims.get(playerId);
        if (claim != null && claim.expiresAt() <= System.currentTimeMillis()) {
            loginClaims.remove(playerId);
            return null;
        }
        return claim;
    }

    void onDisconnect(String sessionId) {
        onDisconnect(sessionId, -1, null);
    }

    /** A socket closed; {@code status} and {@code reason} are the close frame's (-1 and null when unknown). */
    void onDisconnect(String sessionId, int status, String reason) {
        synchronized (lock) {
            OnlineOutbox outbox = channels().outboxes.remove(sessionId);
            if (outbox != null) outbox.discard();
            if (channels().dmChatClients.remove(sessionId) != null) {
                LOG.info("DM chat connection closed (status {})", status);
                return;
            }
            OnlineClient removed = channels().clients.remove(sessionId);
            // Also after a kick, which removed the connection already.
            diceThrows().disconnected(sessionId);
            if (removed != null) {
                LOG.info("{} disconnected after {}s (status {}{})", removed.logLabel(),
                        (System.currentTimeMillis() - removed.connectedAtMillis) / 1000, status,
                        reason == null || reason.isBlank() ? "" : ", " + reason);
                if (removed.dmActorId != null) return;
                chat().chatActions.disconnect(sessionId).forEach(chat()::toDm);
                if (channels().clients.values().stream().noneMatch(client -> client.dmActorId == null && client.playerId.equals(removed.playerId))) {
                    loginClaims.remove(removed.playerId);
                }
                host.rosterChanged();
                publishRoster();
            }
        }
    }

    void handleSession(Context ctx) {
        synchronized (lock) {
            Campaign c = campaign();
            ObjectNode body = MAPPER.createObjectNode();
            body.put("protocol", OnlineProtocol.VERSION);
            body.put("sessionName", config.sessionName());
            body.put("campaignName", c == null ? "" : c.getName());
            body.put("paused", maps().paused);
            body.put("maxPlayers", config.maxPlayers());
            ArrayNode players = body.putArray("players");
            if (c != null) {
                for (Campaign.Player player : c.getPlayers()) {
                    if (loginClaim(player.getId()) == null) {
                        players.addObject().put("id", player.getId()).put("name", player.getName());
                    }
                }
            }
            ctx.header("Cache-Control", "no-store");
            json(ctx, 200, body);
        }
    }

    /**
     * Address used for login rate limiting. A local tunnel such as cloudflared makes every request arrive from
     * loopback, so the client address Cloudflare reports is trusted only on loopback connections.
     */
    static String loginClientAddress(String remoteAddr, String cfConnectingIp) {
        String remote = remoteAddr == null ? "" : remoteAddr;
        if (!isLoopbackLiteral(remote) || cfConnectingIp == null) {
            return remote;
        }
        String forwarded = cfConnectingIp.strip();
        if (forwarded.isEmpty() || forwarded.length() > 45 || !forwarded.matches("[0-9A-Fa-f:.]+")) {
            return remote;
        }
        return "cf:" + forwarded.toLowerCase(Locale.ROOT);
    }

    private static boolean isLoopbackLiteral(String address) {
        String a = address.startsWith("[") && address.endsWith("]") ? address.substring(1, address.length() - 1) : address;
        return a.startsWith("127.") || a.equals("::1") || a.equals("0:0:0:0:0:0:0:1") || a.startsWith("::ffff:127.");
    }

    void handleLogin(Context ctx) {
        JsonNode body;
        try {
            body = MAPPER.readTree(ctx.body());
        } catch (IOException e) {
            json(ctx, 400, errorBody("Invalid request"));
            return;
        }
        String playerId = body.path("playerId").asText("");
        String password = body.path("password").asText("");
        String ipKey = "ip:" + loginClientAddress(ctx.req().getRemoteAddr(), ctx.header("CF-Connecting-IP"));
        String playerKey = "player:" + playerId;
        long wait = Math.max(limiter.retryAfterSeconds(ipKey), limiter.retryAfterSeconds(playerKey));
        if (wait > 0) {
            ObjectNode out = errorBody("Too many failed attempts");
            out.put("retryAfterSeconds", wait);
            ctx.header("Retry-After", String.valueOf(wait));
            LOG.warn("Refused a login for {} from {}: locked out for {}s after failed attempts", Log.clean(playerName(playerId)),
                    ipKey.substring(3), wait);
            json(ctx, 429, out);
            return;
        }
        Campaign c = campaign();
        Campaign.Player player = c == null ? null : c.player(playerId);
        boolean ok = player != null && PasswordHasher.verify(password, player.getPasswordHash());
        if (!ok) {
            limiter.recordFailure(ipKey);
            limiter.recordFailure(playerKey);
            LOG.warn("Failed login for {} from {}", player == null ? "unknown player " + Log.clean(playerId) : "player '"
                    + player.getName() + "'", ipKey.substring(3));
            json(ctx, 401, errorBody("Wrong player or password"));
            return;
        }
        limiter.recordSuccess(ipKey);
        limiter.recordSuccess(playerKey);
        synchronized (lock) {
            LoginClaim claim = loginClaim(playerId);
            String existingToken = ctx.cookie(OnlineProtocol.COOKIE);
            if (claim != null && !claim.token().equals(existingToken)) {
                LOG.info("Refused a login for player '{}' from {}: the account is already connected", player.getName(),
                        ipKey.substring(3));
                json(ctx, 409, errorBody("This player account is already connected. Choose another player."));
                return;
            }
            String token;
            if (claim != null) {
                token = claim.token();
            } else {
                byte[] raw = new byte[32];
                secureRandom.nextBytes(raw);
                token = HexFormat.of().formatHex(raw);
                sessions.values().removeIf(playerId::equals);
                sessions.put(token, playerId);
            }
            long expiresAt = claim != null && claim.expiresAt() == Long.MAX_VALUE
                    ? Long.MAX_VALUE : System.currentTimeMillis() + loginReservationMillis;
            loginClaims.put(playerId, new LoginClaim(token, expiresAt));
            LOG.info("{} logged in from {}", player.getName(), ipKey.substring(3));
            ctx.header("Set-Cookie", OnlineProtocol.COOKIE + "=" + token + "; Path=/; HttpOnly; SameSite=Strict");
            json(ctx, 200, MAPPER.createObjectNode().put("playerId", player.getId()).put("playerName", player.getName()));
        }
    }

    void handleLogout(Context ctx) {
        synchronized (lock) {
            String token = ctx.cookie(OnlineProtocol.COOKIE);
            String playerId = playerOf(token);
            if (playerId != null) {
                kick(playerId, "Logged out");
            }
            ctx.header("Set-Cookie", OnlineProtocol.COOKIE + "=; Path=/; Max-Age=0; HttpOnly; SameSite=Strict");
            json(ctx, 200, MAPPER.createObjectNode().put("ok", true));
        }
    }

    String requirePlayer(Context ctx) {
        String authorization = ctx.header("Authorization");
        if (authorization != null && authorization.startsWith("Bearer ")) {
            DmSheetGrant grant = dmSheetGrant(ctx.req().getRemoteAddr(), authorization.substring(7));
            if (grant != null) {
                String path = ctx.path();
                if (path.equals("/api/preferences") || path.equals("/api/sheet/" + grant.actorId())
                        || path.equals("/api/sheet/" + grant.actorId() + "/demiplane")
                        || path.equals("/api/actors/" + grant.actorId() + "/artwork")
                        || path.equals("/api/copycat/" + grant.actorId())
                        || path.equals("/api/splendor/" + grant.actorId())
                        || path.equals("/api/death-move/" + grant.actorId())
                        || path.equals("/api/tag-team/options") && grant.actorId().equals(ctx.queryParam("actorId"))
                        || path.equals("/api/party-inventory")
                        || path.startsWith("/api/compendium") || path.equals("/api/texts") || path.startsWith("/a/") || path.startsWith("/t/"))
                    return grant.ownerId();
                if (List.of("/api/feature", "/api/death-move", "/api/death-recovery", "/api/damage-taken",
                        "/api/chat-cards", "/api/roll-reward", "/api/automation/batch", "/api/tag-team",
                        "/api/party-inventory/take", "/api/party-inventory/put").contains(path)) {
                    try {
                        JsonNode body = MAPPER.readTree(ctx.body());
                        if (body != null && grant.actorId().equals(body.path("actorId").asText())) return grant.ownerId();
                    } catch (IOException e) {
                        json(ctx, 400, errorBody("Invalid character sheet request."));
                        return null;
                    }
                }
                json(ctx, 403, errorBody("This DM sheet can only control its own character."));
                return null;
            }
            json(ctx, 403, errorBody("The DM sheet session has expired. Close and reopen it while hosting."));
            return null;
        }
        String playerId = playerOf(ctx.cookie(OnlineProtocol.COOKIE));
        if (playerId == null) {
            json(ctx, 401, errorBody("Login required"));
            return null;
        }
        String path = ctx.path();
        String actorId = null;
        if ("PUT".equals(ctx.method().name()) && (path.startsWith("/api/sheet/") || path.startsWith("/api/actors/"))) {
            actorId = ctx.pathParam("id");
        } else if (List.of("/api/feature", "/api/death-move", "/api/death-recovery", "/api/damage-taken",
                "/api/chat-cards", "/api/roll-reward", "/api/automation/batch", "/api/tag-team",
                "/api/party-inventory/take", "/api/party-inventory/put").contains(path)
                || path.startsWith("/api/chat-cards/") && path.endsWith("/grab")) {
            try {
                JsonNode request = MAPPER.readTree(ctx.body());
                if (request != null) actorId = request.path("actorId").asText(null);
            } catch (IOException e) {
                json(ctx, 400, errorBody("Invalid character request."));
                return null;
            }
        }
        Campaign.Actor actor = campaign() == null ? null : campaign().actor(actorId);
        if (actor != null && actor.isDisabled()) {
            json(ctx, 403, errorBody("This actor is disabled and its sheet is read-only."));
            return null;
        }
        return playerId;
    }

    void handlePreferences(Context ctx, boolean save) {
        synchronized (lock) {
            String playerId = requirePlayer(ctx);
            if (playerId == null) return;
            ctx.header("Cache-Control", "no-store");
            String authorization = ctx.header("Authorization");
            boolean dm = authorization != null && authorization.startsWith("Bearer ");
            Campaign.Player player = dm ? null : campaign().player(playerId);
            if (!dm && player == null) {
                json(ctx, 403, errorBody("The player account is no longer available."));
                return;
            }
            String previous = dm ? campaign().getDmDomainCardView() : player.getDomainCardView();
            DiceDesigns previousDesigns = dm ? null : player.getDiceDesigns();
            Map<String, String> previousBrowser = dm ? null : player.getBrowserSettings();
            if (save) {
                try {
                    // A save names any of domainCardView, diceDesigns and browserSettings (the DM's dice are fixed, and the
                    // DM's pages run on the DM's own computer, so their browser settings stay in that browser).
                    JsonNode request = MAPPER.readTree(ctx.body());
                    JsonNode value = request == null ? null : request.get("domainCardView");
                    JsonNode designs = request == null ? null : request.get("diceDesigns");
                    JsonNode browser = request == null ? null : request.get("browserSettings");
                    if (value == null && designs == null && browser == null || value != null
                            && (!value.isTextual() || !List.of("card", "list").contains(value.asText()))) {
                        json(ctx, 400, errorBody("Domain card view must be card or list."));
                        return;
                    }
                    if (designs != null && dm) throw new IllegalArgumentException("The DM's dice cannot be redesigned.");
                    if (browser != null && dm) throw new IllegalArgumentException("The DM's browser settings stay in the DM's browser.");
                    DiceDesigns parsed = designs == null ? null : DiceDesigns.parse(designs);
                    Map<String, String> mergedBrowser = browser == null ? null : BrowserSettings.merge(previousBrowser, browser);
                    if (value != null && dm) campaign().setDmDomainCardView(value.asText());
                    else if (value != null) player.setDomainCardView(value.asText());
                    if (parsed != null) player.setDiceDesigns(parsed);
                    if (mergedBrowser != null) player.setBrowserSettings(mergedBrowser);
                } catch (IOException e) {
                    json(ctx, 400, errorBody("Invalid preference request."));
                    return;
                } catch (IllegalArgumentException e) {
                    json(ctx, 400, errorBody(e.getMessage()));
                    return;
                }
                try {
                    store.save(campaign());
                } catch (IOException e) {
                    if (dm) campaign().setDmDomainCardView(previous);
                    else {
                        player.setDomainCardView(previous);
                        player.setDiceDesigns(previousDesigns);
                        player.setBrowserSettings(previousBrowser);
                    }
                    json(ctx, 500, errorBody("Could not save the preferences: " + e.getMessage()));
                    return;
                }
            }
            String view = dm ? campaign().getDmDomainCardView() : player.getDomainCardView();
            ObjectNode body = MAPPER.createObjectNode()
                    .put("userId", dm ? "dm:" + campaign().getId() : playerId)
                    .put("domainCardView", "list".equals(view) ? "list" : "card");
            body.set("diceDesigns", MAPPER.valueToTree(dm ? DiceDesigns.DM_DESIGNS : DiceDesigns.orDefault(player.getDiceDesigns())));
            body.set("browserSettings", MAPPER.valueToTree(dm || player.getBrowserSettings() == null ? Map.of() : player.getBrowserSettings()));
            json(ctx, 200, body);
        }
    }
}
