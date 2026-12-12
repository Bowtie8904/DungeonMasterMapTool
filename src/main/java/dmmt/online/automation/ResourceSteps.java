package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.online.automation.Scope.Context;
import dmmt.online.automation.Scope.StepPlace;

import java.util.Map;

import static dmmt.online.automation.CatalogValidationException.reject;
import static dmmt.online.automation.Contexts.CURRENT_TRACKS;
import static dmmt.online.automation.Contexts.UNSPENDABLE_TRACKS;
import static dmmt.online.automation.StepTree.present;
import static dmmt.online.automation.StepTree.text;
import static dmmt.online.automation.StepTree.type;
import static dmmt.online.automation.ValueType.*;

/**
 * Checks of the steps that change resources, counters, state and inventory (validate/steps/resources.ts).
 */
final class ResourceSteps {
    private ResourceSteps() { }

    static Map<String, StepCheck> checks() {
        return Map.of("setState", ResourceSteps::setState, "spend", ResourceSteps::spendOrChange,
                "change", ResourceSteps::spendOrChange, "changeFear", ResourceSteps::changeFear, "use", ResourceSteps::use,
                "consumeItem", ResourceSteps::consumeItem, "gainItem", StepChecks.NO_CHECKS, "refreshUses", StepChecks.NO_CHECKS, "restoreUse", StepChecks.NO_CHECKS);
    }

    private static ValueType setState(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        ValueType declared = context.declared().states.get(text(step, "state"));
        if (declared == null) throw reject(at + "/state", "reference", "Undeclared state \"" + text(step, "state") + "\"");
        // Only an optional state can be cleared; a set stores a value of the state's own type.
        if (present(step, "clear")) {
            if (!(declared instanceof OptionalType))
                throw reject(at + "/clear", "state", "Only an optional state can be cleared; \"" + text(step, "state") + "\" is not optional");
        } else v.value(step.get("value"), at + "/value", context, declared instanceof OptionalType optional ? optional.inner() : declared);
        return null;
    }

    private static ValueType changeFear(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        v.value(step.get("amount"), at + "/amount", context, NUMBER);
        return null;
    }

    private static ValueType spendOrChange(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        JsonNode resource = step.get("resource");
        v.resource(resource, at + "/resource", context);
        String operation = text(step, "operation");
        boolean change = type(step).equals("change");
        if (!change && resource.has("track") && UNSPENDABLE_TRACKS.contains(text(resource, "track")))
            throw reject(at + "/resource/track", "resource", "Scars and permanently marked HP cannot pay a cost");
        if (change && resource.has("track") && "permanentHp".equals(text(resource, "track")) && !"mark".equals(operation))
            throw reject(at + "/operation", "resource", "Permanently marked HP can only be marked");
        if (change && resource.has("track") && ("gain".equals(operation) && !CURRENT_TRACKS.contains(text(resource, "track"))
                || "mark".equals(operation) && CURRENT_TRACKS.contains(text(resource, "track"))))
            throw reject(at + "/operation", "resource", "Gain Hope; mark HP, Stress or Armor. Use clear or set explicitly for other changes");
        if (!change && present(step, "preview")) {
            if (!place.topLevel() || !"roll".equals(type(context.trigger())) || !"before".equals(text(context.trigger(), "phase")))
                throw reject(at + "/preview", "preview", "spend.preview is only honored on top-level spends of a before-roll option rule "
                        + "(it changes the roll row cost text)");
            v.value(step.get("preview"), at + "/preview", context, NUMBER);
        }
        JsonNode amount = step.get("amount");
        if (!(amount.isTextual() && amount.textValue().equals("all"))) v.value(amount, at + "/amount", context, NUMBER);
        else if (change && !"clear".equals(operation) && !"mark".equals(operation))
            throw reject(at + "/amount", "amount", "\"all\" is only defined for clear or mark");
        if (change && Js.truthy(step.get("target"))) {
            v.value(step.get("target"), at + "/target", context, ACTOR);
            if (!resource.has("track"))
                throw reject(at + "/resource", "resource", "Cross-actor changes require an explicit core track, not a source-local resource");
        }
        return change ? NUMBER : null;
    }

    private static ValueType use(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        if (!context.declared().counters.contains(text(step, "counter")))
            throw reject(at + "/counter", "reference", "Undeclared counter \"" + text(step, "counter") + "\"");
        return null;
    }

    private static ValueType consumeItem(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        v.value(step.get("amount"), at + "/amount", context, NUMBER);
        return null;
    }
}
