package dmmt.online;

import dmmt.testkit.Sheets;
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
 * A feature sharing a downtime move with the party keeps two host-applied watch rules; the host applies the grant effect when the
 * feature appears ({@link EffectLifecycle#watch}), {@link LinkedGrants} gives every party sheet the linked effect that carries the
 * downtime action (the rest dialog lists it), and both go when the feature goes. The feature ("Test Party Drill" of the test subclass
 * {@code test-class-drill-path-foundation}), its grant and the member's copy come from {@code k4-party-downtime.json}, which the
 * browser test {@code party-downtime.test.ts} writes.
 */
class MartialPreparationGrantsTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Function<ObjectNode, PassiveStatFold> FOLDS = sheet -> CharacterSheetRules.lifecycleFold(sheet, 0, Set.of());
    private static final JsonNode FIXTURE;

    static {
        try (InputStream in = MartialPreparationGrantsTest.class.getResourceAsStream("/daggerheart/automation-v2/k4-party-downtime.json")) {
            FIXTURE = MAPPER.readTree(in);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** The feature's name (the grant's and the copies' source), the grant's key and the copy's key. */
    private static final String FEATURE = FIXTURE.path("name").asText();
    private static final String GRANT = FIXTURE.path("grant").path("key").asText();
    private static final String SHARED = FIXTURE.path("copy").path("key").asText();

    private static ObjectNode sheet(boolean withFeature) throws Exception {
        ObjectNode sheet = Sheets.character().level(5).put("className", "Test Class").put("subclass", "Drill Path")
                .emptyList("carriedArmor").put("ancestry", "Test Ancestry").put("community", "Test Community").build();
        if (withFeature) {
            ObjectNode feature = sheet.withArray("features").addObject();
            feature.put("name", FEATURE).put("source", "Subclass").put("text", "").put("instanceId", "feat-1");
            feature.set("automation", FIXTURE.path("automation").deepCopy());
        }
        return sheet;
    }

    private static Map<String, ObjectNode> party(ObjectNode holder) throws Exception {
        Map<String, ObjectNode> party = new LinkedHashMap<>();
        party.put("warrior", holder);
        party.put("ally", sheet(false));
        party.put("offline", sheet(false));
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
        ObjectNode holder = sheet(true);
        EffectLifecycle.Result result = EffectLifecycle.watch(holder, sheet(false), "warrior", FOLDS);
        assertEquals(List.of(), result.problems());
        Map<String, ObjectNode> party = party(holder);
        LinkedGrants.synchronize(party, copy(party));
        return party;
    }

    @Test
    void theHostAppliesTheGrantWhenTheFeatureAppearsAndEveryMemberGetsTheSharedMove() throws Exception {
        Map<String, ObjectNode> party = granted();
        // The holder holds the grant (one effect, not removable by the sheet's own rules) and its own copy; the others a copy.
        assertEquals(List.of(GRANT, SHARED), keys(party.get("warrior")));
        assertEquals(List.of(SHARED), keys(party.get("ally")));
        assertEquals(List.of(SHARED), keys(party.get("offline")));
        JsonNode grant = party.get("warrior").path("effects").path(0);
        assertEquals("manual", grant.path("until").asText());
        assertEquals(FEATURE, grant.path("source").asText());
        // The copy is what the browser's rest reads (the fixture's copy: the same effect, with the downtime action in its automation).
        for (String id : List.of("warrior", "ally", "offline")) {
            JsonNode copy = linkedCopy(party.get(id));
            assertTrue(copy != null, id + " has the linked copy");
            JsonNode expected = FIXTURE.path("copy");
            for (String field : List.of("key", "name", "kind", "until", "stacking", "text", "automation"))
                assertEquals(expected.path(field), copy.path(field), id + " " + field);
            assertEquals("warrior", copy.path("sourceActorId").asText(), id);
            assertEquals(FEATURE, copy.path("source").asText(), id);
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
        // Dismissing the grant does not bring it back while the feature stays (as for every watch rule: the transition decides).
        ObjectNode dismissed = holder.deepCopy();
        dismissed.set("effects", MAPPER.createArrayNode());
        EffectLifecycle.watch(dismissed, holder, "warrior", FOLDS);
        assertFalse(keys(dismissed).contains(GRANT));
        // Gaining the feature applies it again.
        ObjectNode regained = dismissed.deepCopy();
        EffectLifecycle.watch(regained, sheet(false), "warrior", FOLDS);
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
}
