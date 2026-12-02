package dmmt.online;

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
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task I5: the host side of the converted v1 special card actions, compared with v1's {@code SpecialCardActions.apply}. Mass
 * Disguise and Night Terror run as v2 batches (a Stress spend and a new {@code startCountdown} operation; a {@code changeFear}),
 * read through the P4 accessor from the maintained catalog. Vitality's permanent slot grants are the new recorded {@code grant}
 * operation on a {@code permanent} effect, whose record is what v1 wrote on its Vitality effect.
 */
class SpecialCardActionsV2Test {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    @TempDir Path directory;

    private static ObjectNode sheet(String card) {
        ObjectNode sheet = MAPPER.createObjectNode();
        sheet.putArray("loadout").addObject().put("instanceId", "c1").put("name", card);
        sheet.putObject("hp").put("on", 0).put("slots", 6).put("total", 6);
        sheet.putObject("stress").put("on", 0).put("slots", 6).put("total", 12);
        sheet.putArray("effects");
        return sheet;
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

    private static Campaign campaign(int fear) {
        Campaign campaign = Campaign.builder().id("campaign").name("Campaign").build();
        campaign.setFear(fear);
        return campaign;
    }

    private static int status(Runnable run) {
        return assertThrows(AutomationBatch.Rejection.class, run::run).status();
    }

    @Test
    void massDisguiseMarksAStressAndStartsTheCountdownV1Started() throws Exception {
        var actor = Campaign.Actor.builder().id("hero").name("Ana").build();
        ObjectNode v1 = sheet("Mass Disguise");
        var legacy = SpecialCardActions.apply(v1, actor, campaign(0), "massDisguise", MAPPER.createObjectNode(), 50, new Random(1));
        Campaign.Countdown started = legacy.countdowns().getLast();

        JsonNode steps = steps("mass-disguise");
        JsonNode countdown = step(steps, "startCountdown");
        assertEquals("actor.name", countdown.path("values").path("actor").path("expr").asText());
        // v1's one line holds the converted report line (after its Stress and countdown part, which v2 reports generically).
        assertTrue(legacy.lines().getFirst().endsWith(" " + step(steps, "report").path("text").asText()), legacy.lines().getFirst());
        assertEquals(1, step(steps, "spend").path("amount").asInt());

        ObjectNode v2 = sheet("Mass Disguise");
        ObjectNode request = request("Mass Disguise");
        op(request, "spend").put("amount", 1).put("before", 0).put("after", 1)
                .putObject("resource").putObject("resource").put("actor", "hero").put("track", "stress");
        // The browser formats the catalog's name with actor.name before it sends the batch.
        op(request, "startCountdown").put("source", "c1").put("name", countdown.path("name").asText().replace("{actor}", actor.getName()))
                .put("start", countdown.path("start").asInt());
        AutomationBatch.Result result = AutomationBatch.apply(request, "hero", sheets(v2), 0);

        assertEquals(v1.path("stress"), v2.path("stress"));
        assertEquals(List.of(new AutomationBatch.NewCountdown(started.name(), started.initialValue())), result.countdowns());
        assertEquals(started.initialValue(), started.value());
        assertEquals(0, result.fear());
    }

    @Test
    void aCountdownNameIsClippedAndCleanedAsV1DidAndItsStartIsBounded() {
        var actor = Campaign.Actor.builder().id("hero").name("A\nvery " + "long ".repeat(30) + "name").build();
        var legacy = SpecialCardActions.apply(sheet("Mass Disguise"), actor, campaign(0), "massDisguise", MAPPER.createObjectNode(), 50, new Random(1));
        ObjectNode request = request("Mass Disguise");
        op(request, "startCountdown").put("source", "c1").put("name", "Mass Disguise — " + actor.getName()).put("start", 8);
        var result = AutomationBatch.apply(request, "hero", sheets(sheet("Mass Disguise")), 0);
        assertEquals(legacy.countdowns().getLast().name(), result.countdowns().getFirst().name());
        assertEquals(100, result.countdowns().getFirst().name().length());

        ObjectNode tooLong = request("Mass Disguise");
        op(tooLong, "startCountdown").put("source", "c1").put("name", "Watch").put("start", 101);
        assertEquals(400, status(() -> AutomationBatch.apply(tooLong, "hero", sheets(sheet("Mass Disguise")), 0)));
        ObjectNode claim = request("Mass Disguise");
        op(claim, "startCountdown").put("source", "c1").put("name", " \t ").put("start", 8);
        assertEquals(400, status(() -> AutomationBatch.apply(claim, "hero", sheets(sheet("Mass Disguise")), 0)));
    }

    /** The steps of the maintained (converted) card's action rule. */
    private static JsonNode steps(String id) throws Exception {
        for (JsonNode card : MAPPER.readTree(Path.of("dmmap-daggerheart", "domain-cards.json").toFile()).path("entries"))
            if (id.equals(card.path("id").asText()))
                for (JsonNode rule : card.path("automation").path("rules"))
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
        ObjectNode request = request("Night Terror");
        op(request, "changeFear").put("operation", "clear").put("requested", stolen).put("before", read).put("after", read - stolen);
        JsonNode roll = step(steps, "requestChatRoll");
        op(request, "hostRoll").put("source", "c1").put("label", roll.path("label").asText()).put("count", stolen)
                .put("sides", roll.path("sides").asInt()).put("damage", roll.path("damage").asText())
                .put("consequence", roll.path("consequence").asText().replace("{stolen}", String.valueOf(stolen)));
        return request;
    }

    @Test
    void nightTerrorDiscardsTheStolenFearAndItsHostRollCarriesV1sLines() throws Exception {
        var actor = Campaign.Actor.builder().id("hero").name("Ana").build();
        var legacy = SpecialCardActions.apply(sheet("Night Terror"), actor, campaign(3), "nightTerror",
                MAPPER.createObjectNode().put("amount", 2), 50, new Random(1));
        JsonNode steps = steps("night-terror");
        var result = AutomationBatch.apply(nightTerror(steps, 2, 3), "hero", sheets(sheet("Night Terror")), 3);
        assertEquals(legacy.fear(), result.fear());
        AutomationBatch.HostRoll roll = result.hostRolls().getFirst();
        assertEquals(legacy.roll().expression(), roll.count() + "d" + roll.sides());
        assertEquals("physical", roll.damage()); // posted tagged "damage" only, as v1's report source
        // The host fills {fear} with the Fear it left and {result} with the total (OnlineSessionServer.hostRollMessage).
        String total = String.valueOf(legacy.roll().total());
        assertEquals(String.join(" ", legacy.lines()),
                roll.consequence().replace("{fear}", String.valueOf(result.fear())).replace("{result}", total));
    }

    @Test
    void nightTerrorWithoutStolenFearReportsV1sLines() throws Exception {
        var actor = Campaign.Actor.builder().id("hero").name("Ana").build();
        var legacy = SpecialCardActions.apply(sheet("Night Terror"), actor, campaign(3), "nightTerror",
                MAPPER.createObjectNode().put("amount", 0), 50, new Random(1));
        List<String> lines = new java.util.ArrayList<>();
        for (JsonNode step : step(steps("night-terror"), "branch").path("else"))
            lines.add(step.path("text").asText().replace("{remaining}", "3"));
        assertEquals(legacy.lines(), lines);
    }

    /** The Fear changed between the dialog and the commit: the theft applies to the live pool, as v1's host checked it. */
    @Test
    void nightTerrorAppliesToTheLivePoolAndRefusesMoreFearThanItHolds() throws Exception {
        JsonNode steps = steps("night-terror");
        var raised = AutomationBatch.apply(nightTerror(steps, 2, 3), "hero", sheets(sheet("Night Terror")), 5);
        assertEquals(3, raised.fear());
        assertEquals(1, raised.hostRolls().size());
        assertEquals(2, raised.hostRolls().getFirst().count());
        var actor = Campaign.Actor.builder().id("hero").name("Ana").build();
        assertThrows(IllegalArgumentException.class, () -> SpecialCardActions.apply(sheet("Night Terror"), actor, campaign(1),
                "nightTerror", MAPPER.createObjectNode().put("amount", 2), 50, new Random(1)));
        // v1 refused the same: no roll is posted, no Fear or use is spent (the whole batch is refused).
        assertEquals(409, status(() -> AutomationBatch.apply(nightTerror(steps, 2, 3), "hero", sheets(sheet("Night Terror")), 1)));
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
    void aRecordedPermanentGrantChangesTheTracksAsV1VitalityAndRecordsWhatItsEffectRecorded() throws Exception {
        var actor = Campaign.Actor.builder().id("hero").name("Ana").testingCharacter(true).build();
        ObjectNode v1 = sheet("Vitality");
        SpecialCardActions.apply(v1, actor, campaign(0), "vitality", MAPPER.readTree("{\"choices\":[\"hp\",\"stress\"]}"), 50, new Random(1));
        JsonNode legacyEffect = v1.path("effects").get(0);

        ObjectNode v2 = sheet("Vitality");
        ObjectNode request = request("Vitality");
        applyPermanent(request, "e1", "Vitality");
        grant(request, "hp", "e1");
        grant(request, "stress", "e1");
        AutomationBatch.apply(request, "hero", sheets(v2), 0);

        assertEquals(v1.path("hp"), v2.path("hp"));
        assertEquals(v1.path("stress"), v2.path("stress"));
        JsonNode effect = v2.path("effects").get(0);
        assertEquals("permanent", effect.path("until").asText());
        assertEquals("c1", effect.path("sourceKey").asText());
        // v1: manualChanges {hp: 1, stress: 1}, vitalityTotalChanges {hp: 1} (the stress total of 12 already held the slot).
        for (JsonNode record : effect.path("permanentGrants")) {
            String stat = record.path("stat").asText();
            assertEquals(legacyEffect.path("manualChanges").path(stat).asInt(), record.path("slots").asInt(), stat);
            assertEquals(legacyEffect.path("vitalityTotalChanges").path(stat).asInt(0), record.path("total").asInt(), stat);
        }
        assertEquals(2, effect.path("permanentGrants").size());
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
     * A converted Vitality effect (convertV1VitalityEffect, i5-special-actions.test.ts) keeps v1's marker, so the host's
     * migrateVitality never re-creates it on a save, and its edit-mode removal passes v1's own save check and stays removed.
     */
    @Test
    void aConvertedVitalityEffectStaysSingleOnTheHostAndItsRemovalStaysGone() throws Exception {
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

        // The browser's removePermanentEffect: slots and total back, effect gone, v1's removal markers.
        ObjectNode removed = previous.deepCopy();
        removed.putArray("effects");
        ((ObjectNode) removed.get("hp")).put("slots", 6).put("total", 6).put("on", 6);
        removed.put("vitalityEffectRemoved", true);
        removed.putObject("vitalityRemoval").put("effectId", "vitality-permanent").put("editMode", true);
        SpecialCardActions.preserveSave(removed, previous, true, true);
        assertTrue(removed.path("vitalityEffectRemoved").asBoolean());
        SpecialCardActions.migrateVitality(removed);
        assertTrue(removed.path("effects").isEmpty());

        // A removal that does not take the recorded slots back is refused, as for a v1 Vitality effect.
        ObjectNode unreversed = previous.deepCopy();
        unreversed.putArray("effects");
        unreversed.putObject("vitalityRemoval").put("effectId", "vitality-permanent").put("editMode", true);
        assertThrows(IllegalArgumentException.class, () -> SpecialCardActions.preserveSave(unreversed, previous, true, true));
    }

    /** Criterion 7: the host reads the converted cards through the P4 accessor, as valid v2 sources. */
    @Test
    void theMaintainedMassDisguiseAndNightTerrorAreValidV2SourcesOnTheHost() throws Exception {
        Files.copy(Path.of("dmmap-daggerheart", "domain-cards.json"), directory.resolve("domain-cards.json"));
        HostCatalog.Snapshot snapshot = new HostCatalog().snapshot(directory);
        for (String name : List.of("Mass Disguise", "Night Terror")) {
            SourceAutomation resolved = SourceAutomation.resolve(snapshot.automation("card:" + name, name, MAPPER.nullNode()), MAPPER.nullNode());
            assertTrue(resolved.isV2(), name);
            assertTrue(resolved.validate("domain-cards", name).valid(), resolved.validate("domain-cards", name).problem());
        }
        // Vitality stays v1 until card vaulting (J4) converts.
        assertTrue(SourceAutomation.resolve(snapshot.automation("card:Vitality", "Vitality", MAPPER.nullNode()), MAPPER.nullNode()).isV1());
    }
}
