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

}
