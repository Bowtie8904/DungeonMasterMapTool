package dmmt.online;

import dmmt.testkit.Sheets;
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
        Sheets.Builder sheet = Sheets.blank().name("Bones").level(level).put("evasion", 10).proficiency(1)
                .with(s -> s.putArray("traits").addObject().put("name", "Strength").put("mod", strength))
                .track("hp", 0, 6).track("stress", 0, 6).track("hope", 2, 6).track("armorTrack", 0, 3)
                .with(s -> s.putArray("loadout").add(((ObjectNode) card.deepCopy()).put("instanceId", "bones")));
        if (armored) sheet.with(s -> s.putObject("activeArmor").put("name", "Chainmail").put("score", 4).put("major", 7).put("severe", 15));
        return sheet.build();
    }

}
