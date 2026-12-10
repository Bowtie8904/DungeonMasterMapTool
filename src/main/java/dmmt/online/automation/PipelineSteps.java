package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.Scope.Context;
import dmmt.online.automation.Scope.Declarations;
import dmmt.online.automation.Scope.StepPlace;

import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static dmmt.online.automation.CatalogValidationException.reject;
import static dmmt.online.automation.Contexts.*;
import static dmmt.online.automation.Scope.scopeFor;
import static dmmt.online.automation.StepChecks.needs;
import static dmmt.online.automation.StepChecks.wholeIn;
import static dmmt.online.automation.StepTree.list;
import static dmmt.online.automation.StepTree.present;
import static dmmt.online.automation.StepTree.text;
import static dmmt.online.automation.StepTree.type;
import static dmmt.online.automation.ValueType.*;
import static java.util.Map.entry;

/**
 * Checks of the declarations the roll, damage, rest and passive pipelines read, and of the declarations only the sheet and
 * the host read (companion, unarmored base, creation) (validate/steps/pipeline.ts).
 */
final class PipelineSteps {
    private PipelineSteps() { }

    /** The advantage die sizes of a helper's die. */
    private static final Set<Integer> HELP_DICE = Set.of(4, 6, 8, 10, 12, 20, 100);
    private static final Set<String> TRAITS = Set.of("Agility", "Strength", "Finesse", "Instinct", "Presence", "Knowledge");
    private static final Pattern REFUND_DICE = Pattern.compile("^([0-9]*)[dD]([0-9]+)([+-][0-9]+)?$");

    static Map<String, StepCheck> checks() {
        return Map.ofEntries(entry("restConfig", PipelineSteps::restConfig), entry("modify", PipelineSteps::modify),
                entry("grant", PipelineSteps::grant), entry("experienceCost", PipelineSteps::experienceCost),
                entry("outgoingDamage", PipelineSteps::outgoingDamage), entry("experienceRefund", PipelineSteps::experienceRefund),
                entry("rollModifier", PipelineSteps::rollModifier), entry("rollOutcome", StepChecks.NO_CHECKS),
                entry("rollTrait", PipelineSteps::rollTrait), entry("rollDifficulty", PipelineSteps::rollDifficulty),
                entry("dualityDice", PipelineSteps::dualityDice), entry("adjustDamage", PipelineSteps::adjustDamage),
                entry("damageGate", PipelineSteps::damageGate), entry("damageRules", PipelineSteps::damageRules),
                entry("weaponProfile", PipelineSteps::weaponProfile), entry("generatedWeapon", PipelineSteps::generatedWeapon),
                entry("rollReward", PipelineSteps::rollReward), entry("reloading", PipelineSteps::reloading),
                entry("weaponRestriction", PipelineSteps::weaponRestriction), entry("attach", PipelineSteps::attach),
                entry("tokenLight", PipelineSteps::tokenMarker), entry("tokenMovement", PipelineSteps::tokenMarker),
                entry("tokenAppearance", PipelineSteps::tokenMarker),
                entry("counterMax", PipelineSteps::counterMax), entry("entityPool", PipelineSteps::entityPool),
                entry("helpDie", StepChecks.NO_CHECKS), entry("helpExperiences", PipelineSteps::helpMarker),
                entry("helpEvasion", PipelineSteps::helpMarker), entry("form", PipelineSteps::form),
                entry("tagTeamBonus", PipelineSteps::tagTeamMarker), entry("tagTeamWay", PipelineSteps::tagTeamMarker),
                entry("formWaiver", PipelineSteps::formWaiver), entry("companion", PipelineSteps::companion),
                entry("companionTraining", PipelineSteps::companionTraining),
                entry("companionIntercept", PipelineSteps::companionIntercept), entry("unarmoredBase", PipelineSteps::unarmoredBase),
                entry("creation", PipelineSteps::creation), entry("ignoreWeaponBurden", PipelineSteps::creation));
    }

