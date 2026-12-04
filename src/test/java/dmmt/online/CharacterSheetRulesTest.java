package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CharacterSheetRulesTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void normalLoadoutKeepsItsLimitAndRespectsLegitimateCapacityBonuses() throws Exception {
        JsonNode sheet = mapper.readTree("""
                {"loadout":[{},{},{},{},{},{}]}
                """);
        assertNotNull(CharacterSheetRules.problem(sheet, mapper.createObjectNode(), false, 0, java.util.Set.of()));
        ((com.fasterxml.jackson.databind.node.ObjectNode) sheet).set("activeArmor", mapper.readTree("""
                {"name":"Pack","instanceId":"armor-1","automation":{"rules":[{"id":"capacity","trigger":{"type":"passive"},
                 "steps":[{"type":"modify","stat":"loadoutMax","value":1}]}]}}"""));
        assertNull(CharacterSheetRules.problem(sheet, mapper.createObjectNode(), false, 0, java.util.Set.of()));
        // Task M3: the same bonus as a v1 modifier is no longer read; the save check names the v1 source instead.
        ((com.fasterxml.jackson.databind.node.ObjectNode) sheet).set("activeArmor", mapper.readTree("""
                {"name":"Pack","automation":{"modifiers":[{"stat":"loadoutMax","value":1}]}}"""));
        String problem = CharacterSheetRules.problem(sheet, mapper.createObjectNode(), false, 0, java.util.Set.of());
        assertNotNull(problem);
        org.junit.jupiter.api.Assertions.assertTrue(problem.contains("Pack still uses version-1 automation"), problem);
    }

    @Test
    void onlyTestingCharactersCanFreelyChangeIdentityAndMulticlass() throws Exception {
        JsonNode previous = mapper.readTree("""
                {"className":"Ranger","subclass":"Wayfinder","ancestry":"Human","community":"Wildborne"}
                """);
        JsonNode next = previous.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) next).put("className", "Warrior");
        assertNotNull(CharacterSheetRules.problem(next, previous, false, 0, java.util.Set.of()));
        ((com.fasterxml.jackson.databind.node.ObjectNode) next).put("testingCharacter", true);
        assertNull(CharacterSheetRules.problem(next, previous, true, 0, java.util.Set.of()));
        JsonNode legitimate = mapper.readTree("""
                {"levelUps":[{"level":5,"advancements":[{"type":"multiclass"}]}]}
                """);
        assertNull(CharacterSheetRules.problem(legitimate, mapper.createObjectNode(), false, 0, java.util.Set.of()));
        JsonNode early = mapper.readTree("""
                {"levelUps":[{"level":2,"advancements":[{"type":"multiclass"}]}]}
                """);
        assertNotNull(CharacterSheetRules.problem(early, mapper.createObjectNode(), false, 0, java.util.Set.of()));
        JsonNode repeated = mapper.readTree("""
                {"levelUps":[{"level":5,"advancements":[{"type":"multiclass"},{"type":"multiclass"}]}]}
                """);
        assertNotNull(CharacterSheetRules.problem(repeated, mapper.createObjectNode(), false, 0, java.util.Set.of()));
        assertNull(CharacterSheetRules.problem(previous, previous, false, 0, java.util.Set.of()));
    }

    @Test
    void anAutomationWithRulesIsV2AndItsV1LookingModifiersNeverCount() throws Exception {
        JsonNode sheet = mapper.readTree("""
                {"level":1,"proficiency":{"on":2},"traits":[{"name":"Agility","mod":1}],
                 "features":[{"name":"Hybrid","automation":{"rules":[],
                   "modifiers":[{"stat":"proficiency","value":5},{"stat":"traits","value":5},{"stat":"loadoutMax","value":5}],
                   "conditionalModifiers":[{"stat":"proficiency","value":5}]}}]}
                """);
        CharacterSheetRules.HostTotals totals = CharacterSheetRules.hostTotals(sheet, 0, java.util.Set.of());
        assertEquals(2, totals.proficiency());
        assertEquals(1, totals.traits().get("Agility"));
        assertEquals(5.0, totals.loadoutCapacity());
        // The block is a v2 source (invalid, with no instance ID), so it fails visibly instead of counting as v1.
        assertEquals(1, CharacterSheetRules.statProblems(sheet, 0, java.util.Set.of(), java.util.List.of("proficiency")).size());
        assertThrows(IllegalArgumentException.class, () -> CharacterSheetRules.proficiencyTotal(sheet, 0, java.util.Set.of()));
    }
}
