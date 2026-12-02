package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Task K2, the host halves: {@link LinkedGrants} (v2 {@code Effect.linked}) against v1's {@link WitchEffects} for the circle and
 * moonbeam grants, and the applying actor's damage producer of {@code actor: "source"} ends against v1's
 * {@code endOnSourceSevere} removal. The fixture is written by k2-linked-grants.test.ts (the converter's output).
 */
class LinkedGrantsTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode fixture() throws Exception {
        try (InputStream in = LinkedGrantsTest.class.getResourceAsStream("/daggerheart/automation-v2/k2-linked-grants.json")) {
            return MAPPER.readTree(in);
        }
    }

    /** A sheet the stat rules can read (as DmCustomEffectsV2Test's). */
    private static ObjectNode sheet() throws Exception {
        return (ObjectNode) MAPPER.readTree(("{'name':'Ash','level':2,'evasion':10,'proficiency':{'on':1},'traits':[],'hp':{'on':0,'slots':6,'total':12},"
                + "'stress':{'on':0,'slots':6,'total':12},'armorTrack':{'on':0,'slots':0},'hope':{'on':2,'slots':6},'features':[],'heritage':[],"
                + "'loadout':[],'vault':[],'activeWeapons':[],'carriedWeapons':[],'inventory':[],'resources':{},'effects':[]}").replace('\'', '"'));
    }

    private static JsonNode grant(String kind) throws Exception {
        for (JsonNode grant : fixture().path("grants")) if (kind.equals(grant.path("kind").asText())) return grant;
        throw new IllegalArgumentException(kind);
    }

    /** The v2 grant effect as the G1 batch stores it on its holder (AutomationBatch.apply). */
    private static ObjectNode v2Instance(JsonNode definition, String id, String holder, String source) {
        ObjectNode effect = definition.deepCopy();
        effect.put("id", id).put("until", definition.path("duration").asText());
        effect.remove("duration");
        effect.put("source", source).put("sourceActorId", holder).put("sourceKey", "feat:" + source);
        effect.putObject("params");
        return effect;
    }

    private static ObjectNode v2Holder(String kind) throws Exception {
        JsonNode grant = grant(kind);
        ObjectNode holder = sheet();
        holder.withArray("effects").add(v2Instance(grant.path("v2"), "grant", "witch", grant.path("feature").asText()));
        holder.withObject("/resources").put("circle-of-power", 2);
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
        party.put("witch", holder);
        party.put("ally", sheet());
        party.put("offline", sheet());
        return party;
    }

    @Test
    void theFixturesV1LinkedEffectsAreV1sOwn() throws Exception {
        for (String kind : List.of("circle", "moonbeam")) {
            JsonNode grant = grant(kind);
            ObjectNode caster = MAPPER.createObjectNode();
            ObjectNode marker = ((ObjectNode) grant.path("v1").deepCopy()).put("id", "grant")
                    .put("sourceKey", "feat:" + grant.path("feature").asText());
            caster.putArray("effects").add(marker);
            caster.putObject("resources").put("circle-of-power", 2);
            Map<String, ObjectNode> sheets = new LinkedHashMap<>(Map.of("witch", caster, "ally", MAPPER.createObjectNode()));
            WitchEffects.synchronize(sheets, copy(sheets));
            JsonNode linked = null;
            for (JsonNode effect : sheets.get("ally").path("effects")) if (effect.has("witchLinked")) linked = effect;
            assertEquals(fixture().path("v1Linked").path(kind), linked, kind);
        }
    }

    @Test
    void everyPartySheetGetsTheLinkedEffectOnceWithV1sTotals() throws Exception {
        for (String kind : List.of("circle", "moonbeam")) {
            Map<String, ObjectNode> party = party(v2Holder(kind));
            LinkedGrants.synchronize(party, copy(party));
            JsonNode v1 = fixture().path("v1Linked").path(kind);
            for (var entry : party.entrySet()) {
                List<JsonNode> copies = copies(entry.getValue());
                assertEquals(1, copies.size(), kind + " " + entry.getKey());
                JsonNode copy = copies.getFirst();
                assertEquals("witch:grant", copy.path(LinkedGrants.FROM).asText());
                for (String field : List.of("name", "kind", "until", "text", "source", "sourceActorId", "sourceKey"))
                    assertEquals(v1.path(field), copy.path(field), kind + " " + field);
                // The recipient's stats are v1's: the same Evasion and thresholds as with v1's linked effect.
                ObjectNode withV1 = sheet();
                withV1.withArray("effects").add(v1.deepCopy());
                ObjectNode withV2 = sheet();
                withV2.withArray("effects").add(copy.deepCopy());
                BrowserStatRules rules1 = CharacterSheetRules.browserRules(withV1, 0, Set.of());
                BrowserStatRules rules2 = CharacterSheetRules.browserRules(withV2, 0, Set.of());
                assertEquals(rules1.evasion(), rules2.evasion(), kind);
                assertEquals(rules1.majorThreshold(), rules2.majorThreshold(), kind);
                assertEquals(rules1.severeThreshold(), rules2.severeThreshold(), kind);
                if ("circle".equals(kind)) assertEquals(CharacterSheetRules.browserRules(sheet(), 0, Set.of()).evasion() + 2, rules2.evasion());
            }
            assertEquals(MAPPER.valueToTree(List.of("witch", "ally", "offline")),
                    party.get("witch").path("effects").get(0).path(LinkedGrants.RECIPIENTS), kind);
            // Each copy is a valid v2 effect source (read through the P4 accessor, as the stat fold does).
            var automation = dmmt.online.automation.SourceAutomation.of(copies(party.get("ally")).getFirst().path("automation"));
            assertTrue(automation.isV2() && automation.validate("classes", "copy").valid(), kind);
        }
    }

    @Test
    void aRecipientThatRemovedItsCopyIsNotGivenItAgainAndANewMemberIs() throws Exception {
        Map<String, ObjectNode> party = party(v2Holder("circle"));
        LinkedGrants.synchronize(party, copy(party));
        Map<String, ObjectNode> previous = copy(party);
        ((ArrayNode) party.get("ally").path("effects")).removeAll();
        // A stale saved grant that lost its recipients keeps the host's list.
        ((ObjectNode) party.get("witch").path("effects").get(0)).remove(LinkedGrants.RECIPIENTS);
        party.put("newcomer", sheet());
        LinkedGrants.synchronize(party, previous);
        assertTrue(copies(party.get("ally")).isEmpty());
        assertEquals(1, copies(party.get("newcomer")).size());
        assertEquals(1, copies(party.get("witch")).size());
        assertEquals(MAPPER.valueToTree(List.of("witch", "ally", "offline", "newcomer")),
                party.get("witch").path("effects").get(0).path(LinkedGrants.RECIPIENTS));
    }

    @Test
    void copiesEndWithTheirGrantAndANewActivationGrantsAgainAsV1() throws Exception {
        Map<String, ObjectNode> party = party(v2Holder("circle"));
        LinkedGrants.synchronize(party, copy(party));
        // The holder casts again: replaceKey stacking replaced the grant instance with a new one.
        Map<String, ObjectNode> previous = copy(party);
        ArrayNode effects = (ArrayNode) party.get("witch").path("effects");
        for (int i = effects.size() - 1; i >= 0; i--) if (!effects.get(i).has(LinkedGrants.FROM)) effects.remove(i);
        effects.add(v2Instance(grant("circle").path("v2"), "again", "witch", "Circle of Power"));
        ((ArrayNode) party.get("ally").path("effects")).removeAll();
        LinkedGrants.synchronize(party, previous);
        for (ObjectNode sheet : party.values()) {
            assertEquals(List.of("witch:again"), copies(sheet).stream().map(effect -> effect.path(LinkedGrants.FROM).asText()).toList());
        }
        // The grant ends (its pool emptied, a rest or a manual removal): every copy goes, as v1.
        previous = copy(party);
        for (int i = effects.size() - 1; i >= 0; i--) if (!effects.get(i).has(LinkedGrants.FROM)) effects.remove(i);
        LinkedGrants.synchronize(party, previous);
        for (ObjectNode sheet : party.values()) assertTrue(copies(sheet).isEmpty());
        // v1's WitchEffects ignores v2 grants, and LinkedGrants ignores v1 markers.
        Map<String, ObjectNode> v2Party = party(v2Holder("moonbeam"));
        WitchEffects.synchronize(v2Party, copy(v2Party));
        for (ObjectNode sheet : v2Party.values()) for (JsonNode effect : sheet.path("effects")) assertFalse(effect.has("witchLinked"));
        ObjectNode v1Holder = sheet();
        v1Holder.withArray("effects").add(grant("moonbeam").path("v1").deepCopy());
        Map<String, ObjectNode> v1Party = party(v1Holder);
        LinkedGrants.synchronize(v1Party, copy(v1Party));
        for (ObjectNode sheet : v1Party.values()) assertTrue(copies(sheet).isEmpty());
    }

    @Test
    void theBatchStoresALinkedGrantAndRefusesALinkedEffectThatGrantsAnother() {
        Map<String, ObjectNode> sheets = new LinkedHashMap<>();
        ObjectNode hero = MAPPER.createObjectNode();
        hero.putArray("features").addObject().put("instanceId", "f-1").put("name", "Moonbeam");
        hero.putArray("effects");
        sheets.put("hero", hero);
        java.util.function.Function<Boolean, ObjectNode> request = nested -> {
            ObjectNode body = MAPPER.createObjectNode().put("version", 1).put("actorId", "hero").put("rule", "action-use").put("label", "Moonbeam");
            body.putObject("source").put("key", "f-1").put("name", "Moonbeam");
            body.putObject("sources").putObject("f-1").putNull("expected").put("kind", "feature").put("name", "Moonbeam");
            ObjectNode apply = body.putArray("operations").addObject().put("type", "applyEffect").put("holder", "hero").put("id", "g-1").put("source", "f-1");
            ObjectNode effect = apply.putObject("effect").put("key", "Moonbeam source").put("name", "Moonbeam source").put("kind", "buff")
                    .put("duration", "scene").put("stacking", "replaceKey");
            ObjectNode linked = effect.putObject("linked").put("to", "party").putObject("effect").put("key", "Moonbeam benefits")
                    .put("name", "Moonbeam benefits").put("kind", "buff").put("duration", "scene").put("stacking", "replaceKey");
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

    /** v1's removal and v2's source ends agree for every holder and severity (the host producer of endOnSourceSevere). */
    @Test
    void theApplyingActorsSevereDamageEndsItsEffectsOnEveryHolderAsV1() throws Exception {
        for (JsonNode entry : fixture().path("sourceSevere")) {
            String name = entry.path("feature").asText();
            for (String holder : List.of("caster", "ally")) for (String applier : List.of("caster", "other")) {
                for (int severity : List.of(2, 3, 4)) {
                    ObjectNode v1 = ((ObjectNode) entry.path("v1").deepCopy()).put("id", "e").put("sourceActorId", applier);
                    // v1's host removes it only when it hears of Severe or worse damage (the browser notifies only those).
                    boolean v1Ends = severity >= 3 && OnlineSessionServer.v1EndsOnSourceSevere(v1, holder, "caster");
                    ObjectNode sheet = sheet();
                    ObjectNode instance = v2Instance(entry.path("v2"), "e", applier, name);
                    sheet.withArray("effects").add(instance);
                    boolean v2Ends = HostEffectLifecycle.afterSourceDamage(sheet, holder, "caster", severity, new Campaign());
                    assertEquals(v1Ends, v2Ends, name + " holder " + holder + " applier " + applier + " severity " + severity);
                    assertEquals(v2Ends, sheet.path("effects").isEmpty());
                }
            }
            // v1's unsourced own effect (no sourceActorId) ends too; a v2 instance always names its applier.
            assertTrue(OnlineSessionServer.v1EndsOnSourceSevere(entry.path("v1"), "caster", "caster"));
        }
    }
}
