package dmmt.online;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SplendorActionsTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void healingHandsLockSurvivesManualRemovalAndExpiresOnlyOnTargetsLongRest() throws Exception {
        ObjectNode previous = (ObjectNode) JSON.readTree("""
                {"longRestRevision":2,"effects":[{"id":"hands","healingHands":true,"until":"longRest"}]}
                """);
        ObjectNode saved = previous.deepCopy();
        saved.putArray("effects");
        SplendorActions.preserveSave(saved, previous);
        assertEquals(previous.path("effects"), saved.path("effects"));
        saved.put("longRestRevision", 3);
        saved.putArray("effects");
        SplendorActions.preserveSave(saved, previous);
        assertTrue(saved.path("effects").isEmpty());
    }

    @Test
    void restoreDecrementsExactlyOneUseAndRejectsExhaustedCounters() throws Exception {
        ObjectNode sheet = (ObjectNode) JSON.readTree("{\"usage\":{\"feat:Limit\":{\"used\":2,\"per\":\"session\"}}}");
        SplendorActions.restore(sheet, "feat:Limit");
        assertEquals(1, sheet.path("usage").path("feat:Limit").path("used").asInt());
        SplendorActions.restore(sheet, "feat:Limit");
        assertThrows(IllegalArgumentException.class, () -> SplendorActions.restore(sheet, "feat:Limit"));
        assertThrows(IllegalArgumentException.class, () -> SplendorActions.restore(sheet, "feat:Absent"));
    }
}
