package dmmt.online;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SplendorActionsTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    // Task M5: v1's Healing Hands lock effect (healingHands: true) is written by nothing any more (v2 Healing Hands marks the patient
    // with a keyed effect, AutomationBatchLinkedActorsTest), so its save guard and long-rest removal were removed.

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
