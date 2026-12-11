package dmmt.online;

import dmmt.log.Log;
import dmmt.log.Timings;
import com.fasterxml.jackson.databind.JsonNode;
import dmmt.online.protocol.ServerMessage;
import io.javalin.Javalin;
import io.javalin.websocket.WsConnectContext;
import io.javalin.websocket.WsContext;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The game WebSocket: a connection's handshake (player, DM sheet view or DM chat page) with its hello, snapshot and
 * linked state, and the dispatch of each incoming message to the service that handles it.
 *
 * <p>Locking: no state of its own. Connecting holds the shared lock while it registers the connection and sends its
 * first messages; message dispatch takes no lock itself, each handler takes what it needs.
 */
final class GameSocket extends SessionService {

    GameSocket(ServerContext session) {
        super(session);
    }

    @Override
    void registerRoutes(Javalin app) {
        app.ws("/ws", ws -> {
            ws.onConnect(this::onConnect);
            ws.onMessage(ctx -> {
                sheets().sheetOperation.set(new SheetStore.SheetOperation());
                OnlineClient acting = channels().clients.get(ctx.sessionId());
                ActingPerson.set(acting == null ? null : acting.logLabel());
                long begun = Timings.start();
                try {
                    onMessage(ctx, ctx.message());
                } catch (Exception e) {
                    OnlineClient client = channels().clients.get(ctx.sessionId());
                    LOG.warn("WebSocket message from {} failed", client == null ? "connection " + ctx.sessionId()
                            : client.logLabel(), e);
                    channels().sendTo(ctx, channels().error("Request failed"));
                } finally {
                    Timings.record("ws " + messageType(ctx.message()), begun);
                    ActingPerson.clear();
                    sheets().sheetOperation.remove();
                }
            });
            ws.onClose(ctx -> players().onDisconnect(ctx.sessionId(), ctx.status(), ctx.reason()));
        });
    }

    /** The {@code type} of a socket message for its timing (a command adds its {@code kind}), without parsing it. */
    static String messageType(String text) {
        String type = field(text, "type");
        return "command".equals(type) ? type + " " + field(text, "kind") : type;
    }

    private static String field(String text, String name) {
        String key = "\"" + name + "\":\"";
        int start = text.indexOf(key);
        if (start < 0) return "?";
        start += key.length();
        int end = text.indexOf('"', start);
        return end < 0 || end - start > 30 ? "?" : text.substring(start, end);
    }

