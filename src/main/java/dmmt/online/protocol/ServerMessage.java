package dmmt.online.protocol;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.annotation.JsonValue;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.OnlineMeasurement;
import dmmt.online.OnlineSessionServer;
import dmmt.online.dice.DiceTable;
import dmmt.online.dice.DieDesign;

import java.util.Collection;
import java.util.List;

/**
 * The messages the Online Play host sends over its sockets, one record per {@code type}. The browser declares the same
 * messages as {@code ServerMessage} in {@code web/src/protocol.ts} (player page and DM sheets) and {@code DmServerMessage} in
 * {@code web/src/dm-chat.ts} (DM chat page); {@code ProtocolContractTest} and {@code web/src/protocol-contract.test.ts} keep
 * the three lists equal through {@code src/test/resources/protocol/server-messages.json}.
 *
 * <p>A record serializes through the host's shared mapper ({@code SessionService.MAPPER}) as {@code {"type": ..., fields}}:
 * {@code type} first unless the record orders it otherwise, then the components in declaration order. A component is
 * written as {@code null} when it is null, unless it is marked {@code @JsonInclude(NON_NULL)}, in which case it is left out.
 * Opaque parts (a sheet, map state, a stored chat entry) are {@link JsonNode}s.
 */
@JsonPropertyOrder({"type"})
public sealed interface ServerMessage {

    /** The message's {@code type} field. */
    @JsonProperty("type")
    String type();

    /** A catalog file changed; clients reload the catalogs they show. */
    record CatalogChanged() implements ServerMessage {
        public String type() { return "catalogChanged"; }
    }

    /** The sheet of {@code actorId} changed; {@code version} is the saved sheet's version, absent when it could not be read. */
    record SheetChanged(String actorId, @JsonInclude(JsonInclude.Include.NON_NULL) String version) implements ServerMessage {
        public String type() { return "sheetChanged"; }
    }

    /** The cards or items of {@code actorId} changed, so card stock shown elsewhere may be stale. */
    record CardStock(String actorId) implements ServerMessage {
        public String type() { return "cardStock"; }
    }

    /** The campaign's party inventory changed; it is now at {@code revision} (clients read it with GET /api/party-inventory). */
    record PartyInventory(long revision) implements ServerMessage {
        public String type() { return "partyInventory"; }
    }

    /** The first message of a player or DM sheet connection. */
    record Hello(int protocol, String playerId, String playerName, String accountColor, long serverTime, String sessionName,
                 String campaignName, boolean paused, String sessionId, String campaignId, boolean chatActionReports,
                 boolean physicalDice)
            implements ServerMessage {
        public String type() { return "hello"; }
    }

    /** Host-linked copies of party sheets ({@code LinkedActors}); {@code full} replaces every copy the client holds. */
    record LinkedActors(boolean full, List<? extends JsonNode> actors, List<String> removed) implements ServerMessage {
        public String type() { return "linkedActors"; }
    }

    /** The connected players. */
    record Roster(String dmColor, List<OnlineSessionServer.RosterEntry> players) implements ServerMessage {
        public String type() { return "roster"; }
    }

    /** The measurements on the map {@code mapKey} ({@code mapId/levelId}, null before a map is published). */
    record Measurements(String mapKey, Collection<OnlineMeasurement> items) implements ServerMessage {
        public String type() { return "measurements"; }
    }

    /** The whole published map state of the client's map at {@code seq}. */
    record Snapshot(long seq, JsonNode state) implements ServerMessage {
        public String type() { return "snapshot"; }
    }

    /** Changes of the published map state from {@code seq - 1} to {@code seq}. */
    record Delta(long seq, JsonNode ops) implements ServerMessage {
        public String type() { return "delta"; }
    }

    /** An accepted move of another connection's token, relayed before the next delta. */
    record TokenMoved(String mapKey, String id, double x, double y) implements ServerMessage {
        public String type() { return "tokenMoved"; }
    }

    /** A map command succeeded; {@code seq} is the state sequence the client waits for. */
    record Ack(String cmdId, long seq) implements ServerMessage {
        public String type() { return "ack"; }
    }

    /** A map command failed; {@code token} is the host's position of a rejected token move, when known. */
    record Reject(String cmdId, String reason, @JsonInclude(JsonInclude.Include.NON_NULL) Token token) implements ServerMessage {
        public String type() { return "reject"; }

        public record Token(String id, double x, double y) {
        }
    }

    /** The answer to a client's clock sync, echoing its {@code id} and {@code clientSent} values as sent. */
    record ClockSync(JsonNode id, JsonNode clientSent, long serverTime) implements ServerMessage {
        public String type() { return "clockSync"; }
    }