    /** Whether a marker or declaration stands directly in a passive rule. */
    private static boolean directlyPassive(Context context, StepPlace place) {
        return place.topLevel() && "passive".equals(type(context.trigger()));
    }

    private static boolean beforeRoll(Context context) {
        return "roll".equals(type(context.trigger())) && "before".equals(text(context.trigger(), "phase"));
    }

    private static ValueType modify(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        v.value(step.get("value"), at + "/value", context, NUMBER);
        return null;
    }

    private static ValueType grant(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        v.value(step.get("amount"), at + "/amount", context, NUMBER);
        // A permanent HP or Stress slot grant records its reversal on a permanent effect of the run.
        if (present(step, "record")) {
            if (!"permanent".equals(text(step, "lifetime")))
                throw reject(at + "/record", "context", "Only a permanent grant has a reversal record");
            if (!"hp".equals(text(step, "stat")) && !"stress".equals(text(step, "stat")))
                throw reject(at + "/stat", "value", "A recorded permanent grant adds HP or Stress slots");
            v.value(step.get("record"), at + "/record", context, EFFECT);
        }
        return null;
    }

    private static ValueType experienceCost(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        boolean misplaced = !place.topLevel() || !beforeRoll(context);
        for (int j = 0; j < place.index(); j++) misplaced |= "experienceCost".equals(type(place.siblings().get(j)));
        if (misplaced) throw reject(at, "context", "One Experience cost replacement is allowed directly in a before-roll rule");
        return null;
    }

    private static ValueType outgoingDamage(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        boolean misplaced = !place.topLevel() || !beforeRoll(context);
        for (int j = 0; j < place.index(); j++) misplaced |= "outgoingDamage".equals(type(place.siblings().get(j)));
        if (misplaced) throw reject(at, "context", "One outgoingDamage step is allowed directly in a before-roll rule");
        if (present(step, "proficiency") && !wholeIn(step.get("proficiency"), 1, 100))
            throw reject(at + "/proficiency", "bounds", "proficiency must be a whole number from 1 to 100");
        if (present(step, "damageDie") && !wholeIn(step.get("damageDie"), 2, 1000))
            throw reject(at + "/damageDie", "bounds", "damageDie must be a whole number from 2 to 1000");
        if (present(step, "multiplier") && !Js.numberEquals(step.get("multiplier"), 2))
            throw reject(at + "/multiplier", "value", "multiplier must be 2");
        for (String flag : List.of("magic", "maximizeDie", "combo", "matchingDice"))
            if (present(step, flag) && !step.get(flag).equals(BooleanNode.TRUE))
                throw reject(at + "/" + flag, "value", flag + " must be true when present");
        if (present(step, "linkedDamage")) v.value(step.get("linkedDamage"), at + "/linkedDamage", context, NUMBER);
        if (present(step, "rerollBelow")) v.value(step.get("rerollBelow"), at + "/rerollBelow", context, NUMBER);
        if (present(step, "critical") && (!step.get("critical").equals(BooleanNode.TRUE) || !present(step, "proficiency")))
            throw reject(at + "/critical", "value", "critical must be true and requires proficiency");
        boolean any = false;
        for (String field : List.of("proficiency", "damageDie", "multiplier", "magic", "maximizeDie", "combo", "matchingDice", "linkedDamage",
                "minimumProficiency", "rerollBelow")) any |= present(step, field);
        if (!any) throw reject(at, "value", "outgoingDamage requires at least one setting");
        return null;
    }

