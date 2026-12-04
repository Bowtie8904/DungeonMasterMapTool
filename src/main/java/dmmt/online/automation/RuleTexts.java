package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;

/**
 * Task TX2b/TX3a (required-texts.ts on the browser): writes a host-built rule's missing required texts
 * ({@link AutomationValidator#requiredRuleTexts}) with exactly what the app showed for them before the texts became required, as
 * literal text, so the host's generated effects (DM effects, the Earth aura grant, the Unloaded reload) validate and no reader needs a
 * default. Only the defaults of effect rules (no origin, no entry-level report title) are needed here.
 */
public final class RuleTexts {
    private RuleTexts() {
    }

    /** "<source> - <action>" without repeats, as v1 generated report titles and applied labels ({@code sourceActionLabel}). */
    public static String sourceActionLabel(String origin, String source, String action) {
        List<String> parts = new ArrayList<>();
        for (String raw : new String[]{origin, source, action}) {
            if (raw == null || Js.trim(raw).isEmpty()) continue;
            String name = Js.trim(raw);
            String previous = parts.isEmpty() ? null : parts.getLast();
            if (name.equals(previous)) continue;
            if (previous != null && (name.startsWith(previous + " (") || name.startsWith(previous + ":") || name.startsWith(previous + " - ")))
                parts.set(parts.size() - 1, name);
            else parts.add(name);
        }
        return String.join(" - ", parts);
    }

    private static String literal(String text) {
        return text.replace("{", "{{").replace("}", "}}");
    }

    /**
     * Task TX3b: the source's name in a template field, as required-texts.ts writes it: a literal, or the {@code {source}} placeholder
     * for an unnamed source (the host builds no effects with bindings).
     */
    private static String sourceText(String source) {
        return source == null || Js.trim(source).isEmpty() ? "{source}" : literal(source);
    }

    /** The pre-TX2b default of a rule's required {@code field} for a source named {@code source} (no origin). */
    static String defaultText(JsonNode rule, String field, String source) {
        if ("label".equals(field)) return source;
        String label = rule.path("label").isTextual() ? rule.path("label").asText() : source;
        return switch (field) {
            case "button" -> {
                for (JsonNode step : rule.path("steps"))
                    if ("requestRoll".equals(step.path("type").asText()) && "highest".equals(step.path("trait").asText()))
                        yield "Attack {traitValue} ({trait})";
                yield literal(label);
            }
            case "chatButton", "roll", "option" -> literal(label);
            case "name" -> literal(source);
            case "reportTitle" -> literal("claim".equals(rule.path("trigger").path("type").asText()) ? label : sourceActionLabel(null, source, label));
            case "applied" -> literal(SourceAutomation.isPassiveRollModifier(rule) ? source : sourceActionLabel(null, source, label));
            // Task TX3b: the host's former doubling label (the feature's name) and Combo Dice label.
            case "doubled" -> sourceText(source);
            case "combo" -> "Combo Strike rolls";
            default -> throw new IllegalArgumentException("Unknown required text " + field);
        };
    }

    /** Sets every missing required text of {@code rule} to its default for a source named {@code source}. */
    public static void fillRule(ObjectNode rule, String source) {
        for (String field : AutomationValidator.missingRuleTexts(rule)) {
            String text = defaultText(rule, field, source);
            if ("label".equals(field)) rule.put("label", text);
            else (rule.path("texts").isObject() ? (ObjectNode) rule.get("texts") : rule.putObject("texts")).put(field, text);
        }
    }

    /**
     * Fills the rules of an effect's own automation (named by the effect) and of its features' (named by each feature), as
     * {@code fillEffectTexts} does. Effects with bindings are not built by the host.
     */
    public static void fillEffect(ObjectNode effect) {
        fillAutomation(effect.path("automation"), effect.path("name").asText());
        for (JsonNode feature : effect.path("features"))
            if (feature.isObject()) fillAutomation(feature.path("automation"), feature.path("name").asText());
    }

    /** Fills the rules of one automation block, named by {@code source} (no origin). */
    public static void fillAutomation(JsonNode automation, String source) {
        for (JsonNode rule : automation.path("rules")) if (rule instanceof ObjectNode object) {
            fillRule(object, source);
            fillSteps(object.path("steps"), source);
        }
    }

    /**
     * Task TX3b ({@code defaultStepText} in required-texts.ts): the pre-TX3b default of a step's required text
     * ({@link AutomationValidator#requiredStepTexts}): the shared phrase it showed, the source's name for a damage rules label, the
     * pool ID for a bound pool.
     */
    static String defaultStepText(JsonNode step, String source) {
        return switch (step.path("type").asText()) {
            case "requestAmount" -> dmmt.online.TextCatalog.sharedText("blocked.notEnoughAvailable",
                    java.util.Map.of("prompt", step.path("prompt").asText()));
            // The shared phrase as a template, naming the source by sourceText (filled when shown).
            case "repostRoll" -> literal(dmmt.online.TextCatalog.sharedText("blocked.noDiceToRemove", java.util.Map.of("source", "\u0000")))
                    .replace("\u0000", sourceText(source));
            case "requestChatRoll" -> dmmt.online.TextCatalog.sharedText("blocked.notEnoughDice");
            case "summonEntities" -> literal(dmmt.online.TextCatalog.sharedText("blocked.entityLimit"));
            case "damageRules" -> sourceText(source);
            case "bindPool" -> step.path("pool").asText();
            default -> null;
        };
    }

    /** Sets the missing required texts of the steps in {@code node} (branches and loops included, nested automations not). */
    public static void fillSteps(JsonNode node, String source) {
        if (node.isArray()) {
            for (JsonNode item : node) fillSteps(item, source);
            return;
        }
        if (!(node instanceof ObjectNode step)) return;
        if (step.path("type").isTextual())
            for (String field : AutomationValidator.missingStepTexts(step)) {
                String text = defaultStepText(step, source);
                if (text != null) step.put(field, text);
            }
        for (java.util.Map.Entry<String, JsonNode> field : step.properties())
            if (!"automation".equals(field.getKey())) fillSteps(field.getValue(), source);
    }
}
