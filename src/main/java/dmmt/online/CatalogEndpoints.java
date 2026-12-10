package dmmt.online;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.protocol.ServerMessage;
import dmmt.online.text.TextCatalog;
import io.javalin.Javalin;
import io.javalin.http.Context;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Catalog and compendium endpoints: the player compendium (index and categories, with revisions), the shared texts,
 * and the DM's compendium window (copies, entry saves, adding entries to sheets and linking them in chat).
 *
 * <p>Locking: the DM handlers hold the shared lock; the read-only player endpoints take none ({@link HostCatalog} is
 * thread-safe).
 */
final class CatalogEndpoints extends SessionService {
    private static final Pattern COMPENDIUM_NAME = Pattern.compile("[a-z0-9-]{1,64}");

    CatalogEndpoints(ServerContext session) {
        super(session);
    }

    @Override
    void registerRoutes(Javalin app) {
        app.get("/api/texts", this::handleTexts);
        app.get("/api/compendium", this::handleCompendiumIndex);
        app.get("/api/compendium/{category}", this::handleCompendiumCategory);
        app.get("/api/dm/compendium/actors", this::handleDmCompendiumActors);
        app.get("/api/dm/catalog/{category}", this::handleCatalogCopy);
        app.post("/api/dm/catalog/{category}/entries", ctx -> handleCatalogEntry(ctx, "create"));
        app.get("/api/dm/catalog/{category}/entries/{id}", ctx -> handleCatalogEntry(ctx, "read"));
        app.put("/api/dm/catalog/{category}/entries/{id}", ctx -> handleCatalogEntry(ctx, "overwrite"));
        app.post("/api/dm/compendium/add", ctx -> sheets().withSheetOperation(ctx, request -> handleDmCompendiumAction(request, false)));
        app.post("/api/dm/compendium/link", ctx -> sheets().withSheetOperation(ctx, request -> handleDmCompendiumAction(request, true)));
        app.post("/api/dm/compendium/offer", ctx -> sheets().withSheetOperation(ctx, this::handleDmCompendiumOffer));
    }

    HostCatalog.Diagnostics catalogDiagnostics() {
        return hostCatalog.diagnostics();
    }

    void handleDmCompendiumActors(Context ctx) {
        synchronized (lock) {
            if (!players().requireDmCompendium(ctx)) return;
            ArrayNode actors = MAPPER.createArrayNode();
            // The party inventory is the first choice of the add picker.
            actors.addObject().put("id", PartyInventory.ID).put("name", TextCatalog.sharedText("party.title")).put("party", true);
            for (Campaign.Actor actor : campaign().getActors()) {
                Campaign.Player owner = campaign().player(actor.getOwnerId());
                if (owner != null)
                    actors.addObject().put("id", actor.getId()).put("name", actor.getName() + " (" + owner.getName() + ")");
            }
            json(ctx, 200, actors);
        }
    }

    /** "Customize copy" support: reads a copyable catalog (the combined envelope and its revision). Copies are saved as new entries. */
    void handleCatalogCopy(Context ctx) {
        synchronized (lock) {
            if (!players().requireDmCompendium(ctx)) return;
            ctx.header("Cache-Control", "no-store");
            String category = ctx.pathParam("category");
            try {
                CatalogFiles.Document document = CatalogFiles.readCopyable(host.compendiumDirectory(), category);
                ObjectNode response = MAPPER.createObjectNode().put("revision", document.revision());
                response.set("file", document.file());
                json(ctx, 200, response);
            } catch (CatalogFiles.Rejected e) {
                json(ctx, e.status(), errorBody(e.getMessage()));
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not read the " + category + " catalog."));
            }
        }
    }

