package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Task L1: the host reads a v2 damage.before rule as the v1 mitigation option it was converted from. */
class MitigationRulesTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static SourceAutomation.V2 automation(String json) throws Exception {
        return SourceAutomation.of(MAPPER.readTree(json)).v2("armor", "Example");
    }

    @Test
    void readsGatesCostsAndArmorCostsInTheV1Shape() throws Exception {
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
     * Task L2a: dice and consequence steps (damageDice, applyEffect, removeEffect, change, roll, report) are applied by the browser;
     * v1's host reads none of the fields they come from, so the host's option is unchanged by them.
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

    /**
     * Task L2a host parity: every damage.before rule of the maintained entries that ship with L2a fields reads as its archived v1
     * option does on the host (the fields resolveBoneValorDamage reads: passive, the stage gates, costs and Armor Slot costs).
     */
    @Test
    void readsTheConvertedL2aCatalogOptionsLikeTheirV1Originals() throws Exception {
        JsonNode archive = MAPPER.readTree(Path.of("src", "test", "resources", "daggerheart", "automation-v2", "catalog-v1-sources.json").toFile())
                .path("files");
        Map<String, List<String>> entries = Map.of("ancestries.json", List.of("galapa"),
                "armor.json", List.of("harrowbone-armor", "circle-forged-dreadplate"),
                "classes.json", List.of("sorcerer-primal-origin-mastery", "rogue-syndicate-mastery"),
                "domain-cards.json", List.of("shrug-it-off"), "items.json", List.of("lightning-scarab"),
                "transformations.json", List.of("werewolf"));
        int compared = 0;
        for (var file : entries.entrySet()) {
            JsonNode catalog = MAPPER.readTree(Path.of("dmmap-daggerheart", file.getKey()).toFile());
            for (String id : file.getValue()) {
                JsonNode entry = null;
                for (JsonNode candidate : catalog.path("entries")) if (id.equals(candidate.path("id").asText())) entry = candidate;
                assertNotNull(entry, id);
                for (var sources = archive.path(file.getKey()).path(id).fields(); sources.hasNext();) {
                    var source = sources.next();
                    JsonNode original = source.getValue();
                    JsonNode live = at(entry, source.getKey());
                    assertTrue(live.has("rules"), id + source.getKey());
                    SourceAutomation.V2 v2 = SourceAutomation.of(live).v2(file.getKey().replace(".json", ""), entry.path("name").asText());
                    for (String list : List.of("mitigation", "conditionalMitigation"))
                        for (JsonNode option : original.path(list)) {
                            assertEquals(hostRead(option), MitigationRules.legacyOption(v2, "mitigation-" + option.path("id").asText()),
                                    id + " " + option.path("id").asText());
                            compared++;
                        }
                }
            }
        }
        assertEquals(8, compared);
    }

    /**
     * Task L2b host parity: every damage.before rule of the maintained entries that ship with L2b fields reads as its archived v1
     * option does on the host, including what the host settles itself (quantity, Fear, Hope, Stress, the recovery choice and the
     * hidden roll).
     */
    @Test
    void readsTheConvertedL2bCatalogOptionsLikeTheirV1Originals() throws Exception {
        JsonNode archive = MAPPER.readTree(Path.of("src", "test", "resources", "daggerheart", "automation-v2", "catalog-v1-sources.json").toFile())
                .path("files");
        Map<String, List<String>> entries = Map.of(
                "armor.json", List.of("resonant-aegis", "prismhide-armor", "briarforged-armor", "ruinwake-aegis", "brightnerv-vest",
                        "gravefaith-harness", "banded-armor", "legendary-banded-armor", "godbound-laminar"),
                "classes.json", List.of("brawler-juggernaut-mastery", "brawler-juggernaut-specialization", "warlock-pact-of-the-wrathful-foundation"),
                "consumables.json", List.of("mirror-of-marigold"),
                "domain-cards.json", List.of("dark-army", "never-upstaged", "octarine-brace", "rise-up", "spellcharge", "splendor-touched",
                        "thorn-skin", "unyielding-armor"));
        int compared = 0;
        java.util.Set<String> settled = new java.util.TreeSet<>();
        for (var file : entries.entrySet()) {
            JsonNode catalog = MAPPER.readTree(Path.of("dmmap-daggerheart", file.getKey()).toFile());
            for (String id : file.getValue()) {
                JsonNode entry = null;
                for (JsonNode candidate : catalog.path("entries")) if (id.equals(candidate.path("id").asText())) entry = candidate;
                assertNotNull(entry, id);
                for (var sources = archive.path(file.getKey()).path(id).fields(); sources.hasNext();) {
                    var source = sources.next();
                    JsonNode live = at(entry, source.getKey());
                    assertTrue(live.has("rules"), id + source.getKey());
                    SourceAutomation.V2 v2 = SourceAutomation.of(live).v2(file.getKey().replace(".json", ""), entry.path("name").asText());
                    for (String list : List.of("mitigation", "conditionalMitigation"))
                        for (JsonNode option : source.getValue().path(list)) {
                            JsonNode read = MitigationRules.legacyOption(v2, "mitigation-" + option.path("id").asText());
                            assertEquals(hostRead(option), read, id + " " + option.path("id").asText());
                            for (String field : List.of("quantity", "giveFear", "clearStress", "gainHope", "markStress", "recoveryChoice", "hiddenRoll"))
                                if (read.has(field)) settled.add(field);
                            compared++;
                        }
                }
            }
        }
        assertEquals(22, compared);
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
     * Task L2c host parity: the options of every effect of the released entries (EffectDef.mitigation) read from the live v2 effect's
     * damage.before rules, as the host reads a held v2 instance (category classes), as their archived v1 options do.
     */
    @Test
    void readsTheConvertedL2cEffectOptionsLikeTheirV1Originals() throws Exception {
        JsonNode archive = MAPPER.readTree(Path.of("src", "test", "resources", "daggerheart", "automation-v2", "catalog-v1-sources.json").toFile())
                .path("files");
        Map<String, List<String>> entries = Map.of("armor.json", List.of("endure-all-bulwark"),
                "classes.json", List.of("witch-moon-foundation", "druid-warden-of-the-elements-mastery", "guardian"),
                "consumables.json", List.of("circle-of-the-void", "pastries-of-warmth", "vial-of-featherfall"),
                "domain-cards.json", List.of("book-of-yarrow", "conjure-swarm", "frenzy", "specter-of-the-dark"),
                "items.json", List.of("soulweave-cloak", "two-faced-aegis-brooch"));
        int compared = 0;
        for (var file : entries.entrySet()) {
            JsonNode catalog = MAPPER.readTree(Path.of("dmmap-daggerheart", file.getKey()).toFile());
            for (String id : file.getValue()) {
                JsonNode entry = null;
                for (JsonNode candidate : catalog.path("entries")) if (id.equals(candidate.path("id").asText())) entry = candidate;
                assertNotNull(entry, id);
                for (JsonNode definition : find(archive.path(file.getKey()).path(id), node -> node.path("mitigation").isArray() && node.has("kind"))) {
                    String name = definition.path("name").asText();
                    List<JsonNode> live = find(entry, node -> name.equals(node.path("key").asText()) && node.has("stacking"));
                    assertTrue(!live.isEmpty(), id + " " + name);
                    SourceAutomation automation = SourceAutomation.of(live.get(0).path("automation"));
                    assertTrue(automation.isV2(), name);
                    SourceAutomation.V2 v2 = automation.v2("classes", name);
                    for (JsonNode option : definition.path("mitigation")) {
                        assertEquals(hostRead(option), MitigationRules.legacyOption(v2, "mitigation-" + option.path("id").asText()),
                                name + " " + option.path("id").asText());
                        compared++;
                    }
                }
            }
        }
        // Fourteen effects; the Tekaira Armored Beetles have two options.
        assertEquals(15, compared);
    }

    /**
     * Task L3 host parity: Sparkleweave's and Claws of Yifang's options read as their archived v1 options do on the host (which
     * reads none of the stored fields), Shield Aura's effect option likewise, and the effect a stored option applies is a valid
     * v2 source on the host once it holds its saved binding (typed params), and invalid without it.
     */
    @Test
    void readsTheConvertedL3OptionsLikeTheirV1OriginalsAndValidatesStoredEffectsWithTheirBindings() throws Exception {
        JsonNode archive = MAPPER.readTree(Path.of("src", "test", "resources", "daggerheart", "automation-v2", "catalog-v1-sources.json").toFile())
                .path("files");
        int compared = 0, stored = 0;
        for (String[] pair : new String[][] {{"armor.json", "sparkleweave"}, {"weapons.json", "claws-of-yifang"}}) {
            JsonNode catalog = MAPPER.readTree(Path.of("dmmap-daggerheart", pair[0]).toFile());
            JsonNode entry = null;
            for (JsonNode candidate : catalog.path("entries")) if (pair[1].equals(candidate.path("id").asText())) entry = candidate;
            assertNotNull(entry, pair[1]);
            SourceAutomation.V2 v2 = SourceAutomation.of(entry.path("automation")).v2(pair[0].replace(".json", ""), entry.path("name").asText());
            for (JsonNode option : archive.path(pair[0]).path(pair[1]).path("/automation").path("mitigation")) {
                assertEquals(hostRead(option), MitigationRules.legacyOption(v2, "mitigation-" + option.path("id").asText()), pair[1]);
                compared++;
            }
            for (JsonNode effect : find(entry, node -> node.has("bindings") && node.has("stacking"))) {
                SourceAutomation automation = SourceAutomation.of(effect.path("automation"));
                assertFalse(automation.validate("classes", effect.path("name").asText()).valid(), pair[1] + ": params.stored needs the binding");
                ObjectNode instance = MAPPER.createObjectNode();
                instance.putObject("params").put("stored", 4);
                assertTrue(automation.validate("classes", effect.path("name").asText(), SourceAutomation.paramTypes(instance)).valid(), pair[1]);
                stored++;
            }
        }
        JsonNode cards = MAPPER.readTree(Path.of("dmmap-daggerheart", "domain-cards.json").toFile());
        for (JsonNode candidate : cards.path("entries")) {
            if (!"shield-aura".equals(candidate.path("id").asText())) continue;
            JsonNode original = find(archive.path("domain-cards.json").path("shield-aura"), node -> node.path("mitigation").isArray() && node.has("kind")).get(0);
            JsonNode live = find(candidate, node -> "Shield Aura".equals(node.path("key").asText()) && node.has("stacking")).get(0);
            SourceAutomation.V2 v2 = SourceAutomation.of(live.path("automation")).v2("classes", "Shield Aura");
            for (JsonNode option : original.path("mitigation")) {
                assertEquals(hostRead(option), MitigationRules.legacyOption(v2, "mitigation-" + option.path("id").asText()), "Shield Aura");
                compared++;
            }
        }
        assertEquals(3, compared);
        assertEquals(2, stored);
    }

    /**
     * Task L2c: a loadout card's damage.after rules (v1 conditionalDamageRewards) read as the Hope gain and Armor clear the host's
     * incoming-damage path settles itself; any other step is refused instead of being dropped.
     */
    @Test
    void readsDamageRewardsAndRefusesOtherSteps() throws Exception {
        JsonNode archive = MAPPER.readTree(Path.of("src", "test", "resources", "daggerheart", "automation-v2", "catalog-v1-sources.json").toFile())
                .path("files").path("domain-cards.json");
        JsonNode catalog = MAPPER.readTree(Path.of("dmmap-daggerheart", "domain-cards.json").toFile());
        int compared = 0;
        for (String id : List.of("blood-touched", "valor-touched")) {
            JsonNode entry = null;
            for (JsonNode candidate : catalog.path("entries")) if (id.equals(candidate.path("id").asText())) entry = candidate;
            assertNotNull(entry, id);
            JsonNode rewards = archive.path(id).path("/automation").path("conditionalDamageRewards");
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

    /** The host hard-codes these shapes (v1's hiddenRoll, recoveryChoice and clearStress); another shape is refused, not resolved wrongly. */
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
     * Task Z4: Valorstone's v2 attachment carries its damage.before rule into the armor it is attached to (attachments.ts merges it
     * into the armor's automation, which the host reads as the stored armor copy). Read as that armor's v2 automation, the host's
     * option is the one it read from v1's merged attachment mitigation.
     */
    @Test
    void readsValorstonesAttachedMitigationOnTheArmorLikeV1() throws Exception {
        JsonNode original = MAPPER.readTree(Path.of("src", "test", "resources", "daggerheart", "automation-v2", "catalog-v1-sources.json").toFile())
                .path("files").path("items.json").path("valorstone").path("/automation").path("attach").path("automation");
        JsonNode live = null;
        for (JsonNode entry : MAPPER.readTree(Path.of("dmmap-daggerheart", "items.json").toFile()).path("entries"))
            if ("valorstone".equals(entry.path("id").asText())) live = entry.path("automation").path("rules").path(0).path("steps").path(0);
        assertNotNull(live);
        assertEquals("attach", live.path("type").asText());
        SourceAutomation.V2 armor = SourceAutomation.of(live.path("automation")).v2("armor", "Leather Armor");
        JsonNode option = original.path("mitigation").path(0);
        assertEquals("resilient", option.path("id").asText());
        assertEquals(hostRead(option), MitigationRules.legacyOption(armor, "mitigation-resilient"));
    }

    /** The v1 option as the host's incoming-damage path reads it, in the shape legacyOption returns. */
    private static ObjectNode hostRead(JsonNode option) {
        ObjectNode out = MAPPER.createObjectNode().put("id", "mitigation-" + option.path("id").asText()).put("label", option.path("label").asText());
        if (option.path("passive").asBoolean()) out.put("passive", true);
        ObjectNode when = MAPPER.createObjectNode();
        for (String gate : List.of("armor", "lastArmor", "lastHp", "markingHp", "avoidsAll"))
            if (option.path("when").path(gate).asBoolean()) when.put(gate, true);
        if (option.path("when").path("minMarkedHp").asInt() > 0) when.set("minMarkedHp", option.path("when").path("minMarkedHp"));
        if (option.path("when").path("severity").size() > 0) when.set("severity", option.path("when").path("severity"));
        if (!when.isEmpty()) out.set("when", when);
        if (option.path("finalSevere").asBoolean()) out.put("finalSevere", true);
        if (option.path("insteadOfArmor").asBoolean()) out.put("insteadOfArmor", true);
        for (String field : List.of("cost", "armorCost")) if (option.path(field).size() > 0) out.set(field, option.path(field));
        // Task L2b: the fields the host settles itself.
        for (String field : List.of("quantity", "recoveryChoice", "hiddenRoll")) if (option.path(field).asBoolean()) out.put(field, true);
        for (String field : List.of("giveFear", "clearStress", "gainHope", "markStress"))
            if (option.path(field).asInt() > 0) out.set(field, option.path(field));
        return out;
    }

    /** The source an archive path names ({@code /features/name=X/automation}) inside a catalog entry. */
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
     * Task Z3: a held die of the live v2 Prayer Dice (the Seraph class entry) offers v1's mitigation option, which the host reads as v1's
     * (the reduction and the die's end are the browser's damage resolution), and it is a valid source only with its saved bindings.
     */
    @Test
    void readsAPrayerDieOptionLikeV1AndValidatesTheDieWithItsBindings() throws Exception {
        JsonNode classes = MAPPER.readTree(Path.of("dmmap-daggerheart", "classes.json").toFile());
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
        // v1's die option (engine.ts rollDicePool): reduce by the face, requiresEffect and endEffect its own name.
        JsonNode v1 = MAPPER.readTree("""
                {"id":"spend","label":"Prayer die: reduce by 3","reduce":3,"requiresEffect":"Prayer Dice 2 (3)","endEffect":"Prayer Dice 2 (3)"}""");
        assertEquals(hostRead(v1), MitigationRules.legacyOption(SourceAutomation.of(die).v2("classes", "Prayer Dice 2 (3)", SourceAutomation.paramTypes(instance)), "mitigation-spend"));
    }
}
