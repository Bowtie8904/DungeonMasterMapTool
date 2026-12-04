package dmmt.online;

import dmmt.online.automation.TestTexts;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SourceAutomation;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * G3x: a claim rule that opens the action of a feature its effect grants (v1 featureAction; the host only validates and stores it,
 * the claimant's sheet opens the action), and the host-path stacking of an effect both a claim and the source's own action apply
 * (carried item D2-b): the claim's effect is keyed per inviting character, so it stays beside the claimant's own cast and only the
 * same caster's earlier claim is replaced, as v1's claim stacking (name, source actor and an empty source key).
 */
class AutomationBatchG3xTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode json(String text) {
        try { return MAPPER.readTree(text); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    private static final String FEATURE = "{\"name\":\"Throw\",\"text\":\"\",\"automation\":{\"rules\":[{\"id\":\"attack\",\"label\":\"Throw\","
            + "\"trigger\":{\"type\":\"action\"},\"steps\":[]},{\"id\":\"chat\",\"label\":\"Chat\",\"trigger\":{\"type\":\"action\",\"visibility\":\"chat\"},\"steps\":[]}]}}";

    private static String rules(String opens) {
        return "{\"rules\":[{\"id\":\"use\",\"label\":\"Cannonball\",\"trigger\":{\"type\":\"action\"},\"invite\":{\"rules\":[\"throw\"]},\"steps\":[]},"
                + "{\"id\":\"throw\",\"label\":\"Throw\",\"trigger\":{\"type\":\"claim\",\"exclusive\":true" + (opens == null ? "" : ",\"opens\":" + opens) + "},\"steps\":["
                + "{\"type\":\"applyEffect\",\"effect\":{\"key\":\"Thrown\",\"name\":\"Thrown\",\"kind\":\"buff\",\"duration\":\"scene\",\"stacking\":\"replaceSource\",\"features\":["
                + FEATURE + "]}}]}]}";
    }

    private static SourceAutomation.V2 v2(String opens) {
        return SourceAutomation.of(TestTexts.filled(json(rules(opens)), "Cannonball")).v2("classes", "Cannonball");
    }

    @Test
    void aClaimRuleMayOpenAnActionOfAFeatureItsEffectGrantsAndNothingElse() {
        v2("{\"effect\":\"Thrown\",\"feature\":0,\"rule\":\"attack\"}");
        for (String bad : new String[]{"{\"effect\":\"Other\",\"feature\":0,\"rule\":\"attack\"}", "{\"effect\":\"Thrown\",\"feature\":1,\"rule\":\"attack\"}",
                "{\"effect\":\"Thrown\",\"feature\":0,\"rule\":\"chat\"}", "{\"effect\":\"Thrown\",\"feature\":0,\"rule\":\"missing\"}"})
            assertThrows(IllegalArgumentException.class, () -> v2(bad), bad);
    }

    private static ObjectNode sheet() {
        ObjectNode sheet = MAPPER.createObjectNode();
        sheet.putObject("stress").put("on", 3).put("slots", 6);
        sheet.putObject("hope").put("on", 2).put("slots", 6);
        sheet.putArray("effects");
        return sheet;
    }

    private static String applied(String id, String holder, String source) {
        return "{\"type\":\"applyEffect\",\"holder\":\"" + holder + "\",\"id\":\"" + id + "\",\"source\":\"" + source + "\",\"params\":{},"
                + "\"effect\":{\"key\":\"Thrown\",\"name\":\"Thrown\",\"kind\":\"buff\",\"duration\":\"scene\",\"stacking\":\"replaceSource\",\"features\":[" + FEATURE + "]}}";
    }

    private static String removed(String id) {
        return "{\"type\":\"removeEffect\",\"holder\":\"ally\",\"id\":\"" + id + "\",\"key\":\"Thrown\",\"reason\":\"replaced\"}";
    }

    private static ObjectNode claimRequest(String key, String... operations) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "ally").put("rule", "throw").put("label", "Throw");
        request.putObject("source").put("key", key).put("name", "Cannonball");
        request.putObject("sources").putObject(key).putNull("expected").put("kind", "feature").put("name", "Cannonball");
        ArrayNode ops = request.putArray("operations");
        for (String op : operations) ops.add(json(op));
        request.putObject("claim").put("benefit", "throw").putObject("message").put("id", 1).put("ts", 2);
        return request;
    }

    private static void claim(ObjectNode request, String caster, Map<String, ObjectNode> sheets) {
        AutomationBatch.apply(request, "ally", sheets, 0, null, Set.of(), (card, spell) -> false, null,
                new AutomationBatch.Claim(caster, v2("{\"effect\":\"Thrown\",\"feature\":0,\"rule\":\"attack\"}"), "feature", "Cannonball"));
    }

    private static ObjectNode held(String id, String sourceKey, String sourceActor) {
        return MAPPER.createObjectNode().put("id", id).put("key", "Thrown").put("name", "Thrown").put("sourceKey", sourceKey)
                .put("sourceActorId", sourceActor).put("until", "scene");
    }

    @Test
    void aClaimedEffectStaysBesideTheClaimantsOwnCastAndReplacesOnlyTheSameCastersEarlierClaim() {
        Map<String, ObjectNode> sheets = new LinkedHashMap<>();
        sheets.put("ally", sheet());
        sheets.put("caster", sheet());
        // The claimant's own cast of the same effect (the source's own action, its own source key) is not the caster's claim.
        ((ArrayNode) sheets.get("ally").withArray("effects")).add(held("own", "feat-1", "ally"));
        claim(claimRequest("claim:caster:feat-1", applied("c1", "ally", "claim:caster:feat-1")), "caster", sheets);
        assertEquals(2, sheets.get("ally").path("effects").size());
        // A second claim from the same caster replaces the first claim only; skipping the removal is a stale set (409).
        assertEquals(409, assertThrows(AutomationBatch.Rejection.class, () ->
                claim(claimRequest("claim:caster:feat-1", applied("c2", "ally", "claim:caster:feat-1")), "caster", sheets)).status());
        claim(claimRequest("claim:caster:feat-1", removed("c1"), applied("c2", "ally", "claim:caster:feat-1")), "caster", sheets);
        assertEquals(2, sheets.get("ally").path("effects").size());
        assertEquals("own", sheets.get("ally").path("effects").get(0).path("id").asText());
        // Another caster's claim of the same effect stays.
        claim(claimRequest("claim:other:feat-1", applied("c3", "ally", "claim:other:feat-1")), "other", sheets);
        assertEquals(3, sheets.get("ally").path("effects").size());
    }
}
