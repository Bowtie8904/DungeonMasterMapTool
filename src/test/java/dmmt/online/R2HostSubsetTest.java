package dmmt.online;

import dmmt.online.automation.TestTexts;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task R2, the P3 carried item on host evaluation-subset gaps: a browser-valid v2 source that reads Evasion, Armor Score,
 * thresholds, {@code track()}, {@code resource()}, {@code entities} or {@code event} no longer fails hard on the host. Values
 * the browser has match; a root the passive fold does not have ({@code event}) fails as the browser's unavailable reference.
 */
class R2HostSubsetTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static ObjectNode sheet(String rules) {
        try {
            ObjectNode sheet = (ObjectNode) JSON.readTree("""
                    {"name":"Ari","level":2,"evasion":11,"proficiency":{"on":1},"traits":[{"name":"Agility","mod":2}],
                     "hp":{"on":1,"slots":6},"stress":{"on":0,"slots":6},"hope":{"on":2,"slots":6},"armorTrack":{"on":0,"slots":3},
                     "activeArmor":{"name":"Leather","instanceId":"armor-1","score":3,"major":6,"severe":13,"automation":{"rules":[{"id":"evasion","trigger":{"type":"passive"},"steps":[{"type":"modify","stat":"evasion","value":1}]}]}},
                     "features":[{"name":"Pack","instanceId":"pack","automation":{"rules":%s}}],
                     "automationState":{"version":1,"sources":{"pack":{"source":{"kind":"feature","name":"Pack"},
                       "entities":[{"id":"w1","kind":"wolf","name":"Wolf","stats":{"hp":4}},{"id":"w2","kind":"wolf","name":"Wolf","stats":{"hp":2}}]}}}}"""
                    .formatted(rules));
            // Task TX2b: the feature's rules get their required texts, named by the feature.
            TestTexts.fill(sheet.path("features").get(0).path("automation"), "Pack");
            return sheet;
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static String modify(String stat, String expr) {
        return "{\"id\":\"m\",\"trigger\":{\"type\":\"passive\"},\"steps\":[{\"type\":\"modify\",\"stat\":\"" + stat + "\",\"value\":{\"expr\":\""
                + expr.replace("\"", "\\\"") + "\"}}]}";
    }

    private static final String SUMMON = "{\"id\":\"summon\",\"label\":\"Summon\",\"trigger\":{\"type\":\"action\"},\"steps\":["
            + "{\"type\":\"createEntity\",\"kind\":\"wolf\",\"name\":\"Wolf\",\"stats\":{\"hp\":4},\"as\":\"wolf\"}]}";

    @Test
    void evasionArmorScoreAndThresholdsAreTheBrowserValues() {
        // Evasion 11 + 1 (the armor's passive modify); Armor Score 3; thresholds 6 + 2 and 13 + 2 (level 2).
        ObjectNode sheet = sheet("[" + modify("proficiency", "actor.stats.evasion >= 12 ? 1 : 0") + "]");
        BrowserStatRules browser = CharacterSheetRules.browserRules(sheet, 0, Set.of());
        assertEquals(12, browser.evasion());
        assertEquals(3, browser.armorScore());
        assertEquals(8, browser.majorThreshold());
        assertEquals(15, browser.severeThreshold());
        // "+1 Proficiency while Evasion >= 12": every host Proficiency read works (it failed with `unsupported` before R2).
        assertEquals(2, CharacterSheetRules.proficiencyTotal(sheet, 0, Set.of()));
        assertEquals(3, CharacterSheetRules.traitTotal(sheet("[" + modify("trait.Agility",
                "actor.stats.armorScore + actor.stats.majorThreshold + actor.stats.severeThreshold - 25") + "]"), "Agility", 0, Set.of()));
    }

    @Test
    void handlesEntitiesAndEventEvaluateAsInTheBrowser() {
        assertEquals(1 + 2, CharacterSheetRules.proficiencyTotal(sheet("[" + SUMMON + "," + modify("proficiency", "count(entities.wolf)") + "]"),
                0, Set.of()));
        assertEquals(1 + 1, CharacterSheetRules.proficiencyTotal(sheet("[" + modify("proficiency",
                "track(\"hope\") == track(\"hope\") && track(\"hp\") != track(\"hope\") ? 1 : 0") + "]"), 0, Set.of()));
        IllegalArgumentException error = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> CharacterSheetRules.proficiencyTotal(sheet("[" + modify("proficiency", "event.roll.total") + "]"), 0, Set.of()));
        assertTrue(error.getMessage().contains("Unknown or unavailable reference \"event.roll.total\""), error.getMessage());
    }
}
