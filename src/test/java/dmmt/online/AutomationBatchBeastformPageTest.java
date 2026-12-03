package dmmt.online;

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
 * The Beastform page of a v2 transformed Druid (user report after G3x): the batch a form feature's action button builds, pinned by
 * the browser test {@code beastform-page.test.ts} in {@code beastform-page-batches.json}, applies on the host as its nested source
 * {@code effect:<id>/feature:<i>} with the report's complete roll source; the page's chat posts of the form weapon and a form
 * feature find those entries on the stored sheet.
 */
class AutomationBatchBeastformPageTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path FIXTURE = Path.of("src/test/resources/daggerheart/automation-v2/beastform-page-batches.json");

    private static JsonNode scenario() throws Exception {
        return MAPPER.readTree(MAPPER.readTree(FIXTURE.toFile()).toString().replace("ACTOR", "pc-1")).get(0);
    }

    private static Map<String, ObjectNode> sheets(ObjectNode sheet) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        out.put("pc-1", sheet);
        return out;
    }

    @Test
    void aFormFeaturesActionAppliesAsItsNestedSource() throws Exception {
        JsonNode scenario = scenario();
        ObjectNode sheet = (ObjectNode) scenario.path("start").deepCopy();
        String key = scenario.path("request").path("source").path("key").asText();
        assertTrue(key.matches("effect:[^/]+/feature:\\d+"), key);
        AutomationBatch.apply(scenario.path("request"), "pc-1", sheets(sheet), 0);
        assertEquals(1, sheet.path("automationState").path("sources").path(key).path("counters").path("action-question").path("used").asInt(),
                "the feature's use is recorded under its nested source");
    }

    @Test
    void aReportRollSourceWithoutItsSourceIsRejectedAsBeforeTheFix() throws Exception {
        JsonNode scenario = scenario();
        ObjectNode request = (ObjectNode) scenario.path("request").deepCopy();
        for (JsonNode report : (ArrayNode) request.path("reports")) ((ObjectNode) report.path("rollSource")).remove("source");
        AutomationBatch.Rejection rejection = assertThrows(AutomationBatch.Rejection.class,
                () -> AutomationBatch.apply(request, "pc-1", sheets((ObjectNode) scenario.path("start").deepCopy()), 0));
        assertEquals("Automation batch is missing required field \"source\".", rejection.getMessage());
    }

    @Test
    void thePagesChatPostsFindTheFormWeaponAndFeatures() throws Exception {
        JsonNode scenario = scenario();
        JsonNode sheet = scenario.path("start");
        for (JsonNode post : scenario.path("posts")) {
            ObjectNode found = ChatCards.resolve(sheet, post.path("category").asText(), post.path("item"));
            assertEquals(post.path("item").path("name").asText(), found.path("name").asText());
        }
        // Once the form is dropped, its entries are no longer on the sheet.
        ObjectNode dropped = sheet.deepCopy();
        dropped.putArray("effects");
        for (JsonNode post : scenario.path("posts"))
            assertThrows(IllegalArgumentException.class, () -> ChatCards.resolve(dropped, post.path("category").asText(), post.path("item")));
    }
}
