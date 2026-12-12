package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.Js;
import dmmt.online.automation.SavedAutomationState;
import dmmt.online.automation.SourceAutomation;

import java.util.Map;
import java.util.Set;

import static dmmt.online.AutomationBatch.*;
import static dmmt.online.BatchChecks.*;
import static dmmt.online.BatchRuleSteps.*;
import static dmmt.online.BatchResourceOps.*;

/**
 * Batch operations that change the acting sheet beyond its tracks: permanent grants, card moves, ancestry replacement and
 * restored or refreshed uses.
 */
final class BatchSheetOps {
    private BatchSheetOps() { }

    /**
     * A permanent HP or Stress slot grant. The track gains {@code amount} slots and its total rises to at
     * least the slots; the change is recorded on the named permanent effect of the acting character, which the same source
     * applied (its {@code permanentGrants}), so removing that effect in sheet edit mode reverses it. Only a recorded grant commits.
     */
    private static void applyPermanentGrant(JsonNode op, Map<String, ObjectNode> sheets, Map<String, SourceMeta> metadata, String actorId) {
        if (!PERMANENT.equals(op.path("lifetime").asText()) || !op.has("effect"))
            reject(400, "A permanent grant must record its reversal on a permanent effect.", actorId);
        closed(op, Set.of("type", "source", "stat", "lifetime", "amount", "holder", "effect"),
                Set.of("type", "source", "stat", "lifetime", "amount", "holder", "effect"));
        String key = sourceKey(op, metadata, actorId);
        String stat = oneOf(op.path("stat"), "granted track", Set.of("hp", "stress"), actorId);
        int amount = boundedInt(op.path("amount"), "granted slots", 1, MAX_PERMANENT_GRANT, actorId);
        if (!actorId.equals(text(op.path("holder"), "grant holder", 1, 500)))
            reject(403, "A permanent grant changes only the acting character.", actorId);
        ObjectNode sheet = sheets.get(actorId);
        ArrayNode effects = array(sheet, "effects");
        int index = findEffect(effects, text(op.path("effect"), "grant record", 1, 300));
        if (index < 0 || !(effects.get(index) instanceof ObjectNode effect) || !PERMANENT.equals(effect.path("until").asText())
                || !key.equals(effect.path("sourceKey").asText()))
            reject(400, "A permanent grant is recorded on a permanent effect its source applied.", actorId);
        ObjectNode record = (ObjectNode) effects.get(index);
        if (!(sheet.get(stat) instanceof ObjectNode track))
            throw new Rejection(400, "Missing character resource track.", actorId);
        int slots = boundedInt(track.path("slots"), "saved slots", 0, MAX_TRACK_SLOTS, actorId) + amount;
        if (slots > MAX_TRACK_SLOTS) reject(400, "A track holds at most " + MAX_TRACK_SLOTS + " slots.", actorId);
        int total = track.path("total").asInt(slots);
        int raised = Math.max(slots, total);
        track.put("slots", slots).put("total", raised);
        ArrayNode grants = record.withArray("permanentGrants");
        if (grants.size() >= 16) reject(400, "An effect records at most 16 permanent grants.", actorId);
        grants.addObject().put("stat", stat).put("slots", amount).put("total", raised - total);
    }

