package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import dmmt.online.automation.Scope.Context;
import dmmt.online.automation.Scope.StepPlace;

import java.util.List;
import java.util.Map;

import static dmmt.online.automation.StepTree.text;
import static dmmt.online.automation.ValueType.NUMBER;

/** Checks of the steps that add text: report and startCountdown (validate/steps/report.ts). */
final class ReportSteps {
    private ReportSteps() { }

    static Map<String, StepCheck> checks() {
        return Map.of("report", ReportSteps::report, "startCountdown", ReportSteps::startCountdown);
    }

    private static JsonNode values(JsonNode step) {
        return step.has("values") ? step.get("values") : JsonNodeFactory.instance.objectNode();
    }

    /** A GM countdown the host starts; its name is formatted like a report. */
    private static ValueType startCountdown(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        v.value(step.get("start"), at + "/start", context, NUMBER);
        v.substitutions(values(step), text(step, "name"), at + "/name", at, context, List.of());
        return null;
    }

    /** {source} is the name of the rule's source unless the step gives a value of that name. */
    private static ValueType report(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        v.substitutions(values(step), text(step, "text"), at + "/text", at, context, List.of("source"));
        return null;
    }
}
