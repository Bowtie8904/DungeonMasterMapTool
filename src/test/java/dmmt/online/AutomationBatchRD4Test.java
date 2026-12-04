package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task RD4: the batches the v2 runtime builds for the Doomsday Potion (rolls, the scars core track, an HP clear held by the healing
 * floor, Stress, the Invincible effect and the potion used up) and for Life Ward (3 Hope and the ward effect, stacking
 * replaceSourceEverywhere), pinned by the browser test {@code rd4-death.test.ts} in {@code rd4-death-batches.json}, apply on the host
 * and leave the sheets as v1 did ({@code rollDoomsday}, then {@code syncDeathState}; v1's host Life Ward branch with
 * {@code removeLifeWards}). The host's death resolution reads the applied ward as a Life Ward.
 */
class AutomationBatchRD4Test {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path FIXTURE = Path.of("src/test/resources/daggerheart/automation-v2/rd4-death-batches.json");
    private static final Map<String, String> IDS = Map.of("ACTOR", "pc-1", "ALLY", "pc-2", "FRIEND", "pc-3");

    private static JsonNode scenarios() throws Exception {
        String text = TestBatches.labeled(MAPPER.readTree(FIXTURE.toFile())).toString();
        for (var id : IDS.entrySet()) text = text.replace("\"" + id.getKey() + "\"", "\"" + id.getValue() + "\"");
        return MAPPER.readTree(text);
    }

    private static Map<String, ObjectNode> sheets(JsonNode scenario) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        scenario.path("start").fields().forEachRemaining(entry -> out.put(entry.getKey(), (ObjectNode) entry.getValue().deepCopy()));
        return out;
    }

    private static List<String> effectNames(JsonNode sheet) {
        List<String> names = new ArrayList<>();
        for (JsonNode effect : sheet.path("effects")) names.add(effect.path("name").asText());
        return names;
    }

    @Test
    void batchesLeaveTheSheetsAsV1Did() throws Exception {
        JsonNode scenarios = scenarios();
        assertEquals(4, scenarios.size());
        for (JsonNode scenario : scenarios) {
            String name = scenario.path("name").asText();
            Map<String, ObjectNode> sheets = sheets(scenario);
            AutomationBatch.apply(scenario.path("request"), "pc-1", sheets, 0);
            scenario.path("expected").fields().forEachRemaining(entry -> {
                ObjectNode sheet = sheets.get(entry.getKey());
                JsonNode expected = entry.getValue();
                String at = name + ": " + entry.getKey();
                if (expected.has("hp")) assertEquals(expected.path("hp").asInt(), sheet.path("hp").path("on").asInt(), at + " HP");
                if (expected.has("stress")) assertEquals(expected.path("stress").asInt(), sheet.path("stress").path("on").asInt(), at + " Stress");
                if (expected.has("scars")) assertEquals(expected.path("scars").asInt(), sheet.path("scars").asInt(), at + " scars");
                if (expected.has("hope")) assertEquals(expected.path("hope").asInt(), sheet.path("hope").path("on").asInt(), at + " Hope");
                // The host's death-state follow-up after the scars change crosses out the Hope slots, as v1's syncDeathState.
                if (expected.has("hopeSlots"))
                    assertEquals(expected.path("hopeSlots").asInt(), sheet.path("hope").path("slots").asInt(), at + " Hope slots");
                if (expected.has("qty")) assertEquals(expected.path("qty").asInt(), sheet.path("inventory").path(0).path("qty").asInt(), at + " potions");
                if (expected.has("effects")) {
                    List<String> names = new ArrayList<>();
                    expected.path("effects").forEach(effect -> names.add(effect.asText()));
                    assertEquals(names, effectNames(sheet), at + " effects");
                }
            });
        }
    }

    @Test
    void theAppliedWardIsALifeWardOwnedByItsCaster() throws Exception {
        for (JsonNode scenario : scenarios()) {
            if (!scenario.path("name").asText().startsWith("Life Ward")) continue;
            Map<String, ObjectNode> sheets = sheets(scenario);
            assertTrue(DeathMoves.isLifeWard(sheets.get("pc-3").path("effects").path(0)), "the friend's old ward is a ward");
            AutomationBatch.Result result = AutomationBatch.apply(scenario.path("request"), "pc-1", sheets, 0);
            JsonNode ward = sheets.get("pc-2").path("effects").path(0);
            assertTrue(DeathMoves.isLifeWard(ward));
            assertEquals("pc-1", ward.path("sourceActorId").asText());
            assertEquals("manual", ward.path("until").asText());
            assertTrue(result.changedActors().contains("pc-3"), "the swept sheet is saved with the batch");
        }
    }
}
