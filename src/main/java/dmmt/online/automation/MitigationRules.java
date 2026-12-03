package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;

import java.util.List;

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
            boolean marksHp = false, hidden = false, saveOne = false;
            for (JsonNode step : rule.steps()) {
                switch (step.path("type").asText()) {
                    case "requestAmount" -> option.put("quantity", true);
                    case "changeFear" -> {
                        if (!"gain".equals(step.path("operation").asText())) throw unsupported();
                        option.set("giveFear", whole(step.path("amount")));
                    }
                    case "choose" -> {
                        // The host clears one Stress for "stress" and gains one Hope otherwise (v1's recoveryChoice).
                        List<String> ids = new java.util.ArrayList<>();
                        for (JsonNode choice1 : step.path("options")) ids.add(choice1.path("id").asText());
                        if (!ids.equals(List.of("hope", "stress"))) throw unsupported();
                        option.put("recoveryChoice", true);
                    }
                    case "damageDice" -> {
                        if (step.path("hidden").asBoolean()) {
                            // The host rolls the hidden dice itself: Proficiency d6, a 6 saves one Armor Slot.
                            JsonNode dice = step.path("dice");
                            if (!"actor.base.proficiency".equals(dice.path("count").path("expr").asText()) || dice.path("sides").asInt() != 6
                                    || step.path("success").asInt() != 6 || step.path("each").asBoolean()) throw unsupported();
                            hidden = true;
                            option.put("hiddenRoll", true);
                        }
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
                        // The recovery the host mirrors is one Hope gained or one Stress cleared.
                        if (choice && !recoveryOnly(step)) throw unsupported();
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
                            case "marksHp" -> marksHp = true;
                            // Task L2c: an option keeping its effect (v1 preserveEffect, preserveAfterIncomingDamage), which v1's host
                            // never read either: the browser keeps the effect in the sheet it commits.
                            case "preserveOnHp", "preserveOnDamage" -> { }
                            default -> { }
                        }
                    }
                    case "spend" -> cost.set(resourceKey(automation, step.path("resource")), amount(step.path("amount")));
                    case "adjustDamage" -> {
                        if ("armorCost".equals(step.path("operation").asText()))
                            armorCost.set(resourceKey(automation, step.path("resource")), amount(step.path("amount")));
                        else if ("markStress".equals(step.path("operation").asText())) option.set("markStress", whole(step.path("amount")));
                        else if ("saveArmor".equals(step.path("operation").asText()) && step.path("amount").asInt(-1) == 1) saveOne = true;
                    }
                    default -> { }
                }
            }
            if (!when.isEmpty()) option.set("when", when);
            if (!cost.isEmpty()) option.set("cost", cost);
            if (!armorCost.isEmpty()) option.set("armorCost", armorCost);
            // The host clears Stress only when HP is marked after replacements, and hides the roll of a single saved Armor Slot.
            if (clearStress != 0 && !marksHp || hidden && !saveOne) throw unsupported();
            if (clearStress != 0) option.put("clearStress", clearStress);
            if (gainHope != 0) option.put("gainHope", gainHope);
            return option;
        }
        return null;
    }

    /**
     * Task L2c: what a loadout card's {@code damage.after} rule (v1 {@code conditionalDamageRewards}) gives, in the fields v1's
     * incoming-damage path settles itself: {@code {gainHope, clearArmor}} from its top-level steps (a whole-number Hope gain, a
     * whole-number Armor clear; report lines are the browser's). The host recomputes Hope from these, so any other step, or an
     * optional rule, is refused instead of being dropped silently.
     */
    public static int[] damageReward(JsonNode rule) {
        if ("optional".equals(rule.path("trigger").path("activation").asText())) throw unsupported();
        int gainHope = 0, clearArmor = 0;
        for (JsonNode step : rule.path("steps")) {
            String type = step.path("type").asText();
            String track = step.path("resource").path("track").asText("");
            String operation = step.path("operation").asText();
            if ("report".equals(type)) continue;
            if (!"change".equals(type) || step.has("target")) throw unsupported();
            if ("hope".equals(track) && "gain".equals(operation)) gainHope += whole(step.path("amount")).asInt();
            else if ("armor".equals(track) && "clear".equals(operation)) clearArmor += whole(step.path("amount")).asInt();
            else throw unsupported();
        }
        return new int[] { gainHope, clearArmor };
    }

    /** A core track, or the character pool a source resource ID shares or binds. */
    private static String resourceKey(SourceAutomation.V2 automation, JsonNode ref) {
        if (ref.path("track").isTextual()) return ref.path("track").textValue();
        String id = ref.path("resource").asText(null);
        if (id == null) throw new IllegalArgumentException("This mitigation uses a cost the host cannot apply.");
        for (SourceAutomation.Declaration declaration : automation.declarations().bindings()) {
            if (!id.equals(declaration.id())) continue;
            // Task Z1: a mirror of the applying character's pool is settled by the save that lowers it, not by the host's damage.
            if ("source".equals(declaration.step().node().path("actor").asText(null)))
                throw new IllegalArgumentException("This mitigation spends another character's pool, which the host cannot settle with this damage. Apply it in a separate damage.");
            return declaration.pool();
        }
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

    /** Whether every Hope or Stress change inside a {@code branch} (and its nested branches) is one Hope gained or one Stress cleared. */
    private static boolean recoveryOnly(JsonNode step) {
        if ("change".equals(step.path("type").asText()) && step.path("resource").path("track").isTextual()) {
            String track = step.path("resource").path("track").asText();
            String operation = step.path("operation").asText();
            boolean ok = "hope".equals(track) && "gain".equals(operation) || "stress".equals(track) && "clear".equals(operation);
            return ok && step.path("amount").isIntegralNumber() && step.path("amount").asInt() == 1;
        }
        for (String field : new String[] {"then", "else"})
            for (JsonNode inner : step.path(field)) if (!recoveryOnly(inner)) return false;
        return true;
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
