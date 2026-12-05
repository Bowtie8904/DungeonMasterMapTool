package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.testkit.Json;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static dmmt.online.BatchRequests.applyEffect;
import static dmmt.online.BatchRequests.change;
import static dmmt.online.BatchRequests.character;
import static dmmt.online.BatchRequests.op;
import static dmmt.online.BatchRequests.plainRoll;
import static dmmt.online.BatchRequests.report;
import static dmmt.online.BatchRequests.request;
import static dmmt.online.BatchRequests.row;
import static dmmt.online.BatchRequests.spendTrack;
import static dmmt.online.BatchRequests.use;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Batches in the shape the browser runtime builds for a card vaulted for good after its roll (Test Vaulting Card), the
 * {@code party} and {@code allActors} targets (a fictional party Hope gift, Test Session Class's Test Rally), {@code anyActor} (Test
 * Any Actor Effect on an NPC token, Test Party Armor Aura replacing another caster's effect) and an {@code exclusiveSource} /
 * host-run {@code endOnSourceSevere} effect (Test Party Ancestry's Test Storm Eye, stacking {@code replaceSourceEverywhere}) apply
 * on the host and leave the sheets as each scenario expects.
 */
class AutomationBatchPartyTargetsTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final JsonNode VAULTING = TestCatalogs.entry("domain-cards", "test-vaulting-card");
    private static final JsonNode RALLY = TestCatalogs.entry("classes", "test-session-class").path("features").path(0);
    private static final JsonNode STORM = TestCatalogs.entry("ancestries", "test-party-ancestry").path("features").path(1);
    private static final JsonNode ANY_ACTOR = TestCatalogs.entry("domain-cards", "test-any-actor-effect-card");
    private static final JsonNode AURA = TestCatalogs.entry("domain-cards", "test-party-armor-aura-card");
    private static final String STORM_KEY = effect(STORM).path("key").asText();
    private static final String ANY_ACTOR_KEY = effect(ANY_ACTOR).path("key").asText();
    private static final String AURA_KEY = effect(AURA).path("key").asText();

    /** One batch: the sheets before it (by actor ID), the request and what the named sheets hold after it. */
    private record Scenario(String name, Map<String, ObjectNode> start, ObjectNode request, ObjectNode expected) {
    }

    /** The first effect an {@code applyEffect} step of the source's automation (searched in nested steps) applies. */
    private static JsonNode effect(JsonNode source) {
        for (JsonNode rule : source.path("automation").path("rules")) {
            JsonNode found = effectIn(rule.path("steps"));
            if (found != null) return found;
        }
        throw new AssertionError(source.path("name").asText());
    }

    private static JsonNode effectIn(JsonNode steps) {
        for (JsonNode step : steps) {
            if ("applyEffect".equals(step.path("type").asText())) return step.path("effect");
            for (String nested : List.of("then", "else", "steps")) {
                JsonNode found = effectIn(step.path(nested));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static Map<String, ObjectNode> party(ObjectNode actor, String... others) {
        Map<String, ObjectNode> start = new LinkedHashMap<>();
        start.put("pc-1", actor);
        for (String other : others) start.put(other, character(other, 3, 0, 0, 2));
        return start;
    }

    private static List<Scenario> scenarios() {
        List<Scenario> out = new ArrayList<>();
        out.add(vaulting());

        // The party Hope gift: one Hope each, the full ally gains none.
        ObjectNode luck = request("pc-1", "feat-1", "Test Party Luck", "feature", "action-use");
        use(luck, "feat-1", "source", 1, 1, "session");
        change(luck, "pc-2", "hope", "gain", 1, 1, 2);
        change(luck, "pc-3", "hope", "gain", 1, 0, 6);
        change(luck, "pc-1", "hope", "gain", 1, 1, 2);
        ObjectNode luckActor = character("Caster", 3, 0, 0, 2);
        luckActor.withArray("features").addObject().put("name", "Test Party Luck").put("instanceId", "feat-1");
        Map<String, ObjectNode> luckStart = party(luckActor, "pc-2", "pc-3");
        luckStart.get("pc-3").withObject("/hope").put("on", 6);
        out.add(new Scenario("a party gift gives the connected party one Hope", luckStart, luck,
                Json.obj("{'pc-1':{'hope':3},'pc-2':{'hope':3},'pc-3':{'hope':6}}")));

        // The rally: a d8 die effect for every character.
        ObjectNode rallyActor = character("Caster", 5, 0, 0, 2);
        rallyActor.withArray("features").add(row(RALLY, "feat-1"));
        ObjectNode rally = request("pc-1", "feat-1", RALLY.path("name").asText(), "feature", "action-use");
        use(rally, "feat-1", "source", 1, 1, "session");
        ObjectNode die = effect(RALLY).deepCopy();
        die.remove("bindings");
        for (String holder : List.of("pc-2", "pc-1"))
            ((ObjectNode) applyEffect(rally, holder, "effect-" + holder, "feat-1", die).path("params")).put("dieCount", 1).put("dieSides", 8).put("dieBonus", 0);
        String dieKey = die.path("key").asText();
        out.add(new Scenario("a rally gives every character a d8 die", party(rallyActor, "pc-2"), rally,
                Json.obj("{'pc-1':{'effects':['" + dieKey + "']},'pc-2':{'effects':['" + dieKey + "']}}")));

        out.add(storm());
        out.add(anyActor());
        out.add(aura());
        return out;
    }

    /** Test Vaulting Card rolls a 3 after its cast: it is vaulted for good. */
    private static Scenario vaulting() {
        ObjectNode actor = character("Caster", 10, 0, 0, 2);
        actor.withArray("loadout").add(row(VAULTING, "card-1"));
        String name = VAULTING.path("name").asText();
        ObjectNode request = request("pc-1", "card-1", name, "card", "trigger-resurrect");
        plainRoll(request, name, 6, 3);
        report(request, "card-1", "Test text 3");
        op(request, "moveCard").put("source", "card-1").put("operation", "vault").put("card", name).put("at", 0).put("own", true)
                .put("permanent", true).put("locked", true);
        ObjectNode expected = Json.obj();
        expected.putObject("pc-1").putArray("vault").add(name);
        return new Scenario("the vaulting card vaults itself on a 3", party(actor), request, expected);
    }

    /** Test Storm Eye on an ally: the caster's earlier copy leaves the other ally. */
    private static Scenario storm() {
        ObjectNode actor = character("Caster", 3, 0, 0, 4);
        actor.withArray("features").add(row(STORM, "feat-1"));
        Map<String, ObjectNode> start = party(actor, "pc-2", "pc-3");
        start.get("pc-3").withArray("effects").addObject().put("id", "old-eye").put("name", STORM_KEY).put("key", STORM_KEY).put("kind", "buff")
                .put("until", "manual").put("sourceKey", "feat-1").put("sourceActorId", "pc-1");
        ObjectNode request = request("pc-1", "feat-1", STORM.path("name").asText(), "feature", "action-use");
        spendTrack(request, "pc-1", "hope", 2, 4);
        applyEffect(request, "pc-2", "effect-0", "feat-1", effect(STORM));
        return new Scenario("the storm eye on an ally leaves the other ally", start, request,
                Json.obj("{'pc-1':{'hope':2},'pc-2':{'effects':['" + STORM_KEY + "']},'pc-3':{'effects':[]}}"));
    }

    /** Test Any Actor Effect on an NPC token, which has no sheet. */
    private static Scenario anyActor() {
        ObjectNode actor = character("Caster", 3, 0, 0, 2);
        actor.withArray("loadout").add(row(ANY_ACTOR, "card-1"));
        ObjectNode request = request("pc-1", "card-1", ANY_ACTOR.path("name").asText(), "card", "action-use");
        spendTrack(request, "pc-1", "hope", 1, 2);
        applyEffect(request, "npc-1", "effect-0", "card-1", effect(ANY_ACTOR));
        return new Scenario("an effect on an NPC token", party(actor), request,
                Json.obj("{'pc-1':{'hope':1},'npc-1':{'effects':['" + ANY_ACTOR_KEY + "']}}"));
    }

    /** Test Party Armor Aura on an ally holding another caster's: the batch removes that one and applies its own. */
    private static Scenario aura() {
        ObjectNode actor = character("Caster", 3, 0, 0, 2);
        actor.withArray("loadout").add(row(AURA, "card-1"));
        Map<String, ObjectNode> start = party(actor, "pc-2");
        start.get("pc-2").withArray("effects").addObject().put("id", "their-aura").put("name", AURA_KEY).put("key", AURA_KEY).put("kind", "buff")
                .put("until", "manual").put("sourceKey", "card-9").put("sourceActorId", "pc-3");
        ObjectNode request = request("pc-1", "card-1", AURA.path("name").asText(), "card", "action-use");
        spendTrack(request, "pc-1", "stress", 1, 0);
        op(request, "removeEffect").put("holder", "pc-2").put("id", "their-aura").put("key", AURA_KEY).put("reason", "removed");
        applyEffect(request, "pc-2", "effect-0", "card-1", effect(AURA));
        return new Scenario("the aura replaces another caster's on the ally", start, request,
                Json.obj("{'pc-1':{'stress':1},'pc-2':{'effects':['" + AURA_KEY + "']}}"));
    }

    private static Scenario scenario(String name) {
        for (Scenario scenario : scenarios()) if (name.equals(scenario.name())) return scenario;
        throw new AssertionError("No scenario " + name);
    }

    /** The start sheets; an actor the batch names without a saved sheet (an NPC token) starts empty, as the server loads it. */
    private static Map<String, ObjectNode> sheets(Scenario scenario) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        scenario.start().forEach((id, sheet) -> out.put(id, sheet.deepCopy()));
        for (JsonNode op : scenario.request().path("operations"))
            if (op.has("holder") && !out.containsKey(op.path("holder").asText())) out.put(op.path("holder").asText(), MAPPER.createObjectNode());
        return out;
    }

    private static List<String> effectKeys(JsonNode sheet) {
        List<String> keys = new ArrayList<>();
        for (JsonNode effect : sheet.path("effects")) keys.add(effect.path("key").asText(effect.path("name").asText()));
        return keys;
    }

    @Test
    void batchesLeaveTheSheetsAsExpected() throws Exception {
        List<Scenario> scenarios = scenarios();
        assertEquals(6, scenarios.size());
        for (Scenario scenario : scenarios) {
            String name = scenario.name();
            Map<String, ObjectNode> sheets = sheets(scenario);
            AutomationBatch.Result result = AutomationBatch.apply(scenario.request(), "pc-1", sheets, 0);
            scenario.expected().properties().forEach(entry -> {
                ObjectNode sheet = sheets.get(entry.getKey());
                JsonNode expected = entry.getValue();
                if (expected.has("hope"))
                    assertEquals(expected.path("hope").asInt(), sheet.path("hope").path("on").asInt(), name + ": " + entry.getKey() + " Hope");
                if (expected.has("stress"))
                    assertEquals(expected.path("stress").asInt(), sheet.path("stress").path("on").asInt(), name + ": " + entry.getKey() + " Stress");
                if (expected.has("effects")) {
                    List<String> keys = new ArrayList<>();
                    expected.path("effects").forEach(key -> keys.add(key.asText()));
                    assertEquals(keys, effectKeys(sheet), name + ": " + entry.getKey() + " effects");
                }
                if (expected.has("vault")) {
                    assertEquals(expected.path("vault").size(), sheet.path("vault").size(), name + ": vault");
                    for (int i = 0; i < expected.path("vault").size(); i++) {
                        assertEquals(expected.path("vault").path(i).asText(), sheet.path("vault").path(i).path("name").asText(), name);
                        // The card is vaulted permanently: the card is marked.
                        assertTrue(sheet.path("vault").path(i).path("permanentlyVaulted").asBoolean(), name + ": permanent");
                    }
                    assertEquals(0, sheet.path("loadout").size(), name + ": loadout");
                }
                JsonNode before = scenario.start().get(entry.getKey());
                if (!entry.getKey().equals("pc-1") && !sheet.equals(before))
                    assertTrue(result.changedActors().contains(entry.getKey()), name + ": " + entry.getKey() + " is saved with the batch");
            });
        }
    }

    /** A locked permanent vault marks only the card (vaultLocked); the host keeps it vaulted against a stale save. */
    @Test
    void aPermanentlyVaultedCardStaysVaultedAgainstAStaleSave() throws Exception {
        Scenario scenario = vaulting();
        Map<String, ObjectNode> sheets = sheets(scenario);
        AutomationBatch.apply(scenario.request(), "pc-1", sheets, 0);
        ObjectNode saved = sheets.get("pc-1");
        assertFalse(saved.has("resurrectionVaulted"));
        ObjectNode attempted = saved.deepCopy();
        attempted.withArray("loadout").add(attempted.withArray("vault").remove(0));
        SplendorActions.preserveSave(attempted, saved);
        assertEquals(0, attempted.path("loadout").size());
        assertEquals(VAULTING.path("name").asText(), attempted.path("vault").path(0).path("name").asText());
        assertTrue(attempted.path("vault").path(0).path("permanentlyVaulted").asBoolean());
        assertTrue(attempted.path("vault").path(0).path("vaultLocked").asBoolean());
        // A save that keeps it vaulted is left as it is.
        ObjectNode unchanged = saved.deepCopy();
        SplendorActions.preserveSave(unchanged, saved);
        assertEquals(saved.path("vault"), unchanged.path("vault"));
        // A permanently vaulted card without the lock (a permanent grant's) is not forced back: only the lock keeps a card vaulted here.
        ObjectNode granted = saved.deepCopy();
        ((ObjectNode) granted.withArray("vault").get(0)).remove("vaultLocked");
        ObjectNode edited = granted.deepCopy();
        edited.withArray("vault").removeAll();
        SplendorActions.preserveSave(edited, granted);
        assertEquals(0, edited.path("vault").size());
    }

    /** The caster's earlier effects are swept once before the batch applies to every target: one batch can give the caster's effect to two characters. */
    @Test
    void oneBatchAppliesAnExclusiveEffectToTwoCharacters() throws Exception {
        Scenario scenario = storm();
        Map<String, ObjectNode> sheets = sheets(scenario);
        ObjectNode request = scenario.request().deepCopy();
        ArrayNode operations = request.withArray("operations");
        for (int i = 0; i < operations.size(); i++)
            if ("applyEffect".equals(operations.get(i).path("type").asText())) {
                ObjectNode second = operations.get(i).deepCopy();
                second.put("holder", "pc-3").put("id", "second-eye");
                operations.insert(i + 1, second);
                break;
            }
        request.remove("reports");
        AutomationBatch.apply(request, "pc-1", sheets, 0);
        assertEquals(List.of(STORM_KEY), effectKeys(sheets.get("pc-2")));
        List<String> ids = new ArrayList<>();
        for (JsonNode effect : sheets.get("pc-3").path("effects")) ids.add(effect.path("id").asText());
        // The other ally's earlier copy of the caster went; both copies of this batch stay.
        assertEquals(List.of("second-eye"), ids);
    }

    /**
     * An effect ending on the caster's Severe damage (endOnSourceSevere on a host-run target action, replaceSourceEverywhere): the
     * caster's earlier effect leaves every character, staged by the run or not; another caster's and another source's stay.
     */
    @Test
    void theHostRemovesTheCastersEffectFromEveryOtherCharacter() throws Exception {
        Scenario scenario = storm();
        Map<String, ObjectNode> sheets = sheets(scenario);
        String source = scenario.request().path("source").path("key").asText();
        ObjectNode other = sheets.get("pc-3");
        other.withArray("effects").addObject().put("id", "another-caster").put("key", STORM_KEY).put("name", STORM_KEY)
                .put("until", "manual").put("sourceKey", source).put("sourceActorId", "pc-9");
        other.withArray("effects").addObject().put("id", "another-source").put("key", STORM_KEY).put("name", STORM_KEY)
                .put("until", "manual").put("sourceKey", "feat-9").put("sourceActorId", "pc-1");
        ObjectNode actor = sheets.get("pc-1");
        actor.withArray("effects").addObject().put("id", "own-old").put("key", STORM_KEY).put("name", STORM_KEY)
                .put("until", "manual").put("sourceKey", source).put("sourceActorId", "pc-1");
        AutomationBatch.Result result = AutomationBatch.apply(scenario.request(), "pc-1", sheets, 0);
        List<String> kept = new ArrayList<>();
        for (JsonNode effect : sheets.get("pc-3").path("effects")) kept.add(effect.path("id").asText());
        assertEquals(List.of("another-caster", "another-source"), kept);
        assertEquals(0, sheets.get("pc-1").path("effects").size());
        assertTrue(result.changedActors().contains("pc-3"));
        JsonNode applied = sheets.get("pc-2").path("effects").path(0);
        assertEquals("pc-1", applied.path("sourceActorId").asText());
        assertEquals("replaceSourceEverywhere", applied.path("stacking").asText());
    }

    /** A unique effect: another caster's effect goes only because the batch replaces it on the same character. */
    @Test
    void anotherCastersEffectIsRemovedOnlyWhenTheBatchReplacesIt() throws Exception {
        Scenario scenario = aura();
        Map<String, ObjectNode> sheets = sheets(scenario);
        AutomationBatch.apply(scenario.request(), "pc-1", sheets, 0);
        assertEquals("pc-1", sheets.get("pc-2").path("effects").path(0).path("sourceActorId").asText());
        // Without the replacing effect the removal of another caster's effect from another character is refused, as before.
        ObjectNode removal = scenario.request().deepCopy();
        ArrayNode operations = removal.withArray("operations");
        for (int i = operations.size() - 1; i >= 0; i--)
            if (!"removeEffect".equals(operations.get(i).path("type").asText())) operations.remove(i);
        removal.remove("reports");
        AutomationBatch.Rejection rejection = assertThrows(AutomationBatch.Rejection.class,
                () -> AutomationBatch.apply(removal, "pc-1", sheets(scenario), 0));
        assertEquals(403, rejection.status());
    }

    /** An effect on an NPC token: the token's sheet starts with the effect on an empty sheet. */
    @Test
    void anEffectStartsTheSheetOfAnActorWithoutOne() throws Exception {
        Scenario scenario = scenario("an effect on an NPC token");
        Map<String, ObjectNode> sheets = sheets(scenario);
        AutomationBatch.Result result = AutomationBatch.apply(scenario.request(), "pc-1", sheets, 0);
        assertEquals(List.of(ANY_ACTOR_KEY), effectKeys(sheets.get("npc-1")));
        assertEquals("scene", sheets.get("npc-1").path("effects").path(0).path("until").asText());
        assertTrue(result.changedActors().contains("npc-1"));
        // Such a sheet holds no character data: it gets no host-linked copy (not a party, allActors or help candidate).
        assertFalse(LinkedActors.hasCharacter(sheets.get("npc-1")));
        assertTrue(LinkedActors.hasCharacter(sheets.get("pc-1")));
        // Cast again on the token, whose effects the sheet cannot see: the caster's earlier effect is replaced.
        ObjectNode again = scenario.request().deepCopy();
        for (JsonNode op : again.withArray("operations")) {
            if ("applyEffect".equals(op.path("type").asText())) ((ObjectNode) op).put("id", "effect-again");
            if ("spend".equals(op.path("type").asText())) ((ObjectNode) op).put("before", 1).put("after", 0);
        }
        AutomationBatch.apply(again, "pc-1", sheets, 0);
        assertEquals(List.of(ANY_ACTOR_KEY), effectKeys(sheets.get("npc-1")));
        assertEquals("effect-again", sheets.get("npc-1").path("effects").path(0).path("id").asText());
    }
}
