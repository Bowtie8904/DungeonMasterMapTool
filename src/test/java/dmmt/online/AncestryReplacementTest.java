package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SavedAutomationState;
import dmmt.online.automation.SourceAutomation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The host side of the ancestry replacement ({@code replaceAncestry}): a batch of the test transformation "Test Shape Change"
 * (its "Test Change Form" and "Test Skin Deep" actions declare the step) passes {@link AutomationBatch}'s checks, and
 * {@link AncestryReplacement} replaces the heritage rows from the served test ancestries: the kept feature's row, the creation
 * grants of the old rows reversed and the new ones applied, the lost features' effects ended and a testing build followed.
 */
class AncestryReplacementTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String SHAPE = "Test Shape Change";
    private static final String CHANGE_FORM = "Test Change Form";
    private static final String SKIN_DEEP = "Test Skin Deep";
    private static final String CHANGE_RULE = "action-change-ancestry";
    private static final String FEATURE_RULE = "action-change-feature";

    private static JsonNode ancestries() {
        return TestCatalogs.read("ancestries").path("entries");
    }

    private static JsonNode ancestry(String name) {
        for (JsonNode entry : ancestries()) if (name.equals(entry.path("name").asText())) return entry;
        throw new AssertionError("no test ancestry " + name);
    }

    /** The name of feature {@code index} (0 first, 1 second) of a test ancestry. */
    private static String feature(String ancestry, int index) {
        return ancestry(ancestry).path("features").path(index).path("name").asText();
    }

    /** The creation grant {@code stat} of the kept rows of {@code ancestry} with {@code feature}. */
    private static double grant(String ancestry, String feature, String stat) {
        double sum = 0;
        for (ObjectNode row : AncestryReplacement.featureChoices(ancestries(), ancestry))
            if (feature.equals(row.path("name").asText())) sum += AncestryReplacement.grant(row.path("automation"), stat);
        return sum;
    }

    /** A heritage row of the test transformation's feature {@code name}, as the sheet holds it. */
    private static ObjectNode transformationRow(String name, String instanceId) {
        for (JsonNode feature : TestCatalogs.entry("transformations", "test-shape-change").path("features")) {
            if (!name.equals(feature.path("name").asText())) continue;
            ObjectNode row = MAPPER.createObjectNode().put("source", "Transformation - " + SHAPE);
            row.putObject("origin").put("kind", "transformation").put("name", SHAPE);
            row.put("name", name).set("text", feature.path("text").deepCopy());
            row.set("automation", feature.path("automation").deepCopy());
            return row.put("instanceId", instanceId);
        }
        throw new AssertionError("no feature " + name);
    }

    /**
     * A character of {@code ancestry} keeping {@code feature}, holding the test transformation (heritage-2: Test Change Form,
     * heritage-3: Test Skin Deep) and an effect of the kept feature.
     */
    private static ObjectNode sheet(String ancestry, String feature) {
        ObjectNode sheet = MAPPER.createObjectNode().put("name", "Shifter").put("className", "Warrior").put("level", 1)
                .put("ancestry", ancestry).put("ancestryFeature", feature).put("transformation", SHAPE).put("evasion", 10);
        sheet.putObject("hp").put("slots", 6).put("total", 12).put("on", 2);
        sheet.putObject("stress").put("slots", 7).put("total", 12).put("on", 1);
        sheet.putObject("hope").put("slots", 6).put("total", 6).put("on", 2);
        sheet.putArray("effects").addObject().put("id", "held").put("name", "Held").put("kind", "buff").put("until", "rest")
                .put("source", feature).putArray("modifiers");
        ArrayNode heritage = sheet.putArray("heritage");
        for (ObjectNode row : AncestryReplacement.featureChoices(ancestries(), ancestry))
            if (feature.equals(row.path("name").asText())) heritage.add(row.put("instanceId", "heritage-1"));
        heritage.add(transformationRow(CHANGE_FORM, "heritage-2"));
        heritage.add(transformationRow(SKIN_DEEP, "heritage-3"));
        sheet.putObject("resources");
        return sheet.put("nextInstanceId", 4);
    }

    /** The batch the browser sends for a replacement by the transformation feature at {@code key}. */
    private static ObjectNode request(String key, String name, String rule, ObjectNode sheet, String ancestry, String feature) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "pc-1");
        request.putObject("source").put("key", key).put("name", name);
        request.put("rule", rule);
        request.putObject("sources").putObject(key).putNull("expected").put("kind", "heritage").put("name", name);
        ArrayNode operations = request.putArray("operations");
        ObjectNode replace = operations.addObject().put("type", "replaceAncestry").put("source", key).put("ancestry", ancestry).put("feature", feature);
        replace.putObject("from").put("ancestry", sheet.path("ancestry").asText()).put("feature", sheet.path("ancestryFeature").asText());
        operations.addObject().put("type", "report").put("source", key).put("text", "Test changed form: " + ancestry + " - " + feature);
        return request.put("label", name);
    }

    private static ObjectNode changeForm(ObjectNode sheet, String ancestry, String feature) {
        return request("heritage-2", CHANGE_FORM, CHANGE_RULE, sheet, ancestry, feature);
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

    /** Applies a batch as handleAutomationBatch does: the batch, then the replacement and the new rows' instance IDs. */
    private static void commit(ObjectNode sheet, JsonNode request) {
        AutomationBatch.Result result = batch(request, sheet);
        assertEquals(1, result.ancestries().size());
        for (AutomationBatch.AncestryChange change : result.ancestries())
            AncestryReplacement.apply(sheet, ancestries(), change.ancestry(), change.feature());
        SheetStore.assignMissingInstanceIds(sheet);
    }

    /** Replaces the ancestry and checks the sheet against the catalog rows and grants of the old and the new choice. */
    private static void assertReplaced(String scenario, ObjectNode sheet, JsonNode request, String ancestry, String feature) {
        ObjectNode before = sheet.deepCopy();
        String oldAncestry = before.path("ancestry").asText();
        String oldFeature = before.path("ancestryFeature").asText();
        commit(sheet, request);
        assertEquals(ancestry, sheet.path("ancestry").asText(), scenario);
        assertEquals(feature, sheet.path("ancestryFeature").asText(), scenario);
        for (String track : List.of("hp", "stress")) {
            double delta = grant(ancestry, feature, track) - grant(oldAncestry, oldFeature, track);
            assertEquals(before.path(track).path("slots").asDouble() + delta, sheet.path(track).path("slots").asDouble(), scenario + ": " + track);
        }
        double evasion = grant(ancestry, feature, "evasion") - grant(oldAncestry, oldFeature, "evasion");
        assertEquals(before.path("evasion").asDouble() + evasion, sheet.path("evasion").asDouble(), scenario + ": evasion");
        // The lost feature's effect ends.
        assertEquals(oldFeature.equals(feature) ? 1 : 0, sheet.path("effects").size(), scenario + ": effects");
        // The transformation rows stay first; the kept catalog row follows and gets an instance ID.
        JsonNode heritage = sheet.path("heritage");
        assertEquals(3, heritage.size(), scenario + ": " + heritage);
        assertEquals(List.of(before.path("heritage").get(1), before.path("heritage").get(2)), List.of(heritage.get(0), heritage.get(1)), scenario);
        ObjectNode kept = ((ObjectNode) heritage.get(2)).deepCopy();
        assertTrue(SavedAutomationState.isInstanceId(kept.get("instanceId")), scenario + ": " + kept);
        kept.remove("instanceId");
        ObjectNode expected = null;
        for (ObjectNode row : AncestryReplacement.featureChoices(ancestries(), ancestry)) if (feature.equals(row.path("name").asText())) expected = row;
        assertEquals(expected, kept, scenario + ": kept row");
    }

    @Test
    void theHostLeavesTheSheetWithTheReplacedAncestry() {
        String hardy = "Test Hardy Ancestry";
        String plain = "Test Ancestry";
        String other = "Test Other Ancestry";
        // A Stress grant reversed, an HP grant applied; the old feature's effect ends.
        ObjectNode first = sheet(hardy, feature(hardy, 0));
        assertReplaced("hardy to plain", first, changeForm(first, plain, feature(plain, 0)), plain, feature(plain, 0));

        // An Evasion grant applied; a testing build follows the single ancestry.
        ObjectNode second = sheet(plain, feature(plain, 0));
        second.putObject("testingBuild").put("ancestry", plain).put("ancestryFeature", feature(plain, 0));
        assertReplaced("plain to hardy, testing build", second, changeForm(second, hardy, feature(hardy, 1)), hardy, feature(hardy, 1));
        assertEquals(hardy, second.path("testingBuild").path("ancestry").asText());
        assertEquals(feature(hardy, 1), second.path("testingBuild").path("ancestryFeature").asText());

        // A mixed ancestry (the second ancestry's second feature kept) becomes a single one; the build drops its second ancestry.
        String mixed = plain + " / " + hardy;
        ObjectNode third = sheet(mixed, feature(hardy, 1));
        third.putObject("testingBuild").put("ancestry", plain).put("ancestry2", hardy).put("ancestryFeature", feature(hardy, 1));
        assertReplaced("mixed to other", third, changeForm(third, other, feature(other, 0)), other, feature(other, 0));
        assertEquals(other, third.path("testingBuild").path("ancestry").asText());
        assertFalse(third.path("testingBuild").has("ancestry2"));

        // Test Skin Deep keeps another feature of the same ancestry.
        ObjectNode fourth = sheet(hardy, feature(hardy, 0));
        assertReplaced("skin deep", fourth, request("heritage-3", SKIN_DEEP, FEATURE_RULE, fourth, hardy, feature(hardy, 1)), hardy, feature(hardy, 1));
    }

    @Test
    void aKeptFeatureKeepsItsRowsInstanceId() {
        ObjectNode sheet = sheet("Test Ancestry", feature("Test Ancestry", 0));
        AncestryReplacement.apply(sheet, ancestries(), "Test Ancestry", feature("Test Ancestry", 0));
        assertEquals("heritage-1", sheet.path("heritage").get(2).path("instanceId").asText());
        assertEquals(1, sheet.path("effects").size(), "the kept feature's effect stays");
    }

    @Test
    void theBatchRefusesAStaleAncestryARepeatAndAFeatureTheCatalogDoesNotOffer() {
        ObjectNode sheet = sheet("Test Hardy Ancestry", feature("Test Hardy Ancestry", 0));
        ObjectNode request = changeForm(sheet, "Test Ancestry", feature("Test Ancestry", 0));
        // The character changed ancestry or kept feature since the run read it: 409, nothing changes.
        for (String[] stale : new String[][] {{"ancestry", "Test Other Ancestry"}, {"ancestryFeature", feature("Test Hardy Ancestry", 1)}}) {
            ObjectNode changed = sheet.deepCopy().put(stale[0], stale[1]);
            AutomationBatch.Rejection rejection = assertThrows(AutomationBatch.Rejection.class, () -> batch(request, changed));
            assertEquals(409, rejection.status(), stale[0]);
        }
        ObjectNode twice = request.deepCopy();
        ArrayNode operations = (ArrayNode) twice.path("operations");
        operations.insert(1, operations.get(0).deepCopy());
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class, () -> batch(twice, sheet.deepCopy())).status());
        ObjectNode extra = request.deepCopy();
        ((ObjectNode) extra.path("operations").get(0)).put("heritage", "[]");
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class, () -> batch(extra, sheet.deepCopy())).status());
        ObjectNode before = sheet.deepCopy();
        IllegalArgumentException invalid = assertThrows(IllegalArgumentException.class,
                () -> AncestryReplacement.apply(sheet, ancestries(), "Test Missing Ancestry", "Test Missing Feature"));
        assertEquals("Choose a valid ancestry and feature.", invalid.getMessage());
        assertEquals(before, sheet);
    }

    /**
     * Only an action rule of the run's own source that declares {@code replaceAncestry} may replace the ancestry: another source the
     * character holds (an ancestry feature), a rule without the step, an operation naming another source than its run's, and a batch
     * whose source's rules the host cannot read are refused, so the testing-character save check cannot be sidestepped.
     */
    @Test
    void onlyARuleThatDeclaresTheStepMayReplaceTheAncestry() {
        ObjectNode sheet = sheet("Test Hardy Ancestry", feature("Test Hardy Ancestry", 0));
        ObjectNode request = changeForm(sheet, "Test Ancestry", feature("Test Ancestry", 0));
        assertEquals(1, batch(request, sheet.deepCopy()).ancestries().size(), "the declared transformation source");
        JsonNode ancestryRow = sheet.path("heritage").get(0);
        ObjectNode other = request("heritage-1", ancestryRow.path("name").asText(), CHANGE_RULE, sheet, "Test Ancestry", feature("Test Ancestry", 0));
        assertEquals(403, assertThrows(AutomationBatch.Rejection.class, () -> batch(other, sheet.deepCopy())).status(), "an unrelated source");
        ObjectNode wrongRule = request.deepCopy().put("rule", FEATURE_RULE);
        assertEquals(403, assertThrows(AutomationBatch.Rejection.class, () -> batch(wrongRule, sheet.deepCopy())).status(), "a rule without the step");
        assertEquals(403, assertThrows(AutomationBatch.Rejection.class,
                () -> AutomationBatch.apply(request, "pc-1", sheets(sheet.deepCopy()), 0)).status(), "rules the host cannot read");
    }

    @Test
    void aCreationDeclarationIsReversedAndApplied() throws Exception {
        ObjectNode v2 = (ObjectNode) MAPPER.readTree("{\"rules\":[{\"id\":\"creation\",\"trigger\":{\"type\":\"passive\"},"
                + "\"steps\":[{\"type\":\"creation\",\"hp\":1,\"evasion\":2}]}]}");
        assertEquals(1, AncestryReplacement.grant(v2, "hp"));
        assertEquals(2, AncestryReplacement.grant(v2, "evasion"));
        assertEquals(0, AncestryReplacement.grant(v2, "stress"));
        // A v1 creation grant is not read.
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
    void theFeaturesAMixedAncestryKeepsAreTheFirstOfOneAndTheSecondOfTheOther() {
        List<String> names = new ArrayList<>();
        for (ObjectNode row : AncestryReplacement.featureChoices(ancestries(), "Test Ancestry / Test Other Ancestry"))
            names.add(row.path("source").asText() + ": " + row.path("name").asText());
        assertEquals(List.of("Ancestry - Test Ancestry (first): " + feature("Test Ancestry", 0),
                "Ancestry - Test Other Ancestry (second): " + feature("Test Other Ancestry", 1)), names);
        assertEquals(ancestry("Test Other Ancestry").path("features").size(), AncestryReplacement.featureChoices(ancestries(), "Test Other Ancestry").size());
        assertTrue(AncestryReplacement.featureChoices(ancestries(), "Nowhere").isEmpty());
    }
}
