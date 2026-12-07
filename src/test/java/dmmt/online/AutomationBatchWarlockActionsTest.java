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
 * The batches the browser runtime builds for the patron dice actions of "Test Class: Patron Path" (mending and vengeance), pinned by
 * the browser test {@code warlock-patron-dice.test.ts} in {@code warlock-patron-dice-batches.json}, apply on the host and leave the sheet as
 * each scenario's {@code expected} says for the same dice: the Favor is paid from the pool (vengeance: only its declared cost) and
 * one marked HP is cleared per die that rolled 4 or more.
 */
class AutomationBatchWarlockActionsTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String FAVOR = "test-favor";
    private static final Path FIXTURE = Path.of("src/test/resources/daggerheart/automation-v2/warlock-patron-dice-batches.json");

    private static ObjectNode sheet(JsonNode start) {
        return Sheets.hero(start, "permanentHp", "hp", "stress", "hope", "armorTrack", "resources", "features", "automationState");
    }

    private static Map<String, ObjectNode> sheets(ObjectNode sheet) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        out.put("pc-1", sheet);
        return out;
    }

    @Test
    void batchesLeaveTheSheetAsExpected() throws Exception {
        JsonNode scenarios = TestBatches.labeled(MAPPER.readTree(FIXTURE.toFile()));
        assertEquals(5, scenarios.size());
        for (JsonNode raw : scenarios) {
            JsonNode scenario = MAPPER.readTree(raw.toString().replace("ACTOR", "pc-1"));
            String name = scenario.path("name").asText();
            ObjectNode sheet = sheet(scenario.path("start"));
            AutomationBatch.apply(scenario.path("request"), "pc-1", sheets(sheet), 0);
            assertEquals(scenario.path("expected").path("resources").path(FAVOR).asInt(), sheet.path("resources").path(FAVOR).asInt(), name + ": Favor");
            assertEquals(scenario.path("expected").path("hpOn").asInt(), sheet.path("hp").path("on").asInt(), name + ": marked HP");
        }
    }

    @Test
    void aSpendOfMoreFavorThanTheCharacterHoldsIsRejectedAndLeavesTheSheetUntouched() throws Exception {
        JsonNode scenario = MAPPER.readTree(TestBatches.labeled(MAPPER.readTree(FIXTURE.toFile())).get(0).toString().replace("ACTOR", "pc-1"));
        ObjectNode sheet = sheet(scenario.path("start"));
        sheet.withObject("/resources").put(FAVOR, 2);
        ObjectNode before = sheet.deepCopy();
        assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(scenario.path("request"), "pc-1", sheets(sheet), 0));
        assertEquals(before, sheet);
    }
}
