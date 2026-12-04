package dmmt.online;

import dmmt.online.automation.TestTexts;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SourceAutomation;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * G2d: the consequences of an after-roll rule (a resource payment, an item, Fear) commit with the change of the posted
 * roll in one G1 batch, as v1's host applies them while it applies the roll trigger. A batch that cannot apply one of
 * them changes neither the roll nor a sheet nor Fear.
 */
class AutomationBatchPostRollConsequencesTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static ObjectNode json(String text) {
        try { return (ObjectNode) MAPPER.readTree(text); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    private static ObjectNode roll() {
        return json("""
                {"id":7,"ts":70,"type":"roll","kind":"duality","actorId":"hero","fromId":"p1","expression":"1d12+1d12+2",
                 "rolls":[9,4],"total":15,"outcome":"hope","source":"attack,action",
                 "breakdown":[{"label":"Hope die","expression":"1d12","rolls":[9],"total":9},
                              {"label":"Fear die","expression":"1d12","rolls":[4],"total":4},
                              {"label":"Modifier","expression":"2","rolls":[],"total":2}]}""");
    }

    private static ObjectNode sheet() {
        ObjectNode sheet = MAPPER.createObjectNode();
        sheet.putArray("features").addObject().put("instanceId", "f1").put("name", "Trick");
        sheet.withArray("inventory").addObject().put("instanceId", "i1").put("name", "Potion").put("qty", 3);
        sheet.putObject("hope").put("on", 3).put("slots", 6);
        return sheet;
    }

    private static final String SPEND = "{\"type\":\"spend\",\"resource\":{\"resource\":{\"actor\":\"hero\",\"track\":\"hope\"}},"
            + "\"amount\":1,\"before\":3,\"after\":2}";
    private static final String FEAR = "{\"type\":\"changeFear\",\"operation\":\"gain\",\"requested\":2,\"before\":4,\"after\":6}";

    private static String item(int before) {
        return "{\"type\":\"consumeItem\",\"source\":\"i1\",\"amount\":1,\"before\":" + before + ",\"after\":" + (before - 1) + "}";
    }

    private static ObjectNode request(ObjectNode posted, String... operations) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "hero").put("rule", "r").put("label", "Trick");
        request.putObject("source").put("key", "f1").put("name", "Trick");
        ObjectNode sources = request.putObject("sources");
        sources.putObject("f1").putNull("expected").put("kind", "feature").put("name", "Trick");
        sources.putObject("i1").putNull("expected").put("kind", "item").put("name", "Potion");
        for (String operation : operations) request.withArray("operations").add(json(operation));
        ObjectNode reference = request.putObject("roll").put("id", posted.path("id").asLong()).put("ts", posted.path("ts").asLong());
        reference.set("rolls", posted.path("rolls").deepCopy());
        reference.set("total", posted.path("total").deepCopy());
        return request;
    }

    private static final SourceAutomation.V2 RULES = SourceAutomation.of(TestTexts.filled(json("""
            {"rules":[{"id":"r","label":"Trick","trigger":{"type":"roll","phase":"after","on":"any","activation":"optional"},
             "steps":[{"type":"rollModifier","value":2}]}]}"""), "Trick")).v2("classes", "Trick");

    private static final String MODIFIER = "{\"type\":\"rollModifier\",\"source\":\"f1\",\"value\":2}";

    @Test
    void appliesTheRollChangeThePaymentTheItemAndFearInOneBatch() {
        Map<String, ObjectNode> sheets = new LinkedHashMap<>(Map.of("hero", sheet()));
        AutomationBatch.Result result = AutomationBatch.apply(request(roll(), MODIFIER, SPEND, item(3), FEAR), "hero", sheets, 4,
                new AutomationBatch.PostedRoll(roll(), RULES, 100, new Random(1)), Set.of());
        assertEquals(17, result.postedRoll().path("total").asInt());
        assertEquals(6, result.fear());
        assertTrue(result.fearChanged());
        assertTrue(result.changedActors().contains("hero"));
        assertTrue(result.stockChanged().contains("hero"));
        assertEquals(2, sheets.get("hero").path("hope").path("on").asInt());
        assertEquals(2, sheets.get("hero").path("inventory").get(0).path("qty").asInt());
        assertEquals("[\"hero:v2:f1:r\"]", result.postedRoll().path("featureUses").toString());
    }

    @Test
    void aStaleItemOrPaymentRejectsTheWholeBatch() {
        // Task I5: a Fear gain applies to the campaign's live pool (v1's host gave Fear to the pool as it was), so changed Fear no
        // longer rejects the batch (AutomationBatchEffectToggleAndFearTest covers it).
        for (String[] operations : new String[][] {
                {MODIFIER, SPEND, item(5), FEAR}, // the item quantity changed
                {MODIFIER, SPEND.replace("\"before\":3", "\"before\":4"), item(3), FEAR}}) { // Hope changed
            Map<String, ObjectNode> sheets = new LinkedHashMap<>(Map.of("hero", sheet()));
            ObjectNode failed = request(roll(), operations);
            AutomationBatch.PostedRoll stored = new AutomationBatch.PostedRoll(roll(), RULES, 100, new Random(1));
            assertEquals(409, assertThrows(AutomationBatch.Rejection.class,
                    () -> AutomationBatch.apply(failed, "hero", sheets, 4, stored, Set.of())).status());
        }
    }

    @Test
    void aRepeatedDeliveryOfTheSameBatchIsRejectedByTheRollClaim() {
        Map<String, ObjectNode> sheets = new LinkedHashMap<>(Map.of("hero", sheet()));
        AutomationBatch.Result first = AutomationBatch.apply(request(roll(), MODIFIER, SPEND, item(3), FEAR), "hero", sheets, 4,
                new AutomationBatch.PostedRoll(roll(), RULES, 100, new Random(1)), Set.of());
        ObjectNode claimed = first.postedRoll();
        Map<String, ObjectNode> again = new LinkedHashMap<>(Map.of("hero", sheet()));
        ObjectNode repeat = request(claimed, MODIFIER, SPEND, item(3), FEAR);
        assertEquals(409, assertThrows(AutomationBatch.Rejection.class,
                () -> AutomationBatch.apply(repeat, "hero", again, 4,
                        new AutomationBatch.PostedRoll(claimed.deepCopy(), RULES, 100, new Random(1)), Set.of())).status());
        assertFalse(again.get("hero").path("hope").path("on").asInt() != 3, "the repeat paid nothing");
        JsonNode untouched = again.get("hero").path("inventory").get(0);
        assertEquals(3, untouched.path("qty").asInt());
    }
}