    /**
     * The hosting DM's entry saves (any category). {@code read}: {@code GET .../entries/{id}} returns
     * {@code {id, file, revision, entry}}, the revision being the sha256 of the entry file. {@code overwrite}:
     * {@code PUT .../entries/{id}} with {@code {revision, entry}} replaces the entry in its file (same id; 409 when the file
     * changed since that revision; 400 with {@code diagnostics} when the validator rejects it) after backing the old file up.
     * {@code create}: {@code POST .../entries} with {@code {name, entry}} saves a separate entry under a required, unique name
     * with an id derived from it. Writes answer {@code {id, file, revision, backup?}}, drop the cached category and broadcast
     * {@code catalogChanged}, so every compendium reloads and open sheets request current rules (linked rows follow).
     */
    void handleCatalogEntry(Context ctx, String action) {
        synchronized (lock) {
            if (!players().requireDmCompendium(ctx)) return;
            ctx.header("Cache-Control", "no-store");
            String category = ctx.pathParam("category");
            Path directory = host.compendiumDirectory();
            try {
                if ("read".equals(action)) {
                    CatalogFiles.Entry entry = CatalogFiles.readEntry(directory, category, ctx.pathParam("id"));
                    ObjectNode response = MAPPER.createObjectNode().put("id", ctx.pathParam("id")).put("file", entry.file())
                            .put("revision", entry.revision());
                    response.set("entry", entry.entry());
                    json(ctx, 200, response);
                    return;
                }
                if (ctx.bodyAsBytes().length > CatalogFiles.MAX_BYTES) {
                    json(ctx, 413, errorBody("The entry is too large."));
                    return;
                }
                JsonNode request;
                try {
                    request = MAPPER.readTree(ctx.body());
                } catch (JsonProcessingException e) {
                    throw new CatalogFiles.Rejected(400, "Invalid entry request JSON.");
                }
                if (request == null || !(request.get("entry") instanceof ObjectNode entry))
                    throw new CatalogFiles.Rejected(400, "Specify the entry to save.");
                CatalogFiles.Saved saved;
                try {
                    if ("overwrite".equals(action)) {
                        if (!request.path("revision").isTextual())
                            throw new CatalogFiles.Rejected(400, "Specify the revision of the entry file the changes started from.");
                        saved = CatalogFiles.overwriteEntry(directory, category, ctx.pathParam("id"), request.path("revision").asText(), entry);
                    } else {
                        if (!request.path("name").isTextual()) throw new CatalogFiles.Rejected(400, "Enter a name for the new entry.");
                        saved = CatalogFiles.createEntry(directory, category, request.path("name").asText(), entry);
                    }
                } finally {
                    hostCatalog.invalidate(directory, category);
                }
                channels().broadcast(messageJson(new ServerMessage.CatalogChanged()));
                ObjectNode response = MAPPER.createObjectNode().put("id", saved.id()).put("file", saved.file()).put("revision", saved.revision());
                if (saved.backup() != null) response.put("backup", saved.backup());
                json(ctx, 200, response);
            } catch (CatalogFiles.Rejected e) {
                ObjectNode body = errorBody(e.getMessage());
                if (e.diagnostics() != null) body.set("diagnostics", e.diagnostics());
                json(ctx, e.status(), body);
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not read or atomically update the " + category
                        + " catalog. Check that the Daggerheart data folder is writable."));
            }
        }
    }

    JsonNode compendiumDocument(String category) throws IOException {
        if (host.compendiumDirectory() == null || !COMPENDIUM_NAME.matcher(category).matches())
            throw new IllegalArgumentException("Unknown compendium category.");
        JsonNode document = sheets().catalogs().document(category);
        if (document == null) throw new IllegalArgumentException("Unknown compendium category.");
        return document;
    }

    void handleDmCompendiumAction(Context ctx, boolean link) {
        synchronized (lock) {
            if (!players().requireDmCompendium(ctx)) return;
            if (ctx.bodyAsBytes().length > config.maxMessageBytes()) {
                json(ctx, 413, errorBody("Compendium request is too large."));
                return;
            }
            try {
                JsonNode request = MAPPER.readTree(ctx.body());
                if (request == null || !request.isObject())
                    throw new IllegalArgumentException("Invalid compendium request.");
                String category = request.path("category").asText();
                JsonNode document = compendiumDocument(category);
                JsonNode entry = CompendiumEntries.entry(document, request.path("entryId").asText());
                if (link) {
                    ObjectNode item = ChatCards.compendiumItem(document, entry.path("id").asText());
                    cards().publishSharedCard("dm", "DM", "", "Compendium - " + document.path("label").asText(),
                            "feature", item, 0, "", true);
                    json(ctx, 200, MAPPER.createObjectNode().put("linked", true));
                } else if (PartyInventory.is(request.path("actorId").asText())) {
                    ObjectNode party = party().load();
                    ObjectNode previous = party.deepCopy();
                    ObjectNode row = CompendiumEntries.addToParty(party, category, entry);
                    String moved = "armor".equals(category) ? "armor" : "weapons".equals(category) ? "weapon" : "item";
                    party().saveAlone(party, previous, List.of(party().dmChatLine(moved, 1, row)));
                    json(ctx, 200, MAPPER.createObjectNode().put("target", TextCatalog.sharedText("party.title")));
                } else {
                    Campaign.Actor actor = campaign().actor(request.path("actorId").asText());
                    if (actor == null || campaign().player(actor.getOwnerId()) == null)
                        throw new IllegalArgumentException("Choose a player-owned campaign character.");
                    ObjectNode sheet = sheets().storedSheet(actor.getId());
                    ObjectNode before = sheet.deepCopy();
                    String target = CompendiumEntries.add(sheet, category, entry);
                    sheets().refreshCatalogSheet(sheet, before);
                    sheet.put("inventoryRevision", sheet.path("inventoryRevision").asLong() + 1);
                    if ("domain-cards".equals(category))
                        sheet.put("compendiumRevision", sheet.path("compendiumRevision").asLong() + 1);
                    if (sheet.toString().getBytes(StandardCharsets.UTF_8).length > SheetStore.MAX_SHEET_BYTES)
                        throw new IllegalArgumentException("The receiving character sheet is too large.");
                    store.saveSheet(campaign().getId(), actor.getId(), sheet.toString());
                    commits().inventoryChanged(actor, sheet);
                    json(ctx, 200, MAPPER.createObjectNode().put("target", target));
                }
            } catch (JsonProcessingException e) {
                json(ctx, 400, errorBody("Invalid compendium request or data."));
            } catch (IllegalArgumentException e) {
                json(ctx, 400, errorBody(e.getMessage()));
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not read the compendium or save the character sheet/chat link."));
            }
        }
    }

    /** The most units of one compendium entry a DM transfer offer hands out. */
    static final int MAX_OFFER = 99;

    /**
     * Posts a DM transfer offer of a compendium entry ({@code {category, entryId, quantity}}, armor, a weapon, gear or a
     * consumable, 1 to {@link #MAX_OFFER} units) to the public chat. It has no source sheet: players grab units into their
     * characters (or move them to the party) until the offered quantity is used up or the DM cancels it.
     */
    void handleDmCompendiumOffer(Context ctx) {
        synchronized (lock) {
            if (!players().requireDmCompendium(ctx)) return;
            if (ctx.bodyAsBytes().length > config.maxMessageBytes()) {
                json(ctx, 413, errorBody("Compendium request is too large."));
                return;
            }
            try {
                JsonNode request = MAPPER.readTree(ctx.body());
                if (request == null || !request.isObject())
                    throw new IllegalArgumentException("Invalid compendium request.");
                JsonNode quantity = request.path("quantity");
                if (!quantity.isIntegralNumber() || !quantity.canConvertToInt() || quantity.asInt() < 1 || quantity.asInt() > MAX_OFFER)
                    throw new IllegalArgumentException(TextCatalog.sharedText("compendium.offer.error.quantity", Map.of("max", MAX_OFFER)));
                String category = request.path("category").asText();
                JsonNode entry = CompendiumEntries.entry(compendiumDocument(category), request.path("entryId").asText());
                CompendiumEntries.OfferRow row = CompendiumEntries.offerRow(category, entry);
                ObjectNode card = cards().publishSharedCard("dm", "DM", "", "Gamemaster", row.category(), row.item(),
                        quantity.asInt(), "", false, true);
                json(ctx, 200, card);
            } catch (JsonProcessingException e) {
                json(ctx, 400, errorBody("Invalid compendium request or data."));
            } catch (IllegalArgumentException e) {
                json(ctx, 400, errorBody(e.getMessage()));
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not read the compendium or post the transfer offer."));
            }
        }
    }

    void handleCompendiumIndex(Context ctx) {
        if (!players().isDmCompendium(ctx) && !players().isDmChat(ctx) && players().requirePlayer(ctx) == null) {
            return;
        }
        ArrayNode categories = MAPPER.createArrayNode();
        HostCatalog.Snapshot catalogs;
        try {
            catalogs = sheets().catalogs();
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not read catalog revisions."));
            return;
        }
        for (String name : catalogs.categories()) {
            if (!COMPENDIUM_NAME.matcher(name).matches()) continue;
            try {
                ObjectNode category = catalogs.summary(name);
                if (category != null) categories.add(category);
            } catch (IOException e) {
                // A malformed homebrew file is skipped, never served from a stale revision.
                LOG.warn("Skipping compendium category " + name + ": " + e.getMessage(), e);
            }
        }
        ObjectNode body = MAPPER.createObjectNode();
        body.set("categories", categories);
        // The DM window polls the index; a content revision picks up direct JSON file edits.
        if (players().isDmCompendium(ctx)) {
            try {
                StringBuilder revisions = new StringBuilder();
                for (String category : CatalogFiles.CATEGORIES) {
                    String revision = catalogs.revision(category);
                    if (revision != null) revisions.append(category).append(revision);
                }
                body.put("revision", CampaignStore.sha256(revisions.toString().getBytes(StandardCharsets.UTF_8)));
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not read catalog revisions."));
                return;
            }
        }
        if (catalogNotModified(ctx, CampaignStore.sha256(body.toString().getBytes(StandardCharsets.UTF_8)))) return;
        json(ctx, 200, body);
    }

    private boolean catalogNotModified(Context ctx, String revision) {
        String etag = "\"" + revision + "\"";
        ctx.header("Cache-Control", "private, no-cache");
        ctx.header("Vary", "Cookie, Authorization");
        ctx.header("ETag", etag);
        String matches = ctx.header("If-None-Match");
        if (matches != null) for (String match : matches.split(",")) {
            String value = match.strip();
            if (value.startsWith("W/")) value = value.substring(2);
            if (etag.equals(value) || "*".equals(value)) {
                ctx.status(304);
                return true;
            }
        }
        return false;
    }

    /**
     * The shared texts file ({@code texts.json} of the catalog folder, validated by {@link TextCatalog}) for players, the
     * DM's compendium and DM-opened sheets, with the catalogs' revision headers. The session's snapshot the host itself
     * uses (read when hosting started), so pages and host agree for the whole session.
     */
    void handleTexts(Context ctx) {
        if (!players().isDmCompendium(ctx) && !players().isDmChat(ctx) && players().requirePlayer(ctx) == null) {
            return;
        }
        try {
            byte[] bytes = (session.texts() != null ? session.texts() : TextCatalog.current()).bytes();
            if (catalogNotModified(ctx, CampaignStore.sha256(bytes))) return;
            ctx.status(200).contentType("application/json").result(bytes);
        } catch (TextCatalog.InvalidTexts e) {
            LOG.warn(e.getMessage());
            json(ctx, 500, errorBody(e.getMessage()));
        }
    }

    void handleCompendiumCategory(Context ctx) {
        if (!players().isDmCompendium(ctx) && !players().isDmChat(ctx) && players().requirePlayer(ctx) == null) {
            return;
        }
        String name = ctx.pathParam("category");
        if (host.compendiumDirectory() == null || !COMPENDIUM_NAME.matcher(name).matches()) {
            json(ctx, 404, errorBody("Unknown compendium category"));
            return;
        }
        try {
            HostCatalog.Snapshot catalogs = sheets().catalogs();
            byte[] bytes = catalogs.bytes(name);
            if (bytes == null) {
                json(ctx, 404, errorBody("Unknown compendium category"));
                return;
            }
            if (catalogNotModified(ctx, catalogs.revision(name))) return;
            ctx.status(200).contentType("application/json").result(bytes);
        } catch (IOException e) {
            json(ctx, 500, errorBody("Compendium unavailable"));
        }
    }
}
