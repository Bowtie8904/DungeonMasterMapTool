package dmmt.online;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.javalin.Javalin;
import io.javalin.http.Context;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;

/**
 * The character sheet HTTP endpoints: reading a sheet, saving or patching it with version checks, renaming its actor,
 * and the Demiplane import.
 *
 * <p>Locking: the handlers hold the shared lock while they read and write sheets; the Demiplane import downloads without it,
 * limited by {@link #demiplaneDownloads}.
 */
final class SheetService extends SessionService {
    // Thread-safe; limits concurrent Demiplane imports.
    private final Semaphore demiplaneDownloads = new Semaphore(2);

    /**
     * The {@link #partyFingerprint()} at which a sheet read's party pass last changed nothing (guarded by the lock); null
     * before the first read and after a pass that changed sheets.
     */
    private String settledParty;

    SheetService(ServerContext session) {
        super(session);
    }

    /**
     * Everything a sheet read's party pass ({@link SheetCommits#normalizeDeathChanges}) reads: the campaign's actors (who is
     * disabled, who owns them), every stored sheet and the catalog revisions. The pass loaded and refreshed every party sheet
     * on each read (about 0.3 s with a full party, holding the lock); while these are unchanged since a pass that changed
     * nothing, it would change nothing again. Every host write of a sheet, a direct file edit and a catalog edit change it.
     */
    private String partyFingerprint() throws IOException {
        Campaign c = campaign();
        StringBuilder inputs = new StringBuilder(c.getId());
        for (Campaign.Actor actor : c.getActors()) {
            String owner = actor.getOwnerId();
            String stored = store.loadSheet(c.getId(), actor.getId());
            inputs.append('\n').append(actor.getId()).append(' ').append(actor.isDisabled()).append(' ').append(owner)
                    .append(' ').append(owner != null && c.player(owner) != null).append(' ')
                    .append(stored == null ? "-" : CampaignStore.sha256(stored.getBytes(StandardCharsets.UTF_8)));
        }
        HostCatalog.Snapshot catalogs = sheets().catalogs();
        for (String category : catalogs.categories()) inputs.append('\n').append(category).append(' ').append(catalogs.revision(category));
        return CampaignStore.sha256(inputs.toString().getBytes(StandardCharsets.UTF_8));
    }

    /**
     * The party pass of a sheet read, under the lock: settles the party ({@link SheetCommits#normalizeDeathChanges}) and saves
     * and sends what it changed, unless nothing it reads changed since a pass that changed nothing.
     */
    private void settleParty() throws IOException {
        Campaign c = campaign();
        if (c == null) return;
        String fingerprint = partyFingerprint();
        if (fingerprint.equals(settledParty)) return;
        Map<String, ObjectNode> grants = new LinkedHashMap<>();
        commits().normalizeDeathChanges(grants);
        if (!grants.isEmpty()) {
            commits().persistFeatureSheets(grants, null, false);
            for (var entry : grants.entrySet()) commits().sendFeatureState(c.actor(entry.getKey()), entry.getValue());
        }
        // A pass that changed sheets changed the fingerprint too: the next read checks again.
        settledParty = grants.isEmpty() ? fingerprint : null;
    }

    /**
     * Runs a sheet read's party pass when hosting starts (the catalogs were read just before, without the lock), so the first
     * sheet the DM or a player opens does not wait for it: the first pass of a session refreshes every party sheet from
     * freshly read catalogs, about a second while the lock is held.
     */
    void settlePartyAtStart() {
        synchronized (lock) {
            try {
                sheets().withSheetOperation(this::settleParty);
            } catch (IOException | RuntimeException e) {
                // The first sheet read settles the party instead, and reports a problem to its reader.
                LOG.debug("Could not settle the party when hosting started", e);
            }
        }
    }

    @Override
    void registerRoutes(Javalin app) {
        app.get("/api/sheet/{id}", ctx -> sheets().withSheetOperation(ctx, this::handleSheet));
        app.put("/api/sheet/{id}", ctx -> sheets().withSheetOperation(ctx, this::handleSheetSave));
        app.post("/api/sheet/{id}/demiplane", this::handleDemiplaneImport);
    }

    void handleSheet(Context ctx) {
        synchronized (lock) {
            String playerId = players().requirePlayer(ctx);
            if (playerId == null) {
                return;
            }
            Campaign c = campaign();
            Campaign.Actor actor = c == null ? null : c.actor(ctx.pathParam("id"));
            if (actor == null || !playerId.equals(actor.getOwnerId())) {
                json(ctx, 404, errorBody("Unknown actor"));
                return;
            }
            ctx.header("Cache-Control", "no-store");
            try {
                settleParty();
                json(ctx, 200, sheetState(actor));
            } catch (SheetReferences.MissingReference e) {
                json(ctx, 500, errorBody(e.getMessage()));
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not read the character sheet."));
                return;
            }
        }
    }

