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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task K7: host-linked actor data. The batches the v2 runtime builds for converted target actions, Close-Knit's transferHope, Aid of
 * the Spirits' distributeHope, the Splendor healing kinds and the released Summoner entries (the v2 counterparts of the v1 host tests
 * K7 pinned to the v1 catalog in {@code OnlineSessionServerTest.V1_ENGINE_TESTS}), pinned by the browser test {@code k7-host-linked-actors.test.ts} in
 * {@code k7-host-linked-batches.json}, apply on the host to the acting character's and the other characters' live sheets in one
 * batch and leave them as v1's host did ({@code OnlineSessionServer.handleFeature}, {@code resolveSplendorAction}). The fixture's
 * {@code expected} is v1's result, computed by the browser test from a restatement of that host code. A change staged from a stale
 * host-linked copy is refused (409).
 */
class AutomationBatchK7Test {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path FIXTURE = Path.of("src/test/resources/daggerheart/automation-v2/k7-host-linked-batches.json");
    private static final Map<String, String> IDS = Map.of("ACTOR", "pc-1", "ALLY", "pc-2", "OTHER", "pc-3");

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

    private static List<String> effectKeys(JsonNode sheet) {
        List<String> keys = new ArrayList<>();
        for (JsonNode effect : sheet.path("effects")) keys.add(effect.path("key").asText(effect.path("name").asText()));
        return keys;
    }

    @Test
    void batchesChangeTheOtherCharactersLiveSheetsAsV1sHostDid() throws Exception {
        JsonNode scenarios = scenarios();
        assertEquals(13, scenarios.size());
        for (JsonNode scenario : scenarios) {
            String name = scenario.path("name").asText();
            Map<String, ObjectNode> sheets = sheets(scenario);
            AutomationBatch.Result result = AutomationBatch.apply(scenario.path("request"), "pc-1", sheets, 0);
            scenario.path("expected").fields().forEachRemaining(entry -> {
                ObjectNode sheet = sheets.get(entry.getKey());
                JsonNode expected = entry.getValue();
                assertEquals(expected.path("hp").asInt(), sheet.path("hp").path("on").asInt(), name + ": " + entry.getKey() + " HP");
                assertEquals(expected.path("stress").asInt(), sheet.path("stress").path("on").asInt(), name + ": " + entry.getKey() + " Stress");
                assertEquals(expected.path("hope").asInt(), sheet.path("hope").path("on").asInt(), name + ": " + entry.getKey() + " Hope");
                List<String> keys = new ArrayList<>();
                expected.path("effects").forEach(key -> keys.add(key.asText()));
                assertEquals(keys, effectKeys(sheet), name + ": " + entry.getKey() + " effects");
                // The Summoner's circles (shared pools of the live class entry, task K7 released the subclasses).
                expected.path("resources").fields().forEachRemaining(pool -> assertEquals(pool.getValue().asInt(),
                        sheet.path("resources").path(pool.getKey()).asInt(), name + ": " + pool.getKey()));
                if (!entry.getKey().equals("pc-1") && !sheet.equals(scenario.path("start").path(entry.getKey())))
                    assertTrue(result.changedActors().contains(entry.getKey()), name + ": " + entry.getKey() + " is saved with the batch");
            });
        }
    }

    @Test
    void healingHandsMarksThePatientWithAnEffectOfTheCaster() throws Exception {
        JsonNode scenario = scenarios().get(3);
        Map<String, ObjectNode> sheets = sheets(scenario);
        AutomationBatch.apply(scenario.path("request"), "pc-1", sheets, 0);
        JsonNode lock = sheets.get("pc-2").path("effects").path(0);
        assertEquals("Healing Hands recovery", lock.path("key").asText());
        assertEquals("pc-1", lock.path("sourceActorId").asText());
        assertEquals("longRest", lock.path("until").asText());
        assertEquals("Healing Hands", lock.path("source").asText());
    }

