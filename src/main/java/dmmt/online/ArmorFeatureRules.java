package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SourceAutomation;

/** Applies armor features that react to sheet state: Oathbound, Last Light Engine, Last Bastion, Reinforced and Beacon of Despair. */
public final class ArmorFeatureRules {
    static final String MARKER = "armorAutomation";
    static final String HALF = "half";
    static final String FULL = "full";
    static final String HELD = "fullHeld";
    static final String EQUIP = "equip";

    private ArmorFeatureRules() {
    }

    /**
     * Task Z4 ({@code armorCleared} in lifecycle.ts): the literal track changes of the equipped v2 armor's {@code armor.cleared}
     * rules (v1 {@code overflowHope}) whose condition holds for one Armor clear of {@code sheet} that asked for {@code requested}
     * slots and cleared {@code cleared}, read with {@code event.armor {requested, cleared}} in the armor's scope. Empty for a v1
     * armor or no armor. A condition the host cannot evaluate is refused visibly.
     */
    static java.util.List<JsonNode> armorClearedSteps(JsonNode sheet, int requested, int cleared, int fear,
                                                       java.util.Set<String> disabledActors) {
        JsonNode automation = sheet.path("activeArmor").path("automation");
        if (!SourceAutomation.of(automation).isV2()) return java.util.List.of();
        java.util.List<JsonNode> steps = new java.util.ArrayList<>();
        dmmt.online.automation.PassiveStatFold fold = null;
        for (JsonNode rule : automation.path("rules")) {
            if (!"event".equals(rule.path("trigger").path("type").asText()) || !"armor.cleared".equals(rule.path("trigger").path("event").asText()))
                continue;
            if (fold == null) fold = CharacterSheetRules.lifecycleFold(sheet, fear, disabledActors);
            boolean holds;
            try {
                holds = fold.eventCondition(automation, rule, java.util.Map.of("armor",
                        java.util.Map.of("requested", (double) requested, "cleared", (double) cleared)));
            } catch (RuntimeException error) {
                throw new IllegalArgumentException("The equipped armor's Armor-clear rule uses a value the host cannot apply.");
            }
            if (!holds) continue;
            for (JsonNode step : rule.path("steps")) if (SourceAutomation.isLiteralTrackChange(step)) steps.add(step);
        }
        return steps;
    }

    /** Task Z4: the name a code-owned armor report line uses: the armor's feature, else the armor (v1's Overflowing line). */
    static String reportLabel(JsonNode sheet) {
        return sheet.path("activeArmor").path("feature").path("name").asText(sheet.path("activeArmor").path("name").asText());
    }

    /**
     * Task Z4 ({@code applyLiteralTrackChange} in lifecycle.ts): applies a literal track change to {@code sheet} in place (capped by
     * the slots, never below 0) and returns its report line.
     */
    static String applyLiteralTrackChange(ObjectNode sheet, JsonNode step, String label) {
        String track = step.path("resource").path("track").asText();
        ObjectNode value = sheet.withObject("/" + ("armor".equals(track) ? "armorTrack" : track));
        int before = value.path("on").asInt();
        int slots = value.path("slots").asInt();
        int amount = step.path("amount").asInt();
        String operation = step.path("operation").asText();
        boolean raise = "hope".equals(track) ? "gain".equals(operation) : "mark".equals(operation);
        int next = "set".equals(operation) ? Math.max(0, Math.min(slots, amount))
                : raise ? Math.min(slots, before + amount) : Math.max(0, before - amount);
        value.put("on", next);
        return literalTrackLine(label, step, Math.abs(next - before));
    }

    /** Task Z4 ({@code literalTrackLine} in runtime.ts): "<label>: gained 1 Hope.", "<label>: cleared 2 Armor Slots.". */
    static String literalTrackLine(String label, JsonNode step, int amount) {
        String track = step.path("resource").path("track").asText();
        String operation = step.path("operation").asText();
        int counted = "set".equals(operation) ? step.path("amount").asInt() : amount;
        String noun = switch (track) {
            case "hp" -> "HP";
            case "stress" -> "Stress";
            case "armor" -> counted == 1 ? "Armor Slot" : "Armor Slots";
            default -> "Hope";
        };
        if ("set".equals(operation)) return label + ": set " + noun + " to " + counted + ".";
        String verb = "gain".equals(operation) ? "gained" : "mark".equals(operation) ? "marked" : "cleared";
        return label + ": " + verb + " " + amount + " " + noun + ".";
    }

