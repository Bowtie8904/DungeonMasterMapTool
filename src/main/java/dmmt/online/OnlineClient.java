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
    /** When the connection was registered, for the connection length in the log. */
    final long connectedAtMillis = System.currentTimeMillis();

    OnlineClient(WsContext ctx, String playerId, String playerName) {
        this.ctx = ctx;
        this.playerId = playerId;
        this.playerName = playerName;
    }

    /** Who this connection is, for log lines, by name: the player, or the DM using one character's sheet. */
    String logLabel() {
        return dmActorId == null ? playerName : "DM (sheet of " + playerName + "'s character)";
    }
}