    void onConnect(WsConnectContext ctx) {
        synchronized (lock) {
            if (ctx.queryParam("dm-chat") != null) {
                chat().onDmChatConnect(ctx);
                return;
            }
            String token = ctx.cookie(OnlineProtocol.COOKIE);
            String remote = ctx.session.getRemoteAddress() instanceof InetSocketAddress address
                    ? address.getAddress().getHostAddress() : "";
            PlayerSessions.DmSheetGrant grant = players().dmSheetGrant(remote, ctx.queryParam("dm-sheet"));
            String playerId = grant == null ? players().playerOf(token) : grant.ownerId();
            Campaign c = campaign();
            Campaign.Player player = c == null ? null : c.player(playerId);
            if (player == null) {
                LOG.info("Refused a game connection from {}: login required (player {} is not in the campaign)", remote,
                        playerId == null ? "unknown" : playerId);
                ctx.closeSession(1008, "Login required");
                return;
            }
            PlayerSessions.LoginClaim claim = players().loginClaim(playerId);
            if (grant == null && claim != null && !claim.token().equals(token)) {
                LOG.info("Refused a game connection from {} for player '{}': the account is already connected", remote,
                        player.getName());
                ctx.closeSession(1008, "Player account already connected");
                return;
            }
            ctx.session.setIdleTimeout(Duration.ofMinutes(10));
            Set<String> connected = new LinkedHashSet<>();
            channels().clients.values().stream().filter(cl -> cl.dmActorId == null).forEach(cl -> connected.add(cl.playerId));
            if (grant == null && !connected.contains(playerId) && connected.size() >= config.maxPlayers()) {
                LOG.info("Refused a game connection from {} for player '{}': session is full ({} players)", remote,
                        player.getName(), connected.size());
                ctx.closeSession(1008, "Session is full");
                return;
            }
            OnlineClient client = new OnlineClient(ctx, playerId, player.getName());
            client.dmActorId = grant == null ? null : grant.actorId();
            client.dmToken = grant == null ? null : ctx.queryParam("dm-sheet");
            if (grant == null) players().loginClaims.put(playerId, new PlayerSessions.LoginClaim(token, Long.MAX_VALUE));
            synchronized (lock) {
                channels().clients.put(ctx.sessionId(), client);
                LOG.info("{} connected from {}", client.logLabel(), remote);
                channels().sendTo(ctx, messageJson(new ServerMessage.Hello(OnlineProtocol.VERSION, playerId, player.getName(),
                        client.dmActorId == null ? player.getColor() : c.getDmColor(), System.currentTimeMillis(),
                        config.sessionName(), c.getName(), maps().paused, channels().sessionId, c.getId(),
                        client.dmActorId == null, c.isPhysicalDice())));
                diceThrows().sendRecent(client);
                dicePresets().sendTo(ctx);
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
            LOG.warn("Refused a {}-character message from {}: larger than {}", text.length(), client.logLabel(),
                    config.maxMessageBytes());
            channels().sendTo(ctx, channels().error("Message too large"));
            return;
        }
        JsonNode msg = MAPPER.readTree(text);
        if (client.dmActorId == null && List.of("roll", "chat").contains(msg.path("type").asText())
                && msg.hasNonNull("actorId")) {
            Campaign.Actor actor = campaign() == null ? null : campaign().actor(msg.path("actorId").asText());
            if (actor != null && actor.isDisabled()) {
                LOG.info("Refused a {} from {}: {} is disabled", Log.clean(msg.path("type").asText()), client.logLabel(),
                        actor.getName());
                channels().sendTo(ctx, channels().error("This actor is disabled."));
                return;
            }
        }
        if (client.dmActorId != null) {
            if (!players().dmSheetGrants.containsKey(client.dmToken)
                    || campaign().actor(client.dmActorId) == null
                    || !client.playerId.equals(campaign().actor(client.dmActorId).getOwnerId())) {
                LOG.info("Closing the connection of {}: its grant has expired", client.logLabel());
                ctx.closeSession(1008, "The DM sheet session has expired.");
                return;
            }
            String type = msg.path("type").asText();
            boolean infrastructure = List.of("clockSync", "pong", "resync", "diceReady", "diceResult", "throwRequest").contains(type);
            boolean sheetAction = List.of("roll", "chat").contains(type) && client.dmActorId.equals(msg.path("actorId").asText());
            if (!infrastructure && !sheetAction) {
                LOG.warn("Refused a {} from {}: a DM sheet only controls its own character", Log.clean(type), client.logLabel());
                channels().sendTo(ctx, channels().error("This DM sheet can only control its own character."));
                return;
            }
        }
        switch (msg.path("type").asText("")) {
            case "clockSync" -> channels().sendTo(ctx, messageJson(
                    new ServerMessage.ClockSync(msg.path("id"), msg.path("clientSent"), System.currentTimeMillis())));
            case "pong" -> players().onPong(client, msg.path("id").asLong(0));
            case "command" -> maps().onCommand(client, msg);
            case "measurement" -> maps().onMeasurement(client, msg);
            case "chat" -> chat().onChat(client, msg);
            case "chatActions" -> chat().onChatActions(client, msg);
            case "chatIdentity" -> channels().sendTo(ctx, channels().error("Chat names are chosen automatically from your first enabled actor."));
            case "roll" -> dice().onRoll(client, msg);
            case "diceReady" -> diceThrows().onReady(client, msg);
            case "diceResult" -> diceThrows().onResult(client, msg);
            case "diceFrames" -> diceThrows().onFrames(client, msg);
            case "throwRequest" -> diceThrows().onThrowRequest(client, msg);
            case "fogExplored" -> maps().onFogExplored(client, msg);
            case "resync" -> {
                LOG.info("{} asked to resync from seq {}", client.logLabel(), msg.path("lastSeq").asLong(0));
                maps().onResync(client, msg.path("lastSeq").asLong(0));
                diceThrows().sendRecent(client);
            }
            default -> {
                LOG.warn("Refused an unknown message type '{}' from {}", Log.clean(msg.path("type").asText("")), client.logLabel());
                channels().sendTo(ctx, channels().error("Unknown message"));
            }
        }
    }
}