    /** An application-level ping; players answer with {@code pong}. */
    record Ping(long id) implements ServerMessage {
        public String type() { return "ping"; }
    }

    /** The DM paused or resumed the session. */
    record Pause(boolean paused) implements ServerMessage {
        public String type() { return "pause"; }
    }

    /**
     * The fixed head of a chat message. Senders add the optional fields of {@code ChatMessage} (protocol.ts) to the tree
     * after these, and the chat history stores the result.
     */
    @JsonPropertyOrder({"id", "type", "ts"})
    record Chat(long id, long ts, String fromId, String from, @JsonInclude(JsonInclude.Include.NON_NULL) String fromArtwork,
                @JsonInclude(JsonInclude.Include.NON_NULL) String toId, @JsonInclude(JsonInclude.Include.NON_NULL) String to,
                String text) implements ServerMessage {
        public String type() { return "chat"; }
    }

    /** A stored chat or roll message was deleted. */
    record ChatDeleted(long id, long ts) implements ServerMessage {
        public String type() { return "chatDeleted"; }
    }

    /** The DM cleared the whole chat history: every log empties. */
    record ChatCleared() implements ServerMessage {
        public String type() { return "chatCleared"; }
    }

    /** A posted chat message changed; {@code message} is the whole updated entry. */
    record ChatUpdate(JsonNode message) implements ServerMessage {
        public String type() { return "chatUpdate"; }
    }

    /** The handout folders and files the player may see. */
    record Handouts(List<String> folders, List<File> files) implements ServerMessage {
        public String type() { return "handouts"; }

        public record File(String id, String name, String folder, String ext, long size) {
        }
    }

    /** The DM shows a handout image to everyone. */
    record HandoutShow(String id, String name) implements ServerMessage {
        public String type() { return "handoutShow"; }
    }

    /**
     * The fixed head of a roll message. A secret DM roll has {@code secret}, a masked expression, zeroed dice and total and
     * the real values in {@code secretReal} (removed before players get it). Senders add the optional fields of
     * {@code RollMessage} (protocol.ts) to the tree after these, and the chat history stores the result.
     */
    @JsonPropertyOrder({"id", "type", "ts"})
    record Roll(long id, long ts, String fromId, String from, @JsonInclude(JsonInclude.Include.NON_NULL) String fromArtwork,
                @JsonInclude(JsonInclude.Include.NON_NULL) String toId, @JsonInclude(JsonInclude.Include.NON_NULL) String to,
                @JsonInclude(JsonInclude.Include.NON_NULL) Boolean secret, String expression, List<Integer> rolls, int total,
                @JsonInclude(JsonInclude.Include.NON_NULL) SecretReal secretReal) implements ServerMessage {
        public String type() { return "roll"; }

        /** {@code preset}: a dice preset roll's card ({@code DicePresets.Resolved#card}), which players never see. */
        public record SecretReal(String expression, List<Integer> rolls, int total,
                                 @JsonInclude(JsonInclude.Include.NON_NULL) JsonNode preset) {
            public SecretReal(String expression, List<Integer> rolls, int total) {
                this(expression, rolls, total, null);
            }
        }
    }

    /**
     * A physical throw ({@code DiceThrow} in {@code web/src/dice3d/types.ts}): every browser simulates it from {@code startTick};
     * the roll message follows, with {@code throwId}, once the roller's dice stopped. {@code hidden} dice show no numbers to
     * this recipient (a DM secret roll, a whisper they are not part of). A die with {@code faces} (one text per side, for
     * 1, 2, ...) is a dice preset's die printing those texts instead of the numbers; hidden dice never carry them.
     */
    record DiceThrow(String throwId, long seq, long startTick, String rollerId, String rollerName, List<Die> dice)
            implements ServerMessage {
        public String type() { return "diceThrow"; }

        public record Die(int sides, String role, DieDesign design, @JsonInclude(JsonInclude.Include.NON_NULL) Boolean hidden,
                          @JsonInclude(JsonInclude.Include.NON_NULL) List<String> faces, DiceTable.DieStart start) {
            public Die(int sides, String role, DieDesign design, Boolean hidden, DiceTable.DieStart start) {
                this(sides, role, design, hidden, null, start);
            }
        }

        /** This throw as one recipient gets it: every die hidden or not. */
        public DiceThrow seenBy(boolean hiddenDice) {
            return new DiceThrow(throwId, seq, startTick, rollerId, rollerName, dice.stream()
                    .map(die -> new Die(die.sides(), die.role(), die.design(), hiddenDice ? Boolean.TRUE : null, hiddenDice ? null : die.faces(),
                            die.start())).toList());
        }
    }