    private static ValueType experienceRefund(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        if (!directlyPassive(context, place)) throw reject(at, "context", "An Experience refund must be directly in a passive rule");
        JsonNode dice = step.get("dice");
        v.dice(dice, at + "/dice", context);
        Matcher match = REFUND_DICE.matcher(Js.trim(step.get("diceText").textValue()));
        boolean matches = match.find();
        if (!matches || !dice.get("count").isNumber() || !dice.get("sides").isNumber()
                || present(dice, "bonus") && !dice.get("bonus").isNumber()
                || (match.group(1).isEmpty() ? 1 : Double.parseDouble(match.group(1))) != dice.get("count").doubleValue()
                || Double.parseDouble(match.group(2)) != dice.get("sides").doubleValue()
                || (match.group(3) == null ? 0 : Double.parseDouble(match.group(3)))
                    != (present(dice, "bonus") ? dice.get("bonus").doubleValue() : 0))
            throw reject(at + "/diceText", "value", "Experience refund dice and label must describe the same literal pool");
        return null;
    }

    private static ValueType rollDifficulty(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        v.value(step.get("value"), at + "/value", context, NUMBER);
        return null;
    }

    private static ValueType rollTrait(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        v.value(step.get("trait"), at + "/trait", context, STRING);
        return null;
    }

    private static ValueType dualityDice(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        String operation = text(step, "operation");
        // After a roll, an extra die has the size of the posted Duality die it competes with.
        boolean afterRoll = context.trigger() != null && "roll".equals(type(context.trigger()))
                && "after".equals(text(context.trigger(), "phase"));
        needs(step, at, operation, "size", List.of("advantageDie", "disadvantageDie", "replaceDie", "helperDie").contains(operation)
                || "extraDie".equals(operation) && !afterRoll);
        // A helper's advantage die is an advantage die size, which the host pools with the roll's own: a number equal to one
        // of the sizes (JSON 6.0 is the number 6 in the browser).
        if ("helperDie".equals(operation) && !(step.path("size").isNumber() && step.path("size").doubleValue() == Math.rint(step.path("size").doubleValue())
                && HELP_DICE.contains((int) step.path("size").doubleValue())))
            throw reject(at + "/size", "value", "A helper die is a d4, d6, d8, d10, d12, d20 or d100");
        needs(step, at, operation, "value", "bonus".equals(operation));
        needs(step, at, operation, "die", List.of("replaceDie", "extraDie", "bonus", "reroll", "repeat").contains(operation));
        if ("duality".equals(text(step, "die")) && !"reroll".equals(operation) && !"repeat".equals(operation))
            throw reject(at + "/die", "value", operation + " requires the Hope or Fear die");
        if ("repeat".equals(operation) && "fear".equals(text(step, "die")))
            throw reject(at + "/die", "value", "repeat posts a new Hope die or the whole Duality roll again");
        for (String field : List.of("withAdvantage", "withDisadvantage"))
            if (present(step, field) && (!"repeat".equals(operation) || !"duality".equals(text(step, "die"))))
                throw reject(at + "/" + field, "value", field + " only applies to a repeat of the whole Duality roll");
        if (Js.truthy(step.get("withAdvantage")) && Js.truthy(step.get("withDisadvantage")))
            throw reject(at + "/withDisadvantage", "value", "A repeat cannot add both an advantage and a disadvantage die");
        if (present(step, "value")) v.value(step.get("value"), at + "/value", context, NUMBER);
        return null;
    }

    private static ValueType damageRules(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        boolean any = false;
        for (String field : List.of("extraDice", "dropLowest", "maximumOnes", "proficiencyOnly", "onesAs", "onesBonus", "explode", "typeChoice"))
            any |= present(step, field);
        if (!any) throw reject(at, "value", "damageRules requires at least one rule");
        if (present(step, "extraDice")) v.value(step.get("extraDice"), at + "/extraDice", context, NUMBER);
        if (present(step, "dropLowest")) v.value(step.get("dropLowest"), at + "/dropLowest", context, NUMBER);
        return null;
    }

