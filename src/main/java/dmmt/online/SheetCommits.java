package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.PassiveStatFold;
import dmmt.log.Log;
import dmmt.online.protocol.ServerMessage;
import dmmt.online.text.TextCatalog;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Writing character sheets: one action's changed sheets are normalized for death (Life Wards, Spectral Form, disabled
 * sources), saved together with their chat messages, and announced to the sheets' viewers and the stock of their
 * transfer offers.
 *
 * <p>Locking: {@link #effectReportLines} is guarded by the shared lock; every caller already holds it while it commits.
 */
final class SheetCommits extends SessionService {
    /**
     * The effect consequence lines normalizeDeathChanges added to its reports (bounded by clearing when large). Guarded by
     * this (the synchronized sheet handlers that normalize death changes).
     */
    private final Set<String> effectReportLines = new HashSet<>();

    SheetCommits(ServerContext session) {
        super(session);
    }

    void sheetChanged(String actorId) {
        synchronized (lock) {
            sheetChanged(actorId, null);
        }
    }

    /** {@link #sheetChanged(String)} with the sheet just saved, when the caller has it (no read of the store). */
    void sheetChanged(String actorId, JsonNode saved) {
        synchronized (lock) {
            Campaign.Actor actor = campaign().actor(actorId);
            if (actor == null) return;
            host.actorSheetChanged(actorId);
            String version = null;
            try {
                version = SheetService.sheetVersion(store.loadSheet(campaign().getId(), actorId), actor);
            } catch (IOException e) {
                // A notification without a version still tells clients to reload the sheet.
                LOG.warn("Could not read the sheet version of " + actorId, e);
            }
            String message = messageJson(new ServerMessage.SheetChanged(actorId, version));
            for (OnlineClient client : channels().clients.values())
                if (actor.getOwnerId() != null && actor.getOwnerId().equals(client.playerId)
                        && (client.dmActorId == null || client.dmActorId.equals(actorId)))
                    channels().sendTo(client.ctx, message);
            linked().broadcastLinkedActor(actor, saved);
        }
    }

    private ObjectNode normalizationOriginal(Map<String, ObjectNode> originals, String actorId) throws IOException {
        ObjectNode sheet = originals.get(actorId);
        if (sheet == null) {
            sheet = sheets().storedSheet(actorId);
            originals.put(actorId, sheet);
        }
        return sheet;
    }

    /** Removes every Life Ward the caster gave; returns the removed ward effects (their texts word the report). */
    private List<JsonNode> removeLifeWards(Map<String, ObjectNode> changes, String casterId,
                                           Map<String, ObjectNode> originals) throws IOException {
        List<JsonNode> anyRemoved = new ArrayList<>();
        for (Campaign.Actor actor : campaign().getActors()) {
            if (actor.isDisabled()) continue;
            ObjectNode sheet = changes.get(actor.getId());
            boolean loaded = sheet != null;
            if (!loaded) sheet = normalizationOriginal(originals, actor.getId()).deepCopy();
            if (!(sheet.path("effects") instanceof ArrayNode effects)) continue;
            boolean removed = false;
            for (int i = effects.size() - 1; i >= 0; i--) {
                JsonNode effect = effects.get(i);
                // A v2 effect that declares deathMove lifeWard.
                if (DeathMoves.isLifeWard(effect) && casterId.equals(effect.path("sourceActorId").asText())) {
                    effects.remove(i);
                    removed = true;
                    anyRemoved.add(effect);
                }
            }
            if (removed || loaded) changes.put(actor.getId(), sheet);
        }
        return anyRemoved;
    }

    /**
     * A Life Ward line ({@code consumed}, {@code consumedNone}, {@code restEnded}), worded by the ward effect's declaration,
     * or, for a ward given before its texts were data, by the declaration in its source card's catalog copy (found by the effect's
     * {@code source}, as the death moves find their catalog copies). Null, logged, when neither words it.
     */
    private String lifeWardText(JsonNode effect, String field, Map<String, ?> vars) {
        JsonNode declaration = DeathMoves.lifeWardDeclaration(effect.path("automation"));
        if (declaration == null || !declaration.path("texts").path(field).isTextual()) {
            try {
                HostCatalog.Snapshot catalogs = host.compendiumDirectory() == null ? null : sheets().catalogs();
                declaration = catalogs == null || !effect.path("source").isTextual() ? null
                        : DeathMoves.lifeWardTexts(catalogs.automation(effect.path("source").asText()));
            } catch (IOException | RuntimeException e) {
                // A catalog that cannot be read never fails the save; the line is left out (no wording from code).
                LOG.warn("Death moves: the Life Ward " + effect.path("id").asText() + " could not be worded from its catalog: " + e.getMessage());
                declaration = null;
            }
        }
        if (declaration == null || !declaration.path("texts").path(field).isTextual()) {
            LOG.warn("Death moves: the Life Ward " + effect.path("id").asText() + " has no texts." + field + ".");
            return null;
        }
        return DeathMoves.deathMoveText(declaration, field, vars);
    }

    /**
     * The line that reports a Spectral Form ending, worded by the character's Spectral Form declaration; null (logged)
     * when it cannot be read: no such source any more, or a catalog that cannot be read, which never fails the save.
     */
    String spectralEndedLine(ObjectNode previous, String name) {
        return spectralEndedLine(() -> deaths().deathSources(previous), name);
    }

    /** The death-move sources of a sheet, read from the catalogs (which may fail to read). */
    interface DeathSourceReader { List<DeathMoves.Source> read() throws IOException; }

    /** {@link #spectralEndedLine(ObjectNode, String)} with the sources read by {@code sources}: never throws. */
    static String spectralEndedLine(DeathSourceReader sources, String name) {
        try {
            DeathMoves.Source form = sources.read().stream().filter(s -> "spectral".equals(s.kind())).findFirst().orElse(null);
            if (form != null) return form.text("ended", Map.of("actor", name));
            Log.of(SheetCommits.class).warn("Death moves: " + name + "'s Spectral Form ended without a Spectral Form source to word it.");
        } catch (IOException | RuntimeException e) {
            Log.of(SheetCommits.class).warn("Death moves: " + name + "'s Spectral Form ended, but its texts could not be read: " + e.getMessage());
        }
        return null;
    }

    private static boolean hasSpectral(JsonNode sheet) {
        for (JsonNode effect : sheet.path("effects")) if (effect.has("spectralHp")) return true;
        return false;
    }

    List<String> normalizeDeathChanges(Map<String, ObjectNode> changes) throws IOException {
        if (sheets().sheetOperation.get() == null) {
            sheets().sheetOperation.set(new SheetStore.SheetOperation());
            try {
                return normalizeDeathChanges(changes);
            } finally {
                sheets().sheetOperation.remove();
            }
        }
        Map<String, ObjectNode> originals = new LinkedHashMap<>();
        sheets().sheetOperation.get().normalizations++;
        List<String> reports = new ArrayList<>();
        endRestedLifeWards(changes, originals, reports);
        for (var entry : changes.entrySet()) settleDeathState(entry.getKey(), entry.getValue(), originals, reports);
        Map<String, ObjectNode> party = new LinkedHashMap<>();
        for (Campaign.Actor actor : campaign().getActors()) {
            if (actor.isDisabled() || !sheets().hasPlayerSheet(actor)) continue;
            party.put(actor.getId(), changes.containsKey(actor.getId()) ? changes.get(actor.getId())
                    : normalizationOriginal(originals, actor.getId()).deepCopy());
        }
        Map<String, ObjectNode> before = new LinkedHashMap<>();
        party.forEach((id, sheet) -> before.put(id, sheet.deepCopy()));
        Map<String, ObjectNode> previousParty = new LinkedHashMap<>();
        for (String id : party.keySet()) previousParty.put(id, normalizationOriginal(originals, id));
        settlePartyEffects(party, previousParty, reports);
        Map<String, ObjectNode> warriors = new LinkedHashMap<>(party);
        for (Campaign.Actor actor : campaign().getActors())
            if (!actor.isDisabled() && !warriors.containsKey(actor.getId()) && store.loadSheet(campaign().getId(), actor.getId()) != null)
                warriors.put(actor.getId(), changes.containsKey(actor.getId()) ? changes.get(actor.getId())
                        : normalizationOriginal(originals, actor.getId()).deepCopy());
        warriors.forEach((id, sheet) -> before.putIfAbsent(id, sheet.deepCopy()));
        synchronizeCopycats(warriors, originals);
        OffLoadoutPools.synchronize(warriors, sourcePoolLocator(), this::catalogCard);
        // The pass above empties a vaulted card's pool (ending its effects); the holders' mirrors follow at once.
        LinkedGrants.mirrorSourcePools(party, sourcePoolLocator());
        for (var entry : warriors.entrySet()) restoreDisabledSourceEffects(entry.getValue(), before.get(entry.getKey()));
        warriors.forEach((id, sheet) -> {
            if (!sheet.equals(before.get(id))) changes.put(id, sheet);
        });
        party.forEach((id, sheet) -> {
            if (!sheet.equals(before.get(id))) changes.put(id, sheet);
        });
        return reports;
    }

    /** A long rest ends the Life Wards the resting character cast; their lines join the reports. */
    private void endRestedLifeWards(Map<String, ObjectNode> changes, Map<String, ObjectNode> originals, List<String> reports)
            throws IOException {
        for (String id : List.copyOf(changes.keySet())) {
            ObjectNode sheet = changes.get(id);
            ObjectNode previous = normalizationOriginal(originals, id);
            if (sheet.path("longRestRevision").asLong() > previous.path("longRestRevision").asLong()) {
                List<JsonNode> removed = removeLifeWards(changes, id, originals);
                // Worded by the ward's declaration.
                String line = removed.isEmpty() ? null : lifeWardText(removed.getFirst(), "restEnded", Map.of("actor", campaign().actor(id).getName()));
                if (line != null) reports.add(line);
            }
        }
    }

    /**
     * Settles one changed sheet's death state: full HP blocks and ends a Spectral Form, consumes a Life Ward, and syncs the
     * death fields; the report lines join the reports.
     */
    private void settleDeathState(String id, ObjectNode sheet, Map<String, ObjectNode> originals, List<String> reports)
            throws IOException {
        ObjectNode previous = normalizationOriginal(originals, id);
        String name = campaign().actor(id).getName();
        boolean spectral = hasSpectral(previous);
        int slots = SheetTrack.HP.slots(sheet);
        int on = SheetTrack.HP.marked(sheet);
        if (spectral && slots > 0 && on >= slots) {
            sheet.put("spectralBlocked", true);
            if (sheet.path("effects") instanceof ArrayNode effects) {
                for (int i = effects.size() - 1; i >= 0; i--) if (effects.get(i).has("spectralHp")) effects.remove(i);
            }
        }
        if (slots > 0 && on >= slots && sheet.path("effects") instanceof ArrayNode effects) {
            for (int i = 0; i < effects.size(); i++) {
                JsonNode effect = effects.get(i);
                if (!DeathMoves.isLifeWard(effect)) continue;
                Campaign.Actor caster = campaign().actor(effect.path("sourceActorId").asText());
                effects.remove(i);
                int cleared = DeathMoves.clearHp(sheet, 1);
                // Worded by the ward's declaration.
                String line = lifeWardText(effect, cleared > 0 ? "consumed" : "consumedNone", Map.of("actor", name,
                        "caster", caster != null ? caster.getName() : effect.path("source").isTextual() ? effect.path("source").asText()
                                : TextCatalog.sharedText("death.lifeWard.unknownCaster"), "amount", cleared));
                if (line != null) reports.add(line);
                break;
            }
        }
        DeathMoves.sync(sheet);
        if (spectral && !hasSpectral(sheet)) {
            // Worded by the character's Spectral Form declaration (none: a form whose source is gone ends silently).
            String ended = spectralEndedLine(previous, name);
            if (ended != null) reports.add(ended);
        }
    }

    /**
     * Settles the effects that span the party sheets: linked source pools, the v2 effect lifecycle, linked grants, effects
     * that require their applier's effect, Druid forms and party grants. Lifecycle report lines join the reports.
     */
    private void settlePartyEffects(Map<String, ObjectNode> party, Map<String, ObjectNode> previousParty, List<String> reports) {
        // A holder's spends of another character's pool (its mirror fell) reach that pool, and every mirror is refreshed
        // before the lifecycle reads them (an effect that lasts while its applier's tokens remain).
        LinkedGrants.settleSourcePools(party, previousParty, sourcePoolLocator());
        LinkedGrants.mirrorSourcePools(party, sourcePoolLocator());
        // The v2 effect lifecycle's hp.marked event and while conditions of each party sheet (problems are logged).
        List<String> effectReports = new ArrayList<>();
        for (var entry : party.entrySet())
            HostEffectLifecycle.afterChange(entry.getValue(), previousParty.get(entry.getKey()), entry.getKey(), campaign(), effectReports);
        // Consequence lines of ended effects (Wild Surge's "exceeded 6") are posted with the change.
        reports.addAll(effectReports);
        if (effectReportLines.size() > 1000) effectReportLines.clear();
        effectReportLines.addAll(effectReports);
        // V2 linked grants (Effect.linked), after the lifecycle settled which grants are still held.
        LinkedGrants.synchronize(party, previousParty);
        // Mirrors of the copies and items the grants just gave, and of pools the lifecycle changed.
        LinkedGrants.mirrorSourcePools(party, sourcePoolLocator());
        // V2 effects that last while their applier holds a cast's effect (Effect.requiresSourceEffect).
        Set<String> disabledAppliers = new HashSet<>();
        for (Campaign.Actor actor : campaign().getActors()) if (actor.isDisabled()) disabledAppliers.add(actor.getId());
        LinkedGrants.reconcileSourceEffects(party, disabledAppliers);
        party.values().forEach(DruidEffects::normalize);
        // Party grants (the Elemental Aura: Earth bonus) are the held effects' partyGrant data.
        PartyGrants.synchronize(party);
    }

    /** Synchronizes the Copycat cards of the active sheets and of disabled actors' stored sheets, which lend cards. */
    private void synchronizeCopycats(Map<String, ObjectNode> warriors, Map<String, ObjectNode> originals) throws IOException {
        Map<String, ObjectNode> previousCopycatParty = new LinkedHashMap<>();
        Map<String, ObjectNode> copycatParty = new LinkedHashMap<>(warriors);
        for (Campaign.Actor actor : campaign().getActors()) {
            if (actor.isDisabled() && store.loadSheet(campaign().getId(), actor.getId()) != null)
                copycatParty.put(actor.getId(), normalizationOriginal(originals, actor.getId()).deepCopy());
        }
        for (String id : copycatParty.keySet()) previousCopycatParty.put(id, normalizationOriginal(originals, id));
        CopycatCards.synchronize(copycatParty, previousCopycatParty);
    }

    /**
     * Where an applying character's pool is kept for the source that applied an effect, read from that character's sheet as
     * it is now (each sheet folded once per call).
     */
    /** The catalog's domain card of that name, or null; a catalog that cannot be read never fails the save. */
    private JsonNode catalogCard(String name) {
        try {
            return sheets().catalogDomainCard(name);
        } catch (IOException e) {
            LOG.warn("Could not read the domain card " + name + " from the catalog", e);
            return null;
        }
    }

    private LinkedGrants.SourcePools sourcePoolLocator() {
        Map<ObjectNode, PassiveStatFold> folds = new IdentityHashMap<>();
        Set<String> disabled = CharacterSheetRules.disabledActors(campaign());
        return (sheet, sourceKey, pool) -> folds.computeIfAbsent(sheet,
                key -> CharacterSheetRules.lifecycleFold(key, campaign().getFear(), disabled)).sourcePool(sourceKey, pool);
    }

    private void restoreDisabledSourceEffects(ObjectNode sheet, ObjectNode before) {
        if (before == null) return;
        for (JsonNode old : before.path("effects")) {
            if (old.path("partyDowntimeGrant").asBoolean()) continue;
            Campaign.Actor source = campaign().actor(old.path("sourceActorId").asText());
            if (source == null || !source.isDisabled()) continue;
            ArrayNode effects = sheet.withArray("effects");
            boolean present = false;
            for (JsonNode effect : effects)
                if (effect.path("id").equals(old.path("id")) && effect.path("sourceActorId").equals(old.path("sourceActorId"))) present = true;
            if (!present) effects.add(old.deepCopy());
        }
        // A disabled character's linked item stays where it is.
        for (JsonNode old : before.path("inventory")) {
            Campaign.Actor source = campaign().actor(old.path(LinkedGrants.ITEM).path("sourceActorId").asText());
            if (source == null || !source.isDisabled()) continue;
            ArrayNode inventory = sheet.withArray("inventory");
            boolean present = false;
            for (JsonNode item : inventory) if (item.path(LinkedGrants.ITEM).equals(old.path(LinkedGrants.ITEM))) present = true;
            if (!present) inventory.add(old.deepCopy());
        }
        before.path("resources").fields().forEachRemaining(entry -> {
            // So does the mirror of a disabled character's pool.
            if (PassiveStatFold.isSourcePoolKey(entry.getKey())) {
                String[] parts = entry.getKey().split(":", 3);
                Campaign.Actor source = parts.length > 2 ? campaign().actor(parts[1]) : null;
                if (source != null && source.isDisabled()) sheet.withObject("/resources").set(entry.getKey(), entry.getValue().deepCopy());
                return;
            }
            if (!entry.getKey().startsWith("talisman-tokens:")) return;
            String[] parts = entry.getKey().split(":", 3);
            Campaign.Actor source = parts.length > 1 ? campaign().actor(parts[1]) : null;
            if (source != null && source.isDisabled()) sheet.withObject("/resources").set(entry.getKey(), entry.getValue().deepCopy());
        });
    }

    void commitFeatureSheets(Map<String, ObjectNode> changedSheets) throws IOException {
        commitFeatureSheets(changedSheets, null);
    }

    void commitFeatureSheets(Map<String, ObjectNode> changedSheets, ObjectNode roll) throws IOException {
        commitFeatureSheets(changedSheets, roll, false);
    }

    void commitFeatureSheets(Map<String, ObjectNode> changedSheets, ObjectNode message, boolean newMessage) throws IOException {
        commitFeatureSheets(changedSheets, message, newMessage, null);
    }

    /**
     * {@link #commitFeatureSheets(Map, ObjectNode, boolean)} with the session's countdowns and potion projects saved in the same
     * transaction ({@code campaign}: a potion a rest starts; null: unchanged). The caller publishes them after the save.
     */
    void commitFeatureSheets(Map<String, ObjectNode> changedSheets, ObjectNode message, boolean newMessage,
                             PotionService.CampaignChange campaign) throws IOException {
        Map<String, ObjectNode> changes = new LinkedHashMap<>(changedSheets);
        List<String> reports = normalizeDeathChanges(changes);
        ObjectNode report = reports.isEmpty() ? null : deathStateMessage("dm", "DM", "Party", reports);
        if (campaign == null) persistFeatureSheets(changes, message, newMessage, report);
        else {
            List<String> stockChanges = prepareSheets(changes);
            List<ObjectNode> newMessages = new ArrayList<>();
            if (newMessage && message != null) newMessages.add(message);
            if (report != null) newMessages.add(report);
            store.saveSheetsResultsAndProjects(campaign().getId(), changes, newMessage ? null : message, newMessages,
                    campaign.countdowns(), campaign.projectsJson());
            stockChanges.forEach(this::stockChanged);
        }
        for (var entry : changes.entrySet())
            if (!changedSheets.containsKey(entry.getKey())) sendFeatureState(campaign().actor(entry.getKey()), entry.getValue());
        if (report != null) chat().deliver(report, null, false);
    }

    ObjectNode deathStateMessage(String fromId, String fromName, String actorName, List<String> reports) {
        // A message of effect consequence lines only (no death move) is titled for them.
        boolean effectsOnly = !reports.isEmpty() && effectReportLines.containsAll(reports);
        // The death-state report's title is shared text (one title for every Life Ward and Spectral Form line).
        String title = effectsOnly ? TextCatalog.sharedText("report.effectEndedTitle")
                : TextCatalog.sharedText("death.reportTitle", Map.of("label", TextCatalog.sharedText("death.stateLabel")));
        ObjectNode message = chat().chatMessage(fromId, fromName, null, ChatReportMarkers.actionReport(title, actorName, reports));
        if (!effectsOnly) message.put(ChatReportMarkers.DEATH_MOVE_REPORT, true);
        return message;
    }

    void persistFeatureSheets(Map<String, ObjectNode> changedSheets, ObjectNode message, boolean newMessage) throws IOException {
        persistFeatureSheets(changedSheets, message, newMessage, null);
    }

    void persistFeatureSheets(Map<String, ObjectNode> changedSheets, ObjectNode message, boolean newMessage,
                                      ObjectNode report) throws IOException {
        persistFeatureSheets(changedSheets, message, newMessage, report, null, null);
    }

    void persistFeatureSheets(Map<String, ObjectNode> changedSheets, ObjectNode message, boolean newMessage,
                                      ObjectNode report, Campaign.Actor renamedActor, String name) throws IOException {
        List<String> stockChanges = prepareSheets(changedSheets);
        List<ObjectNode> newMessages = new ArrayList<>();
        if (newMessage && message != null) newMessages.add(message);
        if (report != null) newMessages.add(report);
        if (renamedActor == null)
            store.saveSheetsAndResults(campaign().getId(), changedSheets, newMessage ? null : message, newMessages);
        else
            store.saveSheetsAndRename(campaign(), renamedActor, name, changedSheets, newMessage ? null : message, newMessages);
        stockChanges.forEach(this::stockChanged);
    }

    /**
     * Readies changed actor sheets for saving (dice capacity, death fields, the next feature revision, the size limit);
     * returns the ids whose inventory revision moved, whose card stock is announced after the save.
     */
    private List<String> prepareSheets(Map<String, ObjectNode> changedSheets) throws IOException {
        List<String> stockChanges = new ArrayList<>();
        for (var entry : changedSheets.entrySet())
            if (entry.getValue().path("inventoryRevision").asLong() != sheets().storedSheet(entry.getKey()).path("inventoryRevision").asLong())
                stockChanges.add(entry.getKey());
        for (ObjectNode sheet : changedSheets.values()) {
            dice().reconcileCapacity(sheet);
            DeathMoves.sync(sheet);
            sheet.put("featureRevision", sheet.path("featureRevision").asLong(0) + 1);
            if (sheet.toString().getBytes(StandardCharsets.UTF_8).length > SheetStore.MAX_SHEET_BYTES)
                throw new IllegalArgumentException("The character sheet is too large.");
        }
        return stockChanges;
    }

    /**
     * Commits a party inventory change ({@link PartyInventory}) with the actor sheets it moved units from or to, an optional
     * updated chat result (a DM offer's claimed count) and new chat lines, as one journal. The actor sheets are normalized
     * and announced as any action's are; the party (never an actor, so never normalized for death) gets its next revision
     * and is announced to every player.
     */
    void commitWithParty(Map<String, ObjectNode> actorSheets, ObjectNode party, ObjectNode replacement,
                         List<ObjectNode> messages) throws IOException {
        Map<String, ObjectNode> changes = new LinkedHashMap<>(actorSheets);
        List<String> reports = changes.isEmpty() ? List.of() : normalizeDeathChanges(changes);
        ObjectNode report = reports.isEmpty() ? null : deathStateMessage("dm", "DM", "Party", reports);
        List<String> stockChanges = prepareSheets(changes);
        party.put("revision", PartyInventory.revision(party) + 1);
        if (party.toString().getBytes(StandardCharsets.UTF_8).length > SheetStore.MAX_SHEET_BYTES)
            throw new IllegalArgumentException("The party inventory is too large.");
        Map<String, ObjectNode> saved = new LinkedHashMap<>(changes);
        saved.put(PartyInventory.ID, party);
        List<ObjectNode> newMessages = new ArrayList<>(messages);
        if (report != null) newMessages.add(report);
        store.saveSheetsAndResults(campaign().getId(), saved, replacement, newMessages);
        stockChanges.forEach(this::stockChanged);
        for (var entry : changes.entrySet())
            if (!stockChanges.contains(entry.getKey())) sendFeatureState(campaign().actor(entry.getKey()), entry.getValue());
        partyChanged(party);
        for (ObjectNode message : newMessages) chat().deliver(message, null, false);
    }

    /** Tells every player the party inventory's new revision, and every view of its offers that their stock changed. */
    void partyChanged(JsonNode party) {
        channels().broadcast(messageJson(new ServerMessage.PartyInventory(PartyInventory.revision(party))));
        String stock = messageJson(new ServerMessage.CardStock(PartyInventory.ID));
        channels().broadcast(stock);
        channels().sendToDmChat(stock);
        host.cardStockChanged(PartyInventory.ID);
    }

    void sendFeatureState(Campaign.Actor actor, ObjectNode sheet) {
        sheetChanged(actor.getId(), sheet);
    }

    void inventoryChanged(Campaign.Actor actor, ObjectNode sheet) {
        stockChanged(actor.getId());
    }

    void stockChanged(String actorId) {
        sheetChanged(actorId);
        String stock = messageJson(new ServerMessage.CardStock(actorId));
        channels().broadcast(stock);
        channels().sendToDmChat(stock);
        host.cardStockChanged(actorId);
    }
}
