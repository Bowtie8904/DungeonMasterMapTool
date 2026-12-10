package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.Js;
import dmmt.online.automation.SourceAutomation;
import dmmt.online.text.TextCatalog;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.StreamSupport;

import static dmmt.online.AutomationBatch.*;
import static dmmt.online.BatchChecks.*;
import static dmmt.online.BatchRollOps.*;
import static dmmt.online.BatchResourceOps.*;

/**
 * Batch operations that change a roll already in chat, and the per-roll claims and step allowances that authorize them.
 */
final class BatchPostedRollOps {
    private BatchPostedRollOps() { }

    private static boolean isPostedChange(JsonNode op) {
        String type = op.path("type").asText();
        return Set.of("rollModifier", "rollOutcome", "dualityDice", "rollReward").contains(type)
                || "editDice".equals(type) && (op.has("source") || "event-roll".equals(op.path("from").asText()));
    }

    private static boolean postedChanges(JsonNode operations) {
        for (JsonNode op : operations) if (isPostedChange(op)) return true;
        return false;
    }

    /**
     * Applies one change of the posted roll the batch names. The host rolls any new faces itself; the client only chose the
     * change. The workflow rule must be an after-roll rule of the workflow source whose steps include this kind of change
     * (read through the source's v2 automation), and the change must come from that source.
     */
    static void postedRoll(JsonNode op, String type, PostedRoll posted, JsonNode request, String workflowSource,
                           String ruleId, String label, Map<String, SourceMeta> metadata, Map<JsonNode, Integer> stepUses,
                           List<String> reports, String actorId) {
        if (!request.has("roll") || posted == null)
            reject(400, "Changes to a roll in chat must name that roll.", actorId);
        ObjectNode roll = posted.roll();
        String key = sourceKey(op, metadata, actorId);
        if (!key.equals(workflowSource)) reject(400, "Only the run's own source can change its roll.", actorId);
        authorizingStep(op, type, posted, key, request.path("source").path("key").asText(""), ruleId, stepUses, actorId);
        int before = roll.path("rolls").size();
        try {
            switch (type) {
                case "rollModifier" -> rollModifier(op, posted, label, reports, actorId);
                case "rollReward" -> {
                    // An alternative reward closes the roll's one reward claim in this batch's transaction, under the checks of the
                    // standard claim (OnlineSessionServer.handleRollReward): the roller's own successful duality roll with Hope, not critical.
                    closed(op, Set.of("type", "source", "instead"), Set.of("type", "source", "instead"));
                    if (!op.path("instead").isBoolean() || !op.path("instead").booleanValue())
                        reject(400, "A roll reward in a batch must be an alternative reward.", actorId);
                    claimInstead(roll, actorId);
                }
                case "rollOutcome" -> {
                    closed(op, Set.of("type", "source", "outcome"), Set.of("type", "source", "outcome"));
                    PostedRollEdits.setOutcome(roll, oneOf(op.path("outcome"), "outcome", Set.of("hope", "fear"), actorId), reports);
                }
                case "dualityDice" -> dualityDice(op, posted, label, reports, actorId);
                case "editDice" -> editDice(op, posted, before, label, reports, actorId);
                default -> throw new IllegalStateException(type);
            }
        } catch (ArithmeticException e) {
            reject(400, "The changed roll is out of range.", actorId);
        }
        if (roll.toString().length() > MAX_BATCH_BYTES) reject(400, "The changed roll is too large.", actorId);
    }

    /** A {@code rollModifier}: dice and a flat value added to the posted roll. */
    private static void rollModifier(JsonNode op, PostedRoll posted, String label, List<String> reports, String actorId) {
        ObjectNode roll = posted.roll();
        closed(op, Set.of("type", "source", "value", "dice"), Set.of("type", "source"));
        if (!op.has("value") && !op.has("dice")) reject(400, "A roll modifier needs a value or dice.", actorId);
        if (op.has("dice")) {
            ObjectNode dice = object(op.path("dice"), "dice");
            closed(dice, Set.of("count", "sides", "bonus"), Set.of("count", "sides"));
            int count = boundedInt(dice.path("count"), "dice count", 0, posted.maxDice(), actorId);
            int sides = boundedInt(dice.path("sides"), "dice sides", 2, 1000, actorId);
            int bonus = dice.has("bonus") ? boundedInt(dice.path("bonus"), "dice bonus", -1000, 1000, actorId) : 0;
            String expression = count == 0 ? String.valueOf(bonus)
                    : count + "d" + sides + (bonus > 0 ? "+" + bonus : bonus < 0 ? String.valueOf(bonus) : "");
            if (count > 0 || bonus != 0) PostedRollEdits.addDice(roll, expression, label, posted.maxDice(), posted.random(), reports);
        }
        if (op.has("value")) {
            int value = boundedInt(op.path("value"), "roll modifier", -1000, 1000, actorId);
            if (value != 0) PostedRollEdits.addDice(roll, String.valueOf(value), label, posted.maxDice(), posted.random(), reports);
        }
    }

