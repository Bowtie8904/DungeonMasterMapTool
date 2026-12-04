package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The host reads a damage.before rule as the mitigation option its incoming-damage path resolves ({@link MitigationRules#legacyOption}). */
class MitigationRulesTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static SourceAutomation.V2 automation(String json) throws Exception {
        return SourceAutomation.of(TestTexts.filled(MAPPER.readTree(json), "Example")).v2("armor", "Example");
    }

    @Test
    void readsGatesCostsAndArmorCostsIntoTheOption() throws Exception {
        SourceAutomation.V2 v2 = automation("""
                {"rules":[
                  {"id":"limits","trigger":{"type":"passive"},"steps":[{"type":"counter","id":"mitigation-ward","max":1,"per":"scene"},
                    {"type":"bindPool","id":"focus","pool":"focus-pool","access":"write"}]},
                  {"id":"mitigation-ward","label":"Ward","trigger":{"type":"event","event":"damage.before","activation":"optional"},
                   "steps":[{"type":"use","counter":"mitigation-ward"},
                     {"type":"require","when":{"expr":"event.damage.type == \\"magic\\""},"unavailable":"Magic damage only"},
                     {"type":"spend","resource":{"track":"stress"},"amount":{"expr":"event.damage.markedHp"}},
                     {"type":"spend","resource":{"resource":"focus"},"amount":1},
                     {"type":"damageGate","gate":"armorMarked"},{"type":"damageGate","gate":"markingHp"},
                     {"type":"damageGate","gate":"avoidsAll"},{"type":"damageGate","gate":"noArmorSlot"},
                     {"type":"adjustDamage","operation":"armorCost","resource":{"track":"hope"},"amount":2}]},
                  {"id":"mitigation-plate","label":"Plate","trigger":{"type":"event","event":"damage.before"},
                   "steps":[{"type":"adjustDamage","operation":"armorSeverity","amount":1}]}]}""");
        assertEquals(MAPPER.readTree("""
                {"id":"mitigation-ward","label":"Ward","when":{"armor":true,"markingHp":true,"avoidsAll":true},"insteadOfArmor":true,
                 "cost":{"stress":"@hp","focus-pool":1},"armorCost":{"hope":2}}"""), MitigationRules.legacyOption(v2, "mitigation-ward"));
        assertEquals(MAPPER.readTree("{\"id\":\"mitigation-plate\",\"label\":\"Plate\",\"passive\":true}"),
                MitigationRules.legacyOption(v2, "mitigation-plate"));
        assertNull(MitigationRules.legacyOption(v2, "limits"));
    }

    /**
     * Dice and consequence steps (damageDice, applyEffect, removeEffect, change, roll, report) are applied by the browser;
     * the host's option holds none of what they set, so they leave it unchanged.
     */
    @Test
    void ignoresTheBrowserAppliedDiceAndConsequenceSteps() throws Exception {
        SourceAutomation.V2 v2 = automation("""
                {"rules":[
                  {"id":"pools","trigger":{"type":"passive"},"steps":[{"type":"resource","id":"stored","label":"Stored","initial":0,"pool":"stored"}]},
                  {"id":"mitigation-ward","label":"Ward","trigger":{"type":"event","event":"damage.before","activation":"optional"},
                   "condition":{"expr":"hasEffect(\\"Shell\\")"},
                   "steps":[{"type":"require","when":{"expr":"!hasEffect(\\"Form\\")"},"unavailable":"Effect is already active"},
                     {"type":"spend","resource":{"track":"stress"},"amount":1},{"type":"damageGate","gate":"markingHp"},
                     {"type":"damageDice","dice":{"count":1,"sides":8},"as":"dice"},
                     {"type":"applyEffect","effect":{"key":"Form","name":"Form","kind":"buff","duration":"rest","stacking":"replaceKey",
                       "bindings":{"stored":{"expr":"results.dice.total"}}}},
                     {"type":"change","resource":{"resource":"stored"},"operation":"gain","amount":{"expr":"event.damage.amount"}},
                     {"type":"removeEffect","key":"Shell"},{"type":"roll","dice":{"count":2,"sides":12},"as":"followUp"},
                     {"type":"report","text":"Ward: rolled {total} (x)","values":{"total":{"expr":"results.followUp.total"}}}]}]}""");
        assertEquals(MAPPER.readTree("""
                {"id":"mitigation-ward","label":"Ward","when":{"markingHp":true},"cost":{"stress":1}}"""),
                MitigationRules.legacyOption(v2, "mitigation-ward"));
    }

    private static final Path OPTIONS = Path.of("src", "test", "resources", "daggerheart", "automation-v2", "mitigation-options.json");

    /** One group of the expected options in mitigation-options.json. */
    private static JsonNode options(String group) throws Exception {
        return MAPPER.readTree(OPTIONS.toFile()).path(group);
    }

    /** The maintained catalog entry {@code id} of {@code file}. */
    private static JsonNode entry(String file, String id) {
        for (JsonNode candidate : dmmt.online.LiveCatalogs.read(file).path("entries")) if (id.equals(candidate.path("id").asText())) return candidate;
        throw new AssertionError("Missing " + id);
    }

    /** The automation an expected-options record names: a source path inside its entry, or an effect the entry applies (as held, category classes). */
    private static SourceAutomation.V2 automationOf(JsonNode record) {
        String file = record.path("file").asText();
        JsonNode entry = entry(file, record.path("id").asText());
        if (record.has("effect")) {
            String name = record.path("effect").asText();
            List<JsonNode> live = find(entry, node -> name.equals(node.path("key").asText()) && node.has("stacking"));
            assertFalse(live.isEmpty(), record.path("id").asText() + " " + name);
            SourceAutomation automation = SourceAutomation.of(live.get(0).path("automation"));
            assertTrue(automation.isV2(), name);
            return automation.v2("classes", name);
        }
        JsonNode live = at(entry, record.path("source").asText());
        assertTrue(live.has("rules"), record.path("id").asText() + record.path("source").asText());
        return SourceAutomation.of(live).v2(file.replace(".json", ""), entry.path("name").asText());
    }

    /** Asserts every expected option of {@code group} and returns the options the host read. */
    private static List<JsonNode> assertOptions(String group) throws Exception {
        List<JsonNode> read = new java.util.ArrayList<>();
        for (JsonNode record : options(group)) {
            SourceAutomation.V2 v2 = automationOf(record);
            for (JsonNode option : record.path("options")) {
                JsonNode actual = MitigationRules.legacyOption(v2, option.path("id").asText());
                assertEquals(option, actual, record.path("id").asText() + " " + option.path("id").asText());
                read.add(actual);
            }
        }
        return read;
    }

    /**
     * The damage.before rules of maintained entries read as the gates, costs and Armor Slot costs listed in
     * mitigation-options.json (the fields resolveBoneValorDamage reads: passive, the stage gates, costs and Armor Slot costs).
     */
    @Test
    void readsTheGatesAndCostsOfTheMaintainedCatalogOptions() throws Exception {
        assertEquals(8, assertOptions("gatesAndCosts").size());
    }

    /**
     * The damage.before rules of maintained entries read as listed in mitigation-options.json, including what the host settles
     * itself (quantity, Fear, Hope, Stress, the recovery choice and the hidden roll).
     */
    @Test
    void readsTheMaintainedCatalogOptionsTheHostSettlesItself() throws Exception {
        List<JsonNode> read = assertOptions("hostSettled");
        assertEquals(22, read.size());
        java.util.Set<String> settled = new java.util.TreeSet<>();
        for (JsonNode option : read)
            for (String field : List.of("quantity", "giveFear", "clearStress", "gainHope", "markStress", "recoveryChoice", "hiddenRoll"))
                if (option.has(field)) settled.add(field);
        assertEquals(java.util.Set.of("quantity", "giveFear", "clearStress", "gainHope", "markStress", "recoveryChoice", "hiddenRoll"), settled);
    }

    /** Every object of {@code node}, depth first, for which {@code test} holds. */
    private static List<JsonNode> find(JsonNode node, java.util.function.Predicate<JsonNode> test) {
        List<JsonNode> out = new java.util.ArrayList<>();
        java.util.ArrayDeque<JsonNode> queue = new java.util.ArrayDeque<>(List.of(node));
        while (!queue.isEmpty()) {
            JsonNode next = queue.poll();
            if (next.isObject() && test.test(next)) out.add(next);
            next.forEach(queue::add);
        }
        return out;
    }

    /**
     * The options of the effects maintained entries apply (EffectDef.mitigation) read from the effect's damage.before rules, as
     * the host reads a held instance (category classes), as listed in mitigation-options.json.
     */
    @Test
    void readsTheOptionsOfTheEffectsTheMaintainedEntriesApply() throws Exception {
        // Fourteen effects; the Tekaira Armored Beetles have two options.
        assertEquals(15, assertOptions("effects").size());
    }

    /**
     * Sparkleweave's and Claws of Yifang's options (the host reads none of the stored fields) and Shield Aura's effect option
     * read as listed in mitigation-options.json, and the effect a stored option applies is a valid source on the host once it
     * holds its saved binding (typed params), and invalid without it.
     */
    @Test
    void readsTheStoredOptionsAndValidatesStoredEffectsWithTheirBindings() throws Exception {
        assertEquals(3, assertOptions("stored").size());
        int stored = 0;
        for (String[] pair : new String[][] {{"armor.json", "sparkleweave"}, {"weapons.json", "claws-of-yifang"}}) {
            for (JsonNode effect : find(entry(pair[0], pair[1]), node -> node.has("bindings") && node.has("stacking"))) {
                SourceAutomation automation = SourceAutomation.of(effect.path("automation"));
                assertFalse(automation.validate("classes", effect.path("name").asText()).valid(), pair[1] + ": params.stored needs the binding");
                ObjectNode instance = MAPPER.createObjectNode();
                instance.putObject("params").put("stored", 4);
                assertTrue(automation.validate("classes", effect.path("name").asText(), SourceAutomation.paramTypes(instance)).valid(), pair[1]);
                stored++;
            }
        }
        assertEquals(2, stored);
    }

    /**
     * A loadout card's damage.after rules read as the Hope gain and Armor clear the host's incoming-damage path settles itself
     * (listed in mitigation-options.json); any other step is refused instead of being dropped.
     */
    @Test
    void readsDamageRewardsAndRefusesOtherSteps() throws Exception {
        int compared = 0;
        for (JsonNode record : options("damageRewards")) {
            String id = record.path("id").asText();
            JsonNode entry = entry("domain-cards.json", id);
            JsonNode rewards = record.path("rewards");
            for (int i = 0; i < rewards.size(); i++) {
                JsonNode rule = null;
                for (JsonNode candidate : entry.path("automation").path("rules"))
                    if (("damage-reward-" + (i + 1)).equals(candidate.path("id").asText())) rule = candidate;
                assertNotNull(rule, id);
                int[] read = MitigationRules.damageReward(rule);
                assertEquals(rewards.get(i).path("gainHope").asInt(), read[0], id);
                assertEquals(rewards.get(i).path("clearArmor").asInt(), read[1], id);
                compared++;
            }
        }
        assertEquals(2, compared);
        for (String step : List.of("""
                {"type":"change","resource":{"track":"stress"},"operation":"clear","amount":1}""", """
                {"type":"change","resource":{"track":"hope"},"operation":"gain","amount":{"expr":"actor.level"}}""", """
                {"type":"applyEffect","effect":{"key":"X","name":"X","kind":"buff","duration":"manual","stacking":"replaceKey"}}""")) {
            JsonNode rule = MAPPER.readTree("{\"id\":\"damage-reward-1\",\"trigger\":{\"type\":\"event\",\"event\":\"damage.after\"},\"steps\":[" + step + "]}");
            assertEquals("This mitigation uses a value the host cannot apply.",
                    assertThrows(IllegalArgumentException.class, () -> MitigationRules.damageReward(rule)).getMessage(), step);
        }
    }

    @Test
    void readsTheFieldsTheHostSettlesItselfFromTheirSteps() throws Exception {
        SourceAutomation.V2 v2 = automation("""
                {"rules":[
                  {"id":"mitigation-a","label":"A","trigger":{"type":"event","event":"damage.before"},"steps":[
                    {"type":"requestAmount","prompt":"How many to spend","min":1,"max":20,"as":"quantity","inline":true},
                    {"type":"adjustDamage","operation":"markStress","amount":2},
                    {"type":"changeFear","operation":"gain","amount":1},
                    {"type":"change","resource":{"track":"hope"},"operation":"gain","amount":3,"as":"gained"},
                    {"type":"change","resource":{"track":"stress"},"operation":"clear","amount":1,"as":"cleared"},
                    {"type":"damageGate","gate":"marksHp"},
                    {"type":"damageDice","dice":{"count":{"expr":"actor.base.proficiency"},"sides":6},"success":6,"hidden":true},
                    {"type":"adjustDamage","operation":"saveArmor","amount":1}]}]}""");
        assertEquals(MAPPER.readTree("""
                {"id":"mitigation-a","label":"A","passive":true,"quantity":true,"markStress":2,"giveFear":1,"gainHope":3,"clearStress":1,
                 "hiddenRoll":true}"""), MitigationRules.legacyOption(v2, "mitigation-a"));
    }

    /** The host hard-codes these shapes (the hiddenRoll, recoveryChoice and clearStress options); another shape is refused, not resolved wrongly. */
    @Test
    void refusesAShapeTheHostCannotMirror() throws Exception {
        String dice = "{\"type\":\"damageDice\",\"dice\":{\"count\":{\"expr\":\"actor.base.proficiency\"},\"sides\":6},\"success\":6,\"hidden\":true}";
        String save = "{\"type\":\"adjustDamage\",\"operation\":\"saveArmor\",\"amount\":1}";
        String choose = "{\"type\":\"choose\",\"prompt\":\"P\",\"min\":1,\"max\":1,\"as\":\"recovery\",\"options\":[{\"id\":\"hope\",\"label\":\"H\"},{\"id\":\"stress\",\"label\":\"S\"}],"
                + "\"inline\":{\"default\":\"hope\"}}";
        String branch = "{\"type\":\"branch\",\"condition\":{\"expr\":\"contains(results.recovery, \\\"stress\\\")\"},\"then\":[{\"type\":\"change\",\"resource\":{\"track\":\"stress\"},"
                + "\"operation\":\"clear\",\"amount\":%s}],\"else\":[{\"type\":\"change\",\"resource\":{\"track\":\"hope\"},\"operation\":\"gain\",\"amount\":1}]}";
        // The shapes the host mirrors resolve.
        for (String steps : List.of(dice + "," + save, choose + "," + String.format(branch, "1"),
                "{\"type\":\"damageGate\",\"gate\":\"marksHp\"},{\"type\":\"change\",\"resource\":{\"track\":\"stress\"},\"operation\":\"clear\",\"amount\":1}"))
            assertNotNull(MitigationRules.legacyOption(automation(rule(steps)), "mitigation-a"), steps);
        for (String steps : List.of(
                dice,                                                                  // hidden dice without the saved Armor Slot
                dice.replace("\"sides\":6", "\"sides\":8") + "," + save,              // not a d6
                dice.replace("\"success\":6", "\"success\":5") + "," + save,          // not a 6
                dice.replace("actor.base.proficiency", "actor.level") + "," + save,     // not Proficiency dice
                choose + "," + String.format(branch, "2"),                               // a recovery of 2
                choose.replace("\"hope\"", "\"mind\"") + "," + String.format(branch, "1"), // other options
                "{\"type\":\"change\",\"resource\":{\"track\":\"stress\"},\"operation\":\"clear\",\"amount\":1}")) { // no marksHp gate
            assertEquals("This mitigation uses a value the host cannot apply.",
                    assertThrows(IllegalArgumentException.class, () -> MitigationRules.legacyOption(automation(rule(steps)), "mitigation-a")).getMessage(), steps);
        }
    }

    private static String rule(String steps) {
        return "{\"rules\":[{\"id\":\"mitigation-a\",\"label\":\"A\",\"trigger\":{\"type\":\"event\",\"event\":\"damage.before\"},\"steps\":[" + steps + "]}]}";
    }

    /** A change of Hope or Stress the host cannot mirror, or a Fear it cannot grant, is refused: the host would drop it silently. */
    @Test
    void refusesAChangeOfTracksTheHostCannotMirror() throws Exception {
        for (String step : List.of(
                "{\"type\":\"change\",\"resource\":{\"track\":\"hope\"},\"operation\":\"gain\",\"amount\":{\"expr\":\"actor.level\"}}",
                "{\"type\":\"change\",\"resource\":{\"track\":\"stress\"},\"operation\":\"clear\",\"amount\":{\"expr\":\"actor.level\"}}",
                "{\"type\":\"change\",\"resource\":{\"track\":\"hope\"},\"operation\":\"clear\",\"amount\":1}",
                "{\"type\":\"changeFear\",\"operation\":\"clear\",\"amount\":1}",
                "{\"type\":\"branch\",\"condition\":true,\"then\":[{\"type\":\"change\",\"resource\":{\"track\":\"hope\"},\"operation\":\"gain\",\"amount\":1}]}")) {
            SourceAutomation.V2 v2 = automation("{\"rules\":[{\"id\":\"mitigation-a\",\"label\":\"A\",\"trigger\":{\"type\":\"event\",\"event\":\"damage.before\"},\"steps\":["
                    + step + "]}]}");
            assertEquals("This mitigation uses a value the host cannot apply.",
                    assertThrows(IllegalArgumentException.class, () -> MitigationRules.legacyOption(v2, "mitigation-a")).getMessage(), step);
        }
    }

    /**
     * Valorstone's attachment carries its damage.before rule into the armor it is attached to (attachments.ts merges it into
     * the armor's automation, which the host reads as the stored armor copy). Read as that armor's automation, the host's option
     * is the one listed in mitigation-options.json.
     */
    @Test
    void readsValorstonesAttachedMitigationOnTheArmor() throws Exception {
        JsonNode live = entry("items.json", "valorstone").path("automation").path("rules").path(0).path("steps").path(0);
        assertEquals("attach", live.path("type").asText());
        SourceAutomation.V2 armor = SourceAutomation.of(live.path("automation")).v2("armor", "Leather Armor");
        JsonNode option = options("attached").path(0).path("options").path(0);
        assertEquals("mitigation-resilient", option.path("id").asText());
        assertEquals(option, MitigationRules.legacyOption(armor, "mitigation-resilient"));
    }

    /** The source a path names ({@code /features/name=X/automation}) inside a catalog entry. */
    private static JsonNode at(JsonNode entry, String path) {
        JsonNode node = entry;
        for (String part : path.substring(1).split("/")) {
            if (part.startsWith("name=")) {
                JsonNode found = null;
                for (JsonNode item : node) if (part.substring(5).equals(item.path("name").asText())) found = item;
                node = found;
            } else node = node.path(part);
            assertNotNull(node, path);
        }
        return node;
    }

    @Test
    void refusesACostTheHostCannotApply() throws Exception {
        SourceAutomation.V2 v2 = automation("""
                {"rules":[{"id":"mitigation-a","label":"A","trigger":{"type":"event","event":"damage.before"},
                  "steps":[{"type":"spend","resource":{"track":"hope"},"amount":{"expr":"actor.level"}}]}]}""");
        assertEquals("This mitigation uses a value the host cannot apply.",
                assertThrows(IllegalArgumentException.class, () -> MitigationRules.legacyOption(v2, "mitigation-a")).getMessage());
    }
    /**
     * A held die of the maintained Prayer Dice (the Seraph class entry) offers a mitigation option the host reads by its id and label
     * (the reduction and the die's end are the browser's damage resolution), and it is a valid source only with its saved bindings.
     */
    @Test
    void readsAPrayerDieOptionAndValidatesTheDieWithItsBindings() throws Exception {
        JsonNode classes = dmmt.online.LiveCatalogs.read("classes");
        JsonNode seraph = null;
        for (JsonNode candidate : classes.path("entries")) if ("seraph".equals(candidate.path("id").asText())) seraph = candidate;
        assertNotNull(seraph);
        List<JsonNode> dice = find(seraph, node -> "Prayer Dice".equals(node.path("key").asText()) && node.has("stacking"));
        assertEquals(1, dice.size());
        ObjectNode die = (ObjectNode) dice.get(0).path("automation").deepCopy();
        for (JsonNode rule : die.path("rules"))
            for (String field : List.of("label", "description"))
                if (rule.has(field)) ((ObjectNode) rule).put(field, rule.path(field).asText().replace("{n}", "2").replace("{value}", "3"));
        SourceAutomation automation = SourceAutomation.of(die);
        assertFalse(automation.validate("classes", "Prayer Dice 2 (3)").valid(), "params.value needs the binding");
        ObjectNode instance = MAPPER.createObjectNode();
        instance.putObject("params").put("n", 2).put("value", 3);
        assertTrue(automation.validate("classes", "Prayer Dice 2 (3)", SourceAutomation.paramTypes(instance)).valid());
        assertEquals(MAPPER.readTree("{\"id\":\"mitigation-spend\",\"label\":\"Prayer die: reduce by 3\"}"), MitigationRules.legacyOption(SourceAutomation.of(die).v2("classes", "Prayer Dice 2 (3)", SourceAutomation.paramTypes(instance)), "mitigation-spend"));
    }
}
