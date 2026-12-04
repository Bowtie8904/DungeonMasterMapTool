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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The batches the v2 runtime builds for Resurrection, v1's {@code party} and {@code allActors} targets (Luckbringer, Rally),
 * {@code anyActor} (Wall Walk on an NPC token, Tava's Armor) and an {@code exclusiveSource} / host-run {@code endOnSourceSevere} effect
 * (Eye of the Storm, stacking {@code replaceSourceEverywhere}), pinned by the browser test {@code k8-host-linked-workflows.test.ts} in
 * {@code k8-host-linked-batches.json}, apply on the host and leave the sheets as v1's host did ({@code OnlineSessionServer.handleFeature},
 * {@code resolveFeatureTargets}, {@code applyFeatureSteps}, {@code removeSevereEffectsFromSource}, {@code resolveSplendorAction}).
 */
class AutomationBatchPartyTargetsTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path FIXTURE = Path.of("src/test/resources/daggerheart/automation-v2/k8-host-linked-batches.json");
    private static final Map<String, String> IDS = Map.of("ACTOR", "pc-1", "ALLY", "pc-2", "OTHER", "pc-3", "NPC", "npc-1");

    private static JsonNode scenarios() throws Exception {
        String text = TestBatches.labeled(MAPPER.readTree(FIXTURE.toFile())).toString();
        for (var id : IDS.entrySet()) text = text.replace("\"" + id.getKey() + "\"", "\"" + id.getValue() + "\"");
        return MAPPER.readTree(text);
    }

    private static JsonNode scenario(String name) throws Exception {
        for (JsonNode scenario : scenarios()) if (name.equals(scenario.path("name").asText())) return scenario;
        throw new AssertionError("No scenario " + name);
    }

    /** The start sheets; an actor the batch names without a saved sheet (an NPC token) starts empty, as the server loads it. */
    private static Map<String, ObjectNode> sheets(JsonNode scenario) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        scenario.path("start").fields().forEachRemaining(entry -> out.put(entry.getKey(), (ObjectNode) entry.getValue().deepCopy()));
        for (JsonNode op : scenario.path("request").path("operations"))
            if (op.has("holder") && !out.containsKey(op.path("holder").asText())) out.put(op.path("holder").asText(), MAPPER.createObjectNode());
        return out;
    }

    private static List<String> effectKeys(JsonNode sheet) {
        List<String> keys = new ArrayList<>();
        for (JsonNode effect : sheet.path("effects")) keys.add(effect.path("key").asText(effect.path("name").asText()));
        return keys;
    }

    /** v1's {@code removeSevereEffectsFromSource} predicate, restated: an exclusive effect of that caster and source. */
    private static boolean v1Swept(JsonNode effect, String caster, String source) {
        return (effect.path("endOnSourceSevere").asBoolean() || effect.path("exclusiveSource").asBoolean()
                || "replaceSourceEverywhere".equals(effect.path("stacking").asText()))
                && caster.equals(effect.path("sourceActorId").asText()) && source.equals(effect.path("sourceKey").asText());
    }

    @Test
    void batchesLeaveTheSheetsAsV1sHostDid() throws Exception {
        JsonNode scenarios = scenarios();
        assertEquals(6, scenarios.size());
        for (JsonNode scenario : scenarios) {
            String name = scenario.path("name").asText();
            Map<String, ObjectNode> sheets = sheets(scenario);
            AutomationBatch.Result result = AutomationBatch.apply(scenario.path("request"), "pc-1", sheets, 0);
            scenario.path("expected").fields().forEachRemaining(entry -> {
                ObjectNode sheet = sheets.get(entry.getKey());
                JsonNode expected = entry.getValue();
                if (expected.has("hope"))
                    assertEquals(expected.path("hope").asInt(), sheet.path("hope").path("on").asInt(), name + ": " + entry.getKey() + " Hope");
                if (expected.has("effects")) {
                    List<String> keys = new ArrayList<>();
                    expected.path("effects").forEach(key -> keys.add(key.asText()));
                    assertEquals(keys, effectKeys(sheet), name + ": " + entry.getKey() + " effects");
                }
                if (expected.has("vault")) {
                    assertEquals(expected.path("vault").size(), sheet.path("vault").size(), name + ": vault");
                    for (int i = 0; i < expected.path("vault").size(); i++) {
                        assertEquals(expected.path("vault").path(i).asText(), sheet.path("vault").path(i).path("name").asText(), name);
                        // v1 vaults Resurrection permanently (resurrectionVaulted); v2 marks the card.
                        assertTrue(sheet.path("vault").path(i).path("permanentlyVaulted").asBoolean(), name + ": permanent");
                    }
                    assertEquals(0, sheet.path("loadout").size(), name + ": loadout");
                }
                if (!entry.getKey().equals("pc-1") && !sheet.equals(scenario.path("start").path(entry.getKey())))
                    assertTrue(result.changedActors().contains(entry.getKey()), name + ": " + entry.getKey() + " is saved with the batch");
            });
        }
    }

    /** Resurrection's v2 move marks only the card; the host still keeps it vaulted against a stale save (v1 resurrectionVaulted). */
    @Test
    void aPermanentlyVaultedCardStaysVaultedAgainstAStaleSave() throws Exception {
        JsonNode scenario = scenario("Resurrection vaults its card on a 3");
        Map<String, ObjectNode> sheets = sheets(scenario);
        AutomationBatch.apply(scenario.path("request"), "pc-1", sheets, 0);
        ObjectNode saved = sheets.get("pc-1");
        assertFalse(saved.has("resurrectionVaulted"));
        ObjectNode attempted = saved.deepCopy();
        attempted.withArray("loadout").add(attempted.withArray("vault").remove(0));
        SplendorActions.preserveSave(attempted, saved);
        assertEquals(0, attempted.path("loadout").size());
        assertEquals("Resurrection", attempted.path("vault").path(0).path("name").asText());
        assertTrue(attempted.path("vault").path(0).path("permanentlyVaulted").asBoolean());
        assertTrue(attempted.path("vault").path(0).path("vaultLocked").asBoolean());
        // A save that keeps it vaulted is left as it is.
        ObjectNode unchanged = saved.deepCopy();
        SplendorActions.preserveSave(unchanged, saved);
        assertEquals(saved.path("vault"), unchanged.path("vault"));
        // A permanently vaulted card without the lock (a v2 Vitality's) is not forced back, as v1 guarded only Resurrection here.
        ObjectNode vitality = saved.deepCopy();
        ((ObjectNode) vitality.withArray("vault").get(0)).remove("vaultLocked");
        ObjectNode edited = vitality.deepCopy();
        edited.withArray("vault").removeAll();
        SplendorActions.preserveSave(edited, vitality);
        assertEquals(0, edited.path("vault").size());
    }

    /** v1 swept once before applying to every target: one batch can give the caster's effect to two characters. */
    @Test
    void oneBatchAppliesAnExclusiveEffectToTwoCharacters() throws Exception {
        JsonNode scenario = scenario("Eye of the Storm on an ally leaves the other ally");
        Map<String, ObjectNode> sheets = sheets(scenario);
        ObjectNode request = scenario.path("request").deepCopy();
        com.fasterxml.jackson.databind.node.ArrayNode operations = request.withArray("operations");
        for (int i = 0; i < operations.size(); i++)
            if ("applyEffect".equals(operations.get(i).path("type").asText())) {
                ObjectNode second = operations.get(i).deepCopy();
                second.put("holder", "pc-3").put("id", "second-eye");
                operations.insert(i + 1, second);
                break;
            }
        request.remove("reports");
        AutomationBatch.apply(request, "pc-1", sheets, 0);
        assertEquals(List.of("Eye of the Storm"), effectKeys(sheets.get("pc-2")));
        List<String> ids = new ArrayList<>();
        for (JsonNode effect : sheets.get("pc-3").path("effects")) ids.add(effect.path("id").asText());
        // The other ally's earlier copy of the caster went; both copies of this batch stay.
        assertEquals(List.of("second-eye"), ids);
    }

    /**
     * Eye of the Storm (endOnSourceSevere on a host-run target action, replaceSourceEverywhere): the caster's earlier effect leaves
     * a character the run did not stage, as v1's removeSevereEffectsFromSource swept every actor; another caster's and another
     * source's stay.
     */
    @Test
    void theHostRemovesTheCastersEffectFromEveryOtherCharacter() throws Exception {
        JsonNode scenario = scenario("Eye of the Storm on an ally leaves the other ally");
        Map<String, ObjectNode> sheets = sheets(scenario);
        String source = scenario.path("request").path("source").path("key").asText();
        ObjectNode other = sheets.get("pc-3");
        other.withArray("effects").addObject().put("id", "another-caster").put("key", "Eye of the Storm").put("name", "Eye of the Storm")
                .put("until", "manual").put("sourceKey", source).put("sourceActorId", "pc-9");
        other.withArray("effects").addObject().put("id", "another-source").put("key", "Eye of the Storm").put("name", "Eye of the Storm")
                .put("until", "manual").put("sourceKey", "feat-9").put("sourceActorId", "pc-1");
        ObjectNode actor = sheets.get("pc-1");
        actor.withArray("effects").addObject().put("id", "own-old").put("key", "Eye of the Storm").put("name", "Eye of the Storm")
                .put("until", "manual").put("sourceKey", source).put("sourceActorId", "pc-1");
        List<String> v1Kept = new ArrayList<>();
        for (JsonNode effect : other.path("effects")) if (!v1Swept(effect.has("stacking") ? effect : ((ObjectNode) effect.deepCopy())
                .put("endOnSourceSevere", true), "pc-1", source)) v1Kept.add(effect.path("id").asText());
        AutomationBatch.Result result = AutomationBatch.apply(scenario.path("request"), "pc-1", sheets, 0);
        List<String> kept = new ArrayList<>();
        for (JsonNode effect : sheets.get("pc-3").path("effects")) kept.add(effect.path("id").asText());
        assertEquals(v1Kept, kept);
        assertEquals(List.of("another-caster", "another-source"), kept);
        assertEquals(0, sheets.get("pc-1").path("effects").size());
        assertTrue(result.changedActors().contains("pc-3"));
        JsonNode applied = sheets.get("pc-2").path("effects").path(0);
        assertEquals("pc-1", applied.path("sourceActorId").asText());
        assertEquals("replaceSourceEverywhere", applied.path("stacking").asText());
    }

    /** Tava's Armor (unique): another caster's effect goes only because the batch replaces it on the same character. */
    @Test
    void anotherCastersEffectIsRemovedOnlyWhenTheBatchReplacesIt() throws Exception {
        JsonNode scenario = scenario("Tava's Armor replaces another caster's on the ally");
        Map<String, ObjectNode> sheets = sheets(scenario);
        AutomationBatch.apply(scenario.path("request"), "pc-1", sheets, 0);
        assertEquals("pc-1", sheets.get("pc-2").path("effects").path(0).path("sourceActorId").asText());
        // Without the replacing effect the removal of another caster's effect from another character is refused, as before.
        ObjectNode removal = scenario.path("request").deepCopy();
        com.fasterxml.jackson.databind.node.ArrayNode operations = removal.withArray("operations");
        for (int i = operations.size() - 1; i >= 0; i--)
            if (!"removeEffect".equals(operations.get(i).path("type").asText())) operations.remove(i);
        removal.remove("reports");
        AutomationBatch.Rejection rejection = assertThrows(AutomationBatch.Rejection.class,
                () -> AutomationBatch.apply(removal, "pc-1", sheets(scenario), 0));
        assertEquals(403, rejection.status());
    }

    /** Wall Walk on an NPC token: the token's sheet starts with the effect, as v1's host stored it on an empty sheet. */
    @Test
    void anEffectStartsTheSheetOfAnActorWithoutOne() throws Exception {
        JsonNode scenario = scenario("Wall Walk on an NPC token");
        Map<String, ObjectNode> sheets = sheets(scenario);
        AutomationBatch.Result result = AutomationBatch.apply(scenario.path("request"), "pc-1", sheets, 0);
        assertEquals(List.of("Wall Walk"), effectKeys(sheets.get("npc-1")));
        assertEquals("scene", sheets.get("npc-1").path("effects").path(0).path("until").asText());
        assertTrue(result.changedActors().contains("npc-1"));
        // Such a sheet holds no character data: it gets no host-linked copy (not a party, allActors or help candidate).
        assertFalse(LinkedActors.hasCharacter(sheets.get("npc-1")));
        assertTrue(LinkedActors.hasCharacter(sheets.get("pc-1")));
        // Cast again on the token, whose effects the sheet cannot see: the caster's earlier Wall Walk is replaced, as v1's sweep did.
        ObjectNode again = scenario.path("request").deepCopy();
        for (JsonNode op : again.withArray("operations")) {
            if ("applyEffect".equals(op.path("type").asText())) ((ObjectNode) op).put("id", "k8-effect-again");
            if ("spend".equals(op.path("type").asText())) ((ObjectNode) op).put("before", 1).put("after", 0);
        }
        AutomationBatch.apply(again, "pc-1", sheets, 0);
        assertEquals(List.of("Wall Walk"), effectKeys(sheets.get("npc-1")));
        assertEquals("k8-effect-again", sheets.get("npc-1").path("effects").path(0).path("id").asText());
    }
}
