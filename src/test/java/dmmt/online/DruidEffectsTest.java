package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class DruidEffectsTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** The test aura feature: an aura whose applied effect grants every party member an optional roll bonus (a party grant). */
    private static JsonNode auraFeature() {
        for (JsonNode feature : TestCatalogs.entry("classes", "test-class-party-aura-specialization").path("features"))
            if (feature.path("automation").toString().contains("partyGrant")) return feature;
        throw new AssertionError("No party grant in the test catalog");
    }

    /** The granted effect's definition (the aura's partyGrant). */
    private static JsonNode granted() {
        return auraFeature().path("automation").path("rules").get(0).path("steps").get(0).path("effect").path("partyGrant");
    }

    /** The aura effect the test aura feature applies, with its party grant (the aura's held instance). */
    private static ObjectNode earthAura(String id) throws Exception {
        for (JsonNode feature : java.util.List.of(auraFeature()))
            if (feature.path("automation").toString().contains("partyGrant")) {
                ObjectNode definition = (ObjectNode) feature.path("automation").path("rules").get(0).path("steps").get(0).path("effect").deepCopy();
                definition.put("id", id).put("until", definition.path("duration").asText()).put("source", feature.path("name").asText());
                definition.remove("duration");
                return definition;
            }
        throw new AssertionError("No party grant in the test catalog");
    }

    @Test
    void earthOptionsReachAllCharactersRemainOptionalAndEndWithSourceAura() throws Exception {
        ObjectNode druid = MAPPER.createObjectNode();
        druid.putArray("effects").add(earthAura("aura-1"));
        ObjectNode ally = MAPPER.createObjectNode();
        ObjectNode offline = MAPPER.createObjectNode();
        Map<String, ObjectNode> sheets = new LinkedHashMap<>();
        sheets.put("druid", druid); sheets.put("ally", ally); sheets.put("offline", offline);
        PartyGrants.synchronize(sheets);
        for (ObjectNode sheet : sheets.values()) {
            var grant = java.util.stream.StreamSupport.stream(sheet.path("effects").spliterator(), false)
                    .filter(e -> e.has(PartyGrants.FROM)).findFirst().orElseThrow();
            // A v2 instance whose optional before-roll rule adds +1 to Strength rolls, from the aura's data.
            var rule = grant.path("automation").path("rules").get(0);
            assertEquals(granted().path("effect").path("automation").path("rules").get(0), rule);
            assertEquals(1, rule.path("steps").get(0).path("value").asInt());
            assertEquals("optional", rule.path("trigger").path("activation").asText());
            assertEquals("trait:Strength", rule.path("trigger").path("on").asText());
            assertEquals(granted().path("effect").path("name").asText(), grant.path("name").asText());
            assertEquals(auraFeature().path("name").asText(), grant.path("source").asText());
            assertEquals("druid", grant.path("sourceActorId").asText());
            assertEquals("manual", grant.path("until").asText());
            assertFalse(grant.has("duration"));
            assertEquals(granted().path("dismiss").asText(), grant.path(PartyGrants.DISMISS).asText());
        }
        PartyGrants.synchronize(sheets);
        assertEquals(1, ally.path("effects").size());
        // A copy the owner lost is given again while the grant is held.
        ally.withArray("effects").removeAll();
        PartyGrants.synchronize(sheets);
        assertEquals(1, ally.path("effects").size());
        // The aura ends (its while condition, with the channel): every copy ends with it.
        druid.withArray("effects").removeAll();
        PartyGrants.synchronize(sheets);
        assertEquals(0, druid.path("effects").size());
        assertEquals(0, ally.path("effects").size());
        assertEquals(0, offline.path("effects").size());
    }

    @Test
    void onlyTheEndingCastersGrantIsRemoved() throws Exception {
        ObjectNode first = MAPPER.createObjectNode();
        first.putArray("effects").add(earthAura("aura-1"));
        ObjectNode second = first.deepCopy();
        Map<String, ObjectNode> sheets = new LinkedHashMap<>(Map.of("first", first, "second", second));
        PartyGrants.synchronize(sheets);
        first.withArray("effects").removeAll();
        PartyGrants.synchronize(sheets);
        assertEquals(1, first.path("effects").size());
        assertEquals("second", first.path("effects").get(0).path("sourceActorId").asText());
    }

    /** No effect is found by its name: a held effect named like the aura grants nothing without its partyGrant. */
    @Test
    void namesGrantNothingAndPreTx3cCopiesAreReplacedFromData() throws Exception {
        ObjectNode druid = (ObjectNode) MAPPER.readTree("""
                {"effects":[{"name":"Channeling: Earth"},{"name":"Elemental Aura: Earth"}]}
                """);
        ObjectNode ally = (ObjectNode) MAPPER.readTree("""
                {"effects":[{"id":"earth-aura-druid","name":"Elemental Aura: Earth - Strength","sourceActorId":"druid","earthAuraGrant":true}]}
                """);
        Map<String, ObjectNode> sheets = new LinkedHashMap<>(Map.of("druid", druid, "ally", ally));
        PartyGrants.synchronize(sheets);
        // An older copy is kept while its druid's aura has no partyGrant (no compendium, or its source not found).
        assertEquals(1, ally.path("effects").size());
        assertTrue(ally.path("effects").get(0).path("earthAuraGrant").asBoolean());
        assertEquals(2, druid.path("effects").size());
        // An aura applied before its definition declared the grant takes it from the catalog copy on hydration.
        ObjectNode stored = earthAura("aura-1");
        JsonNode grant = stored.remove("partyGrant");
        druid.withArray("effects").removeAll().add(stored);
        ObjectNode catalog = MAPPER.createObjectNode();
        catalog.putArray("rules").addObject().putArray("steps").addObject().put("type", "applyEffect")
                .set("effect", earthAura("definition").put("duration", "rest"));
        PartyGrants.migrateStored(druid, name -> auraFeature().path("name").asText().equals(name) ? catalog : null);
        assertEquals(grant, druid.path("effects").get(0).path("partyGrant"));
        PartyGrants.synchronize(sheets);
        // Its druid's aura now carries the grant: the old copy is replaced by the data-built one.
        assertEquals(1, ally.path("effects").size());
        assertFalse(ally.path("effects").get(0).has("earthAuraGrant"));
        assertTrue(ally.path("effects").get(0).has(PartyGrants.FROM));
    }

    @Test
    void lastHpRemovesTheTransformationForm() throws Exception {
        ObjectNode sheet = (ObjectNode) MAPPER.readTree("""
                {"hp":{"on":6,"slots":6},"effects":[
                 {"name":"Beastform: Armored Sentry","transformation":{"label":"Beastform"}},
                 {"name":"Blessing"}]}
                """);
        DruidEffects.normalize(sheet);
        assertEquals(1, sheet.path("effects").size());
        assertEquals("Blessing", sheet.path("effects").get(0).path("name").asText());
    }

    @Test
    void raptorRerollsEachLowDieOnceAndCountsRerollsAgainstHostLimit() {
        var result = new DiceRoller.Result("3d10+11", List.of(1, 3, 8), 23);
        Random low = new Random() { @Override public int nextInt(int bound) { return 0; } };
        var rerolled = DiceRoller.rerollBelow(result, 3, 4, low);
        assertEquals(List.of(1, 3, 8), rerolled.rolls());
        assertEquals(23, rerolled.total());
        Random high = new Random() { @Override public int nextInt(int bound) { return bound - 1; } };
        assertEquals(List.of(10, 3, 8), DiceRoller.rerollBelow(result, 3, 4, high).rolls());
        assertThrows(IllegalArgumentException.class, () -> DiceRoller.rerollBelow(result, 4, 4, high));
        assertThrows(IllegalArgumentException.class, () -> DiceRoller.rerollBelow(result, 0, 20, high));
    }
}
