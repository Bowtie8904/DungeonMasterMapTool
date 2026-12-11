package dmmt.online.automation;

import dmmt.testkit.Sheets;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static dmmt.testkit.Json.json;

/** The host automation accessor ({@link SourceAutomation}). */
class SourceAutomationTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static final JsonNode V1 = json("""
            {"modifiers":[{"stat":"proficiency","value":1}],"reloading":{"dice":"1d6","fail":1}}""");

    // The rules carry their required texts (TestTexts), as the converter writes them.
    private static final JsonNode V2 = TestTexts.filled(json("""
            {"rules":[
              {"id":"limits","trigger":{"type":"passive"},"steps":[
                {"type":"counter","id":"source","max":1,"per":"rest"},
                {"type":"resource","id":"focus","label":"Focus","initial":2,"max":{"expr":"actor.level + 1"}},
                {"type":"state","id":"element","valueType":{"enum":["fire","ice"]},"initial":"fire"},
                {"type":"reloading","dice":{"count":1,"sides":6},"fail":1}]},
              {"id":"bonus","trigger":{"type":"passive"},"condition":{"expr":"actor.level >= 3"},"steps":[
                {"type":"modify","stat":"proficiency","value":1}]},
              {"id":"stance","label":"Take a stance","trigger":{"type":"action"},"steps":[
                {"type":"branch","condition":true,"then":[
                  {"type":"setMode","group":"stance","mode":"guard","effect":
                    {"key":"guard","name":"Guard","kind":"buff","duration":"manual","stacking":"stack"}}]}]}]}"""), "Stance");

    @Test
    void classifiesEachSourceWithoutConverting() {
        assertEquals(SourceAutomation.Version.NONE, SourceAutomation.of(null).version());
        assertEquals(SourceAutomation.Version.NONE, SourceAutomation.of(MissingNode.getInstance()).version());
        assertEquals(SourceAutomation.Version.NONE, SourceAutomation.of(json("\"text\"")).version());
        assertEquals(SourceAutomation.Version.V1, SourceAutomation.of(json("{}")).version());
        assertEquals(SourceAutomation.Version.V1, SourceAutomation.of(V1).version());
        assertEquals(SourceAutomation.Version.V2, SourceAutomation.of(V2).version());
        assertEquals(SourceAutomation.Origin.STORED, SourceAutomation.of(V1).origin());

        // No v1 view at all; a v1 source with fields is legacy and fails visibly, an empty object carries nothing.
        assertTrue(SourceAutomation.of(V1).isLegacy());
        assertFalse(SourceAutomation.of(json("{}")).isLegacy());
        assertFalse(SourceAutomation.of(V2).isLegacy());
        assertFalse(SourceAutomation.of(null).isLegacy());
        IllegalArgumentException legacy = assertThrows(IllegalArgumentException.class, () -> SourceAutomation.of(V1).requireCurrent("Feature"));
        assertTrue(legacy.getMessage().startsWith("Feature still uses version-1 automation"));
        SourceAutomation.of(V2).requireCurrent("Feature");
        SourceAutomation.of(null).requireCurrent("Feature");
        assertThrows(IllegalStateException.class, () -> SourceAutomation.of(V1).validate("classes", "Feature"));
        assertThrows(IllegalStateException.class, () -> SourceAutomation.of(V1).v2("classes", "Feature"));
    }

    @Test
    void catalogCopyWinsAndAMigratedSourceNeverRevivesTheStoredLegacyCopy() {
        SourceAutomation migrated = SourceAutomation.resolve(V2, V1);
        assertTrue(migrated.isV2());
        assertEquals(SourceAutomation.Origin.CATALOG, migrated.origin());
        assertFalse(migrated.isLegacy());

        SourceAutomation catalogV1 = SourceAutomation.resolve(V1, V2);
        assertTrue(catalogV1.isV1());
        assertEquals(SourceAutomation.Origin.CATALOG, catalogV1.origin());

        SourceAutomation uncatalogued = SourceAutomation.resolve(null, V1);
        assertTrue(uncatalogued.isLegacy());
        assertEquals(SourceAutomation.Origin.STORED, uncatalogued.origin());
        assertEquals(SourceAutomation.Version.NONE, SourceAutomation.resolve(null, MissingNode.getInstance()).version());
    }

    @Test
    void validatesTheAutomationBeforeExposingIt() {
        SourceAutomation.Validation valid = SourceAutomation.of(V2).validate("classes", "Stance");
        assertTrue(valid.valid(), valid.problem());
        assertSame(V2, valid.automation().raw());

        JsonNode invalid = json("""
                {"rules":[{"id":"a","trigger":{"type":"passive"},"steps":[{"type":"modify","stat":"nope","value":1}]}],
                 "modifiers":[]}""");
        SourceAutomation.Validation checked = SourceAutomation.of(invalid).validate("classes", "Broken");
        assertFalse(checked.valid());
        assertNull(checked.automation());
        assertTrue(checked.problem().contains("/rules/0/steps/0/stat"), checked.problem());
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> SourceAutomation.of(invalid).v2("classes", "Broken"));
        assertTrue(error.getMessage().startsWith("The v2 automation of Broken is invalid: "), error.getMessage());
    }

    @Test
    void anEqualSourceReusesTheCheckButKeepsItsOwnNode() {
        JsonNode copy = V2.deepCopy();
        SourceAutomation.Validation first = SourceAutomation.of(V2).validate("classes", "Stance");
        SourceAutomation.Validation again = SourceAutomation.of(copy).validate("classes", "Stance");
        assertTrue(again.valid(), again.problem());
        assertSame(V2, first.automation().raw());
        assertSame(copy, again.automation().raw());

        JsonNode invalid = json("""
                {"rules":[{"id":"a","trigger":{"type":"passive"},"steps":[{"type":"modify","stat":"nope","value":1}]}]}""");
        String problem = SourceAutomation.of(invalid).validate("classes", "Broken").problem();
        assertEquals(problem, SourceAutomation.of(invalid.deepCopy()).validate("classes", "Broken").problem());
        // The category is part of the check: the same automation as a weapon is checked on its own.
        assertNotNull(SourceAutomation.of(invalid).validate("weapons", "Broken").problem());
    }

    @Test
    void readsRulesStepsAndDeclarations() {
        SourceAutomation.V2 automation = SourceAutomation.of(V2).v2("classes", "Stance");
        assertEquals(List.of("limits", "bonus", "stance"), automation.rules().stream().map(SourceAutomation.Rule::id).toList());
        assertEquals(List.of("limits", "bonus"), automation.rules("passive").stream().map(SourceAutomation.Rule::id).toList());
        assertEquals("/rules/2", automation.rules("action").get(0).path());
        assertEquals(List.of(), automation.rules("roll"));

        List<SourceAutomation.Step> reloading = automation.steps("passive", "reloading");
        assertEquals(1, reloading.size());
        assertEquals("/rules/0/steps/3", reloading.get(0).path());
        assertEquals(6, reloading.get(0).node().path("dice").path("sides").asInt());

        SourceAutomation.Declarations declarations = automation.declarations();
        // Declarations sit in unconditional passive rules; mode groups come from any rule at any depth.
        assertEquals(List.of("focus"), automation.resources().stream().map(SourceAutomation.Declaration::id).toList());
        assertEquals("/rules/0/steps/1", automation.resources().get(0).step().path());
        assertEquals(List.of("source"), declarations.counters().stream().map(SourceAutomation.Declaration::id).toList());
        assertEquals(List.of("element"), declarations.states().stream().map(SourceAutomation.Declaration::id).toList());
        assertEquals(Set.of("stance"), declarations.modeGroups());
    }

    @Test
    void listsSharedPoolsAndPoolBindings() {
        JsonNode pools = json("""
                {"rules":[{"id":"pools","trigger":{"type":"passive"},"steps":[
                  {"type":"resource","id":"tokens","label":"Tokens","initial":0,"pool":"poison"},
                  {"type":"bindPool","id":"favor","pool":"favor","access":"read"}]}]}""");
        SourceAutomation.Validation validation = SourceAutomation.of(pools).validate("classes", "Pools");
        assertTrue(validation.valid(), validation.problem());
        SourceAutomation.Declarations declarations = validation.automation().declarations();
        assertEquals(List.of("tokens"), declarations.resources().stream().map(SourceAutomation.Declaration::id).toList());
        assertEquals("poison", declarations.resources().get(0).pool());
        assertEquals(List.of("favor"), declarations.bindings().stream().map(SourceAutomation.Declaration::id).toList());
        assertEquals("favor", declarations.bindings().get(0).pool());
        assertEquals("/rules/0/steps/1", declarations.bindings().get(0).step().path());
    }

    @Test
    void modeGroupsAreFoundInsideForEachAndTableSteps() {
        String effect = "{\"key\":\"k\",\"name\":\"N\",\"kind\":\"buff\",\"duration\":\"manual\",\"stacking\":\"stack\"}";
        JsonNode nested = json("""
                {"rules":[{"id":"shift","label":"Shift","trigger":{"type":"action"},"steps":[
                  {"type":"selectTargets","prompt":"Who","from":"allActors","includeSelf":true,"min":1,"max":1,"as":"targets"},
                  {"type":"forEach","collection":{"expr":"results.targets"},"item":"n","maxIterations":1,"steps":[
                    {"type":"setMode","group":"form","mode":"bear","effect":%1$s}]},
                  {"type":"table","dice":{"count":1,"sides":6},"outcomes":[
                    {"min":1,"max":3,"text":"Low"},
                    {"min":4,"text":"High","steps":[
                      {"type":"branch","condition":true,"then":[],"else":[
                        {"type":"setMode","group":"stance","mode":"guard","effect":%1$s}]}]}]}]}]}""".formatted(effect));
        SourceAutomation.Validation validation = SourceAutomation.of(TestTexts.filled(nested, "Shift")).validate("classes", "Shift");
        assertTrue(validation.valid(), validation.problem());
        assertEquals(List.of("form", "stance"), List.copyOf(validation.automation().declarations().modeGroups()));
        assertEquals(List.of(), validation.automation().resources());
    }

    private static JsonNode sheet(int level) {
        return Sheets.blank().name("Rook").level(level).emptyList("traits").proficiency(1).track("hp", 0, 6).track("stress", 0, 6)
                .track("armorTrack", 0, 3).track("hope", 2, 6).build();
    }

    @Test
    void evaluatesThroughTheHostSubsetWithTheSessionsDisabledActors() {
        JsonNode sheet = sheet(3);
        HostActor.Stats stats = new HostActor.Stats() {
            @Override public double proficiency() { return 1; }
            @Override public double spellcast() { return 0; }
            @Override public double trait(String name) { return 0; }
            @Override public double evasion() { return 10; }
            @Override public double armorScore() { return 0; }
            @Override public double majorThreshold() { return 0; }
            @Override public double severeThreshold() { return 0; }
        };
        HostEnv env = SourceAutomation.environment(sheet, "self", stats, Set.of(), Map.of("gm", Map.of("fear", 2)));
        SourceAutomation.V2 automation = SourceAutomation.of(V2).v2("classes", "Stance");
        assertEquals(4.0, SourceAutomation.evaluate(automation.resources().get(0).step().node().get("max"), env));
        assertEquals(2.0, SourceAutomation.evaluate(json("{\"expr\":\"gm.fear\"}"), env));
        assertTrue(SourceAutomation.applies(automation.rules("passive").get(0), env));
        assertTrue(SourceAutomation.applies(automation.rules("passive").get(1), env));
        assertFalse(SourceAutomation.applies(automation.rules("passive").get(1),
                SourceAutomation.environment(sheet(1), "self", stats, Set.of(), Map.of())));

        EvaluationException outside = assertThrows(EvaluationException.class,
                () -> SourceAutomation.evaluate(json("{\"expr\":\"track(actor, \\\"hope\\\")\"}"), env));
        assertEquals("unsupported", outside.code());
        assertThrows(NullPointerException.class, () -> SourceAutomation.environment(sheet, "self", stats, null, Map.of()));
    }
}
