package dmmt.online;

import dmmt.online.automation.TestTexts;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SourceAutomation;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * G3b2: a report's invitation, resolved against the batch's runs through the source's v2 rules, and the claim batch, which runs a
 * claim rule of another character's source and may change only the claimant's own tracks and effects.
 */
class AutomationBatchG3b2Test {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static ObjectNode json(String text) {
        try { return (ObjectNode) MAPPER.readTree(text); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    private static final String RULES = """
            [{"id":"use","label":"Battle Cry","trigger":{"type":"action"},"invite":{"rules":["cry"],"maxClaims":2},"steps":[]},
             {"id":"plain","label":"Plain","trigger":{"type":"action"},"steps":[]},
             {"id":"cry","label":"Clear 1 Stress","trigger":{"type":"claim"},"steps":[
               {"type":"change","operation":"clear","resource":{"track":"stress"},"amount":1},
               {"type":"applyEffect","effect":{"key":"Cry","name":"Cry","kind":"buff","duration":"scene","stacking":"replaceSource"}}]}]""";

    private static SourceAutomation.V2 rules() {
        return SourceAutomation.of(TestTexts.filled(json("{\"rules\":" + RULES + "}"), "Battle Cry")).v2("domain-cards", "Battle Cry");
    }

    private static ObjectNode sheet(String card) {
        ObjectNode sheet = MAPPER.createObjectNode();
        sheet.putObject("stress").put("on", 3).put("slots", 6);
        sheet.putObject("hope").put("on", 2).put("slots", 6);
        sheet.putArray("effects");
        if (card != null) sheet.putArray("loadout").addObject().put("instanceId", card).put("name", "Battle Cry");
        return sheet;
    }

    private static ObjectNode request(String actor, String rule) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", actor).put("rule", rule).put("label", "Battle Cry");
        request.putObject("source").put("key", "c1").put("name", "Battle Cry");
        request.putObject("sources").putObject("c1").putNull("expected").put("kind", "card").put("name", "Battle Cry");
        request.putArray("operations");
        return request;
    }

    private static ObjectNode invited(String rule) {
        ObjectNode request = request("caster", rule);
        ObjectNode report = request.putArray("reports").addObject().put("title", "Battle Cry");
        report.putArray("lines");
        report.putObject("invite").put("rule", rule).put("source", "c1");
        return request;
    }

    private static AutomationBatch.Result invite(ObjectNode request) {
        Map<String, ObjectNode> sheets = new LinkedHashMap<>();
        sheets.put("caster", sheet("c1"));
        return AutomationBatch.apply(request, "caster", sheets, 0, null, Set.of(), (card, spell) -> false, key -> "c1".equals(key) ? rules() : null);
    }

