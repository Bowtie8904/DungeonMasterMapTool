package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task M2: the Unloaded effect a failed Reloading check gives (OnlineSessionServer.unloadedEffect) is a v2 effect instance whose
 * Reload action spends 1 Stress and ends it. The shared fixture {@code unloaded-effect.json} holds the effect and the batch the
 * browser's weapon-row Reload button commits ({@code reloading-unloaded.test.ts}).
 */
class ReloadingUnloadedEffectTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode fixture() throws Exception {
        return MAPPER.readTree(Files.readString(Path.of("src/test/resources/daggerheart/automation-v2/unloaded-effect.json")));
    }

    @Test
    void theHostCreatesTheSharedV2Instance() throws Exception {
        ObjectNode effect = OnlineSessionServer.unloadedEffect("Blunderbuss");
        assertTrue(effect.path("id").asText().startsWith("reload-"));
        effect.put("id", "reload-1");
        assertEquals(fixture().path("effect"), effect);
        assertTrue(effect.path("actions").isMissingNode(), "no v1 action");
    }

    @Test
    void theBrowsersReloadBatchMarksAStressAndEndsTheEffect() throws Exception {
        JsonNode fixture = fixture();
        ObjectNode sheet = MAPPER.createObjectNode();
        sheet.putObject("stress").put("on", 0).put("slots", 6);
        sheet.putObject("hope").put("on", 2).put("slots", 6);
        sheet.putArray("activeWeapons").addObject().put("name", "Blunderbuss");
        sheet.putArray("effects").add(fixture.path("effect").deepCopy());
        Map<String, ObjectNode> sheets = new LinkedHashMap<>();
        sheets.put("gunner", sheet);
        AutomationBatch.apply((ObjectNode) fixture.path("request").deepCopy(), "gunner", sheets, 0);
        assertEquals(1, sheet.path("stress").path("on").asInt());
        assertEquals(0, sheet.path("effects").size());
    }
}
