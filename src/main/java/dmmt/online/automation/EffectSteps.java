package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.Scope.Context;
import dmmt.online.automation.Scope.Declarations;
import dmmt.online.automation.Scope.StepPlace;
import dmmt.online.text.TextTemplates;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static dmmt.online.automation.CatalogValidationException.reject;
import static dmmt.online.automation.Contexts.LINKED_ITEM_CONTEXT;
import static dmmt.online.automation.Contexts.PARTY_GRANT_NESTED;
import static dmmt.online.automation.Contexts.REPLACE_EVERYWHERE_CONTEXT;
import static dmmt.online.automation.Scope.scopeFor;
import static dmmt.online.automation.StepTree.list;
import static dmmt.online.automation.StepTree.present;
import static dmmt.online.automation.StepTree.text;
import static dmmt.online.automation.StepTree.type;
import static dmmt.online.automation.ValueType.*;

/**
 * Checks of the steps that apply and remove effects and switch modes, and of effect definitions
 * (validate/steps/effects.ts).
 */
final class EffectSteps {
    private EffectSteps() { }

    static Map<String, StepCheck> checks() {
        return Map.of("applyEffect", EffectSteps::effectStep, "setMode", EffectSteps::effectStep,
                "removeEffect", EffectSteps::removeEffect, "clearMode", EffectSteps::clearMode);
    }

    private static ValueType effectStep(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        boolean apply = type(step).equals("applyEffect");
        if (apply && Js.truthy(step.get("target"))) {
            ValueType target = v.value(step.get("target"), at + "/target", context, null);
            if (!isAssignable(target, ACTOR) && !isAssignable(target, ENTITY))
                throw reject(at + "/target", "type", "Expected actor or entity, got " + name(target));
        }
        // The batch of the acting character's run replaces the effect on every character.
        if ("replaceSourceEverywhere".equals(step.get("effect").path("stacking").asText(null)) && (!apply
                || context.trigger() != null && !Set.of("action", "roll", "claim").contains(text(context.trigger(), "type"))))
            throw reject(at + "/effect/stacking", "context", REPLACE_EVERYWHERE_CONTEXT);
        effect(v, step.get("effect"), at + "/effect", context);
        return apply ? EFFECT : null;
    }

    private static ValueType removeEffect(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        if (Js.truthy(step.get("target"))) v.value(step.get("target"), at + "/target", context, ACTOR);
        return null;
    }

    private static ValueType clearMode(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        if (!context.declared().modes.contains(text(step, "group")))
            throw reject(at + "/group", "reference", "No setMode step of this source uses the mode group \"" + text(step, "group") + "\"");
        return null;
    }

    /** An effect definition: its lifetime, bindings, ends, token condition, automation, features and the effects it grants. */
    static void effect(Checker v, JsonNode effect, String path, Context context) {
        // Only sheet edit mode removes a permanent effect, so nothing else may end it.
        if ("permanent".equals(text(effect, "duration")) && (effect.has("ends") || effect.has("while")))
            throw reject(path + "/" + (effect.has("ends") ? "ends" : "while"), "effect",
                    "A permanent effect ends only in sheet edit mode; remove its ends and while");
        // HP an effect locks is released by the next rest, so the effect lasts until then.
        if (present(effect, "lockedHp")) {
            if (!"rest".equals(text(effect, "duration")))
                throw reject(path + "/lockedHp", "effect", "Locked HP is released by the next rest; give the effect duration \"rest\"");
            v.value(effect.get("lockedHp"), path + "/lockedHp", context, NUMBER);
        }
        Map<String, ValueType> bindings = new LinkedHashMap<>();
        JsonNode values = effect.get("bindings");
        if (values != null) for (String key : Js.keys(values))
            bindings.put(key, v.value(values.get(key), Js.pointer(path + "/bindings", key), context, null));
        ends(v, effect, bindings, path, context);
        tokenCondition(effect, path);
        Declarations declared = v.inEffect(() -> Js.truthy(effect.get("automation"))
                ? v.automation(effect.get("automation"), path + "/automation", false, bindings, null) : new Declarations());
        // Each feature the effect grants is a nested source with its own automation.
        List<JsonNode> features = list(effect, "features");
        for (int i = 0; i < features.size(); i++)
            if (Js.truthy(features.get(i).get("automation")))
                v.automation(features.get(i).get("automation"), path + "/features/" + i + "/automation", false, Map.of(), null);
        if (present(effect, "while"))
            v.value(effect.get("while"), path + "/while", new Context(scopeFor(declared, bindings, null), declared, null,
                    context.inventory(), context.stats(), context.rules()), BOOLEAN);
        if (values != null) bindingTexts(effect, bindings, path);
        if (Js.truthy(effect.get("linked"))) linked(v, effect, path, context);
        if (Js.truthy(effect.get("partyGrant"))) partyGrant(v, effect, path, context);
    }

