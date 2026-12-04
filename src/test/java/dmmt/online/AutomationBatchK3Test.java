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
 * Task K3: the batches the v2 runtime builds for the converted Stunning Sunlight roll trigger, pinned by the browser test
 * {@code k3-splendor.test.ts} in {@code k3-sunlight-batches.json}, apply on the host and leave the sheet as v1's host did:
 * {@code OnlineSessionServer.resolveSplendorAction} pays the chosen Hope (the damage it rolls is only reported; see
 * {@code OnlineSessionServerTest.splendorSunlightV1HostRollsBothDamageCasesAndMatchesTheK3Fixture} for that v1 path). The fixture's
 * {@code expected} is v1's result for the same amount, computed by the browser test from a restatement of that host code.
 */
class AutomationBatchK3Test {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path FIXTURE = Path.of("src/test/resources/daggerheart/automation-v2/k3-sunlight-batches.json");

    private static ObjectNode sheet(JsonNode start) {
        ObjectNode sheet = MAPPER.createObjectNode().put("name", "Hero").put("level", start.path("level").asInt());
        for (String key : new String[]{"hp", "stress", "hope", "armorTrack", "loadout", "automationState"})
            if (start.has(key)) sheet.set(key, start.path(key).deepCopy());
        return sheet;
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
    void batchesOfTheV2RuntimeLeaveTheSheetAsV1sHostDid() throws Exception {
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
