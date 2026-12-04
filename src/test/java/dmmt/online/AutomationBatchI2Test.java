package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Task I2: the batches the v2 runtime builds for the converted Warlock actions (Patron Dice: heal, Ire, Vengeance; Diminish My
 * Foes), pinned by the browser test {@code i2-warlock.test.ts} in {@code i2-warlock-batches.json}, apply on the host and leave the
 * sheet as v1's host did: {@code OnlineSessionServer.resolveWarlockAction} pays the Favor (Vengeance: only its declared cost) and
 * clears one marked HP per Patron Die that rolled 4 or more ({@code OnlineSessionServerTest
 * .warlockPatronActionsValidateSpendRollHealAndShareRestLimits} covers that v1 path). The fixture's {@code expected} is v1's result
 * for the same dice, computed by the browser test from a restatement of that host code.
 */
class AutomationBatchI2Test {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path FIXTURE = Path.of("src/test/resources/daggerheart/automation-v2/i2-warlock-batches.json");

    private static ObjectNode sheet(JsonNode start) {
        ObjectNode sheet = MAPPER.createObjectNode().put("name", "Hero").put("level", start.path("level").asInt());
        for (String key : new String[]{"permanentHp", "hp", "stress", "hope", "armorTrack", "resources", "features", "automationState"})
            if (start.has(key)) sheet.set(key, start.path(key).deepCopy());
        return sheet;
    }

    private static Map<String, ObjectNode> sheets(ObjectNode sheet) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        out.put("pc-1", sheet);
        return out;
    }

    @Test
    void batchesOfTheV2RuntimeLeaveTheSheetAsV1sHostDid() throws Exception {
        JsonNode scenarios = TestBatches.labeled(MAPPER.readTree(FIXTURE.toFile()));
        assertEquals(7, scenarios.size());
        for (JsonNode raw : scenarios) {
            JsonNode scenario = MAPPER.readTree(raw.toString().replace("ACTOR", "pc-1"));
            String name = scenario.path("name").asText();
            ObjectNode sheet = sheet(scenario.path("start"));
            AutomationBatch.apply(scenario.path("request"), "pc-1", sheets(sheet), 0);
            assertEquals(scenario.path("expected").path("resources").path("favor").asInt(), sheet.path("resources").path("favor").asInt(), name + ": Favor");
            assertEquals(scenario.path("expected").path("hpOn").asInt(), sheet.path("hp").path("on").asInt(), name + ": marked HP");
        }
    }

    @Test
    void aSpendOfMoreFavorThanTheCharacterHoldsIsRejectedAndLeavesTheSheetUntouched() throws Exception {
        JsonNode scenario = MAPPER.readTree(TestBatches.labeled(MAPPER.readTree(FIXTURE.toFile())).get(0).toString().replace("ACTOR", "pc-1"));
        ObjectNode sheet = sheet(scenario.path("start"));
        sheet.withObject("/resources").put("favor", 2);
        ObjectNode before = sheet.deepCopy();
        assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(scenario.path("request"), "pc-1", sheets(sheet), 0));
        assertEquals(before, sheet);
    }
}