    private static void ends(Checker v, JsonNode effect, Map<String, ValueType> bindings, String path, Context context) {
        List<JsonNode> ends = list(effect, "ends");
        for (int i = 0; i < ends.size(); i++) {
            JsonNode end = ends.get(i);
            // The option that keeps the effect is one of the effect's own before-roll rules; on the damage events of its holder
            // (damage.after, hp.marked) also one of its own damage.before rules (a mitigation option applied with the damage).
            String unless = text(end, "unlessOption");
            boolean damageEnd = "damage.after".equals(text(end, "event")) || "hp.marked".equals(text(end, "event"));
            if (unless != null && list(effect.path("automation"), "rules").stream().noneMatch(rule ->
                    ("roll".equals(type(rule.get("trigger"))) && "before".equals(text(rule.get("trigger"), "phase"))
                            || damageEnd && "event".equals(type(rule.get("trigger"))) && "damage.before".equals(text(rule.get("trigger"), "event")))
                            && unless.equals(text(rule.path("presentation"), "optionId"))))
                throw reject(path + "/ends/" + i + "/unlessOption", "reference", "The effect has no before-roll option \"" + unless + "\"");
            // The only event of the applying actor is its host damage notification (damage.after of a Severe or worse hit),
            // which carries the severity alone and no roll.
            boolean sourceEnd = "source".equals(text(end, "actor"));
            if (sourceEnd && !"damage.after".equals(text(end, "event")))
                throw reject(path + "/ends/" + i + "/event", "context", "An end on the applying actor (actor \"source\") runs only on its damage.after");
            if (sourceEnd && unless != null)
                throw reject(path + "/ends/" + i + "/unlessOption", "context", "The damage.after of the applying actor has no roll to select an option");
            if (!present(end, "when")) continue;
            ObjectNode trigger = JsonNodeFactory.instance.objectNode().put("type", "event").put("event", text(end, "event"));
            Map<String, ValueType> scope = scopeFor(new Declarations(), bindings, trigger);
            if (sourceEnd) scope.put("event", object("damage", object("severity", NUMBER)));
            Context scoped = new Context(scope, context.declared(), trigger, context.inventory(), context.stats(), context.rules());
            v.value(end.get("when"), path + "/ends/" + i + "/when", scoped, BOOLEAN);
        }
    }

    /** An effect showing a built-in token condition has that condition's name and icon. */
    private static void tokenCondition(JsonNode effect, String path) {
        JsonNode condition = effect.get("onlineCondition");
        if (condition == null) return;
        String id = text(condition, "id");
        String[] builtIn = switch (id) {
            case "hidden" -> new String[] {"Hidden", "cond_invisible"};
            case "restrained" -> new String[] {"Restrained", "cond_restrained"};
            case "vulnerable" -> new String[] {"Vulnerable", "cond_concentrating"};
            default -> null;
        };
        if (builtIn != null && !builtIn[0].equals(text(effect, "name")))
            throw reject(path + "/name", "effect", "An effect showing the \"" + id + "\" token condition must be named \"" + builtIn[0] + "\"");
        if (builtIn != null && present(condition, "iconId") && !builtIn[1].equals(text(condition, "iconId")))
            throw reject(path + "/onlineCondition/iconId", "effect", "The \"" + id + "\" token condition uses the icon \"" + builtIn[1] + "\"");
    }

