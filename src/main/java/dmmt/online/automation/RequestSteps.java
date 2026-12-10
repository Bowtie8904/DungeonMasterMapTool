package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.online.automation.Scope.Context;
import dmmt.online.automation.Scope.StepPlace;

import java.util.List;
import java.util.Map;

import static dmmt.online.automation.CatalogValidationException.reject;
import static dmmt.online.automation.StepChecks.wholeIn;
import static dmmt.online.automation.StepTree.list;
import static dmmt.online.automation.StepTree.present;
import static dmmt.online.automation.StepTree.text;
import static dmmt.online.automation.StepTree.type;
import static dmmt.online.automation.ValueType.*;

/**
 * Checks of the steps that hand a roll to the roll owner: requestRoll, requestChatRoll and requestDamage
 * (validate/steps/requests.ts).
 */
final class RequestSteps {
    private RequestSteps() { }

    static Map<String, StepCheck> checks() {
        return Map.of("requestRoll", RequestSteps::requestRoll, "requestChatRoll", RequestSteps::requestChatRoll,
                "requestDamage", RequestSteps::requestDamage);
    }

    private static ValueType requestChatRoll(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        if ("roll".equals(type(context.trigger())) && "before".equals(text(context.trigger(), "phase")))
            throw reject(at, "context", "requestChatRoll cannot run in a before-roll rule");
        v.value(step.get("count"), at + "/count", context, NUMBER);
        if (Js.truthy(step.get("base"))) v.value(step.get("base").get("value"), at + "/base/value", context, NUMBER);
        if (present(step, "sides") && !wholeIn(step.get("sides"), 2, 1000))
            throw reject(at + "/sides", "bounds", "sides must be a whole number from 2 to 1000");
        if (present(step, "keep") && (!present(step, "sides") || !wholeIn(step.get("keep"), 1, 1000)))
            throw reject(at + "/keep", "bounds", "keep requires sides and must be a whole number from 1 to 1000");
        if (present(step, "minimumCount") && !wholeIn(step.get("minimumCount"), 0, 1000))
            throw reject(at + "/minimumCount", "bounds", "minimumCount must be a whole number from 0 to 1000");
        if (present(step, "damage") && !"magic".equals(step.get("damage").textValue()) && !"physical".equals(step.get("damage").textValue()))
            throw reject(at + "/damage", "value", "damage must be magic or physical");
        if (present(step, "bonus")) v.value(step.get("bonus"), at + "/bonus", context, NUMBER);
        if (present(step, "spent") && (!step.get("spent").isTextual() || Js.trim(step.get("spent").textValue()).isEmpty()))
            throw reject(at + "/spent", "value", "spent must be a nonblank label");
        if (present(step, "spentOne") && !present(step, "spent"))
            throw reject(at + "/spentOne", "value", "spentOne requires spent");
        boolean pool = present(step, "spent") || present(step, "damage");
        if (pool && !present(step, "sides"))
            throw reject(at + "/sides", "value", "A spent or damage roll requires sides");
        if (pool && (present(step, "keep") || present(step, "base")))
            throw reject(at + "/" + (present(step, "keep") ? "keep" : "base"), "value", "A spent or damage roll cannot keep dice or add a base");
        if (!pool && present(step, "bonus"))
            throw reject(at + "/bonus", "value", "bonus requires spent or damage");
        if (present(step, "bonus") && step.get("bonus").isNumber() && step.get("bonus").doubleValue() < 0)
            throw reject(at + "/bonus", "bounds", "bonus cannot be negative");
        // Damage every player can take: a feature's own damage roll, not a paid or host-posted one.
        for (String field : List.of("takeDamage", "direct"))
            if (present(step, field) && (!present(step, "damage") || present(step, "spent") || Js.truthy(step.get("host"))))
                throw reject(at + "/" + field, "value", field + " requires damage and neither spent nor host");
        // A host-posted roll is rolled and posted by the host with an action's commit.
        boolean host = Js.truthy(step.get("host"));
        if (host) {
            if (!"action".equals(type(context.trigger())))
                throw reject(at + "/host", "context", "A host-posted chat roll runs only in an action rule");
            for (String field : List.of("spent", "base", "keep", "minimumCount", "action"))
                if (present(step, field))
                    throw reject(at + "/" + field, "value", "A host-posted chat roll takes only a label, dice, a bonus, a damage type and a consequence");
            if (!present(step, "sides")) throw reject(at + "/sides", "value", "A host-posted chat roll requires sides");
        }
        consequence(v, step, at, context, host);
        return null;
    }

    /**
     * values fill the consequence's other placeholders when the step runs; {result} is the host's roll total (and, for a
     * host-posted roll, {fear} the GM's Fear after the commit).
     */
    private static void consequence(Checker v, JsonNode step, String at, Context context, boolean host) {
        if (present(step, "values") && step.get("values").has("result"))
            throw reject(Js.pointer(at + "/values", "result"), "value", "The consequence placeholder {result} is the roll total; it cannot be a value");
        if (host && present(step, "values") && step.get("values").has("fear"))
            throw reject(Js.pointer(at + "/values", "fear"), "value", "The consequence placeholder {fear} is the GM's Fear after the commit; it cannot be a value");
        if (present(step, "values") && !present(step, "consequence"))
            throw reject(at + "/values", "value", "values fill the placeholders of a consequence");
        if (present(step, "consequence")) {
            String own = step.get("consequence").textValue().replace("{result}", "");
            if (host) own = own.replace("{fear}", "");
            if (!present(step, "values") && own.matches("(?s).*[{}].*"))
                throw reject(at + "/consequence", "value", host
                        ? "A host-posted consequence can only contain the {result} and {fear} placeholders"
                        : "A consequence can only contain the {result} placeholder");
            if (present(step, "values")) v.substitutions(step.get("values"), own, at + "/consequence", at, context, List.of());
        }
    }

