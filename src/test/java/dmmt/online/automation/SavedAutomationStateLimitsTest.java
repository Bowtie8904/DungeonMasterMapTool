package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.function.IntFunction;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task M1: the host's saved-state validation has the browser's bounds (web/src/daggerheart/automation-state.test.ts, "per-source
 * state map limit"): every per-source map and list holds exactly {@code MAX_STATE_ITEMS} entries and a sheet exactly
 * {@code MAX_STATE_SOURCES} sources; one more makes the whole state invalid, so it is preserved unchanged and not refreshed.
 */
class SavedAutomationStateLimitsTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static ObjectNode state(ObjectNode record) {
        ObjectNode state = JSON.createObjectNode().put("version", SavedAutomationState.VERSION);
        state.putObject("sources").set("feat-1", record);
        return state;
    }

    private static ObjectNode record() {
        ObjectNode record = JSON.createObjectNode();
        record.putObject("source").put("kind", "feature").put("name", "X");
        return record;
    }

    private static void bounded(String section, IntFunction<JsonNode> make) {
        assertTrue(SavedAutomationState.valid(state(withSection(section, make.apply(SavedAutomationState.MAX_STATE_ITEMS)))), section);
        assertFalse(SavedAutomationState.valid(state(withSection(section, make.apply(SavedAutomationState.MAX_STATE_ITEMS + 1)))), section);
    }

    private static ObjectNode withSection(String section, JsonNode value) {
        ObjectNode record = record();
        record.set(section, value);
        return record;
    }

    @Test
    void perSourceMapsAndListsHoldExactlyTheLimit() {
        bounded("resources", count -> {
            ObjectNode out = JSON.createObjectNode();
            for (int i = 0; i < count; i++) out.put("r" + i, 1);
            return out;
        });
        bounded("counters", count -> {
            ObjectNode out = JSON.createObjectNode();
            for (int i = 0; i < count; i++) out.putObject("r" + i).put("used", 1).put("per", "scene");
            return out;
        });
        bounded("state", count -> {
            ObjectNode out = JSON.createObjectNode();
            for (int i = 0; i < count; i++) out.put("r" + i, 1);
            return out;
        });
        bounded("modes", count -> {
            ObjectNode out = JSON.createObjectNode();
            for (int i = 0; i < count; i++) out.putObject("r" + i).put("mode", "a");
            return out;
        });
        bounded("entities", count -> {
            ArrayNode out = JSON.createArrayNode();
            for (int i = 0; i < count; i++)
                out.addObject().put("id", "r" + i).put("kind", "wolf").put("name", "Wolf").putObject("stats");
            return out;
        });
    }

    @Test
    void aSheetHoldsExactlyTheSourceLimit() {
        for (int count : new int[] {SavedAutomationState.MAX_STATE_SOURCES, SavedAutomationState.MAX_STATE_SOURCES + 1}) {
            ObjectNode state = JSON.createObjectNode().put("version", SavedAutomationState.VERSION);
            ObjectNode sources = state.putObject("sources");
            for (int i = 0; i < count; i++) sources.set("k" + i, record());
            assertTrue(SavedAutomationState.valid(state) == (count == SavedAutomationState.MAX_STATE_SOURCES), "sources " + count);
        }
    }
}
