package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.protocol.ServerMessage;
import dmmt.testkit.Json;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static dmmt.online.BatchRequests.applyEffect;
import static dmmt.online.BatchRequests.change;
import static dmmt.online.BatchRequests.character;
import static dmmt.online.BatchRequests.plainRoll;
import static dmmt.online.BatchRequests.report;
import static dmmt.online.BatchRequests.request;
import static dmmt.online.BatchRequests.row;
import static dmmt.online.BatchRequests.spendPool;
import static dmmt.online.BatchRequests.spendTrack;
import static dmmt.online.BatchRequests.use;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Host-linked actor data. Batches in the shape the browser runtime builds for target actions (healing an ally, clearing an ally's
 * Stress, an effect on the patient), giving Hope to one ally or spreading it among several, rolled healing, shared uses and the
 * summoning circles' pools apply on the host to the acting character's and the other characters' live sheets in one batch and
 * leave them as each scenario expects. The sources are fictional rows (this replay does not read their rules), and the summoning
 * circles are Test Summoning Class's, spent by Test Circle Commands, which binds them for writing. A change staged from a stale
 * host-linked copy is refused (409).
 */
class AutomationBatchLinkedActorsTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String RECOVERY_LOCK = "Test Recovery Lock";
    private static final JsonNode COMMANDS = TestCatalogs.entry("domain-cards", "test-circle-commands-card");

    /** The first step of {@code type} in the rule {@code rule} of Test Circle Commands. */
    private static JsonNode step(String rule, String type) {
        for (JsonNode candidate : COMMANDS.path("automation").path("rules"))
            if (rule.equals(candidate.path("id").asText()))
                for (JsonNode step : candidate.path("steps")) if (type.equals(step.path("type").asText())) return step;
        throw new AssertionError(rule + " " + type);
    }

    /** One batch: the sheets before it (by actor ID), the request and each sheet's tracks, effects and pools after it. */
    private record Scenario(String name, Map<String, ObjectNode> start, ObjectNode request, ObjectNode expected) {
    }

    private static final class Builder {
        private final String name;
        private final Map<String, ObjectNode> start = new LinkedHashMap<>();
        private final ObjectNode expected = Json.obj();
        private ObjectNode request;

        Builder(String name, int hp, int stress, int hope) {
            this.name = name;
            start.put("pc-1", character("Caster", 3, hp, stress, hope));
            start.put("pc-2", character("Ally", 3, 3, 3, 2));
        }

        Builder other() {
            start.put("pc-3", character("Other", 3, 3, 3, 2));
            return this;
        }

        Builder actor(Consumer<ObjectNode> edit) {
            edit.accept(start.get("pc-1"));
            return this;
        }

        /** A fictional source row of the acting character (a feature or, for {@code card}, a loadout card) and the request running it. */
        Builder source(String kind, String key, String sourceName, String rule) {
            String list = "card".equals(kind) ? "loadout" : "features";
            start.get("pc-1").withArray(list).addObject().put("name", sourceName).put("instanceId", key);
            request = request("pc-1", key, sourceName, kind, rule);
            return this;
        }

        /** Test Circle Commands in the acting character's loadout and the request running its {@code rule}. */
        Builder commands(String rule) {
            start.get("pc-1").withArray("loadout").add(row(COMMANDS, "card-1"));
            request = request("pc-1", "card-1", COMMANDS.path("name").asText(), "card", rule);
            return this;
        }

        Builder ops(Consumer<ObjectNode> add) {
            add.accept(request);
            return this;
        }

        Builder expect(String actor, int hp, int stress, int hope, String... effects) {
            ObjectNode sheet = expected.putObject(actor).put("hp", hp).put("stress", stress).put("hope", hope);
            for (String effect : effects) sheet.withArray("effects").add(effect);
            sheet.withArray("effects");
            return this;
        }

        Builder expectPool(String pool, int value) {
            expected.withObject("/pc-1").withObject("/resources").put(pool, value);
            return this;
        }

        Scenario build() {
            // Tracks a scenario does not name stay as they were.
            for (String actor : start.keySet()) if (!expected.path(actor).has("hp")) {
                JsonNode sheet = start.get(actor);
                expected.withObject("/" + actor).put("hp", sheet.path("hp").path("on").asInt()).put("stress", sheet.path("stress").path("on").asInt())
                        .put("hope", sheet.path("hope").path("on").asInt()).withArray("effects");
            }
            return new Scenario(name, start, request, expected);
        }
    }

    /** The acting character as a level-3 summoner: Test Summoning Class's circles (a pool each) and the bound path's entity. */
    private static void summoner(ObjectNode actor, String pool, int value) {
        JsonNode features = TestCatalogs.entry("classes", "test-summoning-class").path("features");
        JsonNode bound = TestCatalogs.entry("classes", "test-summoning-class-bound-path-foundation").path("features").path(0);
        actor.withArray("features").add(row(features.path(0), "feat-1")).add(row(features.path(1), "feat-2")).add(row(bound, "feat-3"));
        actor.putObject("resources").put(pool, value);
        actor.putObject("proficiency").put("slots", 6).put("total", 6).put("on", 2);
    }

    private static JsonNode effect(String name, String kind, String duration) {
        return Json.obj().put("key", name).put("name", name).put("kind", kind).put("duration", duration).put("stacking", "replaceKey")
                .put("text", name + ".");
    }

    private static List<Scenario> scenarios() {
        List<Scenario> out = new ArrayList<>();
        out.add(new Builder("a target action heals an ally", 0, 0, 4).source("feature", "feat-1", "Test Ally Heal", "action-use").ops(r -> {
            spendTrack(r, "pc-1", "stress", 1, 0);
            use(r, "feat-1", "source", 1, 1, "rest");
            change(r, "pc-2", "hp", "clear", 1, 1, 3);
        }).expect("pc-1", 0, 1, 4).expect("pc-2", 2, 3, 2).build());
        out.add(new Builder("a Hope gift gives two Hope", 0, 0, 4).source("feature", "feat-1", "Test Hope Gift", "action-use").ops(r -> {
            use(r, "feat-1", "source", 1, 1, "longRest");
            spendTrack(r, "pc-1", "hope", 2, 4);
            change(r, "pc-2", "hope", "gain", 2, 2, 2);
        }).expect("pc-1", 0, 0, 2).expect("pc-2", 3, 3, 4).build());
        out.add(new Builder("spread Hope gives one Hope to each of two allies", 0, 2, 4).other()
                .source("feature", "feat-1", "Test Hope Spread", "action-use").ops(r -> {
                    spendTrack(r, "pc-1", "hope", 3, 4);
                    change(r, "pc-2", "hope", "gain", 1, 1, 2);
                    change(r, "pc-3", "hope", "gain", 1, 1, 2);
                    change(r, "pc-1", "stress", "clear", 1, 1, 2);
                    report(r, "feat-1", "Test: spread 2 Hope.");
                }).expect("pc-1", 0, 1, 1).expect("pc-2", 3, 3, 3).expect("pc-3", 3, 3, 3).build());
        out.add(new Builder("a healing spell heals and marks the patient", 0, 0, 4).source("card", "card-1", "Test Recovery Lock Card", "trigger-hp")
                .ops(r -> {
                    spendTrack(r, "pc-1", "stress", 1, 0);
                    applyEffect(r, "pc-2", "effect-0", "card-1", effect(RECOVERY_LOCK, "debuff", "longRest"));
                    change(r, "pc-2", "hp", "clear", 2, 2, 3);
                }).expect("pc-1", 0, 1, 4).expect("pc-2", 1, 3, 2, RECOVERY_LOCK).build());
        out.add(new Builder("a shared use clears two of the caster's own HP", 3, 4, 4).source("feature", "feat-1", "Test Shared Touch", "action-hp")
                .ops(r -> {
                    use(r, "feat-1", "source", 1, 1, "longRest");
                    change(r, "pc-1", "hp", "clear", 2, 2, 3);
                }).expect("pc-1", 1, 4, 4).build());
        out.add(new Builder("a spell clears one Stress of an ally", 0, 0, 4).source("card", "card-1", "Test Stress Mend Card", "action-stress")
                .ops(r -> {
                    spendTrack(r, "pc-1", "hope", 2, 4);
                    change(r, "pc-2", "stress", "clear", 1, 1, 3);
                }).expect("pc-1", 0, 0, 2).expect("pc-2", 3, 2, 2).build());
        out.add(new Builder("rolled healing clears 1d4 HP of an ally", 0, 0, 4).source("feature", "feat-1", "Test Rolled Heal", "action-use")
                .ops(r -> {
                    spendTrack(r, "pc-1", "hope", 3, 4);
                    plainRoll(r, "Test Rolled Heal", 4, 2);
                    change(r, "pc-2", "hp", "clear", 2, 2, 3);
                }).expect("pc-1", 0, 0, 1).expect("pc-2", 1, 3, 2).build());
        out.add(new Builder("a once-per-rest action clears the caster's Stress", 3, 4, 4).source("card", "card-1", "Test Second Breath Card", "action-use")
                .ops(r -> {
                    use(r, "card-1", "source", 1, 1, "rest");
                    change(r, "pc-1", "stress", "clear", 3, 3, 4);
                }).expect("pc-1", 3, 1, 4).build());
        out.add(new Builder("its trigger after an attack with Hope clears an ally's Stress", 0, 0, 4)
                .source("card", "card-1", "Test Second Breath Card", "trigger-use").ops(r -> {
                    use(r, "card-1", "source", 1, 1, "rest");
                    change(r, "pc-2", "stress", "clear", 3, 3, 3);
                }).expect("pc-2", 3, 0, 2).build());
        out.add(new Builder("a beam heals two allies for a Stress each", 0, 0, 4).other().source("card", "card-1", "Test Beam Card", "trigger-heal")
                .ops(r -> {
                    change(r, "pc-2", "hp", "clear", 1, 1, 3);
                    spendTrack(r, "pc-1", "stress", 1, 0);
                    change(r, "pc-3", "hp", "clear", 1, 1, 3);
                    spendTrack(r, "pc-1", "stress", 1, 1);
                }).expect("pc-1", 0, 2, 4).expect("pc-2", 2, 3, 2).expect("pc-3", 2, 3, 2).build());
        out.add(new Builder("a hit spends one entity of the second circle", 0, 0, 4).actor(a -> summoner(a, "test-circle-2", 2))
                .commands("trigger-hit").ops(r -> {
                    spendPool(r, "pc-1", "test-circle-2", 1, 2);
                    report(r, "card-1", step("trigger-hit", "report").path("text").asText());
                }).expectPool("test-circle-2", 1).build());
        JsonNode strike = step("trigger-strike", "applyEffect").path("effect");
        out.add(new Builder("a strike spends one entity for its 1d10", 0, 0, 4).actor(a -> summoner(a, "test-circle-2", 1))
                .commands("trigger-strike").ops(r -> {
                    spendPool(r, "pc-1", "test-circle-2", 1, 1);
                    applyEffect(r, "pc-1", "effect-0", "card-1", strike);
                }).expect("pc-1", 0, 0, 4, strike.path("key").asText()).expectPool("test-circle-2", 0).build());
        out.add(new Builder("a flight spends an entity of the third circle", 0, 0, 4).actor(a -> summoner(a, "test-circle-3", 1))
                .commands("action-fly").ops(r -> {
                    spendPool(r, "pc-1", "test-circle-3", 1, 1);
                    report(r, "card-1", step("action-fly", "report").path("text").asText());
                }).expectPool("test-circle-3", 0).build());
        return out;
    }

    private static Map<String, ObjectNode> sheets(Scenario scenario) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        scenario.start().forEach((id, sheet) -> out.put(id, sheet.deepCopy()));
        return out;
    }

    private static List<String> effectKeys(JsonNode sheet) {
        List<String> keys = new ArrayList<>();
        for (JsonNode effect : sheet.path("effects")) keys.add(effect.path("key").asText(effect.path("name").asText()));
        return keys;
    }

    @Test
    void batchesChangeTheOtherCharactersLiveSheetsAsExpected() throws Exception {
        List<Scenario> scenarios = scenarios();
        assertEquals(13, scenarios.size());
        for (Scenario scenario : scenarios) {
            String name = scenario.name();
            Map<String, ObjectNode> sheets = sheets(scenario);
            AutomationBatch.Result result = AutomationBatch.apply(scenario.request(), "pc-1", sheets, 0);
            scenario.expected().properties().forEach(entry -> {
                ObjectNode sheet = sheets.get(entry.getKey());
                JsonNode expected = entry.getValue();
                assertEquals(expected.path("hp").asInt(), sheet.path("hp").path("on").asInt(), name + ": " + entry.getKey() + " HP");
                assertEquals(expected.path("stress").asInt(), sheet.path("stress").path("on").asInt(), name + ": " + entry.getKey() + " Stress");
                assertEquals(expected.path("hope").asInt(), sheet.path("hope").path("on").asInt(), name + ": " + entry.getKey() + " Hope");
                List<String> keys = new ArrayList<>();
                expected.path("effects").forEach(key -> keys.add(key.asText()));
                assertEquals(keys, effectKeys(sheet), name + ": " + entry.getKey() + " effects");
                // The summoning circles (shared pools of the test class entry).
                expected.path("resources").properties().forEach(pool -> assertEquals(pool.getValue().asInt(),
                        sheet.path("resources").path(pool.getKey()).asInt(), name + ": " + pool.getKey()));
                if (!entry.getKey().equals("pc-1") && !sheet.equals(scenario.start().get(entry.getKey())))
                    assertTrue(result.changedActors().contains(entry.getKey()), name + ": " + entry.getKey() + " is saved with the batch");
            });
        }
    }

    @Test
    void aHealingSpellMarksThePatientWithAnEffectOfTheCaster() throws Exception {
        Scenario scenario = scenarios().get(3);
        Map<String, ObjectNode> sheets = sheets(scenario);
        AutomationBatch.apply(scenario.request(), "pc-1", sheets, 0);
        JsonNode lock = sheets.get("pc-2").path("effects").path(0);
        assertEquals(RECOVERY_LOCK, lock.path("key").asText());
        assertEquals("pc-1", lock.path("sourceActorId").asText());
        assertEquals("longRest", lock.path("until").asText());
        assertEquals(scenario.request().path("source").path("name").asText(), lock.path("source").asText());
    }

    @Test
    void aChangeStagedFromAStaleCopyIsRefused() throws Exception {
        List<Scenario> scenarios = scenarios();
        // The ally was healed (the heal) or gained Hope (the Hope gift) after its copy was sent.
        for (int index : new int[] {0, 1}) {
            Scenario scenario = scenarios.get(index);
            Map<String, ObjectNode> sheets = sheets(scenario);
            ObjectNode ally = sheets.get("pc-2");
            if (index == 0) ally.withObject("/hp").put("on", 0);
            else ally.withObject("/hope").put("on", 5);
            // The server saves nothing of a rejected batch (its sheets are the store's copies of this request).
            AutomationBatch.Rejection rejection = assertThrows(AutomationBatch.Rejection.class,
                    () -> AutomationBatch.apply(scenario.request(), "pc-1", sheets, 0));
            assertEquals(409, rejection.status());
        }
    }

    /** Two actions sharing one use per long rest: a second use is refused. */
    @Test
    void aSharedUseIsSpentOnceAndASecondUseIsRefused() throws Exception {
        Scenario scenario = scenarios().get(4);
        assertEquals("a shared use clears two of the caster's own HP", scenario.name());
        Map<String, ObjectNode> sheets = sheets(scenario);
        AutomationBatch.apply(scenario.request(), "pc-1", sheets, 0);
        String key = scenario.request().path("source").path("key").asText();
        assertEquals(1, sheets.get("pc-1").path("automationState").path("sources").path(key).path("counters").path("source").path("used").asInt());
        AutomationBatch.Rejection rejection = assertThrows(AutomationBatch.Rejection.class,
                () -> AutomationBatch.apply(scenario.request(), "pc-1", sheets, 0));
        assertEquals(409, rejection.status());
    }

    @Test
    void anotherCharacterMissingFromTheBatchIsRefused() throws Exception {
        Scenario scenario = scenarios().get(1);
        Map<String, ObjectNode> sheets = sheets(scenario);
        sheets.remove("pc-2");
        AutomationBatch.Rejection rejection = assertThrows(AutomationBatch.Rejection.class,
                () -> AutomationBatch.apply(scenario.request(), "pc-1", sheets, 0));
        assertEquals(403, rejection.status());
    }

    @Test
    void theLinkedCopyCarriesIdentityTracksHpFloorAndEffectsButNoDmManagedEffect() throws Exception {
        ObjectNode sheet = (ObjectNode) MAPPER.readTree("""
                {"level": 4, "hp": {"on": 3, "slots": 6}, "stress": {"on": 1, "slots": 6}, "hope": {"on": 2, "slots": 6},
                 "armorTrack": {"on": 0, "slots": 3}, "permanentHp": 1,
                 "effects": [{"id": "e1", "name": "Shield", "lockedHp": 1, "sourceKey": "card-1", "sourceActorId": "pc-1"},
                             {"id": "e2", "key": "curse", "name": "Secret Curse", "dmManaged": true, "group": "g", "lockedHp": 1},
                             {"id": "e3", "key": "forever", "name": "Forever", "until": "permanent"}]}""");
        ObjectNode copy = LinkedActors.snapshot("pc-2", "Ally", sheet);
        assertEquals(MAPPER.readTree("""
                {"id": "pc-2", "name": "Ally", "level": 4, "hp": {"on": 3, "slots": 6}, "stress": {"on": 1, "slots": 6},
                 "hope": {"on": 2, "slots": 6}, "armorTrack": {"on": 0, "slots": 3}, "permanentHp": 1,
                 "effects": [{"id": "e1", "key": "Shield", "source": "card-1", "sourceActorId": "pc-1"},
                             {"id": "e3", "key": "forever", "protected": true}], "lockedHp": 2}"""), copy);
        JsonNode message = SessionService.messageTree(new ServerMessage.LinkedActors(false, List.of(copy), List.of("pc-9")));
        assertEquals("linkedActors", message.path("type").asText());
        assertEquals("pc-9", message.path("removed").path(0).asText());
    }
}
