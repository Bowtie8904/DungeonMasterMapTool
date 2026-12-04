package dmmt.online;

import dmmt.online.automation.TestTexts;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Batch validation for the sheet's multi-run commits (F1): several chained runs and their client reports in one batch. */
class AutomationBatchTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static ObjectNode sheet() {
        ObjectNode sheet = MAPPER.createObjectNode();
        sheet.putObject("hope").put("on", 5).put("slots", 6);
        sheet.putObject("hp").put("on", 0).put("slots", 6);
        sheet.putObject("stress").put("on", 0).put("slots", 6);
        sheet.putObject("armorTrack").put("on", 0).put("slots", 3);
        ArrayNode features = sheet.putArray("features");
        features.addObject().put("instanceId", "f-1").put("name", "Rally");
        features.addObject().put("instanceId", "f-2").put("name", "Ward");
        sheet.putArray("effects");
        return sheet;
    }

    private static Map<String, ObjectNode> sheets() {
        Map<String, ObjectNode> sheets = new LinkedHashMap<>();
        sheets.put("hero", sheet());
        return sheets;
    }

    private static ObjectNode spend(int before, int after) {
        ObjectNode op = MAPPER.createObjectNode().put("type", "spend");
        op.putObject("resource").putObject("resource").put("actor", "hero").put("track", "hope");
        return op.put("amount", before - after).put("before", before).put("after", after);
    }

    /** Two runs of different sources (a Rally action and a Ward option), chained, as the sheet's request batch sends them. */
    private static ObjectNode request() {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "hero").put("rule", "action-rally")
                .put("label", "Rally, Ward");
        request.putObject("source").put("key", "f-1").put("name", "Rally");
        ObjectNode sources = request.putObject("sources");
        sources.putObject("f-1").putNull("expected").put("kind", "feature").put("name", "Rally");
        sources.putObject("f-2").putNull("expected").put("kind", "feature").put("name", "Ward");
        ArrayNode operations = request.putArray("operations");
        operations.add(spend(5, 4));
        operations.add(spend(4, 3));
        ObjectNode effect = operations.addObject().put("type", "applyEffect").put("holder", "hero").put("id", "e-1").put("source", "f-2");
        effect.putObject("effect").put("key", "warded").put("name", "Warded").put("kind", "buff").put("duration", "scene")
                .put("stacking", "replaceKey");
        effect.putObject("params");
        return request;
    }

    @Test
    void chainedRunsOfSeveralSourcesCommitTogetherAndNameEachEffectAfterItsOwnSource() {
        Map<String, ObjectNode> sheets = sheets();
        AutomationBatch.Result result = AutomationBatch.apply(TestBatches.labeled(request()), "hero", sheets, 0);
        assertEquals(3, sheets.get("hero").path("hope").path("on").asInt());
        var effect = sheets.get("hero").path("effects").get(0);
        assertEquals("Ward", effect.path("source").asText());
        assertEquals("f-2", effect.path("sourceKey").asText());
        assertNull(result.messages(), "Without reports the host keeps its default action message");
    }

    @Test
    void aRunThatDoesNotContinueFromThePreviousOneRejectsTheWholeBatch() {
        ObjectNode request = request();
        ((ArrayNode) request.path("operations")).set(1, spend(5, 4));
        Map<String, ObjectNode> sheets = sheets();
        AutomationBatch.Rejection rejection = assertThrows(AutomationBatch.Rejection.class,
                () -> AutomationBatch.apply(TestBatches.labeled(request), "hero", sheets, 0));
        assertEquals(409, rejection.status());
    }

    @Test
    void clientReportsBecomeTheActionMessagesAndAnEmptyListPostsNone() {
        ObjectNode request = request();
        ArrayNode reports = request.putArray("reports");
        ObjectNode first = reports.addObject().put("title", "Rally");
        first.putArray("lines").add("spent 1 Hope").add("gained Warded");
        first.putObject("rollSource").put("name", "Rally").put("text", "Inspire the party.").put("source", "Class feature");
        reports.addObject().put("title", "Ward").putArray("lines");
        AutomationBatch.Result result = AutomationBatch.apply(TestBatches.labeled(request), "hero", sheets(), 0);
        assertEquals(2, result.messages().size());
        assertEquals("Rally", result.messages().getFirst().title());
        assertEquals(List.of("spent 1 Hope", "gained Warded"), result.messages().getFirst().lines());
        assertEquals("Inspire the party.", result.messages().getFirst().rollSource().path("text").asText());
        assertNull(result.messages().get(1).rollSource());

        ObjectNode silent = request();
        silent.putArray("reports");
        assertTrue(AutomationBatch.apply(TestBatches.labeled(silent), "hero", sheets(), 0).messages().isEmpty());
    }

    @Test
    void anEffectFromASourceDeclaredWithoutANameIsRejected() {
        ObjectNode request = request();
        ((ObjectNode) request.path("sources").path("f-2")).put("name", "");
        // The sheet row is named "Ward", so the declaration itself is refused before any effect could be named after it.
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(TestBatches.labeled(request), "hero", sheets(), 0)).status());
        Map<String, ObjectNode> sheets = sheets();
        ((ObjectNode) sheets.get("hero").path("features").get(1)).put("name", "");
        // (The caller passes copies, which a rejection discards, so partial replay here is never persisted.)
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(TestBatches.labeled(request), "hero", sheets, 0)).status());
    }

    @Test
    void nestedSourcesAreNamedByTheSheetNotTheClient() {
        java.util.function.BiFunction<String, String, ObjectNode> declaring = (key, name) -> {
            ObjectNode request = request();
            ObjectNode declaration = ((ObjectNode) request.path("sources")).putObject(key).putNull("expected");
            declaration.put("kind", key.contains("/spell:") ? "spell" : key.endsWith("/borrowed") ? "borrowed" : "effectFeature").put("name", name);
            return request;
        };
        java.util.function.Supplier<Map<String, ObjectNode>> withNested = () -> {
            Map<String, ObjectNode> sheets = sheets();
            ObjectNode card = ((ArrayNode) sheets.get("hero").putArray("loadout")).addObject().put("instanceId", "c-1").put("name", "Ward Card");
            card.putArray("spells").addObject().put("name", "Shield");
            ObjectNode borrowed = card.putObject("borrowedCard").putObject("card").put("name", "Borrowed");
            borrowed.putArray("spells").addObject().put("name", "Spark");
            ((ArrayNode) sheets.get("hero").putArray("activeWeapons")).addObject().put("instanceId", "w-1").put("name", "Sword");
            ObjectNode effect = ((ArrayNode) sheets.get("hero").path("effects")).addObject().put("id", "e-9").put("name", "Blessed");
            effect.putArray("features").addObject().put("name", "Blessing");
            return sheets;
        };
        // The catalog indexes "Unstored" of the "Ward Card" (and, like any catalog, nothing of the weapon or the borrowed card).
        AutomationBatch.CatalogSpells catalog = (card, spell) -> card.equals("Ward Card") && spell.equals("Unstored")
                || card.equals("Borrowed") || card.equals("Sword");
        for (String[] ok : new String[][]{{"c-1/spell:Shield", "Shield"}, {"c-1/borrowed", "Borrowed"}, {"c-1/spell:Unstored", "Unstored"},
                {"c-1/borrowed/spell:Spark", "Spark"}, {"effect:e-9/feature:0", "Blessing"}})
            AutomationBatch.apply(TestBatches.labeled(declaring.apply(ok[0], ok[1])), "hero", withNested.get(), 0, null, java.util.Set.of(), catalog);
        for (String[] bad : new String[][]{{"c-1/spell:Shield", "Anything"}, {"c-1/spell:Unstored", "Other"}, {"c-1/spell:Gone/spell:Deeper", "Deeper"},
                // An unstored spell only directly under a domain card the catalog indexes it for.
                {"w-1/spell:Unstored", "Unstored"}, {"c-1/borrowed/spell:Unstored", "Unstored"}, {"c-1/spell:Uncatalogued", "Uncatalogued"},
                {"c-1/borrowed", "Other"}, {"effect:e-9/feature:0", "Fake"}, {"effect:e-9/feature:3", "Blessing"}})
            assertEquals(400, assertThrows(AutomationBatch.Rejection.class,
                    () -> AutomationBatch.apply(TestBatches.labeled(declaring.apply(bad[0], bad[1])), "hero", withNested.get(), 0, null, java.util.Set.of(), catalog)).status(), bad[0] + " " + bad[1]);
    }

    @Test
    void writesReachNestedSourcesDeclaredWithTheirOwnNames() {
        for (String[] nested : new String[][]{{"c-1/spell:Shield", "Shield", "spell"}, {"c-1/borrowed", "Borrowed", "borrowed"},
                {"c-1/borrowed/spell:Spark", "Spark", "spell"}, {"effect:e-9/feature:0", "Blessing", "effectFeature"}}) {
            ObjectNode request = request();
            ((ObjectNode) request.path("sources")).putObject(nested[0]).putNull("expected").put("kind", nested[2]).put("name", nested[1]);
            ArrayNode ops = (ArrayNode) request.path("operations");
            ops.addObject().put("type", "use").put("source", nested[0]).put("counter", "daily").put("used", 1).put("max", 1).put("per", "rest");
            Map<String, ObjectNode> sheets = sheets();
            ObjectNode card = ((ArrayNode) sheets.get("hero").putArray("loadout")).addObject().put("instanceId", "c-1").put("name", "Ward Card");
            card.putArray("spells").addObject().put("name", "Shield");
            ObjectNode borrowed = card.putObject("borrowedCard").putObject("card").put("name", "Borrowed");
            borrowed.putArray("spells").addObject().put("name", "Spark");
            ((ArrayNode) sheets.get("hero").path("effects")).addObject().put("id", "e-9").put("name", "Blessed")
                    .putArray("features").addObject().put("name", "Blessing");
            AutomationBatch.apply(TestBatches.labeled(request), "hero", sheets, 0);
            JsonNode record = sheets.get("hero").path("automationState").path("sources").path(nested[0]);
            assertEquals(nested[1], record.path("source").path("name").asText(), nested[0]);
            assertEquals(1, record.path("counters").path("daily").path("used").asInt(), nested[0]);
        }
    }

    /** F1 with N2: each run of a multi-run batch writes its own source's declared state as the running source. */
    @Test
    void eachRunWritesItsOwnSourceStateAsTheRunningSource() {
        String automation = "{\"rules\":[{\"id\":\"decl\",\"trigger\":{\"type\":\"passive\"},\"steps\":[{\"type\":\"state\","
                + "\"id\":\"primed\",\"valueType\":\"boolean\",\"initial\":false}]},{\"id\":\"%s\",\"label\":\"%s\","
                + "\"trigger\":{\"type\":\"action\"},\"steps\":[{\"type\":\"setState\",\"state\":\"primed\",\"value\":true}]}]}";
        java.util.function.Supplier<Map<String, ObjectNode>> withRules = () -> {
            Map<String, ObjectNode> sheets = sheets();
            ArrayNode features = (ArrayNode) sheets.get("hero").path("features");
            try {
                ((ObjectNode) features.get(0)).set("automation", TestTexts.filled(MAPPER.readTree(String.format(automation, "action-rally", "Rally")), "Rally"));
                ((ObjectNode) features.get(1)).set("automation", TestTexts.filled(MAPPER.readTree(String.format(automation, "w", "Ward")), "Ward"));
            } catch (Exception e) { throw new IllegalStateException(e); }
            return sheets;
        };
        java.util.function.Function<Boolean, ObjectNode> batch = withRuns -> {
            ObjectNode request = request();
            ArrayNode ops = request.putArray("operations");
            ops.addObject().put("type", "setState").put("source", "f-1").put("state", "primed").put("value", true);
            ops.addObject().put("type", "setState").put("source", "f-2").put("state", "primed").put("value", true);
            if (withRuns) {
                ArrayNode runs = request.putArray("runs");
                runs.addObject().put("source", "f-1").put("rule", "action-rally").put("operations", 1);
                runs.addObject().put("source", "f-2").put("rule", "w").put("operations", 1);
            }
            return request;
        };
        Map<String, ObjectNode> sheets = withRules.get();
        AutomationBatch.apply(TestBatches.labeled(batch.apply(true)), "hero", sheets, 0);
        for (String key : List.of("f-1", "f-2"))
            assertTrue(sheets.get("hero").path("automationState").path("sources").path(key).path("state").path("primed").asBoolean(), key);
        // As one run of the workflow source, the second write is another source's state and is refused.
        AutomationBatch.Rejection rejection = assertThrows(AutomationBatch.Rejection.class,
                () -> AutomationBatch.apply(TestBatches.labeled(batch.apply(false)), "hero", withRules.get(), 0));
        assertEquals(400, rejection.status());
        assertTrue(rejection.getMessage().contains("its own source"), rejection.getMessage());
    }

    @Test
    void theRequestIdIsOptionalButValidatedAndTheVersionIsCheckedFirst() {
        assertEquals("request-0001", AutomationBatch.requestId(request().put("requestId", "request-0001"), "hero"));
        assertNull(AutomationBatch.requestId(request(), "hero"));
        for (String bad : List.of("short", "has space in it", "x".repeat(129)))
            assertEquals(400, assertThrows(AutomationBatch.Rejection.class,
                    () -> AutomationBatch.apply(TestBatches.labeled(request().put("requestId", bad)), "hero", sheets(), 0)).status());
        ObjectNode future = request().put("version", 2);
        future.putArray("reports").addObject().put("title", "").putArray("lines");
        assertEquals("Unsupported automation batch version.", assertThrows(AutomationBatch.Rejection.class,
                () -> AutomationBatch.apply(TestBatches.labeled(future), "hero", sheets(), 0)).getMessage());
    }

    @Test
    void malformedReportsRejectTheBatchBeforeAnythingIsApplied() {
        ObjectNode blank = request();
        blank.putArray("reports").addObject().put("title", "  ").putArray("lines");
        ObjectNode tooLong = request();
        ArrayNode lines = tooLong.putArray("reports").addObject().put("title", "Rally").putArray("lines");
        for (int i = 0; i <= AutomationBatch.MAX_MESSAGE_LINES; i++) lines.add("line");
        ObjectNode unknown = request();
        unknown.putArray("reports").addObject().put("title", "Rally").put("extra", true).putArray("lines");
        ObjectNode namelessSource = request();
        ObjectNode report = namelessSource.putArray("reports").addObject().put("title", "Rally");
        report.putArray("lines");
        report.putObject("rollSource").put("name", "").put("text", "").put("source", "");
        ObjectNode tooMany = request();
        ArrayNode many = tooMany.putArray("reports");
        for (int i = 0; i <= AutomationBatch.MAX_MESSAGES; i++) many.addObject().put("title", "R").putArray("lines");
        for (ObjectNode request : List.of(blank, tooLong, unknown, namelessSource, tooMany)) {
            Map<String, ObjectNode> sheets = sheets();
            AutomationBatch.Rejection rejection = assertThrows(AutomationBatch.Rejection.class,
                    () -> AutomationBatch.apply(TestBatches.labeled(request), "hero", sheets, 0));
            assertEquals(400, rejection.status());
            assertEquals(5, sheets.get("hero").path("hope").path("on").asInt());
        }
    }

    /**
     * Task F2: a v2 stance shift from a stance a v1 shift applied. The v1 effect has no key; the browser runtime reads it by
     * its name, and task B seeded the source's stance mode with its ID, so the host removes it by that name too.
     */
    @Test
    void aModeChangeEndsTheActiveV1StanceEffectByItsName() {
        Map<String, ObjectNode> sheets = sheets();
        ObjectNode hero = sheets.get("hero");
        ((ArrayNode) hero.path("effects")).addObject().put("id", "old").put("name", "Reliable").put("kind", "buff")
                .put("until", "scene").put("stance", true).put("source", "Stance Fighter");
        ObjectNode record = MAPPER.createObjectNode();
        record.putObject("source").put("kind", "feature").put("name", "Rally");
        record.putObject("modes").putObject("stance").put("mode", "Reliable").put("effect", "old");
        ObjectNode state = hero.putObject("automationState").put("version", 1);
        state.putObject("sources").set("f-1", record);

        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "hero").put("rule", "action-shift");
        request.putObject("source").put("key", "f-1").put("name", "Rally");
        request.putObject("sources").putObject("f-1").put("kind", "feature").put("name", "Rally").set("expected", record.deepCopy());
        ArrayNode operations = request.putArray("operations");
        operations.addObject().put("type", "removeEffect").put("holder", "hero").put("id", "old").put("key", "Reliable")
                .put("reason", "mode changed");
        ObjectNode apply = operations.addObject().put("type", "applyEffect").put("holder", "hero").put("id", "e-1").put("source", "f-1");
        apply.putObject("effect").put("key", "Aggressive").put("name", "Aggressive").put("kind", "buff").put("duration", "scene")
                .put("stacking", "replaceKey");
        apply.putObject("params");
        operations.addObject().put("type", "setMode").put("source", "f-1").put("group", "stance").put("mode", "Aggressive").put("effect", "e-1");

        AutomationBatch.apply(TestBatches.labeled(request), "hero", sheets, 0);
        assertEquals(1, hero.path("effects").size());
        assertEquals("e-1", hero.path("effects").get(0).path("id").asText());
        assertEquals("Aggressive", hero.path("automationState").path("sources").path("f-1").path("modes").path("stance").path("mode").asText());

        // A v1 effect of the same name still conflicts with a replaceKey effect the runtime did not remove.
        Map<String, ObjectNode> stale = sheets();
        ((ArrayNode) stale.get("hero").path("effects")).addObject().put("id", "v1").put("name", "Aggressive").put("kind", "buff");
        ObjectNode applyOnly = request.deepCopy();
        ((ObjectNode) applyOnly.path("sources").path("f-1")).putNull("expected");
        ArrayNode only = applyOnly.putArray("operations");
        only.add(apply.deepCopy());
        assertEquals(409, assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(TestBatches.labeled(applyOnly), "hero", stale, 0)).status());
    }

    /** G2d: roll data may carry attackOutcome (hope, fear, critical or empty) on a damage roll only, as the browser's checkRollContext requires. */
    @Test
    void rollDataAcceptsAnAttackOutcomeOnlyOnADamageRoll() {
        java.util.function.BiFunction<String, String, ObjectNode> batch = (kind, outcome) -> {
            ObjectNode request = request();
            ArrayNode operations = request.putArray("operations");
            ObjectNode roll = operations.addObject().put("type", "chatRoll").put("label", "Fortune").putObject("roll").putObject("roll");
            roll.put("kind", kind).putArray("tags");
            roll.put("weapon", false).put("magic", false).put("weaponName", "").put("weaponRange", "")
                    .put("ownWeapon", false).put("damageSource", "").put("spellCard", "").put("spellDomain", "")
                    .put("attackOutcome", outcome).put("total", 9).put("hasDuality", false).put("hope", 0).put("fear", 0)
                    .put("critical", false).put("outcome", "").put("successKnown", true).put("success", false).put("difficulty", 9);
            roll.putArray("dice").addObject().put("face", 6).put("sides", 6).put("kept", true).put("source", "Rally").put("pool", "dice");
            request.remove("runs");
            return request;
        };
        AutomationBatch.apply(TestBatches.labeled(batch.apply("damage", "hope")), "hero", sheets(), 0);
        AutomationBatch.apply(TestBatches.labeled(batch.apply("plain", "")), "hero", sheets(), 0);
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(TestBatches.labeled(batch.apply("plain", "hope")), "hero", sheets(), 0)).status());
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(TestBatches.labeled(batch.apply("damage", "maybe")), "hero", sheets(), 0)).status());
    }
}