    @Test
    void aChangeStagedFromAStaleCopyIsRefused() throws Exception {
        JsonNode scenarios = scenarios();
        // The ally gained Hope after its copy was sent (Close-Knit), or was healed (Lifespring).
        for (int index : new int[] {0, 1}) {
            JsonNode scenario = scenarios.get(index);
            Map<String, ObjectNode> sheets = sheets(scenario);
            ObjectNode ally = sheets.get("pc-2");
            if (index == 0) ally.withObject("/hp").put("on", 0);
            else ally.withObject("/hope").put("on", 5);
            // The server saves nothing of a rejected batch (its sheets are the store's copies of this request).
            AutomationBatch.Rejection rejection = assertThrows(AutomationBatch.Rejection.class,
                    () -> AutomationBatch.apply(scenario.path("request"), "pc-1", sheets, 0));
            assertEquals(409, rejection.status());
        }
    }

    /** Sparing Touch's two actions share one use per long rest (v1 devoutSparingTouchHasTwoSharedUses...): a second use is refused. */
    @Test
    void aSharedUseIsSpentOnceAndASecondUseIsRefused() throws Exception {
        JsonNode scenario = scenarios().get(4);
        assertEquals("Sparing Touch clears two of the caster's own HP", scenario.path("name").asText());
        Map<String, ObjectNode> sheets = sheets(scenario);
        AutomationBatch.apply(scenario.path("request"), "pc-1", sheets, 0);
        String key = scenario.path("request").path("source").path("key").asText();
        assertEquals(1, sheets.get("pc-1").path("automationState").path("sources").path(key).path("counters").path("source").path("used").asInt());
        AutomationBatch.Rejection rejection = assertThrows(AutomationBatch.Rejection.class,
                () -> AutomationBatch.apply(scenario.path("request"), "pc-1", sheets, 0));
        assertEquals(409, rejection.status());
    }

    @Test
    void anotherCharacterMissingFromTheBatchIsRefused() throws Exception {
        JsonNode scenario = scenarios().get(1);
        Map<String, ObjectNode> sheets = sheets(scenario);
        sheets.remove("pc-2");
        AutomationBatch.Rejection rejection = assertThrows(AutomationBatch.Rejection.class,
                () -> AutomationBatch.apply(scenario.path("request"), "pc-1", sheets, 0));
        assertEquals(403, rejection.status());
    }

    @Test
    void theLinkedCopyCarriesIdentityTracksHpFloorAndEffectsButNoDmManagedEffect() throws Exception {
        ObjectNode sheet = (ObjectNode) MAPPER.readTree("""
                {"level": 4, "hp": {"on": 3, "slots": 6}, "stress": {"on": 1, "slots": 6}, "hope": {"on": 2, "slots": 6},
                 "armorTrack": {"on": 0, "slots": 3}, "permanentHp": 1,
                 "effects": [{"id": "e1", "name": "Shield", "lockedHp": 1, "sourceKey": "card-1", "sourceActorId": "pc-1"},
                             {"id": "e2", "key": "curse", "name": "Secret Curse", "dmManaged": true, "group": "g", "lockedHp": 1},
                             {"id": "e3", "key": "forever", "name": "Forever", "until": "permanent"}]}""");
        ObjectNode copy = LinkedActors.snapshot("pc-2", "Ally", sheet);
        assertEquals(MAPPER.readTree("""
                {"id": "pc-2", "name": "Ally", "level": 4, "hp": {"on": 3, "slots": 6}, "stress": {"on": 1, "slots": 6},
                 "hope": {"on": 2, "slots": 6}, "armorTrack": {"on": 0, "slots": 3}, "permanentHp": 1,
                 "effects": [{"id": "e1", "key": "Shield", "source": "card-1", "sourceActorId": "pc-1"},
                             {"id": "e3", "key": "forever", "protected": true}], "lockedHp": 2}"""), copy);
        JsonNode message = LinkedActors.message(List.of(copy), List.of("pc-9"), false);
        assertEquals("linkedActors", message.path("type").asText());
        assertEquals("pc-9", message.path("removed").path(0).asText());
    }
}
