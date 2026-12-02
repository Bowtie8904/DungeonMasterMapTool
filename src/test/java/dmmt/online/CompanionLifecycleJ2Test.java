package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.CompanionDeclarations;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task J2: the host half of the companion lifecycle. The batches the v2 runtime builds for Creature Comfort (pinned by the
 * browser test {@code j2-companion-parity.test.ts} in {@code j2-companion-batches.json}) apply on the host and leave Hope, Stress
 * and the companion's Stress as v1's {@code runAction} did; the {@code companionStress} track is bounded, needs a companion and
 * locks a companion whose last slot is marked out as v1's {@code syncCompanion}. Every host reader of the companion declaration
 * ({@link CompanionDeclarations}: stat folds, the shared companion weapon, the Bonded damage check) answers a converted v2 sheet as
 * it answers the same v1 sheet.
 */
class CompanionLifecycleJ2Test {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path FIXTURE = Path.of("src/test/resources/daggerheart/automation-v2/j2-companion-batches.json");

    /** v1's Companion automation (catalog-v1-sources), trimmed to the options the checks read; the v2 sheet holds its conversion. */
    private static final String V1_COMPANION = """
            {"companion":{"evasion":10,"stress":3,"maxStress":6,"damage":"d6","range":"Melee","dice":["d6","d8","d10","d12"],
             "ranges":["Melee","Very Close","Close","Far","Very Far"],"options":[
              {"id":"intelligent","name":"Intelligent","max":3,"choose":"experience","text":"Permanently increase one companion Experience by +1."},
              {"id":"light-in-the-dark","name":"Light in the Dark","max":1,"stat":"hope","value":1,"text":"Your character has one additional Hope slot."},
              {"id":"armored","name":"Armored","max":1,"text":"When your companion takes damage, you may mark one owner Armor Slot instead of companion Stress."},
              {"id":"bonded","name":"Bonded","max":1,"text":"When you mark your last HP, roll one d6 per unmarked companion Stress slot and mark those slots. Any 6 clears your last HP and returns you to the scene."},
              {"id":"aware","name":"Aware","max":3,"stat":"evasion","value":2,"text":"Permanently increase companion Evasion by +2."}]}}
            """;

    private static JsonNode scenario(int index) throws Exception {
        return MAPPER.readTree(MAPPER.readTree(FIXTURE.toFile()).get(index).toString().replace("ACTOR", "pc-1"));
    }

