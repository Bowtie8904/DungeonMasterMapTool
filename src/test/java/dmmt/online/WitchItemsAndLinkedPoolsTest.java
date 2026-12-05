package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static dmmt.online.LinkedPoolScenarios.LIFE;
import static dmmt.online.LinkedPoolScenarios.SPRITE_POOL;
import static dmmt.online.LinkedPoolScenarios.TALISMAN;
import static dmmt.online.LinkedPoolScenarios.TALISMAN_POOL;
import static dmmt.online.LinkedPoolScenarios.effectNames;
import static dmmt.online.LinkedPoolScenarios.linkedItem;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Talisman items and linked pools on the host. The batches the v2 runtime builds for Test Token Talisman, Test Life Talisman and
 * Test Sprite Swarm ({@link LinkedPoolScenarios}) apply on the host: an itemHolder grant's item is created once on its holder and
 * carries the linked effect to whoever holds it ({@code LinkedGrants.synchronize}), and a holder's spends of another character's
 * pool through its mirror reach that pool ({@code LinkedGrants.settleSourcePools}, {@code mirrorSourcePools}), stale mirrors
 * refused with 409. {@link #normalize} runs the parts of {@code OnlineSessionServer.normalizeDeathChanges} involved, in order.
 */
class WitchItemsAndLinkedPoolsTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Campaign CAMPAIGN = Campaign.builder().id("campaign").build();
    private static final String SOURCE = name(TALISMAN) + " source", BENEFITS = name(TALISMAN) + " benefits";
    private static final String MIRROR = "source:pc-1:" + TALISMAN_POOL;

    private static String name(JsonNode entry) {
        return entry.path("name").asText();
    }

    private static Map<String, ObjectNode> copy(Map<String, ObjectNode> sheets) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        sheets.forEach((id, sheet) -> out.put(id, sheet.deepCopy()));
        return out;
    }

    private static LinkedGrants.SourcePools pools() {
        return (sheet, sourceKey, pool) -> CharacterSheetRules.lifecycleFold(sheet, 0, Set.of()).sourcePool(sourceKey, pool);
    }

    /** {@code normalizeDeathChanges}' mirror, lifecycle and linked-grant passes over {@code party} (changed in place). */
    private static void normalize(Map<String, ObjectNode> party, Map<String, ObjectNode> previous) {
        LinkedGrants.settleSourcePools(party, previous, pools());
        LinkedGrants.mirrorSourcePools(party, pools());
        party.forEach((id, sheet) -> HostEffectLifecycle.afterChange(sheet, previous.get(id), id, CAMPAIGN));
        LinkedGrants.synchronize(party, previous);
        LinkedGrants.mirrorSourcePools(party, pools());
    }

    /**
     * The host's v2 rules of a feature or loadout row of the sheet by its instance ID (handleAutomationBatch reads them from the
     * catalog copy), which the batch checks an itemHolder grant against.
     */
    private static java.util.function.Function<String, dmmt.online.automation.SourceAutomation.V2> rulesOf(ObjectNode sheet) {
        return key -> {
            for (String field : List.of("features", "loadout"))
                for (JsonNode row : sheet.path(field))
                    if (key.equals(row.path("instanceId").asText()) && row.path("automation").has("rules"))
                        return dmmt.online.automation.SourceAutomation.of(row.path("automation"))
                                .v2("features".equals(field) ? "classes" : "domain-cards", row.path("name").asText());
            return null;
        };
    }

    /** Applies the scenario's batch as its actor and normalizes the result against the sheets before it. */
    private static void commit(LinkedPoolScenarios.Scenario scenario, Map<String, ObjectNode> sheets) {
        Map<String, ObjectNode> before = copy(sheets);
        String actor = scenario.actor();
        // An action rule's batch is checked against its rules; an after-roll or roll-option run names no roll here.
        String rule = scenario.request().path("rule").asText();
        boolean action = !rule.startsWith("trigger-") && !rule.startsWith("option-");
        AutomationBatch.apply(scenario.request(), actor, sheets, 0, null, Set.of(), (card, spell) -> false,
                action ? rulesOf(sheets.get(actor)) : null, null);
        normalize(sheets, before);
    }

    /** A party member without sources. */
    private static ObjectNode ally() {
        ObjectNode sheet = MAPPER.createObjectNode();
        sheet.putObject("hp").put("on", 0).put("slots", 6);
        sheet.putObject("hope").put("on", 2).put("slots", 6);
        sheet.putArray("effects");
        sheet.putArray("inventory");
        return sheet;
    }

    private static List<JsonNode> linkedItems(JsonNode sheet) {
        List<JsonNode> items = new ArrayList<>();
        for (JsonNode item : sheet.path("inventory")) if (item.has(LinkedGrants.ITEM)) items.add(item);
        return items;
    }

    @Test
    void theTalismanItemIsCreatedOnceOnItsCreatorAndItsProtectionFollowsTheItem() throws Exception {
        LinkedPoolScenarios.Scenario scenario = LinkedPoolScenarios.imbue();
        Map<String, ObjectNode> sheets = scenario.sheets();
        sheets.put("pc-2", ally());
        commit(scenario, sheets);
        ObjectNode witch = sheets.get("pc-1");
        assertEquals(1, witch.path("hope").path("on").asInt());
        assertEquals(3, witch.path("resources").path(TALISMAN_POOL).asInt());
        List<JsonNode> items = linkedItems(witch);
        assertEquals(1, items.size());
        JsonNode item = items.get(0);
        // The item carries the name, image and note the grant declares.
        JsonNode declared = linkedItem(TALISMAN);
        for (String field : List.of("name", "qty", "type", "image", "note")) assertEquals(declared.path(field), item.path(field), field);
        String grantId = witch.path("effects").get(0).path("id").asText();
        assertEquals("pc-1", item.path(LinkedGrants.ITEM).path("sourceActorId").asText());
        assertEquals(grantId, item.path(LinkedGrants.ITEM).path("grantId").asText());
        // The creator holds the item, so it holds the protection and the mirror of its own tokens.
        assertEquals(List.of(SOURCE, BENEFITS), effectNames(witch));
        assertEquals(3, witch.path("resources").path(MIRROR).asInt());
        // A stale save cannot create a second item: the grant remembers its item.
        Map<String, ObjectNode> before = copy(sheets);
        witch.withArray("inventory").removeAll();
        normalize(sheets, before);
        assertTrue(linkedItems(witch).isEmpty());
        assertFalse(effectNames(witch).contains(BENEFITS));
        witch.set("inventory", before.get("pc-1").path("inventory").deepCopy());
        normalize(sheets, copy(sheets));

        // An inventory transfer moves the item; the protection and the mirror follow it (holders by item).
        before = copy(sheets);
        ChatCards.transfer(witch, sheets.get("pc-2"), "item", item, 1);
        normalize(sheets, before);
        ObjectNode holder = sheets.get("pc-2");
        assertEquals(1, linkedItems(holder).size());
        assertEquals(List.of(BENEFITS), effectNames(holder));
        assertEquals("pc-1", holder.path("effects").get(0).path("sourceActorId").asText());
        assertEquals(3, holder.path("resources").path(MIRROR).asInt());
        assertEquals(List.of(SOURCE), effectNames(witch));
        assertFalse(witch.path("resources").has(MIRROR));

        // The holder spends two tokens (its saved mirror fell): the creator's pool falls with it.
        before = copy(sheets);
        holder.withObject("/resources").put(MIRROR, 1);
        normalize(sheets, before);
        assertEquals(1, witch.path("resources").path(TALISMAN_POOL).asInt());
        assertEquals(1, holder.path("resources").path(MIRROR).asInt());
        // A mirror that rose is no spend and is written back.
        before = copy(sheets);
        holder.withObject("/resources").put(MIRROR, 9);
        normalize(sheets, before);
        assertEquals(1, witch.path("resources").path(TALISMAN_POOL).asInt());
        assertEquals(1, holder.path("resources").path(MIRROR).asInt());
        // A spend the creator's pool no longer holds is refused.
        Map<String, ObjectNode> stale = copy(sheets);
        stale.get("pc-1").withObject("/resources").put(TALISMAN_POOL, 0);
        Map<String, ObjectNode> previous = copy(sheets);
        stale.get("pc-2").withObject("/resources").put(MIRROR, 0);
        assertThrows(IllegalArgumentException.class, () -> LinkedGrants.settleSourcePools(stale, previous, pools()));

        // The last token ends the grant (its while), and with it the item and the protection.
        before = copy(sheets);
        holder.withObject("/resources").put(MIRROR, 0);
        normalize(sheets, before);
        assertEquals(0, witch.path("resources").path(TALISMAN_POOL).asInt());
        assertTrue(effectNames(witch).isEmpty());
        assertTrue(linkedItems(holder).isEmpty());
        assertTrue(effectNames(holder).isEmpty());
        assertFalse(holder.path("resources").has(MIRROR));
    }

    @Test
    void aLifeTalismanPaysAHitPointARecastReplacesTheItemAndHealingEveryHitPointEndsIt() throws Exception {
        LinkedPoolScenarios.Scenario first = LinkedPoolScenarios.lifeTalisman(1);
        Map<String, ObjectNode> sheets = first.sheets();
        commit(first, sheets);
        ObjectNode caster = sheets.get("pc-1");
        assertEquals(1, caster.path("hp").path("on").asInt());
        List<JsonNode> items = linkedItems(caster);
        assertEquals(1, items.size());
        JsonNode declared = linkedItem(LIFE);
        for (String field : List.of("name", "qty", "type", "image", "note")) assertEquals(declared.path(field), items.get(0).path(field), field);
        List<String> grant = List.of(name(LIFE) + " source", name(LIFE) + " benefits");
        assertEquals(grant, effectNames(caster));
        // A recast marks another HP and replaces the unique item.
        commit(LinkedPoolScenarios.lifeTalisman(2), sheets);
        assertEquals(2, caster.path("hp").path("on").asInt());
        List<JsonNode> replaced = linkedItems(caster);
        assertEquals(1, replaced.size());
        assertFalse(items.get(0).path(LinkedGrants.ITEM).equals(replaced.get(0).path(LinkedGrants.ITEM)));
        assertEquals(grant, effectNames(caster));
        // No marked HP: the grant ends, and its item with it.
        Map<String, ObjectNode> before = copy(sheets);
        caster.withObject("/hp").put("on", 0);
        normalize(sheets, before);
        assertTrue(linkedItems(caster).isEmpty());
        assertTrue(effectNames(caster).isEmpty());
    }

    @Test
    void aSpriteSpentOnAnAttackComesOffTheCastersPoolAndAStaleMirrorIsRefused() throws Exception {
        LinkedPoolScenarios.Scenario scenario = LinkedPoolScenarios.spendSprite();
        String mirror = "source:pc-1:" + SPRITE_POOL;
        Map<String, ObjectNode> sheets = scenario.sheets();
        Map<String, ObjectNode> before = copy(sheets);
        AutomationBatch.apply(scenario.request(), "pc-2", sheets, 0);
        assertEquals(1, sheets.get("pc-2").path("resources").path(mirror).asInt());
        LinkedGrants.settleSourcePools(sheets, before, pools());
        LinkedGrants.mirrorSourcePools(sheets, pools());
        assertEquals(1, sheets.get("pc-1").path("resources").path(SPRITE_POOL).asInt());
        assertEquals(1, sheets.get("pc-2").path("resources").path(mirror).asInt());
        // The host refreshed the mirror after another spend: the staged spend is stale.
        Map<String, ObjectNode> stale = scenario.sheets();
        stale.get("pc-2").withObject("/resources").put(mirror, 1);
        AutomationBatch.Rejection rejection = assertThrows(AutomationBatch.Rejection.class,
                () -> AutomationBatch.apply(scenario.request(), "pc-2", stale, 0));
        assertEquals(409, rejection.status());
    }

    @Test
    void aSaveCannotAddRemoveOrChangeALinkedItem() throws Exception {
        LinkedPoolScenarios.Scenario scenario = LinkedPoolScenarios.imbue();
        Map<String, ObjectNode> sheets = scenario.sheets();
        commit(scenario, sheets);
        ObjectNode stored = sheets.get("pc-1");
        ObjectNode saved = stored.deepCopy();
        // The browser assigns instance IDs to inventory rows; that is no change of the item.
        ((ObjectNode) linkedItems(saved).get(0)).put("instanceId", "item-1");
        LinkedGrants.validateSave(saved, stored);
        ObjectNode removed = stored.deepCopy();
        removed.withArray("inventory").removeAll();
        assertThrows(IllegalArgumentException.class, () -> LinkedGrants.validateSave(removed, stored));
        ObjectNode changed = stored.deepCopy();
        ((ObjectNode) linkedItems(changed).get(0)).put("qty", 2);
        assertThrows(IllegalArgumentException.class, () -> LinkedGrants.validateSave(changed, stored));
        ObjectNode forged = stored.deepCopy();
        ArrayNode inventory = forged.withArray("inventory");
        inventory.add(linkedItems(stored).get(0).deepCopy());
        assertThrows(IllegalArgumentException.class, () -> LinkedGrants.validateSave(forged, stored));
    }
}
