package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SourceAutomation;

import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import static dmmt.online.AutomationBatch.*;
import static dmmt.online.BatchChecks.*;
import static dmmt.online.BatchRuleSteps.*;
import static dmmt.online.BatchRollOps.*;

/**
 * Batch operations the caller applies after the batch is checked (rest die rerolls, countdowns, borrowed cards, host
 * rolls, help): they are validated here and collected in the batch context.
 */
final class BatchCallerOps {
    private BatchCallerOps() { }

    /**
     * Checks a {@code helpAlly} operation, which only a help rule's own step produces: its run's rule must be an action rule
     * of the run's (host-resolved v2) source with a {@code helpAlly} step of the same die and Spellcast restriction, the ally must be
     * another active character with a saved sheet (loaded into the batch), and a batch helps once. The Hope the run spent on its own
     * Hope track before the step is the help's Hope cost (the announcement and the helper's Evasion read it).
     */
    static Help help(JsonNode op, JsonNode operations, int runStart, int index, Run run, Map<String, ObjectNode> sheets,
                     Map<String, SourceMeta> metadata, PostedRoll posted, String workflowSource,
                     Function<String, SourceAutomation.V2> rulesOfSource,
                     boolean claim, boolean first, String actorId) {
        if (claim) reject(400, "A claim cannot help an ally.", actorId);
        closed(op, Set.of("type", "source", "die", "spellcastOnly", "ally"), Set.of("type", "source", "die", "ally"));
        String source = sourceKey(op, metadata, actorId);
        if (!source.equals(run.source())) reject(400, "A help must come from the source of its rule.", actorId);
        int die = boundedInt(op.path("die"), "help die", 4, 100, actorId);
        if (!HelpAllyRules.DICE.contains(die)) reject(400, "Choose a Help advantage die: d4, d6, d8, d10, d12, d20 or d100.", actorId);
        if (op.has("spellcastOnly") && !(op.path("spellcastOnly").isBoolean() && op.path("spellcastOnly").booleanValue()))
            reject(400, "A help's spellcastOnly must be true when present.", actorId);
        boolean spellcastOnly = op.has("spellcastOnly");
        String ally = text(op.path("ally"), "ally", 1, 200);
        if (ally.equals(actorId)) reject(400, "Choose an active ally with a saved player character sheet.", actorId);
        targetSheet(sheets, ally, actorId);
        if (!first) reject(400, "A batch helps one ally at a time.", actorId);
        SourceAutomation.V2 rules = posted != null ? posted.rulesOf(run.source(), workflowSource)
                : rulesOfSource == null ? null : rulesOfSource.apply(run.source());
        if (rulesOfSource != null || posted != null) {
            boolean authorized = false;
            if (rules != null) for (SourceAutomation.Rule rule : rules.rules("action")) {
                if (!rule.id().equals(run.rule())) continue;
                for (JsonNode step : rule.steps())
                    if ("helpAlly".equals(step.path("type").asText()) && step.path("die").asInt() == die
                            && step.path("spellcastOnly").asBoolean(false) == spellcastOnly) authorized = true;
            }
            if (!authorized) reject(403, "This rule cannot help an ally that way.", actorId);
        }
        int hope = 0;
        for (int i = runStart; i < index; i++) {
            JsonNode spend = operations.get(i);
            JsonNode ref = spend.path("resource").path("resource");
            if ("spend".equals(spend.path("type").asText()) && "hope".equals(ref.path("track").asText()) && actorId.equals(ref.path("actor").asText()))
                hope += spend.path("amount").asInt();
        }
        return new Help(source, ally, die, spellcastOnly, hope);
    }

    static void rerollRestDie(JsonNode op, String type, BatchOpContext c) {
        // Checked against the stored rest report and applied by the caller.
        if (c.claim != null || c.posted != null) reject(400, "A rest die reroll is a batch of its own.", c.actorId);
        closed(op, Set.of("type", "source", "message", "die", "expression", "previous", "rolled", "kept"),
                Set.of("type", "source", "message", "die", "expression", "previous", "rolled", "kept"));
        String key = sourceKey(op, c.sourceMetadata, c.actorId);
        if (!key.equals(c.run.source())) reject(400, "A rest die reroll must come from the source of its rule.", c.actorId);
        if (c.rulesOfSource == null || !declaresEventStep(c.rulesOfSource.apply(c.run.source()), c.run.rule(), "rest.reported", "rerollRestDie"))
            reject(403, "This rule cannot reroll a rest die.", c.actorId);
        ObjectNode message = object(op.path("message"), "rest report");
        closed(message, Set.of("id", "ts"), Set.of("id", "ts"));
        if (!message.path("id").canConvertToLong() || !message.path("ts").canConvertToLong())
            reject(400, "Invalid rest report reference.", c.actorId);
        int die = boundedInt(op.path("die"), "rest die", 0, 1000, c.actorId);
        String expression = text(op.path("expression"), "rest die expression", 1, 40);
        int previous = boundedInt(op.path("previous"), "rest die value", -1000, 1000000, c.actorId);
        int rolled = boundedInt(op.path("rolled"), "rerolled rest die", -1000, 1000000, c.actorId);
        if (boundedInt(op.path("kept"), "kept rest die", -1000, 1000000, c.actorId) != Math.max(previous, rolled))
            reject(400, "A rest die reroll keeps the higher result.", c.actorId);
        if (!c.restRerolls.isEmpty()) reject(400, "A batch rerolls one rest die.", c.actorId);
        c.restRerolls.add(new RestReroll(key, message.path("id").asLong(), message.path("ts").asLong(), die, expression, previous, rolled));
    }