    /**
     * Moves a card of the acting character between its loadout and vault, or swaps the source's own
     * loadout card with a vault card. The browser names each card by position and name, which must still match the saved sheet.
     * {@code own} states that the card is the source's own row (a card source, or the row a borrowed source lives on).
     * {@code permanent} marks the vaulted card permanently vaulted; a fixed testing loadout keeps it in place, marked, and cannot swap.
     */
    private static void applyCardMove(JsonNode op, Map<String, ObjectNode> sheets, Map<String, SourceMeta> metadata, String actorId) {
        closed(op, Set.of("type", "source", "operation", "card", "at", "own", "permanent", "locked", "take", "takeAt"),
                Set.of("type", "source", "operation", "card", "at"));
        String key = sourceKey(op, metadata, actorId);
        ObjectNode sheet = sheetForSource(sheets, key, actorId);
        String operation = oneOf(op.path("operation"), "card operation", Set.of("vault", "swap"), actorId);
        String name = text(op.path("card"), "card name", 1, 240);
        ArrayNode loadout = array(sheet, "loadout");
        ArrayNode vault = array(sheet, "vault");
        int at = boundedInt(op.path("at"), "loadout position", 0, 1000, actorId);
        String changed = "The cards changed while this workflow was running. Reopen the action and try again.";
        if (at >= loadout.size() || !name.equals(loadout.get(at).path("name").asText()))
            reject(409, op.path("own").asBoolean(false) ? "This card is no longer in your active loadout." : changed, actorId);
        if (op.path("own").asBoolean(false) && !key.split("/", 2)[0].equals(loadout.get(at).path("instanceId").asText()))
            reject(400, "Only the card a source lives on can be moved as its own.", actorId);
        boolean testing = sheet.path("testingCharacter").asBoolean(false);
        if (operation.equals("swap")) {
            if (op.has("permanent")) reject(400, "A swapped card cannot be permanent.", actorId);
            if (!op.has("take") || !op.has("takeAt")) reject(400, "A swap names the vault card it takes.", actorId);
            if (testing) reject(409, "The testing loadout cannot be changed.", actorId);
            int takeAt = boundedInt(op.path("takeAt"), "vault position", 0, 1000, actorId);
            if (takeAt >= vault.size() || !text(op.path("take"), "card name", 1, 240).equals(vault.get(takeAt).path("name").asText()))
                reject(409, changed, actorId);
            if (vault.get(takeAt).path("permanentlyVaulted").asBoolean(false))
                reject(409, "A permanently vaulted card cannot return to the loadout.", actorId);
            JsonNode out = loadout.get(at);
            loadout.set(at, vault.get(takeAt));
            vault.set(takeAt, out);
        } else {
            if (op.has("take") || op.has("takeAt")) reject(400, "Only a swap takes a vault card.", actorId);
            boolean permanent = op.path("permanent").asBoolean(false);
            // A locked card stays vaulted against any later save (preserveSave).
            boolean locked = op.path("locked").asBoolean(false);
            if (locked && !permanent) reject(400, "Only a permanently vaulted card can be locked.", actorId);
            if (permanent && testing) {
                if (!(loadout.get(at) instanceof ObjectNode card)) reject(400, "The saved loadout is invalid.", actorId);
                else {
                    card.put("permanentlyVaulted", true);
                    if (locked) card.put("vaultLocked", true);
                }
            } else {
                JsonNode moved = loadout.remove(at);
                if (permanent && moved instanceof ObjectNode flagged) flagged.put("permanentlyVaulted", true);
                if (locked && moved instanceof ObjectNode flagged) flagged.put("vaultLocked", true);
                vault.add(moved);
            }
        }
        sheet.put("compendiumRevision", sheet.path("compendiumRevision").asLong() + 1);
    }

    static void grant(JsonNode op, String type, BatchOpContext c) {
        if (c.claim != null) reject(400, "A claim cannot grant permanent slots.", c.actorId);
        applyPermanentGrant(op, c.sheets, c.sourceMetadata, c.actorId);
        c.changed.add(c.actorId);
    }

    static void moveCard(JsonNode op, String type, BatchOpContext c) {
        if (c.claim != null) reject(400, "A claim cannot move cards.", c.actorId);
        applyCardMove(op, c.sheets, c.sourceMetadata, c.actorId);
        c.changed.add(c.actorId);
    }

    static void gainItem(JsonNode op, String type, BatchOpContext c) {
        // Checked here against the run's own rule; the caller adds the catalog entry to the inventory (CompendiumEntries).
        if (c.claim != null) reject(400, "A claim cannot add an item.", c.actorId);
        closed(op, Set.of("type", "source", "item"), Set.of("type", "source", "item"));
        String key = sourceKey(op, c.sourceMetadata, c.actorId);
        if (!key.equals(c.run.source())) reject(400, "A gained item must come from the source of its rule.", c.actorId);
        String item = text(op.path("item"), "gained item", 1, 200);
        // Only the item the stored action rule names: a client cannot add any other catalog entry.
        if (!declaresStep(c.runRules(), c.run.rule(), "gainItem", "item", item))
            reject(403, "This rule cannot add that item.", c.actorId);
        c.gainedItems.add(new GainedItem(key, item));
        c.changed.add(c.actorId);
        c.stockChanged.add(c.actorId);
    }

