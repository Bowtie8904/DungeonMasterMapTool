package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Carried items: sheet data errors surface as evaluation diagnostics with code {@code value}, never as crashes. */
class HostSheetDataErrorsTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static final HostActor.Stats STATS = new HostActor.Stats() {
        @Override public double proficiency() { return 2; }
        @Override public double spellcast() { return 1; }
        @Override public double evasion() { return 10; }
        @Override public double armorScore() { return 3; }
        @Override public double majorThreshold() { return 7; }
        @Override public double severeThreshold() { return 14; }
        @Override public double trait(String name) { return 1; }
    };

    private static JsonNode heroSheet() throws Exception {
        try (var in = HostSheetDataErrorsTest.class.getResourceAsStream("/daggerheart/automation-v2/evaluation-conformance.json")) {
            return JSON.readTree(in).get("sheets").get("hero");
        }
    }

    @Test
    void scarsCountAgainstTheDefaultHopeTotalWhenTheSheetHasNone() throws Exception {
        ObjectNode sheet = (ObjectNode) heroSheet().deepCopy();
        sheet.with("hope").remove("total");
        HostEnv env = HostEnv.forSheet(sheet, "self", STATS, Set.of(), Map.of());
        assertEquals(6.0, HostEvaluator.evaluate("actor.tracks.scars.max", env));
    }

    @Test
    void nestedJsonNullIsAValueError() throws Exception {
        EvaluationException error = assertThrows(EvaluationException.class,
                () -> HostValues.fromJson(JSON.readTree("{\"a\":[1,{\"b\":null}]}")));
        assertEquals("value", error.code());
        assertEquals("JSON null is not a runtime value", error.getMessage());
    }

    @Test
    void forSheetBuildsWithoutReadingAndFailsOnlyTheExpressionThatReadsBadData() throws Exception {
        Map<String, Object> extra = new HashMap<>();
        extra.put("params", null);
        extra.put("results", JSON.readTree("{\"total\":null}"));
        extra.put("gm", Map.of("fear", 3));
        ObjectNode sheet = (ObjectNode) heroSheet().deepCopy();
        sheet.remove("className");
        sheet.with("hope").remove("on");
        HostEnv env = HostEnv.forSheet(sheet, "self", STATS, Set.of(), extra);
        assertEquals(4.0, HostEvaluator.evaluate("gm.fear + 1", env));
        for (String expression : List.of("params.bonus", "results.total", "character.class", "actor.tracks.hope.current")) {
            EvaluationException error = assertThrows(EvaluationException.class, () -> HostEvaluator.evaluate(expression, env), expression);
            assertEquals("value", error.code(), expression + ": " + error.getMessage());
            assertTrue(error.diagnostic("/rules/0/condition").message().length() > 0);
        }
        assertEquals(4.0, HostEvaluator.evaluate("gm.fear + 1", env));
    }

    @Test
    void forSheetStillRequiresTheDisabledActorSet() throws Exception {
        JsonNode sheet = heroSheet();
        assertThrows(NullPointerException.class, () -> HostEnv.forSheet(sheet, "self", STATS, null, Map.of()));
    }

    @Test
    void foldReportsMalformedSheetDataAsTheSourceProblem() throws Exception {
        ObjectNode sheet = (ObjectNode) heroSheet().deepCopy();
        sheet.with("hope").remove("on");
        // The shared hero's companion declaration (a v2 source without an instance ID here) is not part of this check.
        for (JsonNode row : sheet.path("features")) if ("Test Companion".equals(row.path("name").asText())) ((ObjectNode) row).remove("automation");
        ObjectNode feature = sheet.withArray("features").addObject().put("name", "Hopeful").put("instanceId", "feat-900");
        feature.set("automation", JSON.readTree("""
                {"rules":[{"id":"hope","trigger":{"type":"passive"},
                  "steps":[{"type":"modify","stat":"proficiency","value":{"expr":"actor.tracks.hope.current"}}]}]}
                """));
        sheet.remove("automationState");
        PassiveStatFold fold = new PassiveStatFold(sheet, 0, Set.of(), STATS);
        List<PassiveStatFold.Contribution> problems = fold.problems(List.of("proficiency"));
        assertEquals(1, problems.size(), problems.toString());
        assertEquals("Hopeful", problems.get(0).label());
        assertEquals("Passive modifier at /rules/0/steps/0/value could not be evaluated: Sheet field hope.on must be a number",
                problems.get(0).problem());
        assertEquals(0, fold.total(List.of("proficiency")));
    }

    @Test
    void foldRequiresTheDisabledActorSet() throws Exception {
        JsonNode sheet = heroSheet();
        assertThrows(NullPointerException.class, () -> new PassiveStatFold(sheet, 0, null, STATS));
    }
}
