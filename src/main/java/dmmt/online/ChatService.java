package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.protocol.ServerMessage;
import dmmt.online.text.TextCatalog;
import io.javalin.websocket.WsConnectContext;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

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
    /** What the DM applied with Apply damage on player damage rolls (DM chat page only). Guarded by the shared lock. */
    final AdversaryDamage adversaryDamage = new AdversaryDamage();

    // Guarded by the shared lock (nextChatId is called from synchronized handlers).
    long chatId;
    static final int DM_CHAT_HISTORY = 200;
    private static final List<String> REACTION_TRAITS = List.of("Strength", "Agility", "Finesse", "Instinct", "Presence", "Knowledge");

    ChatService(ServerContext session) {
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
                JsonNode applied = adversaryDamage.summary(new AdversaryDamage.Ref(entry.path("id").asLong(), entry.path("ts").asLong()));
                if (applied != null) copy.set("dmDamage", applied);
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

    /**
     * Sends a public, clickable reaction-roll prompt without a Difficulty; the rolls made for it are recorded
     * ({@link ReactionRollService}).
     */
    void dmReactionPrompt(String trait) {
        if (!REACTION_TRAITS.contains(trait)) {
            throw new IllegalArgumentException("Unsupported reaction trait.");
        }
        String error = reactionRolls().start(trait, null);
        if (error != null) throw new IllegalStateException(error);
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
            cards().sharedCards.values().removeIf(m -> m.path("id").asLong(-1) == id && m.path("ts").asLong() == timestamp);
            ObjectNode deleted = messageTree(new ServerMessage.ChatDeleted(id, timestamp));
            String to = entry.path("toId").asText("");
            String from = entry.path("fromId").asText("");
            for (OnlineClient client : channels().clients.values()) {
                if (to.isEmpty() || to.equals(client.playerId) || from.equals(client.playerId)) {
                    channels().sendTo(client.ctx, deleted.toString());
                }
            }
            toDm(deleted);
            chatActions.delete(new ChatActionReports.Ref(id, timestamp));
            adversaryDamage.delete(new AdversaryDamage.Ref(id, timestamp));
            return null;
        }
    }

    /**
     * Host-only moderation: removes the whole chat history (every message, whispers between players too) and empties the
     * log of every player and of the DM. Transfer offers in it can no longer be taken.
     */
    String dmClearHistory() {
        synchronized (lock) {
            Campaign c = campaign();
            if (c == null) {
                return "No online session is running.";
            }
            try {
                store.clearHistory(c.getId());
            } catch (IOException e) {
                return "Could not clear the chat: " + e.getMessage();
            }
            cards().sharedCards.clear();
            chatActions.clear();
            adversaryDamage.clear();
            ObjectNode cleared = messageTree(new ServerMessage.ChatCleared());
            channels().broadcast(cleared.toString());
            toDm(cleared);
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
        ObjectNode update = messageTree(new ServerMessage.ChatUpdate(message));
        channels().broadcast(update.toString());
        toDm(update);
    }

    long nextChatId() {
        synchronized (lock) { return ++chatId; }
    }

    void onChatActions(OnlineClient client, JsonNode msg) throws IOException {
        synchronized (lock) {
            if (channels().clients.get(client.ctx.sessionId()) != client) return;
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
                channels().sendTo(client.ctx, channels().error(e.getMessage()));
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
        String url = chatArtwork(playerId);
        if (url != null) message.put("fromArtwork", url);
    }

    /** The URL of the portrait a player's chat messages show (their chat identity's artwork), or null. */
    String chatArtwork(String playerId) {
        Campaign.Actor actor = chatActor(playerId);
        if (actor == null || actor.getArtwork() == null) return null;
        return assets.artworkUrl(campaign().getId(), actor.getArtwork());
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
                if (action.isBlank()) throw new IllegalArgumentException(TextCatalog.sharedText("chat.command.emoteUsage"));
                Campaign.Actor actor = chatActor(client.playerId);
                if (actor == null) throw new IllegalArgumentException(TextCatalog.sharedText("chat.command.emoteActor"));
                text = clip(actor.getName() + " " + action);
            }
            ObjectNode out = chatMessage(client.playerId, client.playerName, to, text);
            if (emote) out.put("emote", true);
            ObjectNode rollSource = RollResolver.rollSource(msg);
            if (rollSource != null) out.set("rollSource", rollSource);
            if (msg.path("incomingDamage").asBoolean()) {
                Campaign.Actor actor = sheets().ownedActor(client.playerId, msg.path("actorId").asText());
                out.put("actorId", actor.getId());
                out.put("incomingDamage", true);
            }
            if (msg.has("restDice")) {
                Campaign.Actor actor = sheets().ownedActor(client.playerId, msg.path("actorId").asText());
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
                    ObjectNode dieText = RestService.restDieText(raw.path("text"));
                    if (dieText == null || line + 2 >= lines.length || !lines[line + 2].endsWith(RestService.restDieLine(dieText))) continue;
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
                dice().sessionRolls.add(DiceService.rollKey(out.path("id").asLong(), out.path("ts").asLong()));
            }
            // The items a public rest report's lines name (a downtime table's item outcomes: reportItems, lines counted from
            // the first move line), as links its player claims (ItemLinkService). Without a readable compendium the names stay text.
            if (msg.has("reportItems") && to == null && ChatReportMarkers.isRestReport(text)) {
                try {
                    ArrayNode links = itemLinks().reportLinks(msg.path("reportItems"), text, 2);
                    if (links != null) out.set("itemLinks", links);
                } catch (IOException e) {
                    LOG.warn("Could not link the items of a rest report: {}", e.toString());
                }
            }
            deliver(out, to);
        } catch (IllegalArgumentException e) {
            channels().sendTo(client.ctx, channels().error(e.getMessage()));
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
        if (!"dm".equals(to) && channels().clients.values().stream().noneMatch(client -> to.equals(client.playerId))) {
            throw new IllegalArgumentException("Whisper recipient is offline. Choose another recipient.");
        }
        return to;
    }

    /** The ID of a whisper's addressee ({@code toId}), or null for a public message. */
    static String recipientId(String to) {
        return to == null || to.isEmpty() ? null : to;
    }

    /** The name a whisper shows for its addressee ({@code to}), or null when there is none or the player is unknown. */
    String recipientName(String to) {
        if (recipientId(to) == null) return null;
        if ("dm".equals(to)) return "Gamemaster";
        Campaign c = campaign();
        Campaign.Player player = c == null ? null : c.player(to);
        return player == null ? null : chatName(to, player.getName());
    }

    ObjectNode chatMessage(String fromId, String from, String toId, String text) {
        long id;
        synchronized (lock) {
            id = ++chatId;
        }
        return messageTree(new ServerMessage.Chat(id, System.currentTimeMillis(), fromId, chatName(fromId, from),
                chatArtwork(fromId), recipientId(toId), recipientName(toId), text));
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
                channels().broadcast(json);
            } else {
                for (OnlineClient client : channels().clients.values()) {
                    if (client.playerId.equals(toId) || client.playerId.equals(fromId)) {
                        channels().sendTo(client.ctx, json);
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
        if (channels().dmChatClients.isEmpty()) return;
        if ("chatUpdate".equals(message.path("type").asText()) && !dmMaySee(message.path("message"))) return;
        channels().sendToDmChat(message.toString());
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
        if (c == null || !players().dmChatAuthorized(address, token)) {
            ctx.closeSession(1008, "DM chat access denied");
            return;
        }
        ctx.session.setIdleTimeout(Duration.ofMinutes(10));
        channels().dmChatClients.put(ctx.sessionId(), new ClientChannels.DmChatClient(ctx, token));
        channels().sendTo(ctx, messageJson(new ServerMessage.DmChatHello(OnlineProtocol.VERSION, System.currentTimeMillis(),
                channels().sessionId, config.sessionName(), c.getId(), c.getName(), c.getDmColor(), DM_CHAT_HISTORY)));
        channels().sendTo(ctx, messageJson(new ServerMessage.Roster(c.getDmColor(), players().roster())));
        channels().sendTo(ctx, dmChatHistoryJson());
        dicePresets().sendTo(ctx);
    }

    /** The DM's history (as {@link #dmHistory}: {@code dmActions}, {@code secretReal}) with each portrait registered under /a/. */
    String dmChatHistoryJson() {
        List<JsonNode> messages = dmHistory(DM_CHAT_HISTORY);
        messages.forEach(this::registerChatArtwork);
        return messageJson(new ServerMessage.DmHistory(messages));
    }

    void onDmChatMessage(ClientChannels.DmChatClient chat, String text) throws IOException {
        String current = players().dmChatToken;
        if (current == null || !MessageDigest.isEqual(current.getBytes(StandardCharsets.UTF_8),
                chat.token().getBytes(StandardCharsets.UTF_8))) {
            channels().dmChatClients.remove(chat.ctx().sessionId());
            channels().closeAfterFlush(chat.ctx(), 1008, "The DM chat session has expired.");
            return;
        }
        if (text.length() > config.maxMessageBytes()) {
            channels().sendTo(chat.ctx(), channels().error("Message too large"));
            return;
        }
        JsonNode msg = MAPPER.readTree(text);
        String type = msg.path("type").asText("");
        switch (type) {
            case "clockSync" -> channels().sendTo(chat.ctx(), messageJson(
                    new ServerMessage.ClockSync(msg.path("id"), msg.path("clientSent"), System.currentTimeMillis())));
            case "pong" -> { }
            case "dmChat", "dmEmote", "dmRoll", "dmReaction", "dmGroup", "dmGold", "dmDelete", "dmDamageTargets",
                 "dmApplyDamage", "dmUndoDamage" -> {
                String failure;
                JsonNode reqId = msg.get("reqId");
                boolean validReqId = reqId != null && (reqId.isTextual() && reqId.asText().length() <= 64 || reqId.isIntegralNumber());
                try {
                    failure = "dmDamageTargets".equals(type) ? dmDamageTargets(chat, msg, validReqId ? reqId : null)
                            : dmChatCommand(type, msg);
                } catch (IllegalArgumentException e) {
                    failure = e.getMessage();
                }
                channels().sendTo(chat.ctx(), messageJson(
                        new ServerMessage.DmResult(validReqId ? reqId : null, type, failure == null, failure)));
            }
            default -> channels().sendTo(chat.ctx(), channels().error("The DM chat page cannot send this message."));
        }
    }

    /** Runs a DM chat page command through the same DM methods as the native chat; returns an error message or {@code null}. */
    private String dmChatCommand(String type, JsonNode msg) {
        if (campaign() == null) return "No online session is running.";
        return switch (type) {
            case "dmChat" -> {
                String text = dmChatText(msg, "text");
                if (text.isBlank()) yield TextCatalog.sharedText("dmChat.command.messageRequired");
                dmChat(text, dmChatRecipient(msg));
                yield null;
            }
            case "dmEmote" -> dmEmote(dmChatText(msg, "text"), dmChatRecipient(msg));
            case "dmRoll" -> {
                if (msg.has("secret") && !msg.get("secret").isBoolean()) yield "Invalid secret roll flag.";
                // A dice preset ({@code preset} and {@code args}) rolls the preset's dice; the secret toggle applies.
                DicePresets.Resolved preset = msg.has("preset") ? dicePresets().resolveRoll(msg) : null;
                String expression = preset != null ? preset.expression() : dmChatText(msg, "expression").strip();
                if (expression.isEmpty()) yield TextCatalog.sharedText("dmChat.command.diceRequired");
                yield dice().dmRoll(expression, dmChatRecipient(msg), msg.path("secret").asBoolean(false), null, preset);
            }
            case "dmReaction" -> {
                if ("end".equals(msg.path("action").asText(""))) {
                    List<ObjectNode> open = campaign().getReactionRolls();
                    if (open.isEmpty()) yield TextCatalog.sharedText("dmChat.command.reactionNone");
                    yield reactionRolls().end(open.getFirst().path("id").asText());
                }
                JsonNode difficulty = msg.get("difficulty");
                if (difficulty != null && !difficulty.isNull() && !difficulty.isIntegralNumber())
                    yield TextCatalog.sharedText("dmChat.command.reactionUsage");
                String trait = dmChatText(msg, "trait").strip();
                String canonical = REACTION_TRAITS.stream().filter(t -> t.equalsIgnoreCase(trait)).findFirst().orElse(null);
                if (canonical == null) yield TextCatalog.sharedText("dmChat.command.reactionTrait");
                yield reactionRolls().start(canonical, difficulty == null || difficulty.isNull() ? null : difficulty.asInt());
            }
            case "dmGroup" -> {
                if ("end".equals(msg.path("action").asText(""))) {
                    List<ObjectNode> open = campaign().getGroupActions();
                    if (open.isEmpty()) yield TextCatalog.sharedText("dmChat.command.groupNone");
                    yield groupActions().end(open.getFirst().path("id").asText());
                }
                JsonNode trait = msg.get("trait");
                JsonNode difficulty = msg.get("difficulty");
                if (trait != null && !trait.isNull() && !trait.isTextual() || difficulty != null && !difficulty.isNull() && !difficulty.isIntegralNumber())
                    yield TextCatalog.sharedText("dmChat.command.groupUsage");
                if (trait == null || trait.isNull() || trait.asText().isBlank())
                    yield TextCatalog.sharedText("dmChat.command.groupUsage");
                yield groupActions().start(trait.asText(), difficulty == null || difficulty.isNull() ? null : difficulty.asInt());
            }
            case "dmGold" -> {
                JsonNode amount = msg.get("amount");
                if (amount == null || !amount.isIntegralNumber() || !amount.canConvertToInt() || amount.asInt() <= 0
                        || amount.asInt() > 999_999_999)
                    yield TextCatalog.sharedText("dmChat.command.goldUsage");
                yield cards().dmOfferGold(amount.asInt(), dmChatRecipient(msg));
            }
            case "dmDelete" -> {
                if (!msg.path("id").isIntegralNumber() || !msg.path("id").canConvertToLong()
                        || !msg.path("ts").isIntegralNumber() || !msg.path("ts").canConvertToLong())
                    yield "Invalid chat message reference.";
                yield dmDeleteMessage(msg.path("id").asLong(), msg.path("ts").asLong());
            }
            case "dmApplyDamage" -> dmApplyDamage(msg);
            case "dmUndoDamage" -> dmUndoDamage(msg);
            default -> "Unknown DM chat command.";
        };
    }

    private static final long DAMAGE_WAIT_SECONDS = 10;

    /** Waits for a host step that runs on the DM app's thread; its failure becomes the command's error. */
    private static <T> T await(java.util.concurrent.CompletableFuture<T> future) {
        try {
            return future.get(DAMAGE_WAIT_SECONDS, java.util.concurrent.TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
            throw new IllegalArgumentException(e.getCause() == null || e.getCause().getMessage() == null
                    ? "Applying damage failed." : e.getCause().getMessage());
        } catch (java.util.concurrent.TimeoutException e) {
            throw new IllegalArgumentException("The DM app did not answer. Try again.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalArgumentException("Applying damage was interrupted.");
        }
    }

    private static AdversaryDamage.Ref damageRef(JsonNode msg) {
        if (!msg.path("id").isIntegralNumber() || !msg.path("id").canConvertToLong()
                || !msg.path("ts").isIntegralNumber() || !msg.path("ts").canConvertToLong())
            throw new IllegalArgumentException("Invalid chat message reference.");
        return new AdversaryDamage.Ref(msg.path("id").asLong(), msg.path("ts").asLong());
    }

    /** {@code dmDamageTargets}: sends the page the adversaries it can apply damage to, then the command's result. */
    private String dmDamageTargets(ClientChannels.DmChatClient chat, JsonNode msg, JsonNode reqId) {
        if (campaign() == null) return "No online session is running.";
        JsonNode actor = msg.get("actorId");
        if (actor != null && !actor.isNull() && !actor.isTextual()) return "Invalid actorId.";
        JsonNode targets = await(host.dmDamageTargets(actor == null || actor.isNull() ? null : actor.asText()));
        channels().sendTo(chat.ctx(), messageJson(new ServerMessage.DmDamageTargets(reqId, targets.path("targets"),
                targets.path("fromToken").asBoolean(false))));
        return null;
    }

    /**
     * {@code dmApplyDamage}: marks the HP the page worked out ({@code hits: [{tokenId, hp, label}]}) on adversaries of the
     * DM's open map and records them on the roll's card, which every DM chat page then shows ({@code dmDamage}).
     */
    private String dmApplyDamage(JsonNode msg) {
        // Without id and ts (the party strip's Apply damage, no roll) the HP is marked but no card records it.
        AdversaryDamage.Ref ref = msg.has("id") || msg.has("ts") ? damageRef(msg) : null;
        JsonNode hits = msg.get("hits");
        if (hits == null || !hits.isArray() || hits.isEmpty() || hits.size() > 50) return "Choose at least one adversary.";
        List<AdversaryDamage.HpChange> changes = new ArrayList<>();
        java.util.Map<String, String> labels = new java.util.HashMap<>();
        for (JsonNode hit : hits) {
            if (!hit.path("tokenId").isTextual() || !count(hit, "hp", true) || !count(hit, "stress", false)
                    || !count(hit, "baseHp", false)
                    || hit.has("label") && !hit.get("label").isTextual() || hit.path("label").asText("").length() > 80)
                return "Invalid damage target.";
            String tokenId = hit.path("tokenId").asText();
            if (labels.containsKey(tokenId)) return "Invalid damage target.";
            labels.put(tokenId, hit.path("label").asText(""));
            int hp = hit.path("hp").asInt();
            changes.add(new AdversaryDamage.HpChange(tokenId, hp, hit.path("stress").asInt(0), hit.path("baseHp").asInt(hp)));
        }
        List<AdversaryDamage.HpResult> results = await(host.dmMarkAdversaryHp(changes));
        if (ref == null) return null;
        synchronized (lock) {
            sendDamage(ref, adversaryDamage.record(ref, results, changes, labels));
        }
        return null;
    }

    /** Whether {@code field} is a whole number from 0 to 99 ({@code required}: present). */
    private static boolean count(JsonNode hit, String field, boolean required) {
        JsonNode value = hit.get(field);
        if (value == null || value.isNull()) return !required;
        return value.isIntegralNumber() && value.asInt() >= 0 && value.asInt() <= 99;
    }

    /** {@code dmUndoDamage}: puts one applied target's HP and defeat back ({@code entry}) and drops it from the card. */
    private String dmUndoDamage(JsonNode msg) {
        AdversaryDamage.Ref ref = damageRef(msg);
        String entry = msg.path("entry").asText("");
        AdversaryDamage.Applied applied;
        synchronized (lock) {
            applied = adversaryDamage.find(ref, entry);
        }
        if (applied == null) return "That damage was already undone.";
        await(host.dmRestoreAdversaryHp(applied.tokenId(), applied.beforeHp(), applied.beforeStress(), applied.beforeDead()));
        synchronized (lock) {
            sendDamage(ref, adversaryDamage.remove(ref, entry));
        }
        return null;
    }

    private void sendDamage(AdversaryDamage.Ref ref, List<AdversaryDamage.Applied> applied) {
        channels().sendToDmChat(messageJson(new ServerMessage.DmDamage(ref.id(), ref.ts(), AdversaryDamage.toJson(applied))));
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
        if (channels().clients.values().stream().noneMatch(client -> client.dmActorId == null && to.equals(client.playerId)))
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
        if (clipped.isBlank()) return TextCatalog.sharedText("chat.command.emoteUsage");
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
