package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * JSON access for the validator: a node's text fields, its step lists and a walk over nested steps. Mirrors
 * {@code walkSteps} in web/src/automation-v2/step-tree.ts.
 */
final class StepTree {
    private StepTree() { }

    static String type(JsonNode node) {
        return text(node, "type");
    }

    static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value != null && value.isTextual() ? value.textValue() : null;
    }

    static boolean present(JsonNode node, String field) {
        return Js.has(node, field);
    }

    static List<JsonNode> list(JsonNode node, String field) {
        List<JsonNode> items = new ArrayList<>();
        JsonNode value = node == null ? null : node.get(field);
        if (value != null && value.isArray()) value.forEach(items::add);
        return items;
    }

    /** The step lists nested in a step: a branch's then and else, a loop body and a table's outcome steps. */
    static List<List<JsonNode>> nested(JsonNode step) {
        return switch (String.valueOf(type(step))) {
            case "branch" -> List.of(list(step, "then"), list(step, "else"));
            case "forEach" -> List.of(list(step, "steps"));
            case "table" -> list(step, "outcomes").stream().map(outcome -> list(outcome, "steps")).toList();
            default -> List.of();
        };
    }

    /** Visits every step, each before the steps nested in it. */
    static void walk(List<JsonNode> steps, Consumer<JsonNode> visit) {
        for (JsonNode step : steps) {
            visit.accept(step);
            nested(step).forEach(children -> walk(children, visit));
        }
    }
}
