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
     * Task L2b adds what the host's damage path reads of the other v1 fields: {@code quantity} ({@code requestAmount}),
     * {@code giveFear} ({@code changeFear gain}), {@code clearStress} and {@code gainHope} (a {@code change} of the Stress track
     * clearing or the Hope track gaining a whole number), {@code markStress} ({@code adjustDamage markStress}),
     * {@code recoveryChoice} ({@code choose}; the Hope and Stress changes in its branches are the field's) and {@code hiddenRoll}
     * ({@code damageDice} with {@code hidden}).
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
            boolean choice = false;
            for (JsonNode step : rule.steps()) if ("choose".equals(step.path("type").asText())) choice = true;
            int clearStress = 0, gainHope = 0;
            for (JsonNode step : rule.steps()) {
                switch (step.path("type").asText()) {
                    case "requestAmount" -> option.put("quantity", true);
                    case "changeFear" -> {
                        if (!"gain".equals(step.path("operation").asText())) throw unsupported();
                        option.set("giveFear", whole(step.path("amount")));
                    }
                    case "choose" -> option.put("recoveryChoice", true);
                    case "damageDice" -> {
                        if (step.path("hidden").asBoolean()) option.put("hiddenRoll", true);
                    }
                    case "change" -> {
                        JsonNode track = step.path("resource").path("track");
                        if (track.isTextual()) {
                            // The host recomputes Stress and Hope from these fields, so a change of them it cannot read is refused.
                            boolean clear = "clear".equals(step.path("operation").asText());
                            if ("stress".equals(track.textValue()) && clear) clearStress += whole(step.path("amount")).asInt();
                            else if ("hope".equals(track.textValue()) && "gain".equals(step.path("operation").asText()))
                                gainHope += whole(step.path("amount")).asInt();
                            else throw unsupported();
                        }
                    }
                    case "branch" -> {
                        if (!choice && changesTracks(step)) throw unsupported();
                    }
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
                        else if ("markStress".equals(step.path("operation").asText())) option.set("markStress", whole(step.path("amount")));
                    }
                    default -> { }
                }
            }
            if (!when.isEmpty()) option.set("when", when);
            if (!cost.isEmpty()) option.set("cost", cost);
            if (!armorCost.isEmpty()) option.set("armorCost", armorCost);
            if (clearStress != 0) option.put("clearStress", clearStress);
            if (gainHope != 0) option.put("gainHope", gainHope);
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

    private static IllegalArgumentException unsupported() {
        return new IllegalArgumentException("This mitigation uses a value the host cannot apply.");
    }

    /** A whole number the host reads as written (the amount of a field the host settles itself). */
    private static JsonNode whole(JsonNode value) {
        if (value.isIntegralNumber()) return value;
        throw unsupported();
    }

    /** Whether a {@code branch} (or a step inside it) changes a core track, which the host cannot mirror from a branch. */
    private static boolean changesTracks(JsonNode step) {
        if ("change".equals(step.path("type").asText())) return step.path("resource").path("track").isTextual();
        for (String field : new String[] {"then", "else"})
            for (JsonNode inner : step.path(field)) if (changesTracks(inner)) return true;
        return false;
    }

    private static JsonNode amount(JsonNode value) {
        if (value.isIntegralNumber()) return value;
        if (value.isObject() && value.size() == 1 && "event.damage.markedHp".equals(value.path("expr").asText()))
            return TextNode.valueOf("@hp");
        throw new IllegalArgumentException("This mitigation uses a value the host cannot apply.");
    }
}
