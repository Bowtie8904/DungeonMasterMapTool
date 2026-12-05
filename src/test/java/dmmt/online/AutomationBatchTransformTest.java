package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.testkit.Json;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The batch the browser runtime builds for a form action ({@code transform}: the composed form effect with its replacement weapon,
 * granted features and transformation marker, and the Stress it pays), here for Test Shapechange Class's Test Hunter Form, applies
 * on the host; the host drops the form at the last Hit Point ({@code DruidEffects.normalize}) and refuses a malformed form effect.
 */
class AutomationBatchTransformTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final List<String> TRAITS = List.of("Agility", "Strength", "Finesse", "Instinct", "Presence", "Knowledge");
    private static final JsonNode SHAPECHANGE = TestCatalogs.entry("classes", "test-shapechange-class").path("features").path(0);

    /** The start sheet and the batch of the shapechange into its Test Hunter Form. */
    private record Scenario(ObjectNode start, ObjectNode request) {
    }

    private static Map<String, ObjectNode> sheets(ObjectNode sheet) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        out.put("pc-1", sheet);
        return out;
    }

    /** The form step of Test Shapechange named {@code name}. */
    private static JsonNode formStep(String name) {
        for (JsonNode step : SHAPECHANGE.path("automation").path("rules").path(0).path("steps"))
            if (name.equals(step.path("name").asText())) return step;
        throw new AssertionError(name);
    }

    /**
     * The form effect as the runtime composes it from the form step: the trait and Evasion modifiers, the form's weapon, an
     * advantages feature and the form's own features, and the transformation marker labelled after the shapechange feature.
     */
    private static ObjectNode formEffect(JsonNode form) {
        String label = SHAPECHANGE.path("name").asText();
        String name = label + ": " + form.path("name").asText();
        String trait = form.path("trait").asText();
        ObjectNode effect = Json.obj().put("key", name).put("name", name).put("kind", "buff").put("duration", "manual").put("stacking", "replaceKey")
                .put("group", form.path("group").asText()).put("text", form.path("name").asText() + ".");
        ArrayNode rules = effect.putObject("automation").putArray("rules");
        rules.addObject().put("id", "modifiers-0").<ObjectNode>set("trigger", Json.obj("{'type':'passive'}")).putArray("steps").addObject()
                .put("type", "modify").put("stat", "trait." + trait).put("value", form.path("bonus").asInt());
        rules.addObject().put("id", "modifiers-1").<ObjectNode>set("trigger", Json.obj("{'type':'passive'}")).putArray("steps").addObject()
                .put("type", "modify").put("stat", "evasion").put("value", form.path("evasion").asInt());
        effect.putObject("weapon").put("name", name).put("trait", trait).put("damage", form.path("damage").asText()).put("damageType", "phys")
                .put("range", "Melee").put("slot", "Primary").put("hands", 2).put("tier", form.path("tier").asInt());
        ArrayNode features = effect.putArray("features");
        features.add(Json.obj("""
                {'name':'Test Form Advantages','text':'Advantage on the form\\'s rolls.','automation':{'rules':[{'id':'option-advantages',
                 'label':'Test form advantages','trigger':{'type':'roll','phase':'before','on':'duality','activation':'optional','audience':'self','scope':'any'},
                 'steps':[{'type':'rollModifier','value':0},{'type':'dualityDice','operation':'advantage'}],
                 'presentation':{'mergeRollModifier':true,'optionId':'advantages'},
                 'texts':{'name':'Test Form Advantages','option':'Test form advantages','applied':'Test Form Advantages - Test form advantages'}}]}}"""));
        for (JsonNode feature : form.path("features")) features.add(feature.deepCopy());
        effect.putObject("transformation").put("label", label);
        return effect;
    }

    private static Scenario scenario() {
        ObjectNode start = BatchRequests.character("Shifter", 10, 0, 0, 5);
        start.putObject("proficiency").put("slots", 6).put("total", 6).put("on", 1);
        start.putArray("traits");
        for (String trait : TRAITS) start.withArray("traits").addObject().put("name", trait).put("mod", 0).put("marked", false);
        start.withArray("features").add(BatchRequests.row(SHAPECHANGE, "feat-1"));
        ObjectNode request = BatchRequests.request("pc-1", "feat-1", SHAPECHANGE.path("name").asText(), "feature", "action-use");
        BatchRequests.spendTrack(request, "pc-1", "stress", 1, 0);
        BatchRequests.applyEffect(request, "pc-1", "effect-1", "feat-1", formEffect(formStep("Test Hunter Form")));
        BatchRequests.report(request, "feat-1", "Test: took the hunter form.");
        return new Scenario(start, request);
    }

    private static JsonNode form(JsonNode sheet) {
        for (JsonNode effect : sheet.path("effects"))
            if (effect.path("transformation").isObject() || effect.path("beastform").asBoolean()) return effect;
        return null;
    }

    /** The host's stat totals of a sheet, as the browser derives them (BrowserStatRules through CharacterSheetRules). */
    private static Map<String, Double> totals(JsonNode sheet) {
        BrowserStatRules rules = CharacterSheetRules.browserRules(sheet, 0, Set.of());
        Map<String, Double> out = new LinkedHashMap<>();
        out.put("evasion", rules.evasion());
        out.put("major", rules.majorThreshold());
        out.put("severe", rules.severeThreshold());
        out.put("proficiency", (double) CharacterSheetRules.proficiencyTotal(sheet, 0, Set.of()));
        for (String trait : TRAITS) out.put(trait, (double) CharacterSheetRules.traitTotal(sheet, trait, 0, Set.of()));
        return out;
    }

    @Test
    void theFormBatchMarksItsStressAndAppliesTheFormWithItsModifiers() throws Exception {
        Scenario scenario = scenario();
        ObjectNode sheet = scenario.start().deepCopy();
        Map<String, Double> before = totals(sheet);
        AutomationBatch.apply(scenario.request(), "pc-1", sheets(sheet), 0);
        assertEquals(1, sheet.path("stress").path("on").asInt());
        assertEquals(5, sheet.path("hope").path("on").asInt());
        JsonNode form = form(sheet);
        assertTrue(form != null, "the form effect is stored");
        JsonNode step = formStep("Test Hunter Form");
        Map<String, Double> after = totals(sheet);
        assertEquals(before.get("Strength") + step.path("bonus").asInt(), after.get("Strength"));
        assertEquals(before.get("evasion") + step.path("evasion").asInt(), after.get("evasion"));
    }

    @Test
    void theHostDropsAFormAtTheLastHitPoint() throws Exception {
        Scenario scenario = scenario();
        ObjectNode sheet = scenario.start().deepCopy();
        AutomationBatch.apply(scenario.request(), "pc-1", sheets(sheet), 0);
        for (ObjectNode candidate : List.of(sheet)) {
            candidate.withObject("/hp").put("on", candidate.path("hp").path("slots").asInt() - 1);
            DruidEffects.normalize(candidate);
            assertTrue(form(candidate) != null, "kept above the last Hit Point");
            candidate.withObject("/hp").put("on", candidate.path("hp").path("slots").asInt());
            DruidEffects.normalize(candidate);
            assertEquals(null, form(candidate), "dropped at the last Hit Point");
        }
    }

    @Test
    void aMalformedFormEffectIsRejectedAndChangesNothing() throws Exception {
        Scenario scenario = scenario();
        for (String[] change : new String[][] {{"weapon", "damage"}, {"transformation", "label"}, {"features", "name"}}) {
            ObjectNode request = scenario.request().deepCopy();
            ObjectNode effect = null;
            for (JsonNode op : request.path("operations")) if ("applyEffect".equals(op.path("type").asText())) effect = (ObjectNode) op.path("effect");
            assertTrue(effect != null);
            switch (change[0]) {
                case "weapon" -> ((ObjectNode) effect.path("weapon")).put("damage", "lots");
                case "transformation" -> ((ObjectNode) effect.path("transformation")).put("unknown", true);
                default -> ((ObjectNode) ((ArrayNode) effect.path("features")).get(0)).put("name", " ");
            }
            ObjectNode sheet = scenario.start().deepCopy();
            ObjectNode before = sheet.deepCopy();
            // The server applies a batch to copies of the sheets and stores them only when it applied, so a rejection changes nothing.
            AutomationBatch.Rejection rejection = assertThrows(AutomationBatch.Rejection.class,
                    () -> AutomationBatch.apply(request, "pc-1", sheets(sheet.deepCopy()), 0), change[0]);
            assertEquals(400, rejection.status(), change[0]);
            assertEquals(before, sheet);
        }
        assertFalse(scenario.request().path("operations").isEmpty());
    }
}
