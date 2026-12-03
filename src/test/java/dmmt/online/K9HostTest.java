package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.EffectLifecycle;
import dmmt.online.automation.PassiveStatFold;
import dmmt.online.automation.SourceAutomation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Task K9 on the host: Last Light Engine's host-applied watch rule ({@link EffectLifecycle#watch} with the trigger's {@code given}
 * and a literal track change) against v1's {@link ArmorFeatureRules#normalize}; the claim limit an inviting report carries
 * (expression-valued {@code invite.maxClaims}); and {@code requiresSourceEffect} ({@link LinkedGrants}) against v1's
 * {@code activationId} pass of {@code normalizeDeathChanges}.
 */
class K9HostTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Function<ObjectNode, PassiveStatFold> FOLDS = sheet -> CharacterSheetRules.lifecycleFold(sheet, 0, Set.of());

    private static ObjectNode json(String text) {
        try {
            return (ObjectNode) MAPPER.readTree(text.replace('\'', '"'));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- Last Light Engine (zeroHopeClearArmor) ----

    /** The converter's output for the catalog entry (k9-witch-linked.test.ts asserts the same rule). */
    private static final String V2_ROBES = "{'rules':[{'id':'zero-hope-clear-armor','trigger':{'type':'watch','condition':{'expr':'actor.tracks.hope.current == 0'},"
            + "'edge':'enter','given':{'expr':'equipped(\\'armor\\', source.id)'}},'steps':[{'type':'change','resource':{'track':'armor'},'operation':'clear','amount':1}]}]}";

    private enum Slot { WORN, CARRIED, OTHER, NONE }

    private static ObjectNode robes(boolean v2) {
        ObjectNode armor = json("{'name':'Candescent Robes','instanceId':'armor-1','score':3,'major':6,'severe':16,'tier':2,"
                + "'catalog':{'id':'candescent-robes','category':'armor'}}");
        armor.set("automation", v2 ? json(V2_ROBES) : json("{'zeroHopeClearArmor':1}"));
        return armor;
    }

    private static ObjectNode state(Slot slot, int hope, int armorOn, boolean v2) {
        ObjectNode sheet = json("{'name':'Ash','level':1,'proficiency':{'on':1},'traits':[],'hp':{'on':0,'slots':6},'stress':{'on':0,'slots':6},"
                + "'armorTrack':{'on':" + armorOn + ",'slots':3},'hope':{'on':" + hope + ",'slots':6},'features':[],'heritage':[],'loadout':[],'vault':[],"
                + "'activeWeapons':[],'carriedWeapons':[],'carriedArmor':[],'inventory':[],'resources':{},'effects':[],"
                + "'className':'Seraph','subclass':'','ancestry':'Human','community':'Loreborne'}");
        switch (slot) {
            case WORN -> sheet.set("activeArmor", robes(v2));
            case CARRIED -> sheet.withArray("carriedArmor").add(robes(v2));
            case OTHER -> sheet.set("activeArmor", json("{'name':'Leather Armor','instanceId':'armor-2','score':3,'major':6,'severe':13,'tier':1,"
                    + "'catalog':{'id':'leather-armor','category':'armor'}}"));
            case NONE -> { }
        }
        return sheet;
    }

    @Test
    void theV2RuleIsHostAppliedAndValid() {
        JsonNode rule = json(V2_ROBES).path("rules").get(0);
        assertTrue(SourceAutomation.isHostWatch(rule));
        assertTrue(SourceAutomation.of(json(V2_ROBES)).validate("armor", "Candescent Robes").valid());
        // A change with an expression amount, a target or a binding stays the browser's.
        ObjectNode browser = rule.deepCopy();
        ((ObjectNode) browser.path("steps").get(0)).putObject("amount").put("expr", "1");
        assertFalse(SourceAutomation.isHostWatch(browser));
    }

    /** Every pair of armor slots, Hope (0 to 2) and Armor marks (0 to 3), and a first save: the watch rule clears as v1 does. */
    @Test
    void lastLightEngineMatchesArmorFeatureRules() {
        for (Slot from : Slot.values())
            for (Slot to : Slot.values())
                for (int fromHope = 0; fromHope <= 2; fromHope++)
                    for (int toHope = 0; toHope <= 2; toHope++)
                        for (int on = 0; on <= 3; on++) {
                            String at = from + "/" + fromHope + " -> " + to + "/" + toHope + " armor " + on;
                            ObjectNode v1Before = state(from, fromHope, on, false);
                            ObjectNode v2Before = state(from, fromHope, on, true);
                            ObjectNode v1 = state(to, toHope, on, false);
                            ObjectNode v2 = state(to, toHope, on, true);
                            ArmorFeatureRules.normalize(v1Before, v1);
                            ArmorFeatureRules.normalize(v2Before, v2);
                            EffectLifecycle.Result result = EffectLifecycle.watch(v2, v2Before, "a1", FOLDS);
                            assertEquals(List.of(), result.problems(), at);
                            assertEquals(v1.path("armorTrack").path("on").asInt(), v2.path("armorTrack").path("on").asInt(), at);
                        }
        // A new sheet (no stored previous) never clears, as v1.
        ObjectNode fresh = state(Slot.WORN, 0, 2, true);
        EffectLifecycle.watch(fresh, null, "a1", FOLDS);
        assertEquals(2, fresh.path("armorTrack").path("on").asInt());
    }

    // ---- Lunar Phases: the host stores the phase the browser's run applies ----

    @Test
    void theHostStoresALunarPhaseWithItsDieAndReadsItThroughEffectState() throws Exception {
        JsonNode feature = null;
        for (JsonNode entry : MAPPER.readTree(java.nio.file.Path.of("dmmap-daggerheart", "classes.json").toFile()).path("entries"))
            if ("witch-moon-mastery".equals(entry.path("id").asText())) feature = entry.path("features").get(0);
        assertNotNull(feature);
        JsonNode automation = feature.path("automation");
        assertTrue(automation.has("rules"), "the live Lunar Phases ships as v2");
        JsonNode phase = null;
        for (JsonNode rule : automation.path("rules"))
            if ("action-roll".equals(rule.path("id").asText()))
                for (JsonNode step : rule.path("steps"))
                    if ("branch".equals(step.path("type").asText()) && step.path("condition").path("expr").asText().endsWith("== 4"))
                        phase = step.path("then").get(0).path("effect");
        assertNotNull(phase);
        SourceAutomation.V2 rules = SourceAutomation.of(automation).v2("classes", "Lunar Phases");
        ObjectNode sheet = json("{'hope':{'on':2,'slots':6},'effects':[],'features':[{'name':'Lunar Phases','instanceId':'moon'}]}");
        ObjectNode request = json("{'version':1,'actorId':'witch','rule':'action-roll','label':'Roll Lunar Phases d6',"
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
        // v1's held phase (before the migration) reads its counter.
        ObjectNode v1 = json("{'effects':[{'id':'old','name':'Lunar Phases','group':'lunar-phases','counter':{'value':6,'max':6}}]}");
        assertEquals(6.0, dmmt.online.automation.SheetQueries.effectStateOf(v1, "Lunar Phases", "counter"));
    }

    // ---- invite.maxClaims from the run (benefitsPerAmount) ----

    private static final String STEEDS = "{'rules':[{'id':'use','label':'Conjure','trigger':{'type':'action'},"
            + "'invite':{'rules':['ride'],'maxClaims':{'expr':'max(0, results.amount - 1)'},'excludeSourceActor':true},"
            + "'steps':[{'type':'requestAmount','prompt':'Hope','min':1,'max':6,'as':'amount'}]},"
            + "{'id':'fixed','label':'Fixed','trigger':{'type':'action'},'invite':{'rules':['ride'],'maxClaims':2},'steps':[]},"
            + "{'id':'ride','label':'Ride','trigger':{'type':'claim'},'steps':[{'type':'applyEffect','effect':{'key':'Steed','name':'Steed',"
            + "'kind':'buff','duration':'longRest','stacking':'replaceSource','requiresSourceEffect':'Steed'}}]}]}";

    private static ObjectNode invited(String rule, Integer maxClaims) {
        ObjectNode request = json("{'version':1,'actorId':'caster','rule':'" + rule + "','label':'Conjure','source':{'key':'c1','name':'Conjured Steeds'},"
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
        SourceAutomation.V2 rules = SourceAutomation.of(json(STEEDS)).v2("domain-cards", "Conjured Steeds");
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

    @Test
    void conjuredSteedsLimitMatchesV1ArcanaSageRules() {
        ObjectNode definition = json("{'selectAmount':{'resource':'hope'},'benefitsPerAmount':true}");
        for (int amount = 1; amount <= 3; amount++) {
            ObjectNode sheet = json("{'hope':{'on':3,'slots':6}}");
            ObjectNode resolved = ArcanaSageRules.selectAmount(definition, json("{'amount':" + amount + "}"), sheet);
            // The v2 rule's limit for the same amount (the browser evaluates it; k9-witch-linked.test.ts runs it).
            assertEquals(Math.max(0, amount - 1), resolved.path("chatBenefitLimit").asInt());
        }
    }

    // ---- requiresSourceEffect (v1 activationId) ----

    /** v1's pass of normalizeDeathChanges over the party: removes effects whose caster no longer holds the stamped marker. */
    private static void v1Pass(Map<String, ObjectNode> party, Set<String> disabled) {
        for (ObjectNode sheet : party.values()) {
            ArrayNode effects = (ArrayNode) sheet.path("effects");
            for (int i = effects.size() - 1; i >= 0; i--) {
                JsonNode effect = effects.get(i);
                if (!effect.has("requiresSourceEffect")) continue;
                if (disabled.contains(effect.path("sourceActorId").asText())) continue;
                ObjectNode caster = party.get(effect.path("sourceActorId").asText());
                boolean active = false;
                if (caster != null) for (JsonNode marker : caster.path("effects"))
                    if (effect.path("requiresSourceEffect").equals(marker.path("name")) && effect.path("activationId").equals(marker.path("id"))) active = true;
                if (!active) effects.remove(i);
            }
        }
    }

    private static ObjectNode casterSheet(String markerId, boolean v2) {
        ObjectNode sheet = MAPPER.createObjectNode();
        ArrayNode effects = sheet.putArray("effects");
        if (markerId != null) {
            ObjectNode marker = effects.addObject().put("id", markerId).put("name", "Vital Ward");
            if (v2) marker.put("key", "Vital Ward");
        }
        return sheet;
    }

    private static ObjectNode allySheet(String stamp, boolean v2) {
        ObjectNode sheet = MAPPER.createObjectNode();
        ObjectNode effect = sheet.putArray("effects").addObject().put("id", "benefit").put("name", "Vital Ward benefits")
                .put("sourceActorId", "caster").put("requiresSourceEffect", "Vital Ward");
        if (v2) effect.put("key", "Vital Ward benefits").put(LinkedGrants.SOURCE_EFFECT_ID, stamp);
        else effect.put("activationId", stamp);
        return sheet;
    }

    @Test
    void aClaimedEffectLastsWithTheCastItWasOfferedFromLikeV1() {
        String[] markers = {"cast-1", "cast-2", null};
        for (String marker : markers)
            for (boolean disabled : new boolean[]{false, true})
                for (boolean casterInParty : new boolean[]{true, false}) {
                    Map<String, ObjectNode> v1 = new LinkedHashMap<>();
                    Map<String, ObjectNode> v2 = new LinkedHashMap<>();
                    if (casterInParty) { v1.put("caster", casterSheet(marker, false)); v2.put("caster", casterSheet(marker, true)); }
                    v1.put("ally", allySheet("cast-1", false));
                    v2.put("ally", allySheet("cast-1", true));
                    Set<String> off = disabled ? Set.of("caster") : Set.of();
                    v1Pass(v1, off);
                    LinkedGrants.reconcileSourceEffects(v2, off);
                    assertEquals(v1.get("ally").path("effects").size(), v2.get("ally").path("effects").size(),
                            marker + " disabled " + disabled + " in party " + casterInParty);
                }
    }

    @Test
    void theInvitationRecordsTheCurrentCastAndAClaimIsTiedToIt() {
        ObjectNode claims = json("{'sources':{'claim:caster:c1':{'automation':" + STEEDS.replace("Steed", "Vital Ward") + "}}}");
        ObjectNode caster = casterSheet("cast-1", true);
        caster.withArray("effects").addObject().put("id", "cast-2").put("key", "Vital Ward").put("name", "Vital Ward");
        LinkedGrants.recordSourceEffects(claims, caster);
        // v1 attachActionBenefits keeps the last matching marker.
        assertEquals("cast-2", claims.path(LinkedGrants.SOURCE_EFFECTS).path("Vital Ward").asText());
        assertEquals("The source effect is no longer active.",
                assertThrows(IllegalArgumentException.class, () -> LinkedGrants.recordSourceEffects(claims.deepCopy(), casterSheet(null, true))).getMessage());

        ObjectNode before = MAPPER.createObjectNode();
        before.putArray("effects");
        ObjectNode claimant = MAPPER.createObjectNode();
        claimant.putArray("effects").addObject().put("id", "new").put("key", "Vital Ward").put("requiresSourceEffect", "Vital Ward");
        LinkedGrants.claimSourceEffects(claimant, before, claims, caster);
        assertEquals("cast-2", claimant.path("effects").get(0).path(LinkedGrants.SOURCE_EFFECT_ID).asText());
        // A recast since the invitation: the claim is refused with v1's message.
        ObjectNode recast = casterSheet("cast-3", true);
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
