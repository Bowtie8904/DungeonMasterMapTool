package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.text.TextCatalog;
import io.javalin.Javalin;
import io.javalin.http.Context;

import java.io.IOException;
import java.util.Map;

/**
 * Item links in chat: items a message came up with, which the player who sent it claims into one of their characters. A dice
 * preset roll keeps its items in {@code preset.items}; a report (a downtime table's {@code {item}} outcomes, see
 * {@link RestService}) in {@code itemLinks}: {@code [{line, name, claimedBy?}]}, {@code line} indexing the message text's lines.
 * Each item is claimed once ({@code claimedBy: {actorId, name}}), only by the message's sender ({@code fromId}).
 *
 * <p>Guarded by the shared lock.
 */
final class ItemLinkService extends SessionService {
    /** At most this many item links on one report. */
    static final int MAX_LINKS = 100;

    ItemLinkService(ServerContext session) {
        super(session);
    }

    @Override
    void registerRoutes(Javalin app) {
        app.post("/api/item-links/claim", ctx -> sheets().withSheetOperation(ctx, this::handleClaim));
    }

    /**
     * A report's item links from the items its sender's page names ({@code [{line, name}]}, {@code line} indexing the report
     * lines, which start at line {@code offset} of {@code text}): each must name a compendium weapon, armor, item or consumable
     * (spelled as the compendium does) that its line shows; any other is left out. Null when none is left.
     */
    ArrayNode reportLinks(JsonNode requested, String text, int offset) throws IOException {
        if (!requested.isArray()) return null;
        String[] lines = text.split("\n", -1);
        ArrayNode links = MAPPER.createArrayNode();
        for (JsonNode entry : requested) {
            if (links.size() >= MAX_LINKS) break;
            int line = entry.path("line").isInt() ? entry.path("line").asInt() + offset : -1;
            String name = entry.path("name").asText("").strip();
            if (line < offset || line >= lines.length || name.isEmpty()) continue;
            DicePresetService.CatalogItem item = dicePresets().findItem(name);
            if (item == null) continue;
            String canonical = item.entry().path("name").asText().strip();
            if (!lines[line].contains(canonical)) continue;
            links.addObject().put("line", line).put("name", canonical);
        }
        return links.isEmpty() ? null : links;
    }

    /**
     * The sender of a roll or report claims one of its items ({@code {id, ts, item, actorId}}: the message, the item's index
     * in its links, the receiving character): the item is added to the character as the DM's compendium "add" would, and the
     * message marks it claimed for everyone.
     */
    void handleClaim(Context ctx) {
        synchronized (lock) {
            String playerId = players().requirePlayer(ctx);
            if (playerId == null) return;
            ctx.header("Cache-Control", "no-store");
            try {
                JsonNode request = MAPPER.readTree(ctx.body());
                if (request == null || !request.isObject()) throw new IllegalArgumentException("Invalid claim request.");
                if (campaign() == null) throw new IllegalArgumentException("No online session is running.");
                JsonNode found = store.historyEntry(campaign().getId(), request.path("id").asLong(-1), request.path("ts").asLong(-1));
                if (!(found instanceof ObjectNode message)) throw new IllegalArgumentException(TextCatalog.sharedText("itemLinks.notVisible"));
                boolean roll = "roll".equals(message.path("type").asText());
                if (!playerId.equals(message.path("fromId").asText()))
                    throw new IllegalArgumentException(TextCatalog.sharedText("itemLinks.notYours", Map.of("name", message.path("from").asText())));
                int index = request.path("item").asInt(-1);
                JsonNode item = links(message, roll).path(index);
                if (!item.isObject()) throw new IllegalArgumentException(TextCatalog.sharedText("itemLinks.notVisible"));
                String name = item.path("name").asText();
                if (item.has("claimedBy"))
                    throw new IllegalArgumentException(TextCatalog.sharedText("itemLinks.claimed",
                            Map.of("item", name, "name", item.path("claimedBy").path("name").asText())));
                Campaign.Actor actor = sheets().ownedActor(playerId, request.path("actorId").asText());
                ObjectNode sheet = sheets().storedSheet(actor.getId());
                if (sheet.isEmpty()) throw new IllegalArgumentException("Create and save the receiving character first.");
                DicePresetService.CatalogItem entry = dicePresets().findItem(name);
                if (entry == null) throw new IllegalArgumentException(TextCatalog.sharedText("itemLinks.unavailable", Map.of("item", name)));
                ObjectNode before = sheet.deepCopy();
                CompendiumEntries.add(sheet, entry.category(), entry.entry());
                sheets().refreshCatalogSheet(sheet, before);
                sheet.put("inventoryRevision", sheet.path("inventoryRevision").asLong(0) + 1);
                ObjectNode updated = message.deepCopy();
                ((ObjectNode) links(updated, roll).get(index)).putObject("claimedBy").put("actorId", actor.getId()).put("name", actor.getName());
                store.saveSheetsAndRoll(campaign().getId(), Map.of(actor.getId(), sheet), updated);
                commits().inventoryChanged(actor, sheet);
                if (roll) dice().broadcastRollUpdate(updated);
                else chat().broadcastChatUpdate(updated);
                LOG.info("{} claimed {} from message {} for {}", players().playerName(playerId), name, message.path("id").asLong(), actor.getName());
                json(ctx, 200, MAPPER.createObjectNode().put("claimed", true).put("target", actor.getName()));
            } catch (IllegalArgumentException e) {
                json(ctx, 409, errorBody(e.getMessage()));
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not add the item to the character."));
            }
        }
    }

    /** A message's item links: a preset roll's {@code preset.items}, a report's {@code itemLinks}. */
    private static JsonNode links(JsonNode message, boolean roll) {
        return roll ? message.path("preset").path("items") : message.path("itemLinks");
    }
}
