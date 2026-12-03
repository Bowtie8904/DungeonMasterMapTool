package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.EffectLifecycle;
import dmmt.online.automation.PassiveStatFold;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task K4 on the host: the converted Martial Preparation (the Slayer mastery's {@code partyDowntime}) keeps two host-applied watch
 * rules; the host applies the grant effect when the feature appears ({@link EffectLifecycle#watch}), {@link LinkedGrants} gives every
 * party sheet the linked effect that carries the downtime action (the rest dialog lists it), and both go when the feature goes. v1's
 * {@link WarriorAutomation#synchronizeDowntime} reads only the v1 field, so it leaves a v2 sheet alone. The converted source comes
 * from {@code k4-party-downtime.json}, which the browser test writes from the converter's output of the real catalog entry.
 */
class K4HostTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Function<ObjectNode, PassiveStatFold> FOLDS = sheet -> CharacterSheetRules.lifecycleFold(sheet, 0, Set.of());
    private static final String GRANT = "Martial Preparation (party)";
    private static final JsonNode FIXTURE;

    static {
        try (InputStream in = K4HostTest.class.getResourceAsStream("/daggerheart/automation-v2/k4-party-downtime.json")) {
            FIXTURE = MAPPER.readTree(in);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static ObjectNode sheet(boolean withFeature, boolean v1) throws Exception {
        ObjectNode sheet = (ObjectNode) MAPPER.readTree(("{'name':'Ash','level':5,'className':'Warrior','subclass':'Call of the Slayer',"
                + "'proficiency':{'on':1},'traits':[],'hp':{'on':0,'slots':6},'stress':{'on':0,'slots':6},'armorTrack':{'on':0,'slots':0},"
                + "'hope':{'on':2,'slots':6},'features':[],'heritage':[],'loadout':[],'vault':[],'activeWeapons':[],'carriedWeapons':[],"
                + "'carriedArmor':[],'inventory':[],'resources':{},'effects':[],'ancestry':'Human','community':'Loreborne'}").replace('\'', '"'));
        if (withFeature) {
            ObjectNode feature = sheet.withArray("features").addObject();
            feature.put("name", "Martial Preparation").put("source", "Subclass mastery").put("text", "").put("instanceId", "feat-1");
            feature.set("automation", v1 ? FIXTURE.path("v1").deepCopy() : FIXTURE.path("automation").deepCopy());
        }
        return sheet;
    }

    private static Map<String, ObjectNode> party(ObjectNode holder) throws Exception {
        Map<String, ObjectNode> party = new LinkedHashMap<>();
        party.put("warrior", holder);
        party.put("ally", sheet(false, false));
        party.put("offline", sheet(false, false));
        return party;
    }

    private static Map<String, ObjectNode> copy(Map<String, ObjectNode> sheets) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        sheets.forEach((id, sheet) -> out.put(id, sheet.deepCopy()));
        return out;
    }

    private static List<String> keys(JsonNode sheet) {
        List<String> out = new ArrayList<>();
        for (JsonNode effect : sheet.path("effects")) out.add(effect.path("key").asText(effect.path("name").asText()));
        return out;
    }

    private static JsonNode linkedCopy(JsonNode sheet) {
        for (JsonNode effect : sheet.path("effects")) if (effect.has(LinkedGrants.FROM)) return effect;
        return null;
    }

    /** The host's grant for a holder that gained the feature, and the copies every party sheet gets from it. */
    private static Map<String, ObjectNode> granted() throws Exception {
        ObjectNode holder = sheet(true, false);
        EffectLifecycle.Result result = EffectLifecycle.watch(holder, sheet(false, false), "warrior", FOLDS);
        assertEquals(List.of(), result.problems());
        Map<String, ObjectNode> party = party(holder);
        LinkedGrants.synchronize(party, copy(party));
        return party;
    }

    @Test
    void theHostAppliesTheGrantWhenTheFeatureAppearsAndEveryMemberGetsTheSharedMove() throws Exception {
        Map<String, ObjectNode> party = granted();
        // The holder holds the grant (one effect, not removable by the sheet's own rules) and its own copy; the others a copy.
        assertEquals(List.of(GRANT, "Martial Preparation"), keys(party.get("warrior")));
        assertEquals(List.of("Martial Preparation"), keys(party.get("ally")));
        assertEquals(List.of("Martial Preparation"), keys(party.get("offline")));
        JsonNode grant = party.get("warrior").path("effects").path(0);
        assertEquals("manual", grant.path("until").asText());
        assertEquals("Martial Preparation", grant.path("source").asText());
        // The copy is what the browser's rest reads (the fixture's copy: the same effect, with the downtime action in its automation).
        for (String id : List.of("warrior", "ally", "offline")) {
            JsonNode copy = linkedCopy(party.get(id));
            assertTrue(copy != null, id + " has the linked copy");
            JsonNode expected = FIXTURE.path("copy");
            for (String field : List.of("key", "name", "kind", "until", "stacking", "text", "automation"))
                assertEquals(expected.path(field), copy.path(field), id + " " + field);
            assertEquals("warrior", copy.path("sourceActorId").asText(), id);
            assertEquals("Martial Preparation", copy.path("source").asText(), id);
            assertEquals(0, copy.path("params").size(), id);
            JsonNode action = null;
            for (JsonNode rule : copy.path("automation").path("rules")) if ("action".equals(rule.path("trigger").path("type").asText())) action = rule;
            assertTrue(action != null, id + " has the shared action");
            assertEquals("downtime", action.path("trigger").path("timing").asText(), id);
        }
    }

    @Test
    void theGrantIsAppliedOnceAndStaysRemovedUntilTheFeatureIsGainedAgain() throws Exception {
        Map<String, ObjectNode> party = granted();
        ObjectNode holder = party.get("warrior");
        // A later save of the same sheet crosses no edge: nothing is applied twice.
        ObjectNode again = holder.deepCopy();
        assertEquals(List.of(), EffectLifecycle.watch(again, holder, "warrior", FOLDS).problems());
        assertEquals(1, keys(again).stream().filter(GRANT::equals).count());
        // Dismissing the grant does not bring it back while the feature stays (the K5 convention: the transition decides).
        ObjectNode dismissed = holder.deepCopy();
        dismissed.set("effects", MAPPER.createArrayNode());
        EffectLifecycle.watch(dismissed, holder, "warrior", FOLDS);
        assertFalse(keys(dismissed).contains(GRANT));
        // Gaining the feature applies it again.
        ObjectNode regained = dismissed.deepCopy();
        EffectLifecycle.watch(regained, sheet(false, false), "warrior", FOLDS);
        assertTrue(keys(regained).contains(GRANT));
    }

    @Test
    void theGrantAndEveryCopyGoWhenTheFeatureGoes() throws Exception {
        Map<String, ObjectNode> party = granted();
        Map<String, ObjectNode> previous = copy(party);
        ObjectNode holder = party.get("warrior");
        holder.set("features", MAPPER.createArrayNode());
        assertEquals(List.of(), EffectLifecycle.watch(holder, previous.get("warrior"), "warrior", FOLDS).problems());
        assertFalse(keys(holder).contains(GRANT), "the exit rule removes the grant the source applied");
        LinkedGrants.synchronize(party, previous);
        for (String id : List.of("warrior", "ally", "offline"))
            assertTrue(linkedCopy(party.get(id)) == null, id + " has no copy of a grant that is gone");
    }

    @Test
    void v1sHostLeavesAV2SheetAndItsCopiesAlone() throws Exception {
        Map<String, ObjectNode> party = granted();
        Map<String, ObjectNode> before = copy(party);
        WarriorAutomation.synchronizeDowntime(party);
        assertEquals(before, party, "synchronizeDowntime reads only the v1 partyDowntime field");
        // And it still gives a v1 holder's party the v1 copy (kept until task M).
        Map<String, ObjectNode> v1 = party(sheet(true, true));
        WarriorAutomation.synchronizeDowntime(v1);
        assertTrue(v1.get("ally").path("effects").path(0).path("partyDowntimeGrant").asBoolean());
        assertEquals(0, v1.get("warrior").path("effects").size());
    }
}