    private ObjectNode sheetState(Campaign.Actor actor) throws IOException {
        String stored = store.loadSheet(campaign().getId(), actor.getId());
        ObjectNode body = MAPPER.createObjectNode().put("actorId", actor.getId()).put("saved", true)
                .put("name", actor.getName()).put("testingCharacter", actor.isTestingCharacter())
                .put("disabled", actor.isDisabled()).put("version", sheetVersion(stored, actor));
        if (stored == null) body.putNull("sheet");
        else {
            ObjectNode sheet = sheets().hydrateSheet(actor.getId(), stored);
            setSheetName(sheet, actor.getName());
            body.set("sheet", sheet);
        }
        return body;
    }

    void actionResponse(Context ctx, String playerId, Campaign.Actor actor) {
        ObjectNode response = MAPPER.createObjectNode().put("ok", true);
        if ("1".equals(ctx.header("X-DMMT-Sheet-Response")) && actor != null
                && playerId.equals(actor.getOwnerId())) {
            try {
                ObjectNode state = sheetState(actor);
                ObjectNode representation = response.putObject("sheetState");
                for (String field : List.of("actorId", "version", "sheet", "testingCharacter"))
                    representation.set(field, state.get(field));
            } catch (IOException | RuntimeException e) {
                // The action is already committed. Fall back to the legacy refresh, never report a failed mutation.
                LOG.warn("Could not include the committed sheet response", e);
            }
        }
        ctx.header("Cache-Control", "no-store");
        json(ctx, 200, response);
    }

    void handleDemiplaneImport(Context ctx) {
        ctx.header("Cache-Control", "no-store");
        synchronized (lock) {
            String playerId = players().requirePlayer(ctx);
            if (playerId == null) return;
            Campaign.Actor actor = campaign() == null ? null : campaign().actor(ctx.pathParam("id"));
            if (actor == null || !playerId.equals(actor.getOwnerId()) || actor.isDisabled()) {
                json(ctx, 403, errorBody("Only an enabled actor's owner can import its character."));
                return;
            }
            try {
                String stored = store.loadSheet(campaign().getId(), actor.getId());
                JsonNode sheet = stored == null ? MAPPER.createObjectNode() : MAPPER.readTree(stored);
                if (!sheet.path("className").asText("").isBlank()
                        || sheet.path("mancer").path("done").asBoolean(false)) {
                    json(ctx, 409, errorBody("Import is only available before creating this character."));
                    return;
                }
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not check the actor's current sheet."));
                return;
            }
        }
        if (ctx.bodyAsBytes().length > 4096) {
            json(ctx, 413, errorBody("The import link is too long."));
            return;
        }
        try {
            JsonNode request = MAPPER.readTree(ctx.body());
            if (request == null || !request.path("url").isTextual())
                throw new IllegalArgumentException("Enter a Demiplane character link.");
            if (!demiplaneDownloads.tryAcquire()) {
                json(ctx, 429, errorBody("Other character imports are in progress. Try again shortly."));
                return;
            }
            try { json(ctx, 200, DemiplaneImport.fetch(request.path("url").textValue())); }
            finally { demiplaneDownloads.release(); }
        } catch (IllegalArgumentException | JsonProcessingException e) {
            json(ctx, 400, errorBody("Invalid import request: " + e.getMessage()));
        } catch (IOException e) {
            json(ctx, 502, errorBody("Could not import from Demiplane: " + e.getMessage()));
        }
    }

