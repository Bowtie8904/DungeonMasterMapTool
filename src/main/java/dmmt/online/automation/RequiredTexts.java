package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static dmmt.online.automation.StepTree.list;
import static dmmt.online.automation.StepTree.present;
import static dmmt.online.automation.StepTree.text;
import static dmmt.online.automation.StepTree.type;
import static dmmt.online.automation.StepTree.walk;

/**
 * The player-visible texts a rule or step must set explicitly, by what the app shows of it, and the messages of a missing
 * one (identical in the browser). Mirrors web/src/automation-v2/validate/texts.ts.
 */
final class RequiredTexts {
    private RequiredTexts() { }

    private static final Set<String> ROLL_REQUEST_STEPS = Set.of("requestRoll", "requestChatRoll", "requestDamage", "repostRoll");
    private static final Set<String> APPLIED_STEPS = Set.of("rollModifier", "outgoingDamage");
    private static final List<String> DAMAGE_RULE_FIELDS =
            List.of("extraDice", "dropLowest", "maximumOnes", "proficiencyOnly", "onesAs", "onesBonus", "explode");

    /**
     * The texts a death-move declaration shows, by kind ({@code DEATH_MOVE_TEXTS} in schema.ts): a move's option title,
     * dialog description, chat result and blocked reason; Spectral Form's effect and ended line; the Cathartoid Egg's narrative;
     * Unbreakable's d6 contribution label; a bonus's dialog field (the Mask's confirm box and refusal); Blessed's refusals; Won't
     * Stay Dead's recovery texts; a Life Ward's lines.
     */
    static final Map<String, List<String>> DEATH_MOVE_TEXTS = Map.of(
            "hopeBonus", List.of(),
            "hopeSpend", List.of("field", "wrongMove", "notEnough"),
            "mask", List.of("field", "confirm", "confirmMissing", "blocked"),
            "undying", List.of("title", "confirm", "description", "result", "resultLast", "applied", "unavailable"),
            "spectral", List.of("title", "description", "result", "blocked", "effectName", "effectText", "ended"),
            "egg", List.of("title", "description", "narrative", "result", "blocked"),
            "battleHardened", List.of("title", "description", "result"),
            "lifeWard", List.of("consumed", "consumedNone", "restEnded"),
            "unbreakable", List.of("title", "description", "result", "contribution", "blocked"));

    /**
     * A companion declaration's texts ({@code COMPANION_TEXTS} in schema.ts): its attack row's feature name and text and the
     * command text a companion roll's source shows.
     */
    static final List<String> COMPANION_TEXTS = List.of("weaponFeature", "weaponText", "command");

    /** The texts a rule must set: {@code label} or a {@code texts} field name, in the order the browser reports them. */
    static List<String> requiredRuleTexts(JsonNode rule) {
        JsonNode trigger = rule.get("trigger");
        String triggerType = type(trigger);
        if ("passive".equals(triggerType) || SourceAutomation.isRollRewardRule(rule)) return List.of();
        if (SourceAutomation.isPassiveRollModifier(rule)) return List.of("applied");
        List<String> stepTypes = new ArrayList<>();
        boolean[] repeats = {false};
        boolean[] outgoing = {false, false};
        walk(list(rule, "steps"), step -> {
            stepTypes.add(type(step));
            if ("outgoingDamage".equals(type(step))) {
                if (Js.numberEquals(step.get("multiplier"), 2)) outgoing[0] = true;
                if (step.path("combo").isBoolean() && step.path("combo").asBoolean()) outgoing[1] = true;
            }
            // A Duality repeat posts the roll again, titled like a requested roll.
            if ("dualityDice".equals(type(step)) && "repeat".equals(text(step, "operation"))) repeats[0] = true;
        });
        boolean rolls = repeats[0] || stepTypes.stream().anyMatch(ROLL_REQUEST_STEPS::contains);
        boolean reports = !Js.truthy(rule.path("presentation").get("noReport"));
        List<String> out = new ArrayList<>(List.of("label"));
        switch (String.valueOf(triggerType)) {
            case "action" -> {
                if (Contexts.restRule(trigger)) out.add("button");
                else {
                    String visibility = text(trigger, "visibility");
                    if (!"chat".equals(visibility) && !Js.truthy(rule.path("presentation").get("hidden"))) out.add("button");
                    if ("chat".equals(visibility) || "both".equals(visibility) || "allyDamage".equals(text(trigger, "offer"))) out.add("chatButton");
                    if (reports) out.add("reportTitle");
                }
                if (rolls) out.add("roll");
            }
            case "roll" -> {
                if ("before".equals(text(trigger, "phase"))) {
                    out.add("name");
                    out.add("option");
                    if (stepTypes.stream().anyMatch(APPLIED_STEPS::contains)) out.add("applied");
                    // The doubling entry's and the Combo Dice's breakdown labels.
                    if (outgoing[0]) out.add("doubled");
                    if (outgoing[1]) out.add("combo");
                } else {
                    out.add("chatButton");
                    if (reports) out.add("reportTitle");
                }
                if (rolls) out.add("roll");
            }
            case "claim" -> {
                out.add("chatButton");
                out.add("reportTitle");
            }
            case "event" -> {
                String event = text(trigger, "event");
                if ("damage.before".equals(event)) {
                    out.add("name");
                    out.add("option");
                } else if (Contexts.REST_EVENTS.contains(event)) out.add("button");
                else if ("rest.reported".equals(event)) out.add("reportTitle");
            }
            case "watch" -> out.add("reportTitle");
            default -> { }
        }
        return out;
    }

