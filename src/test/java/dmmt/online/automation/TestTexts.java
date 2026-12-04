package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Map;

/**
 * Test helper (task TX2b): rules a test builds inline get the required texts ({@link AutomationValidator#requiredRuleTexts}) the app
 * showed for them before they were required ({@link RuleTexts}), named by their source, so each test checks only what it is about.
 * Nested automations (an applied effect's, its features') are named by their holder.
 */
public final class TestTexts {
    private TestTexts() {
    }

    /** A copy of {@code automation} with its missing required texts filled for a source named {@code source}. */
    public static JsonNode filled(JsonNode automation, String source) {
        if (automation == null || !automation.isObject()) return automation;
        JsonNode copy = automation.deepCopy();
        fill(copy, source);
        return copy;
    }

    /** Fills {@code automation} in place. */
    public static void fill(JsonNode automation, String source) {
        RuleTexts.fillAutomation(automation, source);
        for (JsonNode rule : automation.path("rules")) nested(rule.path("steps"), source);
    }

    private static void nested(JsonNode node, String holder) {
        if (node.isArray()) {
            for (JsonNode item : node) nested(item, holder);
            return;
        }
        if (!(node instanceof ObjectNode object)) return;
        String name = object.path("name").isTextual() ? object.path("name").asText() : holder;
        for (Map.Entry<String, JsonNode> field : object.properties()) {
            JsonNode child = field.getValue();
            if ("automation".equals(field.getKey()) && child.path("rules").isArray()) fill(child, name);
            else nested(child, name);
        }
    }
}
