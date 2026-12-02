package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;

/**
 * Task L1: the host's read of an automation v2 mitigation option. A v2 source's {@code damage.before} rules are its incoming-damage
 * mitigation options (see "Incoming damage and mitigation (L1)" in docs/AUTOMATION_V2_SCHEMA.md). Damage resolution stays code-owned:
 * the browser resolves the damage, and the host's incoming-damage path (the special options it settles itself) reads each selected
 * option's fields. This turns a v2 rule into exactly the v1 option shape that path reads, so one code path serves both.
 */
public final class MitigationRules {
    private MitigationRules() {}

    /**
     * The {@code damage.before} rule {@code id} of a validated v2 source in the v1 option shape: {@code id}, {@code label},
     * {@code passive} (an automatic rule), the stage gates under {@code when} ({@code armor}, {@code lastArmor}, {@code lastHp},
     * {@code markingHp}, {@code minMarkedHp}, {@code avoidsAll}, {@code severity}), {@code finalSevere}, {@code insteadOfArmor},
     * {@code cost} from its {@code spend} steps and {@code armorCost} from its {@code adjustDamage armorCost} steps, keyed by core
     * track or character pool ID. Its uses are counted in the source's saved v2 state, so the option has no v1 {@code uses}.
     *
     * @return the option, or null when the source has no such rule
     * @throws IllegalArgumentException when a cost amount is neither a whole number nor {@code event.damage.markedHp} (v1's
     *                                  {@code "@hp"}), which the host's damage path cannot apply
     */
    public static ObjectNode legacyOption(SourceAutomation.V2 automation, String id) {
        for (SourceAutomation.Rule rule : automation.rules("event")) {
            JsonNode trigger = rule.node().path("trigger");
            if (!"damage.before".equals(trigger.path("event").asText()) || !id.equals(rule.id())) continue;
            ObjectNode option = JsonNodeFactory.instance.objectNode().put("id", id).put("label", rule.node().path("label").asText(id));
            if (!"optional".equals(trigger.path("activation").asText("automatic"))) option.put("passive", true);
            ObjectNode when = JsonNodeFactory.instance.objectNode();
            ObjectNode cost = JsonNodeFactory.instance.objectNode();
            ObjectNode armorCost = JsonNodeFactory.instance.objectNode();
            for (JsonNode step : rule.steps()) {
                switch (step.path("type").asText()) {
                    case "damageGate" -> {
                        switch (step.path("gate").asText()) {
                            case "armorMarked" -> when.put("armor", true);
                            case "lastArmor" -> when.put("lastArmor", true);
                            case "lastHp" -> when.put("lastHp", true);
                            case "markingHp" -> when.put("markingHp", true);
                            case "minMarkedHp" -> when.set("minMarkedHp", step.path("amount"));
                            case "avoidsAll" -> when.put("avoidsAll", true);
                            case "severity" -> when.set("severity", step.path("severity").deepCopy());
                            case "finalSevere" -> option.put("finalSevere", true);
                            case "noArmorSlot" -> option.put("insteadOfArmor", true);
                            default -> { }
                        }
                    }
                    case "spend" -> cost.set(resourceKey(automation, step.path("resource")), amount(step.path("amount")));
                    case "adjustDamage" -> {
                        if ("armorCost".equals(step.path("operation").asText()))
                            armorCost.set(resourceKey(automation, step.path("resource")), amount(step.path("amount")));
                    }
                    default -> { }
                }
            }
            if (!when.isEmpty()) option.set("when", when);
            if (!cost.isEmpty()) option.set("cost", cost);
            if (!armorCost.isEmpty()) option.set("armorCost", armorCost);
            return option;
        }
        return null;
    }

    /** A core track, or the character pool a source resource ID shares or binds. */
    private static String resourceKey(SourceAutomation.V2 automation, JsonNode ref) {
        if (ref.path("track").isTextual()) return ref.path("track").textValue();
        String id = ref.path("resource").asText(null);
        if (id == null) throw new IllegalArgumentException("This mitigation uses a cost the host cannot apply.");
        for (SourceAutomation.Declaration declaration : automation.declarations().bindings())
            if (id.equals(declaration.id())) return declaration.pool();
        for (SourceAutomation.Declaration declaration : automation.declarations().resources())
            if (id.equals(declaration.id()) && declaration.pool() != null) return declaration.pool();
        return id;
    }

    private static JsonNode amount(JsonNode value) {
        if (value.isIntegralNumber()) return value;
        if (value.isObject() && value.size() == 1 && "event.damage.markedHp".equals(value.path("expr").asText()))
            return TextNode.valueOf("@hp");
        throw new IllegalArgumentException("This mitigation uses a value the host cannot apply.");
    }
}
