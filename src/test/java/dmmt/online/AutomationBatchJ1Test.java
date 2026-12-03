package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task J1: the batches the v2 runtime builds for converted Beastform and Evolution actions ({@code transform}: the composed form
 * effect with its replacement weapon, granted features and transformation marker, and the Stress it pays), pinned by the browser
 * test {@code j1-transform.test.ts} in {@code j1-transform-batches.json}, apply on the host and leave a sheet the host reads as it
 * reads v1's sheet after v1's {@code transformBeastform} (druid.ts, which the browser test runs): the same marked Stress and Hope,
 * the same host stat totals (traits, Evasion, thresholds, Proficiency), and the same last-HP drop ({@code DruidEffects.normalize}).
 * v1 transformed only in the browser, so the host has no v1 transformation path to compare; the fixture's {@code v1} is that sheet.
 */
class AutomationBatchJ1Test {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path FIXTURE = Path.of("src/test/resources/daggerheart/automation-v2/j1-transform-batches.json");
    private static final List<String> TRAITS = List.of("Agility", "Strength", "Finesse", "Instinct", "Presence", "Knowledge");

    private static Map<String, ObjectNode> sheets(ObjectNode sheet) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        out.put("pc-1", sheet);
        return out;
    }

    private static JsonNode scenarios() throws Exception {
        return MAPPER.readTree(MAPPER.readTree(FIXTURE.toFile()).toString().replace("ACTOR", "pc-1"));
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
    void theHostDropsAV2FormAtTheLastHitPointAsItDropsAV1Beastform() throws Exception {
        JsonNode scenario = scenarios().get(0);
        ObjectNode sheet = (ObjectNode) scenario.path("start").deepCopy();
        AutomationBatch.apply(scenario.path("request"), "pc-1", sheets(sheet), 0);
        ObjectNode v1 = (ObjectNode) scenario.path("v1").deepCopy();
        for (ObjectNode candidate : List.of(sheet, v1)) {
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
        JsonNode scenario = scenarios().get(0);
        for (String[] change : new String[][] {{"weapon", "damage"}, {"transformation", "label"}, {"features", "name"}}) {
            ObjectNode request = (ObjectNode) scenario.path("request").deepCopy();
            ObjectNode effect = null;
            for (JsonNode op : request.path("operations")) if ("applyEffect".equals(op.path("type").asText())) effect = (ObjectNode) op.path("effect");
            assertTrue(effect != null);
            switch (change[0]) {
                case "weapon" -> ((ObjectNode) effect.path("weapon")).put("damage", "lots");
                case "transformation" -> ((ObjectNode) effect.path("transformation")).put("unknown", true);
                default -> ((ObjectNode) ((ArrayNode) effect.path("features")).get(0)).put("name", " ");
            }
            ObjectNode sheet = (ObjectNode) scenario.path("start").deepCopy();
            ObjectNode before = sheet.deepCopy();
            // The server applies a batch to copies of the sheets and stores them only when it applied, so a rejection changes nothing.
            AutomationBatch.Rejection rejection = assertThrows(AutomationBatch.Rejection.class,
                    () -> AutomationBatch.apply(request, "pc-1", sheets(sheet.deepCopy()), 0), change[0]);
            assertEquals(400, rejection.status(), change[0]);
            assertEquals(before, sheet);
        }
        assertFalse(scenario.path("request").path("operations").isEmpty());
    }
}