    /** A {@code dualityDice} change of the Hope and Fear dice: a swap, a die bonus, a reroll or an extra die. */
    private static void dualityDice(JsonNode op, PostedRoll posted, String label, List<String> reports, String actorId) {
        ObjectNode roll = posted.roll();
        closed(op, Set.of("type", "source", "operation", "die", "value"), Set.of("type", "source", "operation"));
        switch (oneOf(op.path("operation"), "Duality dice change", Set.of("swap", "bonus", "reroll", "extraDie", "repeat"), actorId)) {
            case "swap" -> {
                if (op.has("die") || op.has("value")) reject(400, "A swap takes no die or value.", actorId);
                PostedRollEdits.swapDuality(roll, reports);
            }
            case "bonus" -> {
                String die = oneOf(op.path("die"), "Duality die", Set.of("hope", "fear"), actorId);
                PostedRollEdits.dualityDieBonus(roll, die, boundedInt(op.path("value"), "Duality die bonus", 1, 100, actorId), label, reports);
            }
            case "reroll" -> {
                if (op.has("value")) reject(400, "A reroll takes no value.", actorId);
                String die = oneOf(op.path("die"), "Duality die", Set.of("hope", "fear", "duality"), actorId);
                for (String each : die.equals("duality") ? List.of("hope", "fear") : List.of(die))
                    PostedRollEdits.rerollDualityDie(roll, each, label, posted.maxDice(), posted.random(), reports);
            }
            case "extraDie" -> {
                // The host rolls an extra Hope or Fear die and keeps the higher one.
                if (op.has("value")) reject(400, "An extra die takes no value.", actorId);
                String die = oneOf(op.path("die"), "Duality die", Set.of("hope", "fear"), actorId);
                PostedRollEdits.extraDualityDie(roll, die, label, posted.maxDice(), posted.random(), reports);
            }
            default -> reject(400, "The roll owner posts a repeated roll itself; it is not a change of the roll in chat.", actorId);
        }
    }

    /** An {@code editDice} of the roll that triggered the rule: reroll, double or set selected dice of its {@code before} dice. */
    private static void editDice(JsonNode op, PostedRoll posted, int before, String label, List<String> reports, String actorId) {
        ObjectNode roll = posted.roll();
        closed(op, Set.of("type", "source", "from", "operation", "dice", "values", "anyPool"), Set.of("type", "source", "from", "operation", "dice"));
        if (!"event-roll".equals(op.path("from").asText())) reject(400, "Only the roll that triggered the rule can be edited in chat.", actorId);
        // An edit whose step allows any die (anyPool) may change Combo Strike and subtracted dice too;
        // the authorizing step matched it, so the rule declares it.
        if (op.has("anyPool") && !op.path("anyPool").equals(BooleanNode.TRUE))
            reject(400, "anyPool must be true when present.", actorId);
        boolean anyPool = op.path("anyPool").asBoolean(false);
        String edit = oneOf(op.path("operation"), "dice edit", Set.of("reroll", "double", "set"), actorId);
        if (!op.path("dice").isArray() || op.path("dice").isEmpty() || op.path("dice").size() > posted.maxDice())
            reject(400, "Select dice of the roll in chat.", actorId);
        List<Integer> dice = new ArrayList<>();
        for (JsonNode index : op.path("dice")) dice.add(boundedInt(index, "die index", 0, before - 1, actorId));
        if (PostedRollEdits.isDuality(roll) && (dice.contains(0) || dice.contains(1)))
            reject(400, "Edit the Hope and Fear dice with a Duality dice change.", actorId);
        List<Integer> values = new ArrayList<>();
        if (edit.equals("set")) {
            if (!op.path("values").isArray() || op.path("values").size() != dice.size())
                reject(400, "Give one value for each selected die.", actorId);
            for (JsonNode value : op.path("values")) values.add(boundedInt(value, "die value", 1, 1000, actorId));
        } else if (op.has("values")) reject(400, "Only set takes die values.", actorId);
        if (edit.equals("double") && dice.size() != 1) reject(400, "Double exactly one die of the roll in chat.", actorId);
        int previous = roll.path("total").asInt();
        int delta = PostedRollEdits.editDice(roll, dice, edit, values, label, anyPool, posted.maxDice(), posted.random(),
                reports, detail -> anyPool || !PostedRollEdits.isComboEntry(roll, detail));
        // A damage roll doubled by a feature records the doubling as its own entry; the edit is doubled into it.
        delta = PostedRollEdits.doubleIntoDoublingEntry(roll, delta);
        roll.put("total", Math.addExact(previous, delta));
        // Help Ally keeps only the highest of its advantage dice and stores which ones it dropped.
        HelpAllyRules.refreshPool(roll);
        reports.add(TextCatalog.sharedText("report.rollTotal", Map.of("before", previous, "after", roll.path("total").asInt())));
    }