    private static ValueType adjustDamage(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        String operation = text(step, "operation");
        boolean amount = present(step, "amount");
        if (DAMAGE_AMOUNT.contains(operation) != amount)
            throw reject(at + "/amount", "value", DAMAGE_AMOUNT.contains(operation)
                    ? operation + " requires amount" : operation + " does not accept amount");
        if (amount) v.value(step.get("amount"), at + "/amount", context, NUMBER);
        // An Armor Slot cost names what it charges; no other adjustment has a resource.
        boolean armorCost = "armorCost".equals(operation);
        if (armorCost != present(step, "resource"))
            throw reject(at + "/resource", "value", armorCost ? "armorCost requires resource" : operation + " does not accept resource");
        if (armorCost) {
            JsonNode resource = step.get("resource");
            v.resource(resource, at + "/resource", context);
            if (resource.has("track") && UNSPENDABLE_TRACKS.contains(text(resource, "track")))
                throw reject(at + "/resource/track", "resource", "Scars and permanently marked HP cannot pay a cost");
        }
        return null;
    }

    private static ValueType damageGate(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        String gate = text(step, "gate");
        if ("severity".equals(gate) != present(step, "severity"))
            throw reject(at + "/severity", "value", "severity".equals(gate) ? "The severity gate requires severity"
                    : gate + " does not accept severity");
        if ("minMarkedHp".equals(gate) != present(step, "amount"))
            throw reject(at + "/amount", "value", "minMarkedHp".equals(gate) ? "minMarkedHp requires amount"
                    : gate + " does not accept amount");
        return null;
    }

    private static ValueType weaponProfile(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        v.dice(step.get("damage"), at + "/damage", context);
        return null;
    }

    private static ValueType generatedWeapon(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        if (!place.topLevel()) throw reject(at, "context", "A generated weapon requires an unconditional passive rule");
        JsonNode trait = step.get("trait");
        if (trait != null && trait.isObject()) {
            String state = text(trait, "state");
            ValueType stateType = context.declared().states.get(state);
            if (stateType == null) throw reject(at + "/trait/state", "reference", "Undeclared state \"" + state + "\"");
            if (!STRING.equals(stateType) && !(stateType instanceof EnumType values && TRAITS.containsAll(values.values())))
                throw reject(at + "/trait/state", "state", "The trait state \"" + state + "\" must be a string state or an enum of trait names");
        }
        if (present(step, "steps")) v.steps(list(step, "steps"), at + "/steps", context, false);
        return null;
    }

    private static ValueType rollReward(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        if (!place.topLevel() && SourceAutomation.isInstead(step)) throw reject(at, "context", INSTEAD_REWARD_CONTEXT);
        if (!place.topLevel()) throw reject(at, "context", ROLL_REWARD_CONTEXT);
        return null;
    }

    private static ValueType weaponRestriction(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        if (present(step, "min") && present(step, "max") && step.get("min").doubleValue() > step.get("max").doubleValue())
            throw reject(at + "/max", "bounds", "Trait maximum must be at least the minimum");
        return null;
    }

    private static ValueType reloading(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        v.dice(step.get("dice"), at + "/dice", context);
        return null;
    }

    private static ValueType attach(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        if (!Js.truthy(step.get("trait")) && !Js.truthy(step.get("feature")) && !Js.truthy(step.get("automation")))
            throw reject(at, "value", "attach requires a trait, feature or automation");
        if (Js.truthy(step.get("automation"))) v.automation(step.get("automation"), at + "/automation", false, Map.of(), null);
        return null;
    }

    private static ValueType tokenMarker(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        if (!directlyPassive(context, place))
            throw reject(at, "context", "Token markers must be directly in a passive rule");
        return null;
    }

    private static ValueType counterMax(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        if (!directlyPassive(context, place)) throw reject(at, "context", COUNTER_MAX_CONTEXT);
        return null;
    }

    private static ValueType helpMarker(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        if (!directlyPassive(context, place)) throw reject(at, "context", HELP_MARKER_CONTEXT);
        return null;
    }

    private static ValueType tagTeamMarker(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        if (!directlyPassive(context, place)) throw reject(at, "context", TAG_TEAM_CONTEXT);
        return null;
    }

    private static ValueType entityPool(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        if (!directlyPassive(context, place)) throw reject(at, "context", ENTITY_POOL_CONTEXT);
        return null;
    }

