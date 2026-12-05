package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SourceAutomation;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Host reads of the generated weapon's own modifiers and the critical-melee fields. The generated weapon comes from the test
 * subclass {@code test-class-unarmed-path-foundation} (+1 Evasion while its weapon is the only active weapon), the critical
 * rules from {@code test-critical-reward-card} and {@code test-critical-proficiency-card}.
 */
class GeneratedWeaponHostTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode feature() {
        return TestCatalogs.entry("classes", "test-class-unarmed-path-foundation").get("features").get(0);
    }

    /** A level-1 sheet with base Evasion 0 and Proficiency 1, the test feature and these active weapons and effects. */
    private static ObjectNode sheet(JsonNode activeWeapon, boolean withDisplayBuff) {
        ObjectNode sheet = MAPPER.createObjectNode();
        sheet.put("level", 1).put("evasion", 0);
        sheet.putObject("proficiency").put("slots", 6).put("total", 6).put("on", 1);
        ArrayNode traits = sheet.putArray("traits");
        for (String trait : List.of("Agility", "Strength", "Finesse", "Instinct", "Presence", "Knowledge"))
            traits.addObject().put("name", trait).put("mod", 0).put("marked", false);
        ObjectNode feature = ((ObjectNode) feature().deepCopy()).put("source", "Subclass").put("instanceId", "feat-1");
        sheet.put("nextInstanceId", 2);
        sheet.putArray("features").add(feature);
        sheet.putArray("activeWeapons").add(activeWeapon);
        ArrayNode effects = sheet.putArray("effects");
        // The browser saves a display-only buff for an active generated weapon; it adds nothing (the v2 step gives the bonus).
        if (withDisplayBuff) effects.addObject().put("id", "generated-weapon").put("key", "generated-weapon")
                .put("name", feature.path("name").asText()).put("kind", "buff").put("stacking", "replaceKey")
                .put("text", feature.path("text").asText()).put("until", "manual").put("source", "Test Fists");
        return sheet;
    }

    private static ObjectNode generatedWeapon() {
        return MAPPER.createObjectNode().put("name", "Test Fists").put("slot", "Primary").put("range", "Melee").put("damage", "d8+d6")
                .put("damageType", "phys").put("hands", 2).put("tier", 1).put("trait", "Agility").put("generated", "brawler");
    }

    private static ObjectNode otherWeapon() {
        return MAPPER.createObjectNode().put("name", "Test Blade").put("slot", "Primary").put("damageType", "phys").put("trait", "Finesse")
                .put("range", "Melee").put("damage", "d8+1").put("hands", 1).put("tier", 1).put("instanceId", "weapon-2");
    }

    @Test
    void generatedWeaponModifiersCountOnlyWhileItIsTheOnlyActiveWeaponAsInTheBrowser() {
        for (boolean generated : List.of(true, false)) {
            ObjectNode sheet = generated ? sheet(generatedWeapon(), true) : sheet(otherWeapon(), false);
            double expectedEvasion = generated ? 1 : 0;
            String name = generated ? "the generated weapon is active" : "another weapon is active";
            assertEquals(1, CharacterSheetRules.proficiencyTotal(sheet, 0, Set.of()), name);
            // The v2 fold's Evasion contribution, and the browser's Evasion total (the display-only buff adds nothing).
            assertEquals(expectedEvasion, CharacterSheetRules.v2StatContribution(sheet, 0, Set.of(), List.of("evasion")), name);
            assertEquals(expectedEvasion, CharacterSheetRules.browserRules(sheet, 0, Set.of()).evasion(), name);
        }
    }

    @Test
    void criticalProficiencyReadsTheCriticalOnlyDamageProficiencyAndRefusesLegacyAutomation() throws IOException {
        JsonNode v1 = MAPPER.readTree("{\"criticalMelee\":{\"hope\":1,\"stress\":1,\"proficiency\":1}}");
        JsonNode v2 = TestCatalogs.entry("domain-cards", "test-critical-proficiency-card").get("automation");
        assertTrue(v2.has("rules"));
        // A v1 criticalMelee is not read; the source fails visibly.
        assertThrows(IllegalArgumentException.class,
                () -> FeatureService.criticalProficiency(SourceAutomation.of(v1), "domain-cards", "Test Critical Proficiency"));
        assertEquals(1, FeatureService.criticalProficiency(SourceAutomation.of(v2), "domain-cards", "Test Critical Proficiency"));
        assertEquals(0, FeatureService.criticalProficiency(SourceAutomation.of(MAPPER.readTree("{}")), "classes", "Plain"));
    }

    @Test
    void rollRewardRulesAreAutomaticAfterRollRulesOfOnlyRewardSteps() throws IOException {
        JsonNode reward = TestCatalogs.entry("domain-cards", "test-critical-reward-card").get("automation").get("rules").get(0);
        assertTrue(SourceAutomation.isRollRewardRule(reward));
        assertFalse(SourceAutomation.isRollRewardRule(MAPPER.readTree(reward.toString().replace("\"automatic\"", "\"optional\""))));
        // Display data (a label) does not change the classification; a presentation does.
        ObjectNode labelled = reward.deepCopy();
        labelled.put("label", "x");
        assertTrue(SourceAutomation.isRollRewardRule(labelled));
        labelled.putObject("presentation").put("hidden", true);
        assertFalse(SourceAutomation.isRollRewardRule(labelled));
    }
}
