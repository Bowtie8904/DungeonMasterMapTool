package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.text.TextCatalog;
import io.javalin.Javalin;
import io.javalin.http.Context;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * The campaign's shared party inventory ({@link PartyInventory}): reading it ({@code GET /api/party-inventory}, with its
 * revision as ETag), the DM's and players' whole-state edits ({@code PUT}, silent), and a player taking units into one of
 * their characters or putting units in from one ({@code POST .../take}, {@code .../put}), each with a chat message as that
 * player (a {@code partyEvent} card, the text its fallback). Every change is announced to the players as {@code partyInventory}; the DM's page polls.
 *
 * <p>Auth: the DM chat bearer ({@code "dm"}) or a player (a DM sheet acts as its character's owner). Locking: every
 * handler holds the shared lock.
 */
final class PartyInventoryService extends SessionService {
    PartyInventoryService(ServerContext session) {
        super(session);
    }

    @Override
    void registerRoutes(Javalin app) {
        app.get("/api/party-inventory", ctx -> sheets().withSheetOperation(ctx, this::handleRead));
        app.put("/api/party-inventory", ctx -> sheets().withSheetOperation(ctx, this::handleEdit));
        app.post("/api/party-inventory/take", ctx -> sheets().withSheetOperation(ctx, request -> handleMove(request, true)));
        app.post("/api/party-inventory/put", ctx -> sheets().withSheetOperation(ctx, request -> handleMove(request, false)));
    }

    /** The stored party inventory, completed and hydrated from the catalogs as a sheet's rows are. */
    ObjectNode load() throws IOException {
        String stored = store.loadSheet(campaign().getId(), PartyInventory.ID);
        JsonNode parsed = stored == null ? null : MAPPER.readTree(stored);
        ObjectNode party = PartyInventory.normalize(parsed instanceof ObjectNode object ? object : MAPPER.createObjectNode());
        sheets().refreshCatalogSheet(party, null);
        return party;
    }

    /** A change of the party alone (a whole-state edit): saved, then announced. */
    void saveAlone(ObjectNode party, ObjectNode previous) throws IOException {
        saveAlone(party, previous, List.of());
    }

    /** A change of the party alone with its chat messages (the DM's compendium add): saved in one journal, then announced. */
    void saveAlone(ObjectNode party, ObjectNode previous, List<ObjectNode> messages) throws IOException {
        sheets().refreshCatalogSheet(party, previous);
        commits().commitWithParty(Map.of(), party, null, messages);
    }

    private String requester(Context ctx) {
        return players().isDmChat(ctx) ? "dm" : players().requirePlayer(ctx);
    }

    void handleRead(Context ctx) {
        synchronized (lock) {
            if (requester(ctx) == null) return;
            ctx.header("Cache-Control", "no-store");
            try {
                if (campaign() == null) throw new IOException("No campaign");
                ObjectNode party = load();
                String etag = "\"" + PartyInventory.revision(party) + "\"";
                ctx.header("ETag", etag);
                String matches = ctx.header("If-None-Match");
                if (matches != null) for (String match : matches.split(",")) {
                    if (etag.equals(match.strip())) {
                        ctx.status(304);
                        return;
                    }
                }
                json(ctx, 200, PartyInventory.state(party));
            } catch (IOException | IllegalArgumentException e) {
                LOG.warn("Could not read the party inventory: " + e.getMessage());
                json(ctx, 500, errorBody(TextCatalog.sharedText("party.error.unavailable")));
            }
        }
    }

    void handleEdit(Context ctx) {
        synchronized (lock) {
            if (requester(ctx) == null) return;
            ctx.header("Cache-Control", "no-store");
            if (ctx.bodyAsBytes().length > SheetStore.MAX_SHEET_BYTES) {
                json(ctx, 413, errorBody("The party inventory is too large."));
                return;
            }
            ObjectNode party;
            try {
                party = load();
            } catch (IOException e) {
                json(ctx, 500, errorBody(TextCatalog.sharedText("party.error.unavailable")));
                return;
            }
            ObjectNode next;
            try {
                JsonNode request = MAPPER.readTree(ctx.body());
                next = PartyInventory.applyEdit(party, request);
                if (request.path("revision").asLong() != PartyInventory.revision(party)) {
                    ObjectNode body = errorBody(TextCatalog.sharedText("party.error.stale"));
                    body.set("party", PartyInventory.state(party));
                    json(ctx, 409, body);
                    return;
                }
            } catch (IllegalArgumentException e) {
                json(ctx, 400, errorBody(e.getMessage()));
                return;
            } catch (IOException e) {
                json(ctx, 400, errorBody("Invalid party inventory save."));
                return;
            }
            try {
                saveAlone(next, party);
                json(ctx, 200, PartyInventory.state(next));
            } catch (IllegalArgumentException e) {
                json(ctx, 400, errorBody(e.getMessage()));
            } catch (IOException e) {
                json(ctx, 500, errorBody(TextCatalog.sharedText("party.error.unavailable")));
            }
        }
    }

    /** A player's take (party to their character) or put (their character to the party); see the class comment. */
    void handleMove(Context ctx, boolean take) {
        synchronized (lock) {
            if (players().isDmChat(ctx)) {
                json(ctx, 403, errorBody(TextCatalog.sharedText("party.error.noCharacter")));
                return;
            }
            String playerId = players().requirePlayer(ctx);
            if (playerId == null) return;
            try {
                JsonNode request = MAPPER.readTree(ctx.body());
                if (request == null || !request.isObject()) throw new IllegalArgumentException("Invalid party inventory request.");
                String category = request.path("category").asText();
                if (!ChatCards.transferable(category)) throw new IllegalArgumentException("Choose gold, an item, a weapon or armor.");
                JsonNode requested = request.get("quantity");
                if (requested != null && (!requested.isIntegralNumber() || !requested.canConvertToInt() || requested.asInt() <= 0))
                    throw new IllegalArgumentException("Move a whole quantity of at least 1.");
                int quantity = requested == null ? 1 : requested.asInt();
                Campaign.Actor actor = campaign().actor(request.path("actorId").asText());
                if (actor == null || !playerId.equals(actor.getOwnerId()) || actor.isDisabled()) {
                    json(ctx, 409, errorBody(TextCatalog.sharedText("party.error.noCharacter")));
                    return;
                }
                ObjectNode sheet = sheets().storedSheet(actor.getId());
                if (sheet.isEmpty()) {
                    json(ctx, 409, errorBody(TextCatalog.sharedText("party.error.notCreated")));
                    return;
                }
                ObjectNode party = load();
                ObjectNode source = take ? party : sheet;
                JsonNode item = ChatCards.GOLD.equals(category) ? ChatCards.goldItem() : request.path("item");
                ObjectNode row = ChatCards.GOLD.equals(category) ? ChatCards.goldItem() : resolve(source, category, item);
                if (!take && row != null && row.has(LinkedGrants.ITEM)) {
                    json(ctx, 409, errorBody(TextCatalog.sharedText("party.error.linkedItem")));
                    return;
                }
                int available = row == null ? 0 : ChatCards.available(source, category, row);
                if (available < quantity) {
                    ObjectNode body = errorBody(TextCatalog.sharedText("party.error.notAvailable", Map.of("available", available)));
                    json(ctx, 409, body.put("available", available));
                    return;
                }
                ObjectNode beforeParty = party.deepCopy(), beforeSheet = sheet.deepCopy();
                ChatCards.transfer(source, take ? sheet : party, category, row, quantity, !take);
                sheets().refreshCatalogSheet(party, beforeParty);
                sheets().refreshCatalogSheet(sheet, beforeSheet);
                sheet.put("inventoryRevision", sheet.path("inventoryRevision").asLong(0) + 1);
                ObjectNode line = chatLine(playerId, take, category, quantity, row);
                commits().commitWithParty(Map.of(actor.getId(), sheet), party, null, List.of(line));
                ObjectNode response = MAPPER.createObjectNode();
                response.set("party", PartyInventory.state(party));
                json(ctx, 200, response.put("quantity", quantity));
            } catch (IllegalArgumentException e) {
                json(ctx, 409, errorBody(e.getMessage()));
            } catch (IOException e) {
                json(ctx, 500, errorBody(TextCatalog.sharedText("party.error.unavailable")));
            }
        }
    }

    /** The row of {@code source} matching the client's copy, or null when it holds none. */
    private static ObjectNode resolve(ObjectNode source, String category, JsonNode item) {
        try {
            return ChatCards.resolve(source, category, item);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * The player's chat message of a take or put (as their character, like any of their messages): the one-line text and
     * the {@code partyEvent} the chat shows as a party inventory card.
     */
    ObjectNode chatLine(String playerId, boolean take, String category, int quantity, JsonNode row) {
        return partyMessage(playerId, campaign().player(playerId).getName(), take, category, quantity, row);
    }

    /** The DM's chat message of a put (To party on a transfer card, an add from the DM compendium), as the Gamemaster. */
    ObjectNode dmChatLine(String category, int quantity, JsonNode row) {
        return partyMessage("dm", "DM", false, category, quantity, row);
    }

    private ObjectNode partyMessage(String fromId, String fromName, boolean take, String category, int quantity, JsonNode row) {
        boolean gold = ChatCards.GOLD.equals(category);
        String text = gold
                ? TextCatalog.sharedText(take ? "party.chat.takeGold" : "party.chat.putGold", Map.of("amount", quantity))
                : TextCatalog.sharedText(take ? "party.chat.take" : "party.chat.put",
                        Map.of("quantity", quantity, "item", row.path("name").asText()));
        ObjectNode message = chat().chatMessage(fromId, fromName, null, ChatService.clip(text));
        ObjectNode event = message.putObject("partyEvent").put("direction", take ? "take" : "put").put("category", category)
                .put("quantity", quantity);
        if (!gold && row instanceof ObjectNode object) {
            // The moved row as stored, without its automation (large, not shown) and its stack count (the event has its own).
            ObjectNode item = object.deepCopy();
            item.remove(List.of("automation", "qty"));
            event.set("item", item);
        }
        return message;
    }
}
