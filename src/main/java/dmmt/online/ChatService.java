package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.javalin.websocket.WsConnectContext;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Chat: player messages, whispers and emotes, the DM's own chat page and its commands, message IDs, delivery to
 * everyone allowed to see a message (with the history in the campaign store), deletions and chat updates, and the chat
 * action reports.
 *
 * <p>Locking: {@link #chatId} and {@link #chatActions} are guarded by the shared lock; delivery takes it, so a message is
 * numbered, stored and sent in one step.
 */
final class ChatService extends SessionService {
    private static final int MAX_CHAT_CHARS = 1000;

    // Guarded by the shared lock.
    final ChatActionReports chatActions = new ChatActionReports();

    // Guarded by the shared lock (nextChatId is called from synchronized handlers).
    long chatId;
    static final int DM_CHAT_HISTORY = 200;
    private static final List<String> REACTION_TRAITS = List.of("Strength", "Agility", "Finesse", "Instinct", "Presence", "Knowledge");

    ChatService(SessionContext session) {
        super(session);
        chatId = Math.max(System.currentTimeMillis(), store.historyTail(campaign().getId(), Integer.MAX_VALUE)
                .stream().mapToLong(m -> m.path("id").asLong()).max().orElse(0));
    }

    /** Recent chat the DM may see: public messages and whispers to or from the DM, with secret rolls unmasked. */
    List<JsonNode> dmHistory(int limit) {
        Campaign c = campaign();
        List<JsonNode> result = new ArrayList<>();
        if (c == null) {
            return result;
        }
        for (JsonNode entry : store.historyTail(c.getId(), limit)) {
            String to = entry.path("toId").asText("");
            if (to.isEmpty() || "dm".equals(to) || "dm".equals(entry.path("fromId").asText())) {
                ObjectNode copy = ((ObjectNode) entry).deepCopy();
                copy.set("dmActions", chatActions.summary(new ChatActionReports.Ref(entry.path("id").asLong(), entry.path("ts").asLong())));
                result.add(copy);
            }
        }
        return result;
    }

    /** DM chat message, public or whispered to one player. */
    void dmChat(String text, String toPlayerId) {
        if (text == null || text.isBlank()) {
            return;
        }
        ObjectNode message = chatMessage("dm", "DM", toPlayerId, clip(text));
        deliver(message, toPlayerId);
    }

    /** Sends a public, clickable reaction-roll prompt without publishing a target Difficulty. */
    void dmReactionPrompt(String trait) {
        if (!List.of("Strength", "Agility", "Finesse", "Instinct", "Presence", "Knowledge").contains(trait)) {
            throw new IllegalArgumentException("Unsupported reaction trait.");
        }
        ObjectNode message = chatMessage("dm", "DM", null, TextCatalog.sharedText("chat.reactionPrompt", Map.of("trait", trait)));
        message.set("reactionPrompt", MAPPER.createObjectNode().put("trait", trait));
        deliver(message, null);
    }

    /** Host-only moderation; deliberately not exposed through any player HTTP or socket command. */
    String dmDeleteMessage(long id, long timestamp) {
        synchronized (lock) {
            Campaign c = campaign();
            if (c == null) {
                return "No online session is running.";
            }
            JsonNode entry = dmHistory(Integer.MAX_VALUE).stream()
                    .filter(m -> m.path("id").asLong(-1) == id && m.path("ts").asLong() == timestamp)
                    .findFirst().orElse(null);
            if (entry == null) {
                return "Chat message no longer exists or is not visible to the DM.";
            }
            try {
                store.deleteHistoryEntry(c.getId(), id, timestamp);
            } catch (IOException e) {
                return "Could not delete chat message: " + e.getMessage();
            }
            server().sharedCards.values().removeIf(m -> m.path("id").asLong(-1) == id && m.path("ts").asLong() == timestamp);
            ObjectNode deleted = MAPPER.createObjectNode().put("type", "chatDeleted").put("id", id).put("ts", timestamp);
            String to = entry.path("toId").asText("");
            String from = entry.path("fromId").asText("");
            for (OnlineClient client : session.channels.clients.values()) {
                if (to.isEmpty() || to.equals(client.playerId) || from.equals(client.playerId)) {
                    session.channels.sendTo(client.ctx, deleted.toString());
                }
            }
            toDm(deleted);
            chatActions.delete(new ChatActionReports.Ref(id, timestamp));
            return null;
        }
    }

    /** The message as players may see it: without the DM-only real values of a secret roll. */
    static JsonNode playerView(JsonNode message) {
        if (message.has("secretReal") && message instanceof ObjectNode node) {
            ObjectNode copy = node.deepCopy();
            copy.remove("secretReal");
            return copy;
        }
        return message;
    }

    /** An "ACTION USED" chat message of an automation batch, in the sheet's report format. */
    ObjectNode actionMessage(String playerId, String sender, String actorId, String title, String actorName,
                                     List<String> lines, ObjectNode rollSource) {
        String text = clip(ChatReportMarkers.actionReport(title, actorName, lines));
        ObjectNode message = chatMessage(playerId, sender, null, text);
        message.put("actorId", actorId);
        message.set("rollSource", rollSource.deepCopy());
        return message;
    }

    void broadcastChatUpdate(ObjectNode message) {
        ObjectNode update = MAPPER.createObjectNode().put("type", "chatUpdate");
        update.set("message", message);
        session.channels.broadcast(update.toString());
        toDm(update);
    }

    long nextChatId() {
        synchronized (lock) { return ++chatId; }
    }

    void onChatActions(OnlineClient client, JsonNode msg) throws IOException {
        synchronized (lock) {
            if (session.channels.clients.get(client.ctx.sessionId()) != client) return;
            try {
                if (!msg.path("id").isIntegralNumber() || !msg.path("id").canConvertToLong()
                        || !msg.path("ts").isIntegralNumber() || !msg.path("ts").canConvertToLong())
                    throw new IllegalArgumentException("Invalid chat message reference.");
                ArrayNode actions = ChatActionReports.validate(msg.path("actions"));
                long id = msg.path("id").asLong(), ts = msg.path("ts").asLong();
                JsonNode entry = store.historyEntry(campaign().getId(), id, ts);
                // Delayed reports for deleted messages are harmless; they must never resurrect the card.
                if (entry == null) return;
                String to = entry.path("toId").asText("");
                String from = entry.path("fromId").asText("");
                if (!to.isEmpty() && !to.equals(client.playerId) && !from.equals(client.playerId))
                    throw new IllegalArgumentException("This chat message is not visible to you.");
                if (!to.isEmpty() && !"dm".equals(to) && !"dm".equals(from)) return;
                chatActions.update(client.ctx.sessionId(), client.playerId, client.playerName,
                        new ChatActionReports.Ref(id, ts), actions).forEach(this::toDm);
            } catch (IllegalArgumentException e) {
                session.channels.sendTo(client.ctx, session.channels.error(e.getMessage()));
            }
        }
    }

    Campaign.Actor chatActor(String playerId) {
        Campaign c = campaign();
        if (c == null || playerId == null || c.player(playerId) == null) return null;
        return c.getActors().stream()
                .filter(actor -> playerId.equals(actor.getOwnerId()) && !actor.isDisabled()
                        && actor.getName() != null && !actor.getName().isBlank())
                .findFirst().orElse(null);
    }

    private String chatIdentity(String playerId) {
        Campaign.Actor actor = chatActor(playerId);
        return actor == null ? "" : actor.getName();
    }

    void putChatArtwork(ObjectNode message, String playerId) {
        Campaign.Actor actor = chatActor(playerId);
        if (actor == null || actor.getArtwork() == null) return;
        String url = assets.artworkUrl(campaign().getId(), actor.getArtwork());
        if (url != null) message.put("fromArtwork", url);
    }

    void registerChatArtwork(JsonNode message) {
        String url = message.path("fromArtwork").asText("");
        if (url.startsWith("/a/") && url.endsWith(".img"))
            assets.artworkUrl(campaign().getId(), url.substring(3, url.length() - 4));
    }

    String chatName(String playerId, String accountName) {
        String identity = chatIdentity(playerId);
        return identity.isEmpty() ? accountName : identity;
    }

    void onChat(OnlineClient client, JsonNode msg) {
        String text = clip(msg.path("text").asText(""));
        if (text.isBlank()) {
            return;
        }
        try {
            String to = chatRecipient(msg);
            boolean emote = msg.has("emoteText");
            if (emote) {
                if (!msg.path("emoteText").isTextual())
                    throw new IllegalArgumentException("Invalid emote text.");
                String action = clip(msg.path("emoteText").asText());
                if (action.isBlank()) throw new IllegalArgumentException("Use /em followed by an action.");
                Campaign.Actor actor = chatActor(client.playerId);
                if (actor == null) throw new IllegalArgumentException("An active character is required to use /em.");
                text = clip(actor.getName() + " " + action);
            }
            ObjectNode out = chatMessage(client.playerId, client.playerName, to, text);
            if (emote) out.put("emote", true);
            ObjectNode rollSource = server().rollSource(msg);
            if (rollSource != null) out.set("rollSource", rollSource);
            if (msg.path("incomingDamage").asBoolean()) {
                Campaign.Actor actor = server().ownedActor(client.playerId, msg.path("actorId").asText());
                out.put("actorId", actor.getId());
                out.put("incomingDamage", true);
            }
            if (msg.has("restDice")) {
                Campaign.Actor actor = server().ownedActor(client.playerId, msg.path("actorId").asText());
                if (to != null || !ChatReportMarkers.isShortRestReport(text) || !msg.path("restDice").isArray() || msg.path("restDice").size() > 100)
                    throw new IllegalArgumentException("Invalid short-rest dice report.");
                ArrayNode dice = out.putArray("restDice");
                String[] lines = text.split("\n");
                for (JsonNode raw : msg.path("restDice")) {
                    String expression = raw.path("expression").asText();
                    int line = raw.path("line").asInt(-1);
                    if (!expression.replaceAll("\\s", "").matches("(?i)\\d*d\\d+(?:[+-]\\d+)*") || !raw.path("value").isInt()
                            || raw.path("value").asInt() < 0 || line < 0)
                        throw new IllegalArgumentException("Invalid downtime die.");
                    // A die is kept when its structured line fills to the report line it names (the line's end, after the
                    // report's bullet); a die without one, or whose line is not shown (clipped), cannot be rerolled.
                    ObjectNode dieText = OnlineSessionServer.restDieText(raw.path("text"));
                    if (dieText == null || line + 2 >= lines.length || !lines[line + 2].endsWith(OnlineSessionServer.restDieLine(dieText))) continue;
                    ObjectNode die = dice.addObject().put("line", line).put("expression", expression).put("value", raw.path("value").asInt());
                    die.set("text", dieText);
                    if (raw.has("resource")) {
                        String resource = raw.path("resource").asText();
                        if (!List.of("hp", "stress", "armor").contains(resource) || !raw.path("recovery").isInt()
                                || raw.path("recovery").asInt() < 0 || raw.path("recovery").asInt() > 12
                                || !raw.path("cleared").isInt() || raw.path("cleared").asInt() < 0 || raw.path("cleared").asInt() > 12)
                            throw new IllegalArgumentException("Invalid downtime recovery.");
                        die.put("resource", resource).put("recovery", raw.path("recovery").asInt()).put("cleared", raw.path("cleared").asInt());
                    }
                }
                out.put("actorId", actor.getId());
                server().sessionRolls.add(OnlineSessionServer.rollKey(out.path("id").asLong(), out.path("ts").asLong()));
            }
            deliver(out, to);
        } catch (IllegalArgumentException e) {
            session.channels.sendTo(client.ctx, session.channels.error(e.getMessage()));
        }
    }

    String chatRecipient(JsonNode msg) {
        String to = msg.path("toId").asText("");
        if (to.isEmpty()) {
            return msg.path("whisper").asBoolean(false) ? "dm" : null;
        }
        Campaign c = campaign();
        if (!"dm".equals(to) && (c == null || c.player(to) == null)) {
            throw new IllegalArgumentException("Whisper recipient not found. Choose another recipient.");
        }
        if (!"dm".equals(to) && session.channels.clients.values().stream().noneMatch(client -> to.equals(client.playerId))) {
            throw new IllegalArgumentException("Whisper recipient is offline. Choose another recipient.");
        }
        return to;
    }

    void putRecipient(ObjectNode out, String to) {
        if (to == null || to.isEmpty()) return;
        out.put("toId", to);
        Campaign c = campaign();
        Campaign.Player player = c == null ? null : c.player(to);
        if ("dm".equals(to)) out.put("to", "Gamemaster");
        else if (player != null) out.put("to", chatName(to, player.getName()));
    }

    ObjectNode chatMessage(String fromId, String from, String toId, String text) {
        ObjectNode out = MAPPER.createObjectNode();
        synchronized (lock) {
            out.put("id", ++chatId);
        }
        out.put("type", "chat").put("ts", System.currentTimeMillis());
        out.put("fromId", fromId).put("from", chatName(fromId, from));
        putChatArtwork(out, fromId);
        putRecipient(out, toId);
        out.put("text", text);
        return out;
    }

    /** Sends a chat/roll message to everyone, or only to the sender and the addressee for whispers. */
    void deliver(ObjectNode message, String toId) {
        deliver(message, toId, true);
    }

    void deliver(ObjectNode message, String toId, boolean persist) {
        synchronized (lock) {
            Campaign c = campaign();
            if (c != null && persist) {
                store.appendHistory(c.getId(), message);
            }
            String json = playerView(message).toString();
            String fromId = message.path("fromId").asText();
            if (toId == null || toId.isEmpty()) {
                session.channels.broadcast(json);
            } else {
                for (OnlineClient client : session.channels.clients.values()) {
                    if (client.playerId.equals(toId) || client.playerId.equals(fromId)) {
                        session.channels.sendTo(client.ctx, json);
                    }
                }
            }
            if (toId == null || toId.isEmpty() || "dm".equals(toId) || "dm".equals(fromId)) {
                toDm(message);
            }
        }
    }

    /**
     * Everything the DM's chat receives: the native panel through {@link Host#dmMessage} and the DM chat pages, which get the
     * same events unmasked ({@code secretReal} kept). A {@code chatUpdate} of a player-to-player whisper is not sent to the pages.
     */
    void toDm(JsonNode message) {
        host.dmMessage(message);
        if (session.channels.dmChatClients.isEmpty()) return;
        if ("chatUpdate".equals(message.path("type").asText()) && !dmMaySee(message.path("message"))) return;
        session.channels.sendToDmChat(message.toString());
    }

    private static boolean dmMaySee(JsonNode entry) {
        String to = entry.path("toId").asText("");
        return to.isEmpty() || "dm".equals(to) || "dm".equals(entry.path("fromId").asText());
    }

    void onDmChatConnect(WsConnectContext ctx) {
        String address = ctx.session.getRemoteAddress() instanceof InetSocketAddress remote
                ? remote.getAddress().getHostAddress() : "";
        String token = ctx.queryParam("dm-chat");
        Campaign c = campaign();
        if (c == null || !session.players.dmChatAuthorized(address, token)) {
            ctx.closeSession(1008, "DM chat access denied");
            return;
        }
        ctx.session.setIdleTimeout(Duration.ofMinutes(10));
        session.channels.dmChatClients.put(ctx.sessionId(), new ClientChannels.DmChatClient(ctx, token));
        ObjectNode hello = MAPPER.createObjectNode().put("type", "dmChatHello").put("protocol", OnlineProtocol.VERSION);
        hello.put("serverTime", System.currentTimeMillis()).put("sessionId", session.channels.sessionId).put("sessionName", config.sessionName());
        hello.put("campaignId", c.getId()).put("campaignName", c.getName()).put("dmColor", c.getDmColor());
        hello.put("historyLimit", DM_CHAT_HISTORY);
        session.channels.sendTo(ctx, hello.toString());
        ObjectNode roster = MAPPER.createObjectNode().put("type", "roster").put("dmColor", c.getDmColor());
        roster.set("players", MAPPER.valueToTree(session.players.roster()));
        session.channels.sendTo(ctx, roster.toString());
        session.channels.sendTo(ctx, dmChatHistoryJson());
    }

    /** The DM's history (as {@link #dmHistory}: {@code dmActions}, {@code secretReal}) with each portrait registered under /a/. */
    String dmChatHistoryJson() {
        ObjectNode out = MAPPER.createObjectNode().put("type", "dmHistory");
        ArrayNode messages = out.putArray("messages");
        for (JsonNode entry : dmHistory(DM_CHAT_HISTORY)) {
            registerChatArtwork(entry);
            messages.add(entry);
        }
        return out.toString();
    }

    void onDmChatMessage(ClientChannels.DmChatClient chat, String text) throws IOException {
        String current = session.players.dmChatToken;
        if (current == null || !MessageDigest.isEqual(current.getBytes(StandardCharsets.UTF_8),
                chat.token().getBytes(StandardCharsets.UTF_8))) {
            session.channels.dmChatClients.remove(chat.ctx().sessionId());
            session.channels.closeAfterFlush(chat.ctx(), 1008, "The DM chat session has expired.");
            return;
        }
        if (text.length() > config.maxMessageBytes()) {
            session.channels.sendTo(chat.ctx(), session.channels.error("Message too large"));
            return;
        }
        JsonNode msg = MAPPER.readTree(text);
        String type = msg.path("type").asText("");
        switch (type) {
            case "clockSync" -> {
                ObjectNode out = MAPPER.createObjectNode();
                out.put("type", "clockSync");
                out.set("id", msg.path("id"));
                out.set("clientSent", msg.path("clientSent"));
                out.put("serverTime", System.currentTimeMillis());
                session.channels.sendTo(chat.ctx(), out.toString());
            }
            case "pong" -> { }
            case "dmChat", "dmEmote", "dmRoll", "dmReaction", "dmGold", "dmDelete" -> {
                String failure;
                try {
                    failure = dmChatCommand(type, msg);
                } catch (IllegalArgumentException e) {
                    failure = e.getMessage();
                }
                ObjectNode result = MAPPER.createObjectNode().put("type", "dmResult");
                JsonNode reqId = msg.get("reqId");
                if (reqId != null && (reqId.isTextual() && reqId.asText().length() <= 64 || reqId.isIntegralNumber()))
                    result.set("reqId", reqId);
                result.put("command", type).put("ok", failure == null);
                if (failure != null) result.put("error", failure);
                session.channels.sendTo(chat.ctx(), result.toString());
            }
            default -> session.channels.sendTo(chat.ctx(), session.channels.error("The DM chat page cannot send this message."));
        }
    }

    /** Runs a DM chat page command through the same DM methods as the native chat; returns an error message or {@code null}. */
    private String dmChatCommand(String type, JsonNode msg) {
        if (campaign() == null) return "No online session is running.";
        return switch (type) {
            case "dmChat" -> {
                String text = dmChatText(msg, "text");
                if (text.isBlank()) yield "Enter a message first.";
                dmChat(text, dmChatRecipient(msg));
                yield null;
            }
            case "dmEmote" -> dmEmote(dmChatText(msg, "text"), dmChatRecipient(msg));
            case "dmRoll" -> {
                String expression = dmChatText(msg, "expression").strip();
                if (expression.isEmpty()) yield "Enter dice such as 2d6+3 first.";
                if (msg.has("secret") && !msg.get("secret").isBoolean()) yield "Invalid secret roll flag.";
                yield server().dmRoll(expression, dmChatRecipient(msg), msg.path("secret").asBoolean(false));
            }
            case "dmReaction" -> {
                String trait = dmChatText(msg, "trait").strip();
                String canonical = REACTION_TRAITS.stream().filter(t -> t.equalsIgnoreCase(trait)).findFirst().orElse(null);
                if (canonical == null) yield "Use /reaction followed by Strength, Agility, Finesse, Instinct, Presence or Knowledge.";
                dmReactionPrompt(canonical);
                yield null;
            }
            case "dmGold" -> {
                JsonNode amount = msg.get("amount");
                if (amount == null || !amount.isIntegralNumber() || !amount.canConvertToInt() || amount.asInt() <= 0
                        || amount.asInt() > 999_999_999)
                    yield "Enter a whole amount of gold, such as /gold 500.";
                yield server().dmOfferGold(amount.asInt(), dmChatRecipient(msg));
            }
            case "dmDelete" -> {
                if (!msg.path("id").isIntegralNumber() || !msg.path("id").canConvertToLong()
                        || !msg.path("ts").isIntegralNumber() || !msg.path("ts").canConvertToLong())
                    yield "Invalid chat message reference.";
                yield dmDeleteMessage(msg.path("id").asLong(), msg.path("ts").asLong());
            }
            default -> "Unknown DM chat command.";
        };
    }

    private static String dmChatText(JsonNode msg, String field) {
        JsonNode value = msg.get(field);
        if (value == null || value.isNull()) return "";
        if (!value.isTextual()) throw new IllegalArgumentException("Invalid " + field + ".");
        return value.asText();
    }

    /** {@code null} for Everyone; otherwise a campaign player with an open player connection (DM sheet windows do not count). */
    private String dmChatRecipient(JsonNode msg) {
        JsonNode raw = msg.get("toId");
        if (raw == null || raw.isNull() || raw.isTextual() && raw.asText().isEmpty()) return null;
        Campaign c = campaign();
        String to = raw.isTextual() ? raw.asText() : "";
        if (to.isEmpty() || "dm".equals(to) || c == null || c.player(to) == null)
            throw new IllegalArgumentException("Whisper recipient not found. Choose another recipient.");
        if (session.channels.clients.values().stream().noneMatch(client -> client.dmActorId == null && to.equals(client.playerId)))
            throw new IllegalArgumentException("Whisper recipient is offline. Choose another recipient.");
        return to;
    }

    /**
     * An emote in the DM's own name ({@code /em} on the DM chat page), public or whispered, styled like a player's
     * emote ({@code emote:true}; the text starts with "Gamemaster", the name the chat shows for the DM).
     *
     * @return an error message, or {@code null} when the emote was posted
     */
    String dmEmote(String action, String toPlayerId) {
        if (campaign() == null) return "No online session is running.";
        String clipped = action == null ? "" : clip(action);
        if (clipped.isBlank()) return "Use /em followed by an action.";
        String to = toPlayerId == null || toPlayerId.isEmpty() ? null : toPlayerId;
        ObjectNode message = chatMessage("dm", "DM", to, clip("Gamemaster " + clipped));
        message.put("emote", true);
        deliver(message, to);
        return null;
    }

    static String clip(String text) {
        String trimmed = text.strip();
        return trimmed.length() > MAX_CHAT_CHARS ? trimmed.substring(0, MAX_CHAT_CHARS) : trimmed;
    }
}
