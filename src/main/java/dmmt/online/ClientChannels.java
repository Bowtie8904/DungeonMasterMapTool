package dmmt.online;

import dmmt.online.protocol.ServerMessage;
import io.javalin.websocket.WsContext;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.logging.Level;

/**
 * The socket registry and outgoing side of the game: the connected players and DM chat pages, their ordered outboxes
 * and the send threads that drain them, and the send and broadcast helpers.
 *
 * <p>Locking: {@link #clients}, {@link #dmChatClients} and {@link #outboxes} are concurrent maps; compound updates (connect,
 * disconnect, kick, stop) happen under the shared lock in the services that make them. {@link #sendExecutor} and
 * {@link #sessionId} are volatile. Sending never blocks: each message is queued on the connection's outbox.
 */
final class ClientChannels extends SessionService {

    static final int OUTBOX_MAX_MESSAGES = 512;
    static final long OUTBOX_MAX_BYTES = 8L * 1024 * 1024;

    /**
     * Identifies the hosting run in action-benefit offers and invisibility roll references. Written under the shared lock
     * when hosting starts and read without it (message handlers, outboxes), hence volatile.
     */
    volatile String sessionId = UUID.randomUUID().toString();
    final Map<String, OnlineClient> clients = new ConcurrentHashMap<>();
    final Map<String, OnlineOutbox> outboxes = new ConcurrentHashMap<>();
    // Created when hosting starts, shut down by stop().
    volatile ExecutorService sendExecutor;
    final Map<String, DmChatClient> dmChatClients = new ConcurrentHashMap<>();

    ClientChannels(ServerContext session) {
        super(session);
    }

    record DmChatClient(WsContext ctx, String token) { }

    void sendToDmChat(String json) {
        for (DmChatClient chat : dmChatClients.values()) sendTo(chat.ctx(), json);
    }

    String error(String message) {
        return messageJson(new ServerMessage.Error(message));
    }

    void broadcast(String json) {
        for (OnlineClient client : clients.values()) {
            sendTo(client.ctx, json);
        }
    }

    void sendTo(WsContext ctx, String json) {
        OnlineOutbox outbox = outbox(ctx);
        if (outbox == null) {
            try {
                ctx.send(json);
            } catch (Exception e) {
                // The connection is closing; its own close handler cleans up.
                LOG.log(Level.FINE, "Could not send to a closing connection", e);
            }
            return;
        }
        outbox.send(json);
    }

    void sendLatestTo(WsContext ctx, String key, String json) {
        OnlineOutbox outbox = outbox(ctx);
        if (outbox == null) {
            sendTo(ctx, json);
            return;
        }
        outbox.sendLatest(key, json);
    }

    /** Closes after everything already queued for this connection has been written. */
    void closeAfterFlush(WsContext ctx, int code, String reason) {
        OnlineOutbox outbox = outbox(ctx);
        if (outbox == null) {
            ctx.closeSession(code, reason);
            return;
        }
        outbox.close(code, reason);
    }

    /** Null while the server is not running; sends then fall back to direct writes. */
    private OnlineOutbox outbox(WsContext ctx) {
        ExecutorService executor = sendExecutor;
        if (executor == null || !ctx.session.isOpen()) return null;
        String id = ctx.sessionId();
        return outboxes.computeIfAbsent(id, key -> new OnlineOutbox(new OnlineOutbox.Sink() {
            @Override
            public void send(String message) {
                ctx.send(message);
            }

            @Override
            public void close(int code, String reason) {
                try {
                    ctx.closeSession(code, reason);
                } catch (RuntimeException e) {
                    // Already closed.
                    LOG.log(Level.FINE, "Could not close a connection", e);
                }
            }
        }, executor, OUTBOX_MAX_MESSAGES, OUTBOX_MAX_BYTES, () -> maps().resyncSnapshot(id)));
    }
}
