package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static dmmt.online.automation.CatalogValidationException.reject;
import static dmmt.online.automation.StepTree.present;

/**
 * The step check table: one {@link StepCheck} per step type of the shared JSON Schema, grouped in family classes like the
 * browser's step validators (web/src/automation-v2/validate/steps/). {@code StepChecksTest} fails for a schema step type
 * without a check here (see "Add a step type" in docs/DEVELOPMENT.md).
 */
final class StepChecks {
    private StepChecks() { }

    /** A step whose shape (the JSON Schema) and placement are all there is to check. */
    static final StepCheck NO_CHECKS = (v, step, at, context, place) -> null;

    /** Every step type with its check. */
    static final Map<String, StepCheck> CHECKS = table(List.of(ControlSteps.checks(), ResourceSteps.checks(), DiceSteps.checks(),
            RequestSteps.checks(), ChoiceSteps.checks(), EffectSteps.checks(), EntitySteps.checks(), CharacterSteps.checks(),
            ReportSteps.checks(), PipelineSteps.checks()));

    private static Map<String, StepCheck> table(List<Map<String, StepCheck>> families) {
        Map<String, StepCheck> table = new LinkedHashMap<>();
        for (Map<String, StepCheck> family : families)
            family.forEach((type, check) -> {
                if (table.putIfAbsent(type, check) != null) throw new IllegalStateException("Two checks for step type " + type);
            });
        return Collections.unmodifiableMap(table);
    }

    /** The check of a step type; an unknown type (which the JSON Schema rejects first) has none. */
    static StepCheck of(String type) {
        StepCheck check = type == null ? null : CHECKS.get(type);
        return check != null ? check : NO_CHECKS;
    }

    /** {@code Number.isInteger(value) && min <= value <= max}. */
    static boolean wholeIn(JsonNode value, double min, double max) {
        return Js.isInteger(value) && value.doubleValue() >= min && value.doubleValue() <= max;
    }

    /** An operation's field that must be present ({@code required}) or absent. */
    static void needs(JsonNode step, String at, String operation, String field, boolean required) {
        if (required && !present(step, field)) throw reject(at + "/" + field, "value", operation + " requires " + field);
        if (!required && present(step, field)) throw reject(at + "/" + field, "value", operation + " does not accept " + field);
    }
}
