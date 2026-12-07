package dmmt.online;

import dmmt.testkit.Sheets;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The batches the browser runtime builds for a summon of "Test Summon Entities Class" ({@code summonEntities}: the Stress cost as the
 * summoning feature's run, then each circle's gain, and the fourth circle's extra dice, as the run of the feature that holds those
 * entities), pinned by the browser test {@code summoned-entities.test.ts} in {@code summoned-entities-batches.json}, apply on the host and leave
 * the sheet as each scenario's {@code expected} says for the same choices.
 */
class AutomationBatchSummonTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path FIXTURE = Path.of("src/test/resources/daggerheart/automation-v2/summoned-entities-batches.json");
    private static final String[] POOLS = {"test-summon-circle-1", "test-summon-circle-2", "test-summon-circle-3", "test-summon-circle-4", "test-summon-extra-dice"};

    private static Map<String, ObjectNode> sheets(ObjectNode sheet) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        out.put("pc-1", sheet);
        return out;
    }

    private static JsonNode scenario(int index) throws Exception {
        return MAPPER.readTree(MAPPER.readTree(FIXTURE.toFile()).get(index).toString().replace("ACTOR", "pc-1"));
    }

    @Test
    void batchesLeaveTheSheetAsExpected() throws Exception {
        int count = MAPPER.readTree(FIXTURE.toFile()).size();
        assertEquals(3, count);
        for (int i = 0; i < count; i++) {
            JsonNode scenario = scenario(i);
            String name = scenario.path("name").asText();
            ObjectNode sheet = Sheets.copy(scenario.path("start"));
            assertTrue(scenario.path("request").path("runs").size() > 1, name + ": one run per source");
            AutomationBatch.apply(scenario.path("request"), "pc-1", sheets(sheet), 0);
            for (String pool : POOLS)
                assertEquals(scenario.path("expected").path("resources").path(pool).asInt(), sheet.path("resources").path(pool).asInt(0), name + ": " + pool);
            assertEquals(scenario.path("expected").path("stressOn").asInt(), sheet.path("stress").path("on").asInt(), name + ": marked Stress");
        }
    }

    @Test
    void aCirclePartRunAsTheSummoningSourceIsRejectedWhenThatSourceCannotWriteThePool() throws Exception {
        // The fourth circle's extra dice belong to another feature's pool, which the summoning feature does not bind:
        // run as the summoning feature's part, the host refuses the whole batch and changes nothing.
        JsonNode scenario = scenario(1);
        ObjectNode request = (ObjectNode) scenario.path("request").deepCopy();
        ArrayNode runs = (ArrayNode) request.path("runs");
        ((ObjectNode) runs.get(0)).put("operations", runs.get(0).path("operations").asInt() + runs.get(1).path("operations").asInt());
        runs.remove(1);
        // The server applies a batch to copies of the sheets and stores them only when it applied, so a rejection changes nothing.
        AutomationBatch.Rejection rejection = assertThrows(AutomationBatch.Rejection.class,
                () -> AutomationBatch.apply(request, "pc-1", sheets(Sheets.copy(scenario.path("start"))), 0));
        assertTrue(rejection.getMessage().contains("does not share the pool"), rejection.getMessage());
    }

    @Test
    void aSummonBeyondTheCirclesGroupLimitIsRejected() throws Exception {
        // Level 5 holds at most 5 entities in all circles: with 4 already held, a gain of 3 entities must not apply.
        JsonNode scenario = scenario(2);
        ObjectNode sheet = Sheets.copy(scenario.path("start"));
        sheet.withObject("/resources").put("test-summon-circle-1", 4);
        assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(scenario.path("request"), "pc-1", sheets(sheet), 0));
    }
}
