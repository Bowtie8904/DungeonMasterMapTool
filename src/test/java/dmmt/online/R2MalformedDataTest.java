package dmmt.online;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.PassiveStatFold;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task R2, the P3 carried malformed-data differences of {@link PassiveStatFold}, aligned with the browser's JavaScript:
 * a numeric-string {@code qty} counts by its number ({@code i.qty > 0}), and a non-array {@code effect.features} is one
 * element ({@code flatMap} flattens only arrays). Duplicate shared automation objects cannot occur on the host (every
 * saved sheet is parsed JSON), and two trait rows with the Spellcast trait's name read the first row by name on both sides.
 */
class R2MalformedDataTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PLUS_ONE = "{\"rules\":[{\"id\":\"p\",\"trigger\":{\"type\":\"passive\"},\"steps\":[{\"type\":\"modify\",\"stat\":\"proficiency\",\"value\":1}]}]}";

    private static ObjectNode sheet(String extra) {
        try {
            return (ObjectNode) JSON.readTree("""
                    {"name":"Ari","level":2,"evasion":10,"proficiency":{"on":1},"hp":{"on":0,"slots":6},"stress":{"on":0,"slots":6},
                     "hope":{"on":2,"slots":6},"armorTrack":{"on":0,"slots":0},%s}""".formatted(extra));
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void aNumericStringQuantityCountsAsTheBrowserCountsIt() {
        for (String qty : List.of("\"2\"", "2", "\" 1 \"")) {
            ObjectNode sheet = sheet("\"traits\":[],\"inventory\":[{\"name\":\"Charm\",\"instanceId\":\"c1\",\"qty\":" + qty + ",\"automation\":" + PLUS_ONE + "}]");
            assertEquals(2, CharacterSheetRules.proficiencyTotal(sheet, 0, Set.of()), qty);
        }
        for (String qty : List.of("\"0\"", "\"x\"", "null", "0")) {
            ObjectNode sheet = sheet("\"traits\":[],\"inventory\":[{\"name\":\"Charm\",\"instanceId\":\"c1\",\"qty\":" + qty + ",\"automation\":" + PLUS_ONE + "}]");
            assertEquals(1, CharacterSheetRules.proficiencyTotal(sheet, 0, Set.of()), qty);
        }
    }

    @Test
    void aNonArrayEffectFeatureIsOneFeatureAsInJavaScript() {
        ObjectNode sheet = sheet("\"traits\":[],\"effects\":[{\"id\":\"e1\",\"name\":\"Odd\",\"features\":{\"name\":\"Lone\",\"automation\":" + PLUS_ONE + "}}]");
        assertEquals(List.of(sheet.path("effects").get(0).get("features")), PassiveStatFold.flatMapped(sheet.path("effects").get(0).get("features")));
        // The browser lists the feature but has no instance for it (sourceInstances skips a non-array list), so it is a problem row.
        List<PassiveStatFold.Contribution> problems = CharacterSheetRules.statProblems(sheet, 0, Set.of(), List.of("proficiency"));
        assertEquals(1, problems.size());
        assertEquals("Lone", problems.get(0).label());
        assertTrue(problems.get(0).problem().contains("no instance ID"), problems.get(0).problem());
        assertEquals(List.of(), PassiveStatFold.flatMapped(null));
    }

    @Test
    void duplicateSpellcastTraitNamesReadTheFirstRowByName() {
        ObjectNode sheet = sheet("\"traits\":[{\"name\":\"Knowledge\",\"mod\":3},{\"name\":\"Knowledge\",\"mod\":1,\"spellcast\":true}]");
        // traitTotal(c, name) reads the first row of that name, whichever row carries the Spellcast flag.
        assertEquals(3, CharacterSheetRules.spellcastTotal(sheet, 0, Set.of()));
        assertEquals(3, CharacterSheetRules.browserRules(sheet, 0, Set.of()).trait("Knowledge"));
    }
}
