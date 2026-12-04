package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.EffectLifecycle;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Task I3: the host side of v2 {@code Effect.group} (v1 {@code EffectDef.group}), from the shared fixture
 * {@code effect-group-parity.json}, whose browser test compares the v2 runtime with v1's {@code addEffect}. The G1 batch commits
 * the runtime's operations (the removals of the group members and of the same key, then the effect) and keeps exactly the
 * effects v1 keeps; it refuses the grouped effect while a removed member is still held (stale), but not beside a DM-managed
 * member, which v1 keeps too. The host watch path removes a group through {@code EffectLifecycle.removeGroup}.
 */
class EffectGroupParityTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode fixture() throws Exception {
        return MAPPER.readTree(EffectGroupParityTest.class.getResourceAsStream("/daggerheart/automation-v2/effect-group-parity.json"));
    }

    private static ObjectNode sheet(JsonNode fixture, JsonNode effects) {
        ObjectNode sheet = MAPPER.createObjectNode();
        sheet.putArray("features").addObject().put("instanceId", fixture.path("source").path("key").asText())
                .put("name", fixture.path("source").path("name").asText());
        sheet.set("effects", effects.deepCopy());
        return sheet;
    }

    private static ObjectNode request(JsonNode fixture, JsonNode testCase, boolean withRemovals) {
        String key = fixture.path("source").path("key").asText();
        String name = fixture.path("source").path("name").asText();
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "hero").put("rule", "action-channel").put("label", "Channel Fire");
        request.putObject("source").put("key", key).put("name", name);
        request.putObject("sources").putObject(key).putNull("expected").put("kind", "feature").put("name", name);
        var operations = request.putArray("operations");
        if (withRemovals)
            for (JsonNode id : testCase.path("removed"))
                for (JsonNode effect : testCase.path("effects"))
                    if (id.asText().equals(effect.path("id").asText()))
                        operations.addObject().put("type", "removeEffect").put("holder", "hero").put("id", id.asText())
                                .put("key", effect.path("key").asText(effect.path("name").asText())).put("reason", "replaced");
        ObjectNode apply = operations.addObject().put("type", "applyEffect").put("holder", "hero").put("id", "new").put("source", key);
        apply.set("effect", fixture.path("v2Effect").deepCopy());
        apply.putObject("params");
        return request;
    }

    private static List<String> ids(ObjectNode sheet) {
        List<String> ids = new ArrayList<>();
        sheet.path("effects").forEach(effect -> ids.add(effect.path("id").asText()));
        return ids;
    }

    private static List<String> texts(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(item -> out.add(item.asText()));
        return out;
    }

    @Test
    void theBatchKeepsExactlyTheEffectsV1Keeps() throws Exception {
        JsonNode fixture = fixture();
        for (JsonNode testCase : fixture.path("cases")) {
            ObjectNode hero = sheet(fixture, testCase.path("effects"));
            Map<String, ObjectNode> sheets = new LinkedHashMap<>(Map.of("hero", hero));
            AutomationBatch.apply(request(fixture, testCase, true), "hero", sheets, 0);
            List<String> expected = new ArrayList<>(texts(testCase.path("kept")));
            expected.add("new");
            assertEquals(expected, ids(hero), testCase.path("name").asText());
            JsonNode added = hero.path("effects").get(hero.path("effects").size() - 1);
            assertEquals("channel", added.path("group").asText(), "the stored instance keeps its group, which v1's addEffect reads");
        }
    }

    @Test
    void aGroupMemberStillHeldMakesTheBatchStale() throws Exception {
        JsonNode fixture = fixture();
        JsonNode testCase = fixture.path("cases").get(0);
        ObjectNode hero = sheet(fixture, testCase.path("effects"));
        var rejection = assertThrows(AutomationBatch.Rejection.class,
                () -> AutomationBatch.apply(request(fixture, testCase, false), "hero", new LinkedHashMap<>(Map.of("hero", hero)), 0));
        assertEquals(409, rejection.status());
        assertEquals(ids(sheet(fixture, testCase.path("effects"))), ids(hero), "a rejected batch changes nothing");
    }

    @Test
    void aDmManagedGroupMemberDoesNotBlockTheEffect() throws Exception {
        JsonNode fixture = fixture();
        ObjectNode effects = MAPPER.createObjectNode();
        var list = effects.putArray("effects");
        list.addObject().put("id", "dm").put("name", "Channeling: Air").put("kind", "buff").put("until", "manual")
                .put("group", "channel").put("dmManaged", true);
        ObjectNode testCase = MAPPER.createObjectNode();
        testCase.set("effects", list);
        testCase.putArray("removed");
        ObjectNode hero = sheet(fixture, list);
        AutomationBatch.apply(request(fixture, testCase, false), "hero", new LinkedHashMap<>(Map.of("hero", hero)), 0);
        assertEquals(List.of("dm", "new"), ids(hero));
    }

    @Test
    void refusesAGroupThatIsNotAnId() throws Exception {
        JsonNode fixture = fixture();
        JsonNode testCase = fixture.path("cases").get(1);
        ObjectNode hero = sheet(fixture, testCase.path("effects"));
        ObjectNode request = request(fixture, testCase, true);
        for (JsonNode op : request.path("operations"))
            if ("applyEffect".equals(op.path("type").asText())) ((ObjectNode) op.path("effect")).put("group", "two words");
        var rejection = assertThrows(AutomationBatch.Rejection.class,
                () -> AutomationBatch.apply(request, "hero", new LinkedHashMap<>(Map.of("hero", hero)), 0));
        assertEquals(400, rejection.status());
    }

    @Test
    void theWatchPathRemovesTheGroupLikeV1() throws Exception {
        JsonNode fixture = fixture();
        for (JsonNode testCase : fixture.path("cases")) {
            ObjectNode hero = sheet(fixture, testCase.path("effects"));
            List<JsonNode> removed = new ArrayList<>();
            EffectLifecycle.removeGroup(hero, "channel", removed);
            // removeGroup removes only the group's members; the same-key removal belongs to the effect's stacking.
            List<String> expected = new ArrayList<>();
            for (JsonNode effect : testCase.path("effects"))
                if ("channel".equals(effect.path("group").asText(null)) && !effect.path("dmManaged").asBoolean(false))
                    expected.add(effect.path("id").asText());
            assertEquals(expected, removed.stream().map(effect -> effect.path("id").asText()).toList(), testCase.path("name").asText());
            for (String id : expected) assertEquals(true, texts(testCase.path("removed")).contains(id), "v1 removes " + id + " too");
        }
    }
}