    @Test
    void aReportsInvitationIsTheRunRulesInviteWithItsClaimRules() {
        AutomationBatch.Invite invite = invite(invited("use")).messages().getFirst().invite();
        assertEquals("c1", invite.source());
        assertEquals("Battle Cry", invite.name());
        assertEquals(2, invite.invite().path("maxClaims").asInt());
        assertEquals("cry", invite.claims().getFirst().path("id").asText());
        // A rule without an invitation, or a report naming a run the batch does not have, is refused.
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class, () -> invite(invited("plain"))).status());
        ObjectNode other = invited("use");
        ((ObjectNode) other.path("reports").get(0).path("invite")).put("source", "c2");
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class, () -> invite(other)).status());
        ObjectNode none = invited("use");
        ((ObjectNode) none.path("reports").get(0)).remove("invite");
        assertNull(invite(none).messages().getFirst().invite());
    }

    private static ObjectNode claim(String... operations) {
        ObjectNode request = request("ally", "cry");
        for (String op : operations) request.withArray("operations").add(json(op));
        request.putObject("claim").put("benefit", "cry").putObject("message").put("id", 1).put("ts", 2);
        return request;
    }

    private static final String CLEAR = "{\"type\":\"change\",\"resource\":{\"resource\":{\"actor\":\"ally\",\"track\":\"stress\"}},"
            + "\"operation\":\"clear\",\"requested\":1,\"amount\":1,\"before\":3,\"after\":2}";
    private static final String EFFECT = "{\"type\":\"applyEffect\",\"holder\":\"ally\",\"id\":\"e1\",\"source\":\"c1\",\"params\":{},"
            + "\"effect\":{\"key\":\"Cry\",\"name\":\"Cry\",\"kind\":\"buff\",\"duration\":\"scene\",\"stacking\":\"replaceSource\"}}";

    private static Map<String, ObjectNode> sheets() {
        Map<String, ObjectNode> sheets = new LinkedHashMap<>();
        sheets.put("ally", sheet(null));
        sheets.put("caster", sheet("c1"));
        return sheets;
    }

    private static AutomationBatch.Result claim(ObjectNode request, Map<String, ObjectNode> sheets) {
        return AutomationBatch.apply(request, "ally", sheets, 0, null, Set.of(), (card, spell) -> false, null,
                new AutomationBatch.Claim("caster", rules(), "card", "Battle Cry"));
    }

    @Test
    void aClaimRunsTheInvitingCharactersClaimRuleOnTheClaimantOnly() {
        Map<String, ObjectNode> sheets = sheets();
        claim(claim(CLEAR, EFFECT), sheets);
        assertEquals(2, sheets.get("ally").path("stress").path("on").asInt());
        JsonNode effect = sheets.get("ally").path("effects").get(0);
        // The effect comes from the inviting character's source, as v1 names the claim's caster.
        assertEquals("caster", effect.path("sourceActorId").asText());
        assertEquals("c1", effect.path("sourceKey").asText());
        assertEquals("Battle Cry", effect.path("source").asText());
        assertEquals(3, sheets.get("caster").path("stress").path("on").asInt());
    }

    @Test
    void aClaimIsRefusedOutsideItsSourceAndTheClaimant() {
        // Another character's tracks or effects, a pool, the source's counters and a posted roll are not a claim's.
        for (String op : new String[]{
                CLEAR.replace("\"actor\":\"ally\"", "\"actor\":\"caster\""),
                EFFECT.replace("\"holder\":\"ally\"", "\"holder\":\"caster\""),
                "{\"type\":\"change\",\"resource\":{\"resource\":{\"actor\":\"ally\",\"pool\":\"favor\"}},\"operation\":\"gain\",\"requested\":1,\"amount\":1,\"before\":0,\"after\":1}",
                "{\"type\":\"use\",\"source\":\"c1\",\"counter\":\"source\",\"used\":1,\"max\":1,\"per\":\"rest\"}",
                "{\"type\":\"changeFear\",\"operation\":\"gain\",\"requested\":1,\"before\":0,\"after\":1}"})
            assertThrows(AutomationBatch.Rejection.class, () -> claim(claim(op), sheets()), op);
        // The declared source must be the inviting character's, with no expected state, and the rule one of its claims.
        ObjectNode stated = claim(CLEAR);
        ((ObjectNode) stated.path("sources").path("c1")).putObject("expected");
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class, () -> claim(stated, sheets())).status());
        ObjectNode plain = claim(CLEAR).put("rule", "plain");
        assertEquals(403, assertThrows(AutomationBatch.Rejection.class, () -> claim(plain, sheets())).status());
        // The source is the one the report stored, whatever the caster's sheet holds now (a used-up item is gone from it).
        Map<String, ObjectNode> elsewhere = sheets();
        elsewhere.put("caster", sheet("c9"));
        claim(claim(CLEAR), elsewhere);
        ObjectNode renamed = claim(CLEAR);
        ((ObjectNode) renamed.path("sources").path("c1")).put("name", "Other");
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class, () -> claim(renamed, sheets())).status());
        // An ordinary batch cannot carry a claim, nor a claim batch go without one.
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(claim(CLEAR), "ally", sheets(), 0, null,
                Set.of(), (card, spell) -> false, null)).status());
        ObjectNode unclaimed = claim(CLEAR);
        unclaimed.remove("claim");
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class, () -> claim(unclaimed, sheets())).status());
    }
}
