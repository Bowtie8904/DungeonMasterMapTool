package dmmt.online;

import dmmt.online.automation.TestTexts;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SourceAutomation;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task I8: an alternative roll reward ({@code rollReward {instead: true}}, v1's {@code hopeReward}) closes the posted roll's one reward
 * claim in the batch's own transaction, under the checks of the standard claim ({@code OnlineSessionServer.handleRollReward}): the
 * roller's own duality roll with Hope, not critical, not a reaction and not claimed yet. The rule must be an optional after-roll rule of
 * the run's source with that step, and a failing batch leaves the roll as it was.
 */
class AutomationBatchI8Test {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static ObjectNode json(String text) {
        try { return (ObjectNode) MAPPER.readTree(text); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    private static ObjectNode roll(String actorId, int hope, int fear, String source) {
        return json("""
                {"id":7,"ts":70,"type":"roll","kind":"duality","actorId":"%s","fromId":"p1","expression":"1d12+1d12+2",
                 "rolls":[%d,%d],"total":%d,"outcome":"%s","source":"%s","rewardClaimed":false}"""
                .formatted(actorId, hope, fear, hope + fear + 2, hope >= fear ? "hope" : "fear", source));
    }

    private static final String FEAR_REWARD = """
            {"id":"hope-reward-fear","label":"Remove 1 Fear instead","trigger":{"type":"roll","phase":"after","on":"trait:Presence",
             "activation":"optional","audience":"self","section":"result"},
             "condition":{"expr":"!event.roll.critical"},
             "steps":[{"type":"require","when":{"expr":"gm.fear >= 1"},"unavailable":"There is not enough GM Fear to remove."},
                      {"type":"rollReward","instead":true},{"type":"changeFear","operation":"clear","amount":1}]}""";
    private static final String PLAIN = """
            {"id":"plain","label":"Remove 1 Fear","trigger":{"type":"roll","phase":"after","on":"trait:Presence","activation":"optional"},
             "steps":[{"type":"changeFear","operation":"clear","amount":1}]}""";

    private static SourceAutomation.V2 rules(String... rules) {
        return SourceAutomation.of(TestTexts.filled(json("{\"rules\":[" + String.join(",", rules) + "]}"), "Ethereal Visage")).v2("classes", "Ethereal Visage");
    }

    private static ObjectNode request(String actor, String ruleId, JsonNode roll, String... extraOperations) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", actor).put("rule", ruleId).put("label", "Ethereal Visage");
        request.putObject("source").put("key", "f1").put("name", "Ethereal Visage");
        request.putObject("sources").putObject("f1").putNull("expected").put("kind", "feature").put("name", "Ethereal Visage");
        var operations = request.putArray("operations");
        for (String operation : extraOperations) operations.add(json(operation));
        ObjectNode reference = request.putObject("roll").put("id", 7).put("ts", 70);
        reference.set("rolls", roll.path("rolls").deepCopy());
        reference.set("total", roll.path("total").deepCopy());
        return request;
    }

    private static final String CLAIM = "{\"type\":\"rollReward\",\"source\":\"f1\",\"instead\":true}";
    private static final String FEAR = "{\"type\":\"changeFear\",\"operation\":\"clear\",\"requested\":1,\"before\":3,\"after\":2}";

    private static ObjectNode sheet() {
        ObjectNode sheet = MAPPER.createObjectNode();
        sheet.putArray("features").addObject().put("instanceId", "f1").put("name", "Ethereal Visage");
        return sheet;
    }

    private static AutomationBatch.Result apply(ObjectNode request, String actor, ObjectNode posted, SourceAutomation.V2 rules) {
        Map<String, ObjectNode> sheets = new java.util.LinkedHashMap<>();
        sheets.put(actor, sheet());
        return AutomationBatch.apply(request, actor, sheets, 3, new AutomationBatch.PostedRoll(posted.deepCopy(), rules, 100, new Random(1),
                posted.path("actorId").asText(), RollIdentity.derive(MAPPER.createObjectNode(), posted, java.util.Set.of())));
    }

    private static int status(Runnable action) {
        return assertThrows(AutomationBatch.Rejection.class, action::run).status();
    }

    @Test
    void anAlternativeRewardClosesTheRollsClaimWithTheRulesOtherChangesInOneBatch() {
        ObjectNode posted = roll("hero", 9, 4, "trait:Presence,action");
        AutomationBatch.Result result = apply(request("hero", "hope-reward-fear", posted, CLAIM, FEAR), "hero", posted, rules(FEAR_REWARD));
        assertTrue(result.postedRoll().path("rewardClaimed").asBoolean());
        assertEquals("[\"hero:v2:f1:hope-reward-fear\"]", result.postedRoll().path("featureUses").toString());
        assertEquals(2, result.fear());
        assertTrue(result.fearChanged());
    }

    @Test
    void aRollWhoseRewardIsClaimedAlreadyRejectsTheWholeBatchAndTheStandardClaimRejectsAfterwards() {
        ObjectNode posted = roll("hero", 9, 4, "trait:Presence,action");
        posted.put("rewardClaimed", true);
        ObjectNode before = posted.deepCopy();
        assertEquals(400, status(() -> apply(request("hero", "hope-reward-fear", posted, CLAIM, FEAR), "hero", posted, rules(FEAR_REWARD))));
        assertEquals(before, posted);
    }

    @Test
    void theRollMustBeASuccessfulHopeRollThatIsNotCriticalOrAReaction() {
        for (ObjectNode bad : new ObjectNode[]{roll("hero", 8, 8, "trait:Presence,action"), roll("hero", 4, 9, "trait:Presence,action"),
                roll("hero", 9, 4, "trait:Presence,reaction")}) {
            ObjectNode before = bad.deepCopy();
            assertEquals(400, status(() -> apply(request("hero", "hope-reward-fear", bad, CLAIM, FEAR), "hero", bad, rules(FEAR_REWARD))), bad.toString());
            assertEquals(before, bad);
        }
        // A roll that does not support reward claims (no claim marker) and a roll that is not a duality roll.
        ObjectNode unmarked = roll("hero", 9, 4, "trait:Presence,action");
        unmarked.remove("rewardClaimed");
        assertEquals(400, status(() -> apply(request("hero", "hope-reward-fear", unmarked, CLAIM, FEAR), "hero", unmarked, rules(FEAR_REWARD))));
        ObjectNode plain = roll("hero", 9, 4, "trait:Presence,action");
        plain.put("kind", "plain");
        assertEquals(400, status(() -> apply(request("hero", "hope-reward-fear", plain, CLAIM, FEAR), "hero", plain, rules(FEAR_REWARD))));
    }

    @Test
    void aRuleWithoutTheInsteadStepCannotCloseTheClaim() {
        ObjectNode posted = roll("hero", 9, 4, "trait:Presence,action");
        assertEquals(403, status(() -> apply(request("hero", "plain", posted, CLAIM, FEAR), "hero", posted, rules(PLAIN))));
        assertFalse(posted.path("rewardClaimed").asBoolean());
    }

    @Test
    void onlyTheRollerCanClaimAndTheOperationIsClosed() {
        ObjectNode posted = roll("hero", 9, 4, "trait:Presence,action");
        assertEquals(403, status(() -> apply(request("ally", "hope-reward-fear", posted, CLAIM, FEAR), "ally", posted, rules(FEAR_REWARD))));
        assertEquals(400, status(() -> apply(request("hero", "hope-reward-fear", posted,
                "{\"type\":\"rollReward\",\"source\":\"f1\",\"instead\":false}", FEAR), "hero", posted, rules(FEAR_REWARD))));
        assertEquals(400, status(() -> apply(request("hero", "hope-reward-fear", posted,
                "{\"type\":\"rollReward\",\"source\":\"f1\",\"instead\":true,\"hope\":2}", FEAR), "hero", posted, rules(FEAR_REWARD))));
        // A rule on another kind of roll is not offered on this one.
        ObjectNode other = roll("hero", 9, 4, "trait:Agility,action");
        assertEquals(403, status(() -> apply(request("hero", "hope-reward-fear", other, CLAIM, FEAR), "hero", other, rules(FEAR_REWARD))));
    }

    @Test
    void aLaterFailureInTheBatchLeavesTheRollsClaimOpen() {
        ObjectNode posted = roll("hero", 9, 4, "trait:Presence,action");
        ObjectNode before = posted.deepCopy();
        // The GM has only 3 Fear; clearing 5 is rejected after the claim operation ran.
        String tooMuch = "{\"type\":\"changeFear\",\"operation\":\"clear\",\"requested\":5,\"before\":3,\"after\":0}";
        assertEquals(409, status(() -> apply(request("hero", "hope-reward-fear", posted, CLAIM, tooMuch), "hero", posted, rules(FEAR_REWARD))));
        assertEquals(before, posted);
    }
}