    /**
     * Marks the posted roll's one reward claim used by an alternative reward, under the standard claim's checks (the same
     * messages as {@code OnlineSessionServer.handleRollReward}): a duality roll that supports claims and was not claimed yet, not a
     * reaction roll, with valid Hope and Fear dice, that came out with Hope and not critical (the standard claim's Stress clearing
     * of a critical has no alternative). The roller is the acting character: an alternative reward is a {@code self} rule.
     */
    private static void claimInstead(ObjectNode roll, String actorId) {
        if (!"duality".equals(roll.path("kind").asText()) || !roll.path("rewardClaimed").isBoolean())
            reject(400, "This roll does not support reward claims.", actorId);
        if (List.of(roll.path("source").asText("").split(",")).contains("reaction"))
            reject(400, "Reaction rolls do not grant Hope or clear Stress.", actorId);
        if (roll.path("rewardClaimed").asBoolean()) reject(400, "This roll's reward was already claimed.", actorId);
        int hope = roll.path("rolls").path(0).asInt(0);
        int fear = roll.path("rolls").path(1).asInt(0);
        JsonNode originalDice = roll.path("originalDualityDice");
        int rolledHope = originalDice.isArray() ? originalDice.path(0).asInt(0) : hope;
        int rolledFear = originalDice.isArray() ? originalDice.path(1).asInt(0) : fear;
        String expression = roll.path("expression").asText();
        int hopeSides = expression.startsWith("1d20+") ? 20 : 12;
        int fearSides = expression.matches("^1d(?:12|20)\\+1d20.*") ? 20 : 12;
        if (rolledHope < 1 || rolledHope > hopeSides || rolledFear < 1 || rolledFear > fearSides)
            reject(400, "This roll has no valid Hope and Fear dice.", actorId);
        boolean withHope = "hope".equals(roll.path("outcome").asText(hope > fear ? "hope" : "fear"));
        if (hope == fear || !withHope) reject(400, "An alternative reward needs a roll with Hope that is not critical.", actorId);
        roll.put("rewardClaimed", true);
    }

