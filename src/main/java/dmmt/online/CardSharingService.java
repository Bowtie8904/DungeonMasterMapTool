package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.text.TextCatalog;
import io.javalin.Javalin;
import io.javalin.http.Context;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Cards shared in chat: features, items and compendium entries posted by players or the DM, transfer offers with their
 * remaining stock, grabbing from an offer, and gold offers. Party inventory entries ({@link PartyInventory}) are shared as
 * cards of the party (only the DM offers them), and an offer's units can be moved into the party ({@code /to-party}).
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

    CardSharingService(ServerContext session) {
        super(session);
    }

    @Override
    void registerRoutes(Javalin app) {
        app.post("/api/chat-cards", ctx -> sheets().withSheetOperation(ctx, this::handleShareCard));
        app.get("/api/chat-cards/{id}", ctx -> sheets().withSheetOperation(ctx, this::handleCardStock));
        app.post("/api/chat-cards/{id}/grab", ctx -> sheets().withSheetOperation(ctx, this::handleGrabCard));
        app.post("/api/chat-cards/{id}/to-party", ctx -> sheets().withSheetOperation(ctx, this::handleToParty));
        app.post("/api/chat-cards/{id}/cancel", ctx -> sheets().withSheetOperation(ctx, this::handleCancelOffer));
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
            // The DM chat page shares party inventory entries only (as "DM").
            boolean dm = players().isDmChat(ctx);
            String playerId = dm ? "dm" : players().requirePlayer(ctx);
            if (playerId == null)
                return;
            try {
                if (ctx.bodyAsBytes().length > config.maxMessageBytes()) {
                    json(ctx, 413, errorBody("Shared card is too large"));
                    return;
                }
                JsonNode request = MAPPER.readTree(ctx.body());
                if (request == null || !request.isObject()) throw new IllegalArgumentException("Invalid shared card request.");
                if (request.path("party").asBoolean(false)) {
                    json(ctx, 200, sharePartyEntry(playerId, request));
                    return;
                }
                if (dm) throw new IllegalArgumentException("The DM page can share party inventory entries only.");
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
                int offerQuantity = offerQuantity(request, sheet, category, item);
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

    /** A request's {@code offerQuantity} (0 without one): a whole quantity the source holds unequipped. */
    private static int offerQuantity(JsonNode request, JsonNode source, String category, JsonNode item) {
        if (!request.has("offerQuantity")) return 0;
        JsonNode quantity = request.get("offerQuantity");
        if (!quantity.isIntegralNumber() || !quantity.canConvertToInt()
                || quantity.asInt() <= 0 || quantity.asInt() > ChatCards.available(source, category, item))
            throw new IllegalArgumentException("Offer a whole quantity from your available unequipped inventory.");
        return quantity.asInt();
    }

    /**
     * Posts an entry of the party inventory ({@code {party: true, category, item, toId?, offerQuantity?}}) as a card of the
     * party ({@code actorId} {@link PartyInventory#ID}); only the DM ({@code playerId "dm"}) offers it for transfer, and
     * players grab from that offer into their characters (claims on the party).
     */
    private ObjectNode sharePartyEntry(String playerId, JsonNode request) throws IOException {
        boolean dm = "dm".equals(playerId);
        String category = request.path("category").asText();
        if (!ChatCards.transferable(category))
            throw new IllegalArgumentException("Choose gold, an item, a weapon or armor of the party inventory.");
        if (request.has("offerQuantity") && !dm)
            throw new IllegalArgumentException("Only the DM can offer the party inventory for transfer.");
        if (ChatCards.GOLD.equals(category) && !request.has("offerQuantity"))
            throw new IllegalArgumentException("Gold can only be offered for transfer.");
        ObjectNode party = party().load();
        ObjectNode item = ChatCards.resolve(party, category, request.path("item"));
        int offerQuantity = offerQuantity(request, party, category, item);
        String to = chat().chatRecipient(request);
        return publishSharedCard(playerId, dm ? "DM" : campaign().player(playerId).getName(), PartyInventory.ID,
                TextCatalog.sharedText("party.title"), category, item, offerQuantity, to, false);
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
                ObjectNode stock = MAPPER.createObjectNode().put("available", offerRemaining(card)).put("cancelled", cancelled(card));
                if (card.path("takes").isArray()) stock.set("takes", card.get("takes").deepCopy());
                json(ctx, 200, stock);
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
                JsonNode card = requireOpen(visibleCard(playerId, ctx.pathParam("id")));
                if (card.path("fromDm").asBoolean(false)) {
                    grabDmOffer(playerId, card, request, requested);
                    json(ctx, 200, MAPPER.createObjectNode().put("transferred", true));
                    return;
                }
                String sourceId = card.path("actorId").asText();
                if (PartyInventory.is(sourceId)) {
                    int quantity = grabFromParty(playerId, card, request, requested);
                    json(ctx, 200, MAPPER.createObjectNode().put("transferred", true).put("quantity", quantity));
                    return;
                }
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
                ObjectNode replacement = takenCard(card, targetActor.getId(), targetActor.getName(), quantity);
                commits().commitFeatureSheets(transferred, replacement, false);
                sharedCards.put(cardId, replacement);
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

    /** Grabs units of a DM offer (gold, or a compendium entry) into the player's character; the budget is the card's. */
    private void grabDmOffer(String playerId, JsonNode card, JsonNode request, JsonNode requested) throws IOException {
        String category = card.path("category").asText();
        if (!ChatCards.transferable(category))
            throw new IllegalArgumentException("This is not an available transfer offer.");
        Campaign.Actor targetActor = sheets().ownedActor(playerId, request.path("actorId").asText());
        ObjectNode target = sheets().storedSheet(targetActor.getId());
        if (target.isEmpty())
            throw new IllegalArgumentException("Create and save the receiving character first.");
        int remaining = dmRemaining(card);
        if (remaining <= 0)
            throw new IllegalArgumentException("There is no more to grab.");
        int quantity = grabQuantity(request, requested, remaining);
        ObjectNode beforeTarget = target.deepCopy();
        ChatCards.credit(target, category, card.path("item"), quantity, false);
        if (!ChatCards.GOLD.equals(category)) sheets().refreshCatalogSheet(target, beforeTarget);
        target.put("inventoryRevision", target.path("inventoryRevision").asLong(0) + 1);
        ObjectNode updated = claimedDmCard(card, quantity, targetActor.getId(), targetActor.getName());
        store.saveSheetsAndRoll(campaign().getId(), Map.of(targetActor.getId(), target), updated);
        sharedCards.put(card.path("cardId").asText(), updated);
        commits().inventoryChanged(targetActor, target);
        commits().stockChanged("");
    }

    /**
     * A copy of a DM offer's chat message with {@code quantity} more units claimed into {@code takerId} (saved by the caller);
     * see {@link #takenCard}.
     */
    private ObjectNode claimedDmCard(JsonNode card, int quantity, String takerId, String takerName) {
        int remaining = dmRemaining(card);
        ObjectNode updated = takenCard(card, takerId, takerName, quantity);
        ObjectNode shared = (ObjectNode)updated.get("sharedCard");
        shared.put("claimed", shared.path("claimed").asInt(0) + quantity);
        shared.put("available", remaining - quantity);
        return updated;
    }

    /**
     * A copy of an offer's current chat message with {@code quantity} more units taken by {@code takerId} (the receiving
     * character, or {@link PartyInventory#ID}), saved by the caller with the transfer. The card's {@code takes} keeps one row
     * per taker ({@code {id, name, quantity}}, in order of their first take): a repeated take adds to its row.
     */
    private ObjectNode takenCard(JsonNode card, String takerId, String takerName, int quantity) {
        if (!(sharedCardMessage(card.path("cardId").asText()) instanceof ObjectNode current))
            throw new IllegalArgumentException("Shared card is unavailable.");
        ObjectNode updated = current.deepCopy();
        ArrayNode takes = ((ObjectNode) updated.get("sharedCard")).withArray("takes");
        for (JsonNode row : takes) {
            if (takerId.equals(row.path("id").asText())) {
                ((ObjectNode) row).put("name", takerName).put("quantity", row.path("quantity").asInt(0) + quantity);
                return updated;
            }
        }
        takes.addObject().put("id", takerId).put("name", takerName).put("quantity", quantity);
        return updated;
    }

    /** Grabs units of a DM offer of the party inventory into the player's character (claimed on the party); returns the quantity. */
    private int grabFromParty(String playerId, JsonNode card, JsonNode request, JsonNode requested) throws IOException {
        Campaign.Actor targetActor = sheets().ownedActor(playerId, request.path("actorId").asText());
        ObjectNode target = sheets().storedSheet(targetActor.getId());
        if (target.isEmpty())
            throw new IllegalArgumentException("Create and save the receiving character first.");
        ObjectNode party = party().load();
        int remaining = ChatCards.remaining(party, card);
        if (remaining <= 0)
            throw new IllegalArgumentException("This is not an available transfer offer. Ask the owner to offer the item.");
        int quantity = grabQuantity(request, requested, remaining);
        ObjectNode beforeParty = party.deepCopy(), beforeTarget = target.deepCopy();
        ChatCards.transfer(party, target, card.path("category").asText(), card.path("item"), quantity);
        sheets().refreshCatalogSheet(party, beforeParty);
        sheets().refreshCatalogSheet(target, beforeTarget);
        String cardId = card.path("cardId").asText();
        ObjectNode claims = party.withObject("/transferClaims");
        claims.put(cardId, claims.path(cardId).asInt(0) + quantity);
        target.put("inventoryRevision", target.path("inventoryRevision").asLong(0) + 1);
        ObjectNode replacement = takenCard(card, targetActor.getId(), targetActor.getName(), quantity);
        commits().commitWithParty(Map.of(targetActor.getId(), target), party, replacement, List.of());
        sharedCards.put(cardId, replacement);
        return quantity;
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
            try {
                return campaign() == null ? 0 : offerRemaining(sharedCard);
            } catch (IOException e) {
                return 0;
            }
        }
    }

    /** Units of an offer that can still be grabbed: of a DM offer, the party inventory or an enabled actor's sheet. */
    private int offerRemaining(JsonNode card) throws IOException {
        if (cancelled(card)) return 0;
        if (card.path("fromDm").asBoolean(false)) return dmRemaining(card);
        String actorId = card.path("actorId").asText();
        if (PartyInventory.is(actorId)) return ChatCards.remaining(party().load(), card);
        Campaign.Actor actor = campaign().actor(actorId);
        return actor == null || actor.isDisabled() ? 0 : ChatCards.remaining(sheets().storedSheet(actorId), card);
    }

    /**
     * Moves units of a transfer offer into the party inventory ({@code {quantity}} or {@code {all: true}}): from a player's
     * sheet offer (claimed on that sheet, as a grab) or a DM offer (claimed on the card). Posts the party inventory chat
     * message as the player, or as the Gamemaster for the DM. A card of the party itself is refused.
     */
    void handleToParty(Context ctx) {
        synchronized (lock) {
            String playerId = players().isDmChat(ctx) ? "dm" : players().requirePlayer(ctx);
            if (playerId == null)
                return;
            try {
                JsonNode request = MAPPER.readTree(ctx.body());
                if (request == null || !request.isObject()) throw new IllegalArgumentException("Invalid transfer request.");
                if (request.has("all") && !request.get("all").isBoolean())
                    throw new IllegalArgumentException("Invalid grab quantity.");
                JsonNode requested = request.get("quantity");
                if (requested != null && (!requested.isIntegralNumber() || !requested.canConvertToInt() || requested.asInt() <= 0))
                    throw new IllegalArgumentException("Grab a whole quantity of at least 1.");
                JsonNode card = requireOpen(visibleCard(playerId, ctx.pathParam("id")));
                if (PartyInventory.is(card.path("actorId").asText())) {
                    json(ctx, 409, errorBody(TextCatalog.sharedText("party.error.cardSource")));
                    return;
                }
                if (card.path("item").has(LinkedGrants.ITEM)) {
                    json(ctx, 409, errorBody(TextCatalog.sharedText("party.error.linkedItem")));
                    return;
                }
                ObjectNode party = party().load();
                ObjectNode beforeParty = party.deepCopy();
                Map<String, ObjectNode> changed = new LinkedHashMap<>();
                boolean fromDm = card.path("fromDm").asBoolean(false);
                int quantity = fromDm ? dmOfferToParty(card, request, requested, party)
                        : sheetOfferToParty(card, request, requested, party, changed);
                String partyName = TextCatalog.sharedText("party.title");
                ObjectNode replacement = fromDm ? claimedDmCard(card, quantity, PartyInventory.ID, partyName)
                        : takenCard(card, PartyInventory.ID, partyName, quantity);
                sheets().refreshCatalogSheet(party, beforeParty);
                String category = card.path("category").asText();
                List<ObjectNode> lines = List.of("dm".equals(playerId)
                        ? party().dmChatLine(category, quantity, card.path("item"))
                        : party().chatLine(playerId, false, category, quantity, card.path("item")));
                commits().commitWithParty(changed, party, replacement, lines);
                sharedCards.put(card.path("cardId").asText(), replacement);
                if (fromDm) commits().stockChanged("");
                json(ctx, 200, MAPPER.createObjectNode().put("transferred", true).put("quantity", quantity));
            } catch (IllegalArgumentException e) {
                json(ctx, 409, errorBody(e.getMessage()));
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not complete the inventory transfer. Refresh both inventories before retrying."));
            }
        }
    }

    /** Whether the offerer cancelled a transfer offer (read from its current chat message). */
    private boolean cancelled(JsonNode card) {
        JsonNode current = sharedCardMessage(card.path("cardId").asText());
        return (current == null ? card : current.path("sharedCard")).path("cancelled").asBoolean(false);
    }

    /** The card when its offer was not cancelled; refuses a cancelled offer. */
    private JsonNode requireOpen(JsonNode card) {
        if (cancelled(card)) throw new IllegalArgumentException(TextCatalog.sharedText("offer.error.cancelled"));
        return card;
    }

    /**
     * Cancels a transfer offer: only its offerer (the player who posted it, or the DM page for its own offers) may. Units
     * already grabbed or moved to the party stay where they are; the offer only stops handing out more. Cancelling twice is
     * a no-op.
     */
    void handleCancelOffer(Context ctx) {
        synchronized (lock) {
            String playerId = players().isDmChat(ctx) ? "dm" : players().requirePlayer(ctx);
            if (playerId == null)
                return;
            try {
                String cardId = ctx.pathParam("id");
                if (!(sharedCardMessage(cardId) instanceof ObjectNode current) || !playerId.equals(current.path("fromId").asText())
                        || current.path("sharedCard").path("offerQuantity").asInt(0) <= 0)
                    throw new IllegalArgumentException(TextCatalog.sharedText("offer.error.notOwner"));
                if (!current.path("sharedCard").path("cancelled").asBoolean(false)) {
                    ObjectNode updated = current.deepCopy();
                    ObjectNode shared = (ObjectNode) updated.get("sharedCard");
                    shared.put("cancelled", true);
                    shared.put("available", 0);
                    store.replaceHistoryEntry(campaign().getId(), updated.path("id").asLong(), updated.path("ts").asLong(), updated);
                    sharedCards.put(cardId, updated);
                    commits().stockChanged(shared.path("actorId").asText());
                }
                json(ctx, 200, MAPPER.createObjectNode().put("cancelled", true));
            } catch (IllegalArgumentException e) {
                json(ctx, 409, errorBody(e.getMessage()));
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not cancel the transfer offer."));
            }
        }
    }

    /** A DM offer's units (gold, or a compendium entry) into the party inventory; returns the quantity. */
    private int dmOfferToParty(JsonNode card, JsonNode request, JsonNode requested, ObjectNode party) {
        String category = card.path("category").asText();
        if (!ChatCards.transferable(category))
            throw new IllegalArgumentException("This is not an available transfer offer.");
        int remaining = dmRemaining(card);
        if (remaining <= 0)
            throw new IllegalArgumentException("There is no more to grab.");
        int quantity = grabQuantity(request, requested, remaining);
        ChatCards.credit(party, category, card.path("item"), quantity, true);
        return quantity;
    }

    /** A player's sheet offer's units into the party (claimed on the source sheet, added to {@code changed}); returns the quantity. */
    private int sheetOfferToParty(JsonNode card, JsonNode request, JsonNode requested, ObjectNode party,
                                  Map<String, ObjectNode> changed) throws IOException {
        String sourceId = card.path("actorId").asText();
        Campaign.Actor sourceActor = campaign().actor(sourceId);
        if (sourceActor == null || sourceActor.isDisabled())
            throw new IllegalArgumentException("This is not an available transfer offer. Ask the owner to offer the item.");
        ObjectNode source = sheets().storedSheet(sourceId);
        int remaining = ChatCards.remaining(source, card);
        if (remaining <= 0)
            throw new IllegalArgumentException("This is not an available transfer offer. Ask the owner to offer the item.");
        int quantity = grabQuantity(request, requested, remaining);
        ObjectNode beforeSource = source.deepCopy();
        ChatCards.transfer(source, party, card.path("category").asText(), card.path("item"), quantity, true);
        sheets().refreshCatalogSheet(source, beforeSource);
        String cardId = card.path("cardId").asText();
        ObjectNode claims = source.withObject("/transferClaims");
        claims.put(cardId, claims.path(cardId).asInt(0) + quantity);
        source.put("inventoryRevision", source.path("inventoryRevision").asLong(0) + 1);
        changed.put(sourceId, source);
        return quantity;
    }
}