    static void startCountdown(JsonNode op, String type, BatchOpContext c) {
        // A GM countdown of the session, added by the caller with a new ID in the batch's transaction.
        if (c.claim != null) reject(400, "A claim cannot start a countdown.", c.actorId);
        closed(op, Set.of("type", "source", "name", "start"), Set.of("type", "source", "name", "start"));
        sourceKey(op, c.sourceMetadata, c.actorId);
        String name = text(op.path("name"), "countdown name", 1, 1000).replaceAll("\\p{Cntrl}", " ").strip();
        if (name.isEmpty()) reject(400, "A countdown needs a name.", c.actorId);
        // A long name is clipped to the countdown's 100 characters.
        int start = boundedInt(op.path("start"), "countdown start", 1, 100, c.actorId);
        c.countdowns.add(new NewCountdown(name.substring(0, Math.min(100, name.length())).strip(), start));
    }

    static void borrowCard(JsonNode op, String type, BatchOpContext c) {
        // The caller installs the card; here only the operation's shape and its source are checked.
        if (c.claim != null) reject(400, "A claim cannot borrow a card.", c.actorId);
        closed(op, Set.of("type", "source", "actor", "card", "level", "maxLevel"),
                Set.of("type", "source", "actor", "card", "level", "maxLevel"));
        String source = sourceKey(op, c.sourceMetadata, c.actorId);
        if (!"card".equals(c.sourceMetadata.get(source).kind()))
            reject(400, "Only a domain card can borrow another card.", c.actorId);
        String lender = text(op.path("actor"), "lending character", 1, 200);
        String card = text(op.path("card"), "borrowed card", 1, 240);
        int maxLevel = boundedInt(op.path("maxLevel"), "borrowed card maximum level", 1, 12, c.actorId);
        int level = boundedInt(op.path("level"), "borrowed card level", 1, maxLevel, c.actorId);
        if (c.borrowings.size() >= 1) reject(400, "A batch borrows at most one card.", c.actorId);
        c.borrowings.add(new Borrowing(source, lender, card, level, maxLevel));
    }

    static void hostRoll(JsonNode op, String type, BatchOpContext c) {
        // A chat roll the host rolls and posts in the batch's transaction, after its Fear and costs applied.
        if (c.claim != null) reject(400, "A claim cannot post a host roll.", c.actorId);
        closed(op, Set.of("type", "source", "label", "count", "sides", "bonus", "damage", "consequence"),
                Set.of("type", "source", "label", "count", "sides"));
        String source = sourceKey(op, c.sourceMetadata, c.actorId);
        String rollLabel = text(op.path("label"), "roll label", 1, 240);
        int count = boundedInt(op.path("count"), "roll dice", 1, 1000, c.actorId);
        int sides = boundedInt(op.path("sides"), "roll sides", 2, 1000, c.actorId);
        int bonus = op.has("bonus") ? boundedInt(op.path("bonus"), "roll bonus", 0, 1000000, c.actorId) : 0;
        String damage = op.has("damage") ? oneOf(op.path("damage"), "damage type", Set.of("magic", "physical"), c.actorId) : null;
        String consequence = op.has("consequence") ? text(op.path("consequence"), "roll consequence", 1, 1000) : null;
        if (c.hostRolls.size() >= 20) reject(400, "A batch posts at most 20 host rolls.", c.actorId);
        c.hostRolls.add(new HostRoll(source, rollLabel, count, sides, bonus, damage, consequence));
    }

    static void helpAlly(JsonNode op, String type, BatchOpContext c) {
        c.helps.add(help(op, c.operations, c.runStart, c.index, c.run, c.sheets, c.sourceMetadata, c.posted, c.sourceKey,
                c.rulesOfSource, c.claim != null, c.helps.isEmpty(), c.actorId));
    }
}
