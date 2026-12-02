package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dmmt.online.automation.SourceAutomation;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Task F4: host reads of the generated weapon's own modifiers and the critical-melee fields, v1 and v2. */
class GeneratedWeaponHostTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode fixture() throws IOException {
        try (InputStream in = GeneratedWeaponHostTest.class.getResourceAsStream("/daggerheart/automation-v2/generated-weapon-host.json")) {
            return MAPPER.readTree(in);
        }
    }

    @Test
    void generatedWeaponModifiersCountOnlyWhileItIsTheOnlyActiveWeaponAsInTheBrowser() throws IOException {
        int seen = 0;
        for (JsonNode item : fixture().get("cases")) {
            // The browser's derived Proficiency (generated-weapon-host.json, written by the browser fold).
            assertEquals(item.get("proficiency").asInt(), CharacterSheetRules.proficiencyTotal(item.get("sheet"), 0, Set.of()),
                    item.get("name").asText());
            seen++;
        }
        assertEquals(2, seen);
    }

    @Test
    void criticalProficiencyReadsV1CriticalMeleeAndV2CriticalOnlyDamageProficiency() throws IOException {
        JsonNode v1 = MAPPER.readTree("{\"criticalMelee\":{\"hope\":1,\"stress\":1,\"proficiency\":1}}");
        JsonNode v2 = MAPPER.readTree("{\"rules\":[{\"id\":\"critical-melee-damage\",\"trigger\":{\"type\":\"roll\",\"phase\":\"before\","
                + "\"on\":\"damage\",\"activation\":\"automatic\"},\"condition\":{\"expr\":\"lower(event.roll.weaponRange) == \\\"melee\\\"\"},"
                + "\"presentation\":{\"hidden\":true},\"steps\":[{\"type\":\"outgoingDamage\",\"proficiency\":1,\"critical\":true}]},"
                + "{\"id\":\"other\",\"trigger\":{\"type\":\"roll\",\"phase\":\"before\",\"on\":\"damage\",\"activation\":\"automatic\"},"
                + "\"presentation\":{\"hidden\":true},\"steps\":[{\"type\":\"outgoingDamage\",\"proficiency\":2}]}]}");
        assertEquals(1, OnlineSessionServer.criticalProficiency(SourceAutomation.of(v1), "classes", "Pummeljoy"));
        assertEquals(1, OnlineSessionServer.criticalProficiency(SourceAutomation.of(v2), "classes", "Pummeljoy"));
        assertEquals(0, OnlineSessionServer.criticalProficiency(SourceAutomation.of(MAPPER.readTree("{}")), "classes", "Plain"));
    }

    @Test
    void rollRewardRulesAreAutomaticAfterRollRulesOfOnlyRewardSteps() throws IOException {
        String reward = "{\"id\":\"r\",\"trigger\":{\"type\":\"roll\",\"phase\":\"after\",\"on\":\"attack\",\"activation\":\"automatic\"},"
                + "\"steps\":[{\"type\":\"rollReward\",\"hope\":1}]}";
        assertTrue(SourceAutomation.isRollRewardRule(MAPPER.readTree(reward)));
        assertFalse(SourceAutomation.isRollRewardRule(MAPPER.readTree(reward.replace("\"automatic\"", "\"optional\""))));
        assertFalse(SourceAutomation.isRollRewardRule(MAPPER.readTree(reward.replace("{\"id\":\"r\",", "{\"id\":\"r\",\"label\":\"x\","))));
    }
}
