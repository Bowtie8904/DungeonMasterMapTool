package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task L2c: the live Bare Bones card is v2 (an {@code unarmoredBase} declaration). The host's stat derivation
 * ({@link BrowserStatRules}) gives the same Armor Score and thresholds from it as from the archived v1 card, with and without
 * equipped armor, at every tier.
 */
class UnarmoredBaseL2cTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static JsonNode card(Path folder) throws Exception {
        for (JsonNode entry : JSON.readTree(folder.resolve("domain-cards.json").toFile()).path("entries"))
            if ("bare-bones".equals(entry.path("id").asText())) return entry;
        throw new AssertionError("bare-bones");
    }

    private static ObjectNode sheet(JsonNode card, int level, int strength, boolean armored) {
        ObjectNode sheet = JSON.createObjectNode().put("name", "Bones").put("level", level).put("evasion", 10);
        sheet.putObject("proficiency").put("on", 1);
        sheet.putArray("traits").addObject().put("name", "Strength").put("mod", strength);
        sheet.putObject("hp").put("on", 0).put("slots", 6);
        sheet.putObject("stress").put("on", 0).put("slots", 6);
        sheet.putObject("hope").put("on", 2).put("slots", 6);
        sheet.putObject("armorTrack").put("on", 0).put("slots", 3);
        sheet.putArray("loadout").add(((ObjectNode) card.deepCopy()).put("instanceId", "bones"));
        if (armored) sheet.putObject("activeArmor").put("name", "Chainmail").put("score", 4).put("major", 7).put("severe", 15);
        return sheet;
    }

    @Test
    void armorScoreAndThresholdsMatchTheV1Card() throws Exception {
        JsonNode v1 = card(V1Catalogs.directory()), v2 = card(Path.of("dmmap-daggerheart"));
        assertTrue(v2.path("automation").has("rules"), "the live Bare Bones ships as v2");
        int compared = 0;
        for (int level = 1; level <= 10; level++)
            for (int strength = -1; strength <= 3; strength++)
                for (boolean armored : new boolean[] { false, true }) {
                    BrowserStatRules one = CharacterSheetRules.browserRules(sheet(v1, level, strength, armored), 0, Set.of());
                    BrowserStatRules two = CharacterSheetRules.browserRules(sheet(v2, level, strength, armored), 0, Set.of());
                    String at = "level " + level + ", Strength " + strength + (armored ? ", armored" : "");
                    assertEquals(one.armorScore(), two.armorScore(), at);
                    assertEquals(one.majorThreshold(), two.majorThreshold(), at);
                    assertEquals(one.severeThreshold(), two.severeThreshold(), at);
                    compared++;
                }
        assertEquals(100, compared);
        // Tier 1 without armor: Armor Score 3 + Strength, thresholds 9 and 19 plus the level.
        BrowserStatRules tier1 = CharacterSheetRules.browserRules(sheet(v2, 1, 2, false), 0, Set.of());
        assertEquals(5, tier1.armorScore());
        assertEquals(10, tier1.majorThreshold());
        assertEquals(20, tier1.severeThreshold());
    }
}
