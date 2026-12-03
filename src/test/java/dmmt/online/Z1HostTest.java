package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task Z1: Witch items and linked pools on the host. The batches the v2 runtime builds for the converted Enchanted Talisman, Lifeblood
 * Talisman, Forest Sprites and Invisibility (pinned by {@code z1-witch-linked.test.ts} in {@code z1-witch-linked.json}) apply as
 * v1's host applied them ({@code WitchEffects}, {@code InvisibilityEffects}): an itemHolder grant's item is created once on its
 * holder and carries the linked effect to whoever holds it ({@code LinkedGrants.synchronize}), and a holder's spends of another
 * character's pool through its mirror reach that pool ({@code LinkedGrants.settleSourcePools}, {@code mirrorSourcePools}), stale
 * mirrors refused with 409. {@link #normalize} runs the parts of {@code OnlineSessionServer.normalizeDeathChanges} involved, in order.
 */
class Z1HostTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path FIXTURE = Path.of("src/test/resources/daggerheart/automation-v2/z1-witch-linked.json");
    private static final Campaign CAMPAIGN = Campaign.builder().id("campaign").build();

    private static JsonNode scenario(String name) throws Exception {
        for (JsonNode scenario : MAPPER.readTree(FIXTURE.toFile())) if (name.equals(scenario.path("name").asText())) return scenario;
        throw new AssertionError("No scenario " + name);
    }

    private static Map<String, ObjectNode> start(JsonNode scenario) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        scenario.path("start").fields().forEachRemaining(entry -> out.put(entry.getKey(), (ObjectNode) entry.getValue().deepCopy()));
        return out;
    }

    private static Map<String, ObjectNode> copy(Map<String, ObjectNode> sheets) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        sheets.forEach((id, sheet) -> out.put(id, sheet.deepCopy()));
        return out;
    }

    private static LinkedGrants.SourcePools pools() {
        return (sheet, sourceKey, pool) -> CharacterSheetRules.lifecycleFold(sheet, 0, Set.of()).sourcePool(sourceKey, pool);
    }

    /** {@code normalizeDeathChanges}' Witch, mirror, lifecycle and linked-grant passes over {@code party} (changed in place). */
    private static void normalize(Map<String, ObjectNode> party, Map<String, ObjectNode> previous) {
        WitchEffects.synchronize(party, previous);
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
    private static void commit(JsonNode scenario, Map<String, ObjectNode> sheets) {
        Map<String, ObjectNode> before = copy(sheets);
        String actor = scenario.path("actor").asText();
        // An action rule's batch is checked against its rules; an after-roll or roll-option run names no roll here.
        boolean action = !scenario.path("request").path("rule").asText().startsWith("trigger-")
                && !scenario.path("request").path("rule").asText().startsWith("option-");
        AutomationBatch.apply(scenario.path("request"), actor, sheets, 0, null, Set.of(), (card, spell) -> false,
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

    private static List<String> effectNames(JsonNode sheet) {
        List<String> names = new ArrayList<>();
        for (JsonNode effect : sheet.path("effects")) names.add(effect.path("name").asText());
        return names;
    }

    private static List<JsonNode> linkedItems(JsonNode sheet) {
        List<JsonNode> items = new ArrayList<>();
        for (JsonNode item : sheet.path("inventory")) if (item.has(LinkedGrants.ITEM)) items.add(item);
        return items;
    }

    /** v1's talisman item for a v1 marker (WitchEffects.synchronize), whose name, image and note the v2 item keeps. */
    private static JsonNode v1Item(String kind, String resource) {
        ObjectNode caster = ally();
        caster.withArray("effects").addObject().put("id", "act").put("witchGrant", kind).put("name", "source").put("kind", "buff");
        if (resource != null) caster.putObject("resources").put(resource, 3);
        caster.withObject("/hp").put("on", 1);
        Map<String, ObjectNode> party = new LinkedHashMap<>(Map.of("witch", caster));
        WitchEffects.synchronize(party, Map.of());
        return caster.path("inventory").get(0);
    }

    @Test
    void theTalismanItemIsCreatedOnceOnItsCreatorAndItsProtectionFollowsTheItem() throws Exception {
        JsonNode scenario = scenario("imbue the Enchanted Talisman");
        Map<String, ObjectNode> sheets = start(scenario);
        sheets.put("pc-2", ally());
        commit(scenario, sheets);
        ObjectNode witch = sheets.get("pc-1");
        assertEquals(1, witch.path("hope").path("on").asInt());
        assertEquals(3, witch.path("resources").path("enchanted-talisman").asInt());
        List<JsonNode> items = linkedItems(witch);
        assertEquals(1, items.size());
        JsonNode item = items.get(0);
        JsonNode v1 = v1Item("talisman", "enchanted-talisman");
        for (String field : List.of("name", "qty", "type", "image", "note")) assertEquals(v1.path(field), item.path(field), field);
        String grantId = witch.path("effects").get(0).path("id").asText();
        assertEquals("pc-1", item.path(LinkedGrants.ITEM).path("sourceActorId").asText());
        assertEquals(grantId, item.path(LinkedGrants.ITEM).path("grantId").asText());
        // The creator holds the item, so it holds the protection and the mirror of its own tokens.
        assertEquals(List.of("Enchanted Talisman source", "Enchanted Talisman benefits"), effectNames(witch));
        assertEquals(3, witch.path("resources").path("source:pc-1:enchanted-talisman").asInt());
        // A stale save cannot create a second item: the grant remembers its item.
        Map<String, ObjectNode> before = copy(sheets);
        witch.withArray("inventory").removeAll();
        normalize(sheets, before);
        assertTrue(linkedItems(witch).isEmpty());
        assertFalse(effectNames(witch).contains("Enchanted Talisman benefits"));
        witch.set("inventory", before.get("pc-1").path("inventory").deepCopy());
        normalize(sheets, copy(sheets));

        // An inventory transfer moves the item; the protection and the mirror follow it (v1 WitchEffects: holders by item).
        before = copy(sheets);
        ChatCards.transfer(witch, sheets.get("pc-2"), "item", item, 1);
        normalize(sheets, before);
        ObjectNode holder = sheets.get("pc-2");
        assertEquals(1, linkedItems(holder).size());
        assertEquals(List.of("Enchanted Talisman benefits"), effectNames(holder));
        assertEquals("pc-1", holder.path("effects").get(0).path("sourceActorId").asText());
        assertEquals(3, holder.path("resources").path("source:pc-1:enchanted-talisman").asInt());
        assertEquals(List.of("Enchanted Talisman source"), effectNames(witch));
        assertFalse(witch.path("resources").has("source:pc-1:enchanted-talisman"));

        // The holder spends two tokens (its saved mirror fell), as v1's talisman-tokens: the creator's pool falls with it.
        before = copy(sheets);
        holder.withObject("/resources").put("source:pc-1:enchanted-talisman", 1);
        normalize(sheets, before);
        assertEquals(1, witch.path("resources").path("enchanted-talisman").asInt());
        assertEquals(1, holder.path("resources").path("source:pc-1:enchanted-talisman").asInt());
        // A mirror that rose is no spend and is written back.
        before = copy(sheets);
        holder.withObject("/resources").put("source:pc-1:enchanted-talisman", 9);
        normalize(sheets, before);
        assertEquals(1, witch.path("resources").path("enchanted-talisman").asInt());
        assertEquals(1, holder.path("resources").path("source:pc-1:enchanted-talisman").asInt());
        // A spend the creator's pool no longer holds is refused.
        Map<String, ObjectNode> stale = copy(sheets);
        stale.get("pc-1").withObject("/resources").put("enchanted-talisman", 0);
        Map<String, ObjectNode> previous = copy(sheets);
        stale.get("pc-2").withObject("/resources").put("source:pc-1:enchanted-talisman", 0);
        assertThrows(IllegalArgumentException.class, () -> LinkedGrants.settleSourcePools(stale, previous, pools()));

        // The last token ends the grant (its while), and with it the item and the protection, as v1's token-bound grant.
        before = copy(sheets);
        holder.withObject("/resources").put("source:pc-1:enchanted-talisman", 0);
        normalize(sheets, before);
        assertEquals(0, witch.path("resources").path("enchanted-talisman").asInt());
        assertTrue(effectNames(witch).isEmpty());
        assertTrue(linkedItems(holder).isEmpty());
        assertTrue(effectNames(holder).isEmpty());
        assertFalse(holder.path("resources").has("source:pc-1:enchanted-talisman"));
    }

    @Test
    void lifebloodPaysAHitPointARecastReplacesTheItemAndHealingEveryHitPointEndsIt() throws Exception {
        JsonNode first = scenario("cast Lifeblood Talisman");
        Map<String, ObjectNode> sheets = start(first);
        commit(first, sheets);
        ObjectNode caster = sheets.get("pc-1");
        assertEquals(1, caster.path("hp").path("on").asInt());
        List<JsonNode> items = linkedItems(caster);
        assertEquals(1, items.size());
        JsonNode v1 = v1Item("lifeblood", null);
        for (String field : List.of("name", "qty", "type", "image", "note")) assertEquals(v1.path(field), items.get(0).path(field), field);
        assertEquals(List.of("Lifeblood Talisman source", "Lifeblood Talisman benefits"), effectNames(caster));
        // v1 lifebloodHostCreationPaysHpAndRecastReplacesTheUniqueItem: a recast marks another HP and replaces the item.
        commit(scenario("recast Lifeblood Talisman"), sheets);
        assertEquals(2, caster.path("hp").path("on").asInt());
        List<JsonNode> replaced = linkedItems(caster);
        assertEquals(1, replaced.size());
        assertFalse(items.get(0).path(LinkedGrants.ITEM).equals(replaced.get(0).path(LinkedGrants.ITEM)));
        assertEquals(List.of("Lifeblood Talisman source", "Lifeblood Talisman benefits"), effectNames(caster));
        // No marked HP: the grant ends, and its item with it.
        Map<String, ObjectNode> before = copy(sheets);
        caster.withObject("/hp").put("on", 0);
        normalize(sheets, before);
        assertTrue(linkedItems(caster).isEmpty());
        assertTrue(effectNames(caster).isEmpty());
    }

    @Test
    void aSpriteSpentOnAnAttackComesOffTheCastersPoolAndAStaleMirrorIsRefused() throws Exception {
        JsonNode scenario = scenario("spend a sprite on an attack");
        Map<String, ObjectNode> sheets = start(scenario);
        Map<String, ObjectNode> before = copy(sheets);
        AutomationBatch.apply(scenario.path("request"), "pc-2", sheets, 0);
        assertEquals(1, sheets.get("pc-2").path("resources").path("source:pc-1:sprites").asInt());
        LinkedGrants.settleSourcePools(sheets, before, pools());
        LinkedGrants.mirrorSourcePools(sheets, pools());
        assertEquals(1, sheets.get("pc-1").path("resources").path("sprites").asInt());
        assertEquals(1, sheets.get("pc-2").path("resources").path("source:pc-1:sprites").asInt());
        // The host refreshed the mirror after another spend: the staged spend is stale.
        Map<String, ObjectNode> stale = start(scenario);
        stale.get("pc-2").withObject("/resources").put("source:pc-1:sprites", 1);
        AutomationBatch.Rejection rejection = assertThrows(AutomationBatch.Rejection.class,
                () -> AutomationBatch.apply(scenario.path("request"), "pc-2", stale, 0));
        assertEquals(409, rejection.status());
    }

    @Test
    void invisibilityGivesTheTargetTheCastersTokensAndTheLastSpentTokenEndsIt() throws Exception {
        JsonNode cast = scenario("cast Invisibility on an ally");
        Map<String, ObjectNode> sheets = start(cast);
        commit(cast, sheets);
        int tokens = cast.path("spellcast").asInt();
        // v1 InvisibilityEffects.prepareCast: the caster's pool is its Spellcast total.
        ObjectNode v1Caster = ally();
        InvisibilityEffects.prepareCast(v1Caster, tokens);
        assertEquals(v1Caster.path("resources").path("invisibility").asInt(), sheets.get("pc-1").path("resources").path("invisibility").asInt());
        assertEquals(1, sheets.get("pc-1").path("stress").path("on").asInt());
        ObjectNode target = sheets.get("pc-2");
        assertEquals(List.of("Invisibility"), effectNames(target));
        assertEquals("pc-1", target.path("effects").get(0).path("sourceActorId").asText());
        assertEquals(tokens, target.path("resources").path("source:pc-1:invisibility").asInt());

        JsonNode spend = scenario("spend the last Invisibility token");
        Map<String, ObjectNode> recipient = start(spend);
        commit(spend, recipient);
        assertEquals(0, recipient.get("pc-1").path("resources").path("invisibility").asInt());
        assertTrue(effectNames(recipient.get("pc-2")).isEmpty());
        assertFalse(recipient.get("pc-2").path("resources").has("source:pc-1:invisibility"));
        // A spend staged from a mirror the host has since lowered is refused.
        Map<String, ObjectNode> stale = start(spend);
        stale.get("pc-2").withObject("/resources").put("source:pc-1:invisibility", 0);
        assertEquals(409, assertThrows(AutomationBatch.Rejection.class,
                () -> AutomationBatch.apply(spend.path("request"), "pc-2", stale, 0)).status());
        // v1's roll transaction leaves the v2 option's tag alone (its batch spends the token).
        Map<String, ObjectNode> v1Party = start(spend);
        ObjectNode roll = MAPPER.createObjectNode().put("kind", "duality")
                .put("source", "trait:Agility,action,option:effect:invisible:spend-token");
        assertFalse(InvisibilityEffects.spendSelected(v1Party, "pc-2", roll));
        assertEquals(1, v1Party.get("pc-1").path("resources").path("invisibility").asInt());
    }

    @Test
    void aSaveCannotAddRemoveOrChangeALinkedItem() throws Exception {
        JsonNode scenario = scenario("imbue the Enchanted Talisman");
        Map<String, ObjectNode> sheets = start(scenario);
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