    /** Normalizes {@code next} in place; {@code previous} is the stored sheet before the change, if any. */
    public static void normalize(JsonNode previous, ObjectNode next) {
        if (next == null) return;
        JsonNode effects = next.path("effects");
        if (!effects.isMissingNode() && !effects.isArray())
            throw new IllegalArgumentException("The character sheet effects must be a list.");
        JsonNode stored = next.path("activeArmor").path("automation");
        // Task G3h: only a v1 armor's fields are read here (through the P4 accessor); a v2 armor's equip effect is a host-applied
        // watch rule (HostEffectLifecycle.afterChange). Its automation still counts as "equipped armor automation" below, so an
        // equip effect v1 added before the armor's catalog entry became v2 stays until the armor is unequipped.
        SourceAutomation view = SourceAutomation.of(stored);
        JsonNode automation = view.isV2() ? MissingNode.getInstance() : stored;
        String armorName = next.path("activeArmor").path("name").asText("");
        if (automation.isObject() && sameArmor(previous, armorName)) clearArmorAtZeroHope(previous, next, automation);
        int slots = next.path("armorTrack").path("slots").asInt();
        int on = next.path("armorTrack").path("on").asInt();
        boolean hasArmor = stored.isObject() && slots > 0;

        // Task K5: a v2 armor's half/full-held effects are host-applied watch rules too. v1 only adds its own; an effect it added
        // before the entry became v2 is kept while the armor's state still holds it, and dropped once it would end (the
        // watch rule's exit removes only the effects the rule applied).
        JsonNode half = automation.path("armorHalfEffect");
        boolean halfActive = hasArmor && (half.isObject() || view.isV2()) && on >= (slots + 1) / 2;
        removeMarked(next, HALF, halfActive ? armorName : null);
        if (halfActive && half.isObject() && !hasMarked(next, HALF)) addEffect(next, half, armorName, HALF, "armor-half-effect");

        JsonNode held = automation.path("armorFullHeldEffect");
        boolean heldActive = hasArmor && (held.isObject() || view.isV2()) && on >= slots;
        removeMarked(next, HELD, heldActive ? armorName : null);
        if (heldActive && held.isObject() && !hasMarked(next, HELD)) addEffect(next, held, armorName, HELD, "armor-full-held-effect");

        JsonNode full = automation.path("armorFullEffect");
        boolean nowFull = hasArmor && on >= slots;
        if (!hasArmor) removeMarked(next, FULL, null);
        if (nowFull && full.isObject() && !wasFull(previous, armorName) && !hasNamed(next, full.path("name").asText()))
            addEffect(next, full, armorName, FULL, "armor-full-" + Long.toString(System.nanoTime(), 36));

        JsonNode equip = automation.path("equipEffect");
        boolean equipped = stored.isObject() && !armorName.isEmpty();
        removeMarked(next, EQUIP, equipped ? armorName : null);
        if (equipped && equip.isObject() && !sameArmor(previous, armorName) && !hasNamed(next, equip.path("name").asText()))
            addEffect(next, equip, armorName, EQUIP, "armor-equip-" + Long.toString(System.nanoTime(), 36));
    }

    private static void clearArmorAtZeroHope(JsonNode previous, ObjectNode next, JsonNode automation) {
        int amount = automation.path("zeroHopeClearArmor").asInt();
        if (amount <= 0 || previous == null) return;
        if (previous.path("hope").path("on").asInt() <= 0 || next.path("hope").path("on").asInt() != 0) return;
        if (!(next.path("armorTrack") instanceof ObjectNode track)) return;
        int on = track.path("on").asInt();
        if (on > 0) track.put("on", Math.max(0, on - amount));
    }

    private static boolean sameArmor(JsonNode previous, String armorName) {
        return previous != null && armorName.equals(previous.path("activeArmor").path("name").asText(""));
    }

    private static boolean wasFull(JsonNode previous, String armorName) {
        if (!sameArmor(previous, armorName)) return false;
        int slots = previous.path("armorTrack").path("slots").asInt();
        return slots > 0 && previous.path("armorTrack").path("on").asInt() >= slots;
    }

    private static void removeMarked(ObjectNode sheet, String kind, String keepSource) {
        if (!(sheet.path("effects") instanceof ArrayNode list)) return;
        for (int i = list.size() - 1; i >= 0; i--) {
            JsonNode effect = list.get(i);
            if (!kind.equals(effect.path(MARKER).asText())) continue;
            if (keepSource != null && keepSource.equals(effect.path("source").asText())) continue;
            list.remove(i);
        }
    }

    private static boolean hasMarked(ObjectNode sheet, String kind) {
        for (JsonNode effect : sheet.path("effects")) if (kind.equals(effect.path(MARKER).asText())) return true;
        return false;
    }

    private static boolean hasNamed(ObjectNode sheet, String name) {
        for (JsonNode effect : sheet.path("effects")) if (name.equals(effect.path("name").asText())) return true;
        return false;
    }

    private static void addEffect(ObjectNode sheet, JsonNode definition, String source, String kind, String id) {
        ObjectNode effect = definition.deepCopy();
        if (!effect.has("until")) effect.put("until", "manual");
        if (!effect.has("modifiers")) effect.putArray("modifiers");
        effect.put("id", id).put("source", source).put(MARKER, kind);
        ArrayNode list = sheet.path("effects") instanceof ArrayNode array ? array : sheet.putArray("effects");
        list.add(effect);
    }
}
