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
 * whenever a sheet change is normalized ({@link #afterChange}). The changed sheet
 * is saved by the caller with the change that produced the event. See docs/AUTOMATION_V2_SCHEMA.md, "Effect lifecycle (G3a)".
 * Task G3h: {@link #afterChange} is also the host's watch rule producer ({@link EffectLifecycle#watch}), and ended effects apply
 * their {@code effect.expired} consequences ("Reusable G3 extensions (G3h)").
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
        return afterChange(sheet, previous, actorId, campaign, new ArrayList<>());
    }

    /**
     * As {@link #afterChange(ObjectNode, JsonNode, String, Campaign)}; task G3h: the report lines of the consequences
     * ({@code effect.expired} rules) of the effects it ended are added to {@code reports}, prefixed with the character's name, for
     * the caller to post with the change (v1 posted Wild Surge's line on the roll card).
     */
    static List<String> afterChange(ObjectNode sheet, JsonNode previous, String actorId, Campaign campaign, List<String> reports) {
        List<String> lines = new ArrayList<>();
        boolean watches = holdsWatchRule(sheet, 0) || previous != null && holdsWatchRule(previous, 0);
        if (!watches && !holdsLifecycleData(sheet)) return lines;
        List<String> consequences = new ArrayList<>();
        try {
            // Task G3h: the host-applied watch rules first (v1 ArmorFeatureRules.normalize ran on the same saved change), so an
            // effect they apply is settled with the rest.
            if (watches) problems(sheet.path("name").asText(""), EffectLifecycle.watch(sheet, previous, actorId, folds(campaign)), lines, consequences);
            change(sheet, previous, actorId, campaign, lines, consequences);
        } finally {
            for (String line : lines) LOG.warning("Effect lifecycle: " + line);
            reports.addAll(consequences);
        }
        return lines;
    }

    private static final java.util.logging.Logger LOG = java.util.logging.Logger.getLogger(HostEffectLifecycle.class.getName());

    /**
     * Task K2: the applying actor's {@code damage.after} ({@code {damage: {severity}}}), produced when the host hears that
     * {@code sourceActorId} took damage of {@code severity} (its damage notification; the browser sends Severe or worse hits only):
     * the {@code actor: "source"} ends of every v2 effect of {@code sheet} that names that actor as {@code sourceActorId} (v1
     * {@code endOnSourceSevere}), then the settling they cause. Returns whether the sheet changed; problems are logged.
     */
    static boolean afterSourceDamage(ObjectNode sheet, String holderId, String sourceActorId, int severity, Campaign campaign) {
        if (!holdsSourceEnd(sheet, sourceActorId)) return false;
        JsonNode before = sheet.deepCopy();
        Function<ObjectNode, PassiveStatFold> folds = folds(campaign);
        List<String> lines = new ArrayList<>();
        List<String> reports = new ArrayList<>();
        String name = sheet.path("name").asText("");
        problems(name, EffectLifecycle.endFromSource(sheet, sourceActorId, new EffectLifecycle.Event("damage.after",
                Map.of("damage", Map.of("severity", (double) severity)), List.of()), folds), lines, reports);
        if (!sheet.equals(before)) problems(name, EffectLifecycle.settle(sheet, holderId, folds), lines, reports);
        for (String line : lines) LOG.warning("Effect lifecycle: " + line);
        return !sheet.equals(before);
    }

    /** Cheap check: a v2 effect applied by {@code sourceActorId} with an end on its applying actor. */
    static boolean holdsSourceEnd(JsonNode sheet, String sourceActorId) {
        for (JsonNode effect : sheet.path("effects")) {
            if (!effect.path("key").isTextual() || !sourceActorId.equals(effect.path("sourceActorId").asText(null))) continue;
            for (JsonNode end : effect.path("ends")) if ("source".equals(end.path("actor").asText(null))) return true;
        }
        return false;
    }

    /**
     * Whether the damage that marked HP paid this effect's maintenance (task L2c): its {@code hpMaintenance} receipt rose by exactly 1
     * against the stored sheet.
     */
    static boolean maintenancePaid(JsonNode effect, JsonNode previous) {
        JsonNode receipt = effect.path("hpMaintenance");
        if (!receipt.isIntegralNumber() || !receipt.canConvertToLong() || receipt.asLong() < 1) return false;
        if (effect.path("id").asText().isBlank()) return false;
        for (JsonNode old : previous.path("effects")) {
            if (!effect.path("id").equals(old.path("id"))) continue;
            JsonNode oldReceipt = old.path("hpMaintenance");
            if (!oldReceipt.isMissingNode() && (!oldReceipt.isIntegralNumber()
                    || !oldReceipt.canConvertToLong() || oldReceipt.asLong() < 0)) return false;
            long before = oldReceipt.asLong(0);
            return before < Long.MAX_VALUE && receipt.asLong() == before + 1;
        }
        return false;
    }

    private static void change(ObjectNode sheet, JsonNode previous, String actorId, Campaign campaign, List<String> lines, List<String> reports) {
        Function<ObjectNode, PassiveStatFold> folds = folds(campaign);
        int marked = previous == null ? 0 : sheet.path("hp").path("on").asInt() - previous.path("hp").path("on").asInt();
        int stress = previous == null ? 0 : Math.max(0, sheet.path("stress").path("on").asInt() - previous.path("stress").path("on").asInt());
        String name = sheet.path("name").asText("");
        // A saved sheet change, not damage application (the browser reports that one with damage true), so a converted
        // stance or endOnMarkedHpCount ignores it and endOnMarkedHp keeps v1's host rule (ends unless Stress also rose).
        // Task L2c: a v2 effect whose maintenance this change paid (its hpMaintenance receipt rose by 1, written by the browser's
        // damage application when the effect's own option kept it) keeps it, as v1's host normalize did: the option is the
        // event's option tag for each hp.marked end that names one.
        List<String> tags = new java.util.ArrayList<>();
        if (marked > 0) for (JsonNode effect : sheet.path("effects")) {
            if (!effect.path("key").isTextual() || !maintenancePaid(effect, previous)) continue;
            for (JsonNode end : effect.path("ends"))
                if ("hp.marked".equals(end.path("event").asText()) && end.path("unlessOption").isTextual())
                    tags.add("option:effect:" + effect.path("id").asText() + ":" + end.path("unlessOption").asText());
        }
        if (marked > 0)
            problems(name, EffectLifecycle.end(sheet, actorId, new EffectLifecycle.Event("hp.marked",
                    Map.of("marked", Map.of("count", (double) marked, "damage", false, "stress", (double) stress)), tags), folds), lines, reports);
        problems(name, EffectLifecycle.settle(sheet, actorId, folds), lines, reports);
    }

    private static void report(EffectLifecycle.Result result, List<String> lines) {
        // Task G3h: an ended effect with consequences (effect.expired rules) reports them instead of the plain line, as v1's
        // finishForms reports Wild Surge.
        if (result.reports().isEmpty()) for (JsonNode effect : result.ended()) lines.add(endedLine(effect));
        else {
            lines.addAll(result.reports());
            for (JsonNode effect : result.ended())
                if (!hasExpiryRule(effect)) lines.add(endedLine(effect));
        }
        lines.addAll(result.problems());
    }

    /** Task TX2c: "Rally ended." (texts.json {@code effect.ended}). */
    private static String endedLine(JsonNode effect) {
        return TextCatalog.sharedText("effect.ended", java.util.Map.of("effect", effect.path("name").asText()));
    }

    private static String actorLine(String actor, String line) {
        return actor.isBlank() ? line : TextTemplates.otherActorLine(actor, line);
    }

    private static boolean hasExpiryRule(JsonNode effect) {
        for (JsonNode rule : effect.path("automation").path("rules"))
            if ("effect.expired".equals(rule.path("trigger").path("event").asText(null))) return true;
        return false;
    }

    private static void problems(String actor, EffectLifecycle.Result result, List<String> lines, List<String> reports) {
        for (String problem : result.problems()) lines.add(actorLine(actor, problem));
        for (String line : result.reports()) reports.add(actorLine(actor, line));
    }

    /** Cheap check: a v2 effect (it has a {@code key}) or a resource declaration with {@code while} somewhere on the sheet. */
    static boolean holdsLifecycleData(JsonNode sheet) {
        for (JsonNode effect : sheet.path("effects")) if (effect.path("key").isTextual()) return true;
        return whileResource(sheet, 0);
    }

    /** Cheap check (task G3h): a rule with a {@code watch} trigger anywhere on the sheet. */
    static boolean holdsWatchRule(JsonNode node, int depth) {
        if (depth > 64) return false;
        if (node.isObject() && "watch".equals(node.path("trigger").path("type").asText(null))) return true;
        if (node.isContainerNode()) for (JsonNode child : node) if (holdsWatchRule(child, depth + 1)) return true;
        return false;
    }

    private static boolean whileResource(JsonNode node, int depth) {
        if (depth > 64) return false;
        if (node.isObject() && "resource".equals(node.path("type").asText()) && node.has("while")) return true;
        if (node.isContainerNode()) for (JsonNode child : node) if (whileResource(child, depth + 1)) return true;
        return false;
    }
}
