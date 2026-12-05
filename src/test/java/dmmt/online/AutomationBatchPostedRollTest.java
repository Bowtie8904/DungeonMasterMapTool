package dmmt.online;

import dmmt.online.text.TextCatalog;
import dmmt.testkit.Sheets;
import dmmt.online.automation.TestTexts;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SourceAutomation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static dmmt.testkit.Json.obj;

/**
 * Changes of a roll in chat carried by an automation batch. Each change is compared with the same {@link PostedRollEdits} edit
 * applied directly to an identical roll with an identically seeded die roller; the rest covers the authorization, stale and shape
 * checks and the kept/dropped dice decision.
 */
class AutomationBatchPostedRollTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int MAX_DICE = 100;

    /** A Duality attack roll in chat: Hope 9, Fear 4, +2. */
    private static ObjectNode dualityRoll() {
        return obj("""
                {"id":7,"ts":70,"type":"roll","kind":"duality","actorId":"hero","fromId":"p1","expression":"1d12+1d12+2",
                 "rolls":[9,4],"total":15,"outcome":"hope","source":"attack,action",
                 "breakdown":[{"label":"Hope die","expression":"1d12","rolls":[9],"total":9},
                              {"label":"Fear die","expression":"1d12","rolls":[4],"total":4},
                              {"label":"Modifier","expression":"2","rolls":[],"total":2}]}""");
    }

    /** A damage roll in chat whose first entry keeps the highest of two d20: 18 kept, 3 dropped. */
    private static ObjectNode keepRoll() {
        return obj("""
                {"id":8,"ts":80,"type":"roll","kind":"dice","actorId":"hero","fromId":"p1","expression":"2d20kh1+1d6+1",
                 "rolls":[18,3,4],"total":23,"source":"damage",
                 "breakdown":[{"label":"Edge","expression":"2d20kh1","rolls":[18,3],"total":18},
                              {"label":"Damage","expression":"1d6+1","rolls":[4],"total":5}]}""");
    }

    private static String rule(String trigger, String steps) {
        return "{\"rules\":[{\"id\":\"r\",\"label\":\"Trick\",\"trigger\":" + trigger + ",\"steps\":" + steps + "}]}";
    }

    private static final String AFTER = "{\"type\":\"roll\",\"phase\":\"after\",\"on\":\"any\",\"activation\":\"optional\"}";

    private static SourceAutomation.V2 rules(String automation) {
        return SourceAutomation.of(TestTexts.filled(obj(automation), "Trick")).v2("classes", "Trick");
    }

    private static ObjectNode sheet() {
        return Sheets.blank().feature("f1", "Trick").track("hope", 3, 6).build();
    }

    private static ObjectNode request(JsonNode roll, String... operations) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "hero").put("rule", "r").put("label", "Trick");
        request.putObject("source").put("key", "f1").put("name", "Trick");
        request.putObject("sources").putObject("f1").putNull("expected").put("kind", "feature").put("name", "Trick");
        ArrayNode ops = request.putArray("operations");
        for (String op : operations) ops.add(obj(op));
        if (roll != null) {
            ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            reference.set("rolls", roll.path("rolls").deepCopy());
            reference.set("total", roll.path("total").deepCopy());
        }
        return request;
    }

    private static AutomationBatch.Result apply(ObjectNode request, ObjectNode roll, SourceAutomation.V2 rules, long seed) {
        Map<String, ObjectNode> sheets = new java.util.LinkedHashMap<>();
        sheets.put("hero", sheet());
        return AutomationBatch.apply(request, "hero", sheets, 0,
                roll == null ? null : new AutomationBatch.PostedRoll(roll.deepCopy(), rules, MAX_DICE, new Random(seed)), java.util.Set.of());
    }

    /** The roll without the rule's per-roll claims, which a direct edit does not add. */
    private static ObjectNode withoutClaims(ObjectNode roll) {
        ObjectNode copy = roll.deepCopy();
        copy.remove("featureUses");
        return copy;
    }

    private static int status(Runnable action) {
        return assertThrows(AutomationBatch.Rejection.class, action::run).status();
    }

    @Test
    void swapMatchesTheDirectEditAndKeepsTheTotal() {
        ObjectNode direct = dualityRoll();
        List<String> directLines = new ArrayList<>();
        PostedRollEdits.swapDuality(direct, directLines);
        AutomationBatch.Result batch = apply(request(dualityRoll(), "{\"type\":\"dualityDice\",\"source\":\"f1\",\"operation\":\"swap\"}"),
                dualityRoll(), rules(rule(AFTER, "[{\"type\":\"dualityDice\",\"operation\":\"swap\"}]")), 1);
        assertEquals(direct, withoutClaims(batch.postedRoll()));
        assertEquals(List.of(4, 9), List.of(batch.postedRoll().path("rolls").get(0).asInt(), batch.postedRoll().path("rolls").get(1).asInt()));
        assertEquals(15, batch.postedRoll().path("total").asInt());
        assertEquals("fear", batch.postedRoll().path("outcome").asText());
        assertEquals(directLines, batch.reports());
    }

    @Test
    void rerollAndBonusOfADualityDieMatchTheDirectEdit() {
        for (String die : List.of("hope", "fear")) {
            ObjectNode direct = dualityRoll();
            List<String> directLines = new ArrayList<>();
            PostedRollEdits.rerollDualityDie(direct, die, "Trick", MAX_DICE, new Random(42), directLines);
            AutomationBatch.Result batch = apply(request(dualityRoll(), "{\"type\":\"dualityDice\",\"source\":\"f1\",\"operation\":\"reroll\",\"die\":\"" + die + "\"}"),
                    dualityRoll(), rules(rule(AFTER, "[{\"type\":\"dualityDice\",\"operation\":\"reroll\",\"die\":\"" + die + "\"}]")), 42);
            assertEquals(direct, withoutClaims(batch.postedRoll()), die);
            assertEquals(directLines, batch.reports());
        }
        ObjectNode both = dualityRoll();
        Random random = new Random(5);
        PostedRollEdits.rerollDualityDie(both, "hope", "Trick", MAX_DICE, random, new ArrayList<>());
        PostedRollEdits.rerollDualityDie(both, "fear", "Trick", MAX_DICE, random, new ArrayList<>());
        assertEquals(both, withoutClaims(apply(request(dualityRoll(), "{\"type\":\"dualityDice\",\"source\":\"f1\",\"operation\":\"reroll\",\"die\":\"duality\"}"),
                dualityRoll(), rules(rule(AFTER, "[{\"type\":\"dualityDice\",\"operation\":\"reroll\",\"die\":\"duality\"}]")), 5).postedRoll()));

        ObjectNode direct = dualityRoll();
        PostedRollEdits.dualityDieBonus(direct, "fear", 6, "Trick", new ArrayList<>());
        AutomationBatch.Result batch = apply(request(dualityRoll(), "{\"type\":\"dualityDice\",\"source\":\"f1\",\"operation\":\"bonus\",\"die\":\"fear\",\"value\":6}"),
                dualityRoll(), rules(rule(AFTER, "[{\"type\":\"dualityDice\",\"operation\":\"bonus\",\"die\":\"fear\",\"value\":{\"expr\":\"3 * 2\"}}]")), 1);
        assertEquals(direct, withoutClaims(batch.postedRoll()));
        assertEquals(10, batch.postedRoll().path("rolls").get(1).asInt());
        assertEquals(21, batch.postedRoll().path("total").asInt());
        assertEquals("fear", batch.postedRoll().path("outcome").asText());
    }

    @Test
    void modifiersAndOutcomesMatchTheDirectEdits() {
        ObjectNode direct = dualityRoll();
        PostedRollEdits.addDice(direct, "1d6+1", "Trick", MAX_DICE, new Random(3), new ArrayList<>());
        PostedRollEdits.addDice(direct, "2", "Trick", MAX_DICE, new Random(3), new ArrayList<>());
        AutomationBatch.Result batch = apply(request(dualityRoll(),
                        "{\"type\":\"rollModifier\",\"source\":\"f1\",\"value\":2,\"dice\":{\"count\":1,\"sides\":6,\"bonus\":1}}"),
                dualityRoll(), rules(rule(AFTER, "[{\"type\":\"rollModifier\",\"value\":2,\"dice\":{\"count\":1,\"sides\":6,\"bonus\":1}}]")), 3);
        assertEquals(direct, withoutClaims(batch.postedRoll()));

        AutomationBatch.Result outcome = apply(request(dualityRoll(), "{\"type\":\"rollOutcome\",\"source\":\"f1\",\"outcome\":\"fear\"}"),
                dualityRoll(), rules(rule(AFTER, "[{\"type\":\"rollOutcome\",\"outcome\":\"fear\"}]")), 1);
        assertEquals("fear", outcome.postedRoll().path("outcome").asText());
        assertEquals(dualityRoll().path("rolls"), outcome.postedRoll().path("rolls"));
        assertEquals(List.of(TextCatalog.sharedText("roll.edit.outcome.fear")), outcome.reports());
    }

    @Test
    void editsDerivesKeptDiceFromTheExpressionAfterTheEdit() {
        String edit = rule("{\"type\":\"roll\",\"phase\":\"after\",\"on\":\"damage\",\"activation\":\"optional\"}",
                "[{\"type\":\"editDice\",\"roll\":{\"expr\":\"event.roll\"},\"operation\":\"set\",\"where\":{\"expr\":\"die.kept\"},\"value\":2}]");
        // Setting the kept 18 to 2 makes the dropped 3 the kept die: the entry and the roll total follow the new faces.
        AutomationBatch.Result set = apply(request(keepRoll(), "{\"type\":\"editDice\",\"source\":\"f1\",\"from\":\"event-roll\",\"operation\":\"set\",\"dice\":[0],\"values\":[2]}"),
                keepRoll(), rules(edit), 1);
        assertEquals(List.of(2, 3, 4), faces(set.postedRoll()));
        assertEquals(3, set.postedRoll().path("breakdown").get(0).path("total").asInt());
        assertEquals(8, set.postedRoll().path("total").asInt());
        assertEquals(List.of(TextCatalog.sharedText("roll.edit.die.set", Map.of("index", 1, "before", 18, "after", 2)),
                TextCatalog.sharedText("report.rollTotal", Map.of("before", 23, "after", 8))), set.reports());

        // A dropped die can be edited; it changes the total only if it becomes kept.
        String reroll = edit.replace("\"set\"", "\"reroll\"").replace(",\"value\":2", "");
        ObjectNode direct = keepRoll();
        int delta = PostedRollEdits.editDice(direct, List.of(1), "reroll", List.of(), "Trick", false, MAX_DICE, new Random(11),
                new ArrayList<>(), detail -> true);
        direct.put("total", 23 + delta);
        AutomationBatch.Result dropped = apply(request(keepRoll(), "{\"type\":\"editDice\",\"source\":\"f1\",\"from\":\"event-roll\",\"operation\":\"reroll\",\"dice\":[1]}"),
                keepRoll(), rules(reroll), 11);
        assertEquals(direct, withoutClaims(dropped.postedRoll()));
        int rerolled = faces(dropped.postedRoll()).get(1);
        assertEquals(Math.max(18, rerolled) + 5, dropped.postedRoll().path("total").asInt());

        String doubled = edit.replace("\"set\"", "\"double\"").replace(",\"value\":2", "");
        AutomationBatch.Result twice = apply(request(keepRoll(), "{\"type\":\"editDice\",\"source\":\"f1\",\"from\":\"event-roll\",\"operation\":\"double\",\"dice\":[2]}"),
                keepRoll(), rules(doubled), 1);
        assertEquals(27, twice.postedRoll().path("total").asInt());
        assertEquals(9, twice.postedRoll().path("breakdown").get(1).path("total").asInt());
    }

    private static List<Integer> faces(JsonNode roll) {
        List<Integer> out = new ArrayList<>();
        roll.path("rolls").forEach(value -> out.add(value.asInt()));
        return out;
    }

    @Test
    void rejectsChangesTheRuleDoesNotMakeOrThatAreStaleOrMalformed() {
        SourceAutomation.V2 swap = rules(rule(AFTER, "[{\"type\":\"dualityDice\",\"operation\":\"swap\"}]"));
        String swapOp = "{\"type\":\"dualityDice\",\"source\":\"f1\",\"operation\":\"swap\"}";
        assertEquals(400, status(() -> apply(request(null, swapOp), dualityRoll(), swap, 1)));
        assertEquals(400, status(() -> apply(request(dualityRoll(), swapOp), null, swap, 1)));
        assertEquals(403, status(() -> apply(request(dualityRoll(), swapOp), dualityRoll(), null, 1)));
        ObjectNode stale = dualityRoll();
        stale.withArray("rolls").set(0, MAPPER.getNodeFactory().numberNode(8));
        assertEquals(409, status(() -> apply(request(stale, swapOp), dualityRoll(), swap, 1)));
        assertEquals(403, status(() -> apply(request(dualityRoll(), "{\"type\":\"dualityDice\",\"source\":\"f1\",\"operation\":\"reroll\",\"die\":\"hope\"}"),
                dualityRoll(), swap, 1)));
        assertEquals(403, status(() -> apply(request(dualityRoll(), swapOp), dualityRoll(),
                rules(rule("{\"type\":\"roll\",\"phase\":\"before\",\"on\":\"action\",\"activation\":\"optional\"}", "[{\"type\":\"rollModifier\",\"value\":1}]")), 1)));
        assertEquals(403, status(() -> apply(request(dualityRoll(), swapOp), dualityRoll(),
                rules(rule("{\"type\":\"roll\",\"phase\":\"after\",\"on\":\"any\",\"activation\":\"optional\",\"audience\":\"ally\"}",
                        "[{\"type\":\"dualityDice\",\"operation\":\"swap\"}]")), 1)));
        ObjectNode otherSource = request(dualityRoll(), swapOp.replace("\"f1\"", "\"f2\""));
        assertEquals(400, status(() -> apply(otherSource, dualityRoll(), swap, 1)));
        SourceAutomation.V2 repeat = rules(rule(AFTER, "[{\"type\":\"dualityDice\",\"operation\":\"repeat\",\"die\":\"duality\"}]"));
        assertEquals(400, status(() -> apply(request(dualityRoll(), "{\"type\":\"dualityDice\",\"source\":\"f1\",\"operation\":\"repeat\",\"die\":\"duality\"}"),
                dualityRoll(), repeat, 1)));
        SourceAutomation.V2 edit = rules(rule(AFTER, "[{\"type\":\"editDice\",\"roll\":{\"expr\":\"event.roll\"},\"operation\":\"reroll\",\"where\":true}]"));
        assertEquals(400, status(() -> apply(request(dualityRoll(), "{\"type\":\"editDice\",\"source\":\"f1\",\"from\":\"event-roll\",\"operation\":\"reroll\",\"dice\":[0]}"),
                dualityRoll(), edit, 1)));
        assertEquals(400, status(() -> apply(request(keepRoll(), "{\"type\":\"editDice\",\"source\":\"f1\",\"from\":\"event-roll\",\"operation\":\"reroll\",\"dice\":[3]}"),
                keepRoll(), edit, 1)));
        // A roll reference without a change of that roll only claims the rule on that roll.
        assertEquals("[\"hero:v2:f1:r\"]", apply(request(dualityRoll(),
                "{\"type\":\"report\",\"source\":\"f1\",\"text\":\"Hi\"}"), dualityRoll(), swap, 1).postedRoll().path("featureUses").toString());
        // A swap of matching dice has no effect: the host reports it.
        ObjectNode matching = dualityRoll();
        matching.withArray("rolls").set(1, MAPPER.getNodeFactory().numberNode(9));
        assertThrows(IllegalArgumentException.class, () -> apply(request(matching, swapOp), matching, swap, 1));
    }

    @Test
    void appliesSeveralChangesOfOneBatchInOrderAgainstOneStaleCheck() {
        ObjectNode direct = dualityRoll();
        Random random = new Random(9);
        PostedRollEdits.rerollDualityDie(direct, "hope", "Trick", MAX_DICE, random, new ArrayList<>());
        PostedRollEdits.addDice(direct, "1", "Trick", MAX_DICE, random, new ArrayList<>());
        PostedRollEdits.addDice(direct, "1d4", "Trick", MAX_DICE, random, new ArrayList<>());
        AutomationBatch.Result batch = apply(request(dualityRoll(),
                        "{\"type\":\"dualityDice\",\"source\":\"f1\",\"operation\":\"reroll\",\"die\":\"hope\"}",
                        "{\"type\":\"rollModifier\",\"source\":\"f1\",\"value\":1}",
                        "{\"type\":\"rollModifier\",\"source\":\"f1\",\"dice\":{\"count\":1,\"sides\":4}}"),
                dualityRoll(), rules(rule(AFTER, "[{\"type\":\"dualityDice\",\"operation\":\"reroll\",\"die\":\"hope\"},"
                        + "{\"type\":\"rollModifier\",\"value\":1},{\"type\":\"branch\",\"condition\":true,"
                        + "\"then\":[{\"type\":\"rollModifier\",\"dice\":{\"count\":{\"expr\":\"actor.level\"},\"sides\":4}}]}]")), 9);
        assertEquals(direct, withoutClaims(batch.postedRoll()));
        assertEquals(dualityRoll().path("rolls").size() + 1, batch.postedRoll().path("rolls").size());
    }

    /** Hope 9, Fear 4, +2, and a Help Ally pool: the kept Advantage d6 (4) and the dropped helper d6 (2), stored by refreshPool. */
    private static ObjectNode helpAllyRoll() {
        ObjectNode roll = obj("""
                {"id":9,"ts":90,"type":"roll","kind":"duality","actorId":"hero","fromId":"p1","expression":"1d12+1d12+2+1d6+1d6",
                 "rolls":[9,4,4,2],"total":19,"outcome":"hope","source":"action,trait:Agility",
                 "helpAlly":{"highest":4,"helpers":1,"sourceKeys":["effect:help"],"labels":["Help - Ally"]},
                 "breakdown":[{"label":"Hope die","expression":"1d12","rolls":[9],"total":9},
                              {"label":"Fear die","expression":"1d12","rolls":[4],"total":4},
                              {"label":"Modifier","expression":"2","rolls":[],"total":2},
                              {"label":"Advantage","expression":"1d6","rolls":[4],"total":4,"dropped":[]},
                              {"label":"Help - Ally","expression":"1d6","rolls":[2],"total":0,"dropped":[0]}]}""");
        // The roll's own advantage die carries the shared advantage label of the texts in use.
        ((ObjectNode) roll.path("breakdown").get(3)).put("label", TextCatalog.sharedText("roll.breakdown.advantage"));
        return roll;
    }

    @Test
    void editsOfAHelpAllyPoolKeepOnlyTheHighestDie() {
        String reroll = rule(AFTER, "[{\"type\":\"editDice\",\"roll\":{\"expr\":\"event.roll\"},\"operation\":\"reroll\",\"where\":true}]");
        for (long seed = 0; seed < 12; seed++) {
            ObjectNode direct = helpAllyRoll();
            int delta = PostedRollEdits.editDice(direct, List.of(3), "reroll", List.of(), "Trick", false, MAX_DICE, new Random(seed),
                    new ArrayList<>(), detail -> true);
            direct.put("total", 19 + delta);
            HelpAllyRules.refreshPool(direct);
            AutomationBatch.Result batch = apply(request(helpAllyRoll(),
                    "{\"type\":\"editDice\",\"source\":\"f1\",\"from\":\"event-roll\",\"operation\":\"reroll\",\"dice\":[3]}"), helpAllyRoll(), rules(reroll), seed);
            assertEquals(direct, withoutClaims(batch.postedRoll()));
            int helper = faces(batch.postedRoll()).get(3);
            assertEquals(15 + Math.max(4, helper), batch.postedRoll().path("total").asInt(), "seed " + seed);
            assertEquals(Math.max(4, helper), batch.postedRoll().path("helpAlly").path("highest").asInt());
        }
        // The dropped helper die set from 2 to 5 becomes the kept one: +1, not +3 with both dice counted.
        String set = rule(AFTER, "[{\"type\":\"editDice\",\"roll\":{\"expr\":\"event.roll\"},\"operation\":\"set\",\"where\":true,\"value\":5}]");
        AutomationBatch.Result raised = apply(request(helpAllyRoll(),
                "{\"type\":\"editDice\",\"source\":\"f1\",\"from\":\"event-roll\",\"operation\":\"set\",\"dice\":[3],\"values\":[5]}"), helpAllyRoll(), rules(set), 1);
        assertEquals(20, raised.postedRoll().path("total").asInt());
        assertEquals(0, raised.postedRoll().path("breakdown").get(3).path("total").asInt());
        assertEquals("[0]", raised.postedRoll().path("breakdown").get(3).path("dropped").toString());
        assertEquals("[]", raised.postedRoll().path("breakdown").get(4).path("dropped").toString());
    }

    @Test
    void requiresTheStepLiteralsAndTheRuleRollKind() {
        String modifier = rule(AFTER, "[{\"type\":\"rollModifier\",\"dice\":{\"count\":1,\"sides\":6}}]");
        assertEquals(403, status(() -> apply(request(dualityRoll(), "{\"type\":\"rollModifier\",\"source\":\"f1\",\"dice\":{\"count\":50,\"sides\":6}}"),
                dualityRoll(), rules(modifier), 1)));
        assertEquals(403, status(() -> apply(request(dualityRoll(), "{\"type\":\"rollModifier\",\"source\":\"f1\",\"dice\":{\"count\":1,\"sides\":20}}"),
                dualityRoll(), rules(modifier), 1)));
        assertEquals(403, status(() -> apply(request(dualityRoll(), "{\"type\":\"rollModifier\",\"source\":\"f1\",\"value\":3,\"dice\":{\"count\":1,\"sides\":6}}"),
                dualityRoll(), rules(modifier), 1)));
        assertEquals(403, status(() -> apply(request(dualityRoll(), "{\"type\":\"dualityDice\",\"source\":\"f1\",\"operation\":\"bonus\",\"die\":\"hope\",\"value\":9}"),
                dualityRoll(), rules(rule(AFTER, "[{\"type\":\"dualityDice\",\"operation\":\"bonus\",\"die\":\"hope\",\"value\":3}]")), 1)));
        String set = rule("{\"type\":\"roll\",\"phase\":\"after\",\"on\":\"damage\",\"activation\":\"optional\"}",
                "[{\"type\":\"editDice\",\"roll\":{\"expr\":\"event.roll\"},\"operation\":\"set\",\"where\":true,\"value\":2}]");
        assertEquals(403, status(() -> apply(request(keepRoll(), "{\"type\":\"editDice\",\"source\":\"f1\",\"from\":\"event-roll\",\"operation\":\"set\",\"dice\":[0],\"values\":[20]}"),
                keepRoll(), rules(set), 1)));
        // An expression-valued count is bounded by the host's dice limit.
        String counted = rule(AFTER, "[{\"type\":\"rollModifier\",\"dice\":{\"count\":{\"expr\":\"actor.level\"},\"sides\":6}}]");
        assertEquals(400, status(() -> apply(request(dualityRoll(), "{\"type\":\"rollModifier\",\"source\":\"f1\",\"dice\":{\"count\":" + (MAX_DICE + 1) + ",\"sides\":6}}"),
                dualityRoll(), rules(counted), 1)));
        // A damage-only rule cannot change an action roll.
        String damageSwap = rule("{\"type\":\"roll\",\"phase\":\"after\",\"on\":\"damage\",\"activation\":\"optional\"}",
                "[{\"type\":\"rollModifier\",\"value\":1}]");
        assertEquals(403, status(() -> apply(request(dualityRoll(), "{\"type\":\"rollModifier\",\"source\":\"f1\",\"value\":1}"), dualityRoll(), rules(damageSwap), 1)));
        assertEquals(24, apply(request(keepRoll(), "{\"type\":\"rollModifier\",\"source\":\"f1\",\"value\":1}"), keepRoll(), rules(damageSwap), 1)
                .postedRoll().path("total").asInt());
    }

    @Test
    void editsOnlyTheDiceTheRollOffers() {
        String doubled = rule(AFTER, "[{\"type\":\"editDice\",\"roll\":{\"expr\":\"event.roll\"},\"operation\":\"double\",\"where\":true}]");
        assertEquals(400, status(() -> apply(request(keepRoll(), "{\"type\":\"editDice\",\"source\":\"f1\",\"from\":\"event-roll\",\"operation\":\"double\",\"dice\":[0,1]}"),
                keepRoll(), rules(doubled), 1)));
        ObjectNode combo = obj("""
                {"id":10,"ts":100,"type":"roll","kind":"dice","actorId":"hero","fromId":"p1","expression":"1d8+2d6","rolls":[5,3,1],"total":9,
                 "source":"damage","breakdown":[{"label":"Damage","expression":"1d8","rolls":[5],"total":5},
                 {"label":"Combo Strike (d6)","expression":"2d6","rolls":[3,1],"total":4}]}""");
        String reroll = rule(AFTER, "[{\"type\":\"editDice\",\"roll\":{\"expr\":\"event.roll\"},\"operation\":\"reroll\",\"where\":true}]");
        IllegalArgumentException comboError = assertThrows(IllegalArgumentException.class, () -> apply(request(combo,
                "{\"type\":\"editDice\",\"source\":\"f1\",\"from\":\"event-roll\",\"operation\":\"reroll\",\"dice\":[1]}"), combo, rules(reroll), 1));
        assertEquals("Combo Dice cannot be modified.", comboError.getMessage());
        ObjectNode subtracted = obj("""
                {"id":11,"ts":110,"type":"roll","kind":"duality","actorId":"hero","fromId":"p1","expression":"1d12+1d12-1d6","rolls":[9,4,3],"total":10,
                 "outcome":"hope","source":"action","breakdown":[{"label":"Hope die","expression":"1d12","rolls":[9],"total":9},
                 {"label":"Fear die","expression":"1d12","rolls":[4],"total":4},{"label":"Disadvantage","expression":"-1d6","rolls":[-3],"total":-3}]}""");
        subtracted.withArray("rolls").set(2, MAPPER.getNodeFactory().numberNode(-3));
        assertThrows(IllegalArgumentException.class, () -> apply(request(subtracted,
                "{\"type\":\"editDice\",\"source\":\"f1\",\"from\":\"event-roll\",\"operation\":\"reroll\",\"dice\":[2]}"), subtracted, rules(reroll), 1));
        // A face the formula does not account for is a clear error, not a crash.
        ObjectNode short_ = keepRoll();
        ((ObjectNode) short_.path("breakdown").get(0)).put("expression", "1d20");
        String set = rule(AFTER, "[{\"type\":\"editDice\",\"roll\":{\"expr\":\"event.roll\"},\"operation\":\"set\",\"where\":true,\"value\":2}]");
        assertThrows(IllegalArgumentException.class, () -> apply(request(short_,
                "{\"type\":\"editDice\",\"source\":\"f1\",\"from\":\"event-roll\",\"operation\":\"set\",\"dice\":[1],\"values\":[2]}"), short_, rules(set), 1));
        ObjectNode huge = dualityRoll().put("total", Integer.MAX_VALUE);
        assertEquals(400, status(() -> apply(request(huge, "{\"type\":\"rollModifier\",\"source\":\"f1\",\"value\":1}"), huge,
                rules(rule(AFTER, "[{\"type\":\"rollModifier\",\"value\":1}]")), 1)));
    }

    @Test
    void eachStepAuthorizesOnlyTheOperationsOneRunCanProduce() {
        String once = "{\"type\":\"rollModifier\",\"source\":\"f1\",\"value\":1}";
        // A step outside a loop, even in a branch the client may not have taken, allows one operation per batch.
        SourceAutomation.V2 branched = rules(rule(AFTER, "[{\"type\":\"branch\",\"condition\":false,\"then\":[{\"type\":\"rollModifier\",\"value\":1}]}]"));
        assertEquals(16, apply(request(dualityRoll(), once), dualityRoll(), branched, 1).postedRoll().path("total").asInt());
        assertEquals(403, status(() -> apply(request(dualityRoll(), once, once), dualityRoll(), branched, 1)));
        String[] inflated = new String[1000];
        java.util.Arrays.fill(inflated, once);
        assertEquals(403, status(() -> apply(request(dualityRoll(), inflated), dualityRoll(), branched, 1)));
        // A loop over the posted roll's dice allows one operation per die (three here), whatever its maxIterations.
        SourceAutomation.V2 perDie = rules(rule("{\"type\":\"roll\",\"phase\":\"after\",\"on\":\"damage\",\"activation\":\"optional\"}",
                "[{\"type\":\"forEach\",\"collection\":{\"expr\":\"event.roll.dice\"},\"item\":\"d\",\"maxIterations\":100,"
                        + "\"steps\":[{\"type\":\"rollModifier\",\"value\":1}]}]"));
        assertEquals(26, apply(request(keepRoll(), once, once, once), keepRoll(), perDie, 1).postedRoll().path("total").asInt());
        assertEquals(403, status(() -> apply(request(keepRoll(), once, once, once, once), keepRoll(), perDie, 1)));
        // Another loop is bounded by its maxIterations.
        SourceAutomation.V2 looped = rules(rule(AFTER, "[{\"type\":\"forEach\",\"collection\":{\"expr\":\"event.roll.tags\"},\"item\":\"t\","
                + "\"maxIterations\":2,\"steps\":[{\"type\":\"rollModifier\",\"value\":1}]}]"));
        assertEquals(17, apply(request(dualityRoll(), once, once), dualityRoll(), looped, 1).postedRoll().path("total").asInt());
        assertEquals(403, status(() -> apply(request(dualityRoll(), once, once, once), dualityRoll(), looped, 1)));
    }

    @Test
    void choosesTheSetStepWhoseLiteralMatches() {
        String rules = rule("{\"type\":\"roll\",\"phase\":\"after\",\"on\":\"damage\",\"activation\":\"optional\"}",
                "[{\"type\":\"editDice\",\"roll\":{\"expr\":\"event.roll\"},\"operation\":\"set\",\"where\":{\"expr\":\"die.face == 4\"},\"value\":1},"
                        + "{\"type\":\"editDice\",\"roll\":{\"expr\":\"event.roll\"},\"operation\":\"set\",\"where\":{\"expr\":\"die.face == 3\"},\"value\":6}]");
        AutomationBatch.Result result = apply(request(keepRoll(),
                        "{\"type\":\"editDice\",\"source\":\"f1\",\"from\":\"event-roll\",\"operation\":\"set\",\"dice\":[1],\"values\":[6]}",
                        "{\"type\":\"editDice\",\"source\":\"f1\",\"from\":\"event-roll\",\"operation\":\"set\",\"dice\":[2],\"values\":[1]}"),
                keepRoll(), rules(rules), 1);
        assertEquals(List.of(18, 6, 1), faces(result.postedRoll()));
        String mixed = rules.replace("\"value\":6}", "\"value\":{\"expr\":\"die.sides\"}}");
        assertEquals(List.of(18, 3, 1), faces(apply(request(keepRoll(),
                "{\"type\":\"editDice\",\"source\":\"f1\",\"from\":\"event-roll\",\"operation\":\"set\",\"dice\":[2],\"values\":[1]}"), keepRoll(), rules(mixed), 1).postedRoll()));
    }

    @Test
    void doublesAnEditIntoAFeatureDoublingEntry() {
        ObjectNode smite = obj("""
                {"id":12,"ts":120,"type":"roll","kind":"dice","actorId":"hero","fromId":"p1","expression":"(2d6+3)*2","rolls":[2,5],"total":20,
                 "source":"damage","breakdown":[{"label":"Weapon","expression":"2d6+3","rolls":[2,5],"total":10},
                 {"label":"Smite","expression":"10","rolls":[],"total":10}]}""");
        ObjectNode direct = smite.deepCopy();
        int delta = PostedRollEdits.editDice(direct, List.of(0), "set", List.of(6), "Trick", false, MAX_DICE, new Random(1),
                new ArrayList<>(), detail -> true);
        direct.put("total", 20 + PostedRollEdits.doubleIntoDoublingEntry(direct, delta));
        String set = rule("{\"type\":\"roll\",\"phase\":\"after\",\"on\":\"damage\",\"activation\":\"optional\"}",
                "[{\"type\":\"editDice\",\"roll\":{\"expr\":\"event.roll\"},\"operation\":\"set\",\"where\":true,\"value\":6}]");
        AutomationBatch.Result batch = apply(request(smite,
                "{\"type\":\"editDice\",\"source\":\"f1\",\"from\":\"event-roll\",\"operation\":\"set\",\"dice\":[0],\"values\":[6]}"), smite, rules(set), 1);
        assertEquals(direct, withoutClaims(batch.postedRoll()));
        assertEquals(28, batch.postedRoll().path("total").asInt());
        assertEquals(14, batch.postedRoll().path("breakdown").get(1).path("total").asInt());
    }

    @Test
    void keepsBatchesWithoutARollUnchanged() {
        AutomationBatch.Result result = apply(request(null, "{\"type\":\"report\",\"source\":\"f1\",\"text\":\"Hi\"}"), null, null, 1);
        assertNull(result.postedRoll());
        assertTrue(result.reports().contains("Hi"));
    }
    /** The automatic triggers of one roll, two rules of two sources, change the roll in one batch with per-run authorization. */
    @Test
    void runsOfSeveralSourcesChangeOneRollInOneBatch() {
        ObjectNode request = request(dualityRoll(),
                "{\"type\":\"dualityDice\",\"source\":\"f1\",\"operation\":\"bonus\",\"die\":\"hope\",\"value\":1}",
                "{\"type\":\"rollModifier\",\"source\":\"f2\",\"value\":2}");
        ((ObjectNode) request.path("sources")).putObject("f2").putNull("expected").put("kind", "feature").put("name", "Ward");
        ArrayNode runs = request.putArray("runs");
        runs.addObject().put("source", "f1").put("rule", "r").put("operations", 1).put("label", "Trick");
        runs.addObject().put("source", "f2").put("rule", "w").put("operations", 1).put("label", "Ward");
        SourceAutomation.V2 trick = rules(rule(AFTER, "[{\"type\":\"dualityDice\",\"operation\":\"bonus\",\"die\":\"hope\",\"value\":1}]"));
        SourceAutomation.V2 ward = SourceAutomation.of(TestTexts.filled(obj("{\"rules\":[{\"id\":\"w\",\"label\":\"Ward\",\"trigger\":" + AFTER
                + ",\"steps\":[{\"type\":\"rollModifier\",\"value\":2}]}]}"), "Ward")).v2("classes", "Ward");
        java.util.function.Function<ObjectNode, AutomationBatch.Result> apply = batch -> {
            Map<String, ObjectNode> sheets = new java.util.LinkedHashMap<>();
            ObjectNode sheet = sheet();
            ((ArrayNode) sheet.path("features")).addObject().put("instanceId", "f2").put("name", "Ward");
            sheets.put("hero", sheet);
            return AutomationBatch.apply(batch, "hero", sheets, 0, new AutomationBatch.PostedRoll(dualityRoll(), trick, MAX_DICE,
                    new Random(1), key -> key.equals("f2") ? ward : null), java.util.Set.of());
        };
        AutomationBatch.Result result = apply.apply(request);
        assertEquals(10, result.postedRoll().path("rolls").get(0).asInt());
        assertEquals(18, result.postedRoll().path("total").asInt());
        // The host's lines about the roll are kept per run, for the report of the run that made them.
        assertEquals(2, result.postedReports().size());
        assertTrue(!result.postedReports().get(0).isEmpty() && !result.postedReports().get(1).isEmpty());
        assertTrue(result.postedReports().get(1).stream().noneMatch(line -> result.postedReports().get(0).contains(line)));

        // Without runs the whole batch is the Trick run, which cannot authorize Ward's change.
        ObjectNode single = request.deepCopy();
        single.remove("runs");
        assertEquals(400, status(() -> apply.apply(single)));
        // Each run's change is checked against its own rule and source.
        ObjectNode swapped = request.deepCopy();
        ((ObjectNode) swapped.path("runs").get(1)).put("rule", "r");
        assertEquals(403, status(() -> apply.apply(swapped)));
        ObjectNode uncovered = request.deepCopy();
        ((ObjectNode) uncovered.path("runs").get(1)).put("operations", 2);
        assertEquals(400, status(() -> apply.apply(uncovered)));
        ObjectNode notFirst = request.deepCopy();
        ((ObjectNode) notFirst.path("runs").get(0)).put("rule", "w");
        assertEquals(400, status(() -> apply.apply(notFirst)));
    }
    /** A source read afresh on every call, as the catalog hands out a deep copy: allowances must still add up per batch. */
    @Test
    void stepAllowancesAccumulateForARunSourceReadAsAFreshCopy() {
        String wardAutomation = "{\"rules\":[{\"id\":\"w\",\"label\":\"Ward\",\"trigger\":" + AFTER
                + ",\"steps\":[{\"type\":\"rollModifier\",\"value\":3}]}]}";
        int[] reads = {0};
        java.util.function.Function<String, SourceAutomation.V2> catalog = key -> {
            reads[0]++;
            return key.equals("f2") ? SourceAutomation.of(TestTexts.filled(obj(wardAutomation), "Ward")).v2("classes", "Ward") : null;
        };
        SourceAutomation.V2 trick = rules(rule(AFTER, "[{\"type\":\"dualityDice\",\"operation\":\"bonus\",\"die\":\"hope\",\"value\":1}]"));
        java.util.function.BiFunction<Integer, int[], ObjectNode> batch = (count, layout) -> {
            String[] ops = new String[count];
            java.util.Arrays.fill(ops, "{\"type\":\"rollModifier\",\"source\":\"f2\",\"value\":3}");
            ObjectNode request = request(dualityRoll(), ops);
            ((ObjectNode) request.path("sources")).putObject("f2").putNull("expected").put("kind", "feature").put("name", "Ward");
            ArrayNode runs = request.putArray("runs");
            runs.addObject().put("source", "f1").put("rule", "r").put("operations", 0);
            for (int size : layout) runs.addObject().put("source", "f2").put("rule", "w").put("operations", size);
            return request;
        };
        java.util.function.Function<ObjectNode, AutomationBatch.Result> apply = request -> {
            Map<String, ObjectNode> sheets = new java.util.LinkedHashMap<>();
            ObjectNode sheet = sheet();
            ((ArrayNode) sheet.path("features")).addObject().put("instanceId", "f2").put("name", "Ward");
            sheets.put("hero", sheet);
            return AutomationBatch.apply(request, "hero", sheets, 0, new AutomationBatch.PostedRoll(dualityRoll(), trick, MAX_DICE,
                    new Random(1), catalog), java.util.Set.of());
        };
        assertEquals(18, apply.apply(batch.apply(1, new int[]{1})).postedRoll().path("total").asInt());
        // Many uses of a one-use step in one run, or spread over repeated runs of the same rule, are refused.
        reads[0] = 0;
        assertEquals(403, status(() -> apply.apply(batch.apply(200, new int[]{200}))));
        assertEquals(1, reads[0], "The run's source is read once per batch");
        // Repeated runs of the same after-roll rule are refused first by its per-roll claim (409).
        assertEquals(409, status(() -> apply.apply(batch.apply(3, new int[]{1, 1, 1}))));
    }
}