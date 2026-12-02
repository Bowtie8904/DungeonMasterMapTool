package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.EffectLifecycle;
import dmmt.online.automation.PassiveStatFold;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Where the Online Play host produces effect lifecycle events (task G3a) and runs {@link EffectLifecycle} on a saved sheet:
 * after a roll of the sheet's character is posted ({@link #afterRoll}, beside v1's {@code ArcanaSageRules.finishForms}) and
 * whenever a sheet change is normalized ({@link #afterChange}, beside v1's {@code WitchEffects.normalize}). The changed sheet
 * is saved by the caller with the change that produced the event. See docs/AUTOMATION_V2_SCHEMA.md, "Effect lifecycle (G3a)".
 */
final class HostEffectLifecycle {
    private HostEffectLifecycle() { }

    private static Function<ObjectNode, PassiveStatFold> folds(Campaign campaign) {
        Set<String> disabled = CharacterSheetRules.disabledActors(campaign);
        int fear = campaign.getFear();
        return sheet -> CharacterSheetRules.lifecycleFold(sheet, fear, disabled);
    }

    /**
     * The {@code attack.made}, {@code action.used} and {@code damage.dealt} events of a posted roll of the holder, then the
     * settling they cause. Returns the roll card lines: {@code "<effect> ended."} for each ended effect, as v1's
     * {@code finishForms} reports its own, and a line per condition that could not be evaluated.
     */
    static Outcome afterRoll(ObjectNode sheet, String actorId, JsonNode roll, Campaign campaign) {
        List<String> lines = new ArrayList<>();
        if (!holdsLifecycleData(sheet)) return new Outcome(lines, false);
        JsonNode before = sheet.deepCopy();
        Function<ObjectNode, PassiveStatFold> folds = folds(campaign);
        for (EffectLifecycle.Event event : EffectLifecycle.rollEvents(roll)) report(EffectLifecycle.end(sheet, actorId, event, folds), lines);
        report(EffectLifecycle.settle(sheet, actorId, folds), lines);
        return new Outcome(lines, !sheet.equals(before));
    }

    /** The roll card lines of {@link #afterRoll}, and whether the sheet changed (an end's progress counts too). */
    record Outcome(List<String> lines, boolean changed) { }

    /**
     * A normalized sheet change: {@code hp.marked} when the change marked more HP ({@code event.marked.count} is the
     * increase), then the settling of {@code while} conditions. Ended effects are dropped silently, as v1's normalize drops
     * its own. Conditions that could not be evaluated are logged (every later change would repeat them, so they are not
     * posted to the chat) and returned.
     */
    static List<String> afterChange(ObjectNode sheet, JsonNode previous, String actorId, Campaign campaign) {
        List<String> lines = new ArrayList<>();
        if (!holdsLifecycleData(sheet)) return lines;
        try {
            change(sheet, previous, actorId, campaign, lines);
        } finally {
            for (String line : lines) LOG.warning("Effect lifecycle: " + line);
        }
        return lines;
    }

    private static final java.util.logging.Logger LOG = java.util.logging.Logger.getLogger(HostEffectLifecycle.class.getName());

    private static void change(ObjectNode sheet, JsonNode previous, String actorId, Campaign campaign, List<String> lines) {
        Function<ObjectNode, PassiveStatFold> folds = folds(campaign);
        int marked = previous == null ? 0 : sheet.path("hp").path("on").asInt() - previous.path("hp").path("on").asInt();
        int stress = previous == null ? 0 : Math.max(0, sheet.path("stress").path("on").asInt() - previous.path("stress").path("on").asInt());
        String name = sheet.path("name").asText("");
        // A saved sheet change, not damage application (the browser reports that one with damage true), so a converted
        // stance or endOnMarkedHpCount ignores it and endOnMarkedHp keeps v1's host rule (ends unless Stress also rose).
        if (marked > 0)
            problems(name, EffectLifecycle.end(sheet, actorId, new EffectLifecycle.Event("hp.marked",
                    Map.of("marked", Map.of("count", (double) marked, "damage", false, "stress", (double) stress)), List.of()), folds), lines);
        problems(name, EffectLifecycle.settle(sheet, actorId, folds), lines);
    }

    private static void report(EffectLifecycle.Result result, List<String> lines) {
        for (JsonNode effect : result.ended()) lines.add(effect.path("name").asText() + " ended.");
        lines.addAll(result.problems());
    }

    private static void problems(String actor, EffectLifecycle.Result result, List<String> lines) {
        for (String problem : result.problems()) lines.add((actor.isBlank() ? "" : actor + ": ") + problem);
    }

    /** Cheap check: a v2 effect (it has a {@code key}) or a resource declaration with {@code while} somewhere on the sheet. */
    static boolean holdsLifecycleData(JsonNode sheet) {
        for (JsonNode effect : sheet.path("effects")) if (effect.path("key").isTextual()) return true;
        return whileResource(sheet, 0);
    }

    private static boolean whileResource(JsonNode node, int depth) {
        if (depth > 64) return false;
        if (node.isObject() && "resource".equals(node.path("type").asText()) && node.has("while")) return true;
        if (node.isContainerNode()) for (JsonNode child : node) if (whileResource(child, depth + 1)) return true;
        return false;
    }
}
