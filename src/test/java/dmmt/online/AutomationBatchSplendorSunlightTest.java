package dmmt.online;

import dmmt.testkit.Sheets;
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
 * The batches the browser runtime builds for the Stunning Sunlight roll trigger, pinned by the browser test
 * {@code k3-splendor.test.ts} in {@code stunning-sunlight-batches.json}, apply on the host and leave the sheet as each scenario's
 * {@code expected} says: the chosen Hope is paid (the damage it rolls is only reported).
 */
class AutomationBatchSplendorSunlightTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path FIXTURE = Path.of("src/test/resources/daggerheart/automation-v2/stunning-sunlight-batches.json");

    private static ObjectNode sheet(JsonNode start) {
        return Sheets.hero(start, "hp", "stress", "hope", "armorTrack", "loadout", "automationState");
    }

    private static Map<String, ObjectNode> sheets(ObjectNode sheet) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        out.put("pc-1", sheet);
        return out;
    }

    private static JsonNode scenario(int index) throws Exception {
        return MAPPER.readTree(TestBatches.labeled(MAPPER.readTree(FIXTURE.toFile())).get(index).toString().replace("ACTOR", "pc-1"));
    }

    @Test
    void batchesLeaveTheSheetAsExpected() throws Exception {
        JsonNode scenarios = TestBatches.labeled(MAPPER.readTree(FIXTURE.toFile()));
        assertEquals(2, scenarios.size());
        for (int i = 0; i < scenarios.size(); i++) {
            JsonNode scenario = scenario(i);
            String name = scenario.path("name").asText();
            ObjectNode sheet = sheet(scenario.path("start"));
            AutomationBatch.apply(scenario.path("request"), "pc-1", sheets(sheet), 0);
            assertEquals(scenario.path("expected").path("hopeOn").asInt(), sheet.path("hope").path("on").asInt(), name + ": Hope");
        }
    }

    @Test
    void aSpendOfMoreHopeThanTheCharacterHoldsIsRejectedAndLeavesTheSheetUntouched() throws Exception {
        JsonNode scenario = scenario(0);
        ObjectNode sheet = sheet(scenario.path("start"));
        sheet.withObject("/hope").put("on", 0);
        ObjectNode before = sheet.deepCopy();
        assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(scenario.path("request"), "pc-1", sheets(sheet), 0));
        assertEquals(before, sheet);
    }
}
