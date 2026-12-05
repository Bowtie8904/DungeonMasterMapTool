package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.online.automation.Scope.Context;
import dmmt.online.automation.Scope.StepPlace;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static dmmt.online.automation.CatalogValidationException.reject;
import static dmmt.online.automation.Contexts.INLINE_CONTEXT;
import static dmmt.online.automation.Contexts.inlineMisplaced;
import static dmmt.online.automation.StepTree.present;
import static dmmt.online.automation.StepTree.text;
import static dmmt.online.automation.ValueType.*;

/**
 * Checks of the steps that ask the player: choose, selectTargets, selectEntities, selectDice and requestAmount
 * (validate/steps/choices.ts).
 */
final class ChoiceSteps {
    private ChoiceSteps() { }

    static Map<String, StepCheck> checks() {
        return Map.of("choose", ChoiceSteps::choose, "selectTargets", ChoiceSteps::selectTargets,
                "selectEntities", ChoiceSteps::selectEntities, "selectDice", ChoiceSteps::selectDice,
                "requestAmount", ChoiceSteps::requestAmount);
    }

    private static ValueType requestAmount(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        boolean inline = Js.truthy(step.get("inline"));
        if (inline && inlineMisplaced(place, context.trigger()))
            throw reject(at + "/inline", "presentation", INLINE_CONTEXT);
        if (!inline && (present(step, "costSuffix") || present(step, "bonusSuffix") || present(step, "default")
                || present(step, "initialFrom")))
            throw reject(at, "presentation", "Amount preview and default settings require an inline control");
        if (present(step, "submit") && (!step.get("submit").isTextual() || Js.trim(step.get("submit").textValue()).isEmpty()))
            throw reject(at + "/submit", "value", "submit must be a nonblank label");
        v.bounds(step, at, context, null, "Require min <= max");
        return NUMBER;
    }

    private static ValueType selectDice(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        // A dice picker over the dice of a roll, binding the chosen die indexes.
        v.value(step.get("roll"), at + "/roll", context, ROLL);
        if (present(step, "where")) v.value(step.get("where"), at + "/where", context.with("die", Expressions.rollDie()), BOOLEAN);
        return new ArrayType(NUMBER, v.bounds(step, at, context, 1000.0, "Dice maximum must be at least the minimum"));
    }

    private static ValueType choose(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        JsonNode inline = step.get("inline");
        JsonNode options = step.get("options");
        boolean hasOptions = Js.truthy(options);
        if (Js.truthy(inline) && inlineMisplaced(place, context.trigger()))
            throw reject(at + "/inline", "presentation", INLINE_CONTEXT);
        if (Js.truthy(inline)) {
            boolean conditional = false;
            if (hasOptions) for (JsonNode option : options) conditional |= present(option, "condition");
            if (!hasOptions || !Js.numberEquals(step.get("min"), 1) || !Js.numberEquals(step.get("max"), 1) || conditional)
                throw reject(at + "/inline", "presentation", "An inline choice needs unconditional explicit options and exactly one selection");
        }
        if (inline != null && inline.isObject() && inline.has("default")) {
            JsonNode fallback = inline.get("default");
            if (fallback.isObject() || fallback.isArray() || fallback.isNull()) v.value(fallback, at + "/inline/default", context, STRING);
            else {
                boolean known = false;
                if (hasOptions) for (JsonNode option : options) known |= Js.deepEqual(option.path("id"), fallback) && option.has("id");
                if (!known) throw reject(at + "/inline/default", "choice", "The default must be an available option ID");
            }
        }
        double limit = hasOptions ? options(v, step, at, context) : optionsFrom(v, step, at, context);
        return new ArrayType(STRING, v.bounds(step, at, context, limit, "Require min <= max <= number of distinct options"));
    }

    /** Explicit options; returns how many there are. */
    private static double options(Checker v, JsonNode step, String at, Context context) {
        JsonNode options = step.get("options");
        Set<String> ids = new HashSet<>();
        for (int j = 0; j < options.size(); j++) {
            JsonNode option = options.get(j);
            String id = text(option, "id");
            if (ids.contains(id)) throw reject(at + "/options/" + j + "/id", "duplicate", "Duplicate choice \"" + id + "\"");
            ids.add(id);
            if (present(option, "condition")) v.value(option.get("condition"), at + "/options/" + j + "/condition", context, BOOLEAN);
            if (present(option, "detail")) {
                if (!Js.truthy(step.get("inline"))) throw reject(at + "/options/" + j + "/detail", "presentation", "Choice details require an inline control");
                v.value(option.get("detail"), at + "/options/" + j + "/detail", context, NUMBER);
            }
        }
        if (Js.truthy(step.get("optionsFrom"))) throw reject(at + "/optionsFrom", "choice", "Use either options or optionsFrom, not both");
        return options.size();
    }

    /** Data-driven options; returns the largest number of them. */
    private static double optionsFrom(Checker v, JsonNode step, String at, Context context) {
        JsonNode from = step.get("optionsFrom");
        if (!Js.truthy(from)) throw reject(at, "choice", "A choice requires options or optionsFrom");
        ValueType collection = v.value(from.get("collection"), at + "/optionsFrom/collection", context, null);
        if (!(collection instanceof ArrayType array))
            throw reject(at + "/optionsFrom/collection", "type", "Data-driven options require a bounded collection");
        Context child = context.fork();
        Scope.bind(text(from, "item"), array.element(), at + "/optionsFrom/item", child, "locals");
        v.value(from.get("id"), at + "/optionsFrom/id", child, STRING);
        v.value(from.get("label"), at + "/optionsFrom/label", child, STRING);
        if (present(from, "condition")) v.value(from.get("condition"), at + "/optionsFrom/condition", child, BOOLEAN);
        return array.maxItems();
    }

    private static ValueType selectTargets(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        double bound = v.bounds(step, at, context, null, "Target maximum must be at least the minimum");
        if (present(step, "filter")) v.value(step.get("filter"), at + "/filter", context.with("candidate", ACTOR), BOOLEAN);
        return new ArrayType(ACTOR, bound);
    }

    private static ValueType selectEntities(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        if (!context.declared().entities.containsKey(text(step, "kind")))
            throw reject(at + "/kind", "reference", "No createEntity step of this source creates \"" + text(step, "kind") + "\" entities");
        double bound = v.bounds(step, at, context, null, "Entity maximum must be at least the minimum");
        if (present(step, "filter")) v.value(step.get("filter"), at + "/filter", context.with("candidate", ENTITY), BOOLEAN);
        return new ArrayType(ENTITY, bound);
    }
}