    /**
     * The roll in chat the batch names, posted again as a new roll without the dice a
     * {@code repostRoll} step of the run's after-roll rule chose ({@link RepostedRolls}). Authorized like a change of that roll: the
     * rule must have a repostRoll step with that many dice and the same literal label and consequence. The client chose the dice
     * (client-trusted, as roll operations are); the host builds the roll from its own stored copy and rolls nothing.
     */
    static ObjectNode repostRoll(JsonNode op, PostedRoll posted, JsonNode request, Run run, Map<String, SourceMeta> metadata,
                                 Map<JsonNode, Integer> stepUses, String actorId) {
        if (!request.has("roll") || posted == null) reject(400, "A roll posted again must name the roll in chat it copies.", actorId);
        closed(op, Set.of("type", "source", "from", "dice", "label", "consequence"), Set.of("type", "source", "from", "dice"));
        String key = sourceKey(op, metadata, actorId);
        if (!key.equals(run.source())) reject(400, "Only the run's own source can post its roll again.", actorId);
        if (!"event-roll".equals(op.path("from").asText())) reject(400, "Only the roll that triggered the rule can be posted again.", actorId);
        if (!op.path("dice").isArray() || op.path("dice").isEmpty() || op.path("dice").size() > 100)
            reject(400, "Select dice of the roll in chat.", actorId);
        // Maximized dice of an option-tagged entry are addressed after the faces (RepostedRolls).
        int faces = posted.roll().path("rolls").size() + RepostedRolls.maximizedCount(posted.roll());
        if (faces == 0) reject(400, "The roll in chat has no dice to remove.", actorId);
        List<Integer> dice = new ArrayList<>();
        for (JsonNode index : op.path("dice")) dice.add(boundedInt(index, "die index", 0, faces - 1, actorId));
        String label = op.has("label") ? text(op.path("label"), "roll label", 1, 240) : null;
        String consequence = op.has("consequence") ? text(op.path("consequence"), "roll consequence", 1, 1000) : null;
        authorizingStep(op, "repostRoll", posted, key, request.path("source").path("key").asText(""), run.rule(), stepUses, actorId);
        try {
            ObjectNode copy = RepostedRolls.repost(posted.roll(), dice, label, consequence, metadata.get(key).name(), posted.maxDice());
            if (copy.toString().length() > MAX_BATCH_BYTES) reject(400, "The roll posted again is too large.", actorId);
            return copy;
        } catch (ArithmeticException e) {
            throw new Rejection(400, "The roll posted again is out of range.", actorId);
        } catch (IllegalArgumentException e) {
            throw new Rejection(400, e.getMessage(), actorId);
        }
    }

    /**
     * Checks the roll reference of a batch once, before any of its changes: the roll in chat must still show the faces and total
     * the run read. All posted-roll changes of one interaction are one batch and apply in order to that roll.
     */
    static void checkRollReference(JsonNode request, PostedRoll posted, String actorId) {
        if (posted == null) reject(400, "Changes to a roll in chat must name that roll.", actorId);
        ObjectNode reference = object(request.path("roll"), "roll");
        closed(reference, Set.of("id", "ts", "rolls", "total"), Set.of("id", "ts", "rolls", "total"));
        if (!reference.path("rolls").equals(posted.roll().path("rolls")) || !reference.path("total").equals(posted.roll().path("total")))
            reject(409, "The roll changed in chat while this workflow was running. Use the action again on the updated roll.", actorId);
    }

    /**
     * A run's rule as an after-roll rule of the run's source ({@code rules}) that reacts to the roll in chat, as `rollMatches` in
     * runtime.ts selects it: its `on` matches the roll's tags, its `audience` the acting and rolling characters, and its
     * `scope` the weapon identity the host derived for the roll (`RollIdentity`). Conditions stay with the client, under
     * the roll trust boundary.
     */
    private static SourceAutomation.Rule afterRollRule(SourceAutomation.V2 rules,
                                                       PostedRoll posted, String ruleId, String actorId) {
        if (rules == null) reject(403, "Only an automation v2 rule can use a roll in chat this way.", actorId);
        SourceAutomation.Rule rule = null;
        for (SourceAutomation.Rule candidate : rules.rules())
            if (candidate.id().equals(ruleId)) rule = candidate;
        JsonNode trigger = rule == null ? MAPPER.missingNode() : rule.node().path("trigger");
        if (rule == null || !"roll".equals(trigger.path("type").asText()) || !"after".equals(trigger.path("phase").asText()))
            reject(403, "This rule does not react to a roll in chat.", actorId);
        String audience = trigger.path("audience").asText("self");
        if ("self".equals(audience) && !actorId.equals(posted.rollerId()))
            reject(403, "This feature only applies to your own character's roll.", actorId);
        if ("ally".equals(audience) && actorId.equals(posted.rollerId()))
            reject(403, "This feature only applies to another character's roll.", actorId);
        // Audience otherPlayer ("This feature only applies to another player's roll.").
        if ("otherPlayer".equals(audience) && (actorId.equals(posted.rollerId()) || !posted.otherPlayer()))
            reject(403, "This feature only applies to another player's roll.", actorId);
        if (!rollOn(trigger.path("on").asText(""), posted.roll()))
            reject(403, "This rule does not react to this kind of roll.", actorId);
        return rule;
    }