    private static Map<String, ObjectNode> sheets(ObjectNode sheet) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        out.put("pc-1", sheet);
        return out;
    }

    /** The converted (v2) Beastbound sheet of the first pinned scenario. */
    private static ObjectNode v2Sheet() throws Exception {
        return (ObjectNode) scenario(0).path("start").deepCopy();
    }

    /** The same sheet with the Companion feature's v1 automation. */
    private static ObjectNode v1Sheet() throws Exception {
        ObjectNode sheet = v2Sheet();
        for (JsonNode feature : sheet.path("features"))
            if ("Companion".equals(feature.path("name").asText())) ((ObjectNode) feature).set("automation", MAPPER.readTree(V1_COMPANION));
        return sheet;
    }

    @Test
    void creatureComfortBatchesLeaveTheSheetAsV1sRunAction() throws Exception {
        JsonNode scenarios = MAPPER.readTree(FIXTURE.toFile());
        assertEquals(3, scenarios.size());
        for (int i = 0; i < scenarios.size(); i++) {
            JsonNode scenario = scenario(i);
            String name = scenario.path("name").asText();
            ObjectNode sheet = (ObjectNode) scenario.path("start").deepCopy();
            AutomationBatch.apply(scenario.path("request"), "pc-1", sheets(sheet), 0);
            JsonNode expected = scenario.path("expected");
            assertEquals(expected.path("hopeOn").asInt(), sheet.path("hope").path("on").asInt(), name + ": Hope");
            assertEquals(expected.path("stressOn").asInt(), sheet.path("stress").path("on").asInt(), name + ": Stress");
            assertEquals(expected.path("companionStressOn").asInt(), sheet.path("companion").path("stress").path("on").asInt(), name + ": companion Stress");
            assertEquals(1, sheet.path("automationState").path("sources").path(scenario.path("source").asText()).path("counters")
                    .path("source").path("used").asInt(), name + ": the shared rest use");
            assertFalse(sheet.path("companion").path("unavailable").asBoolean(), name + ": clearing never locks the companion out");
        }
    }

    /** A change of the companion's Stress on the first scenario's sheet (companion Stress 2 of 3). */
    private static ObjectNode companionChange(String operation, int requested, int amount, int before, int after) throws Exception {
        ObjectNode request = (ObjectNode) scenario(0).path("request").deepCopy();
        ArrayNode operations = request.putArray("operations");
        operations.addObject().put("type", "change").put("operation", operation).put("requested", requested).put("amount", amount)
                .put("before", before).put("after", after)
                .putObject("resource").putObject("resource").put("actor", "pc-1").put("track", "companionStress");
        return request;
    }

    @Test
    void markingTheLastCompanionStressSlotLocksTheCompanionOutAsV1() throws Exception {
        ObjectNode sheet = v2Sheet();
        AutomationBatch.apply(companionChange("mark", 1, 1, 2, 3), "pc-1", sheets(sheet), 0);
        assertEquals(3, sheet.path("companion").path("stress").path("on").asInt());
        assertTrue(sheet.path("companion").path("unavailable").asBoolean());
        assertFalse(CompanionDeclarations.available(sheet));
    }

    @Test
    void companionStressChangesAreBoundedAndNeedACompanion() throws Exception {
        ObjectNode full = v2Sheet();
        ObjectNode before = full.deepCopy();
        // A stale before value or an after beyond the slots rejects the whole batch.
        assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(companionChange("mark", 1, 1, 1, 2), "pc-1", sheets(full), 0));
        assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(companionChange("set", 4, 4, 2, 4), "pc-1", sheets(full), 0));
        assertEquals(before, full);
        ObjectNode none = v2Sheet();
        none.remove("companion");
        assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(companionChange("clear", 1, 1, 2, 1), "pc-1", sheets(none), 0));
        ObjectNode undeclared = v2Sheet();
        for (JsonNode feature : undeclared.path("features")) if ("Companion".equals(feature.path("name").asText())) ((ObjectNode) feature).remove("automation");
        assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(companionChange("clear", 1, 1, 2, 1), "pc-1", sheets(undeclared), 0));
    }

    @Test
    void theHostReadsAV2CompanionDeclarationAsTheV1One() throws Exception {
        ObjectNode v1 = v1Sheet(), v2 = v2Sheet();
        JsonNode one = CompanionDeclarations.rules(v1), two = CompanionDeclarations.rules(v2);
        assertFalse(CompanionDeclarations.isV2(one));
        assertTrue(CompanionDeclarations.isV2(two));
        for (String field : List.of("evasion", "stress", "maxStress", "damage", "range", "dice", "ranges"))
            assertEquals(one.get(field), two.get(field), field);
        for (int i = 0; i < 2; i++) {
            ObjectNode sheet = i == 0 ? v1 : v2;
            assertTrue(CompanionDeclarations.available(sheet));
            assertEquals(0, CompanionDeclarations.training(sheet, "armored"));
            assertFalse(CompanionDeclarations.trainedCapability(sheet, "armored"));
            ArrayNode training = sheet.withObject("/companion").withArray("training");
            training.removeAll();
            training.addObject().put("id", "armored");
            training.addObject().put("id", "bonded");
            training.addObject().put("id", "aware");
            training.addObject().put("id", "aware");
            assertEquals(2, CompanionDeclarations.training(sheet, "aware"));
            assertTrue(CompanionDeclarations.trainedCapability(sheet, "armored"));
            assertTrue(CompanionDeclarations.trainedCapability(sheet, "rescue"));
            sheet.withObject("/companion/stress").put("on", 3);
            assertFalse(CompanionDeclarations.available(sheet));
        }
        // Expert and Advanced Training count the same whichever version declares them.
        assertEquals(CompanionDeclarations.trainingCount(MAPPER.readTree("{\"companionTraining\":2}")),
                CompanionDeclarations.trainingCount(MAPPER.readTree("""
                        {"rules":[{"id":"companion-training","trigger":{"type":"passive"},"steps":[{"type":"companionTraining","count":2}]}]}
                        """)));
        assertNull(CompanionDeclarations.of(MAPPER.readTree("""
                {"rules":[{"id":"c","trigger":{"type":"passive"},"condition":true,"steps":[{"type":"companion"}]}]}
                """)));
    }

    @Test
    void theSharedCompanionWeaponAndTheBondedDamageCheckReadAV2Companion() throws Exception {
        for (ObjectNode sheet : List.of(v1Sheet(), v2Sheet())) {
            List<JsonNode> weapons = ChatCards.entries(sheet, "weapon");
            assertEquals(1, weapons.stream().filter(weapon -> "companion".equals(weapon.path("generated").asText())).count());
            ObjectNode before = sheet.deepCopy();
            before.withObject("/hp").put("on", 5).put("slots", 6);
            ArrayNode training = before.withObject("/companion").withArray("training");
            training.removeAll();
            training.addObject().put("id", "bonded");
            before.withObject("/companion/stress").put("on", 0);
            ObjectNode next = before.deepCopy();
            next.withObject("/companion").put("bondedAttempted", true).put("unavailable", true);
            next.withObject("/companion/stress").put("on", next.path("companion").path("stress").path("slots").asInt());
            assertDoesNotThrow(() -> BoneValorRules.validateDamage(before, next, 1));
            next.withObject("/hp").put("on", 4);
            assertThrows(IllegalArgumentException.class, () -> BoneValorRules.validateDamage(before, next, 1));
        }
    }

    @Test
    void aTrainedV2OptionFoldsItsModifiersOnTheHostAsTheV1OptionDoes() throws Exception {
        ObjectNode v1 = v1Sheet(), v2 = v2Sheet();
        // The same Evasion bonus on a trained option: a v1 modifier, or a v2 modify step of the option's own source.
        ((ObjectNode) CompanionDeclarations.rules(v1).path("options").get(0)).set("automation",
                MAPPER.readTree("{\"modifiers\":[{\"stat\":\"evasion\",\"value\":1}]}"));
        ((ObjectNode) CompanionDeclarations.rules(v2).path("options").get(0)).set("automation", MAPPER.readTree("""
                {"rules":[{"id":"sharp","trigger":{"type":"passive"},"steps":[{"type":"modify","stat":"evasion","value":1}]}]}
                """));
        double untrained = CharacterSheetRules.browserRules(v1, 0, Set.of()).evasion();
        assertEquals(untrained, CharacterSheetRules.browserRules(v2, 0, Set.of()).evasion());
        for (ObjectNode sheet : List.of(v1, v2)) {
            ArrayNode training = sheet.withObject("/companion").withArray("training");
            training.removeAll();
            training.addObject().put("id", "intelligent").put("experience", 0);
        }
        assertEquals(untrained + 1, CharacterSheetRules.browserRules(v1, 0, Set.of()).evasion());
        assertEquals(untrained + 1, CharacterSheetRules.browserRules(v2, 0, Set.of()).evasion());
    }
}