    void handleSheetSave(Context ctx) {
        synchronized (lock) {
            String playerId = players().requirePlayer(ctx);
            if (playerId == null) {
                return;
            }
            Campaign c = campaign();
            Campaign.Actor actor = c == null ? null : c.actor(ctx.pathParam("id"));
            if (actor == null || !playerId.equals(actor.getOwnerId())) {
                json(ctx, 403, errorBody("Not your actor"));
                return;
            }
            byte[] bytes = ctx.bodyAsBytes();
            if (bytes.length > SheetStore.MAX_SHEET_BYTES) {
                json(ctx, 413, errorBody("Sheet is too large"));
                return;
            }
            try {
                JsonNode sheet = MAPPER.readTree(bytes);
                if (sheet == null || !sheet.isObject()) {
                    json(ctx, 400, errorBody("Sheet must be a JSON object"));
                    return;
                }
                String expected = ctx.header("If-Match");
                boolean patch = "1".equals(ctx.header("X-DMMT-Sheet-Patch"));
                if (patch && expected == null) {
                    json(ctx, 428, errorBody("A compact sheet save requires If-Match. Reload the sheet before saving."));
                    return;
                }
                if (patch && !expected.matches("\"[0-9a-f]{64}\"")) {
                    json(ctx, 400, errorBody("Invalid sheet version. Reload the sheet before saving."));
                    return;
                }
                String stored = store.loadSheet(c.getId(), actor.getId());
                ObjectNode previous = stored == null ? MAPPER.createObjectNode() : sheets().hydrateSheet(actor.getId(), stored);
                String previousVersion = sheetVersion(stored, actor);
                if (expected != null && !expected.equals(previousVersion)) {
                    ObjectNode conflict = errorBody("The character sheet changed in another window. Latest sheet loaded; please reapply your edit.");
                    setSheetName(previous, actor.getName());
                    conflict.set("sheet", previous);
                    conflict.put("version", previousVersion);
                    json(ctx, 409, conflict);
                    return;
                }
                if (patch) {
                    ObjectNode original = stored == null ? MAPPER.createObjectNode() : (ObjectNode) MAPPER.readTree(stored);
                    sheet = applySheetPatch(original, sheet);
                    if (MAPPER.writeValueAsBytes(sheet).length > SheetStore.MAX_SHEET_BYTES) {
                        json(ctx, 413, errorBody("Sheet is too large"));
                        return;
                    }
                }
                ObjectNode saved = (ObjectNode) sheet;
                String name = checkSave(saved, previous, actor, c, expected != null);
                commitSave(playerId, c, actor, saved, previous, name);
                ctx.header("Cache-Control", "no-store");
                json(ctx, 200, sheetState(actor));
            } catch (SaveRefusal e) {
                json(ctx, e.status, e.body);
            } catch (JsonProcessingException e) {
                json(ctx, 400, errorBody("Invalid sheet"));
            } catch (IllegalArgumentException e) {
                json(ctx, 400, errorBody(e.getMessage()));
            } catch (SheetReferences.MissingReference e) {
                json(ctx, 500, errorBody(e.getMessage()));
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not read or save the character sheet."));
            }
        }
    }

    /** A sheet save the checks refuse, answered with its status and body. */
    private static final class SaveRefusal extends RuntimeException {
        final int status;
        final ObjectNode body;

        SaveRefusal(int status, ObjectNode body) {
            super(null, null, false, false);
            this.status = status;
            this.body = body;
        }
    }

    /**
     * Checks a sheet the player saves against the stored one ({@code previous}) and keeps the fields only the host changes.
     * Returns the character's name after the save; a refused save throws {@link SaveRefusal}.
     */
    private String checkSave(ObjectNode saved, ObjectNode previous, Campaign.Actor actor, Campaign c, boolean versioned)
            throws IOException {
        sheets().refreshCatalogSheet(saved, previous);
        if (saved.path("inventoryRevision").asLong(0) != previous.path("inventoryRevision").asLong(0)
                || saved.path("compendiumRevision").asLong(0) != previous.path("compendiumRevision").asLong(0)
                || saved.path("featureRevision").asLong(0) != previous.path("featureRevision").asLong(0)) {
            ObjectNode conflict = errorBody("Inventory, domain cards or feature state changed on the host. Refresh the sheet before saving.");
            conflict.set("sheet", previous);
            throw new SaveRefusal(409, conflict);
        }
        CopycatCards.preserveSave(saved, previous);
        SpecialCardActions.preserveSave(saved, previous, actor.isTestingCharacter(), versioned);
        SplendorActions.preserveSave(saved, previous);
        DmEffectProtection.validate(previous, saved, null);
        BoneValorRules.validateSave(previous, saved);
        String problem = CharacterSheetRules.problem(saved, previous, actor.isTestingCharacter(), c);
        if (problem != null) throw new SaveRefusal(403, errorBody(problem));
        JsonNode requestedName = saved.get("name");
        if (requestedName != null && (!requestedName.isTextual() || requestedName.asText().isBlank()))
            throw new SaveRefusal(400, errorBody("Character name must not be empty."));
        String name = actor.getName();
        if (requestedName != null && (versioned || !requestedName.asText().equals(previous.path("name").asText()))
                && !requestedName.asText().equals(actor.getName())) {
            name = requestedName.asText().trim();
        }
        setSheetName(saved, name);
        deaths().validateDeathSave(saved, previous);
        LinkedGrants.validateSave(saved, previous);
        if (!saved.has("scars") && previous.has("scars"))
            saved.set("scars", previous.get("scars"));
        JsonNode scars = saved.path("scars");
        if (!scars.isMissingNode() && (!scars.isInt() || scars.asInt() < 0
                || scars.asInt() > saved.path("hope").path("total").asInt(6)))
            throw new SaveRefusal(400, errorBody("Scars must be a whole number between zero and the total Hope slots."));
        saved.remove("transferClaims");
        if (previous.has("transferClaims"))
            saved.set("transferClaims", previous.get("transferClaims"));
        return name;
    }