    /** The companion's rules; each option's automation is its own source while the option is trained. */
    private static ValueType companion(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        if (!directlyPassive(context, place)) throw reject(at, "context", COMPANION_CONTEXT);
        Set<String> optionIds = new HashSet<>();
        List<JsonNode> options = list(step, "options");
        for (int k = 0; k < options.size(); k++) {
            JsonNode option = options.get(k);
            String optionPath = at + "/options/" + k;
            if (!optionIds.add(text(option, "id")))
                throw reject(optionPath + "/id", "duplicate", "Duplicate companion option \"" + text(option, "id") + "\"");
            if (present(option, "stat") != present(option, "value"))
                throw reject(optionPath + "/" + (present(option, "stat") ? "stat" : "value"), "value",
                        "A companion option stat and its value go together");
            if (present(option, "automation")) v.automation(option.get("automation"), optionPath + "/automation", false, Map.of(), null);
        }
        return null;
    }

    private static ValueType companionTraining(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        if (!directlyPassive(context, place)) throw reject(at, "context", COMPANION_CONTEXT);
        return null;
    }

    private static ValueType unarmoredBase(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        if (!directlyPassive(context, place) || !"domain-cards".equals(v.category()) || v.effectDepth() > 0)
            throw reject(at, "context", UNARMORED_CONTEXT);
        for (String tier : Js.keys(step.get("thresholdsByTier"))) {
            JsonNode pair = step.get("thresholdsByTier").get(tier);
            if (pair.get(0).doubleValue() > pair.get(1).doubleValue())
                throw reject(Js.pointer(at + "/thresholdsByTier", tier), "bounds", "The Major threshold cannot exceed the Severe threshold");
        }
        return null;
    }

    private static ValueType creation(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        if (!directlyPassive(context, place) || !CREATION_CATEGORIES.contains(v.category()) || v.effectDepth() > 0)
            throw reject(at, "context", CREATION_CONTEXT);
        return null;
    }

    private static ValueType companionIntercept(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        for (int k = 0; k < place.index(); k++)
            if ("companionIntercept".equals(type(place.siblings().get(k))))
                throw reject(at, "duplicate", "A rule declares at most one companionIntercept step");
        return null;
    }

    private static ValueType formWaiver(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        if (!directlyPassive(context, place)) throw reject(at, "context", FORM_CONTEXT);
        return null;
    }

    /**
     * A form declaration. Its features are nested sources (each validated as its own automation) whose {@code ends} are end
     * conditions of the composed effect.
     */
    private static ValueType form(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        if (!directlyPassive(context, place)) throw reject(at, "context", FORM_CONTEXT);
        List<JsonNode> features = list(step, "features");
        for (int i = 0; i < features.size(); i++) {
            JsonNode feature = features.get(i);
            String featurePath = at + "/features/" + i;
            if (Js.truthy(feature.get("automation"))) v.automation(feature.get("automation"), featurePath + "/automation", false, Map.of(), null);
            List<JsonNode> ends = list(feature, "ends");
            for (int j = 0; j < ends.size(); j++) {
                JsonNode end = ends.get(j);
                // The composed effect has no options of its own, and only its holder's events end it.
                if (present(end, "unlessOption"))
                    throw reject(featurePath + "/ends/" + j + "/unlessOption", "context", "A form feature end cannot keep the effect by an option");
                if (present(end, "actor") && !"holder".equals(text(end, "actor")))
                    throw reject(featurePath + "/ends/" + j + "/actor", "context", "A form feature end runs on the holder");
                if (!present(end, "when")) continue;
                ObjectNode trigger = JsonNodeFactory.instance.objectNode().put("type", "event").put("event", text(end, "event"));
                Context scoped = new Context(scopeFor(new Declarations(), Map.of(), trigger), context.declared(), trigger,
                        context.inventory(), context.stats(), context.rules());
                v.value(end.get("when"), featurePath + "/ends/" + j + "/when", scoped, BOOLEAN);
            }
        }
        return null;
    }

