package dmmt.online;

import dmmt.online.automation.TestTexts;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.EffectLifecycle;
import dmmt.online.automation.SourceAutomation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static dmmt.testkit.Json.obj;

/**
 * Last Light Engine's host-applied watch rule ({@link EffectLifecycle#watch} with the trigger's {@code given}
 * and a literal track change); the Lunar Phases effect state; the claim limit an inviting report carries
 * (expression-valued {@code invite.maxClaims}); and {@code requiresSourceEffect} ({@link LinkedGrants}): a claimed effect
 * lasts while the cast it was claimed from does.
 */
class LastLightEngineAndClaimLimitsTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    // ---- Last Light Engine (zeroHopeClearArmor) ----

    /** Candescent Robes' watch rule (k9-witch-linked.test.ts asserts the same rule). */
    private static final String ROBES = "{'rules':[{'id':'zero-hope-clear-armor','trigger':{'type':'watch','condition':{'expr':'actor.tracks.hope.current == 0'},"
            + "'edge':'enter','given':{'expr':'equipped(\\\"armor\\\", source.id)'}},'steps':[{'type':'change','resource':{'track':'armor'},'operation':'clear','amount':1}]}]}";

    @Test
    void theWatchRuleIsHostAppliedAndValid() {
        JsonNode rule = obj(ROBES).path("rules").get(0);
        assertTrue(SourceAutomation.isHostWatch(rule));
        assertTrue(SourceAutomation.of(TestTexts.filled(obj(ROBES), "Candescent Robes")).validate("armor", "Candescent Robes").valid());
        // A change with an expression amount, a target or a binding stays the browser's.
        ObjectNode browser = rule.deepCopy();
        ((ObjectNode) browser.path("steps").get(0)).putObject("amount").put("expr", "1");
        assertFalse(SourceAutomation.isHostWatch(browser));
    }

    // ---- Lunar Phases: the host stores the phase the browser's run applies ----

    @Test
    void theHostStoresALunarPhaseWithItsDieAndReadsItThroughEffectState() throws Exception {
        JsonNode feature = null;
        for (JsonNode entry : LiveCatalogs.read("classes").path("entries"))
            if ("witch-moon-mastery".equals(entry.path("id").asText())) feature = entry.path("features").get(0);
        assertNotNull(feature);
        JsonNode automation = feature.path("automation");
        assertTrue(automation.has("rules"), "the live Lunar Phases ships with rules");
        JsonNode phase = null;
        for (JsonNode rule : automation.path("rules"))
            if ("action-roll".equals(rule.path("id").asText()))
                for (JsonNode step : rule.path("steps"))
                    if ("branch".equals(step.path("type").asText()) && step.path("condition").path("expr").asText().endsWith("== 4"))
                        phase = step.path("then").get(0).path("effect");
        assertNotNull(phase);
        SourceAutomation.V2 rules = SourceAutomation.of(TestTexts.filled(automation, "Lunar Phases")).v2("classes", "Lunar Phases");
        ObjectNode sheet = obj("{'hope':{'on':2,'slots':6},'effects':[],'features':[{'name':'Lunar Phases','instanceId':'moon'}]}");
        ObjectNode request = obj("{'version':1,'actorId':'witch','rule':'action-roll','label':'Roll Lunar Phases d6',"
                + "'source':{'key':'moon','name':'Lunar Phases'},'sources':{'moon':{'expected':null,'kind':'feature','name':'Lunar Phases'}},"
                + "'operations':[{'type':'applyEffect','holder':'witch','id':'phase-1','source':'moon','params':{}}]}");
        ((ObjectNode) request.path("operations").get(0)).set("effect", phase.deepCopy());
        Map<String, ObjectNode> sheets = new LinkedHashMap<>();
        sheets.put("witch", sheet);
        AutomationBatch.apply(request, "witch", sheets, 0, null, Set.of(), (card, spell) -> false, key -> "moon".equals(key) ? rules : null);
        JsonNode stored = sheet.path("effects").get(0);
        assertEquals("lunar-phases", stored.path("group").asText());
        assertEquals("session", stored.path("until").asText());
        assertEquals(4.0, dmmt.online.automation.SheetQueries.effectStateOf(sheet, "Lunar Phases", "counter"));
        // A phase held from before the migration (a leftover version-1 effect with its own counter) reads its counter.
        ObjectNode legacy = obj("{'effects':[{'id':'old','name':'Lunar Phases','group':'lunar-phases','counter':{'value':6,'max':6}}]}");
        assertEquals(6.0, dmmt.online.automation.SheetQueries.effectStateOf(legacy, "Lunar Phases", "counter"));
    }

    // ---- invite.maxClaims from the run (benefitsPerAmount) ----

    private static final String STEEDS = "{'rules':[{'id':'use','label':'Conjure','trigger':{'type':'action'},"
            + "'invite':{'rules':['ride'],'maxClaims':{'expr':'max(0, results.amount - 1)'},'excludeSourceActor':true},"
            + "'steps':[{'type':'requestAmount','prompt':'Hope','min':1,'max':6,'as':'amount','unavailable':'Hope: not enough available'}]},"
            + "{'id':'fixed','label':'Fixed','trigger':{'type':'action'},'invite':{'rules':['ride'],'maxClaims':2},'steps':[]},"
            + "{'id':'ride','label':'Ride','trigger':{'type':'claim'},'steps':[{'type':'applyEffect','effect':{'key':'Steed','name':'Steed',"
            + "'kind':'buff','duration':'longRest','stacking':'replaceSource','requiresSourceEffect':'Steed'}}]}]}";

    private static ObjectNode invited(String rule, Integer maxClaims) {
        ObjectNode request = obj("{'version':1,'actorId':'caster','rule':'" + rule + "','label':'Conjure','source':{'key':'c1','name':'Conjured Steeds'},"
                + "'sources':{'c1':{'expected':null,'kind':'card','name':'Conjured Steeds'}},'operations':[]}");
        ObjectNode report = request.putArray("reports").addObject().put("title", "Conjure");
        report.putArray("lines");
        ObjectNode spec = report.putObject("invite").put("rule", rule).put("source", "c1");
        if (maxClaims != null) spec.put("maxClaims", maxClaims);
        return request;
    }

    private static AutomationBatch.Result invite(ObjectNode request) {
        Map<String, ObjectNode> sheets = new LinkedHashMap<>();
        ObjectNode sheet = MAPPER.createObjectNode();
        sheet.putObject("hope").put("on", 2).put("slots", 6);
        sheet.putArray("effects");
        sheet.putArray("loadout").addObject().put("instanceId", "c1").put("name", "Conjured Steeds");
        sheets.put("caster", sheet);
        SourceAutomation.V2 rules = SourceAutomation.of(TestTexts.filled(obj(STEEDS), "Conjured Steeds")).v2("domain-cards", "Conjured Steeds");
        return AutomationBatch.apply(request, "caster", sheets, 0, null, Set.of(), (card, spell) -> false, key -> "c1".equals(key) ? rules : null);
    }

    @Test
    void anExpressionClaimLimitIsTheValueTheReportCarries() {
        for (int limit : new int[]{0, 2, 100})
            assertEquals(limit, invite(invited("use", limit)).messages().getFirst().invite().invite().path("maxClaims").asInt());
        // Missing, out of range, or sent for a rule with a fixed limit: refused.
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class, () -> invite(invited("use", null))).status());
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class, () -> invite(invited("use", 101))).status());
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class, () -> invite(invited("fixed", 3))).status());
        assertEquals(2, invite(invited("fixed", null)).messages().getFirst().invite().invite().path("maxClaims").asInt());
    }

    // ---- requiresSourceEffect ----

    private static ObjectNode casterSheet(String markerId) {
        ObjectNode sheet = MAPPER.createObjectNode();
        ArrayNode effects = sheet.putArray("effects");
        if (markerId != null) effects.addObject().put("id", markerId).put("key", "Vital Ward").put("name", "Vital Ward");
        return sheet;
    }

    private static ObjectNode allySheet(String stamp) {
        ObjectNode sheet = MAPPER.createObjectNode();
        sheet.putArray("effects").addObject().put("id", "benefit").put("key", "Vital Ward benefits").put("name", "Vital Ward benefits")
                .put("sourceActorId", "caster").put("requiresSourceEffect", "Vital Ward").put(LinkedGrants.SOURCE_EFFECT_ID, stamp);
        return sheet;
    }

    /**
     * The ally's claimed effect stays while the caster in the party still holds the marker of the cast it was claimed from
     * (cast-1), or while the caster is disabled; a recast (cast-2), an ended cast or a caster outside the party ends it.
     */
    @Test
    void aClaimedEffectLastsWithTheCastItWasOfferedFrom() {
        String[] markers = {"cast-1", "cast-2", null};
        for (String marker : markers)
            for (boolean disabled : new boolean[]{false, true})
                for (boolean casterInParty : new boolean[]{true, false}) {
                    Map<String, ObjectNode> party = new LinkedHashMap<>();
                    if (casterInParty) party.put("caster", casterSheet(marker));
                    party.put("ally", allySheet("cast-1"));
                    LinkedGrants.reconcileSourceEffects(party, disabled ? Set.of("caster") : Set.of());
                    int kept = disabled || casterInParty && "cast-1".equals(marker) ? 1 : 0;
                    assertEquals(kept, party.get("ally").path("effects").size(), marker + " disabled " + disabled + " in party " + casterInParty);
                }
    }

    @Test
    void theInvitationRecordsTheCurrentCastAndAClaimIsTiedToIt() {
        ObjectNode claims = obj("{'sources':{'claim:caster:c1':{'automation':" + STEEDS.replace("Steed", "Vital Ward") + "}}}");
        ObjectNode caster = casterSheet("cast-1");
        caster.withArray("effects").addObject().put("id", "cast-2").put("key", "Vital Ward").put("name", "Vital Ward");
        LinkedGrants.recordSourceEffects(claims, caster);
        // The last matching marker is the current cast.
        assertEquals("cast-2", claims.path(LinkedGrants.SOURCE_EFFECTS).path("Vital Ward").asText());
        assertEquals("The source effect is no longer active.",
                assertThrows(IllegalArgumentException.class, () -> LinkedGrants.recordSourceEffects(claims.deepCopy(), casterSheet(null))).getMessage());

        ObjectNode before = MAPPER.createObjectNode();
        before.putArray("effects");
        ObjectNode claimant = MAPPER.createObjectNode();
        claimant.putArray("effects").addObject().put("id", "new").put("key", "Vital Ward").put("requiresSourceEffect", "Vital Ward");
        LinkedGrants.claimSourceEffects(claimant, before, claims, caster);
        assertEquals("cast-2", claimant.path("effects").get(0).path(LinkedGrants.SOURCE_EFFECT_ID).asText());
        // A recast since the invitation: the claim is refused.
        ObjectNode recast = casterSheet("cast-3");
        ObjectNode again = MAPPER.createObjectNode();
        again.putArray("effects").addObject().put("id", "new").put("key", "Vital Ward").put("requiresSourceEffect", "Vital Ward");
        assertEquals("That circle has ended. Use the invitation from the current cast.",
                assertThrows(IllegalArgumentException.class, () -> LinkedGrants.claimSourceEffects(again, before, claims, recast)).getMessage());
        // Effects the claimant held before the claim are left as they are.
        ObjectNode held = again.deepCopy();
        LinkedGrants.claimSourceEffects(held, held, claims, recast);
        assertFalse(held.path("effects").get(0).has(LinkedGrants.SOURCE_EFFECT_ID));
    }
}
