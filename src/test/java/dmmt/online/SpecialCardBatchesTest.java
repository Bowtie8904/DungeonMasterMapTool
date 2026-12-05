package dmmt.online;

import dmmt.testkit.Sheets;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SourceAutomation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The host side of the special card actions. Countdown and Fear-theft cards (modelled on Mass Disguise and Night Terror) run as
 * batches (a Stress spend and a {@code startCountdown} operation; a {@code changeFear} and a {@code hostRoll}), read through the
 * source accessor from the test catalog. Vitality's permanent slot grants are the recorded {@code grant} operation on a {@code permanent} effect,
 * whose record says which slots and totals edit-mode removal takes back.
 */
class SpecialCardBatchesTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    @TempDir Path directory;

    private static ObjectNode sheet(String card) {
        return Sheets.blank().card("c1", card).track("hp", 0, 6, 6).track("stress", 0, 6, 12).emptyList("effects").build();
    }

    private static Map<String, ObjectNode> sheets(ObjectNode sheet) {
        Map<String, ObjectNode> sheets = new LinkedHashMap<>();
        sheets.put("hero", sheet);
        return sheets;
    }

    private static ObjectNode request(String card) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "hero").put("rule", "action-use").put("label", card);
        request.putObject("source").put("key", "c1").put("name", card);
        request.putObject("sources").putObject("c1").putNull("expected").put("kind", "card").put("name", card);
        request.putArray("operations");
        return request;
    }

    private static ObjectNode op(ObjectNode request, String type) {
        return request.withArray("operations").addObject().put("type", type);
    }

    private static int status(Runnable run) {
        return assertThrows(AutomationBatch.Rejection.class, run::run).status();
    }

    @Test
    void aCountdownCardMarksAStressAndStartsItsCountdownNamedForTheActor() throws Exception {
        var actor = Campaign.Actor.builder().id("hero").name("Ana").build();
        JsonNode steps = steps(COUNTDOWN);
        JsonNode countdown = step(steps, "startCountdown");
        assertEquals("actor.name", countdown.path("values").path("actor").path("expr").asText());
        int start = countdown.path("start").asInt();
        assertTrue(start > 0);
        assertEquals(1, step(steps, "spend").path("amount").asInt());

        ObjectNode hero = sheet("Test Countdown Card");
        ObjectNode request = request("Test Countdown Card");
        op(request, "spend").put("amount", 1).put("before", 0).put("after", 1)
                .putObject("resource").putObject("resource").put("actor", "hero").put("track", "stress");
        // The browser formats the catalog's name with actor.name before it sends the batch.
        op(request, "startCountdown").put("source", "c1").put("name", countdown.path("name").asText().replace("{actor}", actor.getName()))
                .put("start", countdown.path("start").asInt());
        AutomationBatch.Result result = AutomationBatch.apply(request, "hero", sheets(hero), 0);

        assertEquals(MAPPER.readTree("{\"on\":1,\"slots\":6,\"total\":12}"), hero.path("stress"));
        assertEquals(List.of(new AutomationBatch.NewCountdown(countdown.path("name").asText().replace("{actor}", "Ana"), start)), result.countdowns());
        assertEquals(0, result.fear());
    }

    /** A countdown name has its line breaks replaced by spaces and is clipped to 100 characters. */
    @Test
    void aCountdownNameIsClippedAndCleanedAndItsStartIsBounded() {
        String name = "A\nvery " + "long ".repeat(30) + "name";
        ObjectNode request = request("Test Countdown Card");
        op(request, "startCountdown").put("source", "c1").put("name", "Test Countdown Card — " + name).put("start", 8);
        var result = AutomationBatch.apply(request, "hero", sheets(sheet("Test Countdown Card")), 0);
        assertEquals(("Test Countdown Card — A very " + "long ".repeat(30)).substring(0, 100), result.countdowns().getFirst().name());

        ObjectNode tooLong = request("Test Countdown Card");
        op(tooLong, "startCountdown").put("source", "c1").put("name", "Watch").put("start", 101);
        assertEquals(400, status(() -> AutomationBatch.apply(tooLong, "hero", sheets(sheet("Test Countdown Card")), 0)));
        ObjectNode claim = request("Test Countdown Card");
        op(claim, "startCountdown").put("source", "c1").put("name", " \t ").put("start", 8);
        assertEquals(400, status(() -> AutomationBatch.apply(claim, "hero", sheets(sheet("Test Countdown Card")), 0)));
    }

    private static final String COUNTDOWN = "test-countdown-card", THEFT = "test-fear-theft-card", PERMANENT = "test-permanent-grant-card";

    /** The steps of the test card's action rule. */
    private static JsonNode steps(String id) {
        for (JsonNode rule : TestCatalogs.entry("domain-cards", id).path("automation").path("rules"))
            if ("action-use".equals(rule.path("id").asText())) return rule.path("steps");
        throw new AssertionError(id);
    }

    private static JsonNode step(JsonNode steps, String type) {
        for (JsonNode step : steps) {
            if (type.equals(step.path("type").asText())) return step;
            for (String branch : List.of("then", "else"))
                for (JsonNode nested : step.path(branch)) if (type.equals(nested.path("type").asText())) return nested;
        }
        throw new AssertionError(type);
    }

    /** The night terror batch the browser builds for {@code stolen} Fear read from a pool of {@code read}. */
    private static ObjectNode nightTerror(JsonNode steps, int stolen, int read) {
        ObjectNode request = request("Test Fear Theft Card");
        op(request, "changeFear").put("operation", "clear").put("requested", stolen).put("before", read).put("after", read - stolen);
        JsonNode roll = step(steps, "requestChatRoll");
        op(request, "hostRoll").put("source", "c1").put("label", roll.path("label").asText()).put("count", stolen)
                .put("sides", roll.path("sides").asInt()).put("damage", roll.path("damage").asText())
                .put("consequence", roll.path("consequence").asText().replace("{stolen}", String.valueOf(stolen)));
        return request;
    }

    @Test
    void aFearTheftDiscardsTheStolenFearAndItsHostRollReportsTheTheftAndTheDamage() throws Exception {
        JsonNode steps = steps(THEFT);
        var result = AutomationBatch.apply(nightTerror(steps, 2, 3), "hero", sheets(sheet("Test Fear Theft Card")), 3);
        assertEquals(1, result.fear());
        AutomationBatch.HostRoll roll = result.hostRolls().getFirst();
        assertEquals("2d6", roll.count() + "d" + roll.sides());
        assertEquals("physical", roll.damage()); // posted tagged "damage" only
        // The host fills {fear} with the Fear it left and {result} with the total (OnlineSessionServer.hostRollMessage).
        assertEquals(step(steps, "requestChatRoll").path("consequence").asText().replace("{stolen}", "2").replace("{fear}", "1").replace("{result}", "7"),
                roll.consequence().replace("{fear}", String.valueOf(result.fear())).replace("{result}", "7"));
    }

    @Test
    void aFearTheftWithoutStolenFearReportsNoDamage() throws Exception {
        // Its else branch only reports (no roll, no damage): the remaining Fear is filled into the first line.
        List<String> types = new java.util.ArrayList<>();
        for (JsonNode step : step(steps(THEFT), "branch").path("else")) types.add(step.path("type").asText());
        assertEquals(List.of("report", "report"), types);
        assertEquals("gm.fear", step(steps(THEFT), "branch").path("else").get(0).path("values").path("remaining").path("expr").asText());
    }

    /** The Fear changed between the dialog and the commit: the theft applies to the live pool and must fit in it. */
    @Test
    void aFearTheftAppliesToTheLivePoolAndRefusesMoreFearThanItHolds() throws Exception {
        JsonNode steps = steps(THEFT);
        var raised = AutomationBatch.apply(nightTerror(steps, 2, 3), "hero", sheets(sheet("Test Fear Theft Card")), 5);
        assertEquals(3, raised.fear());
        assertEquals(1, raised.hostRolls().size());
        assertEquals(2, raised.hostRolls().getFirst().count());
        // More than the pool holds: no roll is posted, no Fear or use is spent (the whole batch is refused).
        assertEquals(409, status(() -> AutomationBatch.apply(nightTerror(steps, 2, 3), "hero", sheets(sheet("Test Fear Theft Card")), 1)));
    }

    private static void applyPermanent(ObjectNode request, String id, String key) {
        ObjectNode apply = op(request, "applyEffect").put("holder", "hero").put("id", id).put("source", "c1");
        ObjectNode effect = apply.putObject("effect").put("key", key).put("name", key).put("kind", "buff").put("duration", "permanent")
                .put("stacking", "stack");
        effect.putObject("automation").putArray("rules").addObject().put("id", "modifiers-0")
                .putObject("trigger").put("type", "passive");
        ((ObjectNode) effect.path("automation").path("rules").get(0)).putArray("steps").addObject()
                .put("type", "modify").put("stat", "thresholds").put("value", 2);
        apply.putObject("params");
    }

    private static void grant(ObjectNode request, String stat, String effect) {
        op(request, "grant").put("source", "c1").put("stat", stat).put("lifetime", "permanent").put("amount", 1)
                .put("holder", "hero").put("effect", effect);
    }

    @Test
    void aRecordedPermanentGrantAddsASlotAndRecordsTheTotalItRaised() throws Exception {
        ObjectNode hero = sheet("Vitality");
        ObjectNode request = request("Vitality");
        applyPermanent(request, "e1", "Vitality");
        grant(request, "hp", "e1");
        grant(request, "stress", "e1");
        AutomationBatch.apply(request, "hero", sheets(hero), 0);

        assertEquals(MAPPER.readTree("{\"on\":0,\"slots\":7,\"total\":7}"), hero.path("hp"));
        assertEquals(MAPPER.readTree("{\"on\":0,\"slots\":7,\"total\":12}"), hero.path("stress"));
        JsonNode effect = hero.path("effects").get(0);
        assertEquals("permanent", effect.path("until").asText());
        assertEquals("c1", effect.path("sourceKey").asText());
        // One slot each; the HP total grew with it, the Stress total of 12 already held the slot.
        Map<String, List<Integer>> recorded = new LinkedHashMap<>();
        for (JsonNode record : effect.path("permanentGrants"))
            recorded.put(record.path("stat").asText(), List.of(record.path("slots").asInt(), record.path("total").asInt()));
        assertEquals(Map.of("hp", List.of(1, 1), "stress", List.of(1, 0)), recorded);
    }

    @Test
    void permanentGrantsNeedARecordOnAPermanentEffectOfTheirSourceAndTheActingCharacter() {
        ObjectNode unrecorded = request("Vitality");
        op(unrecorded, "grant").put("source", "c1").put("stat", "hp").put("lifetime", "permanent").put("amount", 1);
        assertEquals(400, status(() -> AutomationBatch.apply(unrecorded, "hero", sheets(sheet("Vitality")), 0)));

        ObjectNode notPermanent = request("Vitality");
        ObjectNode apply = op(notPermanent, "applyEffect").put("holder", "hero").put("id", "e1").put("source", "c1");
        apply.putObject("effect").put("key", "Boon").put("name", "Boon").put("kind", "buff").put("duration", "manual").put("stacking", "stack");
        apply.putObject("params");
        grant(notPermanent, "hp", "e1");
        assertEquals(400, status(() -> AutomationBatch.apply(notPermanent, "hero", sheets(sheet("Vitality")), 0)));

        ObjectNode armor = request("Vitality");
        applyPermanent(armor, "e1", "Vitality");
        grant(armor, "armor", "e1");
        assertEquals(400, status(() -> AutomationBatch.apply(armor, "hero", sheets(sheet("Vitality")), 0)));

        ObjectNode other = request("Vitality");
        applyPermanent(other, "e1", "Vitality");
        grant(other, "hp", "e1");
        ((ObjectNode) other.path("operations").get(1)).put("holder", "ally");
        assertEquals(403, status(() -> AutomationBatch.apply(other, "hero", sheets(sheet("Vitality")), 0)));

        ObjectNode ended = request("Vitality");
        applyPermanent(ended, "e1", "Vitality");
        ((ObjectNode) ended.path("operations").get(0).path("effect")).put("while", true);
        assertEquals(400, status(() -> AutomationBatch.apply(ended, "hero", sheets(sheet("Vitality")), 0)));
    }

    @Test
    void noRuleRemovesOrReplacesAPermanentEffect() {
        ObjectNode holder = sheet("Vitality");
        ObjectNode setup = request("Vitality");
        applyPermanent(setup, "e1", "Vitality");
        grant(setup, "hp", "e1");
        AutomationBatch.apply(setup, "hero", sheets(holder), 0);

        ObjectNode remove = request("Vitality");
        op(remove, "removeEffect").put("holder", "hero").put("id", "e1").put("key", "Vitality").put("reason", "removed");
        assertEquals(403, status(() -> AutomationBatch.apply(remove, "hero", sheets(holder.deepCopy()), 0)));

        ObjectNode replace = request("Vitality");
        applyPermanent(replace, "e2", "Vitality");
        ((ObjectNode) replace.path("operations").get(0).path("effect")).put("stacking", "replaceKey");
        assertEquals(403, status(() -> AutomationBatch.apply(replace, "hero", sheets(holder.deepCopy()), 0)));
    }

    /**
     * A Vitality effect as the browser's migrateVitality writes it (vitality.ts, i5-special-actions.test.ts) keeps the {@code vitality} marker, so the host's
     * migrateVitality never re-creates it on a save, and its edit-mode removal passes the Vitality save check and stays removed.
     */
    @Test
    void aMigratedVitalityEffectStaysSingleOnTheHostAndItsRemovalStaysGone() throws Exception {
        ObjectNode previous = (ObjectNode) MAPPER.readTree("""
                {"vitalityBenefits":["hp","thresholds"],"loadout":[],"vault":[{"name":"Vitality"}],
                 "hp":{"slots":7,"total":7,"on":7},"stress":{"slots":6,"total":12,"on":1},
                 "effects":[{"id":"vitality-permanent","key":"Vitality","name":"Vitality","kind":"buff","until":"permanent",
                   "stacking":"stack","source":"Vitality","vitality":true,"permanentGrants":[{"stat":"hp","slots":1,"total":1}],
                   "automation":{"rules":[{"id":"modifiers-0","trigger":{"type":"passive"},
                     "steps":[{"type":"modify","stat":"thresholds","value":2}]}]}}]}
                """);
        SpecialCardActions.migrateVitality(previous);
        assertEquals(1, previous.path("effects").size());
        ObjectNode unchanged = previous.deepCopy();
        SpecialCardActions.preserveSave(unchanged, previous, true, true);
        assertEquals(previous.path("effects"), unchanged.path("effects"));

        // The browser's removePermanentEffect: slots and total back, effect gone, the Vitality removal markers.
        ObjectNode removed = previous.deepCopy();
        removed.putArray("effects");
        ((ObjectNode) removed.get("hp")).put("slots", 6).put("total", 6).put("on", 6);
        removed.put("vitalityEffectRemoved", true);
        removed.putObject("vitalityRemoval").put("effectId", "vitality-permanent").put("editMode", true);
        SpecialCardActions.preserveSave(removed, previous, true, true);
        assertTrue(removed.path("vitalityEffectRemoved").asBoolean());
        SpecialCardActions.migrateVitality(removed);
        assertTrue(removed.path("effects").isEmpty());

        // A removal that does not take the recorded slots back is refused.
        ObjectNode unreversed = previous.deepCopy();
        unreversed.putArray("effects");
        unreversed.putObject("vitalityRemoval").put("effectId", "vitality-permanent").put("editMode", true);
        assertThrows(IllegalArgumentException.class, () -> SpecialCardActions.preserveSave(unreversed, previous, true, true));
    }

    /** The host reads the special cards through the source accessor, as valid automation sources. */
    @Test
    void theSpecialCardsAreValidSourcesOnTheHost() throws Exception {
        TestCatalogs.copy("domain-cards", directory);
        HostCatalog.Snapshot snapshot = new HostCatalog().snapshot(directory);
        // The permanent grant card vaults itself for good.
        for (String id : List.of(COUNTDOWN, THEFT, PERMANENT)) {
            String name = TestCatalogs.entry("domain-cards", id).path("name").asText();
            SourceAutomation resolved = SourceAutomation.resolve(snapshot.automation("card:" + name, name, MAPPER.nullNode()), MAPPER.nullNode());
            assertTrue(resolved.isV2(), name);
            assertTrue(resolved.validate("domain-cards", name).valid(), resolved.validate("domain-cards", name).problem());
        }
    }
}
