package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.online.automation.SourceAutomation;

import java.util.List;
import java.util.function.Predicate;

import static dmmt.online.AutomationBatch.*;

/**
 * Queries of a source's v2 rules: whether a rule declares a step of a given type, which decides whether a batch operation
 * of that type is allowed.
 */
final class BatchRuleSteps {
    private BatchRuleSteps() { }

    /** Whether the action rule {@code ruleId} of {@code rules} has a step of {@code type} (at any depth of its steps). */
    static boolean declaresStep(SourceAutomation.V2 rules, String ruleId, String type) {
        if (rules == null) return false;
        for (SourceAutomation.Rule rule : rules.rules("action"))
            if (rule.id().equals(ruleId) && hasStep(rule.steps(), type)) return true;
        return false;
    }

    /** Whether the rule {@code ruleId} (of any trigger) holds a step of {@code type}, nested steps included. */
    static boolean declaresAnyStep(SourceAutomation.V2 rules, String ruleId, String type) {
        if (rules == null) return false;
        for (SourceAutomation.Rule rule : rules.rules())
            if (rule.id().equals(ruleId) && hasStep(rule.steps(), type)) return true;
        return false;
    }

    /** Whether the action rule applies an effect of {@code key} whose link gives it to the holder of an item. */
    static boolean declaresLinkedItem(SourceAutomation.V2 rules, String ruleId, String key) {
        if (rules == null) return false;
        for (SourceAutomation.Rule rule : rules.rules("action"))
            if (rule.id().equals(ruleId) && appliesLinkedItem(rule.steps(), key)) return true;
        return false;
    }

    private static boolean appliesLinkedItem(JsonNode steps, String key) {
        for (JsonNode step : steps) {
            if ("applyEffect".equals(step.path("type").asText()) && key.equals(step.path("effect").path("key").asText())
                    && "itemHolder".equals(step.path("effect").path("linked").path("to").asText())) return true;
            for (String nested : List.of("then", "else", "steps"))
                if (step.path(nested).isArray() && appliesLinkedItem(step.path(nested), key)) return true;
        }
        return false;
    }

    /** The legacy usage key of a declared source ( {@code <prefix>:<name>}), or null for a kind without one. */
    static String legacyUsageKey(SourceMeta meta) {
        if (meta == null) return null;
        String prefix = switch (meta.kind()) {
            case "feature", "heritage", "effectFeature" -> "feat:";
            case "card", "spell", "borrowed" -> "card:";
            case "item" -> "item:";
            case "weapon" -> "weapon:";
            case "armor" -> "armor:";
            default -> null;
        };
        return prefix == null ? null : prefix + meta.name();
    }

    /** Whether the rule {@code ruleId} is a rule on {@code event} that holds a step of {@code type}. */
    static boolean declaresEventStep(SourceAutomation.V2 rules, String ruleId, String event, String type) {
        if (rules == null) return false;
        for (SourceAutomation.Rule rule : rules.rules("event"))
            if (rule.id().equals(ruleId) && event.equals(rule.node().path("trigger").path("event").asText()) && hasStep(rule.steps(), type))
                return true;
        return false;
    }

    /** {@link #declaresStep(dmmt.online.automation.SourceAutomation.V2, String, String)} whose step's {@code field} is {@code value}. */
    static boolean declaresStep(SourceAutomation.V2 rules, String ruleId, String type, String field, String value) {
        if (rules == null) return false;
        for (SourceAutomation.Rule rule : rules.rules("action"))
            if (rule.id().equals(ruleId) && hasStep(rule.steps(), type, step -> value.equals(step.path(field).asText(null)))) return true;
        return false;
    }

    private static boolean hasStep(JsonNode steps, String type) {
        return hasStep(steps, type, step -> true);
    }

    private static boolean hasStep(JsonNode steps, String type, Predicate<JsonNode> matches) {
        for (JsonNode step : steps) {
            if (type.equals(step.path("type").asText()) && matches.test(step)) return true;
            for (String nested : List.of("then", "else", "steps"))
                if (step.path(nested).isArray() && hasStep(step.path(nested), type, matches)) return true;
            for (JsonNode outcome : step.path("outcomes"))
                if (hasStep(outcome.path("steps"), type, matches)) return true;
        }
        return false;
    }
}