    /** Whether {@code ruleId} is an after-roll roll trigger of {@code rules} (null rules: no). */
    static boolean isAfterRollRule(SourceAutomation.V2 rules, String ruleId) {
        if (rules == null) return false;
        for (SourceAutomation.Rule rule : rules.rules())
            if (rule.id().equals(ruleId)) return "roll".equals(rule.node().path("trigger").path("type").asText())
                    && "after".equals(rule.node().path("trigger").path("phase").asText());
        return false;
    }

    /** Checks the weapon scope and weapon classifiers of a run's rule for its source. */
    private static void checkScope(PostedRoll posted, SourceAutomation.V2 rules, String sourceKey, String ruleId,
                                   String actorId) {
        JsonNode trigger = afterRollRule(rules, posted, ruleId, actorId).node().path("trigger");
        if (!RollIdentity.scopeMatches(trigger.path("scope").asText("any"), posted.identity(), actorId, posted.rollerId(), sourceKey)
                || !RollIdentity.classifiersMatch(trigger.path("weaponClassifiers"), posted.identity()))
            reject(403, "This feature does not apply to the weapon of that roll.", actorId);
    }

    /**
     * Per-roll claims of an after-roll rule, stored on the roll in chat with its other claims (`featureUses`), so they persist
     * with the roll, reach every client in the roll update and survive reconnects: a rule applies at most once per roll by
     * each character unless its trigger is `repeatable`, and a rule in a claim `group` also claims the group (of its source,
     * or of every source of the character with `groupScope: "actor"`). A repeated or duplicate batch is rejected unchanged.
     */
    static void claimRoll(PostedRoll posted, SourceAutomation.V2 rules, String sourceKey, String ruleId,
                          String actorId) {
        checkScope(posted, rules, sourceKey, ruleId, actorId);
        JsonNode trigger = afterRollRule(rules, posted, ruleId, actorId).node().path("trigger");
        ArrayNode uses = posted.roll().withArray("featureUses");
        List<String> claims = new ArrayList<>();
        if (!trigger.path("repeatable").asBoolean(false)) claims.add(ruleClaim(actorId, sourceKey, ruleId));
        if (trigger.path("group").isTextual())
            claims.add(groupClaim(actorId, sourceKey, trigger.path("group").asText(), trigger.path("groupScope").asText("source")));
        for (int i = 0; i < claims.size(); i++)
            for (JsonNode use : uses)
                if (claims.get(i).equals(use.asText()))
                    reject(409, i == 0 && !trigger.path("repeatable").asBoolean(false) ? "This feature was already used on that roll."
                            : "Another choice from this feature was already used on that roll.", actorId);
        if (uses.size() + claims.size() > 1000) reject(400, "That roll holds too many feature claims.", actorId);
        claims.forEach(uses::add);
    }

    /** The claim of one v2 rule on a roll: `<actor>:v2:<source>:<rule>`. */
    private static String ruleClaim(String actorId, String sourceKey, String ruleId) {
        return actorId + ":v2:" + sourceKey + ":" + ruleId;
    }

    /** The claim of a v2 claim group on a roll: `<actor>:v2:<source>:group:<group>`, or `<actor>:v2:group:<group>` for the actor. */
    private static String groupClaim(String actorId, String sourceKey, String group, String scope) {
        return "actor".equals(scope) ? actorId + ":v2:group:" + group : actorId + ":v2:" + sourceKey + ":group:" + group;
    }

    /** Whether a roll trigger's `on` selects the posted roll, as `rollMatches` in runtime.ts does from its tags. */
    static boolean rollOn(String on, JsonNode roll) {
        List<String> tags = List.of(roll.path("source").asText("").split(","));
        String kind = tags.contains("damage") ? "damage" : tags.contains("reaction") ? "reaction" : tags.contains("action") ? "action" : "plain";
        return switch (on) {
            case "any" -> true;
            case "duality" -> kind.equals("action") || kind.equals("reaction");
            case "trait" -> tags.stream().anyMatch(tag -> tag.startsWith("trait:"));
            case "action", "reaction", "damage" -> kind.equals(on);
            default -> on.startsWith("source:") ? tags.contains(on.substring("source:".length())) || tags.contains(on) : tags.contains(on);
        };
    }

    /** A literal number of the step must equal the operation's value; an expression-valued one was bounded by the caller. */
    static boolean literal(JsonNode stepValue, JsonNode opValue) {
        return stepValue.isMissingNode() ? opValue.isMissingNode() : !stepValue.isNumber() || opValue.isNumber()
                && stepValue.asDouble() == opValue.asDouble();
    }