    private static ValueType requestDamage(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        if ("roll".equals(type(context.trigger())) && "before".equals(text(context.trigger(), "phase")))
            throw reject(at, "context", "requestDamage cannot run in a before-roll rule");
        if (present(step, "critical")) v.value(step.get("critical"), at + "/critical", context, BOOLEAN);
        // The weapon form rolls the damage of the weapon of the roll an after-roll rule reacts to.
        if (present(step, "weapon")) {
            if (!"roll".equals(type(context.trigger())) || !"after".equals(text(context.trigger(), "phase")))
                throw reject(at + "/weapon", "context", "The weapon of the event roll is only known in an after-roll rule");
            for (String field : List.of("dice", "damageType", "fixed", "extraDice", "spellcastCount", "spell"))
                if (present(step, field))
                    throw reject(at + "/" + field, "value", "The weapon's own damage replaces " + field + "; remove it");
            return null;
        }
        if (present(step, "halfProficiency")) throw reject(at + "/halfProficiency", "value", "halfProficiency requires weapon");
        if (!present(step, "dice")) throw reject(at + "/dice", "value", "requestDamage requires dice or weapon");
        JsonNode damageDice = step.get("dice");
        JsonNode damageCount = damageDice.get("count");
        if (Js.isNumber(damageCount) && !wholeIn(damageCount, 0, 1000))
            throw reject(at + "/dice", "bounds", "requestDamage dice must be literal whole numbers: 0-1000 dice, 2-1000 sides and a bonus within 1000");
        if (!Js.isNumber(damageCount)) v.value(damageCount, at + "/dice/count", context, NUMBER);
        if (!wholeIn(damageDice.get("sides"), 2, 1000)
                || present(damageDice, "bonus") && !wholeIn(damageDice.get("bonus"), -1000, 1000))
            throw reject(at + "/dice", "bounds", "requestDamage dice must be literal whole numbers: 0-1000 dice, 2-1000 sides and a bonus within 1000");
        return null;
    }

    private static ValueType requestRoll(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        if (context.trigger() != null && !"action".equals(type(context.trigger())))
            throw reject(at, "context", "requestRoll can only run in an action rule");
        if (step.has("trait") && step.get("trait").isObject()) v.value(step.get("trait"), at + "/trait", context, STRING);
        if (present(step, "difficulty")) v.value(step.get("difficulty"), at + "/difficulty", context, NUMBER);
        // The numbers the posted roll carries for after-roll rules (rollRecord).
        if (step.path("record").isObject())
            for (var fields = step.get("record").fields(); fields.hasNext();) {
                var field = fields.next();
                v.value(field.getValue(), Js.pointer(at + "/record", field.getKey()), context, NUMBER);
            }
        if (present(step, "weaponEffect") && !present(step, "weapon"))
            throw reject(at + "/weaponEffect", "value", "weaponEffect requires weapon");
        if (present(step, "weapon")) weaponRule(step, at, context);
        return ROLL;
    }

    /**
     * The weapon is the damage of another action rule of the same source, or (weaponEffect) of an action rule of the effect a
     * top-level applyEffect step of this rule applies; a template has no source rules.
     */
    private static void weaponRule(JsonNode step, String at, Context context) {
        if (context.rules() == null)
            throw reject(at + "/weapon", "context", "A requested roll in a template cannot name a weapon rule of its source");
        String id = text(step, "weapon");
        List<JsonNode> rules = context.rules();
        if (present(step, "weaponEffect")) {
            String key = text(step, "weaponEffect");
            JsonNode applied = null;
            for (JsonNode owner : context.rules()) {
                boolean holds = false;
                for (JsonNode sibling : list(owner, "steps")) holds |= sibling == step;
                if (!holds) continue;
                for (JsonNode sibling : list(owner, "steps"))
                    if ("applyEffect".equals(type(sibling)) && sibling.path("effect").isObject()
                            && key.equals(text(sibling.get("effect"), "key"))) applied = sibling.get("effect");
            }
            if (applied == null)
                throw reject(at + "/weaponEffect", "reference", "No top-level applyEffect step of this rule applies the effect \"" + key + "\"");
            rules = applied.path("automation").isObject() ? list(applied.get("automation"), "rules") : List.of();
        }
        JsonNode target = rules.stream().filter(rule -> id.equals(text(rule, "id"))).findFirst().orElse(null);
        if (target == null) throw reject(at + "/weapon", "reference", "Unknown rule \"" + id + "\"");
        boolean damage = false;
        for (JsonNode candidate : list(target, "steps"))
            if ("requestDamage".equals(type(candidate)) && present(candidate, "dice")
                    && Js.isNumber(candidate.get("dice").get("count"))) damage = true;
        if (!"action".equals(type(target.get("trigger"))) || !damage)
            throw reject(at + "/weapon", "reference", "Rule \"" + id + "\" must be an action rule with a top-level requestDamage of literal dice");
    }
}
