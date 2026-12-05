package dmmt.online;

import dmmt.testkit.Sheets;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The host half of {@link LinkedGrants} (v2 {@code Effect.linked}): the party grant of the test feature "Test Linked Grant"
 * ({@code test-class-linked-path-foundation}) gives every party member a copy, and the copies follow the grant.
 */
class LinkedGrantsTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String FEATURE = "Test Linked Grant";

    /** A sheet the stat rules can read (as DmCustomEffectInstancesTest's). */
    private static ObjectNode sheet() {
        return Sheets.character().level(2).put("evasion", 10).track("hp", 0, 6, 12).track("stress", 0, 6, 12).build();
    }

    /** The grant effect the test feature's action applies. */
    private static JsonNode grant() {
        for (JsonNode feature : TestCatalogs.entry("classes", "test-class-linked-path-foundation").path("features"))
            if (FEATURE.equals(feature.path("name").asText()))
                return feature.path("automation").path("rules").get(0).path("steps").get(0).path("effect");
        throw new IllegalArgumentException(FEATURE);
    }

    /** The v2 grant effect as the batch stores it on its holder (AutomationBatch.apply). */
    private static ObjectNode v2Instance(JsonNode definition, String id, String holder, String source) {
        ObjectNode effect = definition.deepCopy();
        effect.put("id", id).put("until", definition.path("duration").asText());
        effect.remove("duration");
        effect.put("source", source).put("sourceActorId", holder).put("sourceKey", "feat:" + source);
        effect.putObject("params");
        return effect;
    }

    private static ObjectNode v2Holder() {
        ObjectNode holder = sheet();
        holder.withArray("effects").add(v2Instance(grant(), "grant", "holder", FEATURE));
        return holder;
    }

    private static Map<String, ObjectNode> copy(Map<String, ObjectNode> sheets) {
        Map<String, ObjectNode> result = new LinkedHashMap<>();
        sheets.forEach((id, sheet) -> result.put(id, sheet.deepCopy()));
        return result;
    }

    private static List<JsonNode> copies(JsonNode sheet) {
        List<JsonNode> result = new ArrayList<>();
        for (JsonNode effect : sheet.path("effects")) if (effect.has(LinkedGrants.FROM)) result.add(effect);
        return result;
    }

    private static Map<String, ObjectNode> party(ObjectNode holder) throws Exception {
        Map<String, ObjectNode> party = new LinkedHashMap<>();
        party.put("holder", holder);
        party.put("ally", sheet());
        party.put("offline", sheet());
        return party;
    }

    @Test
    void aRecipientThatRemovedItsCopyIsNotGivenItAgainAndANewMemberIs() throws Exception {
        Map<String, ObjectNode> party = party(v2Holder());
        LinkedGrants.synchronize(party, copy(party));
        Map<String, ObjectNode> previous = copy(party);
        ((ArrayNode) party.get("ally").path("effects")).removeAll();
        // A stale saved grant that lost its recipients keeps the host's list.
        ((ObjectNode) party.get("holder").path("effects").get(0)).remove(LinkedGrants.RECIPIENTS);
        party.put("newcomer", sheet());
        LinkedGrants.synchronize(party, previous);
        assertTrue(copies(party.get("ally")).isEmpty());
        assertEquals(1, copies(party.get("newcomer")).size());
        assertEquals(1, copies(party.get("holder")).size());
        assertEquals(MAPPER.valueToTree(List.of("holder", "ally", "offline", "newcomer")),
                party.get("holder").path("effects").get(0).path(LinkedGrants.RECIPIENTS));
    }

    @Test
    void copiesEndWithTheirGrantAndANewActivationGrantsAgain() throws Exception {
        Map<String, ObjectNode> party = party(v2Holder());
        LinkedGrants.synchronize(party, copy(party));
        // The holder casts again: replaceKey stacking replaced the grant instance with a new one.
        Map<String, ObjectNode> previous = copy(party);
        ArrayNode effects = (ArrayNode) party.get("holder").path("effects");
        for (int i = effects.size() - 1; i >= 0; i--) if (!effects.get(i).has(LinkedGrants.FROM)) effects.remove(i);
        effects.add(v2Instance(grant(), "again", "holder", FEATURE));
        ((ArrayNode) party.get("ally").path("effects")).removeAll();
        LinkedGrants.synchronize(party, previous);
        for (ObjectNode sheet : party.values()) {
            assertEquals(List.of("holder:again"), copies(sheet).stream().map(effect -> effect.path(LinkedGrants.FROM).asText()).toList());
        }
        // The grant ends (a rest or a manual removal): every copy goes.
        previous = copy(party);
        for (int i = effects.size() - 1; i >= 0; i--) if (!effects.get(i).has(LinkedGrants.FROM)) effects.remove(i);
        LinkedGrants.synchronize(party, previous);
        for (ObjectNode sheet : party.values()) assertTrue(copies(sheet).isEmpty());
        // LinkedGrants ignores an effect without a v2 linked grant (a leftover v1 grant marker).
        ObjectNode v1Holder = sheet();
        v1Holder.withArray("effects").addObject().put("name", "Test Old Grant").put("kind", "buff").put("until", "scene")
                .put("witchGrant", "moonbeam");
        Map<String, ObjectNode> v1Party = party(v1Holder);
        LinkedGrants.synchronize(v1Party, copy(v1Party));
        for (ObjectNode sheet : v1Party.values()) assertTrue(copies(sheet).isEmpty());
    }

    @Test
    void theBatchStoresALinkedGrantAndRefusesALinkedEffectThatGrantsAnother() {
        Map<String, ObjectNode> sheets = new LinkedHashMap<>();
        ObjectNode hero = MAPPER.createObjectNode();
        hero.putArray("features").addObject().put("instanceId", "f-1").put("name", "Test Linked Grant");
        hero.putArray("effects");
        sheets.put("hero", hero);
        java.util.function.Function<Boolean, ObjectNode> request = nested -> {
            ObjectNode body = MAPPER.createObjectNode().put("version", 1).put("actorId", "hero").put("rule", "action-use").put("label", FEATURE);
            body.putObject("source").put("key", "f-1").put("name", FEATURE);
            body.putObject("sources").putObject("f-1").putNull("expected").put("kind", "feature").put("name", FEATURE);
            ObjectNode apply = body.putArray("operations").addObject().put("type", "applyEffect").put("holder", "hero").put("id", "g-1").put("source", "f-1");
            ObjectNode effect = apply.putObject("effect").put("key", FEATURE).put("name", FEATURE).put("kind", "buff")
                    .put("duration", "scene").put("stacking", "replaceKey");
            ObjectNode linked = effect.putObject("linked").put("to", "party").putObject("effect").put("key", "Test Linked Benefits")
                    .put("name", "Test Linked Benefits").put("kind", "buff").put("duration", "scene").put("stacking", "replaceKey");
            if (nested) linked.putObject("linked").put("to", "party").set("effect", linked.deepCopy());
            apply.putObject("params");
            return body;
        };
        AutomationBatch.apply(request.apply(false), "hero", sheets, 0);
        assertEquals("party", hero.path("effects").get(0).path("linked").path("to").asText());
        Map<String, ObjectNode> fresh = new LinkedHashMap<>(Map.of("hero", hero.deepCopy()));
        ((ArrayNode) fresh.get("hero").path("effects")).removeAll();
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class,
                () -> AutomationBatch.apply(request.apply(true), "hero", fresh, 0)).status());
    }
}
