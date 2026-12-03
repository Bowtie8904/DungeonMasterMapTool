package dmmt.online;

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
 * Task Z4: the batches the v2 runtime builds for the entries Z4 converts, pinned by the browser test {@code z4-remaining.test.ts}
 * in {@code z4-batches.json}, apply on the host and leave the sheet as v1 did: a v2 action's Armor clear gains the live Reservoir
 * Plate's Overflowing Hope (v1's {@code armorOverflowHope} on every Armor clear), Hideous Retribution's damage rule marks its
 * Stress, and Unleash Chaos's cast spends its tokens with the roll that records them ({@code v2record:tokens:<n>}). The host's own Armor clears read the armor's armor.cleared rule through {@link ArmorFeatureRules#armorClearedSteps}
 * (the damage-reward path is {@code OnlineSessionServerTest.boneValorIncomingDamageReadsLiveV2DamageRewardsAndEffectOptionsLikeV1}).
 */
class AutomationBatchZ4Test {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path FIXTURE = Path.of("src/test/resources/daggerheart/automation-v2/z4-batches.json");

    private static ObjectNode sheet(JsonNode start) {
        ObjectNode sheet = MAPPER.createObjectNode().put("name", "Hero").put("level", start.path("level").asInt());
        for (var fields = start.fields(); fields.hasNext();) {
            var field = fields.next();
            if (!"level".equals(field.getKey())) sheet.set(field.getKey(), field.getValue().deepCopy());
        }
        return sheet;
    }

    private static Map<String, ObjectNode> sheets(ObjectNode sheet) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        out.put("pc-1", sheet);
        return out;
    }

    private static JsonNode scenarios() throws Exception {
        return MAPPER.readTree(MAPPER.readTree(FIXTURE.toFile()).toString().replace("ACTOR", "pc-1"));
    }

    @Test
    void batchesOfTheV2RuntimeLeaveTheSheetAsV1Did() throws Exception {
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
            // Unleash Chaos: v1's host paid cost {chaos: amount} when it posted the cast; the v2 cast spends the shared pool.
            if (expected.has("pool"))
                assertEquals(expected.path("value").asInt(), sheet.path("resources").path(expected.path("pool").asText()).asInt(), name + ": pool");
        }
        // The over-clear batch carries the Hope gain and the armor's Overflowing line.
        JsonNode over = scenarios.get(0).path("request").path("operations");
        assertTrue(over.toString().contains("\"track\":\"hope\""), over.toString());
        assertTrue(over.toString().contains("Overflowing: gained"), over.toString());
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
     * same batch: the browser stages only the acting character's (it holds no other character's sources). v1 applied the target's
     * overflowHope on every Armor clear too (OnlineSessionServer.applyFeatureSteps).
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
            assertEquals(over ? List.of("Ally: Overflowing: gained 1 Hope.") : List.of(), result.reports());
        }
    }

    @Test
    void theHostsArmorClearsReadTheLiveArmorsRuleLikeV1sOverflowHope() throws Exception {
        JsonNode reservoir = null;
        for (JsonNode entry : MAPPER.readTree(Path.of("dmmap-daggerheart", "armor.json").toFile()).path("entries"))
            if ("reservoir-plate".equals(entry.path("id").asText())) reservoir = entry;
        assertTrue(reservoir != null && reservoir.path("automation").has("rules"));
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
                    // v1 (OnlineSessionServer.armorOverflowHope): overflowHope 1 when the clear asked for more than it cleared.
                    int gained = requested > cleared ? Math.min(1, 6 - hope) : 0;
                    assertEquals(hope + gained, sheet.path("hope").path("on").asInt(), hope + "/" + requested + "/" + cleared);
                    assertEquals(requested > cleared ? List.of("Overflowing: gained " + gained + " Hope.") : List.of(), lines);
                }
    }
}