    private static ValueType rollModifier(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        if (present(step, "value")) v.value(step.get("value"), at + "/value", context, NUMBER);
        if (Js.truthy(step.get("dice"))) v.dice(step.get("dice"), at + "/dice", context);
        // Dice of a pool are marked on the roll the rule's options build, so only before a roll and only with dice.
        if (present(step, "diceResource") && (context.trigger() == null || !beforeRoll(context) || !Js.truthy(step.get("dice"))))
            throw reject(at + "/diceResource", "context", "diceResource marks the dice a before-roll rule adds to the roll");
        // Subtracted dice (a penalty die) are part of the roll a before-roll rule builds, never added to a roll in chat.
        if (Js.truthy(step.path("dice").get("subtract")) && (context.trigger() == null || !beforeRoll(context)))
            throw reject(at + "/dice/subtract", "context", "Only a before-roll rule subtracts dice from the roll");
        return null;
    }

    /** The restConfig fields each rule kind may declare. */
    private static ValueType restConfig(Checker v, JsonNode step, String path, Context context, StepPlace place) {
        JsonNode trigger = context.trigger();
        String triggerType = trigger == null ? null : type(trigger);
        if (!place.topLevel() || trigger == null || !"passive".equals(triggerType) && !restRule(trigger))
            throw reject(path, "context", REST_CONFIG_CONTEXT);
        List<String> allowed = "passive".equals(triggerType) ? List.of("extraMoves", "longMovesInShort")
                : "event".equals(triggerType) ? ("rest.started".equals(text(trigger, "event")) ? List.of("rest", "extraMoves", "reroll", "cast")
                        : "rest.move".equals(text(trigger, "event")) ? List.of("rest", "move", "bonus") : List.of("rest"))
                : List.of("rest", "additional", "afterRefresh", "table", "craft", "forage", "brew");
        Iterator<String> fields = step.fieldNames();
        while (fields.hasNext()) {
            String field = fields.next();
            if (!"type".equals(field) && !allowed.contains(field))
                throw reject(path + "/" + field, "context", "A " + ("passive".equals(triggerType) ? "passive rule"
                        : "event".equals(triggerType) ? text(trigger, "event") + " rule" : "downtime action") + " cannot declare restConfig " + field);
        }
        if (present(step, "bonus") && !present(step, "move")) throw reject(path + "/bonus", "value", "A rest move bonus requires the move it applies to");
        int kinds = (present(step, "table") ? 1 : 0) + (present(step, "craft") ? 1 : 0) + (present(step, "forage") ? 1 : 0)
                + (present(step, "brew") ? 1 : 0);
        if (kinds > 1) throw reject(path, "value", "A downtime move has at most one of table, craft, forage and brew");
        // Brewing is a Work on a Project move: only in a long rest.
        if (present(step, "brew") && present(step, "rest") && !"long".equals(text(step, "rest")))
            throw reject(path + "/rest", "value", "A brewing move is a long rest move");
        // The action rule of the same source the rest dialog runs (and commits) before the rest, while the choice is on.
        if (present(step, "cast") && context.rules() != null) {
            String id = text(step, "cast");
            JsonNode target = context.rules().stream().filter(candidate -> id.equals(text(candidate, "id"))).findFirst().orElse(null);
            if (target == null) throw reject(path + "/cast", "reference", "Unknown rule \"" + id + "\"");
            JsonNode targetTrigger = target.path("trigger");
            if (!"action".equals(type(targetTrigger)) || targetTrigger.has("timing") && !"action".equals(text(targetTrigger, "timing")))
                throw reject(path + "/cast", "reference", "Rule \"" + id + "\" must be an action rule with action timing");
        }
        if (present(step, "table")) {
            v.dice(step.path("table").get("dice"), path + "/table/dice", context);
            if (present(step.path("table"), "repeat")) v.dice(step.path("table").get("repeat"), path + "/table/repeat", context);
        }
        return null;
    }
}
