package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.online.automation.Scope.Context;
import dmmt.online.automation.Scope.StepPlace;

import java.util.Map;

import static dmmt.online.automation.CatalogValidationException.reject;
import static dmmt.online.automation.StepTree.list;
import static dmmt.online.automation.StepTree.present;
import static dmmt.online.automation.StepTree.text;
import static dmmt.online.automation.StepTree.type;
import static dmmt.online.automation.ValueType.*;

/** Checks of the control-flow steps: declarations, require, let, branch, forEach, call and handler (validate/steps/control.ts). */
final class ControlSteps {
    private ControlSteps() { }

    static Map<String, StepCheck> checks() {
        return Map.of("resource", ControlSteps::declaration, "bindPool", ControlSteps::declaration,
                "counter", ControlSteps::declaration, "state", ControlSteps::declaration,
                "require", ControlSteps::require, "let", ControlSteps::let, "branch", ControlSteps::branch,
                "forEach", ControlSteps::forEach, "call", ControlSteps::call, "handler", ControlSteps::handler);
    }

    private static ValueType declaration(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        String type = type(step);
        if (!place.topLevel() || context.trigger() == null)
            throw reject(at, "declaration", "Declare resources, counters and state directly in an unconditional passive rule, not a workflow or template");
        if (type.equals("bindPool") && present(step, "display")) v.value(step.get("display"), at + "/display", context, NUMBER);
        if (type.equals("resource")) resource(v, step, at, context);
        else if (type.equals("counter")) {
            v.value(step.get("max"), at + "/max", context, NUMBER);
        } else if (type.equals("state")) {
            if (present(step, "initial"))
                v.value(step.get("initial"), at + "/initial", context.with("state", new ObjectType()), ValueType.parse(step.get("valueType")));
            if (present(step, "max")) {
                if (!"number".equals(text(step, "valueType")))
                    throw reject(at + "/max", "state", "Only a number state can have a maximum");
                v.value(step.get("max"), at + "/max", context, NUMBER);
                if (step.get("max").isNumber() && step.get("max").doubleValue() < 0)
                    throw reject(at + "/max", "bounds", "The state maximum cannot be negative");
            }
        }
        return null;
    }

    private static void resource(Checker v, JsonNode step, String at, Context context) {
        v.value(step.get("initial"), at + "/initial", context.with("resources", new ObjectType()), NUMBER);
        if (present(step, "max")) v.value(step.get("max"), at + "/max", context, NUMBER);
        if (step.get("initial").isNumber() && Js.isNumber(step.get("max"))
                && step.get("initial").doubleValue() > step.get("max").doubleValue())
            throw reject(at + "/initial", "bounds", "Initial value exceeds the resource maximum");
        if (present(step.get("reset"), "to")) v.value(step.get("reset").get("to"), at + "/reset/to", context, NUMBER);
        if (present(step, "loss")) v.value(step.get("loss"), at + "/loss", context, NUMBER);
        if (present(step, "display")) v.value(step.get("display"), at + "/display", context, NUMBER);
        if (present(step, "groupMax")) {
            if (!present(step, "group")) throw reject(at + "/groupMax", "resource", "groupMax requires group");
            v.value(step.get("groupMax"), at + "/groupMax", context, NUMBER);
        }
        if (present(step, "while")) {
            // The lifecycle zeroes the shared pool, the only place a while-bound resource is stored.
            if (!present(step, "pool")) throw reject(at + "/while", "resource", "A resource with a while condition must share a pool");
            v.value(step.get("while"), at + "/while", context, BOOLEAN);
        }
        // The host empties the character pool, the only place such a resource is stored.
        if (present(step, "emptiesOffLoadout") && !present(step, "pool"))
            throw reject(at + "/emptiesOffLoadout", "resource", "A resource that empties off the loadout must share a pool");
    }

    private static ValueType require(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        v.value(step.get("when"), at + "/when", context, BOOLEAN);
        if (!step.get("unavailable").isTextual() || Js.trim(step.get("unavailable").textValue()).isEmpty())
            throw reject(at + "/unavailable", "value", "unavailable must be a nonblank message");
        return null;
    }

    private static ValueType let(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        return v.value(step.get("value"), at + "/value", context, null);
    }

    private static ValueType branch(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        v.value(step.get("condition"), at + "/condition", context, BOOLEAN);
        v.steps(list(step, "then"), at + "/then", context.fork(), false);
        v.steps(list(step, "else"), at + "/else", context.fork(), false);
        return null;
    }

    private static ValueType forEach(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        ValueType collection = v.value(step.get("collection"), at + "/collection", context, null);
        if (!(collection instanceof ArrayType array)) throw reject(at + "/collection", "type", "Iteration requires a bounded collection");
        boolean collect = present(step, "collect");
        if (collect != present(step, "as")) throw reject(at + "/" + (collect ? "as" : "collect"), "collect", "collect and as must be used together");
        Context child = context.fork();
        Scope.bind(text(step, "item"), array.element(), at + "/item", child, "locals");
        // The item's zero-based position.
        if (present(step, "index")) Scope.bind(text(step, "index"), NUMBER, at + "/index", child, "locals");
        v.steps(list(step, "steps"), at + "/steps", child, false);
        return collect ? new ArrayType(v.value(step.get("collect"), at + "/collect", child, null), step.get("maxIterations").doubleValue()) : null;
    }

    private static ValueType call(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        Checker.Located template = v.templates().get(text(step, "template"));
        if (template == null) throw reject(at + "/template", "reference", "Unknown template \"" + text(step, "template") + "\"");
        v.arguments(step.get("args"), ValueType.parameters(template.value().get("parameters")), at + "/args", context);
        v.templateContext(text(step, "template"), context.trigger(), at + "/template", context.inventory());
        JsonNode returns = template.value().get("returns");
        return returns == null ? null : ValueType.parse(returns.get("type"));
    }

    private static ValueType handler(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        String handler = text(step, "handler");
        if (!v.handlers().has(handler))
            throw reject(at + "/handler", "handler", "No registered handler \"" + handler + "\"; a catalog cannot supply executable code");
        JsonNode signature = v.handlers().get(handler);
        v.arguments(step.get("args"), ValueType.parameters(signature.get("parameters")), at + "/args", context);
        return signature.has("output") ? ValueType.parse(signature.get("output")) : null;
    }
}