    static void replaceAncestry(JsonNode op, String type, BatchOpContext c) {
        // Checked here against the saved sheet; the caller replaces the rows from its ancestry catalog.
        if (c.claim != null) reject(400, "A claim cannot replace the ancestry.", c.actorId);
        closed(op, Set.of("type", "source", "ancestry", "feature", "from"), Set.of("type", "source", "ancestry", "feature", "from"));
        String key = sourceKey(op, c.sourceMetadata, c.actorId);
        // Only an action rule of the run's own source that declares the step may replace the ancestry (as a help step's):
        // the host's save check keeps free ancestry changes to testing characters (CharacterSheetRules).
        if (!key.equals(c.run.source())) reject(400, "An ancestry replacement must come from the source of its rule.", c.actorId);
        SourceAutomation.V2 runRules = c.runRules();
        if (!declaresStep(runRules, c.run.rule(), "replaceAncestry"))
            reject(403, "This rule cannot replace the ancestry.", c.actorId);
        String ancestry = text(op.path("ancestry"), "ancestry", 1, 500);
        String feature = text(op.path("feature"), "ancestry feature", 1, 240);
        ObjectNode from = object(op.path("from"), "from");
        closed(from, Set.of("ancestry", "feature"), Set.of("ancestry"));
        if (!c.ancestries.isEmpty()) reject(400, "A batch replaces the ancestry once.", c.actorId);
        ObjectNode sheet = c.sheets.get(c.actorId);
        JsonNode kept = sheet.get("ancestryFeature");
        boolean keptNone = kept == null || kept.isNull();
        if (!text(from.path("ancestry"), "previous ancestry", 0, 500).equals(sheet.path("ancestry").asText(""))
                || from.has("feature") == keptNone || from.has("feature") && !from.get("feature").equals(kept))
            reject(409, "The character's ancestry changed while this workflow was running. Reopen the action and try again.", c.actorId);
        c.ancestries.add(new AncestryChange(key, ancestry, feature));
        c.changed.add(c.actorId);
    }

    static void refreshUses(JsonNode op, String type, BatchOpContext c) {
        // The acting character's spent uses of a short (or also a long) rest's periods are
        // cleared on every other source: the legacy usage map and every saved counter, legacy mirrors included.
        if (c.claim != null) reject(400, "A claim cannot refresh uses.", c.actorId);
        closed(op, Set.of("type", "source", "through", "refreshed"), Set.of("type", "source", "through", "refreshed"));
        String key = sourceKey(op, c.sourceMetadata, c.actorId);
        if (!key.equals(c.run.source())) reject(400, "A use refresh must come from the source of its rule.", c.actorId);
        String through = oneOf(op.path("through"), "refresh period", Set.of("short", "long"), c.actorId);
        boundedInt(op.path("refreshed"), "refreshed uses", 0, 1000000, c.actorId);
        SourceAutomation.V2 runRules = c.runRules();
        if (!declaresStep(runRules, c.run.rule(), "refreshUses", "through", through))
            reject(403, "This rule cannot refresh uses.", c.actorId);
        Set<String> periods = "long".equals(through) ? Set.of("shortRest", "rest", "longRest") : Set.of("shortRest", "rest");
        ObjectNode sheet = c.sheets.get(c.actorId);
        // The running source keeps its own use, under its legacy key as in the browser.
        String own = legacyUsageKey(c.sourceMetadata.get(key));
        if (sheet.get("usage") instanceof ObjectNode usage)
            for (String id : Js.keys(usage))
                if (periods.contains(usage.path(id).path("per").asText()) && !id.equals(own)) usage.remove(id);
        SavedAutomationState.resetCounters(sheet, periods, key);
        c.changed.add(c.actorId);
    }

    static void restoreUse(JsonNode op, String type, BatchOpContext c) {
        // One spent limited use (a legacy usage entry or a v2 counter of a rest, scene
        // or session period) of the acting character or of another character loaded into the batch is restored, only from
        // a rule of the run's source that declares the step, and only while the live sheet still shows the uses listed.
        if (c.claim != null) reject(400, "A claim cannot restore uses.", c.actorId);
        closed(op, Set.of("type", "source", "holder", "key", "used", "name", "actorName"),
                Set.of("type", "source", "holder", "key", "used", "name"));
        String key = sourceKey(op, c.sourceMetadata, c.actorId);
        if (!key.equals(c.run.source())) reject(400, "A use restore must come from the source of its rule.", c.actorId);
        SourceAutomation.V2 runRules = c.runRules();
        if (!declaresAnyStep(runRules, c.run.rule(), "restoreUse")) reject(403, "This rule cannot restore uses.", c.actorId);
        String holder = text(op.path("holder"), "use holder", 1, 300);
        ObjectNode target = targetSheet(c.sheets, holder, c.actorId);
        String use = text(op.path("key"), "limited use", 1, 1000);
        int used = boundedInt(op.path("used"), "spent uses", 1, 1000000, c.actorId);
        text(op.path("name"), "limited use name", 0, 1000);
        if (op.has("actorName")) text(op.path("actorName"), "character name", 0, 1000);
        // A DM-managed effect's uses are never listed, so a restore of one is refused.
        if (SplendorActions.dmManagedUse(target, use)) reject(403, "That limited feature use cannot be restored.", c.actorId);
        if (SplendorActions.spentUses(target, use) != used)
            reject(409, "That limited feature use changed while this workflow was running. Reopen it and try again.", c.actorId);
        try {
            SplendorActions.restore(target, use);
        } catch (IllegalArgumentException e) {
            reject(409, e.getMessage(), c.actorId);
        }
        c.changed.add(holder);
    }
}
