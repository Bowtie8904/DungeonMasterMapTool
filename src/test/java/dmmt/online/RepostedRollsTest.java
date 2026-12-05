package dmmt.online;

import dmmt.online.automation.TestTexts;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SourceAutomation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static dmmt.testkit.Json.obj;

/**
 * A roll in chat posted again without some of its dice ({@link RepostedRolls}, the {@code repostRoll} step), as a repost chain
 * continues its damage on the next target.
 */
class RepostedRollsTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    /** Repost continuations of a doubled (the legacy "Smite" doubling label), a plain, a kept-highest and a mixed weapon roll. */
    @Test
    void continuesRepostedDamageWithoutTheRemovedDie() {
        ObjectNode smite = obj("""
                {"expression":"(3d8+2+1d6)*2","total":44,"rolls":[3,4,8,5],"source":"damage","label":"Sword damage",
                 "breakdown":[{"label":"Weapon","expression":"3d8","total":15,"rolls":[3,4,8]},
                   {"label":"Weapon","expression":"2","total":2,"rolls":[]},
                   {"label":"Bonus","expression":"1d6","total":5,"rolls":[5]},
                   {"label":"Smite","expression":"22","total":22,"rolls":[]}]}""");
        ObjectNode continued = RepostedRolls.repost(smite, List.of(2), null, null, "Test Run", 100);
        assertEquals(28, continued.path("total").asInt());
        assertEquals(7, continued.path("breakdown").path(0).path("total").asInt());
        assertEquals(14, continued.path("breakdown").path(3).path("total").asInt());
        assertEquals("[3,4,5]", continued.path("rolls").toString());
        assertEquals("Sword damage", continued.path("label").asText());

        ObjectNode plain = obj("""
                {"id":3,"ts":30,"expression":"3d8 + 2 + 1d6","total":22,"rolls":[3,4,8,5],"featureUses":["a:v2:x:y"],
                 "breakdown":[{"label":"Weapon","expression":"3d8","total":15,"rolls":[3,4,8]},
                   {"label":"Weapon","expression":"2","total":2,"rolls":[]},
                   {"label":"Bonus","expression":"1d6","total":5,"rolls":[5]}]}""");
        ObjectNode second = RepostedRolls.repost(plain, List.of(2), "Test Run damage", "Removed {result}", "Test Run", 100);
        assertEquals(14, second.path("total").asInt());
        assertEquals("2d8 + 2 + 1d6", second.path("expression").asText());
        assertEquals("[3,4,5]", second.path("rolls").toString());
        assertEquals("Test Run damage", second.path("label").asText());
        assertEquals("Removed 14", second.path("featureRoll").path("consequence").asText());
        assertEquals("Test Run", second.path("featureRoll").path("name").asText());
        for (String field : List.of("id", "ts", "featureUses")) assertFalse(second.has(field), field);
        // The original die 1 (the 4) is now the second face.
        assertEquals(10, RepostedRolls.repost(second, List.of(1), null, null, "Test Run", 100).path("total").asInt());
        assertEquals(22, plain.path("total").asInt());

        ObjectNode dropped = obj("""
                {"expression":"4d8kh3 + 5","total":24,"rolls":[1,4,8,7],
                 "breakdown":[{"label":"Weapon","expression":"4d8kh3","total":19,"rolls":[1,4,8,7]},
                   {"label":"Weapon","expression":"5","total":5,"rolls":[]}]}""");
        ObjectNode kept = RepostedRolls.repost(dropped, List.of(2), null, null, "Test Run", 100);
        assertEquals(16, kept.path("total").asInt());
        assertEquals("2d8 + 5", kept.path("expression").asText());
        assertEquals("[4,7]", kept.path("rolls").toString());
        assertEquals(11, kept.path("breakdown").path(0).path("total").asInt());
        // An originally dropped die cannot be removed.
        assertThrows(IllegalArgumentException.class, () -> RepostedRolls.repost(dropped, List.of(0), null, null, "Test Run", 100));

        ObjectNode mixed = obj("""
                {"expression":"3d8+3d6+2","total":28,"rolls":[1,4,8,2,5,6],
                 "breakdown":[{"label":"Weapon","expression":"3d8+3d6","total":26,"rolls":[1,4,8,2,5,6]},
                   {"label":"Bonus","expression":"2","total":2,"rolls":[]}]}""");
        ObjectNode next = RepostedRolls.repost(mixed, List.of(4), null, null, "Test Run", 100);
        assertEquals(23, next.path("total").asInt());
        assertEquals("3d8+2d6+2", next.path("expression").asText());
        assertEquals("[1,4,8,2,6]", next.path("rolls").toString());
        for (int i = 0; i < 3; i++) next = RepostedRolls.repost(next, List.of(0), null, null, "Test Run", 100);
        assertEquals("2d6+2", next.path("expression").asText());
        assertEquals(10, next.path("total").asInt());
    }

    /**
     * A die a feature maximized (Versatile Fighter) is a removable die of the run; the option-tagged entry lists it in
     * {@code maximized}, addressed after the faces.
     */
    @Test
    void removesAMaximizedDie() {
        ObjectNode mixed = obj("""
                {"expression":"3d8kh2+2d6kh1+6","total":26,"rolls":[1,7,8,2,5],
                 "breakdown":[{"label":"Weapon","expression":"3d8kh2+2d6kh1+6","total":26,"rolls":[1,7,8,2,5],"option":"option:effect:r:damage","maximized":[6]}]}""");
        ObjectNode next = RepostedRolls.repost(mixed, List.of(5), null, null, "Test Run", 100);
        assertEquals(20, next.path("total").asInt());
        assertEquals("2d8+1d6", next.path("expression").asText());
        assertEquals("[7,8,5]", next.path("rolls").toString());
        assertFalse(next.path("breakdown").path(0).has("maximized"));
        assertEquals(1, RepostedRolls.maximizedCount(mixed));
        // Removing a rolled die keeps the maximized one, which stays removable.
        ObjectNode rolled = RepostedRolls.repost(mixed, List.of(4), null, null, "Test Run", 100);
        assertEquals("2d8+6", rolled.path("expression").asText());
        assertEquals(21, rolled.path("total").asInt());
        assertEquals("[6]", rolled.path("breakdown").path(0).path("maximized").toString());
        assertEquals(15, RepostedRolls.repost(rolled, List.of(2), null, null, "Test Run", 100).path("total").asInt());

        ObjectNode doubled = obj("""
                {"expression":"(2d8+8+2)*2","total":34,"rolls":[3,4],
                 "breakdown":[{"label":"Weapon","expression":"(2d8+8)*2","total":30,"rolls":[3,4],"option":"option:effect:r:damage","maximized":[8]},
                   {"label":"Weapon","expression":"(2)*2","total":4,"rolls":[]}]}""");
        assertEquals(18, RepostedRolls.repost(doubled, List.of(2), null, null, "Test Run", 100).path("total").asInt());
        // An entry without an option tag has no maximized dice to address.
        ObjectNode untagged = obj("""
                {"expression":"1d8+8","total":13,"rolls":[5],"breakdown":[{"label":"Weapon","expression":"1d8+8","total":13,"rolls":[5],"maximized":[8]}]}""");
        assertThrows(IllegalArgumentException.class, () -> RepostedRolls.repost(untagged, List.of(1), null, null, "Run", 100));
    }

    @Test
    void rejectsDiceThatCannotBeRemoved() {
        ObjectNode duality = obj("""
                {"kind":"duality","expression":"1d12+1d12+1d6","total":15,"rolls":[5,4,6],
                 "breakdown":[{"label":"Hope die","expression":"1d12","total":5,"rolls":[5]},{"label":"Fear die","expression":"1d12","total":4,"rolls":[4]},
                   {"label":"Bonus","expression":"1d6","total":6,"rolls":[6]}]}""");
        assertThrows(IllegalArgumentException.class, () -> RepostedRolls.repost(duality, List.of(2), null, null, "Run", 100));
        ObjectNode combo = obj("""
                {"expression":"2d8+2d4","total":14,"rolls":[3,5,2,4],
                 "breakdown":[{"label":"Weapon","expression":"2d8","total":8,"rolls":[3,5]},{"label":"Combo Strike d4","expression":"2d4","total":6,"rolls":[2,4]}]}""");
        assertThrows(IllegalArgumentException.class, () -> RepostedRolls.repost(combo, List.of(2), null, null, "Run", 100));
        ObjectNode subtracted = obj("""
                {"expression":"2d8-1d6","total":5,"rolls":[3,5,3],
                 "breakdown":[{"label":"Weapon","expression":"2d8-1d6","total":5,"rolls":[3,5,3]}]}""");
        assertThrows(IllegalArgumentException.class, () -> RepostedRolls.repost(subtracted, List.of(2), null, null, "Run", 100));
        ObjectNode added = RepostedRolls.repost(subtracted, List.of(1), null, null, "Run", 100);
        assertEquals(0, added.path("total").asInt());
        assertEquals("1d8-1d6", added.path("expression").asText());
        ObjectNode single = obj("""
                {"expression":"1d8+2","total":7,"rolls":[5],"breakdown":[{"label":"Weapon","expression":"1d8","total":5,"rolls":[5]},
                   {"label":"Bonus","expression":"2","total":2,"rolls":[]}]}""");
        assertThrows(IllegalArgumentException.class, () -> RepostedRolls.repost(single, List.of(0), null, null, "Run", 100));
        assertThrows(IllegalArgumentException.class, () -> RepostedRolls.repost(subtracted, List.of(1, 1), null, null, "Run", 100));
        assertThrows(IllegalArgumentException.class, () -> RepostedRolls.repost(subtracted, List.of(3), null, null, "Run", 100));
    }

    /**
     * Generated repost runs (reposted-roll-runs.json: plain, doubled and Smite-doubled rolls of kept-highest and mixed weapon
     * pools): every removal of a die, by its position in the latest roll, leaves the listed total, expression and faces of the
     * roll and of its weapon entry.
     */
    @Test
    void generatedRunsLeaveTheListedRolls() throws Exception {
        JsonNode runs = JSON.readTree(java.nio.file.Path.of("src/test/resources/daggerheart/automation-v2/reposted-roll-runs.json").toFile())
                .path("runs");
        int compared = 0;
        for (JsonNode run : runs) {
            ObjectNode roll = (ObjectNode) run.path("roll").deepCopy();
            String name = run.path("mode").asText() + " " + run.path("roll").path("expression").asText();
            for (JsonNode removal : run.path("removals")) {
                roll = RepostedRolls.repost(roll, List.of(removal.path("position").asInt()), null, null, "Test Run", 100);
                assertEquals(removal.path("total").asInt(), roll.path("total").asInt(), name);
                assertEquals(removal.path("expression").asText(), roll.path("expression").asText(), name);
                assertEquals(removal.path("rolls"), roll.path("rolls"), name);
                JsonNode weapon = roll.path("breakdown").path(0);
                assertEquals(removal.path("weapon").path("total").asInt(), weapon.path("total").asInt(), name);
                assertEquals(removal.path("weapon").path("expression").asText(), weapon.path("expression").asText(), name);
                assertEquals(removal.path("weapon").path("rolls"), weapon.path("rolls"), name);
                compared++;
            }
        }
        assertEquals(81, compared);
    }

    @Test
    void aBatchPostsTheRollAgainOnlyForItsAuthorizingStep() {
        ObjectNode posted = obj("""
                {"id":8,"ts":80,"type":"roll","kind":"dice","actorId":"hero","fromId":"p1","expression":"3d8+2","label":"Sword damage",
                 "rolls":[6,2,7],"total":17,"source":"damage,option:feat:Trick:run","toId":"dm",
                 "breakdown":[{"label":"Sword damage","expression":"3d8","rolls":[6,2,7],"total":15,"option":"option:feat:Trick:run"},
                              {"label":"Bonus","expression":"2","rolls":[],"total":2}]}""");
        String rule = """
                {"rules":[{"id":"r","label":"Continue","trigger":{"type":"roll","phase":"after","on":"damage","activation":"optional"},
                  "steps":[{"type":"repostRoll","where":{"expr":"die.kept"},"count":1,"prompt":"Remove a die","label":"Next target",
                    "consequence":"Reused for the next target: {result}.","as":"left"}]}]}""";
        SourceAutomation.V2 rules = SourceAutomation.of(TestTexts.filled(obj(rule), "Trick")).v2("classes", "Trick");
        ObjectNode request = JSON.createObjectNode().put("version", 1).put("actorId", "hero").put("rule", "r").put("label", "Continue");
        request.putObject("source").put("key", "f1").put("name", "Trick");
        request.putObject("sources").putObject("f1").putNull("expected").put("kind", "feature").put("name", "Trick");
        ObjectNode op = request.putArray("operations").addObject().put("type", "repostRoll").put("source", "f1").put("from", "event-roll")
                .put("label", "Next target").put("consequence", "Reused for the next target: {result}.");
        op.putArray("dice").add(1);
        ObjectNode reference = request.putObject("roll").put("id", 8).put("ts", 80);
        reference.set("rolls", posted.path("rolls").deepCopy());
        reference.put("total", 17);
        java.util.function.Function<ObjectNode, AutomationBatch.Result> apply = batch -> {
            Map<String, ObjectNode> sheets = new java.util.LinkedHashMap<>();
            ObjectNode sheet = JSON.createObjectNode();
            sheet.putArray("features").addObject().put("instanceId", "f1").put("name", "Trick");
            sheets.put("hero", sheet);
            return AutomationBatch.apply(batch, "hero", sheets, 0, new AutomationBatch.PostedRoll(posted.deepCopy(), rules, 100, new Random(1)), Set.of());
        };
        AutomationBatch.Result result = apply.apply(request);
        assertEquals(1, result.reposted().size());
        ObjectNode copy = result.reposted().getFirst();
        assertEquals(15, copy.path("total").asInt());
        assertEquals("2d8+2", copy.path("expression").asText());
        assertEquals("[6,7]", copy.path("rolls").toString());
        assertEquals("Next target", copy.path("label").asText());
        assertEquals("Reused for the next target: 15.", copy.path("featureRoll").path("consequence").asText());
        assertEquals("damage,option:feat:Trick:run", copy.path("source").asText());
        assertEquals("dm", copy.path("toId").asText());
        assertEquals("option:feat:Trick:run", copy.path("breakdown").path(0).path("option").asText());
        // The roll in chat is unchanged apart from the rule's claim.
        assertEquals(17, result.postedRoll().path("total").asInt());
        assertEquals("[\"hero:v2:f1:r\"]", result.postedRoll().path("featureUses").toString());

        ObjectNode twoDice = request.deepCopy();
        ((ArrayNode) twoDice.path("operations").get(0).path("dice")).add(0);
        assertEquals(403, assertThrows(AutomationBatch.Rejection.class, () -> apply.apply(twoDice)).status());
        ObjectNode relabelled = request.deepCopy();
        ((ObjectNode) relabelled.path("operations").get(0)).put("label", "Other");
        assertEquals(403, assertThrows(AutomationBatch.Rejection.class, () -> apply.apply(relabelled)).status());
        ObjectNode unnamed = request.deepCopy();
        unnamed.remove("roll");
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class, () -> apply.apply(unnamed)).status());
        ObjectNode outOfRange = request.deepCopy();
        ((ArrayNode) outOfRange.path("operations").get(0).path("dice")).set(0, JSON.getNodeFactory().numberNode(9));
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class, () -> apply.apply(outOfRange)).status());
    }
}
