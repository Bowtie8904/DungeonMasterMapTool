package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task N1 host batch semantics: the ownerless core tracks {@code scars} and {@code permanentHp} (with the same coupled
 * Hope-slot and HP changes as the browser runtime) and a pool spend that one source makes on another source's record.
 */
class AutomationBatchPoolsTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static ObjectNode sheet() throws Exception {
        return (ObjectNode) MAPPER.readTree("""
                {"name": "Hero", "hp": {"slots": 6, "total": 12, "on": 1}, "stress": {"slots": 6, "total": 12, "on": 0},
                 "hope": {"slots": 5, "total": 6, "on": 5}, "armorTrack": {"slots": 3, "total": 12, "on": 0}, "scars": 1,
                 "features": [{"name": "Favor", "instanceId": "feat-1", "automation": {"rules": []}},
                              {"name": "Dark Aegis", "instanceId": "feat-2", "automation": {"rules": []}}],
                 "automationState": {"version": 1, "sources": {"feat-1": {"source": {"kind": "feature", "name": "Favor"}, "resources": {"favor": 2}}}}}
                """);
    }

    private static Map<String, ObjectNode> sheets(ObjectNode sheet) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        out.put("pc-1", sheet);
        return out;
    }

    private static ObjectNode request(String operation, boolean withOwner) throws Exception {
        return request(operation, withOwner, sheet());
    }

    private static ObjectNode request(String operation, boolean withOwner, ObjectNode current) throws Exception {
        String owner = withOwner ? ", \"feat-1\": {\"expected\": " + current.path("automationState").path("sources").path("feat-1")
                + ", \"kind\": \"feature\", \"name\": \"Favor\"}" : "";
        return (ObjectNode) MAPPER.readTree("{\"version\": 1, \"actorId\": \"pc-1\", \"source\": {\"key\": \"feat-2\", \"name\": \"Dark Aegis\"},"
                + " \"rule\": \"use\", \"sources\": {\"feat-2\": {\"expected\": null, \"kind\": \"feature\", \"name\": \"Dark Aegis\"}" + owner + "},"
                + " \"operations\": [" + operation + "]}");
    }

    private static String change(String track, String operation, int requested, int before, int after) {
        return "{\"type\": \"change\", \"resource\": {\"resource\": {\"actor\": \"pc-1\", \"track\": \"" + track + "\"}}, \"operation\": \""
                + operation + "\", \"requested\": " + requested + ", \"amount\": " + Math.abs(after - before) + ", \"before\": " + before
                + ", \"after\": " + after + "}";
    }

    @Test
    void markingScarsCrossesOutHopeSlots() throws Exception {
        ObjectNode sheet = sheet();
        AutomationBatch.apply(request(change("scars", "mark", 3, 1, 4), false), "pc-1", sheets(sheet), 0);
        assertEquals(4, sheet.path("scars").asInt());
        assertEquals(2, sheet.path("hope").path("slots").asInt());
        assertEquals(2, sheet.path("hope").path("on").asInt());
    }

    @Test
    void clearingScarsRestoresHopeSlotsWithoutHope() throws Exception {
        ObjectNode sheet = sheet();
        AutomationBatch.apply(request(change("scars", "clear", 5, 1, 0), false), "pc-1", sheets(sheet), 0);
        assertEquals(0, sheet.path("scars").asInt());
        assertEquals(6, sheet.path("hope").path("slots").asInt());
        assertEquals(5, sheet.path("hope").path("on").asInt());
    }

    @Test
    void permanentlyMarkingHpMarksHpWithinTheSlots() throws Exception {
        ObjectNode sheet = sheet();
        AutomationBatch.apply(request(change("permanentHp", "mark", 9, 0, 6), false), "pc-1", sheets(sheet), 0);
        assertEquals(6, sheet.path("permanentHp").asInt());
        assertEquals(6, sheet.path("hp").path("on").asInt());
    }

    @Test
    void scarsAndPermanentHpNeverPayACostAndPermanentHpIsNeverCleared() throws Exception {
        String spend = "{\"type\": \"spend\", \"resource\": {\"resource\": {\"actor\": \"pc-1\", \"track\": \"scars\"}}, \"amount\": 1, \"before\": 1, \"after\": 2}";
        AutomationBatch.Rejection paid = assertThrows(AutomationBatch.Rejection.class,
                () -> AutomationBatch.apply(request(spend, false), "pc-1", sheets(sheet()), 0));
        assertEquals("Scars and permanently marked HP cannot pay a cost.", paid.getMessage());
        ObjectNode sheet = sheet();
        sheet.put("permanentHp", 2);
        AutomationBatch.Rejection cleared = assertThrows(AutomationBatch.Rejection.class,
                () -> AutomationBatch.apply(request(change("permanentHp", "clear", 1, 2, 1), false), "pc-1", sheets(sheet), 0));
        assertEquals("Permanently marked HP can only be marked.", cleared.getMessage());
        assertEquals(400, cleared.status());
        assertEquals(2, sheet.path("permanentHp").asInt());
    }

    @Test
    void markingStressRaisesItsMarksAsInTheBrowserRuntime() throws Exception {
        ObjectNode sheet = sheet();
        AutomationBatch.apply(request(change("stress", "mark", 2, 0, 2), false), "pc-1", sheets(sheet), 0);
        assertEquals(2, sheet.path("stress").path("on").asInt());
    }

    @Test
    void markingHpAndArmorRaisesTheirMarksAndMarkingASourceResourceLowersIt() throws Exception {
        ObjectNode sheet = sheet();
        AutomationBatch.apply(request(change("hp", "mark", 2, 1, 3), false), "pc-1", sheets(sheet), 0);
        assertEquals(3, sheet.path("hp").path("on").asInt());
        AutomationBatch.apply(request(change("armor", "mark", 1, 0, 1), false), "pc-1", sheets(sheet), 0);
        assertEquals(1, sheet.path("armorTrack").path("on").asInt());
        String mark = "{\"type\": \"change\", \"resource\": {\"resource\": {\"actor\": \"pc-1\", \"source\": \"feat-1\", \"resource\": \"charge\"}},"
                + " \"operation\": \"mark\", \"requested\": 1, \"amount\": 1, \"before\": 2, \"after\": 1}";
        ObjectNode charged = sheet();
        ((ObjectNode) charged.path("automationState").path("sources").path("feat-1")).putObject("resources").put("charge", 2);
        AutomationBatch.apply(request(mark, true, charged), "pc-1", sheets(charged), 0);
        assertEquals(1, charged.path("automationState").path("sources").path("feat-1").path("resources").path("charge").asInt());
    }

    @Test
    void scarsUseTheDefaultHopeTotalWhenTheSheetHasNone() throws Exception {
        ObjectNode sheet = sheet();
        ((ObjectNode) sheet.path("hope")).remove("total");
        AutomationBatch.apply(request(change("scars", "mark", 9, 1, 6), false), "pc-1", sheets(sheet), 0);
        assertEquals(6, sheet.path("scars").asInt());
        assertEquals(0, sheet.path("hope").path("slots").asInt());
    }

    @Test
    void fillingTheHpTrackWithPermanentHpEndsASpectralEffectAsV1Does() throws Exception {
        ObjectNode sheet = sheet();
        sheet.putArray("effects").add(MAPPER.readTree("{\"id\": \"ghost\", \"name\": \"Spectral\", \"spectralHp\": 1}"))
                .add(MAPPER.readTree("{\"id\": \"kept\", \"name\": \"Blessed\"}"));
        AutomationBatch.apply(request(change("permanentHp", "mark", 6, 0, 6), false), "pc-1", sheets(sheet), 0);
        assertEquals(6, sheet.path("hp").path("on").asInt());
        assertEquals(1, sheet.path("effects").size());
        assertEquals("kept", sheet.path("effects").get(0).path("id").asText());
        assertTrue(sheet.path("spectralBlocked").asBoolean());
    }

    // ---- task N2: shared pool writes are checked against the character's v2 declarations ----

    private static final String SHARE = "{\"rules\": [{\"id\": \"resources\", \"trigger\": {\"type\": \"passive\"}, \"steps\": ["
            + "{\"type\": \"resource\", \"id\": \"favor\", \"label\": \"Favor\", \"initial\": 3, \"max\": 6, \"pool\": \"favor\"},"
            + "{\"type\": \"resource\", \"id\": \"red\", \"label\": \"Red\", \"initial\": 0, \"group\": \"Circles\", \"groupMax\": 4, \"pool\": \"red\"},"
            + "{\"type\": \"resource\", \"id\": \"blue\", \"label\": \"Blue\", \"initial\": 0, \"group\": \"Circles\", \"groupMax\": 4, \"pool\": \"blue\"}]}]}";
    private static final String BIND = "{\"rules\": [{\"id\": \"pool-bindings\", \"trigger\": {\"type\": \"passive\"}, \"steps\": ["
            + "{\"type\": \"bindPool\", \"id\": \"favor\", \"pool\": \"favor\", \"access\": \"write\"},"
            + "{\"type\": \"bindPool\", \"id\": \"ward\", \"pool\": \"ward\", \"access\": \"read\"}]},"
            + "{\"id\": \"state\", \"trigger\": {\"type\": \"passive\"}, \"steps\": ["
            + "{\"type\": \"state\", \"id\": \"banishDifficulty\", \"valueType\": \"number\", \"optional\": true},"
            + "{\"type\": \"state\", \"id\": \"count\", \"valueType\": \"number\", \"initial\": 0}]}]}";

    /** Favor shares favor, red and blue (red and blue in one group of at most 4); Dark Aegis write-binds favor and read-binds ward; Focus is v1. */
    private static ObjectNode pooled() throws Exception {
        ObjectNode sheet = (ObjectNode) MAPPER.readTree("""
                {"name": "Hero", "level": 3, "hp": {"slots": 6, "total": 12, "on": 1}, "stress": {"slots": 6, "total": 12, "on": 0},
                 "hope": {"slots": 6, "total": 6, "on": 5}, "armorTrack": {"slots": 3, "total": 12, "on": 0}, "gold": 25,
                 "proficiency": {"on": 1}, "traits": [], "loadout": [], "vault": [], "heritage": [], "inventory": [], "effects": [],
                 "features": [{"name": "Favor", "instanceId": "feat-1"}, {"name": "Dark Aegis", "instanceId": "feat-2"},
                              {"name": "Focus", "instanceId": "feat-3", "automation": {"resources": [{"id": "focus", "label": "Focus", "initial": 2}]}}],
                 "resources": {"focus": 2}}
                """);
        ((ObjectNode) sheet.path("features").get(0)).set("automation", MAPPER.readTree(SHARE));
        ((ObjectNode) sheet.path("features").get(1)).set("automation", MAPPER.readTree(BIND));
        return sheet;
    }

    private static String pool(String key, String type, String operation, int requested, int before, int after) {
        String head = "{\"type\": \"" + type + "\", \"resource\": {\"resource\": {\"actor\": \"pc-1\", \"pool\": \"" + key + "\"}}, ";
        return type.equals("spend") ? head + "\"amount\": " + requested + ", \"before\": " + before + ", \"after\": " + after + "}"
                : head + "\"operation\": \"" + operation + "\", \"requested\": " + requested + ", \"amount\": " + Math.abs(after - before)
                + ", \"before\": " + before + ", \"after\": " + after + "}";
    }

    /** A request whose workflow source is Favor (feat-1), the source that shares favor, red and blue. */
    private static ObjectNode fromFavor(String operation) throws Exception {
        return (ObjectNode) MAPPER.readTree("{\"version\": 1, \"actorId\": \"pc-1\", \"source\": {\"key\": \"feat-1\", \"name\": \"Favor\"},"
                + " \"rule\": \"use\", \"sources\": {\"feat-1\": {\"expected\": null, \"kind\": \"feature\", \"name\": \"Favor\"}},"
                + " \"operations\": [" + operation + "]}");
    }

    private static AutomationBatch.Rejection rejected(String operation, ObjectNode sheet) {
        return assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(request(operation, false, sheet), "pc-1", sheets(sheet), 0));
    }

    @Test
    void aWriteBoundPoolChangeWritesTheCharacterLevelResourcesMap() throws Exception {
        ObjectNode sheet = pooled();
        sheet.with("resources").put("favor", 2);
        AutomationBatch.Result result = AutomationBatch.apply(request(pool("favor", "spend", null, 1, 2, 1), false, sheet), "pc-1", sheets(sheet), 0);
        assertEquals(1, sheet.path("resources").path("favor").asInt());
        assertTrue(sheet.path("automationState").path("sources").path("feat-2").isMissingNode());
        assertTrue(result.changedActors().contains("pc-1"));
        // A stale saved value is rejected.
        assertEquals(409, rejected(pool("favor", "change", "gain", 1, 5, 6), sheet).status());
    }

    @Test
    void anAbsentValueIsTheDefiningSourcesInitialValueNotTheClientsBefore() throws Exception {
        ObjectNode sheet = pooled();
        assertEquals(409, rejected(pool("favor", "change", "gain", 1, 5, 6), sheet).status());
        sheet.with("resources").putNull("favor");
        AutomationBatch.apply(request(pool("favor", "change", "gain", 1, 3, 4), false, sheet), "pc-1", sheets(sheet), 0);
        assertEquals(4, sheet.path("resources").path("favor").asInt());
        ObjectNode broken = pooled();
        broken.with("resources").put("favor", "lots");
        assertEquals(400, rejected(pool("favor", "change", "gain", 1, 3, 4), broken).status());
        assertEquals("lots", broken.path("resources").path("favor").asText());
    }

    @Test
    void undeclaredReadOnlyV1OwnedAndForeignNamespaceKeysAreRejected() throws Exception {
        for (String key : List.of("ember", "ward", "focus", "Copycat/Dark Army/favor")) {
            ObjectNode sheet = pooled();
            AutomationBatch.Rejection rejection = rejected(pool(key, "change", "clear", 1, 2, 1), sheet);
            assertEquals(400, rejection.status(), key);
            assertTrue(rejection.getMessage().contains("write access"), key + ": " + rejection.getMessage());
            assertEquals(sheet.path("resources").path("focus").asInt(), 2);
        }
    }

    @Test
    void aPoolWithoutAnActiveDefiningSourceCannotChange() throws Exception {
        ObjectNode sheet = pooled();
        // The only source sharing favor becomes a vault card: it still declares the pool but no longer defines it.
        ObjectNode favor = (ObjectNode) sheet.withArray("features").remove(0);
        sheet.withArray("vault").add(favor.put("instanceId", "card-1").put("level", 1).put("domain", "Grace").put("type", "Ability"));
        sheet.with("resources").put("favor", 2);
        AutomationBatch.Rejection rejection = rejected(pool("favor", "spend", null, 1, 2, 1), sheet);
        assertTrue(rejection.getMessage().contains("no active v2 source shares the pool"), rejection.getMessage());
        assertEquals(2, sheet.path("resources").path("favor").asInt());
    }

    @Test
    void poolChangesStayWithinTheMaximumAndGroupRoomAsWholeNumbers() throws Exception {
        ObjectNode sheet = pooled();
        sheet.with("resources").put("favor", 5);
        // A gain stops at the maximum (6); a result past it, a set above it and fractions are rejected.
        assertEquals(400, rejected(pool("favor", "change", "gain", 3, 5, 8), sheet).status());
        assertEquals(400, rejected(pool("favor", "change", "set", 7, 5, 7), sheet).status());
        assertEquals(400, rejected(pool("favor", "change", "gain", 1, 5, 5).replace("\"requested\": 1", "\"requested\": 0.5")
                .replace("\"after\": 5", "\"after\": 5.5"), sheet).status());
        AutomationBatch.apply(request(pool("favor", "change", "gain", 3, 5, 6), false, sheet), "pc-1", sheets(sheet), 0);
        assertEquals(6, sheet.path("resources").path("favor").asInt());
        // Red and blue share a group of at most 4: with 3 red, blue gains at most 1.
        sheet.with("resources").put("red", 3);
        String tooMuch = pool("blue", "change", "gain", 2, 0, 2);
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(fromFavor(tooMuch), "pc-1", sheets(sheet), 0)).status());
        AutomationBatch.apply(fromFavor(pool("blue", "change", "gain", 2, 0, 1)), "pc-1", sheets(sheet), 0);
        assertEquals(1, sheet.path("resources").path("blue").asInt());
    }

    @Test
    void onlyTheWorkflowSourceWritesThroughItsShareOrItsActiveWriteBinding() throws Exception {
        // Dark Aegis binds favor but not red, which only Favor shares.
        ObjectNode sheet = pooled();
        assertTrue(rejected(pool("red", "change", "gain", 1, 0, 1), sheet).getMessage().contains("write access"));
        AutomationBatch.apply(fromFavor(pool("red", "change", "gain", 1, 0, 1)), "pc-1", sheets(sheet), 0);
        assertEquals(1, sheet.path("resources").path("red").asInt());
        // A binder that is not active (a vault card) cannot write through its binding.
        ObjectNode vaulted = pooled();
        ObjectNode aegis = (ObjectNode) vaulted.withArray("features").remove(1);
        vaulted.withArray("vault").add(aegis.put("instanceId", "feat-2").put("level", 1).put("domain", "Grace").put("type", "Ability"));
        ObjectNode fromVault = (ObjectNode) MAPPER.readTree(request(pool("favor", "change", "gain", 1, 3, 4), false, vaulted).toString()
                .replace("\"kind\":\"feature\",\"name\":\"Dark Aegis\"", "\"kind\":\"card\",\"name\":\"Dark Aegis\""));
        AutomationBatch.Rejection rejection = assertThrows(AutomationBatch.Rejection.class,
                () -> AutomationBatch.apply(fromVault, "pc-1", sheets(vaulted), 0));
        assertTrue(rejection.getMessage().contains("while active"), rejection.getMessage());
    }

    @Test
    void theGroupRoomCountsV1DefinedMembersAndEachStoredKeyOnce() throws Exception {
        // A v1 feature defines green (and red again) in the same group: red 1 counts once, green 2 counts, the v2 blue gains
        // at most 4 - 1 - 2 = 1, as v1 resourceGroupRoom gives.
        ObjectNode sheet = pooled();
        sheet.withArray("features").add(MAPPER.readTree("""
                {"name": "Old Circles", "instanceId": "feat-4", "automation": {"resources": [
                  {"id": "green", "label": "Green", "initial": 0, "group": "Circles", "groupMax": 4},
                  {"id": "red", "label": "Red", "initial": 0, "group": "Circles", "groupMax": 4}]}}"""));
        sheet.with("resources").put("red", 1).put("green", 2);
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class,
                () -> AutomationBatch.apply(fromFavor(pool("blue", "change", "gain", 2, 0, 2)), "pc-1", sheets(sheet), 0)).status());
        AutomationBatch.apply(fromFavor(pool("blue", "change", "gain", 2, 0, 1)), "pc-1", sheets(sheet), 0);
        assertEquals(1, sheet.path("resources").path("blue").asInt());
    }

    @Test
    void aGainOnAPoolAboveItsRoomLowersItAsV1Does() throws Exception {
        // red 3 + blue 3 exceed the group maximum 4: gaining blue sets min(room 1, 3 + 1) = 1, as v1's runAction does.
        ObjectNode sheet = pooled();
        sheet.with("resources").put("red", 3).put("blue", 3);
        AutomationBatch.apply(fromFavor(pool("blue", "change", "gain", 1, 3, 1)), "pc-1", sheets(sheet), 0);
        assertEquals(1, sheet.path("resources").path("blue").asInt());
    }

    @Test
    void fractionalSavedGoldIsADocumentedHostRejection() throws Exception {
        // v1 accepts fractional coins; the host batch keeps tracks whole and rejects (schema reference, gold track).
        ObjectNode sheet = pooled();
        sheet.put("gold", 25.5);
        String spend = "{\"type\": \"spend\", \"resource\": {\"resource\": {\"actor\": \"pc-1\", \"track\": \"gold\"}}, \"amount\": 10, \"before\": 25.5, \"after\": 15.5}";
        assertEquals(400, rejected(spend, sheet).status());
        assertEquals(25.5, sheet.path("gold").asDouble());
    }

    @Test
    void aStateClearRemovesTheSavedValue() throws Exception {
        ObjectNode sheet = pooled();
        sheet.putObject("automationState").put("version", 1).putObject("sources").putObject("feat-2")
                .putObject("state").put("banishDifficulty", 14);
        ((ObjectNode) sheet.path("automationState").path("sources").path("feat-2")).putObject("source").put("kind", "feature").put("name", "Dark Aegis");
        String expected = sheet.path("automationState").path("sources").path("feat-2").toString();
        String clear = "{\"type\": \"setState\", \"source\": \"feat-2\", \"state\": \"banishDifficulty\", \"clear\": true}";
        ObjectNode request = (ObjectNode) MAPPER.readTree(request(clear, false, sheet).toString()
                .replace("\"feat-2\":{\"expected\":null", "\"feat-2\":{\"expected\":" + expected));
        AutomationBatch.apply(request, "pc-1", sheets(sheet), 0);
        assertTrue(sheet.path("automationState").path("sources").path("feat-2").path("state").path("banishDifficulty").isMissingNode());
        String bad = clear.replace("\"clear\": true", "\"clear\": false");
        ObjectNode again = (ObjectNode) MAPPER.readTree(request(bad, false, sheet).toString()
                .replace("\"feat-2\":{\"expected\":null", "\"feat-2\":{\"expected\":" + sheet.path("automationState").path("sources").path("feat-2")));
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(again, "pc-1", sheets(sheet), 0)).status());
    }

    /** A setState batch from Dark Aegis (feat-2) on the state record of {@code source}, with the expected records filled in. */
    private static ObjectNode stateRequest(ObjectNode sheet, String source, String op) throws Exception {
        ObjectNode request = request(op, false, sheet);
        JsonNode saved = sheet.path("automationState").path("sources");
        ObjectNode declared = (ObjectNode) request.path("sources");
        declared.putObject("feat-2").put("kind", "feature").put("name", "Dark Aegis")
                .set("expected", saved.has("feat-2") ? saved.get("feat-2").deepCopy() : com.fasterxml.jackson.databind.node.NullNode.getInstance());
        if (!source.equals("feat-2"))
            declared.putObject(source).put("kind", "feature").put("name", "Favor")
                    .set("expected", saved.has(source) ? saved.get(source).deepCopy() : com.fasterxml.jackson.databind.node.NullNode.getInstance());
        return request;
    }

    @Test
    void stateWritesAreCheckedAgainstTheWorkflowSourcesDeclarations() throws Exception {
        String clearCount = "{\"type\": \"setState\", \"source\": \"feat-2\", \"state\": \"count\", \"clear\": true}";
        String otherSource = "{\"type\": \"setState\", \"source\": \"feat-1\", \"state\": \"count\", \"value\": 1}";
        String undeclared = "{\"type\": \"setState\", \"source\": \"feat-2\", \"state\": \"mood\", \"value\": 1}";
        String text = "{\"type\": \"setState\", \"source\": \"feat-2\", \"state\": \"count\", \"value\": \"lots\"}";
        for (String[] item : new String[][] {{clearCount, "feat-2", "not optional"}, {otherSource, "feat-1", "its own source"},
                {undeclared, "feat-2", "declares no state"}, {text, "feat-2", "Invalid value"}}) {
            ObjectNode sheet = pooled();
            AutomationBatch.Rejection rejection = assertThrows(AutomationBatch.Rejection.class,
                    () -> AutomationBatch.apply(stateRequest(sheet, item[1], item[0]), "pc-1", sheets(sheet), 0));
            assertEquals(400, rejection.status(), item[0]);
            assertTrue(rejection.getMessage().contains(item[2]), rejection.getMessage());
        }
        ObjectNode sheet = pooled();
        AutomationBatch.apply(stateRequest(sheet, "feat-2", "{\"type\": \"setState\", \"source\": \"feat-2\", \"state\": \"count\", \"value\": 3}"),
                "pc-1", sheets(sheet), 0);
        assertEquals(3, sheet.path("automationState").path("sources").path("feat-2").path("state").path("count").asInt());
    }

    @Test
    void goldIsSpentGainedAndNeverMarked() throws Exception {
        ObjectNode sheet = pooled();
        String spend = "{\"type\": \"spend\", \"resource\": {\"resource\": {\"actor\": \"pc-1\", \"track\": \"gold\"}}, \"amount\": 20, \"before\": 25, \"after\": 5}";
        AutomationBatch.apply(request(spend, false, sheet), "pc-1", sheets(sheet), 0);
        assertEquals(5, sheet.path("gold").asInt());
        assertEquals(409, rejected(spend.replace("\"before\": 25, \"after\": 5", "\"before\": 5, \"after\": -15"), sheet).status());
        AutomationBatch.apply(request(change("gold", "gain", 10, 5, 15), false, sheet), "pc-1", sheets(sheet), 0);
        assertEquals(15, sheet.path("gold").asInt());
        assertEquals(400, rejected(change("gold", "mark", 1, 15, 16), sheet).status());
        ObjectNode poor = pooled();
        poor.remove("gold");
        AutomationBatch.apply(request(change("gold", "gain", 3, 0, 3), false, poor), "pc-1", sheets(poor), 0);
        assertEquals(3, poor.path("gold").asInt());
    }
}
