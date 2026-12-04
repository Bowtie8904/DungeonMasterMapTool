package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.online.automation.Scope.Context;
import dmmt.online.automation.Scope.StepPlace;

/**
 * Checks one step at JSON Pointer {@code at} beyond its JSON Schema shape and its placement ({@link Contexts#allowed}), and
 * returns the type its {@code as} binding gets (null: the step binds no value). Mirrors {@code StepValidator} in
 * web/src/automation-v2/validate/steps/index.ts.
 */
@FunctionalInterface
interface StepCheck {
    ValueType check(Checker v, JsonNode step, String at, Context context, StepPlace place);
}
