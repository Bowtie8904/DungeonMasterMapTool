package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dmmt.online.automation.SourceAutomation;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Host reads of the generated weapon's own modifiers and the critical-melee fields. The v2 sources come from
 * {@code generated-weapon-host.json}, the frozen v2 automation of the real catalog entries.
 */
class GeneratedWeaponHostTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    static JsonNode fixture() throws IOException {
        try (InputStream in = GeneratedWeaponHostTest.class.getResourceAsStream("/daggerheart/automation-v2/generated-weapon-host.json")) {
            return MAPPER.readTree(in);
        }
    }

    @Test
    void generatedWeaponModifiersCountOnlyWhileItIsTheOnlyActiveWeaponAsInTheBrowser() throws IOException {
        int seen = 0;
        for (JsonNode item : fixture().get("cases")) {
            JsonNode sheet = item.get("sheet");
            String name = item.get("name").asText();
            // The browser's derived Proficiency and Evasion. The host has no Evasion total, so the base Evasion plus the v2 fold's
            // Evasion contribution (the converted +1 that replaces v1's "I Am The Weapon" effect) must give the browser's value.
            assertEquals(item.get("proficiency").asInt(), CharacterSheetRules.proficiencyTotal(sheet, 0, Set.of()), name);
            assertEquals(item.get("evasion").asDouble(),
                    sheet.get("evasion").asDouble() + CharacterSheetRules.v2StatContribution(sheet, 0, Set.of(), List.of("evasion")), name);
            seen++;
        }
        assertEquals(4, seen);
    }

    @Test
    void criticalProficiencyReadsTheConvertedCriticalOnlyDamageProficiencyAndRefusesV1() throws IOException {
        JsonNode v1 = MAPPER.readTree("{\"criticalMelee\":{\"hope\":1,\"stress\":1,\"proficiency\":1}}");
        JsonNode v2 = fixture().get("pummeljoy");
        assertTrue(v2.has("rules"));
        // Task M3: v1 criticalMelee is no longer read; the source fails visibly.
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> FeatureService.criticalProficiency(SourceAutomation.of(v1), "classes", "Pummeljoy"));
        assertEquals(1, FeatureService.criticalProficiency(SourceAutomation.of(v2), "classes", "Pummeljoy"));
        assertEquals(0, FeatureService.criticalProficiency(SourceAutomation.of(MAPPER.readTree("{}")), "classes", "Plain"));
    }

    @Test
    void rollRewardRulesAreAutomaticAfterRollRulesOfOnlyRewardSteps() throws IOException {
        JsonNode reward = null;
        for (JsonNode rule : fixture().get("pummeljoy").get("rules"))
            if ("critical-melee-reward".equals(rule.path("id").asText())) reward = rule;
        assertTrue(SourceAutomation.isRollRewardRule(reward));
        assertFalse(SourceAutomation.isRollRewardRule(MAPPER.readTree(reward.toString().replace("\"automatic\"", "\"optional\""))));
        // Task TX2a: display data (a label) does not change the classification; a presentation does.
        com.fasterxml.jackson.databind.node.ObjectNode labelled = reward.deepCopy();
        labelled.put("label", "x");
        assertTrue(SourceAutomation.isRollRewardRule(labelled));
        labelled.putObject("presentation").put("hidden", true);
        assertFalse(SourceAutomation.isRollRewardRule(labelled));
    }
}
