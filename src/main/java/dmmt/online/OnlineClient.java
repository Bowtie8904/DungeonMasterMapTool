package dmmt.online;

import io.javalin.websocket.WsContext;

/**
 * One player connection on the game socket (or the DM's own view of a player's sheet, {@link #dmActorId}).
 * {@code dmActorId} and {@code dmToken} are set on connect, before the connection is registered; the ping fields are
 * volatile.
 */
final class OnlineClient {
    final WsContext ctx;
    final String playerId;
    final String playerName;
    String dmActorId;
    String dmToken;
    volatile long pingId;
    volatile long pingSentNanos;
    /** Last measured round trip in milliseconds; -1 until the first pong. */
    volatile long rttMs = -1;

    OnlineClient(WsContext ctx, String playerId, String playerName) {
        this.ctx = ctx;
        this.playerId = playerId;
        this.playerName = playerName;
    }
}
