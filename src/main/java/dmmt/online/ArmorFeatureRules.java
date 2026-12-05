package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.PassiveStatFold;
import dmmt.online.automation.SourceAutomation;
import dmmt.online.text.TextCatalog;
import dmmt.online.text.TextTemplates;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
     * The literal track changes of the equipped v2 armor's {@code armor.cleared} rules ({@code armorCleared} in lifecycle.ts)
     * whose condition holds for one Armor clear of {@code sheet} that asked for {@code requested}
     * slots and cleared {@code cleared}, read with {@code event.armor {requested, cleared}} in the armor's scope. Empty for an armor
     * without v2 automation or no armor. A condition the host cannot evaluate is refused visibly.
     */
    static List<JsonNode> armorClearedSteps(JsonNode sheet, int requested, int cleared, int fear,
                                                       Set<String> disabledActors) {
        JsonNode automation = sheet.path("activeArmor").path("automation");
        if (!SourceAutomation.of(automation).isV2()) return List.of();
        List<JsonNode> steps = new ArrayList<>();
        PassiveStatFold fold = null;
        for (JsonNode rule : automation.path("rules")) {
            if (!"event".equals(rule.path("trigger").path("type").asText()) || !"armor.cleared".equals(rule.path("trigger").path("event").asText()))
                continue;
            if (fold == null) fold = CharacterSheetRules.lifecycleFold(sheet, fear, disabledActors);
            boolean holds;
            try {
                holds = fold.eventCondition(automation, rule, Map.of("armor",
                        Map.of("requested", (double) requested, "cleared", (double) cleared)));
            } catch (RuntimeException error) {
                throw new IllegalArgumentException("The equipped armor's Armor-clear rule uses a value the host cannot apply.");
            }
            if (!holds) continue;
            for (JsonNode step : rule.path("steps")) if (SourceAutomation.isLiteralTrackChange(step)) steps.add(step);
        }
        return steps;
    }

    /** The name a code-owned armor report line uses: the armor's feature, else the armor. */
    static String reportLabel(JsonNode sheet) {
        return sheet.path("activeArmor").path("feature").path("name").asText(sheet.path("activeArmor").path("name").asText());
    }

    /**
     * Applies a literal track change ({@code applyLiteralTrackChange} in lifecycle.ts) to {@code sheet} in place (capped by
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

    /**
     * The report line of a literal track change ({@code literalTrackLine} in runtime.ts): "<label>: gained 1 Hope.",
     * "<label>: cleared 2 Armor Slots.", from texts.json {@code report.literal.*}, shared with the browser.
     */
    static String literalTrackLine(String label, JsonNode step, int amount) {
        String track = step.path("resource").path("track").asText();
        String operation = step.path("operation").asText();
        if ("set".equals(operation)) {
            int counted = step.path("amount").asInt();
            return TextCatalog.sharedText("report.literal.set", Map.of("label", label, "resource", TextTemplates.trackNoun(track, counted), "amount", counted));
        }
        String key = "gain".equals(operation) ? "gain" : "mark".equals(operation) ? "mark" : "clear";
        return TextCatalog.sharedText("report.literal." + key, Map.of("label", label, "amount", amount, "resource", TextTemplates.trackNoun(track, amount)));
    }

    /** Normalizes {@code next} in place; {@code previous} is the stored sheet before the change, if any. */
    public static void normalize(JsonNode previous, ObjectNode next) {
        if (next == null) return;
        JsonNode effects = next.path("effects");
        if (!effects.isMissingNode() && !effects.isArray())
            throw new IllegalArgumentException("The character sheet effects must be a list.");
        JsonNode stored = next.path("activeArmor").path("automation");
        // The host adds no armor effects here; an armor that is not v2 reports its problem through the stat fold. A v2 armor's
        // equip, half and full-held effects are host-applied watch rules (HostEffectLifecycle.afterChange). An older armor effect
        // (marked with MARKER) is still removed once it would end: the watch rules' exits remove only their own effects.
        boolean v2 = SourceAutomation.of(stored).isV2();
        String armorName = next.path("activeArmor").path("name").asText("");
        int slots = SheetTrack.ARMOR.slots(next);
        int on = SheetTrack.ARMOR.marked(next);
        boolean hasArmor = stored.isObject() && slots > 0;
        removeMarked(next, HALF, hasArmor && v2 && on >= (slots + 1) / 2 ? armorName : null);
        removeMarked(next, HELD, hasArmor && v2 && on >= slots ? armorName : null);
        if (!hasArmor) removeMarked(next, FULL, null);
        removeMarked(next, EQUIP, stored.isObject() && !armorName.isEmpty() ? armorName : null);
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
}
