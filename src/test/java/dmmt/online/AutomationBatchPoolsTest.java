package dmmt.online;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task N1 host batch semantics: the ownerless core tracks {@code scars} and {@code permanentHp} (with the same coupled
 * Hope-slot and HP changes as the browser runtime) and a pool spend that one source makes on another source's record.
 */
class AutomationBatchPoolsTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static ObjectNode sheet() throws Exception {
        return (ObjectNode) MAPPER.readTree("""
                {"name": "Hero", "hp": {"slots": 6, "total": 12, "on": 1}, "stress": {"slots": 6, "total": 12, "on": 0},
                 "hope": {"slots": 5, "total": 6, "on": 5}, "armorTrack": {"slots": 3, "total": 12, "on": 0}, "scars": 1,
                 "features": [{"name": "Favor", "instanceId": "feat-1", "automation": {"rules": []}},
                              {"name": "Dark Aegis", "instanceId": "feat-2", "automation": {"rules": []}}],
                 "automationState": {"version": 1, "sources": {"feat-1": {"source": {"kind": "feature", "name": "Favor"}, "resources": {"favor": 2}}}}}
                """);
    }

    private static Map<String, ObjectNode> sheets(ObjectNode sheet) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        out.put("pc-1", sheet);
        return out;
    }

    private static ObjectNode request(String operation, boolean withOwner) throws Exception {
        String owner = withOwner ? ", \"feat-1\": {\"expected\": {\"source\": {\"kind\": \"feature\", \"name\": \"Favor\"}, \"resources\": {\"favor\": 2}},"
                + " \"kind\": \"feature\", \"name\": \"Favor\"}" : "";
        return (ObjectNode) MAPPER.readTree("{\"version\": 1, \"actorId\": \"pc-1\", \"source\": {\"key\": \"feat-2\", \"name\": \"Dark Aegis\"},"
                + " \"rule\": \"use\", \"sources\": {\"feat-2\": {\"expected\": null, \"kind\": \"feature\", \"name\": \"Dark Aegis\"}" + owner + "},"
                + " \"operations\": [" + operation + "]}");
    }

    private static String change(String track, String operation, int requested, int before, int after) {
        return "{\"type\": \"change\", \"resource\": {\"resource\": {\"actor\": \"pc-1\", \"track\": \"" + track + "\"}}, \"operation\": \""
                + operation + "\", \"requested\": " + requested + ", \"amount\": " + Math.abs(after - before) + ", \"before\": " + before
                + ", \"after\": " + after + "}";
    }

    @Test
    void markingScarsCrossesOutHopeSlots() throws Exception {
        ObjectNode sheet = sheet();
        AutomationBatch.apply(request(change("scars", "mark", 3, 1, 4), false), "pc-1", sheets(sheet), 0);
        assertEquals(4, sheet.path("scars").asInt());
        assertEquals(2, sheet.path("hope").path("slots").asInt());
        assertEquals(2, sheet.path("hope").path("on").asInt());
    }

    @Test
    void clearingScarsRestoresHopeSlotsWithoutHope() throws Exception {
        ObjectNode sheet = sheet();
        AutomationBatch.apply(request(change("scars", "clear", 5, 1, 0), false), "pc-1", sheets(sheet), 0);
        assertEquals(0, sheet.path("scars").asInt());
        assertEquals(6, sheet.path("hope").path("slots").asInt());
        assertEquals(5, sheet.path("hope").path("on").asInt());
    }

    @Test
    void permanentlyMarkingHpMarksHpWithinTheSlots() throws Exception {
        ObjectNode sheet = sheet();
        AutomationBatch.apply(request(change("permanentHp", "mark", 9, 0, 6), false), "pc-1", sheets(sheet), 0);
        assertEquals(6, sheet.path("permanentHp").asInt());
        assertEquals(6, sheet.path("hp").path("on").asInt());
    }

    @Test
    void scarsAndPermanentHpNeverPayACostAndPermanentHpIsNeverCleared() throws Exception {
        String spend = "{\"type\": \"spend\", \"resource\": {\"resource\": {\"actor\": \"pc-1\", \"track\": \"scars\"}}, \"amount\": 1, \"before\": 1, \"after\": 2}";
        AutomationBatch.Rejection paid = assertThrows(AutomationBatch.Rejection.class,
                () -> AutomationBatch.apply(request(spend, false), "pc-1", sheets(sheet()), 0));
        assertEquals("Scars and permanently marked HP cannot pay a cost.", paid.getMessage());
        ObjectNode sheet = sheet();
        sheet.put("permanentHp", 2);
        AutomationBatch.Rejection cleared = assertThrows(AutomationBatch.Rejection.class,
                () -> AutomationBatch.apply(request(change("permanentHp", "clear", 1, 2, 1), false), "pc-1", sheets(sheet), 0));
        assertEquals("Permanently marked HP can only be marked.", cleared.getMessage());
        assertEquals(400, cleared.status());
        assertEquals(2, sheet.path("permanentHp").asInt());
    }

    @Test
    void markingStressRaisesItsMarksAsInTheBrowserRuntime() throws Exception {
        ObjectNode sheet = sheet();
        AutomationBatch.apply(request(change("stress", "mark", 2, 0, 2), false), "pc-1", sheets(sheet), 0);
        assertEquals(2, sheet.path("stress").path("on").asInt());
    }

    @Test
    void aBindingSourceSpendsTheSharingSourcesRecord() throws Exception {
        ObjectNode sheet = sheet();
        String spend = "{\"type\": \"spend\", \"resource\": {\"resource\": {\"actor\": \"pc-1\", \"source\": \"feat-1\", \"resource\": \"favor\"}},"
                + " \"amount\": 1, \"before\": 2, \"after\": 1}";
        AutomationBatch.Result result = AutomationBatch.apply(request(spend, true), "pc-1", sheets(sheet), 0);
        assertEquals(1, sheet.path("automationState").path("sources").path("feat-1").path("resources").path("favor").asInt());
        assertTrue(sheet.path("automationState").path("sources").path("feat-2").isMissingNode());
        assertTrue(result.changedActors().contains("pc-1"));
        // Without the sharing source in the snapshot the host cannot check it for staleness, so the batch is rejected.
        assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(request(spend, false), "pc-1", sheets(sheet()), 0));
    }
}
