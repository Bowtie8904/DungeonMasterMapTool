package dmmt.online;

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

/**
 * G2e: the after-roll extra Duality die (v1 extraHopeDie), the report follow-up the host attaches as actionFollowUp (v1
 * followUpAction and chatDamage), and the option tag the host keeps on a roll option's breakdown entry (v1 expendOn).
 */
class AutomationBatchG2eTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int MAX_DICE = 100;

    private static ObjectNode json(String text) {
        try { return (ObjectNode) MAPPER.readTree(text); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    private static ObjectNode dualityRoll(int hope) {
        return json("""
                {"id":7,"ts":70,"type":"roll","kind":"duality","actorId":"hero","fromId":"p1","expression":"1d12+1d12+2",
                 "rolls":[%d,6],"total":%d,"outcome":"%s","source":"action,trait:Instinct",
                 "breakdown":[{"label":"Hope die","expression":"1d12","rolls":[%d],"total":%d},
                              {"label":"Fear die","expression":"1d12","rolls":[6],"total":6},
                              {"label":"Modifier","expression":"2","rolls":[],"total":2}]}""".formatted(hope, hope + 8, hope > 6 ? "hope" : "fear", hope, hope));
    }

    /** v1's applyExtraHopeDie as it was before G2e moved it into PostedRollEdits, for parity. */
    private static void legacyExtraHopeDie(ObjectNode roll, String label, Random random, List<String> lines) {
        ArrayNode values = roll.withArray("rolls");
        int sides = roll.path("expression").asText().startsWith("1d20+") ? 20 : 12;
        int previous = values.get(0).asInt();
        int extra = DiceRoller.roll("1d" + sides, MAX_DICE, random).total();
        if (extra > previous) {
            int delta = extra - previous;
            values.set(0, MAPPER.getNodeFactory().numberNode(extra));
            roll.put("total", Math.addExact(roll.path("total").asInt(), delta));
            for (JsonNode raw : roll.path("breakdown")) {
                if (raw instanceof ObjectNode detail && detail.path("rolls").size() > 0) {
                    ((ArrayNode) detail.path("rolls")).set(0, MAPPER.getNodeFactory().numberNode(extra));
                    detail.put("total", detail.path("total").asInt() + delta);
                    detail.withArray("notes").addObject().put("label", label)
                            .put("impact", "Extra Hope die " + extra + " replaced Hope die " + previous);
                    break;
                }
            }
            int fear = values.get(1).asInt();
            if (extra == fear) roll.remove("outcome");
            else roll.put("outcome", extra > fear ? "hope" : "fear");
            lines.add(label + ": extra Hope die " + extra + " beats " + previous + ". Hope die is now " + extra + ".");
        } else lines.add(label + ": extra Hope die " + extra + " does not beat " + previous + ". Hope die stays " + previous + ".");
    }

    private static final String AFTER = "{\"type\":\"roll\",\"phase\":\"after\",\"on\":\"any\",\"activation\":\"automatic\"}";

    private static SourceAutomation.V2 rules(String rules) {
        return SourceAutomation.of(TestTexts.filled(json("{\"rules\":" + rules + "}"), "Hallowed Hope")).v2("classes", "Hallowed Hope");
    }

    private static ObjectNode sheet() {
        ObjectNode sheet = MAPPER.createObjectNode();
        sheet.putArray("features").addObject().put("instanceId", "f1").put("name", "Hallowed Hope");
        sheet.putObject("hope").put("on", 3).put("slots", 6);
        return sheet;
    }

    private static ObjectNode request(String rule, JsonNode roll, String... operations) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "hero").put("rule", rule).put("label", "Hallowed Hope");
        request.putObject("source").put("key", "f1").put("name", "Hallowed Hope");
        request.putObject("sources").putObject("f1").putNull("expected").put("kind", "feature").put("name", "Hallowed Hope");
        ArrayNode ops = request.putArray("operations");
        for (String op : operations) ops.add(json(op));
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
                roll == null ? null : new AutomationBatch.PostedRoll(roll.deepCopy(), rules, MAX_DICE, new Random(seed)), java.util.Set.of(),
                (card, spell) -> false, key -> "f1".equals(key) ? rules : null);
    }

    @Test
    void theExtraHopeDieMatchesV1sHostOnTheHopeDie() {
        for (int hope : List.of(2, 6, 11)) for (long seed = 0; seed < 12; seed++) {
            ObjectNode v1 = dualityRoll(hope);
            List<String> v1Lines = new ArrayList<>();
            legacyExtraHopeDie(v1, "Hallowed Hope", new Random(seed), v1Lines);
            ObjectNode shared = dualityRoll(hope);
            List<String> sharedLines = new ArrayList<>();
            PostedRollEdits.extraDualityDie(shared, "hope", "Hallowed Hope", MAX_DICE, new Random(seed), sharedLines);
            assertEquals(v1, shared, hope + "/" + seed);
            assertEquals(v1Lines, sharedLines);
            AutomationBatch.Result v2 = apply(request("extra", dualityRoll(hope), "{\"type\":\"dualityDice\",\"source\":\"f1\",\"operation\":\"extraDie\",\"die\":\"hope\"}"),
                    dualityRoll(hope), rules("[{\"id\":\"extra\",\"label\":\"Hallowed Hope\",\"trigger\":" + AFTER
                            + ",\"steps\":[{\"type\":\"dualityDice\",\"operation\":\"extraDie\",\"die\":\"hope\"}]}]"), seed);
            ObjectNode posted = v2.postedRoll().deepCopy();
            posted.remove("featureUses");
            assertEquals(v1, posted);
            assertEquals(v1Lines, v2.reports());
        }
    }

    @Test
    void anExtraDieNeedsAnAuthorizingStepAndADualityRoll() {
        SourceAutomation.V2 reroll = rules("[{\"id\":\"extra\",\"label\":\"Hallowed Hope\",\"trigger\":" + AFTER
                + ",\"steps\":[{\"type\":\"dualityDice\",\"operation\":\"reroll\",\"die\":\"hope\"}]}]");
        assertEquals(403, assertThrows(AutomationBatch.Rejection.class, () -> apply(request("extra", dualityRoll(3),
                "{\"type\":\"dualityDice\",\"source\":\"f1\",\"operation\":\"extraDie\",\"die\":\"hope\"}"), dualityRoll(3), reroll, 1)).status());
        SourceAutomation.V2 fear = rules("[{\"id\":\"extra\",\"label\":\"Hallowed Hope\",\"trigger\":" + AFTER
                + ",\"steps\":[{\"type\":\"dualityDice\",\"operation\":\"extraDie\",\"die\":\"fear\"}]}]");
        assertEquals(403, assertThrows(AutomationBatch.Rejection.class, () -> apply(request("extra", dualityRoll(3),
                "{\"type\":\"dualityDice\",\"source\":\"f1\",\"operation\":\"extraDie\",\"die\":\"hope\"}"), dualityRoll(3), fear, 1)).status());
        ObjectNode plain = json("""
                {"id":7,"ts":70,"type":"roll","kind":"dice","actorId":"hero","fromId":"p1","expression":"1d6","rolls":[3],"total":3,"source":"damage"}""");
        assertThrows(RuntimeException.class, () -> apply(request("extra", plain,
                "{\"type\":\"dualityDice\",\"source\":\"f1\",\"operation\":\"extraDie\",\"die\":\"hope\"}"), plain,
                rules("[{\"id\":\"extra\",\"label\":\"Hallowed Hope\",\"trigger\":" + AFTER
                        + ",\"steps\":[{\"type\":\"dualityDice\",\"operation\":\"extraDie\",\"die\":\"hope\"}]}]"), 1));
    }

    private static final String FOLLOW_UP_RULES = "[{\"id\":\"use\",\"label\":\"Read surface thoughts\",\"trigger\":{\"type\":\"action\"},"
            + "\"followUp\":\"delve\",\"steps\":[{\"type\":\"report\",\"text\":\"Read.\"}]},"
            + "{\"id\":\"delve\",\"label\":\"Thought Delver: deeper thoughts Spellcast\",\"trigger\":{\"type\":\"action\",\"visibility\":\"chat\"},"
            + "\"steps\":[{\"type\":\"requestRoll\",\"trait\":\"spellcast\",\"as\":\"roll\"}]},"
            + "{\"id\":\"plain\",\"label\":\"Plain\",\"trigger\":{\"type\":\"action\"},\"steps\":[]}]";

    private static ObjectNode followUpRequest(String rule, String followUp) {
        ObjectNode request = request(rule, null, "{\"type\":\"report\",\"source\":\"f1\",\"text\":\"Read.\"}");
        ObjectNode report = request.putArray("reports").addObject().put("title", "Thought Delver");
        report.putArray("lines").add("Read.");
        report.putObject("followUp").put("rule", followUp).put("source", "f1");
        return request;
    }

    @Test
    void eachReportsFollowUpIsResolvedAgainstTheRunOfItsOwnSource() {
        SourceAutomation.V2 rules = rules(FOLLOW_UP_RULES);
        ObjectNode request = request("use", null, "{\"type\":\"report\",\"source\":\"f1\",\"text\":\"Read.\"}",
                "{\"type\":\"report\",\"source\":\"f2\",\"text\":\"Read.\"}");
        ((ObjectNode) request.path("sources")).putObject("f2").putNull("expected").put("kind", "feature").put("name", "Second Delver");
        ArrayNode runs = request.putArray("runs");
        runs.addObject().put("source", "f1").put("rule", "use").put("operations", 1);
        runs.addObject().put("source", "f2").put("rule", "use").put("operations", 1);
        ArrayNode reports = request.putArray("reports");
        for (String source : List.of("f1", "f2")) {
            ObjectNode report = reports.addObject().put("title", "Thought Delver");
            report.putArray("lines").add("Read.");
            report.putObject("followUp").put("rule", "delve").put("source", source);
        }
        Map<String, ObjectNode> sheets = new java.util.LinkedHashMap<>();
        ObjectNode sheet = sheet();
        sheet.withArray("features").addObject().put("instanceId", "f2").put("name", "Second Delver");
        sheets.put("hero", sheet);
        AutomationBatch.Result result = AutomationBatch.apply(request, "hero", sheets, 0, null, java.util.Set.of(), (card, spell) -> false,
                key -> rules);
        assertEquals("f1", result.messages().get(0).followUp().path("source").asText());
        assertEquals("f2", result.messages().get(1).followUp().path("source").asText());
        assertEquals("Second Delver", result.messages().get(1).followUp().path("name").asText());
        // A report naming a source no run of the batch has is refused.
        ((ObjectNode) reports.get(1).path("followUp")).put("source", "f3");
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(request, "hero", sheets, 0, null,
                java.util.Set.of(), (card, spell) -> false, key -> rules)).status());
    }

    @Test
    void theHostAttachesTheFollowUpOfTheRuleItRanAsV1sActionFollowUp() {
        SourceAutomation.V2 rules = rules(FOLLOW_UP_RULES);
        AutomationBatch.Result result = apply(followUpRequest("use", "delve"), null, rules, 1);
        // v1: actionFollowUp {name: source name, id: action ID, label: follow-up label}; v2 adds the source key and rule it runs.
        assertEquals(json("{\"name\":\"Hallowed Hope\",\"id\":\"delve\",\"label\":\"Thought Delver: deeper thoughts Spellcast\",\"source\":\"f1\",\"rule\":\"delve\"}"),
                result.messages().getFirst().followUp());
        // A rule that does not declare the follow-up, or a follow-up that is not a chat action, is refused.
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class, () -> apply(followUpRequest("plain", "delve"), null, rules, 1)).status());
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class, () -> apply(followUpRequest("use", "plain"), null, rules, 1)).status());
        // Without a v2 source the host cannot resolve it.
        Map<String, ObjectNode> sheets = new java.util.LinkedHashMap<>();
        sheets.put("hero", sheet());
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(followUpRequest("use", "delve"), "hero", sheets, 0,
                null, java.util.Set.of(), (card, spell) -> false, key -> null)).status());
        // A report without a follow-up carries none.
        ObjectNode plain = followUpRequest("use", "delve");
        ((ObjectNode) plain.path("reports").get(0)).remove("followUp");
        assertNull(apply(plain, null, rules, 1).messages().getFirst().followUp());
    }

    /** The posted roll of an expend-parity.json case, as v1's host stores it. */
    static ObjectNode expendRoll(JsonNode item, String label) {
        ObjectNode roll = MAPPER.createObjectNode().put("kind", "duality");
        ArrayNode breakdown = roll.putArray("breakdown");
        breakdown.addObject().put("label", "Hope die").put("expression", "1d12").putArray("rolls").add(item.path("hope").asInt());
        breakdown.addObject().put("label", "Fear die").put("expression", "1d12").putArray("rolls").add(item.path("fear").asInt());
        if (item.has("crystal")) breakdown.addObject().put("label", label).put("expression", "0+1d4").putArray("rolls").add(item.path("crystal").asInt());
        if (item.has("extra")) breakdown.addObject().put("label", "Other Charm").put("expression", "0+1d4").putArray("rolls").add(item.path("extra").asInt());
        return roll;
    }

    @Test
    void v1sExpendCheckMatchesTheSharedExpendCases() throws Exception {
        JsonNode fixture = MAPPER.readTree(getClass().getResourceAsStream("/daggerheart/automation-v2/expend-parity.json"));
        String label = fixture.path("label").asText();
        for (JsonNode item : fixture.path("cases"))
            assertEquals(item.path("expends").asBoolean(), OnlineSessionServer.optionDieShows(expendRoll(item, label), label,
                    fixture.path("face").asInt()), item.path("name").asText());
    }

    @Test
    void theOptionTagOfAContributionIsKeptOnItsBreakdownEntry() {
        ArrayNode details = (ArrayNode) MAPPER.valueToTree(List.of(Map.of("label", "Hope die"), Map.of("label", "Superior Alconite Crystal"),
                Map.of("label", "Superior Alconite Crystal")));
        JsonNode contributions = MAPPER.valueToTree(List.of(
                Map.of("label", "Superior Alconite Crystal", "expression", "1d4", "option", "option:item:Superior Alconite Crystal:crystal"),
                Map.of("label", "Superior Alconite Crystal", "expression", "1", "option", "not a tag"),
                Map.of("label", "Other", "expression", "1d6", "option", "option:item:Other:x")));
        OnlineSessionServer.tagOptionDetails(details, contributions);
        assertEquals("option:item:Superior Alconite Crystal:crystal", details.get(1).path("option").asText());
        assertEquals(false, details.get(0).has("option"));
        assertEquals(false, details.get(2).has("option"));
    }
}