    /** The DM turned physical dice for the table on or off. */
    record DiceTableState(boolean enabled) implements ServerMessage {
        public String type() { return "diceTable"; }
    }

    /** The host picked this page to stream its tray to the DM app ({@code diceFrames}), or stopped it. */
    record DiceStream(boolean on) implements ServerMessage {
        public String type() { return "diceStream"; }
    }

    /** The faces of the dice a page asked for ({@code throwRequest}), in the order it asked. */
    record ThrowResult(String requestId, List<Integer> values) implements ServerMessage {
        public String type() { return "throwResult"; }
    }

    /**
     * The parts of a posted roll that change after it is posted, copied from the stored roll: always its reactions
     * ({@code featureUses}) and dice, the others when the roll has them.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record RollUpdate(long id, long ts, JsonNode outcome, JsonNode featureUses, JsonNode rewardClaimed, JsonNode deathResult,
                      JsonNode featureRoll, @JsonInclude(JsonInclude.Include.ALWAYS) JsonNode total,
                      @JsonInclude(JsonInclude.Include.ALWAYS) JsonNode expression,
                      @JsonInclude(JsonInclude.Include.ALWAYS) JsonNode rolls, JsonNode breakdown, JsonNode helpAlly,
                      JsonNode preset, JsonNode usedOptions)
            implements ServerMessage {
        public String type() { return "rollUpdate"; }
    }

    /**
     * The DM's music and sound effects state. The desktop's audio sync builds {@code body}; the message is that body with
     * {@code type} appended.
     */
    record Audio(ObjectNode body) implements ServerMessage {
        public String type() { return "audio"; }

        @JsonValue
        ObjectNode json() {
            ObjectNode message = body.deepCopy();
            message.put("type", type());
            return message;
        }
    }

    /** The host closes this connection; {@code reason} says why. */
    record Kicked(String reason) implements ServerMessage {
        public String type() { return "kicked"; }
    }

    /** A request of this connection failed. */
    record Error(String message) implements ServerMessage {
        public String type() { return "error"; }
    }

    /** The first message of a DM chat page connection. */
    record DmChatHello(int protocol, long serverTime, String sessionId, String sessionName, String campaignId,
                       String campaignName, String dmColor, int historyLimit) implements ServerMessage {
        public String type() { return "dmChatHello"; }
    }

    /** The DM's chat history (unmasked, with the players' action summaries) for the DM chat page. */
    record DmHistory(List<JsonNode> messages) implements ServerMessage {
        public String type() { return "dmHistory"; }
    }

    /**
     * The campaign's dice presets ({@code DicePresetList} in web/src/dice-presets/model.ts), sent to players and the DM chat
     * pages on joining and after every change: {@code revision} counts changes, {@code presets} are the stored presets with
     * their owner's name ({@code ownerName}), {@code problem} names an error of the hand-edited file (saves are refused).
     */
    record DicePresets(long revision, JsonNode presets, @JsonInclude(JsonInclude.Include.NON_NULL) String problem)
            implements ServerMessage {
        public String type() { return "dicePresets"; }
    }

    /** The result of a DM chat page command; {@code reqId} echoes the page's request ID when it sent a valid one. */
    record DmResult(@JsonInclude(JsonInclude.Include.NON_NULL) JsonNode reqId, String command, boolean ok,
                    @JsonInclude(JsonInclude.Include.NON_NULL) String error) implements ServerMessage {
        public String type() { return "dmResult"; }
    }

    /** The players' chat action buttons on one message, for the DM chat page. */
    record ChatActions(long id, long ts, JsonNode players) implements ServerMessage {
        public String type() { return "chatActions"; }
    }

    /**
     * DM chat page only: the adversaries on the DM's open map Apply damage offers ({@code targets}, nearest to the roller's
     * token first when {@code fromToken}), sent before the {@code dmDamageTargets} command's {@link DmResult}.
     */
    record DmDamageTargets(@JsonInclude(JsonInclude.Include.NON_NULL) JsonNode reqId, JsonNode targets, boolean fromToken)
            implements ServerMessage {
        public String type() { return "dmDamageTargets"; }
    }

    /** DM chat page only: the adversaries a player's damage roll was applied to ({@code applied}, each with its Undo entry). */
    record DmDamage(long id, long ts, JsonNode applied) implements ServerMessage {
        public String type() { return "dmDamage"; }
    }
}
