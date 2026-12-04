package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.javalin.Javalin;
import io.javalin.websocket.WsConnectContext;
import io.javalin.websocket.WsContext;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;

/**
 * The game WebSocket: a connection's handshake (player, DM sheet view or DM chat page) with its hello, snapshot and
 * linked state, and the dispatch of each incoming message to the service that handles it.
 *
 * <p>Locking: no state of its own. Connecting holds the shared lock while it registers the connection and sends its
 * first messages; message dispatch takes no lock itself, each handler takes what it needs.
 */
final class GameSocket extends SessionService {

    GameSocket(SessionContext session) {
        super(session);
    }

    @Override
    void registerRoutes(Javalin app) {
        app.ws("/ws", ws -> {
            ws.onConnect(this::onConnect);
            ws.onMessage(ctx -> {
                sheets().sheetOperation.set(new SheetStore.SheetOperation());
                try {
                    onMessage(ctx, ctx.message());
                } catch (Exception e) {
                    LOG.log(Level.WARNING, "WebSocket message failed: " + e, e);
                    channels().sendTo(ctx, channels().error("Request failed"));
                } finally {
                    sheets().sheetOperation.remove();
                }
            });
            ws.onClose(ctx -> players().onDisconnect(ctx.sessionId()));
        });
    }

    void onConnect(WsConnectContext ctx) {
        synchronized (lock) {
            if (ctx.queryParam("dm-chat") != null) {
                chat().onDmChatConnect(ctx);
                return;
            }
            String token = ctx.cookie(OnlineProtocol.COOKIE);
            PlayerSessions.DmSheetGrant grant = players().dmSheetGrant(ctx.session.getRemoteAddress() instanceof InetSocketAddress address
                    ? address.getAddress().getHostAddress() : "", ctx.queryParam("dm-sheet"));
            String playerId = grant == null ? players().playerOf(token) : grant.ownerId();
            Campaign c = campaign();
            Campaign.Player player = c == null ? null : c.player(playerId);
            if (player == null) {
                ctx.closeSession(1008, "Login required");
                return;
            }
            PlayerSessions.LoginClaim claim = players().loginClaim(playerId);
            if (grant == null && claim != null && !claim.token().equals(token)) {
                ctx.closeSession(1008, "Player account already connected");
                return;
            }
            ctx.session.setIdleTimeout(Duration.ofMinutes(10));
            Set<String> connected = new LinkedHashSet<>();
            channels().clients.values().stream().filter(cl -> cl.dmActorId == null).forEach(cl -> connected.add(cl.playerId));
            if (grant == null && !connected.contains(playerId) && connected.size() >= config.maxPlayers()) {
                ctx.closeSession(1008, "Session is full");
                return;
            }
            OnlineClient client = new OnlineClient(ctx, playerId, player.getName());
            client.dmActorId = grant == null ? null : grant.actorId();
            client.dmToken = grant == null ? null : ctx.queryParam("dm-sheet");
            client.fullSheets = "1".equals(ctx.queryParam("sheet-sync"));
            if (grant == null) players().loginClaims.put(playerId, new PlayerSessions.LoginClaim(token, Long.MAX_VALUE));
            synchronized (lock) {
                channels().clients.put(ctx.sessionId(), client);
                ObjectNode hello = MAPPER.createObjectNode();
                hello.put("type", "hello").put("protocol", OnlineProtocol.VERSION);
                hello.put("playerId", playerId).put("playerName", player.getName());
                hello.put("accountColor", client.dmActorId == null ? player.getColor() : c.getDmColor());
                hello.put("serverTime", System.currentTimeMillis());
                hello.put("sessionName", config.sessionName());
                hello.put("campaignName", c.getName());
                hello.put("paused", maps().paused);
                hello.put("sessionId", channels().sessionId);
                hello.put("campaignId", c.getId());
                hello.put("chatActionReports", client.dmActorId == null);
                channels().sendTo(ctx, hello.toString());
                channels().sendLatestTo(ctx, LinkedActorCopies.LINKED_ACTORS_KEY, linked().linkedActorsMessage(client.playerId));
                files().sendHandouts(files().handouts(), client);
                if (maps().audioJson != null) {
                    channels().sendTo(ctx, maps().audioJson);
                }
                if (maps().channelOf(client) != null) {
                    channels().sendTo(ctx, maps().snapshotJson(client));
                }
                channels().sendTo(ctx, maps().measurementsJson(maps().channelOf(client)));
            }
            host.rosterChanged();
            players().publishRoster();
        }
    }

    void onMessage(WsContext ctx, String text) throws IOException {
        ClientChannels.DmChatClient dmChat = channels().dmChatClients.get(ctx.sessionId());
        if (dmChat != null) {
            chat().onDmChatMessage(dmChat, text);
            return;
        }
        OnlineClient client = channels().clients.get(ctx.sessionId());
        if (client == null) {
            return;
        }
        if (text.length() > config.maxMessageBytes()) {
            channels().sendTo(ctx, channels().error("Message too large"));
            return;
        }
        JsonNode msg = MAPPER.readTree(text);
        if (client.dmActorId == null && List.of("roll", "chat").contains(msg.path("type").asText())
                && msg.hasNonNull("actorId")) {
            Campaign.Actor actor = campaign() == null ? null : campaign().actor(msg.path("actorId").asText());
            if (actor != null && actor.isDisabled()) {
                channels().sendTo(ctx, channels().error("This actor is disabled."));
                return;
            }
        }
        if (client.dmActorId != null) {
            if (!players().dmSheetGrants.containsKey(client.dmToken)
                    || campaign().actor(client.dmActorId) == null
                    || !client.playerId.equals(campaign().actor(client.dmActorId).getOwnerId())) {
                ctx.closeSession(1008, "The DM sheet session has expired.");
                return;
            }
            String type = msg.path("type").asText();
            boolean infrastructure = List.of("clockSync", "pong", "resync").contains(type);
            boolean sheetAction = List.of("roll", "chat").contains(type) && client.dmActorId.equals(msg.path("actorId").asText());
            if (!infrastructure && !sheetAction) {
                channels().sendTo(ctx, channels().error("This DM sheet can only control its own character."));
                return;
            }
        }
        switch (msg.path("type").asText("")) {
            case "clockSync" -> {
                ObjectNode out = MAPPER.createObjectNode();
                out.put("type", "clockSync");
                out.set("id", msg.path("id"));
                out.set("clientSent", msg.path("clientSent"));
                out.put("serverTime", System.currentTimeMillis());
                channels().sendTo(ctx, out.toString());
            }
            case "pong" -> players().onPong(client, msg.path("id").asLong(0));
            case "command" -> maps().onCommand(client, msg);
            case "measurement" -> maps().onMeasurement(client, msg);
            case "chat" -> chat().onChat(client, msg);
            case "chatActions" -> chat().onChatActions(client, msg);
            case "chatIdentity" -> channels().sendTo(ctx, channels().error("Chat names are chosen automatically from your first enabled actor."));
            case "roll" -> dice().onRoll(client, msg);
            case "fogExplored" -> maps().onFogExplored(client, msg);
            case "resync" -> maps().onResync(client, msg.path("lastSeq").asLong(0));
            default -> channels().sendTo(ctx, channels().error("Unknown message"));
        }
    }
}
