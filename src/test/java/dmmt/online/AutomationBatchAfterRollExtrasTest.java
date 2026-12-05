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
import static dmmt.testkit.Json.obj;

/**
 * The after-roll extra Duality die, the report follow-up the host attaches as actionFollowUp, and the option tag the host
 * keeps on a roll option's breakdown entry.
 */
class AutomationBatchAfterRollExtrasTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int MAX_DICE = 100;

    private static ObjectNode dualityRoll(int hope) {
        return obj("""
                {"id":7,"ts":70,"type":"roll","kind":"duality","actorId":"hero","fromId":"p1","expression":"1d12+1d12+2",
                 "rolls":[%d,6],"total":%d,"outcome":"%s","source":"action,trait:Instinct",
                 "breakdown":[{"label":"Hope die","expression":"1d12","rolls":[%d],"total":%d},
                              {"label":"Fear die","expression":"1d12","rolls":[6],"total":6},
                              {"label":"Modifier","expression":"2","rolls":[],"total":2}]}""".formatted(hope, hope + 8, hope > 6 ? "hope" : "fear", hope, hope));
    }

    private static final String AFTER = "{\"type\":\"roll\",\"phase\":\"after\",\"on\":\"any\",\"activation\":\"automatic\"}";

    private static SourceAutomation.V2 rules(String rules) {
        return SourceAutomation.of(TestTexts.filled(obj("{\"rules\":" + rules + "}"), "Hallowed Hope")).v2("classes", "Hallowed Hope");
    }

    private static ObjectNode sheet() {
        return Sheets.blank().feature("f1", "Hallowed Hope").track("hope", 3, 6).build();
    }

    private static ObjectNode request(String rule, JsonNode roll, String... operations) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "hero").put("rule", rule).put("label", "Hallowed Hope");
        request.putObject("source").put("key", "f1").put("name", "Hallowed Hope");
        request.putObject("sources").putObject("f1").putNull("expected").put("kind", "feature").put("name", "Hallowed Hope");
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
                roll == null ? null : new AutomationBatch.PostedRoll(roll.deepCopy(), rules, MAX_DICE, new Random(seed)), java.util.Set.of(),
                (card, spell) -> false, key -> "f1".equals(key) ? rules : null);
    }

    /** One extra Hope die case: the Hope die (the Fear die is a 6), the seed and the d12 it rolls, the outcome if it is higher. */
    private record ExtraDie(int hope, long seed, int extra, String outcome) { }

    /**
     * An extra Hope die replaces a lower Hope die (with a note on the breakdown entry), raises the total by the difference and
     * decides the outcome against the Fear die; a die that is not higher leaves the roll as it was.
     */
    @Test
    void theExtraHopeDieReplacesOnlyALowerHopeDie() {
        for (ExtraDie c : List.of(new ExtraDie(2, 1, 10, "hope"), new ExtraDie(2, 3, 3, "fear"), new ExtraDie(6, 6, 8, "hope"),
                new ExtraDie(11, 5, 12, "hope"), new ExtraDie(2, 9, 2, null), new ExtraDie(11, 1, 10, null))) {
            String name = c.hope() + "/" + c.seed();
            ObjectNode expected = dualityRoll(c.hope());
            String line;
            Map<String, Object> vars = Map.of("label", "Hallowed Hope", "die", TextCatalog.sharedText("roll.die.hope"), "extra", c.extra(), "before", c.hope());
            if (c.outcome() != null) {
                expected.putArray("rolls").add(c.extra()).add(6);
                expected.put("total", c.extra() + 8).put("outcome", c.outcome());
                ObjectNode hopeDie = (ObjectNode) expected.path("breakdown").get(0);
                hopeDie.putArray("rolls").add(c.extra());
                hopeDie.put("total", c.extra());
                hopeDie.putArray("notes").addObject().put("label", "Hallowed Hope")
                        .put("impact", TextCatalog.sharedText("roll.note.extraDieReplaced", vars));
                line = TextCatalog.sharedText("roll.edit.extraDieReplaced", vars);
            } else line = TextCatalog.sharedText("roll.edit.extraDieKept", vars);
            ObjectNode shared = dualityRoll(c.hope());
            List<String> sharedLines = new ArrayList<>();
            PostedRollEdits.extraDualityDie(shared, "hope", "Hallowed Hope", MAX_DICE, new Random(c.seed()), sharedLines);
            assertEquals(expected, shared, name);
            assertEquals(List.of(line), sharedLines, name);
            AutomationBatch.Result batch = apply(request("extra", dualityRoll(c.hope()), "{\"type\":\"dualityDice\",\"source\":\"f1\",\"operation\":\"extraDie\",\"die\":\"hope\"}"),
                    dualityRoll(c.hope()), rules("[{\"id\":\"extra\",\"label\":\"Hallowed Hope\",\"trigger\":" + AFTER
                            + ",\"steps\":[{\"type\":\"dualityDice\",\"operation\":\"extraDie\",\"die\":\"hope\"}]}]"), c.seed());
            ObjectNode posted = batch.postedRoll().deepCopy();
            posted.remove("featureUses");
            assertEquals(expected, posted, name);
            assertEquals(List.of(line), batch.reports(), name);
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
        ObjectNode plain = obj("""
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
    void theHostAttachesTheFollowUpOfTheRuleItRanAsActionFollowUp() {
        SourceAutomation.V2 rules = rules(FOLLOW_UP_RULES);
        AutomationBatch.Result result = apply(followUpRequest("use", "delve"), null, rules, 1);
        // actionFollowUp: the source name, the follow-up's action ID and label, the source key and the rule it runs.
        assertEquals(obj("{\"name\":\"Hallowed Hope\",\"id\":\"delve\",\"label\":\"Thought Delver: deeper thoughts Spellcast\",\"source\":\"f1\",\"rule\":\"delve\"}"),
                result.messages().getFirst().followUp());
        // A rule that does not declare the follow-up, or a follow-up that is not a chat action, is refused.
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class, () -> apply(followUpRequest("plain", "delve"), null, rules, 1)).status());
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class, () -> apply(followUpRequest("use", "plain"), null, rules, 1)).status());
        // Without an automation source the host cannot resolve it.
        Map<String, ObjectNode> sheets = new java.util.LinkedHashMap<>();
        sheets.put("hero", sheet());
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(followUpRequest("use", "delve"), "hero", sheets, 0,
                null, java.util.Set.of(), (card, spell) -> false, key -> null)).status());
        // A report without a follow-up carries none.
        ObjectNode plain = followUpRequest("use", "delve");
        ((ObjectNode) plain.path("reports").get(0)).remove("followUp");
        assertNull(apply(plain, null, rules, 1).messages().getFirst().followUp());
    }

    /** The posted roll of an expend-parity.json case, as the host stores it. */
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
    void theExpendCheckMatchesTheSharedExpendCases() throws Exception {
        JsonNode fixture = MAPPER.readTree(getClass().getResourceAsStream("/daggerheart/automation-v2/expend-parity.json"));
        String label = fixture.path("label").asText();
        for (JsonNode item : fixture.path("cases"))
            assertEquals(item.path("expends").asBoolean(), DiceService.optionDieShows(expendRoll(item, label), label,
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
        DiceService.tagOptionDetails(details, contributions);
        assertEquals("option:item:Superior Alconite Crystal:crystal", details.get(1).path("option").asText());
        assertEquals(false, details.get(0).has("option"));
        assertEquals(false, details.get(2).has("option"));
    }
}