    /** The required texts ({@link #requiredRuleTexts}) a rule does not set (blank counts as missing). */
    static List<String> missingRuleTexts(JsonNode rule) {
        return requiredRuleTexts(rule).stream().filter(field -> {
            JsonNode value = "label".equals(field) ? rule.get("label") : rule.path("texts").get(field);
            return value == null || !value.isTextual() || Js.trim(value.asText()).isEmpty();
        }).toList();
    }

    /** The message of a rule's missing required text. */
    static String missingTextMessage(String field) {
        return "label".equals(field) ? "This rule requires a label: every player-visible text is set explicitly"
                : "This rule requires texts." + field + ": every player-visible text is set explicitly";
    }

    /**
     * A step's player-visible texts that must be set explicitly: the {@code unavailable} reason of a non-inline
     * {@code requestAmount}, a {@code repostRoll}, a {@code requestChatRoll} with a {@code minimumCount} and a
     * {@code summonEntities}; the breakdown {@code label} of a {@code damageRules} step with damage dice rules; the {@code label}
     * of a {@code bindPool} the sheet shows ({@code display}) or names in costs ({@code actor: "source"}); a death-move
     * declaration's and a companion's {@code texts.<field>}; a companionIntercept's {@code confirm}.
     */
    static List<String> requiredStepTexts(JsonNode step) {
        return switch (String.valueOf(type(step))) {
            case "requestAmount" -> Js.truthy(step.get("inline")) ? List.of() : List.of("unavailable");
            case "repostRoll", "summonEntities" -> List.of("unavailable");
            case "requestChatRoll" -> present(step, "minimumCount") ? List.of("unavailable") : List.of();
            case "damageRules" -> DAMAGE_RULE_FIELDS.stream().anyMatch(field -> present(step, field)) ? List.of("label") : List.of();
            case "bindPool" -> present(step, "display") || "source".equals(text(step, "actor")) ? List.of("label") : List.of();
            case "deathMove" -> !present(step, "move") && step.path("kind").isTextual() && DEATH_MOVE_TEXTS.containsKey(step.path("kind").asText())
                    ? DEATH_MOVE_TEXTS.get(step.path("kind").asText()).stream().map(field -> "texts." + field).toList() : List.of();
            case "companion" -> COMPANION_TEXTS.stream().map(field -> "texts." + field).toList();
            case "companionIntercept" -> List.of("confirm");
            default -> List.of();
        };
    }

    /** A step's value of a required text field ({@link #requiredStepTexts}), read from its texts object for {@code texts.<field>}. */
    static JsonNode stepTextValue(JsonNode step, String field) {
        return field.startsWith("texts.") ? step.path("texts").get(field.substring("texts.".length())) : step.get(field);
    }

    /** The required step texts ({@link #requiredStepTexts}) a step does not set (blank counts as missing). */
    static List<String> missingStepTexts(JsonNode step) {
        return requiredStepTexts(step).stream().filter(field -> {
            JsonNode value = stepTextValue(step, field);
            return value == null || !value.isTextual() || Js.trim(value.asText()).isEmpty();
        }).toList();
    }

    /** The message of a step's missing required text. */
    static String missingStepTextMessage(String field) {
        return "This step requires " + field + ": every player-visible text is set explicitly";
    }
}
