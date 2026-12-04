package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.javalin.Javalin;
import io.javalin.http.Context;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Cards shared in chat: features, items and compendium entries posted by players or the DM, transfer offers with their
 * remaining stock, grabbing from an offer, and gold offers.
 *
 * <p>Locking: {@link #sharedCards} (access-ordered, so reads mutate it) is guarded by the shared lock.
 */
final class CardSharingService extends SessionService {
    // Guarded by the shared lock (access-ordered LinkedHashMap, so even reads mutate it).
    final Map<String, JsonNode> sharedCards = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, JsonNode> eldest) {
            return size() > 512;
        }
    };

    CardSharingService(SessionContext session) {
        super(session);
    }

    @Override
    void registerRoutes(Javalin app) {
        app.post("/api/chat-cards", ctx -> sheets().withSheetOperation(ctx, this::handleShareCard));
        app.get("/api/chat-cards/{id}", ctx -> sheets().withSheetOperation(ctx, this::handleCardStock));
        app.post("/api/chat-cards/{id}/grab", ctx -> sheets().withSheetOperation(ctx, this::handleGrabCard));
    }

    /** Links an adversary feature in the public chat as a plain-text card; returns an error message or {@code null}. */
    String dmShareAdversaryFeature(String adversary, String name, String classification, String text) {
        synchronized (lock) {
            if (campaign() == null) return "No online session is running.";
            if (name == null || name.isBlank()) return "The feature has no name.";
            String plain = text == null ? "" : text.replaceAll("\\[([^\\]]+)]\\([^)\\s]*\\)", "$1")
                    .replace("**", "").replace("__", "")
                    .replaceAll("[ \\t\\u00A0]+", " ").replaceAll("\\s*\\n\\s*", "\n").strip();
            ObjectNode item = MAPPER.createObjectNode().put("name", name.strip())
                    .put("source", "Adversary - " + adversary).put("text", plain);
            ArrayNode badges = item.putArray("badges");
            if (classification != null && !classification.isBlank()) badges.add(classification.strip());
            ArrayNode sections = item.putArray("sections");
            if (!plain.isEmpty()) sections.addObject().put("text", plain);
            try {
                publishSharedCard("dm", "DM", "", "Adversary - " + adversary, "feature", item, 0, "", true);
                return null;
            } catch (IOException e) {
                return "Could not post the feature to the chat: " + e.getMessage();
            }
        }
    }

    void handleShareCard(Context ctx) {
        synchronized (lock) {
            String playerId = players().requirePlayer(ctx);
            if (playerId == null)
                return;
            try {
                if (ctx.bodyAsBytes().length > config.maxMessageBytes()) {
                    json(ctx, 413, errorBody("Shared card is too large"));
                    return;
                }
                JsonNode request = MAPPER.readTree(ctx.body());
                if (request == null || !request.isObject()) throw new IllegalArgumentException("Invalid shared card request.");
                String actorId;
                String actorName;
                String category;
                ObjectNode sheet = null;
                ObjectNode item;
                if (request.has("compendium")) {
                    if (request.has("offerQuantity"))
                        throw new IllegalArgumentException("Compendium links cannot offer inventory for transfer.");
                    JsonNode reference = request.path("compendium");
                    String name = reference.path("category").asText();
                    item = ChatCards.compendiumItem(catalog().compendiumDocument(name), reference.path("entryId").asText());
                    actorId = "";
                    actorName = "Compendium - " + item.path("source").asText();
                    category = "feature";
                } else {
                    Campaign.Actor actor = sheets().ownedActor(playerId, request.path("actorId").asText());
                    actorId = actor.getId();
                    actorName = actor.getName();
                    category = request.path("category").asText();
                    sheet = sheets().storedSheet(actorId);
                    item = ChatCards.resolve(sheet, category, request.path("item"));
                    if (ChatCards.GOLD.equals(category) && !request.has("offerQuantity"))
                        throw new IllegalArgumentException("Gold can only be offered for transfer.");
                }
                int offerQuantity = 0;
                if (request.has("offerQuantity")) {
                    JsonNode quantity = request.get("offerQuantity");
                    if (!quantity.isIntegralNumber() || !quantity.canConvertToInt()
                            || quantity.asInt() <= 0 || quantity.asInt() > ChatCards.available(sheet, category, item))
                        throw new IllegalArgumentException("Offer a whole quantity from your available unequipped inventory.");
                    offerQuantity = quantity.asInt();
                }
                String to = chat().chatRecipient(request);
                ObjectNode card = publishSharedCard(playerId, campaign().player(playerId).getName(), actorId, actorName,
                        category, item, offerQuantity, to, request.has("compendium"));
                json(ctx, 200, card);
            } catch (IllegalArgumentException e) {
                json(ctx, 400, errorBody(e.getMessage()));
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not read the compendium, source sheet or shared card."));
            }
        }
    }

    ObjectNode publishSharedCard(String playerId, String playerName, String actorId, String actorName,
                                         String category, ObjectNode item, int offerQuantity, String to,
                                         boolean compendium) throws IOException {
        return publishSharedCard(playerId, playerName, actorId, actorName, category, item, offerQuantity, to, compendium, false);
    }

    ObjectNode publishSharedCard(String playerId, String playerName, String actorId, String actorName,
                                         String category, ObjectNode item, int offerQuantity, String to,
                                         boolean compendium, boolean fromDm) throws IOException {
        ObjectNode card = MAPPER.createObjectNode().put("cardId", UUID.randomUUID().toString())
                .put("actorId", actorId).put("actorName", actorName).put("category", category);
        card.set("item", item);
        if (fromDm)
            card.put("fromDm", true);
        if (compendium) {
            card.set("badges", item.remove("badges"));
            card.set("sections", item.remove("sections"));
        }
        if (offerQuantity > 0)
            card.put("offerQuantity", offerQuantity);
        card.put("available", offerQuantity);
        String description = item.path("text").asText(item.path("note").asText(
                item.path("feature").path("text").asText("")));
        String offer = offerQuantity <= 0 ? "" : ChatCards.GOLD.equals(category)
                ? actorName + " offers " + offerQuantity + " gold"
                : actorName + " offers " + offerQuantity + " x ";
        ObjectNode message = chat().chatMessage(playerId, playerName, to,
                (ChatCards.GOLD.equals(category) && offerQuantity > 0 ? offer
                        : offer + item.path("name").asText() + (description.isBlank() ? "" : "\n" + description)));
        message.set("sharedCard", card);
        store.appendHistoryChecked(campaign().getId(), message);
        sharedCards.put(card.path("cardId").asText(), message);
        chat().deliver(message, to, false);
        return card;
    }

    private JsonNode sharedCardMessage(String cardId) {
        JsonNode message = sharedCards.get(cardId);
        if (message == null) {
            message = store.historyCard(campaign().getId(), cardId);
            if (message != null) sharedCards.put(cardId, message);
        }
        return message;
    }

    private JsonNode visibleCard(String playerId, String cardId) {
        JsonNode message = sharedCardMessage(cardId);
        if (message != null) {
            String to = message.path("toId").asText("");
            if (to.isEmpty() || playerId.equals(to) || playerId.equals(message.path("fromId").asText()))
                return message.path("sharedCard");
        }
        throw new IllegalArgumentException("Shared card is unavailable.");
    }

    void handleCardStock(Context ctx) {
        synchronized (lock) {
            // The DM chat page reads the stock of every card the DM can see (public, or whispered to or from the DM).
            String playerId = players().isDmChat(ctx) ? "dm" : players().requirePlayer(ctx);
            if (playerId == null)
                return;
            try {
                JsonNode card = visibleCard(playerId, ctx.pathParam("id"));
                int count = card.path("fromDm").asBoolean(false) ? dmRemaining(card)
                        : campaign().actor(card.path("actorId").asText()) == null || campaign().actor(card.path("actorId").asText()).isDisabled() ? 0
                        : ChatCards.remaining(sheets().storedSheet(card.path("actorId").asText()), card);
                json(ctx, 200, MAPPER.createObjectNode().put("available", count));
            } catch (IllegalArgumentException e) {
                json(ctx, 404, errorBody(e.getMessage()));
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not read inventory availability."));
            }
        }
    }

    void handleGrabCard(Context ctx) {
        synchronized (lock) {
            String playerId = players().requirePlayer(ctx);
            if (playerId == null)
                return;
            try {
                JsonNode request = MAPPER.readTree(ctx.body());
                if (request == null || !request.isObject()) throw new IllegalArgumentException("Invalid grab request.");
                if (request.has("all") && !request.get("all").isBoolean())
                    throw new IllegalArgumentException("Invalid grab quantity.");
                JsonNode requested = request.get("quantity");
                if (requested != null && (!requested.isIntegralNumber() || !requested.canConvertToInt() || requested.asInt() <= 0))
                    throw new IllegalArgumentException("Grab a whole quantity of at least 1.");
                JsonNode card = visibleCard(playerId, ctx.pathParam("id"));
                if (card.path("fromDm").asBoolean(false)) {
                    grabDmOffer(playerId, card, request, requested);
                    json(ctx, 200, MAPPER.createObjectNode().put("transferred", true));
                    return;
                }
                String sourceId = card.path("actorId").asText();
                Campaign.Actor sourceActor = campaign().actor(sourceId);
                Campaign.Actor targetActor = sheets().ownedActor(playerId, request.path("actorId").asText());
                if (sourceActor == null || sourceActor.isDisabled() || sourceId.equals(targetActor.getId())) {
                    throw new IllegalArgumentException("Choose a different receiving character.");
                }
                ObjectNode source = sheets().storedSheet(sourceId);
                ObjectNode target = sheets().storedSheet(targetActor.getId());
                if (target.isEmpty())
                    throw new IllegalArgumentException("Create and save the receiving character first.");
                // A linked grant's item carries its effect only within the party the host reconciles (LinkedGrants).
                if (card.path("item").has(LinkedGrants.ITEM) && (targetActor.isDisabled() || !sheets().hasPlayerSheet(targetActor)))
                    throw new IllegalArgumentException("A linked item can only be given to an active player character.");
                int remaining = ChatCards.remaining(source, card);
                if (remaining <= 0)
                    throw new IllegalArgumentException("This is not an available transfer offer. Ask the owner to offer the item.");
                int quantity = grabQuantity(request, requested, remaining);
                ObjectNode beforeSource = source.deepCopy(), beforeTarget = target.deepCopy();
                ChatCards.transfer(source, target, card.path("category").asText(), card.path("item"), quantity);
                sheets().refreshCatalogSheet(source, beforeSource);
                sheets().refreshCatalogSheet(target, beforeTarget);
                String cardId = card.path("cardId").asText();
                ObjectNode claims = source.withObject("/transferClaims");
                claims.put(cardId, claims.path(cardId).asInt(0) + quantity);
                source.put("inventoryRevision", source.path("inventoryRevision").asLong(0) + 1);
                target.put("inventoryRevision", target.path("inventoryRevision").asLong(0) + 1);
                Map<String, ObjectNode> transferred = new LinkedHashMap<>();
                transferred.put(sourceId, source);
                transferred.put(targetActor.getId(), target);
                commits().commitFeatureSheets(transferred);
                commits().sendFeatureState(sourceActor, source);
                commits().sendFeatureState(targetActor, target);
                commits().inventoryChanged(sourceActor, source);
                commits().inventoryChanged(targetActor, target);
                json(ctx, 200, MAPPER.createObjectNode().put("transferred", true).put("quantity", quantity));
            } catch (IllegalArgumentException e) {
                json(ctx, 409, errorBody(e.getMessage()));
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not complete the inventory transfer. Refresh both inventories before retrying."));
            }
        }
    }

    private static int grabQuantity(JsonNode request, JsonNode requested, int remaining) {
        if (request.path("all").asBoolean(false))
            return remaining;
        int quantity = requested == null ? 1 : requested.asInt();
        if (quantity > remaining)
            throw new IllegalArgumentException("Only " + remaining + " remaining to grab.");
        return quantity;
    }

    private void grabDmOffer(String playerId, JsonNode card, JsonNode request, JsonNode requested) throws IOException {
        if (!ChatCards.GOLD.equals(card.path("category").asText()))
            throw new IllegalArgumentException("This is not an available transfer offer.");
        Campaign.Actor targetActor = sheets().ownedActor(playerId, request.path("actorId").asText());
        ObjectNode target = sheets().storedSheet(targetActor.getId());
        if (target.isEmpty())
            throw new IllegalArgumentException("Create and save the receiving character first.");
        int remaining = dmRemaining(card);
        if (remaining <= 0)
            throw new IllegalArgumentException("There is no more to grab.");
        int quantity = grabQuantity(request, requested, remaining);
        ChatCards.creditGold(target, quantity);
        target.put("inventoryRevision", target.path("inventoryRevision").asLong(0) + 1);
        String cardId = card.path("cardId").asText();
        if (!(sharedCardMessage(cardId) instanceof ObjectNode current))
            throw new IllegalArgumentException("Shared card is unavailable.");
        ObjectNode updated = current.deepCopy();
        ObjectNode shared = (ObjectNode)updated.get("sharedCard");
        shared.put("claimed", shared.path("claimed").asInt(0) + quantity);
        shared.put("available", remaining - quantity);
        store.saveSheetsAndRoll(campaign().getId(), Map.of(targetActor.getId(), target), updated);
        sharedCards.put(cardId, updated);
        commits().inventoryChanged(targetActor, target);
        commits().stockChanged("");
    }

    /** DM offers have no source sheet; their budget is tracked on the persisted card itself. */
    private int dmRemaining(JsonNode card) {
        JsonNode current = sharedCardMessage(card.path("cardId").asText());
        JsonNode shared = current == null ? card : current.path("sharedCard");
        return Math.max(0, shared.path("offerQuantity").asInt(0) - shared.path("claimed").asInt(0));
    }

    /** Posts a DM transfer offer of coins that players can grab into their own characters. */
    String dmOfferGold(int amount, String toPlayerId) {
        synchronized (lock) {
            if (campaign() == null)
                return "No online session is running.";
            if (amount <= 0)
                return "Offer a whole amount of gold of at least 1.";
            try {
                ObjectNode card = publishSharedCard("dm", "DM", "", "Gamemaster", ChatCards.GOLD, ChatCards.goldItem(), amount,
                        toPlayerId == null ? "" : toPlayerId, false, true);
                return card == null ? "Could not post the gold offer." : null;
            } catch (IOException e) {
                return "Could not post the gold offer: " + e.getMessage();
            }
        }
    }

    /** Units of a shared transfer offer that can still be grabbed; 0 when the source is gone. */
    int cardRemaining(JsonNode sharedCard) {
        synchronized (lock) {
            String actorId = sharedCard.path("actorId").asText();
            try {
                if (campaign() != null && sharedCard.path("fromDm").asBoolean(false))
                    return dmRemaining(sharedCard);
                return campaign() == null || campaign().actor(actorId) == null || campaign().actor(actorId).isDisabled() ? 0
                        : ChatCards.remaining(sheets().storedSheet(actorId), sharedCard);
            } catch (IOException e) {
                return 0;
            }
        }
    }
}
