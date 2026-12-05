package dmmt.online.automation;

import java.util.Map;
import dmmt.online.text.TextCatalog;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The host's defaults for missing required texts ({@link RuleTexts}) are exactly the browser's (required-texts.ts),
 * pinned by the shared fixture {@code required-text-defaults.json} that required-text-defaults.test.ts reads too.
 */
class RequiredTextDefaultsTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode fixture() throws Exception {
        try (InputStream in = RequiredTextDefaultsTest.class.getResourceAsStream("/daggerheart/automation-v2/required-text-defaults.json")) {
            return MAPPER.readTree(in);
        }
    }

    @Test
    void stepDefaultsEqualTheBrowsers() throws Exception {
        for (JsonNode item : fixture().path("steps")) {
            String source = item.path("source").asText();
            ObjectNode step = (ObjectNode) item.path("step").deepCopy();
            String expected = expected(item);
            assertEquals(expected, RuleTexts.defaultStepText(step, source), item.path("name").asText());
            ArrayNode steps = MAPPER.createArrayNode().add(step);
            RuleTexts.fillSteps(steps, source);
            assertEquals(expected, step.path(item.path("field").asText()).asText(), item.path("name").asText());
        }
    }

    /**
     * A case's expected default: a shared phrase (the fixture's {@code text}, its key and variables) filled from the texts in use,
     * else the fixture's literal {@code expected} (a name, a pool ID). A repost names its source as a template does: braces
     * escaped, an unnamed source as the {@code {source}} placeholder (the fixture's variables).
     */
    private static String expected(JsonNode item) {
        JsonNode text = item.path("text");
        if (!text.isObject()) return item.path("expected").asText();
        Map<String, Object> vars = new java.util.LinkedHashMap<>();
        text.path("vars").properties().forEach(entry -> vars.put(entry.getKey(), entry.getValue().asText()));
        return TextCatalog.sharedText(text.path("key").asText(), vars);
    }

    @Test
    void ruleDefaultsEqualTheBrowsers() throws Exception {
        for (JsonNode item : fixture().path("rules")) {
            String field = item.path("field").asText();
            ObjectNode rule = (ObjectNode) MAPPER.readTree("""
                    {"id":"option","label":"Option","trigger":{"type":"roll","phase":"before","on":"damage","activation":"optional"},
                     "steps":[{"type":"rollModifier","value":0},{"type":"outgoingDamage"}]}""");
            ObjectNode outgoing = (ObjectNode) rule.path("steps").get(1);
            if ("doubled".equals(field)) outgoing.put("multiplier", 2);
            else outgoing.put("combo", true);
            assertEquals(item.path("expected").asText(), RuleTexts.defaultText(rule, field, item.path("source").asText()),
                    item.path("name").asText());
        }
    }
}