    /** A step of the rule and how many operations it can produce in one run (more than one only inside a `forEach`). */
    record Allowance(JsonNode step, int max) { }

    /**
     * The steps of a rule with their operation allowance: one for a step outside any `forEach`; inside a loop, the loop's
     * `maxIterations` times the enclosing allowance, where a loop over the posted roll's dice or faces runs at most once per
     * die. Collections are expressions, which have no array literals, so no other collection size is known statically.
     */
    static void allowances(JsonNode steps, int multiplier, int dice, List<Allowance> out) {
        if (steps == null || !steps.isArray()) return;
        for (JsonNode step : steps) {
            out.add(new Allowance(step, multiplier));
            if ("forEach".equals(step.path("type").asText())) {
                int iterations = Math.max(0, step.path("maxIterations").asInt());
                String collection = Js.trim(step.path("collection").path("expr").asText(""));
                if (collection.equals("event.roll.dice") || collection.equals("event.roll.faces")) iterations = Math.min(iterations, dice);
                allowances(step.get("steps"), (int) Math.min(MAX_OPERATIONS, (long) multiplier * iterations), dice, out);
            } else for (JsonNode nested : SourceAutomation.nestedSteps(step))
                allowances(nested, multiplier, dice, out);
        }
    }

    /**
     * The step of the workflow rule that allows this change of the roll in chat, counted against its allowance for this
     * batch; rejects when there is none left.
     */
    private static JsonNode authorizingStep(JsonNode op, String type, PostedRoll posted, String source, String workflowSource,
                                            String ruleId, Map<JsonNode, Integer> stepUses, String actorId) {
        SourceAutomation.Rule rule = afterRollRule(posted.rulesOf(source, workflowSource), posted, ruleId, actorId);
        List<Allowance> steps = new ArrayList<>();
        allowances(rule.steps(), 1, posted.roll().path("rolls").size(), steps);
        for (Allowance allowance : steps) {
            JsonNode step = allowance.step();
            if (!type.equals(step.path("type").asText()) || stepUses.getOrDefault(step, 0) >= allowance.max()) continue;
            boolean matches = switch (type) {
                case "dualityDice" -> step.path("operation").equals(op.path("operation"))
                        && (!step.has("die") || step.path("die").equals(op.path("die"))) && literal(step.path("value"), op.path("value"));
                case "rollOutcome" -> step.path("outcome").equals(op.path("outcome"));
                case "rollReward" -> SourceAutomation.isInstead(step);
                case "editDice" -> step.path("operation").equals(op.path("operation"))
                        && step.path("anyPool").asBoolean(false) == op.path("anyPool").asBoolean(false)
                        && (!"set".equals(op.path("operation").asText())
                        || !step.path("value").isNumber() || StreamSupport.stream(op.path("values").spliterator(), false)
                            .allMatch(value -> value.isNumber() && value.asDouble() == step.path("value").asDouble()));
                case "rollModifier" -> literal(step.path("value"), op.path("value"))
                        && step.has("dice") == op.has("dice") && (!step.has("dice")
                            || literal(step.path("dice").path("count"), op.path("dice").path("count"))
                            && literal(step.path("dice").path("sides"), op.path("dice").path("sides"))
                            && literal(step.path("dice").path("bonus"), op.path("dice").path("bonus")));
                case "repostRoll" -> step.path("count").asInt() == op.path("dice").size()
                        && step.path("label").equals(op.path("label")) && step.path("consequence").equals(op.path("consequence"));
                default -> false;
            };
            if (matches) {
                stepUses.merge(step, 1, Integer::sum);
                return step;
            }
        }
        reject(403, "This rule cannot make that change to the roll.", actorId);
        return null;
    }

    static void changePostedRoll(JsonNode op, String type, BatchOpContext c) {
        int from = c.runPosted.size();
        postedRoll(op, type, c.posted, c.request, c.run.source(), c.run.rule(), c.run.label(), c.sourceMetadata, c.stepUses, c.runPosted, c.actorId);
        c.reports.addAll(c.runPosted.subList(from, c.runPosted.size()));
    }

    static void repost(JsonNode op, String type, BatchOpContext c) {
        c.reposted.add(repostRoll(op, c.posted, c.request, c.run, c.sourceMetadata, c.stepUses, c.actorId));
    }
}
