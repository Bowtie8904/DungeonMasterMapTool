package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SavedAutomationState;
import dmmt.online.automation.SourceAutomation;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task I6: the host side of the ancestry replacement ({@code replaceAncestry}). The batches the v2 runtime builds for Shapeshifter's
 * Change Shape and Only Skin Deep, pinned by the browser test {@code i6-ancestry-choice.test.ts} in {@code i6-ancestry-batches.json}
 * with the sheet v1's {@code replaceAncestry} (rules.ts) leaves, apply on the host ({@link AutomationBatch} checks the operation,
 * {@link AncestryReplacement} replaces the rows from the served catalog) and leave the same ancestry, heritage rows, creation-granted
 * tracks, effects and testing build.
 */
class AncestryReplacementTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path FIXTURE = Path.of("src/test/resources/daggerheart/automation-v2/i6-ancestry-batches.json");

    private static JsonNode scenarios() throws Exception {
        return MAPPER.readTree(MAPPER.readTree(FIXTURE.toFile()).toString().replace("\"ACTOR\"", "\"pc-1\""));
    }

    private static JsonNode ancestries() throws Exception {
        return MAPPER.readTree(Path.of("dmmap-daggerheart", "ancestries.json").toFile()).path("entries");
    }

    private static Map<String, ObjectNode> sheets(ObjectNode sheet) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        out.put("pc-1", sheet);
        return out;
    }

    /** The host's v2 rules of a heritage row of the sheet by its instance ID (handleAutomationBatch reads them from the catalog copy). */
    private static java.util.function.Function<String, SourceAutomation.V2> rulesOf(ObjectNode sheet) {
        return key -> {
            for (JsonNode row : sheet.path("heritage"))
                if (key.equals(row.path("instanceId").asText()) && row.path("automation").has("rules"))
                    return SourceAutomation.of(row.path("automation")).v2("transformations", row.path("name").asText());
            return null;
        };
    }

    private static AutomationBatch.Result batch(JsonNode request, ObjectNode sheet) {
        return AutomationBatch.apply(request, "pc-1", sheets(sheet), 0, null, java.util.Set.of(), (card, spell) -> false, rulesOf(sheet), null);
    }

    /** Applies a pinned batch as handleAutomationBatch does: the batch, then the replacement and the new rows' instance IDs. */
    private static void commit(ObjectNode sheet, JsonNode request) throws Exception {
        AutomationBatch.Result result = batch(request, sheet);
        assertEquals(1, result.ancestries().size());
        for (AutomationBatch.AncestryChange change : result.ancestries())
            AncestryReplacement.apply(sheet, ancestries(), change.ancestry(), change.feature());
        OnlineSessionServer.assignMissingInstanceIds(sheet);
    }

    /** The rows without the instance IDs the host assigns to new rows (rows carried by name keep theirs; compared separately). */
    private static List<JsonNode> withoutNewIds(JsonNode rows, JsonNode expected) {
        List<JsonNode> out = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            ObjectNode row = (ObjectNode) rows.get(i).deepCopy();
            if (!expected.path(i).has("instanceId")) row.remove("instanceId");
            out.add(row);
        }
        return out;
    }

    @Test
    void theHostLeavesTheSheetV1sReplaceAncestryLeaves() throws Exception {
        JsonNode scenarios = scenarios();
        assertEquals(4, scenarios.size());
        for (JsonNode scenario : scenarios) {
            String name = scenario.path("name").asText();
            ObjectNode sheet = (ObjectNode) scenario.path("start").deepCopy();
            commit(sheet, scenario.path("request"));
            JsonNode expected = scenario.path("expected");
            for (String field : List.of("ancestry", "ancestryFeature", "hp", "stress", "evasion", "effects", "testingBuild"))
                assertEquals(expected.path(field), sheet.path(field), name + ": " + field);
            assertEquals(withoutNewIds(expected.path("heritage"), expected.path("heritage")), withoutNewIds(sheet.path("heritage"), expected.path("heritage")),
                    name + ": heritage");
            // A v2 row the replacement adds gets an instance ID, as the browser assigns it on load.
            for (JsonNode row : sheet.path("heritage"))
                if (row.path("automation").has("rules")) assertTrue(SavedAutomationState.isInstanceId(row.get("instanceId")), name + ": " + row);
        }
    }

    @Test
    void theBatchRefusesAStaleAncestryARepeatAndAFeatureTheCatalogDoesNotOffer() throws Exception {
        JsonNode scenario = scenarios().get(0);
        ObjectNode sheet = (ObjectNode) scenario.path("start").deepCopy();
        // The character changed ancestry or kept feature since the run read it: 409, nothing changes.
        for (String[] stale : new String[][] {{"ancestry", "Elf"}, {"ancestryFeature", "Adaptability"}}) {
            ObjectNode changed = sheet.deepCopy().put(stale[0], stale[1]);
            AutomationBatch.Rejection rejection = assertThrows(AutomationBatch.Rejection.class,
                    () -> batch(scenario.path("request"), changed));
            assertEquals(409, rejection.status(), stale[0]);
        }
        ObjectNode twice = (ObjectNode) scenario.path("request").deepCopy();
        ArrayNode operations = (ArrayNode) twice.path("operations");
        operations.insert(1, operations.get(0).deepCopy());
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class,
                () -> batch(twice, sheet.deepCopy())).status());
        ObjectNode extra = (ObjectNode) scenario.path("request").deepCopy();
        ((ObjectNode) extra.path("operations").get(0)).put("heritage", "[]");
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class,
                () -> batch(extra, sheet.deepCopy())).status());
        ObjectNode before = sheet.deepCopy();
        IllegalArgumentException invalid = assertThrows(IllegalArgumentException.class,
                () -> AncestryReplacement.apply(sheet, ancestries(), "Giant", "Wings"));
        assertEquals("Choose a valid ancestry and feature.", invalid.getMessage());
        assertEquals(before, sheet);
    }

    /**
     * Only an action rule of the run's own source that declares {@code replaceAncestry} may replace the ancestry: another source the
     * character holds (an ancestry feature), a rule without the step, an operation naming another source than its run's, and a batch
     * whose source's rules the host cannot read are refused, so the testing-character save check cannot be sidestepped.
     */
    @Test
    void onlyARuleThatDeclaresTheStepMayReplaceTheAncestry() throws Exception {
        JsonNode scenario = scenarios().get(0);
        ObjectNode sheet = (ObjectNode) scenario.path("start").deepCopy();
        assertEquals(1, batch(scenario.path("request"), sheet.deepCopy()).ancestries().size(), "the declared Shapeshifter source");
        JsonNode ancestryRow = null;
        for (JsonNode row : sheet.path("heritage")) if (row.path("source").asText().startsWith("Ancestry - ")) ancestryRow = row;
        String unrelated = ancestryRow.path("instanceId").asText();
        String name = ancestryRow.path("name").asText();
        ObjectNode other = (ObjectNode) MAPPER.readTree(scenario.path("request").toString()
                .replace("\"" + scenario.path("request").path("source").path("key").asText() + "\"", "\"" + unrelated + "\"")
                .replace("\"Change Shape\"", "\"" + name + "\""));
        assertEquals(403, assertThrows(AutomationBatch.Rejection.class, () -> batch(other, sheet.deepCopy())).status(), "an unrelated source");
        ObjectNode wrongRule = ((ObjectNode) scenario.path("request").deepCopy()).put("rule", "action-change-feature");
        assertEquals(403, assertThrows(AutomationBatch.Rejection.class, () -> batch(wrongRule, sheet.deepCopy())).status(), "a rule without the step");
        assertEquals(403, assertThrows(AutomationBatch.Rejection.class,
                () -> AutomationBatch.apply(scenario.path("request"), "pc-1", sheets(sheet.deepCopy()), 0)).status(), "rules the host cannot read");
    }

    @Test
    void aV2CreationDeclarationIsReversedAndApplied() throws Exception {
        ObjectNode v2 = (ObjectNode) MAPPER.readTree("{\"rules\":[{\"id\":\"creation\",\"trigger\":{\"type\":\"passive\"},"
                + "\"steps\":[{\"type\":\"creation\",\"hp\":1,\"evasion\":2}]}]}");
        assertEquals(1, AncestryReplacement.grant(v2, "hp"));
        assertEquals(2, AncestryReplacement.grant(v2, "evasion"));
        assertEquals(0, AncestryReplacement.grant(v2, "stress"));
        // Task M3: a v1 creation grant is no longer read.
        assertEquals(0, AncestryReplacement.grant(MAPPER.readTree("{\"creation\":{\"stress\":1}}"), "stress"));
        ArrayNode entries = MAPPER.createArrayNode();
        ObjectNode stone = entries.addObject().put("name", "Stonekin");
        stone.putArray("features").addObject().put("name", "Bulk").put("text", "").set("automation", v2);
        ((ArrayNode) stone.path("features")).addObject().put("name", "Plain").put("text", "");
        ObjectNode sheet = (ObjectNode) MAPPER.readTree("{\"ancestry\":\"Stonekin\",\"evasion\":10,\"hp\":{\"slots\":6,\"total\":12,\"on\":0},"
                + "\"stress\":{\"slots\":6,\"total\":12,\"on\":0},\"heritage\":[],\"effects\":[]}");
        AncestryReplacement.apply(sheet, entries, "Stonekin", "Bulk");
        assertEquals(7, sheet.path("hp").path("slots").asInt());
        assertEquals(12, sheet.path("evasion").asInt());
        AncestryReplacement.apply(sheet, entries, "Stonekin", "Plain");
        assertEquals(6, sheet.path("hp").path("slots").asInt());
        assertEquals(10, sheet.path("evasion").asInt());
    }

    @Test
    void theFeaturesAMixedAncestryKeepsAreTheFirstOfOneAndTheSecondOfTheOther() throws Exception {
        List<String> names = new ArrayList<>();
        for (ObjectNode row : AncestryReplacement.featureChoices(ancestries(), "Elf / Giant"))
            names.add(row.path("source").asText() + ": " + row.path("name").asText());
        assertEquals(List.of("Ancestry - Elf (first): Quick Reactions", "Ancestry - Giant (second): Reach"), names);
        assertEquals(2, AncestryReplacement.featureChoices(ancestries(), "Giant").size());
        assertTrue(AncestryReplacement.featureChoices(ancestries(), "Nowhere").isEmpty());
    }
}