    /**
     * An effect with bindings fills {name} placeholders of its text from them when it is applied; so do its name and the labels
     * and descriptions of its own automation's rules.
     */
    private static void bindingTexts(JsonNode effect, Map<String, ValueType> bindings, String path) {
        List<String[]> templates = new ArrayList<>();
        templates.add(new String[] {path + "/text", text(effect, "text")});
        templates.add(new String[] {path + "/name", text(effect, "name")});
        List<JsonNode> rules = list(effect.path("automation"), "rules");
        for (int i = 0; i < rules.size(); i++) {
            templates.add(new String[] {path + "/automation/rules/" + i + "/label", text(rules.get(i), "label")});
            templates.add(new String[] {path + "/automation/rules/" + i + "/description", text(rules.get(i), "description")});
        }
        for (String[] template : templates) {
            if (template[1] == null) continue;
            for (String name : TextTemplates.placeholders(template[1])) {
                if (!bindings.containsKey(name)) throw reject(template[0], "text", "Missing effect binding \"{" + name + "}\"");
                if (!(bindings.get(name) instanceof Scalar scalar) || !List.of("number", "string", "boolean").contains(scalar.name()))
                    throw reject(Js.pointer(path + "/bindings", name), "type", "Effect text substitutions must be scalar values");
            }
        }
    }

    /** The host gives the linked effect as it is stored (no bindings are evaluated for a recipient), and only one level. */
    private static void linked(Checker v, JsonNode effect, String path, Context context) {
        // The item an itemHolder link gives its effect through, and only there.
        boolean item = present(effect.get("linked"), "item");
        if ("itemHolder".equals(text(effect.get("linked"), "to")) != item)
            throw reject(path + "/linked/" + (item ? "item" : "to"), "context", LINKED_ITEM_CONTEXT);
        JsonNode linked = effect.get("linked").get("effect");
        if (present(linked, "linked"))
            throw reject(path + "/linked/effect/linked", "context", "A linked effect cannot grant another");
        if (present(linked, "partyGrant"))
            throw reject(path + "/linked/effect/partyGrant", "context", "A linked effect cannot grant another");
        if (present(linked, "bindings"))
            throw reject(path + "/linked/effect/bindings", "context", "The host gives a linked effect without evaluating bindings");
        if (present(linked, "lockedHp") && linked.get("lockedHp").isObject())
            throw reject(path + "/linked/effect/lockedHp", "context", "The host gives a linked effect without evaluating an expression");
        effect(v, linked, path + "/linked/effect", context);
    }

    /** The host gives a party grant's effect as it is stored (no bindings or expressions), one level only. */
    private static void partyGrant(Checker v, JsonNode effect, String path, Context context) {
        JsonNode granted = effect.get("partyGrant").get("effect");
        for (String field : List.of("linked", "partyGrant"))
            if (Js.truthy(granted.get(field)))
                throw reject(path + "/partyGrant/effect/" + field, "context", PARTY_GRANT_NESTED);
        if (present(granted, "bindings"))
            throw reject(path + "/partyGrant/effect/bindings", "context", "The host gives a granted effect without evaluating bindings");
        if (present(granted, "lockedHp") && granted.get("lockedHp").isObject())
            throw reject(path + "/partyGrant/effect/lockedHp", "context", "The host gives a granted effect without evaluating an expression");
        effect(v, granted, path + "/partyGrant/effect", context);
    }
}