    /**
     * Stores a checked sheet save: as a feature change with its death reports when settling the death changes changed it or
     * other sheets, else as a plain save. A rename or new pronouns republish the roster.
     */
    private void commitSave(String playerId, Campaign c, Campaign.Actor actor, ObjectNode saved, ObjectNode previous, String name)
            throws IOException {
        boolean renamed = !name.equals(actor.getName());
        ObjectNode beforeNormalization = saved.deepCopy();
        Map<String, ObjectNode> changes = new LinkedHashMap<>();
        changes.put(actor.getId(), saved);
        List<String> deathReports = commits().normalizeDeathChanges(changes);
        if (!saved.equals(beforeNormalization) || changes.size() > 1
                || saved.path("longRestRevision").asLong() != previous.path("longRestRevision").asLong()
                || !saved.path("pendingDeathRoll").equals(previous.path("pendingDeathRoll"))) {
            ObjectNode report = deathReports.isEmpty() ? null : commits().deathStateMessage(playerId, campaign().player(playerId).getName(),
                    actor.getName(), deathReports);
            commits().persistFeatureSheets(changes, report, report != null, null, renamed ? actor : null, name);
            for (var entry : changes.entrySet()) commits().sendFeatureState(c.actor(entry.getKey()), entry.getValue());
            if (report != null) chat().deliver(report, null, false);
        } else {
            if (renamed) store.renameActor(c, actor, name, saved);
            else store.saveSheet(c.getId(), actor.getId(), saved.toString());
            host.actorSheetChanged(actor.getId());
        }
        if (renamed || !PlayerSessions.sheetPronouns(saved).equals(PlayerSessions.sheetPronouns(previous))) {
            players().publishRoster();
            host.rosterChanged();
        }
        if (renamed) {
            host.campaignChanged(c);
        }
        commits().stockChanged(actor.getId());
    }

    static String sheetVersion(String stored, Campaign.Actor actor) {
        return "\"" + CampaignStore.sha256((stored == null ? "actor:" + actor.getName() : stored)
                .getBytes(StandardCharsets.UTF_8)) + "\"";
    }

    static ObjectNode applySheetPatch(ObjectNode original, JsonNode patch) {
        if (!(patch.path("fields") instanceof ObjectNode fields) || !patch.path("removed").isArray()
                || patch.size() != 2)
            throw new IllegalArgumentException("A compact sheet save requires fields and removed.");
        ObjectNode result = original.deepCopy();
        Set<String> removed = new HashSet<>();
        for (JsonNode key : patch.path("removed")) {
            if (!key.isTextual() || !sheetPatchKey(key.asText()) || !removed.add(key.asText())
                    || fields.has(key.asText()))
                throw new IllegalArgumentException("Invalid removed sheet field.");
            result.remove(key.asText());
        }
        var updates = fields.fields();
        while (updates.hasNext()) {
            var entry = updates.next();
            if (!sheetPatchKey(entry.getKey())) throw new IllegalArgumentException("Invalid changed sheet field.");
            result.set(entry.getKey(), entry.getValue().deepCopy());
        }
        return result;
    }

    private static boolean sheetPatchKey(String key) {
        return !key.isBlank() && key.length() <= 256 && key.chars().noneMatch(Character::isISOControl)
                && !List.of("__proto__", "prototype", "constructor").contains(key);
    }

    static void setSheetName(ObjectNode sheet, String name) {
        sheet.put("name", name);
        if (sheet.path("description") instanceof ObjectNode description) description.put("Name", name);
    }

    /** Rename from the desktop actor tree under the same lock as sheet saves. */
    void renameActor(String actorId, String name) throws IOException {
        synchronized (lock) {
            Campaign.Actor actor = campaign().actor(actorId);
            if (actor == null) throw new IllegalArgumentException("Unknown actor.");
            if (name == null || name.isBlank()) throw new IllegalArgumentException("Enter a name.");
            String stored = store.loadSheet(campaign().getId(), actorId);
            ObjectNode sheet = stored == null ? null : (ObjectNode) MAPPER.readTree(stored);
            if (sheet != null) setSheetName(sheet, name);
            store.renameActor(campaign(), actor, name, sheet);
            commits().sheetChanged(actorId);
            players().publishRoster();
            host.campaignChanged(campaign());
        }
    }
}
