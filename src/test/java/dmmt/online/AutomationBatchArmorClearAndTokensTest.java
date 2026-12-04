package dmmt.online;

import dmmt.online.text.TextTemplates;
import dmmt.online.text.TextCatalog;
import dmmt.testkit.Sheets;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The batches the browser runtime builds for Reservoir Plate, Hideous Retribution and Unleash Chaos, pinned by the browser test {@code z4-remaining.test.ts}
 * in {@code z4-batches.json}, apply on the host and leave the sheet as each scenario's {@code expected} says: an action's Armor clear
 * gains the Reservoir Plate's Overflowing Hope (on every Armor clear), Hideous Retribution's damage rule marks its
 * Stress, and Unleash Chaos's cast spends its tokens with the roll that records them ({@code v2record:tokens:<n>}). The host's own Armor clears read the armor's armor.cleared rule through {@link ArmorFeatureRules#armorClearedSteps}.
 */
class AutomationBatchArmorClearAndTokensTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path FIXTURE = Path.of("src/test/resources/daggerheart/automation-v2/z4-batches.json");

    private static ObjectNode sheet(JsonNode start) {
        return Sheets.heroWithAllFields(start);
    }

    private static Map<String, ObjectNode> sheets(ObjectNode sheet) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        out.put("pc-1", sheet);
        return out;
    }

    private static JsonNode scenarios() throws Exception {
        return MAPPER.readTree(TestBatches.labeled(MAPPER.readTree(FIXTURE.toFile())).toString().replace("ACTOR", "pc-1"));
    }

    @Test
    void batchesLeaveTheSheetAsExpected() throws Exception {
        JsonNode scenarios = scenarios();
        assertEquals(4, scenarios.size());
        for (JsonNode scenario : scenarios) {
            String name = scenario.path("name").asText();
            ObjectNode sheet = sheet(scenario.path("start"));
            AutomationBatch.apply(scenario.path("request"), "pc-1", sheets(sheet), 0);
            JsonNode expected = scenario.path("expected");
            if (expected.has("hope")) assertEquals(expected.path("hope").asInt(), sheet.path("hope").path("on").asInt(), name + ": Hope");
            if (expected.has("armor")) assertEquals(expected.path("armor").asInt(), sheet.path("armorTrack").path("on").asInt(), name + ": Armor");
            if (expected.has("stress")) assertEquals(expected.path("stress").asInt(), sheet.path("stress").path("on").asInt(), name + ": Stress");
            // Unleash Chaos: the cast spends the shared pool.
            if (expected.has("pool"))
                assertEquals(expected.path("value").asInt(), sheet.path("resources").path(expected.path("pool").asText()).asInt(), name + ": pool");
        }
        // The over-clear batch carries the Hope gain and the armor's report line (a report of the armor's source).
        JsonNode over = scenarios.get(0).path("request").path("operations");
        assertTrue(over.toString().contains("\"track\":\"hope\""), over.toString());
        String armorKey = scenarios.get(0).path("start").path("activeArmor").path("instanceId").asText();
        boolean reported = false;
        for (JsonNode operation : over)
            reported |= "report".equals(operation.path("type").asText()) && armorKey.equals(operation.path("source").asText());
        assertTrue(reported, over.toString());
    }

    @Test
    void aStaleHopeValueRefusesTheWholeBatch() throws Exception {
        // The server applies a batch to copies of the stored sheets and saves nothing when it is refused (AutomationBatchTest).
        JsonNode scenario = scenarios().get(0);
        ObjectNode sheet = sheet(scenario.path("start"));
        sheet.withObject("/hope").put("on", sheet.path("hope").path("on").asInt() == 0 ? 1 : 0);
        AutomationBatch.Rejection rejection = assertThrows(AutomationBatch.Rejection.class,
                () -> AutomationBatch.apply(scenario.path("request"), "pc-1", sheets(sheet), 0));
        assertTrue(rejection.getMessage().contains("changed"), rejection.getMessage());
    }

    /**
     * A workflow clearing ANOTHER character's Armor (a target action) runs that character's armor.cleared rule on the host, in the
     * same batch: the browser stages only the acting character's (it holds no other character's sources). The target's armor rule
     * applies on every Armor clear, whoever clears it.
     */
    @Test
    void aTargetAlliesArmorClearRunsTheAlliesArmorRuleOnTheHost() throws Exception {
        JsonNode scenario = scenarios().get(0);
        ObjectNode request = (ObjectNode) scenario.path("request").deepCopy();
        com.fasterxml.jackson.databind.node.ArrayNode operations = MAPPER.createArrayNode();
        ObjectNode clear = null;
        for (JsonNode op : request.path("operations"))
            if ("change".equals(op.path("type").asText()) && "armor".equals(op.path("resource").path("resource").path("track").asText()))
                clear = (ObjectNode) op.deepCopy();
        assertTrue(clear != null);
        ((ObjectNode) clear.path("resource").path("resource")).put("actor", "pc-2");
        operations.add(clear);
        request.set("operations", operations);
        request.remove("reports");
        for (boolean over : new boolean[] {true, false}) {
            ObjectNode actor = sheet(scenario.path("start"));
            ObjectNode ally = sheet(scenario.path("start")).put("name", "Ally");
            ally.withObject("/hope").put("on", 2);
            int before = clear.path("before").asInt();
            int requested = clear.path("requested").asInt();
            // An exact clear (nothing beyond the marked slots) gains nothing.
            if (!over) {
                clear.put("requested", before);
                ally.withObject("/armorTrack").put("on", before);
            }
            Map<String, ObjectNode> sheets = new LinkedHashMap<>();
            sheets.put("pc-1", actor);
            sheets.put("pc-2", ally);
            AutomationBatch.Result result = AutomationBatch.apply(request, "pc-1", sheets, 0);
            assertEquals(0, ally.path("armorTrack").path("on").asInt());
            assertEquals(over && requested > before ? 3 : 2, ally.path("hope").path("on").asInt(), "over " + over);
            assertEquals(scenario.path("start").path("hope").path("on").asInt(), actor.path("hope").path("on").asInt());
            String label = scenario.path("start").path("activeArmor").path("feature").path("name").asText();
            assertEquals(over ? List.of(TextCatalog.sharedText("report.otherActor", Map.of("actor", "Ally", "line", gainedHope(label, 1)))) : List.of(),
                    result.reports());
        }
    }

    /** An armor rule's "gained Hope" report line, in the shared report.literal.gain format of the texts in use. */
    private static String gainedHope(String label, int amount) {
        return TextCatalog.sharedText("report.literal.gain", Map.of("label", label, "amount", amount, "resource", TextTemplates.trackNoun("hope", amount)));
    }

    @Test
    void theHostsArmorClearsReadTheArmorsOverflowRule() throws Exception {
        // A test armor whose armor.cleared rule gains 1 Hope when a clear asks for more than it clears.
        JsonNode reservoir = TestCatalogs.entry("armor", "test-overflow-armor");
        assertTrue(reservoir.path("automation").has("rules"));
        for (int hope = 0; hope <= 6; hope++)
            for (int requested = 0; requested <= 3; requested++)
                for (int cleared = 0; cleared <= requested; cleared++) {
                    ObjectNode sheet = MAPPER.createObjectNode();
                    sheet.putObject("hope").put("on", hope).put("slots", 6);
                    sheet.putObject("armorTrack").put("on", 0).put("slots", 4);
                    ObjectNode armor = sheet.putObject("activeArmor").put("name", reservoir.path("name").asText()).put("instanceId", "armor-1");
                    armor.set("feature", reservoir.path("feature"));
                    armor.set("automation", reservoir.path("automation").deepCopy());
                    List<String> lines = new ArrayList<>();
                    for (JsonNode step : ArmorFeatureRules.armorClearedSteps(sheet, requested, cleared, 0, Set.of()))
                        lines.add(ArmorFeatureRules.applyLiteralTrackChange(sheet, step, ArmorFeatureRules.reportLabel(sheet)));
                    // 1 Hope when the clear asked for more than it cleared, reported under the armor feature's name.
                    int gained = requested > cleared ? Math.min(1, 6 - hope) : 0;
                    assertEquals(hope + gained, sheet.path("hope").path("on").asInt(), hope + "/" + requested + "/" + cleared);
                    assertEquals(requested > cleared ? List.of(gainedHope(reservoir.path("feature").path("name").asText(), gained)) : List.of(), lines);
                }
    }
}
