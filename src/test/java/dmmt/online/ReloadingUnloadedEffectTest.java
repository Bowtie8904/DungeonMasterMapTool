package dmmt.online;

import dmmt.online.automation.RuleTexts;
import dmmt.online.text.TextCatalog;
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
 * The Unloaded effect a failed Reloading check gives (OnlineSessionServer.unloadedEffect) is a v2 effect instance whose
 * Reload action spends 1 Stress and ends it. The shared fixture {@code unloaded-effect.json} holds the effect and the batch the
 * browser's weapon-row Reload button commits ({@code reloading-unloaded.test.ts}).
 */
class ReloadingUnloadedEffectTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode fixture() throws Exception {
        return MAPPER.readTree(Files.readString(Path.of("src/test/resources/daggerheart/automation-v2/unloaded-effect.json")));
    }

    @Test
    void theHostCreatesTheSharedInstance() throws Exception {
        ObjectNode effect = DiceService.unloadedEffect("Test Reloading Weapon");
        assertTrue(effect.path("id").asText().startsWith("reload-"));
        effect.put("id", "reload-1");
        // The fixture's structure, with its shown texts (written with whatever texts produced it) those of the texts in use.
        ObjectNode expected = fixture().path("effect").deepCopy();
        Map<String, String> weapon = Map.of("weapon", "Test Reloading Weapon");
        String name = TextCatalog.sharedText("effect.unloaded.name", weapon), reload = TextCatalog.sharedText("effect.unloaded.reload");
        expected.put("key", name).put("name", name).put("text", TextCatalog.sharedText("effect.unloaded.text", weapon));
        ObjectNode rule = (ObjectNode) expected.path("automation").path("rules").get(0);
        rule.put("label", reload);
        rule.withObject("/texts").put("button", reload).put("reportTitle", RuleTexts.sourceActionLabel(null, name, reload));
        assertEquals(expected, effect);
        assertTrue(effect.path("actions").isMissingNode(), "no v1 action");
    }

    @Test
    void theBrowsersReloadBatchMarksAStressAndEndsTheEffect() throws Exception {
        JsonNode fixture = fixture();
        ObjectNode sheet = MAPPER.createObjectNode();
        sheet.putObject("stress").put("on", 0).put("slots", 6);
        sheet.putObject("hope").put("on", 2).put("slots", 6);
        sheet.putArray("activeWeapons").addObject().put("name", "Test Reloading Weapon");
        sheet.putArray("effects").add(fixture.path("effect").deepCopy());
        Map<String, ObjectNode> sheets = new LinkedHashMap<>();
        sheets.put("gunner", sheet);
        AutomationBatch.apply((ObjectNode) fixture.path("request").deepCopy(), "gunner", sheets, 0);
        assertEquals(1, sheet.path("stress").path("on").asInt());
        assertEquals(0, sheet.path("effects").size());
    }
}
