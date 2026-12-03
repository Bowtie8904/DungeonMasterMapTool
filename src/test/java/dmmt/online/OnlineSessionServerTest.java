package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OnlineSessionServerTest {
    @Test
    void torchInventoryMigratesAndVersionedDeletesSynchronizeBothSurfaces() throws Exception {
        compendiumDir = catalogs;
        campaign.getActors().add(Campaign.Actor.builder().id("torch-hero").name("Hero").ownerId(playerId()).build());
        ObjectNode initial = performanceSheet();
        initial.putArray("inventory").addObject().put("name", "Torch").put("type", "gear").put("qty", 3);
        initial.putArray("activeWeapons");
        initial.putArray("carriedWeapons");
        store.saveSheet(campaign.getId(), "torch-hero", initial.toString());
        String cookie = cookie();
        JsonNode loaded = MAPPER.readTree(sheetRead(cookie, "torch-hero").body());
        assertEquals(3, loaded.path("sheet").path("carriedWeapons").size());
        ObjectNode patch = MAPPER.createObjectNode();
        ArrayNode weapons = loaded.path("sheet").withArray("carriedWeapons").deepCopy();
        weapons.remove(0);
        patch.putArray("removed");
        patch.putObject("fields").set("carriedWeapons", weapons);
        var saved = patchSheet(cookie, "torch-hero", patch, loaded.path("version").asText());
        assertEquals(200, saved.statusCode(), saved.body());
        JsonNode stored = MAPPER.readTree(store.loadSheet(campaign.getId(), "torch-hero"));
        assertEquals(2, stored.path("inventory").get(0).path("qty").asInt());
        assertEquals(2, stored.path("carriedWeapons").size());
        loaded = MAPPER.readTree(sheetRead(cookie, "torch-hero").body());
        patch = MAPPER.createObjectNode();
        patch.putArray("removed");
        patch.putObject("fields").putArray("inventory");
        saved = patchSheet(cookie, "torch-hero", patch, loaded.path("version").asText());
        assertEquals(200, saved.statusCode(), saved.body());
        stored = MAPPER.readTree(store.loadSheet(campaign.getId(), "torch-hero"));
        assertTrue(stored.path("inventory").isEmpty());
        assertTrue(stored.path("carriedWeapons").isEmpty());
    }

    @Test
    void helpDiceFollowActiveHelperFeaturesAndRemainSnapshottedInTheBuff() throws Exception {
        helpDiceScenarios(true);
    }

    /**
     * Task K1: the same standard help on the live catalogs, whose Epic Poetry, Eloquent and Runic Adrenaline are v2: the host reads
     * their helpDie declarations (Runic Adrenaline's behind its marked-HP condition) as it read v1's helpAllyDie.
     */
    @Test
    void helpDiceFollowV2HelperDeclarationsThroughTheStandardHelp() throws Exception {
        helpDiceScenarios(false);
    }

    /** The die of a help effect: v1's {@code helpAlly.die}, or (task K1) its v2 help option's {@code helperDie}. */
    private static int helpBuffDie(JsonNode effect) {
        if (effect.has("helpAlly")) return effect.path("helpAlly").path("die").asInt();
        for (JsonNode step : effect.path("automation").path("rules").path(0).path("steps"))
            if ("helperDie".equals(step.path("operation").asText())) return step.path("size").asInt();
        return 0;
    }

    private void helpDiceScenarios(boolean v1Catalogs) throws Exception {
        for (String id : List.of("helper", "ally")) {
            campaign.getActors().add(Campaign.Actor.builder().id(id).name(id).ownerId(playerId()).build());
            store.saveSheet(campaign.getId(), id, sageArcanaSheet().toString());
        }
        JsonNode classes = MAPPER.readTree(compendiumDir.resolve("classes.json").toFile()).path("entries");
        JsonNode epic = null, eloquent = null, companion = null;
        for (JsonNode features : classes.findValues("features")) for (JsonNode feature : features) {
            if ("Epic Poetry".equals(feature.path("name").asText())) epic = feature;
            if ("Eloquent".equals(feature.path("name").asText())) eloquent = feature;
            if ("Companion".equals(feature.path("name").asText())
                    && feature.path("automation").path("helpAllyDie").path("die").asInt() == 8) companion = feature;
        }
        for (JsonNode forms : classes.findValues("beastforms")) for (JsonNode form : forms)
            for (JsonNode feature : form.path("features"))
                if ("Companion".equals(feature.path("name").asText())) companion = feature;
        // Task G3x: the Druid class entry is v2, its Beastform categories are `form` steps (they carry a `group`).
        for (JsonNode form : classes.findParents("group")) for (JsonNode feature : form.path("features"))
            if (form.path("type").asText().equals("form") && "Companion".equals(feature.path("name").asText())) companion = feature;
        assertNotNull(epic);
        assertNotNull(eloquent);
        assertNotNull(companion);
        String cookie = cookie();
        for (String scenario : List.of("standard", "epic", "companion", "runic", "runic-unmarked", "runic-vaulted",
                "overlap", "gear", "empty-item", "free-epic")) {
            // A v2 Eloquent helps through its rule's batch, not through v1's feature request.
            if (!v1Catalogs && scenario.equals("free-epic")) continue;
            ObjectNode sheet = sageArcanaSheet(scenario.startsWith("runic") || scenario.equals("overlap")
                    ? new String[]{"Runic Adrenaline"} : new String[]{});
            sheet.withObject("/hope").put("on", 3);
            // A v2 declaration's condition reads the helper's actor data, which a saved sheet always carries (task K1).
            sheet.withObject("/proficiency").put("on", 1);
            sheet.put("name", "helper");
            sheet.withObject("/hp").put("on", scenario.equals("runic-unmarked") ? 0 : 1);
            if (List.of("epic", "overlap", "free-epic").contains(scenario)) sheet.withArray("features").add(epic.deepCopy());
            if (scenario.equals("companion"))
                sheet.withArray("effects").addObject().put("id", "form").put("name", "Household Friend")
                        .put("until", "manual").putArray("features").add(companion.deepCopy());
            if (scenario.equals("runic-vaulted")) {
                sheet.withArray("vault").addAll(sheet.withArray("loadout"));
                sheet.putArray("loadout");
            }
            if (scenario.equals("gear") || scenario.equals("empty-item")) {
                ObjectNode item = sheet.withArray("inventory").addObject().put("name", "Custom help item")
                        .put("type", "gear").put("qty", scenario.equals("gear") ? 1 : 0);
                item.putObject("automation").putObject("helpAllyDie").put("die", 12);
            }
            if (scenario.equals("free-epic")) sheet.withArray("features").add(eloquent.deepCopy());
            store.saveSheet(campaign.getId(), "helper", sheet.toString());
            store.saveSheet(campaign.getId(), "ally", sageArcanaSheet().toString());
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "helper").put("targetActorId", "ally")
                    .put("key", "").put("actionId", "help");
            request.putObject("helpAlly");
            if (scenario.equals("free-epic")) {
                for (JsonNode action : eloquent.path("automation").path("actions"))
                    if (action.has("helpAlly")) request.put("key", "feat:Eloquent").put("actionId", action.path("id").asText());
            }
            var response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), scenario + ": " + response.body());
            int expected = switch (scenario) {
                case "epic", "overlap", "free-epic" -> 10;
                case "companion", "runic" -> 8;
                case "gear" -> 12;
                default -> 6;
            };
            JsonNode buff = MAPPER.readTree(store.loadSheet(campaign.getId(), "ally")).path("effects").get(0);
            assertEquals(expected, helpBuffDie(buff), scenario);
            assertTrue(buff.has("key"), "Task K1: the host gives every new help as a v2 effect");
            if (scenario.equals("companion")) {
                if (v1Catalogs) {
                    request.put("key", "feat:Companion").put("actionId", "help");
                    response = featureHttp(cookie, request);
                } else {
                    // Task G3x: the live Druid class entry is v2, so the granted Companion is the nested feature source of the effect.
                    int hope = MAPPER.readTree(store.loadSheet(campaign.getId(), "helper")).path("hope").path("on").asInt();
                    response = automationBatchHttp(cookie, helpBatch("effect:form/feature:0", "Companion", "effectFeature", "action-help", 8, hope));
                }
                assertEquals(200, response.statusCode(), "The granted Companion action must use beastform rules: " + response.body());
                assertEquals(8, helpBuffDie(MAPPER.readTree(store.loadSheet(campaign.getId(), "ally")).path("effects").get(1)));
            }
            sheet.putArray("features");
            sheet.putArray("effects");
            sheet.putArray("loadout");
            sheet.putArray("inventory");
            store.saveSheet(campaign.getId(), "helper", sheet.toString());
            assertEquals(expected, helpBuffDie(MAPPER.readTree(store.loadSheet(campaign.getId(), "ally")).path("effects").get(0)),
                    "Changing helper features cannot change an existing buff.");
        }
    }

    @Test
    void helpFeatureVariantsPreserveTheirHopeCostsAndIndependentUseLimits() throws Exception {
        for (String id : List.of("helper", "ally")) {
            campaign.getActors().add(Campaign.Actor.builder().id(id).name(id).ownerId(playerId()).build());
            store.saveSheet(campaign.getId(), id, sageArcanaSheet().toString());
        }
        JsonNode classes = MAPPER.readTree(compendiumDir.resolve("classes.json").toFile()).path("entries");
        String cookie = cookie();
        for (String name : List.of("Enchanted Aid", "Epic Poetry", "Eloquent", "Heavenly Aid")) {
            ObjectNode sheet = sageArcanaSheet();
            sheet.withObject("/hope").put("on", 3);
            JsonNode definition = null;
            for (JsonNode entry : classes) for (JsonNode feature : entry.path("features"))
                if (name.equals(feature.path("name").asText())) definition = feature;
            assertNotNull(definition, name);
            sheet.withArray("features").add(definition.deepCopy());
            if (name.equals("Enchanted Aid")) sheet.withObject("/usage").putObject("feat:Enchanted Aid").put("used", 1).put("per", "longRest");
            if (name.equals("Heavenly Aid")) sheet.withObject("/resources").put("summoner-circle-3", 1);
            store.saveSheet(campaign.getId(), "helper", sheet.toString());
            JsonNode action = java.util.stream.StreamSupport.stream(definition.path("automation").path("actions").spliterator(), false)
                    .filter(candidate -> candidate.has("helpAlly")).findFirst().orElseThrow();
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "helper").put("targetActorId", "ally")
                    .put("key", "feat:" + name).put("actionId", action.path("id").asText());
            request.set("helpAlly", action.path("helpAlly").deepCopy());
            var response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), name + ": " + response.body());
            JsonNode updated = MAPPER.readTree(store.loadSheet(campaign.getId(), "helper"));
            assertEquals(action.path("cost").has("hope") ? 2 : 3, updated.path("hope").path("on").asInt(), name);
            if (name.equals("Enchanted Aid")) assertEquals(1, updated.path("usage").path("feat:Enchanted Aid").path("used").asInt());
            if (name.equals("Eloquent") || name.equals("Heavenly Aid"))
                assertEquals(400, featureHttp(cookie, request).statusCode(), "Used up feature cannot help again.");
        }
    }

    @Test
    void helpAllyPersistsHopeAndBuffAtomicallyAndConsumesItOnlyOnAValidAction() throws Exception {
        for (String id : List.of("helper", "ally")) {
            campaign.getActors().add(Campaign.Actor.builder().id(id).name(id).ownerId(playerId()).build());
            ObjectNode sheet = sageArcanaSheet();
            sheet.withObject("/hope").put("on", 3);
            store.saveSheet(campaign.getId(), id, sheet.toString());
        }
        String cookie = cookie();
        ObjectNode help = MAPPER.createObjectNode().put("actorId", "helper").put("targetActorId", "ally")
                .put("key", "").put("actionId", "help");
        help.putObject("helpAlly").put("die", 10).put("description", "I steady their aim.");
        help.put("targetActorId", "helper");
        assertEquals(400, featureHttp(cookie, help).statusCode());
        assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "helper")).path("hope").path("on").asInt());
        help.put("targetActorId", "ally");
        var response = featureHttp(cookie, help);
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "helper")).path("hope").path("on").asInt());
        JsonNode given = MAPPER.readTree(store.loadSheet(campaign.getId(), "ally")).path("effects").get(0);
        assertTrue(given.path("automation").path("rules").get(0).path("trigger").path("defaultOn").asBoolean());
        assertEquals(6, helpBuffDie(given), "Legacy helper choices cannot override the standard die.");
        assertFalse(given.path("text").asText().contains("I steady their aim."));
        // A help effect v1's host built before task K1 keeps v1's transactional roll until it is used.
        ObjectNode allySheet = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "ally"));
        JsonNode buff = HelpAllyRules.effect("helper", "helper", MAPPER.createObjectNode().put("die", 6), MAPPER.createArrayNode());
        allySheet.putArray("effects").add(buff);
        store.saveSheet(campaign.getId(), "ally", allySheet.toString());
        assertFalse(buff.path("text").asText().contains("I steady their aim."));
        JsonNode announcement = store.historyTail(campaign.getId(), 10).stream()
                .filter(entry -> entry.path("helpAlly").isObject()).findFirst().orElseThrow();
        assertEquals("helper", announcement.path("helpAlly").path("helper").asText());
        assertEquals("ally", announcement.path("helpAlly").path("ally").asText());
        assertEquals(6, announcement.path("helpAlly").path("die").asInt());
        assertEquals(1, announcement.path("helpAlly").path("hopeSpent").asInt());
        ObjectNode request = MAPPER.createObjectNode().put("actorId", "ally").put("key", "").put("actionId", "roll");
        ObjectNode roll = request.putObject("transactionalRoll").put("ref", "help-action").put("kind", "duality")
                .put("source", "reaction").put("expression", "2d12+3").put("helpAdvantage", true);
        roll.putArray("hostOptions").addObject().put("key", "effect:" + buff.path("id").asText()).put("id", "help").put("helpAllyDie", 8);
        roll.putArray("contributions").addObject().put("label", "Hope die").put("expression", "1d12");
        roll.withArray("contributions").addObject().put("label", "Fear die").put("expression", "1d12");
        roll.withArray("contributions").addObject().put("label", "Trait").put("expression", "3");
        assertEquals(400, featureHttp(cookie, request).statusCode());
        assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "ally")).path("effects").size());
        roll.put("source", "action");
        response = featureHttp(cookie, request);
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "ally")).path("effects").size());
        JsonNode result = store.historyTail(campaign.getId(), 10).stream()
                .filter(entry -> "help-action".equals(entry.path("ref").asText())).findFirst().orElseThrow();
        int die = result.path("rolls").get(2).asInt();
        assertTrue(die >= 1 && die <= 6);
        assertEquals(result.path("rolls").get(0).asInt() + result.path("rolls").get(1).asInt() + 3 + die, result.path("total").asInt());
        assertEquals("1d6", result.path("breakdown").get(3).path("expression").asText(), "The recipient cannot override the buff die.");
        assertEquals(200, featureHttp(cookie, request).statusCode(), "An HTTP retry must not roll or consume twice.");
        roll.put("ref", "expired-help");
        assertEquals(400, featureHttp(cookie, request).statusCode());
    }

    @Test
    void helpAllyAppliesHelperArmorOnceAndTacticianExperienceCostsRecipientHope() throws Exception {
        for (String id : List.of("helper", "ally")) {
            campaign.getActors().add(Campaign.Actor.builder().id(id).name(id).ownerId(playerId()).build());
            ObjectNode sheet = sageArcanaSheet(id.equals("helper") ? new String[]{"Tactician"} : new String[]{});
            sheet.withObject("/hope").put("on", 3);
            if (id.equals("helper")) {
                sheet.putArray("experiences").addObject().put("name", "Teamwork").put("mod", 2);
                for (JsonNode armor : MAPPER.readTree(compendiumDir.resolve("armor.json").toFile()).path("entries"))
                    if ("Love Guard".equals(armor.path("name").asText())) {
                        ObjectNode equipped = ((ObjectNode) armor).deepCopy();
                        equipped.put("score", armor.path("armor").path("score").asInt());
                        sheet.set("activeArmor", equipped);
                    }
            }
            store.saveSheet(campaign.getId(), id, sheet.toString());
        }
        String cookie = cookie();
        ObjectNode help = MAPPER.createObjectNode().put("actorId", "helper").put("targetActorId", "ally").put("key", "").put("actionId", "help");
        help.putObject("helpAlly").put("die", 6);
        help.put("key", "armor:Love Guard").put("actionId", "use");
        assertEquals(200, featureHttp(cookie, help).statusCode());
        assertEquals(400, featureHttp(cookie, help).statusCode(), "The armor feature itself is once per scene.");
        help.put("key", "").put("actionId", "help");
        assertEquals(200, featureHttp(cookie, help).statusCode());
        JsonNode helper = MAPPER.readTree(store.loadSheet(campaign.getId(), "helper"));
        JsonNode ally = MAPPER.readTree(store.loadSheet(campaign.getId(), "ally"));
        assertEquals(1, helper.path("usage").path("armor:Love Guard").path("used").asInt());
        assertEquals(1, java.util.stream.StreamSupport.stream(ally.path("effects").spliterator(), false)
                .filter(effect -> "Helper".equals(effect.path("name").asText())).count());
        // Task K1: both buffs are v2 and offer the helper's Experience; a stored v1 Tactician help keeps v1's transactional roll.
        assertTrue(ally.path("effects").get(0).toString().contains("Tactician: Teamwork (+2)"), ally.toString());
        ObjectNode allySheet = (ObjectNode) ally.deepCopy();
        JsonNode buff = HelpAllyRules.effect("helper", "helper", MAPPER.createObjectNode().put("die", 6),
                (ArrayNode) MAPPER.readTree("[{\"name\":\"Teamwork\",\"mod\":2}]"));
        allySheet.withArray("effects").insert(0, buff);
        store.saveSheet(campaign.getId(), "ally", allySheet.toString());
        ObjectNode request = MAPPER.createObjectNode().put("actorId", "ally").put("key", "").put("actionId", "roll");
        ObjectNode roll = request.putObject("transactionalRoll").put("ref", "tactician-help").put("kind", "duality")
                .put("source", "action").put("expression", "2d12+2").put("helpAdvantage", true);
        roll.putArray("hostOptions").addObject().put("key", "effect:" + buff.path("id").asText()).put("id", "help").put("helpAllyDie", 6);
        roll.withArray("hostOptions").addObject().put("key", "effect:" + buff.path("id").asText()).put("id", "experience-0");
        roll.putArray("contributions").addObject().put("label", "Hope die").put("expression", "1d12");
        roll.withArray("contributions").addObject().put("label", "Fear die").put("expression", "1d12");
        roll.withArray("contributions").addObject().put("label", buff.path("name").asText() + " - Tactician: Teamwork").put("expression", "2");
        var response = featureHttp(cookie, request);
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "ally")).path("hope").path("on").asInt());
        assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "ally")).path("effects").size(), "Other help and scene Evasion remain.");
    }

    /** A live (v2) catalog source by name, with a fixed instance ID for batches. */
    private ObjectNode liveSource(String file, String name, String instanceId) throws Exception {
        for (JsonNode entry : MAPPER.readTree(compendiumDir.resolve(file).toFile()).path("entries")) {
            if (name.equals(entry.path("name").asText())) return ((ObjectNode) entry.deepCopy()).put("instanceId", instanceId);
            for (JsonNode feature : entry.path("features"))
                if (name.equals(feature.path("name").asText())) return ((ObjectNode) feature.deepCopy()).put("instanceId", instanceId);
        }
        throw new AssertionError("No " + name + " in " + file);
    }

    /** Task K1: a v2 help rule's batch: its Hope cost and the helpAlly operation naming the ally, without a report. */
    private static ObjectNode helpBatch(String source, String name, String kind, String rule, int die, int hope) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "helper").put("rule", rule);
        request.putObject("source").put("key", source).put("name", name);
        request.putObject("sources").putObject(source).putNull("expected").put("kind", kind).put("name", name);
        ArrayNode operations = request.putArray("operations");
        ObjectNode spend = operations.addObject().put("type", "spend").put("amount", 1).put("before", hope).put("after", hope - 1);
        spend.putObject("resource").putObject("resource").put("actor", "helper").put("track", "hope");
        operations.addObject().put("type", "helpAlly").put("source", source).put("die", die).put("ally", "ally");
        request.putArray("reports");
        return request;
    }

    /**
     * Task K1: v2 help rules help through the batch: the host gives the ally a v2 help effect with the die raised by the helper's v2
     * declarations (Epic Poetry's d10) and the helper's Experiences (Tactician), gives the v2 Love Guard's Evasion once per scene by
     * spending its counter, and posts v1's Help an Ally announcement instead of an action report.
     */
    @Test
    void v2HelpRulesHelpThroughTheBatchWithTheirDieEvasionAndAnnouncement() throws Exception {
        for (String id : List.of("helper", "ally")) {
            campaign.getActors().add(Campaign.Actor.builder().id(id).name(id).ownerId(playerId()).build());
            ObjectNode sheet = sageArcanaSheet(id.equals("helper") ? new String[]{"Tactician"} : new String[]{});
            sheet.withObject("/hope").put("on", 3);
            if (id.equals("helper")) {
                sheet.putArray("experiences").addObject().put("name", "Teamwork").put("mod", 2);
                sheet.withArray("features").add(liveSource("classes.json", "Epic Poetry", "epic-1"));
                ObjectNode armor = liveSource("armor.json", "Love Guard", "armor-1");
                armor.put("score", armor.path("armor").path("score").asInt());
                sheet.set("activeArmor", armor);
            }
            store.saveSheet(campaign.getId(), id, sheet.toString());
        }
        assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "helper")).path("activeArmor").path("automation").has("rules"),
                "The live Love Guard is v2");
        String cookie = cookie();
        var response = automationBatchHttp(cookie, helpBatch("armor-1", "Love Guard", "armor", "action-use", 6, 3));
        assertEquals(200, response.statusCode(), response.body());
        JsonNode helper = MAPPER.readTree(store.loadSheet(campaign.getId(), "helper"));
        JsonNode ally = MAPPER.readTree(store.loadSheet(campaign.getId(), "ally"));
        assertEquals(2, helper.path("hope").path("on").asInt());
        assertEquals(1, helper.path("automationState").path("sources").path("armor-1").path("counters").path("source").path("used").asInt(),
                "The Evasion spent the armor's use");
        JsonNode buff = ally.path("effects").get(0);
        assertEquals(10, helpBuffDie(buff), "Epic Poetry's helpDie raises the armor's d6");
        assertTrue(buff.toString().contains("Tactician: Teamwork (+2)"), buff.toString());
        for (JsonNode sheet : List.of(helper, ally))
            assertEquals(1, java.util.stream.StreamSupport.stream(sheet.path("effects").spliterator(), false)
                    .filter(effect -> "Helper".equals(effect.path("name").asText())).count());
        JsonNode announcement = store.historyTail(campaign.getId(), 10).stream()
                .filter(entry -> entry.path("helpAlly").isObject()).reduce((first, second) -> second).orElseThrow();
        assertEquals("Love Guard", announcement.path("helpAlly").path("feature").asText());
        assertEquals(10, announcement.path("helpAlly").path("die").asInt());
        assertEquals(1, announcement.path("helpAlly").path("hopeSpent").asInt());
        assertEquals(1, announcement.path("helpAlly").path("evasion").asInt());
        assertFalse(store.historyTail(campaign.getId(), 10).stream().anyMatch(entry -> entry.path("text").asText().startsWith("ACTION USED")),
                "A help rule posts the announcement instead of a report");

        response = automationBatchHttp(cookie, helpBatch("epic-1", "Epic Poetry", "feature", "action-help", 10, 2));
        assertEquals(200, response.statusCode(), response.body());
        helper = MAPPER.readTree(store.loadSheet(campaign.getId(), "helper"));
        ally = MAPPER.readTree(store.loadSheet(campaign.getId(), "ally"));
        assertEquals(1, helper.path("hope").path("on").asInt());
        assertEquals(1, java.util.stream.StreamSupport.stream(ally.path("effects").spliterator(), false)
                .filter(effect -> "Helper".equals(effect.path("name").asText())).count(), "The armor's Evasion is once per scene");
        announcement = store.historyTail(campaign.getId(), 10).stream()
                .filter(entry -> entry.path("helpAlly").isObject()).reduce((first, second) -> second).orElseThrow();
        assertEquals("Epic Poetry", announcement.path("helpAlly").path("feature").asText());
        assertFalse(announcement.path("helpAlly").has("evasion"));
        assertEquals(403, automationBatchHttp(cookie, helpBatch("epic-1", "Epic Poetry", "feature", "action-help", 12, 1)).statusCode(),
                "The rule's own die only");
    }

    /** Task K1: the helper and ally of the live (v2) help tests, the helper with the given live features at fixed instance IDs. */
    private void helpParty(String... features) throws Exception {
        for (String id : List.of("helper", "ally")) {
            campaign.getActors().add(Campaign.Actor.builder().id(id).name(id).ownerId(playerId()).build());
            ObjectNode sheet = sageArcanaSheet();
            sheet.put("name", id).withObject("/hope").put("on", 3);
            sheet.withObject("/proficiency").put("on", 1);
            if (id.equals("helper")) for (int i = 0; i < features.length; i++)
                sheet.withArray("features").add(liveSource("classes.json", features[i], "feature-" + i));
            store.saveSheet(campaign.getId(), id, sheet.toString());
        }
    }

    /** The stored automation-state record of a helper source (the batch's {@code expected}), or null. */
    private JsonNode helperRecord(String key) throws Exception {
        JsonNode record = MAPPER.readTree(store.loadSheet(campaign.getId(), "helper")).path("automationState").path("sources").path(key);
        return record.isMissingNode() ? null : record;
    }

    /**
     * Task K1: the v2 Eloquent helps without Hope by spending its once-per-session use, and the v2 Enchanted Aid helps only a
     * Spellcast action (its batch op and the host-built effect both carry spellcastOnly), as v1's help request did.
     */
    @Test
    void v2EloquentHelpsFreeOncePerSessionAndEnchantedAidHelpsOnlySpellcasts() throws Exception {
        helpParty("Eloquent", "Enchanted Aid");
        String cookie = cookie();
        ObjectNode eloquent = helpBatch("feature-0", "Eloquent", "feature", "action-help", 6, 3);
        ArrayNode operations = (ArrayNode) eloquent.path("operations");
        operations.set(0, MAPPER.createObjectNode().put("type", "use").put("source", "feature-0").put("counter", "source")
                .put("used", 1).put("max", 1).put("per", "session"));
        var response = automationBatchHttp(cookie, eloquent);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode helper = MAPPER.readTree(store.loadSheet(campaign.getId(), "helper"));
        assertEquals(3, helper.path("hope").path("on").asInt(), "Eloquent's help costs no Hope");
        assertEquals(1, helper.path("automationState").path("sources").path("feature-0").path("counters").path("source").path("used").asInt());
        JsonNode announcement = store.historyTail(campaign.getId(), 10).stream()
                .filter(entry -> entry.path("helpAlly").isObject()).reduce((first, second) -> second).orElseThrow();
        assertEquals(0, announcement.path("helpAlly").path("hopeSpent").asInt());
        assertTrue(announcement.path("text").asText().endsWith("(no Hope spent)."), announcement.toString());
        ((ObjectNode) eloquent.path("sources").path("feature-0")).set("expected", helperRecord("feature-0"));
        assertEquals(409, automationBatchHttp(cookie, eloquent).statusCode(), "Eloquent's use is once per session");

        ObjectNode aid = helpBatch("feature-1", "Enchanted Aid", "feature", "action-use", 8, 3);
        ((ObjectNode) aid.path("operations").get(1)).put("spellcastOnly", true);
        response = automationBatchHttp(cookie, aid);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode buff = MAPPER.readTree(store.loadSheet(campaign.getId(), "ally")).path("effects").get(1);
        assertEquals("spellcast", buff.path("automation").path("rules").get(0).path("trigger").path("on").asText());
        assertEquals(8, helpBuffDie(buff));
        announcement = store.historyTail(campaign.getId(), 10).stream()
                .filter(entry -> entry.path("helpAlly").isObject()).reduce((first, second) -> second).orElseThrow();
        assertTrue(announcement.path("helpAlly").path("spellcastOnly").asBoolean());
        assertTrue(announcement.path("text").asText().contains("on a Spellcast action"));
        ObjectNode plain = helpBatch("feature-1", "Enchanted Aid", "feature", "action-use", 8, 2);
        assertEquals(403, automationBatchHttp(cookie, plain).statusCode(), "The rule helps only a Spellcast action");
    }

    /**
     * Task K1: the v2 Enchanted Aid swaps an ally's Spellcast Duality dice once per long rest, independently of its help (which spends no
     * use), as v1's swap did.
     */
    @Test
    void v2EnchantedAidSwapsAnAllysSpellcastDiceOncePerLongRestBesideItsHelp() throws Exception {
        helpParty("Enchanted Aid");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            java.util.function.Supplier<JsonNode> spellcast = () -> {
                try {
                    JsonNode roll;
                    do {
                        ws.sendText("{\"type\":\"roll\",\"actorId\":\"ally\",\"source\":\"spellcast,action\",\"kind\":\"duality\",\"expression\":\"2d12\"}", true).join();
                        roll = inbox.next("roll");
                    } while (roll.path("rolls").path(0).equals(roll.path("rolls").path(1)));
                    return roll;
                } catch (Exception e) { throw new IllegalStateException(e); }
            };
            java.util.function.Function<JsonNode, ObjectNode> swap = roll -> {
                ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "helper").put("rule", "trigger-swap");
                request.putObject("source").put("key", "feature-0").put("name", "Enchanted Aid");
                try {
                    request.putObject("sources").putObject("feature-0").set("expected", helperRecord("feature-0"));
                } catch (Exception e) { throw new IllegalStateException(e); }
                ((ObjectNode) request.path("sources").path("feature-0")).put("kind", "feature").put("name", "Enchanted Aid");
                ArrayNode operations = request.putArray("operations");
                operations.addObject().put("type", "use").put("source", "feature-0").put("counter", "source").put("used", 1).put("max", 1).put("per", "longRest");
                operations.addObject().put("type", "dualityDice").put("source", "feature-0").put("operation", "swap");
                ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
                reference.set("rolls", roll.path("rolls").deepCopy());
                reference.set("total", roll.path("total").deepCopy());
                request.putArray("reports");
                return request;
            };
            // Only a Spellcast roll: an Agility action roll is refused, and refusing it spends nothing.
            ws.sendText("{\"type\":\"roll\",\"actorId\":\"ally\",\"source\":\"action,trait:Agility\",\"kind\":\"duality\",\"expression\":\"2d12\"}", true).join();
            JsonNode plain = inbox.next("roll");
            var refused = automationBatchHttp(cookie, swap.apply(plain));
            assertTrue(refused.statusCode() >= 400, refused.body());
            assertNull(helperRecord("feature-0"));
            JsonNode roll = spellcast.get();
            var response = automationBatchHttp(cookie, swap.apply(roll));
            assertEquals(200, response.statusCode(), response.body());
            JsonNode update = inbox.next("rollUpdate");
            assertEquals(roll.path("rolls").path(0), update.path("rolls").path(1));
            assertEquals(roll.path("rolls").path(1), update.path("rolls").path(0));
            assertEquals(roll.path("total"), update.path("total"));
            // The help spends no use, so it still works after the swap.
            ObjectNode help = withSpellcast(helpBatch("feature-0", "Enchanted Aid", "feature", "action-use", 8, 3));
            ((ObjectNode) help.path("sources").path("feature-0")).set("expected", helperRecord("feature-0"));
            response = automationBatchHttp(cookie, help);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(409, automationBatchHttp(cookie, swap.apply(spellcast.get())).statusCode(), "Once per long rest");
        } finally { ws.abort(); }
    }

    private static ObjectNode withSpellcast(ObjectNode batch) {
        ((ObjectNode) batch.path("operations").get(1)).put("spellcastOnly", true);
        return batch;
    }

    /**
     * Task K1: the ally's help option with a helper Experience commits after the send: the ally's Hope spend and the help effect's
     * removal apply to the ally's host sheet in one batch, as v1's transactional roll paid and consumed them.
     */
    @Test
    void theAllysHelpOptionPaysTheExperienceHopeAndRemovesTheHelpOnTheHost() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId(playerId()).build());
        ObjectNode sheet = sageArcanaSheet();
        sheet.withObject("/hope").put("on", 3);
        sheet.putArray("effects").add(HelpAllyRules.v2Effect("help-1", "helper", "Helper", 6, false,
                List.of(new HelpAllyRules.Experience("Teamwork", 2))));
        store.saveSheet(campaign.getId(), "ally", sheet.toString());
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "ally").put("rule", "help");
        request.putObject("source").put("key", "effect:help-1").put("name", "Help from Helper");
        request.putObject("sources").putObject("effect:help-1").putNull("expected").put("kind", "effect").put("name", "Help from Helper");
        ArrayNode operations = request.putArray("operations");
        ObjectNode spend = operations.addObject().put("type", "spend").put("amount", 1).put("before", 3).put("after", 2);
        spend.putObject("resource").putObject("resource").put("actor", "ally").put("track", "hope");
        operations.addObject().put("type", "removeEffect").put("holder", "ally").put("id", "help-1").put("key", "help-1").put("reason", "removed");
        request.putArray("reports");
        var response = automationBatchHttp(cookie(), request);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode ally = MAPPER.readTree(store.loadSheet(campaign.getId(), "ally"));
        assertEquals(2, ally.path("hope").path("on").asInt(), "The Experience costs the ally 1 Hope");
        assertTrue(ally.path("effects").isEmpty(), "The help is used up");
    }

    /**
     * Task K1: a roll with a v2 help is sent first through the ordinary roll path (no host request before it): it carries the helper
     * die, which the host pools with the roller's own advantage die (only the highest counts) and records as v1's roll did.
     */
    @Test
    void aV2HelpRollIsSentFirstAndPoolsTheHelperDie() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId(playerId()).build());
        ObjectNode sheet = sageArcanaSheet();
        sheet.putArray("effects").add(HelpAllyRules.v2Effect("help-1", "helper", "Helper", 8, false, List.of()));
        store.saveSheet(campaign.getId(), "ally", sheet.toString());
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            String help = "\"advantagePool\":{\"labels\":[\"Help from Helper\"],\"sourceKeys\":[\"effect:help-1\"]}";
            String contributions = "\"contributions\":[{\"label\":\"Hope die\",\"expression\":\"1d12\"},{\"label\":\"Fear die\",\"expression\":\"1d12\"},"
                    + "{\"label\":\"Advantage\",\"expression\":\"1d6\"},{\"label\":\"Agility\",\"expression\":\"3\"},"
                    + "{\"label\":\"Help from Helper\",\"expression\":\"1d8\"}]";
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12+1d6+3+1d8\",\"source\":\"action,trait:Agility,option:effect:help-1:help\","
                    + "\"actorId\":\"ally\"," + contributions + "," + help + "}", true).join();
            JsonNode roll = inbox.next("roll");
            JsonNode rolls = roll.path("rolls");
            int own = rolls.get(2).asInt(), helper = rolls.get(3).asInt();
            assertEquals(rolls.get(0).asInt() + rolls.get(1).asInt() + 3 + Math.max(own, helper), roll.path("total").asInt(), roll.toString());
            assertEquals(Math.max(own, helper), roll.path("helpAlly").path("highest").asInt());
            assertEquals("effect:help-1", roll.path("helpAlly").path("sourceKeys").get(0).asText());
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12+1d8\",\"source\":\"reaction\",\"actorId\":\"ally\","
                    + "\"contributions\":[{\"label\":\"Hope die\",\"expression\":\"1d12\"},{\"label\":\"Fear die\",\"expression\":\"1d12\"},"
                    + "{\"label\":\"Help from Helper\",\"expression\":\"1d8\"}]," + help + "}", true).join();
            assertTrue(inbox.next("error").path("message").asText().contains("never a reaction"));
        } finally {
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").join();
        }
    }

    @Test
    void rosterPingUpdatesOnlyWhenMateriallyDifferent() {
        assertFalse(OnlineSessionServer.rosterPingChanged(40, 59));
        assertTrue(OnlineSessionServer.rosterPingChanged(40, 60));
        assertTrue(OnlineSessionServer.rosterPingChanged(-1, 0));
        assertTrue(OnlineSessionServer.rosterPingChanged(0, -1));
    }

    @Test
    void emotesUseHostCharacterIdentityAndPersistWithWhisperRouting() throws Exception {
        Campaign.Actor first = Campaign.Actor.builder().id("mara").name("Mara").ownerId(playerId()).build();
        Campaign.Actor second = Campaign.Actor.builder().id("rook").name("Rook").ownerId(playerId()).build();
        campaign.getActors().add(first);
        campaign.getActors().add(second);
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        inbox.next("hello");
        try {
            ws.sendText("{\"type\":\"chat\",\"text\":\"Old name waves.\",\"emoteText\":\"waves.\"}", true).join();
            JsonNode publicEmote = inbox.next("chat");
            assertEquals("Mara waves.", publicEmote.path("text").asText());
            assertTrue(publicEmote.path("emote").asBoolean());
            assertTrue(store.historyTail(campaign.getId(), 20).stream()
                    .anyMatch(entry -> entry.path("id").equals(publicEmote.path("id")) && entry.path("emote").asBoolean()));
            first.setDisabled(true);
            ws.sendText("{\"type\":\"chat\",\"text\":\"Mara bows.\",\"emoteText\":\"bows.\",\"toId\":\"dm\",\"whisper\":true}", true).join();
            JsonNode privateEmote = inbox.next("chat");
            assertEquals("Rook bows.", privateEmote.path("text").asText());
            assertEquals("dm", privateEmote.path("toId").asText());
            assertTrue(privateEmote.path("emote").asBoolean());
            ws.sendText("{\"type\":\"chat\",\"text\":\"x\",\"emoteText\":\"  \"}", true).join();
            assertTrue(inbox.next("error").path("message").asText().contains("followed by an action"));
            second.setDisabled(true);
            ws.sendText("{\"type\":\"chat\",\"text\":\"x\",\"emoteText\":\"waves\"}", true).join();
            assertTrue(inbox.next("error").path("message").asText().contains("active character"));
        } finally {
            ws.abort();
        }
    }

    @Test
    void servesBundledItemArtworkToPlayerBrowsersWithoutExternalRequests() throws Exception {
        JsonNode entry = MAPPER.readTree(catalogs.resolve("items.json").toFile()).path("entries").get(0);
        String image = entry.path("image").asText();
        assertTrue(ItemArtwork.validPath(image));
        var response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + image))
                        .header("Cookie", cookie()).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        assertTrue(response.headers().firstValue("Content-Type").orElse("").contains("image/svg+xml"));
        try (var stream = ItemArtwork.resource(image).openStream()) {
            assertEquals(new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8), response.body());
        }
    }

    /**
     * A v1 DM effect instance as saved before task K6 (the host now creates v2 ones); the host keeps its v1 rules for it. Since
     * task Q2 a saved v1 instance that converts is hydrated as its v2 instance, so these v1-path tests add a trailing
     * mitigation preset, which keeps the instance on the v1 path (DmCustomEffects.v2Blocker) without changing its part IDs.
     */
    private void applyV1DmEffect(List<String> actorIds, ObjectNode definition) throws Exception {
        ObjectNode v1Only = definition.deepCopy();
        // Task L3: mitigation presets convert now, so a pair of damage modifiers differing only in their damage tag (which v2
        // cannot keep, DmCustomEffects.v2Blocker) keeps this instance on v1; these tests roll no damage.
        v1Only.withArray("parts").addObject().put("type", "roll").put("target", "magicdamage").put("value", 1);
        v1Only.withArray("parts").addObject().put("type", "roll").put("target", "spelldamage").put("value", 1);
        for (String id : actorIds) {
            ObjectNode sheet = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), id));
            ObjectNode effect = DmCustomEffects.createV1(v1Only);
            assertNotNull(DmCustomEffects.v2Blocker(effect));
            sheet.withArray("effects").add(effect);
            store.saveSheet(campaign.getId(), id, sheet.toString());
        }
    }

    /**
     * Task K6: the DM dialog creates a typed v2 instance; the host reads its uses through its use state, a plain roll of a
     * v2 DM effect's option is no longer refused as a v1 host-rolled option, and its options are not host options.
     */
    @Test
    void dmEffectsAreCreatedAsV2InstancesWhoseOptionsCommitAfterTheRoll() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("blessed").name("Blessed").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "blessed", sageArcanaSheet("Flight").toString());
        ObjectNode definition = MAPPER.createObjectNode().put("name", "Rally Die").put("kind", "buff").put("until", "scene").put("uses", 2);
        definition.putArray("parts").addObject().put("type", "option").put("target", "action").put("value", 0).put("dice", "1d6");
        server.applyDmEffect(List.of("blessed"), definition, false);
        JsonNode effect = server.dmEffects("blessed").get(0);
        assertEquals("Rally Die", effect.path("key").asText());
        assertTrue(effect.path("automation").path("rules").isArray());
        assertFalse(effect.has("dmUsesRemaining"));
        assertEquals(2, server.dmEffectUsesRemaining("blessed", effect.path("id").asText()));
        String cookie = cookie();
        ObjectNode body = MAPPER.createObjectNode().put("actorId", "blessed");
        ObjectNode roll = body.putObject("transactionalRoll").put("ref", "v2-rally").put("kind", "duality")
                .put("expression", "2d12+1d6").put("source", "action");
        roll.putArray("hostOptions").addObject().put("key", "effect:" + effect.path("id").asText()).put("id", "part-0");
        assertEquals(400, featureHttp(cookie, body).statusCode(), "a v2 DM option is not a host-rolled v1 option");
        Inbox inbox = new Inbox();
        WebSocket socket = connect(cookie, inbox);
        try {
            inbox.next("hello");
            socket.sendText("{\"type\":\"roll\",\"actorId\":\"blessed\",\"kind\":\"duality\",\"expression\":\"2d12+1d6\",\"source\":\"action,option:effect:"
                    + effect.path("id").asText() + ":part-0\"}", true).join();
            inbox.next("roll");
        } finally { socket.abort(); }
        assertEquals(2, server.dmEffectUsesRemaining("blessed", effect.path("id").asText()), "the use is spent by the option's own batch");
    }

    /**
     * Task Q2: a saved v1 DM effect that converts is hydrated as its v2 instance (same id, the remaining uses as the use state),
     * the browser loads that copy, and both a full save of it and a compact save of another field (which patches the raw v1 file)
     * pass the DM effect protection; the stored file converges to v2 on the save. An effect v2 cannot represent stays v1.
     */
    @Test
    void savedV1DmEffectsHydrateAsV2InstancesAndConvergeOnTheNextSave() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("blessed").name("Blessed").ownerId(playerId()).build());
        ObjectNode sheet = sageArcanaSheet("Flight");
        ObjectNode definition = MAPPER.createObjectNode().put("name", "Rally Die").put("kind", "buff").put("until", "scene").put("uses", 3);
        definition.putArray("parts").addObject().put("type", "option").put("target", "action").put("value", 0).put("dice", "1d6");
        ObjectNode v1 = DmCustomEffects.createV1(definition).put("dmUsesRemaining", 2);
        ObjectNode hex = MAPPER.createObjectNode().put("name", "Hex").put("kind", "debuff").put("until", "scene");
        hex.putArray("parts").addObject().put("type", "roll").put("target", "action").put("value", 0).put("dice", "-d6");
        ObjectNode blocked = DmCustomEffects.createV1(hex);
        sheet.withArray("effects").add(v1).add(blocked);
        store.saveSheet(campaign.getId(), "blessed", sheet.toString());
        String stored = store.loadSheet(campaign.getId(), "blessed");

        JsonNode effects = server.dmEffects("blessed");
        assertEquals(DmCustomEffects.toV2(v1), effects.get(0));
        assertEquals(blocked, effects.get(1), "penalty dice stay on the v1 path");
        assertEquals(2, server.dmEffectUsesRemaining("blessed", v1.path("id").asText()));
        assertEquals(3, DmCustomEffects.usesMax(effects.get(0)));
        assertEquals(stored, store.loadSheet(campaign.getId(), "blessed"), "hydration never writes the stored file");

        String cookie = cookie();
        JsonNode loaded = MAPPER.readTree(sheetRead(cookie, "blessed").body());
        assertEquals(effects.get(0), loaded.path("sheet").path("effects").get(0), "the browser loads the host's v2 instance");
        ObjectNode patch = MAPPER.createObjectNode();
        patch.putObject("fields").put("notes", "Compact save");
        patch.putArray("removed");
        var compact = patchSheet(cookie, "blessed", patch, loaded.path("version").asText());
        assertEquals(200, compact.statusCode(), compact.body());
        JsonNode saved = savedSheet("blessed");
        assertEquals(effects.get(0), saved.path("effects").get(0), "the stored file converges on the save");
        assertEquals(blocked, saved.path("effects").get(1));

        // A browser still holding the v1 copy (loaded before the conversion) saves the same instance, not a change.
        ObjectNode stale = (ObjectNode) saved.deepCopy();
        ((ArrayNode) stale.path("effects")).set(0, v1);
        stale.put("notes", "Stale save");
        var full = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/blessed"))
                .header("Cookie", cookie).PUT(HttpRequest.BodyPublishers.ofString(stale.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, full.statusCode(), full.body());
        assertEquals(effects.get(0), savedSheet("blessed").path("effects").get(0));
        // Converting again changes nothing (idempotent).
        ObjectNode again = (ObjectNode) savedSheet("blessed").deepCopy();
        assertEquals(0, DmCustomEffects.migrateStored(again));
        assertEquals(savedSheet("blessed"), again);
    }

    @Test
    void dmEffectRollUsesAreIndependentAndOnlyCommittedAfterAValidSelectedRoll() throws Exception {
        for (String id : List.of("rally-one", "rally-two")) {
            campaign.getActors().add(Campaign.Actor.builder().id(id).name(id).ownerId(playerId()).build());
            store.saveSheet(campaign.getId(), id, sageArcanaSheet("Flight").toString());
        }
        ObjectNode definition = MAPPER.createObjectNode().put("name", "Rally Die").put("kind", "buff")
                .put("until", "scene").put("uses", 1);
        definition.putArray("parts").addObject().put("type", "option").put("target", "action")
                .put("value", 0).put("dice", "1d6");
        applyV1DmEffect(List.of("rally-one", "rally-two"), definition);
        JsonNode first = server.dmEffects("rally-one").get(0);
        JsonNode second = server.dmEffects("rally-two").get(0);
        assertFalse(first.path("id").equals(second.path("id")));
        String cookie = cookie();
        ObjectNode body = MAPPER.createObjectNode().put("actorId", "rally-one");
        ObjectNode roll = body.putObject("transactionalRoll").put("ref", "rally-roll").put("kind", "duality")
                .put("expression", "2d12+1d6").put("source", "action");
        roll.putArray("hostOptions").addObject().put("key", "effect:" + first.path("id").asText()).put("id", "part-0");
        roll.putArray("contributions").addObject().put("label", "Hope die").put("expression", "1d12");
        roll.withArray("contributions").addObject().put("label", "Fear die").put("expression", "1d12");
        roll.withArray("contributions").addObject().put("label", "Rally Die").put("expression", "0+1d4");
        assertEquals(400, featureHttp(cookie, body).statusCode());
        assertEquals(1, server.dmEffects("rally-one").size());
        ((ObjectNode) roll.withArray("contributions").get(2)).put("expression", "0+1d6");
        var response = featureHttp(cookie, body);
        assertEquals(200, response.statusCode(), response.body());
        assertTrue(server.dmEffects("rally-one").isEmpty());
        assertEquals(1, server.dmEffects("rally-two").get(0).path("dmUsesRemaining").asInt());
        roll.put("ref", "rally-again");
        assertEquals(400, featureHttp(cookie, body).statusCode());
        assertEquals(1, server.dmEffects("rally-two").size());
    }

    @Test
    void dmEffectApplicationIsAtomicAndSceneExpiryIncludesDisabledCharacters() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("warded").name("Warded").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("unsaved").name("Unsaved").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "warded", sageArcanaSheet("Flight").toString());
        ObjectNode definition = MAPPER.createObjectNode().put("name", "Ward").put("kind", "buff").put("until", "scene");
        definition.putArray("parts").addObject().put("type", "stat").put("target", "evasion").put("value", 1);
        assertThrows(IllegalArgumentException.class,
                () -> server.applyDmEffect(List.of("warded", "unsaved"), definition, false));
        assertTrue(server.dmEffects("warded").isEmpty());
        server.applyDmEffect(List.of("warded"), definition, false);
        server.applyDmEffect(List.of("warded"), definition, false);
        assertEquals(2, server.dmEffects("warded").size());
        server.applyDmEffect(List.of("warded"), definition, true);
        assertEquals(1, server.dmEffects("warded").size());
        campaign.actor("warded").setDisabled(true);
        assertNull(server.endScene());
        assertTrue(server.dmEffects("warded").isEmpty());
    }

    @Test
    void dmResourceActionCostsAndSharedUsesAreCommittedOnlyOnSuccess() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("healer").name("Healer").ownerId(playerId()).build());
        ObjectNode sheet = sageArcanaSheet("Flight");
        sheet.withObject("/hope").put("on", 0);
        sheet.withObject("/stress").put("on", 2);
        store.saveSheet(campaign.getId(), "healer", sheet.toString());
        ObjectNode definition = MAPPER.createObjectNode().put("name", "Reserve").put("kind", "buff").put("uses", 1);
        definition.putArray("parts").addObject().put("type", "action").put("target", "stress").put("operation", "clear")
                .put("label", "Recover").put("value", 1).put("hopeCost", 1);
        applyV1DmEffect(List.of("healer"), definition);
        String id = server.dmEffects("healer").get(0).path("id").asText();
        ObjectNode body = MAPPER.createObjectNode().put("actorId", "healer").put("key", "effect:" + id).put("actionId", "part-0");
        String cookie = cookie();
        assertEquals(400, featureHttp(cookie, body).statusCode());
        assertEquals(1, server.dmEffects("healer").size());
        ObjectNode current = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "healer"));
        assertEquals(2, current.path("stress").path("on").asInt());
        current.withObject("/hope").put("on", 2);
        store.saveSheet(campaign.getId(), "healer", current.toString());
        var response = featureHttp(cookie, body);
        assertEquals(200, response.statusCode(), response.body());
        current = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "healer"));
        assertEquals(1, current.path("stress").path("on").asInt());
        assertEquals(1, current.path("hope").path("on").asInt());
        assertTrue(server.dmEffects("healer").isEmpty());
        assertEquals(400, featureHttp(cookie, body).statusCode());
    }

    @Test
    void dmEffectMatchingRollExpiryDoesNotConsumeOnOtherRollsOrTwiceForASelectedOption() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("roller").name("Roller").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "roller", sageArcanaSheet("Flight").toString());
        ObjectNode definition = MAPPER.createObjectNode().put("name", "Fleeting Blessing").put("kind", "buff")
                .put("uses", 2).put("consumeOn", "action");
        definition.putArray("parts").addObject().put("type", "option").put("target", "action").put("value", 1);
        applyV1DmEffect(List.of("roller"), definition);
        String id = server.dmEffects("roller").get(0).path("id").asText();
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket socket = connect(cookie, inbox);
        try {
            inbox.next("hello");
            socket.sendText("{\"type\":\"roll\",\"actorId\":\"roller\",\"kind\":\"duality\",\"expression\":\"2d12\",\"source\":\"reaction\"}", true).join();
            inbox.next("roll");
            assertEquals(2, server.dmEffects("roller").get(0).path("dmUsesRemaining").asInt());
            ObjectNode body = MAPPER.createObjectNode().put("actorId", "roller");
            ObjectNode roll = body.putObject("transactionalRoll").put("ref", "fleeting").put("kind", "duality")
                    .put("expression", "2d12+1").put("source", "action");
            roll.putArray("hostOptions").addObject().put("key", "effect:" + id).put("id", "part-0");
            roll.putArray("contributions").addObject().put("label", "Hope die").put("expression", "1d12");
            roll.withArray("contributions").addObject().put("label", "Fear die").put("expression", "1d12");
            roll.withArray("contributions").addObject().put("label", "Fleeting Blessing").put("expression", "1");
            var response = featureHttp(cookie, body);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(1, server.dmEffects("roller").get(0).path("dmUsesRemaining").asInt());
            socket.sendText("{\"type\":\"roll\",\"actorId\":\"roller\",\"kind\":\"duality\",\"expression\":\"2d12\",\"source\":\"action\"}", true).join();
            inbox.next("roll");
            inbox.next("roll");
            assertTrue(server.dmEffects("roller").isEmpty());
        } finally { socket.abort(); }
    }

    @Test
    void dmPenaltyDieIsValidatedAndRolledAsANegativeContribution() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("hexed").name("Hexed").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "hexed", sageArcanaSheet("Flight").toString());
        ObjectNode definition = MAPPER.createObjectNode().put("name", "Hex").put("kind", "debuff").put("uses", 1);
        definition.putArray("parts").addObject().put("type", "option").put("target", "action")
                .put("value", 0).put("dice", "-d6");
        definition.withArray("parts").addObject().put("type", "option").put("target", "action")
                .put("value", 0).put("dice", "-d6");
        server.applyDmEffect(List.of("hexed"), definition, false);
        String id = server.dmEffects("hexed").get(0).path("id").asText();
        ObjectNode body = MAPPER.createObjectNode().put("actorId", "hexed");
        ObjectNode roll = body.putObject("transactionalRoll").put("ref", "hex-roll").put("kind", "duality")
                .put("expression", "2d12-1d6").put("source", "action");
        roll.putArray("hostOptions").addObject().put("key", "effect:" + id).put("id", "part-0");
        roll.putArray("contributions").addObject().put("label", "Hope die").put("expression", "1d12");
        roll.withArray("contributions").addObject().put("label", "Fear die").put("expression", "1d12");
        roll.withArray("contributions").addObject().put("label", "Hex").put("expression", "0-1d6");
        roll.withArray("hostOptions").addObject().put("key", "effect:" + id).put("id", "part-1");
        String cookie = cookie();
        assertEquals(400, featureHttp(cookie, body).statusCode());
        assertEquals(1, server.dmEffects("hexed").get(0).path("dmUsesRemaining").asInt());
        roll.withArray("hostOptions").remove(1);
        var response = featureHttp(cookie, body);
        assertEquals(200, response.statusCode(), response.body());
        assertTrue(server.dmEffects("hexed").isEmpty());
    }

    @Test
    void demiplaneImportRequiresAnOwnedEnabledUncreatedActorAndRejectsArbitraryUrls() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("new").name("New").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("other").name("Other").ownerId("someone-else").build());
        String cookie = cookie();
        assertEquals(401, demiplaneRequest(null, "new", "{\"url\":\"https://localhost/\"}").statusCode());
        assertEquals(403, demiplaneRequest(cookie, "other", "{\"url\":\"https://localhost/\"}").statusCode());
        assertEquals(403, demiplaneRequest(cookie, "missing", "{\"url\":\"https://localhost/\"}").statusCode());
        campaign.actor("new").setDisabled(true);
        assertEquals(403, demiplaneRequest(cookie, "new", "{\"url\":\"https://localhost/\"}").statusCode());
        campaign.actor("new").setDisabled(false);
        store.saveSheet(campaign.getId(), "new", "{\"className\":\"Bard\",\"mancer\":{\"done\":true}}");
        assertEquals(409, demiplaneRequest(cookie, "new", "{\"url\":\"https://localhost/\"}").statusCode());
        store.saveSheet(campaign.getId(), "new", "{\"className\":\"\",\"mancer\":{\"done\":false}}");
        HttpResponse<String> rejected = demiplaneRequest(cookie, "new", "{\"url\":\"https://localhost/\"}");
        assertEquals(400, rejected.statusCode(), rejected.body());
        assertTrue(rejected.body().contains("app.demiplane.com"));
        assertEquals("no-store", rejected.headers().firstValue("Cache-Control").orElseThrow());
        assertEquals(400, demiplaneRequest(cookie, "new", "{}").statusCode());
        assertEquals(400, demiplaneRequest(cookie, "new", "{").statusCode());
        assertEquals(413, demiplaneRequest(cookie, "new", "{\"url\":\"" + "x".repeat(4096) + "\"}").statusCode());
        assertFalse(MAPPER.readTree(store.loadSheet(campaign.getId(), "new")).path("mancer").path("done").asBoolean());
        String grant = URI.create(server.dmSheetUrl("new")).getFragment();
        for (String id : List.of("new", "other")) {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/sheet/" + id + "/demiplane"))
                    .header("Authorization", "Bearer " + grant).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"url\":\"https://localhost/\"}"));
            assertEquals(id.equals("new") ? 400 : 403,
                    http.send(request.build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        }
    }

    @Test
    void demiplaneRecreatedSheetsPersistThroughNormalVersionChecksAndRenameTheActor() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("new").name("New actor").ownerId(playerId()).build());
        store.save(campaign);
        String cookie = cookie();
        String version = MAPPER.readTree(sheetRead(cookie, "new").body()).path("version").asText();
        ObjectNode imported = (ObjectNode) MAPPER.readTree("""
                {"name":"Imported hero","className":"Bard","subclass":"Wordsmith","ancestry":"Elf","community":"Slyborne",
                 "level":3,"mancer":{"done":true},"features":[],"heritage":[],"effects":[],"usage":{},
                 "loadout":[],"vault":[],"activeWeapons":[],"carriedWeapons":[],"carriedArmor":[],"inventory":[],
                 "hp":{"slots":8,"total":12,"on":2},"stress":{"slots":6,"total":12,"on":1},
                 "hope":{"slots":6,"total":6,"on":3},"armorTrack":{"slots":0,"total":12,"on":0},
                 "levelUps":[{"level":2,"advancements":[{"type":"traits","traits":["Presence","Instinct"]},
                  {"type":"card","card":"Book of Sitil"}],"card":"Book of Ava","experience":"Traveler"},
                  {"level":3,"advancements":[{"type":"hp"},{"type":"hp"}],"card":"Book of Norai"}]}
                """);
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/new"))
                .header("Cookie", cookie).header("Content-Type", "application/json").header("If-Match", version);
        HttpResponse<String> saved = http.send(request.PUT(HttpRequest.BodyPublishers.ofString(imported.toString())).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, saved.statusCode(), saved.body());
        assertEquals("Imported hero", campaign.actor("new").getName());
        JsonNode reopened = MAPPER.readTree(sheetRead(cookie, "new").body()).path("sheet");
        assertTrue(reopened.path("mancer").path("done").asBoolean());
        assertEquals(3, reopened.path("level").asInt());
        assertEquals(2, reopened.path("levelUps").size());
        assertEquals(8, reopened.path("hp").path("slots").asInt());
        assertEquals(409, http.send(request.PUT(HttpRequest.BodyPublishers.ofString(imported.toString())).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals("Imported hero", MAPPER.readTree(store.loadSheet(campaign.getId(), "new")).path("name").asText());
    }

    private HttpResponse<String> demiplaneRequest(String cookie, String actorId, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/" + actorId + "/demiplane"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        if (cookie != null) request.header("Cookie", cookie);
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void adversaryReactionPromptsAreClickableAndDoNotPublishDifficultyOrOutcome() throws Exception {
        Inbox inbox = new Inbox();
        Inbox otherInbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        WebSocket otherWs = connect(allyCookie("bob"), otherInbox);
        try {
            inbox.next("hello");
            otherInbox.next("hello");
            server.dmReactionPrompt("Agility");
            JsonNode prompt = inbox.next("chat");
            JsonNode otherPrompt = otherInbox.next("chat");
            assertEquals("Agility Reaction Roll", prompt.path("text").asText());
            assertEquals("Agility Reaction Roll", otherPrompt.path("text").asText());
            assertEquals("Agility", prompt.path("reactionPrompt").path("trait").asText());
            assertEquals("Agility", otherPrompt.path("reactionPrompt").path("trait").asText());
            assertFalse(prompt.has("difficulty"));
            assertFalse(prompt.has("outcome"));
            assertFalse(otherPrompt.has("difficulty"));
            assertFalse(otherPrompt.has("outcome"));
            assertThrows(IllegalArgumentException.class, () -> server.dmReactionPrompt("Luck"));
        } finally {
            ws.abort();
            otherWs.abort();
        }
    }

    @Test
    void chatActionReportsAreNegotiatedAttributedTransientAndNeverRevealPrivateWhispers() throws Exception {
        String alice = cookie(), bob = allyCookie("bob");
        Inbox first = new Inbox(), second = new Inbox();
        WebSocket a = connect(alice, first), b = connect(bob, second);
        try {
            assertTrue(first.next("hello").path("chatActionReports").asBoolean());
            assertTrue(second.next("hello").path("chatActionReports").asBoolean());
            a.sendText("{\"type\":\"roll\",\"expression\":\"2d12\"}", true).join();
            JsonNode roll = first.next("roll");
            second.next("roll");
            ObjectNode report = MAPPER.createObjectNode().put("type", "chatActions")
                    .put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            report.putArray("actions").addObject().put("label", "Gain 1 Hope").put("disabled", false).put("detail", "");
            report.put("playerId", "forged").put("name", "Forged");
            a.sendText(report.toString(), true).join();
            a.sendText("{\"type\":\"clockSync\",\"id\":1,\"clientSent\":0}", true).join();
            first.next("clockSync");
            ((ObjectNode) report.path("actions").get(0)).put("label", "Reroll");
            b.sendText(report.toString(), true).join();
            b.sendText("{\"type\":\"clockSync\",\"id\":2,\"clientSent\":0}", true).join();
            second.next("clockSync");
            var summary = server.dmHistory(10).getLast().path("dmActions");
            assertEquals(2, summary.size());
            assertEquals(playerId(), summary.get(0).path("playerId").asText());
            assertEquals("Alice", summary.get(0).path("name").asText());
            assertEquals("Reroll", summary.get(1).path("actions").get(0).path("label").asText());
            assertFalse(store.historyEntry(campaign.getId(), roll.path("id").asLong(), roll.path("ts").asLong()).has("dmActions"));
            assertFalse(first.messages.stream().anyMatch(m -> m.path("type").asText().equals("chatActions")));
            assertFalse(second.messages.stream().anyMatch(m -> m.path("type").asText().equals("chatActions")));

            a.sendText("{\"type\":\"chat\",\"text\":\"Private\",\"toId\":\"bob\"}", true).join();
            JsonNode whisper = first.next("chat");
            second.next("chat");
            int before = dmMessages.size();
            report.put("id", whisper.path("id").asLong()).put("ts", whisper.path("ts").asLong());
            a.sendText(report.toString(), true).join();
            a.sendText("{\"type\":\"clockSync\",\"id\":3,\"clientSent\":0}", true).join();
            first.next("clockSync");
            assertEquals(before, dmMessages.size(), "Player-to-player whispers and their controls stay private");
            server.dmChat("Only Alice", playerId());
            JsonNode dmWhisper = first.next("chat");
            report.put("id", dmWhisper.path("id").asLong()).put("ts", dmWhisper.path("ts").asLong());
            b.sendText(report.toString(), true).join();
            assertTrue(second.next("error").path("message").asText().contains("not visible"));
            report.put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            ((ObjectNode) report.path("actions").get(0)).put("label", "x".repeat(201));
            a.sendText(report.toString(), true).join();
            assertTrue(first.next("error").path("message").asText().contains("Invalid"));
            assertEquals(2, server.dmHistory(10).getFirst().path("dmActions").size());
            assertNull(server.dmDeleteMessage(roll.path("id").asLong(), roll.path("ts").asLong()));
            report.putArray("actions");
            a.sendText(report.toString(), true).join();
            a.sendText("{\"type\":\"clockSync\",\"id\":4,\"clientSent\":0}", true).join();
            first.next("clockSync");
            assertTrue(server.dmHistory(10).stream().noneMatch(m -> m.path("id").equals(roll.path("id"))));
            // A new connection starts with no stale controls from the disconnected browser.
            report.put("id", dmWhisper.path("id").asLong()).put("ts", dmWhisper.path("ts").asLong());
            report.putArray("actions").addObject().put("label", "Claim").put("disabled", false).put("detail", "");
            a.sendText(report.toString(), true).join();
            a.sendText("{\"type\":\"clockSync\",\"id\":5,\"clientSent\":0}", true).join();
            first.next("clockSync");
            assertEquals(1, server.dmHistory(10).getLast().path("dmActions").size());
            a.sendClose(WebSocket.NORMAL_CLOSURE, "done").join();
            b.sendClose(WebSocket.NORMAL_CLOSURE, "done").join();
            awaitConnections(0);
            Inbox reconnected = new Inbox();
            a = connect(alice, reconnected);
            reconnected.next("hello");
            assertTrue(server.dmHistory(10).getLast().path("dmActions").isEmpty());
        } finally { a.abort(); b.abort(); }
    }

    @Test
    void dreadOrdinaryDamageChatRetainsOwnedActorMarkerAndRejectsOtherActors() throws Exception {
        splendorActor("damaged");
        splendorActor("other");
        allyCookie("other-player");
        campaign.actor("other").setOwnerId("other-player");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            ObjectNode report = MAPPER.createObjectNode().put("type", "chat").put("actorId", "damaged")
                    .put("text", "Took physical damage.").put("incomingDamage", true);
            ws.sendText(report.toString(), true).join();
            JsonNode delivered = inbox.next("chat");
            assertEquals("damaged", delivered.path("actorId").asText());
            assertTrue(delivered.path("incomingDamage").asBoolean());
            report.put("actorId", "other");
            ws.sendText(report.toString(), true).join();
            assertFalse(inbox.next("error").path("message").asText().isBlank());
            report.put("actorId", "damaged").remove("incomingDamage");
            ws.sendText(report.toString(), true).join();
            assertFalse(inbox.next("chat").has("incomingDamage"));
        } finally { ws.abort(); }
    }

    @Test
    void dreadDarkArmyRequiresASuccessAndDireStrikeRemovesFearOnlyFromWeaponDamage() throws Exception {
        ObjectNode sheet = splendorActor("caster", "Dark Army", "Dire Strike");
        sheet.putArray("activeWeapons").addObject().put("name", "Sword").put("slot", "Primary")
                .put("damage", "d8").put("trait", "Strength").put("damageType", "phys");
        store.saveSheet(campaign.getId(), "caster", sheet.toString());
        campaign.setFear(3);
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            long seed = 0;
            while (true) {
                var random = new java.util.Random(seed);
                if (random.nextInt(12) != random.nextInt(12)) break;
                seed++;
            }
            diceSeed(seed);
            JsonNode failed = splendorRoll(ws, inbox, "caster", "Dark Army", "2d12-30");
            assertEquals(400, featureHttp(cookie, splendorRequest("caster", "Dark Army", "summon", failed)).statusCode());
            JsonNode cast = splendorRoll(ws, inbox, "caster", "Dark Army", "2d12+30");
            var response = featureHttp(cookie, splendorRequest("caster", "Dark Army", "summon", cast));
            assertEquals(200, response.statusCode(), response.body());
            ObjectNode summoned = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "caster"));
            assertEquals(8, summoned.path("resources").path("fiends").asInt());
            assertEquals("Dark Army", summoned.path("effects").path(0).path("name").asText());
            assertEquals(1, summoned.path("usage").path("card:Dark Army").path("used").asInt());
            assertEquals(400, featureHttp(cookie, splendorRequest("caster", "Dark Army", "summon", cast)).statusCode());
            summoned.withObject("/resources").put("fiends", 0);
            WitchEffects.normalize(summoned, null);
            assertTrue(summoned.path("effects").isEmpty());
            ObjectNode damage = MAPPER.createObjectNode().put("type", "roll").put("actorId", "caster")
                    .put("source", "damage").put("expression", "2d8").put("weapon", "Sword");
            ws.sendText(damage.toString(), true).join();
            JsonNode rolled = inbox.next("roll");
            response = featureHttp(cookie, splendorRequest("caster", "Dire Strike", "use", rolled));
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(2, campaign.getFear());
            assertEquals(5, MAPPER.readTree(store.loadSheet(campaign.getId(), "caster")).path("hope").path("on").asInt());
            assertEquals(400, featureHttp(cookie, splendorRequest("caster", "Dire Strike", "use", rolled)).statusCode());
        } finally { ws.abort(); }
    }

    /**
     * Task G3a: a converted Invisibility Potion effect ("Hidden until you deal damage", v2 ends on damage.dealt) ends when
     * its holder posts an ordinary weapon damage roll, as v1's commitRollOptions ended it once the roll was sent; its
     * own preserving option keeps one, an attack ends another on attack.made, and an action roll keeps the dealt one.
     */
    @Test
    void v2EffectEndConditionsRunWhenTheHolderPostsARoll() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("lurker").name("lurker").ownerId(playerId()).build());
        ObjectNode sheet = sageArcanaSheet();
        ArrayNode effects = sheet.putArray("effects");
        effects.add(MAPPER.readTree("{\"id\":\"inv\",\"key\":\"Invisible\",\"name\":\"Invisible\",\"kind\":\"buff\",\"until\":\"rest\","
                + "\"stacking\":\"replaceKey\",\"ends\":[{\"event\":\"damage.dealt\"}],\"source\":\"Invisibility Potion\",\"params\":{}}"));
        effects.add(MAPPER.readTree("{\"id\":\"glam\",\"key\":\"Glamour\",\"name\":\"Glamour\",\"kind\":\"buff\",\"until\":\"manual\","
                + "\"stacking\":\"replaceKey\",\"ends\":[{\"event\":\"damage.dealt\",\"unlessOption\":\"maintain\"}],\"params\":{}}"));
        effects.add(MAPPER.readTree("{\"id\":\"cloak\",\"key\":\"Cloaked\",\"name\":\"Cloaked\",\"kind\":\"buff\",\"until\":\"manual\","
                + "\"stacking\":\"replaceKey\",\"ends\":[{\"event\":\"attack.made\"}],\"params\":{}}"));
        store.saveSheet(campaign.getId(), "lurker", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        java.util.function.Supplier<List<String>> names = () -> {
            try {
                List<String> out = new ArrayList<>();
                for (JsonNode effect : MAPPER.readTree(store.loadSheet(campaign.getId(), "lurker")).path("effects")) out.add(effect.path("name").asText());
                return out;
            } catch (java.io.IOException e) { throw new IllegalStateException(e); }
        };
        try {
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12\",\"source\":\"action,trait:Presence\",\"actorId\":\"lurker\"}", true).join();
            inbox.next("roll");
            assertEquals(List.of("Invisible", "Glamour", "Cloaked"), names.get());
            ws.sendText("{\"type\":\"roll\",\"actorId\":\"lurker\",\"source\":\"damage,option:effect:glam:maintain\",\"expression\":\"1d8+2\",\"weapon\":\"Sword\"}", true).join();
            JsonNode damage = inbox.next("roll");
            assertEquals(List.of("Glamour", "Cloaked"), names.get());
            assertTrue(damage.path("featureRoll").path("consequence").asText().contains("Invisible ended."), damage.toString());
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12\",\"source\":\"action,attack\",\"actorId\":\"lurker\"}", true).join();
            inbox.next("roll");
            assertEquals(List.of("Glamour"), names.get());
            ws.sendText("{\"type\":\"roll\",\"actorId\":\"lurker\",\"source\":\"damage,magicdamage\",\"expression\":\"1d8\"}", true).join();
            inbox.next("roll");
            assertEquals(List.of(), names.get());
        } finally { ws.abort(); }
    }

    @Test
    void dreadImmediateDamageUsesSpellcastAndDarkfireChargesTheSelectedPositiveHope() throws Exception {
        ObjectNode sheet = splendorActor("dread", "Summon Horror", "Darkfire");
        String cookie = cookie();
        var response = featureHttp(cookie, splendorRequest("dread", "Summon Horror", "use", null));
        assertEquals(200, response.statusCode(), response.body());
        JsonNode horror = dmMessages.stream().filter(m -> m.path("source").asText().contains("featureAction:card:Summon Horror:use"))
                .findFirst().orElseThrow();
        int count = CharacterSheetRules.spellcastTotal(sheet, campaign);
        assertEquals(count + "d8+1", horror.path("expression").asText());
        assertEquals(count, horror.path("rolls").size());
        assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "dread")).path("stress").path("on").asInt());
        assertEquals(400, featureHttp(cookie, splendorRequest("dread", "Summon Horror", "use", null)).statusCode());
        ObjectNode fire = splendorRequest("dread", "Darkfire", "use", null).put("amount", 0);
        assertEquals(400, featureHttp(cookie, fire).statusCode());
        assertEquals(6, MAPPER.readTree(store.loadSheet(campaign.getId(), "dread")).path("hope").path("on").asInt());
        fire.put("amount", 3);
        response = featureHttp(cookie, fire);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode darkfire = dmMessages.stream().filter(m -> m.path("source").asText().contains("featureAction:card:Darkfire:use"))
                .findFirst().orElseThrow();
        assertEquals(count + "d8+6", darkfire.path("expression").asText());
        assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "dread")).path("hope").path("on").asInt());
    }

    @Test
    void dreadSiphonHealingIsBoundToDamageAndRemainsAvailableAfterItsLongRestUse() throws Exception {
        ObjectNode sheet = splendorActor("siphon", "Siphon Essence");
        sheet.withObject("/usage").putObject("card:Siphon Essence").put("used", 1).put("per", "longRest");
        store.saveSheet(campaign.getId(), "siphon", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            ObjectNode input = MAPPER.createObjectNode().put("type", "roll").put("actorId", "siphon")
                    .put("expression", "2d12+4").put("source", "damage,magicdamage,spelldamage");
            input.putObject("rollSource").put("name", "Siphon Essence").put("text", "").put("source", "Dread");
            ws.sendText(input.toString(), true).join();
            JsonNode roll = inbox.next("roll");
            ObjectNode heal = splendorRequest("siphon", "Siphon Essence", "heal", roll).put("amount", 2);
            var response = featureHttp(cookie, heal);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "siphon")).path("hp").path("on").asInt());
            assertEquals(400, featureHttp(cookie, heal).statusCode());
            input.withObject("/rollSource").put("name", "Another Spell");
            ws.sendText(input.toString(), true).join();
            heal.set("roll", splendorRequest("siphon", "Siphon Essence", "heal", inbox.next("roll")).path("roll"));
            assertEquals(400, featureHttp(cookie, heal).statusCode());
        } finally { ws.abort(); }
    }

    @Test
    void v2ChatRollConsequenceIsShownWithTheHostTotalLikeV1FeatureRolls() throws Exception {
        // Automation v2 (G2c): a chat roll's consequence is the line v1's host-rolled feature roll showed under the source's name.
        store.saveSheet(campaign.getId(), "siphon", splendorActor("siphon", "Troublemaker").toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            ObjectNode input = MAPPER.createObjectNode().put("type", "roll").put("actorId", "siphon").put("label", "Troublemaker")
                    .put("expression", "0+2d4kh1").put("source", "featureAction:card:Troublemaker:stress")
                    .put("consequence", "The target marks {result} Stress, equal to the highest d4 rolled.");
            input.putObject("rollSource").put("name", "Troublemaker").put("text", "").put("source", "Grace");
            ws.sendText(input.toString(), true).join();
            JsonNode roll = inbox.next("roll");
            assertEquals("Troublemaker", roll.path("featureRoll").path("name").asText());
            assertEquals(roll.path("total").asInt(), roll.path("featureRoll").path("result").asInt());
            assertEquals("The target marks " + roll.path("total").asInt() + " Stress, equal to the highest d4 rolled.",
                    roll.path("featureRoll").path("consequence").asText());
            input.put("consequence", "x".repeat(1001));
            ws.sendText(input.toString(), true).join();
            assertEquals("Invalid roll consequence.", inbox.next("error").path("message").asText());
        } finally { ws.abort(); }
    }

    @Test
    void dreadHideousRetributionPaysStressOnlyAfterItsReactionAndDamnationRollsSelectedStress() throws Exception {
        ObjectNode sheet = splendorActor("caster", "Hideous Retribution", "Damnation");
        sheet.putObject("proficiency").put("on", 2);
        store.saveSheet(campaign.getId(), "caster", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            ObjectNode input = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality").put("actorId", "caster")
                    .put("expression", "2d12+30").put("source", "reaction,spellcast,card:Hideous Retribution,featureAction:card:Hideous Retribution:reaction");
            ws.sendText(input.toString(), true).join();
            JsonNode reaction = inbox.next("roll");
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "caster")).path("stress").path("on").asInt());
            var response = featureHttp(cookie, splendorRequest("caster", "Hideous Retribution", "damage", reaction));
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "caster")).path("stress").path("on").asInt());
            JsonNode damage = dmMessages.stream().filter(m -> m.path("source").asText().contains("featureAction:card:Hideous Retribution:damage"))
                    .findFirst().orElseThrow();
            assertEquals("2d6", damage.path("expression").asText());
            inbox.next("roll");
            JsonNode cast = splendorRoll(ws, inbox, "caster", "Damnation", "2d12+30");
            response = featureHttp(cookie, splendorRequest("caster", "Damnation", "damage", cast).put("amount", 3));
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), "caster")).path("stress").path("on").asInt());
            assertTrue(dmMessages.stream().anyMatch(m -> m.path("expression").asText().equals("3d20")));
        } finally { ws.abort(); }
    }

    @Test
    void dreadVeilAndMistEndWithSceneAndMistAlsoEndsOnAnAction() throws Exception {
        splendorActor("caster", "Umbral Veil", "Spectral Mist");
        splendorActor("ally");
        String ally = allyCookie("mist-player");
        campaign.actor("ally").setOwnerId("mist-player");
        campaign.setFear(4);
        String cookie = cookie();
        var response = featureHttp(cookie, splendorRequest("caster", "Umbral Veil", "cast", null));
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), "caster")).path("resources").path("veil").asInt());
        assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "caster")).path("usage").path("card:Umbral Veil").path("used").asInt());
        assertEquals(400, featureHttp(cookie, splendorRequest("caster", "Umbral Veil", "cast", null)).statusCode());
        response = featureHttp(cookie, splendorRequest("caster", "Spectral Mist", "use", null));
        assertEquals(200, response.statusCode(), response.body());
        JsonNode message = dmMessages.stream().filter(m -> m.path("actionBenefits").isObject()).findFirst().orElseThrow();
        ObjectNode claim = splendorRequest("ally", "Spectral Mist", "claim", message).put("benefitId", "mist");
        var claimed = featureHttp(ally, claim);
        assertEquals(200, claimed.statusCode(), claimed.body());
        assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "ally")).path("effects").path(0).path("endOnAction").asBoolean());
        Inbox inbox = new Inbox();
        WebSocket ws = connect(ally, inbox);
        try {
            splendorRoll(ws, inbox, "ally", "Spectral Mist", "2d12");
            assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "ally")).path("effects").isEmpty());
            assertNull(server.endScene());
            JsonNode ended = MAPPER.readTree(store.loadSheet(campaign.getId(), "caster"));
            assertEquals(0, ended.path("resources").path("veil").asInt());
            assertTrue(ended.path("effects").isEmpty());
        } finally { ws.abort(); }
    }

    @Test
    void dreadInvokeTormentAttributesTheAddedTotalWithoutRerollingDice() throws Exception {
        splendorActor("torment", "Invoke Torment");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            ObjectNode input = MAPPER.createObjectNode().put("type", "roll").put("actorId", "torment")
                    .put("source", "damage").put("expression", "(2d6+3+0)*2");
            var parts = input.putArray("contributions");
            parts.addObject().put("label", "Weapon").put("expression", "(2d6+3)*2");
            parts.addObject().put("label", "Invoke Torment: target has full Stress").put("expression", "(0)*2");
            for (JsonNode part : parts) ((ObjectNode) part).putArray("notes").addObject()
                    .put("label", "Invoke Torment: target has full Stress").put("impact", "Double the rolled damage total");
            ws.sendText(input.toString(), true).join();
            JsonNode roll = inbox.next("roll");
            assertEquals(2, roll.path("rolls").size());
            assertEquals(2, roll.path("breakdown").size());
            int base = roll.path("breakdown").path(0).path("total").asInt();
            assertEquals("Invoke Torment", roll.path("breakdown").path(1).path("label").asText());
            assertEquals(base, roll.path("breakdown").path(1).path("total").asInt());
            assertEquals(base * 2, roll.path("total").asInt());
        } finally { ws.abort(); }
    }

    private ObjectNode splendorActor(String id, String... cards) throws Exception {
        compendiumDir = catalogs;
        campaign.getActors().add(Campaign.Actor.builder().id(id).name(id).ownerId(playerId()).build());
        ObjectNode sheet = sageArcanaSheet(cards);
        sheet.withObject("/hp").put("on", 3);
        sheet.withObject("/stress").put("on", 0);
        sheet.withObject("/hope").put("on", 6);
        store.saveSheet(campaign.getId(), id, sheet.toString());
        return sheet;
    }

    private ObjectNode splendorRequest(String actor, String card, String action, JsonNode roll) {
        ObjectNode request = MAPPER.createObjectNode().put("actorId", actor).put("key", "card:" + card).put("actionId", action);
        if (roll != null) request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
        return request;
    }

    private JsonNode splendorRoll(WebSocket ws, Inbox inbox, String actor, String card, String expression) throws Exception {
        ObjectNode input = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality").put("actorId", actor)
                .put("expression", expression).put("source", "action,spellcast,card:" + card).put("difficulty", 16);
        ws.sendText(input.toString(), true).join();
        return inbox.next("roll");
    }

    @Test
    void splendorHealingHandsUsesActualSuccessAndTargetLongRestLock() throws Exception {
        splendorActor("healer", "Healing Hands");
        splendorActor("patient");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            JsonNode roll = splendorRoll(ws, inbox, "healer", "Healing Hands", "2d12+30");
            ObjectNode request = splendorRequest("healer", "Healing Hands", "hp", roll).put("choiceId", "hp")
                    .put("targetActorId", "healer");
            assertEquals(400, featureHttp(cookie, request).statusCode());
            request.put("targetActorId", "patient");
            var response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            JsonNode patient = MAPPER.readTree(store.loadSheet(campaign.getId(), "patient"));
            assertEquals(1, patient.path("hp").path("on").asInt());
            assertEquals("longRest", patient.path("effects").path(0).path("until").asText());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "healer")).path("stress").path("on").asInt());
            assertEquals(400, featureHttp(cookie, request).statusCode(), "A roll cannot be replayed.");
            JsonNode second = splendorRoll(ws, inbox, "healer", "Healing Hands", "2d12+30");
            request.set("roll", splendorRequest("healer", "Healing Hands", "hp", second).path("roll"));
            assertEquals(400, featureHttp(cookie, request).statusCode(), "Another cast must respect the target lock.");
            ObjectNode rested = (ObjectNode) patient.deepCopy();
            rested.put("longRestRevision", 1);
            store.saveSheet(campaign.getId(), "patient", rested.toString());
            ObjectNode saved = rested.deepCopy();
            saved.putArray("effects");
            SplendorActions.preserveSave(saved, (ObjectNode) patient);
            assertTrue(saved.path("effects").isEmpty(), "Only the target's long rest clears the restriction.");
        } finally { ws.abort(); }
    }

    @Test
    void splendorSalvationAllocationsAreAtomicAndBoundedByStressAndWounds() throws Exception {
        splendorActor("beam", "Salvation Beam");
        splendorActor("first");
        splendorActor("second");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            JsonNode roll = splendorRoll(ws, inbox, "beam", "Salvation Beam", "2d12+30");
            ObjectNode request = splendorRequest("beam", "Salvation Beam", "heal", roll);
            var allocations = request.putArray("allocations");
            allocations.addObject().put("actorId", "first").put("amount", 2);
            allocations.addObject().put("actorId", "second").put("amount", 4);
            assertEquals(400, featureHttp(cookie, request).statusCode());
            assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "first")).path("hp").path("on").asInt());
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "beam")).path("stress").path("on").asInt());
            ((ObjectNode) allocations.path(1)).put("amount", 1);
            var response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "first")).path("hp").path("on").asInt());
            assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "second")).path("hp").path("on").asInt());
            assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "beam")).path("stress").path("on").asInt());
            assertEquals(400, featureHttp(cookie, request).statusCode());
        } finally { ws.abort(); }
    }

    /** Task K7 (the R2 carried item): a live (v1) Invigoration lists and restores a spent use of a live v2 source, kept in its counters. */
    @Test
    void splendorInvigorationRestoresASpentUseOfALiveV2SourcesCounter() throws Exception {
        splendorActor("invigorator", "Invigoration");
        ObjectNode target = splendorActor("limited", "Second Wind");
        String key = null;
        for (JsonNode card : target.withArray("loadout"))
            if ("Second Wind".equals(card.path("name").asText())) {
                if (!card.path("instanceId").isTextual()) ((ObjectNode) card).put("instanceId", "card-wind");
                key = card.path("instanceId").asText();
            }
        ObjectNode record = target.putObject("automationState").put("version", 1).putObject("sources").putObject(key);
        record.putObject("source").put("kind", "card").put("name", "Second Wind");
        record.putObject("counters").putObject("source").put("used", 1).put("per", "rest");
        store.saveSheet(campaign.getId(), "limited", target.toString());
        String cookie = cookie();
        var choices = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/splendor/invigorator"))
                .header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, choices.statusCode(), choices.body());
        JsonNode features = MAPPER.readTree(choices.body()).path("features");
        String restoreKey = "v2:" + key + "/source";
        JsonNode listed = null;
        for (JsonNode feature : features) if (restoreKey.equals(feature.path("key").asText())) listed = feature;
        assertNotNull(listed, features.toString());
        assertEquals("Second Wind", listed.path("name").asText());
        assertEquals(1, listed.path("used").asInt());
        assertEquals(1, listed.path("max").asInt());
        long seed = 0;
        while (new java.util.Random(seed).nextInt(6) != 5) seed++;
        diceSeed(seed);
        var response = featureHttp(cookie, splendorRequest("invigorator", "Invigoration", "restore", null).put("amount", 1));
        assertEquals(200, response.statusCode(), response.body());
        JsonNode rolled = dmMessages.stream().filter(m -> m.path("source").asText().equals("featureAction:card:Invigoration:restore"))
                .findFirst().orElseThrow();
        ObjectNode request = splendorRequest("invigorator", "Invigoration", "restore-use", rolled)
                .put("restoreActorId", "limited").put("restoreKey", restoreKey);
        response = featureHttp(cookie, request);
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "limited")).path("automationState").path("sources").path(key)
                .path("counters").path("source").path("used").asInt());
        assertEquals(400, featureHttp(cookie, request).statusCode());
    }

    @Test
    void splendorInvigorationOffersSpentUsesAndRestoresExactlyOneFromHostDice() throws Exception {
        ObjectNode source = splendorActor("invigorator", "Invigoration");
        ObjectNode target = splendorActor("limited", "Second Wind");
        target.withObject("/usage").withObject("/card:Second Wind").put("used", 2).put("per", "rest");
        store.saveSheet(campaign.getId(), "limited", target.toString());
        String cookie = cookie();
        var choices = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/splendor/invigorator"))
                .header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, choices.statusCode(), choices.body());
        JsonNode candidates = MAPPER.readTree(choices.body());
        assertEquals(1, candidates.path("features").size());
        assertEquals("card:Second Wind", candidates.path("features").path(0).path("key").asText());
        assertEquals(1, candidates.path("allies").size());
        assertFalse(candidates.toString().contains("traits"));
        long seed = 0;
        while (new java.util.Random(seed).nextInt(6) != 5) seed++;
        diceSeed(seed);
        var response = featureHttp(cookie, splendorRequest("invigorator", "Invigoration", "restore", null).put("amount", 1));
        assertEquals(200, response.statusCode(), response.body());
        JsonNode rolled = dmMessages.stream().filter(m -> m.path("source").asText().equals("featureAction:card:Invigoration:restore"))
                .findFirst().orElseThrow();
        assertEquals(6, rolled.path("rolls").path(0).asInt());
        assertEquals(5, MAPPER.readTree(store.loadSheet(campaign.getId(), "invigorator")).path("hope").path("on").asInt());
        ObjectNode request = splendorRequest("invigorator", "Invigoration", "restore-use", rolled)
                .put("restoreActorId", "limited").put("restoreKey", "card:Second Wind");
        response = featureHttp(cookie, request);
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "limited")).path("usage").path("card:Second Wind").path("used").asInt());
        assertEquals(400, featureHttp(cookie, request).statusCode());
        assertEquals(source.path("hp"), MAPPER.readTree(store.loadSheet(campaign.getId(), "invigorator")).path("hp"));
    }

    @Test
    void splendorResurrectionVaultsPermanently() throws Exception {
        splendorActor("sun", "Resurrection");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            // Stunning Sunlight (task K3) is v2: see splendorSunlightV1HostRollsBothDamageCasesAndMatchesTheK3Fixture and AutomationBatchK3Test.
            JsonNode roll = splendorRoll(ws, inbox, "sun", "Resurrection", "2d12+30");
            diceSeed(0);
            var response = featureHttp(cookie, splendorRequest("sun", "Resurrection", "resurrect", roll));
            assertEquals(200, response.statusCode(), response.body());
            ObjectNode saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "sun"));
            assertTrue(saved.path("resurrectionVaulted").asBoolean());
            assertTrue(saved.path("vault").path(0).path("permanentlyVaulted").asBoolean());
            ObjectNode attempted = saved.deepCopy();
            attempted.withArray("loadout").add(attempted.withArray("vault").remove(0));
            attempted.remove("resurrectionVaulted");
            SplendorActions.preserveSave(attempted, saved);
            assertEquals(0, attempted.path("loadout").size());
            assertTrue(attempted.path("vault").path(0).path("permanentlyVaulted").asBoolean());
        } finally { ws.abort(); }
    }

    /**
     * Task K3: v1's real host path ({@code resolveSplendorAction}, kind sunlight) on the Hope amounts of
     * {@code k3-sunlight-batches.json}, whose browser test runs the converted v2 trigger: the same Hope is paid, and the damage the host
     * reports is 3d20+3 and 4d20+5 of the faces it lists. v1's dice are the host's own, so the faces are checked for shape, not value.
     */
    @Test
    void splendorSunlightV1HostRollsBothDamageCasesAndMatchesTheK3Fixture() throws Exception {
        JsonNode scenarios = MAPPER.readTree(Path.of("src/test/resources/daggerheart/automation-v2/k3-sunlight-batches.json").toFile());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            int n = 0;
            for (JsonNode scenario : scenarios) {
                String name = scenario.path("name").asText();
                String id = "sun-" + n++;
                ObjectNode sheet = splendorActor(id, "Stunning Sunlight");
                sheet.withObject("/hope").put("on", scenario.path("v1").path("hope").asInt());
                store.saveSheet(campaign.getId(), id, sheet.toString());
                dmMessages.clear();
                JsonNode roll = splendorRoll(ws, inbox, id, "Stunning Sunlight", "2d12+30");
                var response = featureHttp(cookie, splendorRequest(id, "Stunning Sunlight", "damage", roll)
                        .put("amount", scenario.path("v1").path("amount").asInt()));
                assertEquals(200, response.statusCode(), name + ": " + response.body());
                assertEquals(scenario.path("expected").path("hopeOn").asInt(),
                        MAPPER.readTree(store.loadSheet(campaign.getId(), id)).path("hope").path("on").asInt(), name + ": Hope");
                String text = dmMessages.stream().map(m -> m.path("text").asText()).filter(t -> t.contains("3d20+3")).findFirst().orElseThrow();
                var success = java.util.regex.Pattern.compile("3d20\\+3 \\[(.*?)\\] \\+ 3 = (\\d+) magic damage").matcher(text);
                var failure = java.util.regex.Pattern.compile("4d20\\+5 \\[(.*?)\\] \\+ 5 = (\\d+) magic damage; temporarily Stunned").matcher(text);
                assertTrue(success.find() && failure.find(), name + ": " + text);
                assertEquals(3, success.group(1).split(", ").length);
                assertEquals(4, failure.group(1).split(", ").length);
                assertEquals(java.util.Arrays.stream(success.group(1).split(", ")).mapToInt(Integer::parseInt).sum() + 3, Integer.parseInt(success.group(2)));
                assertEquals(java.util.Arrays.stream(failure.group(1).split(", ")).mapToInt(Integer::parseInt).sum() + 5, Integer.parseInt(failure.group(2)));
            }
        } finally { ws.abort(); }
    }

    @Test
    void splendorSecondWindSharesCardAndAttackLimitAndOnlyHopeCanTargetAllies() throws Exception {
        splendorActor("wind", "Second Wind");
        splendorActor("wind-ally");
        String cookie = cookie();
        ObjectNode card = splendorRequest("wind", "Second Wind", "use", null).put("choiceId", "hp");
        var response = featureHttp(cookie, card);
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "wind")).path("hp").path("on").asInt());
        assertEquals(400, featureHttp(cookie, card).statusCode());
        ObjectNode reset = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "wind"));
        reset.withObject("/usage").withObject("/card:Second Wind").put("used", 0);
        store.saveSheet(campaign.getId(), "wind", reset.toString());
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            long seed = 0;
            while (true) {
                var random = new java.util.Random(seed);
                if (random.nextInt(12) > random.nextInt(12)) break;
                seed++;
            }
            diceSeed(seed);
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12+30\",\"difficulty\":16,\"source\":\"action,attack\",\"actorId\":\"wind\"}", true).join();
            JsonNode roll = inbox.next("roll");
            ObjectNode request = splendorRequest("wind", "Second Wind", "use", roll).put("choiceId", "hp").put("targetActorId", "wind-ally");
            response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "wind-ally")).path("hp").path("on").asInt());
            assertEquals(400, featureHttp(cookie, request).statusCode());
            assertEquals(400, featureHttp(cookie, card).statusCode());
        } finally { ws.abort(); }
    }

    @Test
    void splendorSecondWindReportsAllyStressInTitleCase() throws Exception {
        splendorActor("wind", "Second Wind");
        ObjectNode ally = splendorActor("wind-ally");
        ally.withObject("/stress").put("on", 4);
        store.saveSheet(campaign.getId(), "wind-ally", ally.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            long seed = 0;
            while (true) {
                var random = new java.util.Random(seed);
                if (random.nextInt(12) > random.nextInt(12)) break;
                seed++;
            }
            diceSeed(seed);
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12+30\",\"difficulty\":16,\"source\":\"action,attack\",\"actorId\":\"wind\"}", true).join();
            JsonNode roll = inbox.next("roll");
            var response = featureHttp(cookie, splendorRequest("wind", "Second Wind", "use", roll)
                    .put("choiceId", "stress").put("targetActorId", "wind-ally"));
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "wind-ally")).path("stress").path("on").asInt());
            assertTrue(dmMessages.stream().anyMatch(message -> message.toString().contains("wind-ally: cleared 3 Stress.")));
            assertFalse(dmMessages.stream().anyMatch(message -> message.toString().contains("STRESS")));
        } finally { ws.abort(); }
    }

    @Test
    void splendorSecondWindAcceptsHiddenDifficultyButRejectsKnownFailedAttack() throws Exception {
        splendorActor("hidden-wind", "Second Wind");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            long seed = 0;
            while (true) {
                var random = new java.util.Random(seed);
                if (random.nextInt(12) != random.nextInt(12)) break;
                seed++;
            }
            diceSeed(seed);
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12\",\"difficulty\":100,\"source\":\"action,attack\",\"actorId\":\"hidden-wind\"}", true).join();
            JsonNode failed = inbox.next("roll");
            ObjectNode request = splendorRequest("hidden-wind", "Second Wind", "use", failed).put("choiceId", "hp");
            assertEquals(400, featureHttp(cookie, request).statusCode());
            assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "hidden-wind")).path("hp").path("on").asInt());
            diceSeed(seed);
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12\",\"source\":\"action,attack\",\"actorId\":\"hidden-wind\"}", true).join();
            JsonNode hidden = inbox.next("roll");
            assertFalse(hidden.has("difficulty"));
            request.set("roll", splendorRequest("hidden-wind", "Second Wind", "use", hidden).path("roll"));
            var response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "hidden-wind")).path("hp").path("on").asInt());
            assertEquals(400, featureHttp(cookie, request).statusCode());
        } finally { ws.abort(); }
    }

    @Test
    void splendorReassuranceRerollsOtherPlayersDiceOnHostAndPreservesModifiers() throws Exception {
        splendorActor("support", "Reassurance");
        splendorActor("support-ally");
        String ally = allyCookie("reassured-player");
        campaign.actor("support-ally").setOwnerId("reassured-player");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(ally, inbox);
        try {
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12+7\",\"difficulty\":16,\"source\":\"action,attack\",\"actorId\":\"support-ally\"}", true).join();
            JsonNode roll = inbox.next("roll");
            ObjectNode request = splendorRequest("support", "Reassurance", "use", roll);
            var response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            JsonNode updated = dmMessages.stream().filter(m -> m.path("type").asText().equals("rollUpdate")).findFirst().orElseThrow();
            assertEquals(7, updated.path("total").asInt() - updated.path("rolls").path(0).asInt() - updated.path("rolls").path(1).asInt());
            JsonNode persisted = store.historyEntry(campaign.getId(), roll.path("id").asLong(), roll.path("ts").asLong());
            assertEquals(16, persisted.path("difficulty").asInt());
            assertEquals("support-ally", persisted.path("actorId").asText());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "support")).path("usage").path("card:Reassurance").path("used").asInt());
            assertEquals(400, featureHttp(cookie, request).statusCode());
        } finally { ws.abort(); }
    }

    /** Task K8: a v2 batch of the live (v2) card {@code card}, whose loadout row the test names {@code instance}. */
    private ObjectNode k8Batch(String actor, String instance, String name, String kind, String rule, JsonNode roll) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", actor).put("rule", rule).put("label", name);
        request.putObject("source").put("key", instance).put("name", name);
        request.putObject("sources").putObject(instance).putNull("expected").put("kind", kind).put("name", name);
        request.putArray("operations");
        if (roll != null) {
            ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            reference.set("rolls", roll.path("rolls").deepCopy());
            reference.set("total", roll.path("total").deepCopy());
        }
        return request;
    }

    /** Task K8: the live sheet of {@code id} with its first loadout card named {@code instance}. */
    private ObjectNode k8Card(String id, String instance) throws Exception {
        ObjectNode sheet = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), id));
        ObjectNode card = (ObjectNode) sheet.path("loadout").path(0);
        assertTrue(card.path("automation").has("rules"), card.path("name").asText() + " ships as v2");
        card.put("instanceId", instance);
        store.saveSheet(campaign.getId(), id, sheet.toString());
        return sheet;
    }

    /**
     * Task K8: the live Resurrection is v2 (the v1 test above is pinned to the v1 catalog): after its successful Spellcast roll the sheet
     * rolls the d6 and, on 5 or lower, its batch moves the card to the vault for good. The card's mark keeps it vaulted against a stale
     * save, as v1's resurrectionVaulted flag did.
     */
    @Test
    void liveV2ResurrectionVaultsItsCardForGoodThroughTheBatch() throws Exception {
        splendorActor("sun", "Resurrection");
        k8Card("sun", "res-card");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            JsonNode roll = splendorRoll(ws, inbox, "sun", "Resurrection", "2d12+30");
            ObjectNode request = k8Batch("sun", "res-card", "Resurrection", "card", "trigger-resurrect", roll);
            request.withArray("operations").addObject().put("type", "report").put("source", "res-card").put("text", "Resurrection d6: 3.");
            request.withArray("operations").addObject().put("type", "moveCard").put("source", "res-card").put("operation", "vault")
                    .put("card", "Resurrection").put("at", 0).put("own", true).put("permanent", true).put("locked", true);
            var response = automationBatchHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            ObjectNode saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "sun"));
            assertEquals(0, saved.path("loadout").size());
            assertTrue(saved.path("vault").path(0).path("permanentlyVaulted").asBoolean());
            ObjectNode attempted = saved.deepCopy();
            attempted.withArray("loadout").add(attempted.withArray("vault").remove(0));
            SplendorActions.preserveSave(attempted, saved);
            assertEquals(0, attempted.path("loadout").size());
            assertTrue(attempted.path("vault").path(0).path("permanentlyVaulted").asBoolean());
            // The rule reacts to the roll once (v1: the card is vaulted, its action unavailable).
            assertEquals(409, automationBatchHttp(cookie, request).statusCode());
        } finally { ws.abort(); }
    }

    /**
     * Task K8: the live Reassurance is v2 (audience otherPlayer, v1 otherPlayerOnly): the host refuses a roll another character of the
     * same player posted, rerolls both Duality dice of another player's roll keeping its modifier and difficulty, and spends the use.
     */
    @Test
    void liveV2ReassuranceRerollsAnotherPlayersRollAndRefusesItsOwnPlayers() throws Exception {
        splendorActor("support", "Reassurance");
        k8Card("support", "reassure");
        splendorActor("support-twin");
        splendorActor("support-ally");
        String ally = allyCookie("reassured-player");
        campaign.actor("support-ally").setOwnerId("reassured-player");
        String cookie = cookie();
        Inbox own = new Inbox();
        WebSocket ownWs = connect(cookie, own);
        Inbox inbox = new Inbox();
        WebSocket ws = connect(ally, inbox);
        try {
            ownWs.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12+7\",\"difficulty\":16,\"source\":\"action\",\"actorId\":\"support-twin\"}", true).join();
            JsonNode twin = own.next("roll");
            ObjectNode refused = k8Batch("support", "reassure", "Reassurance", "card", "trigger-use", twin);
            refused.withArray("operations").addObject().put("type", "use").put("source", "reassure").put("counter", "source")
                    .put("used", 1).put("max", 1).put("per", "rest");
            refused.withArray("operations").addObject().put("type", "dualityDice").put("source", "reassure").put("operation", "reroll").put("die", "duality");
            var response = automationBatchHttp(cookie, refused);
            assertEquals(403, response.statusCode(), response.body());
            assertTrue(response.body().contains("another player's roll"), response.body());

            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12+7\",\"difficulty\":16,\"source\":\"action,attack\",\"actorId\":\"support-ally\"}", true).join();
            JsonNode roll = inbox.next("roll");
            // The ally's client also saw the twin's roll in chat.
            while (!"support-ally".equals(roll.path("actorId").asText())) roll = inbox.next("roll");
            ObjectNode request = k8Batch("support", "reassure", "Reassurance", "card", "trigger-use", roll);
            request.set("operations", refused.path("operations").deepCopy());
            dmMessages.clear();
            response = automationBatchHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            JsonNode updated = dmMessages.stream().filter(m -> m.path("type").asText().equals("rollUpdate")).findFirst().orElseThrow();
            assertEquals(7, updated.path("total").asInt() - updated.path("rolls").path(0).asInt() - updated.path("rolls").path(1).asInt());
            JsonNode persisted = store.historyEntry(campaign.getId(), roll.path("id").asLong(), roll.path("ts").asLong());
            assertEquals(16, persisted.path("difficulty").asInt());
            assertEquals("support-ally", persisted.path("actorId").asText());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "support")).path("automationState").path("sources")
                    .path("reassure").path("counters").path("source").path("used").asInt());
            assertEquals(409, automationBatchHttp(cookie, request).statusCode());
        } finally { ws.abort(); ownWs.abort(); }
    }

    /** Task K8: the applyEffect step of a live v2 source's action rule (inside its target loop), as the runtime sends it. */
    private static ObjectNode k8Effect(JsonNode automation, String rule) {
        for (JsonNode candidate : automation.path("rules"))
            if (rule.equals(candidate.path("id").asText()))
                for (JsonNode step : candidate.path("steps"))
                    if ("forEach".equals(step.path("type").asText()))
                        for (JsonNode inner : step.path("steps"))
                            if ("applyEffect".equals(inner.path("type").asText())) return (ObjectNode) inner.path("effect").deepCopy();
        throw new AssertionError("No effect in " + rule);
    }

    /**
     * Task K8: the live Eye of the Storm (Skykin) and Wall Walk are v2 with stacking replaceSourceEverywhere (v1: a host-run
     * endOnSourceSevere or exclusiveSource effect). Casting again moves the caster's effect: the host loads and clears the saved sheet
     * of a character the sheet did not stage, as v1's host swept every actor. Wall Walk (anyActor) on an NPC token starts the token's
     * sheet with the effect, as v1's host did.
     */
    @Test
    void liveV2ExclusiveEffectsMoveBetweenCharactersAndReachNpcTokens() throws Exception {
        ObjectNode storm = splendorActor("storm");
        JsonNode eye = null;
        for (JsonNode entry : MAPPER.readTree(compendiumDir.resolve("ancestries.json").toFile()).path("entries"))
            for (JsonNode feature : entry.path("features")) if ("Eye of the Storm".equals(feature.path("name").asText())) eye = feature;
        assertNotNull(eye);
        storm.withArray("heritage").add(((ObjectNode) eye.deepCopy()).put("instanceId", "eye"));
        store.saveSheet(campaign.getId(), "storm", storm.toString());
        ObjectNode other = splendorActor("storm-other");
        campaign.getPlayers().add(Campaign.Player.builder().id("away").name("Away").build());
        campaign.actor("storm-other").setOwnerId("away");
        other.withArray("effects").addObject().put("id", "old-eye").put("key", "Eye of the Storm").put("name", "Eye of the Storm")
                .put("kind", "buff").put("until", "manual").put("stacking", "replaceSourceEverywhere").put("source", "Eye of the Storm")
                .put("sourceKey", "eye").put("sourceActorId", "storm").putObject("params");
        store.saveSheet(campaign.getId(), "storm-other", other.toString());
        splendorActor("storm-ally");
        campaign.getActors().add(Campaign.Actor.builder().id("goblin").name("Goblin").build());
        splendorActor("walker", "Wall Walk");
        ObjectNode walker = k8Card("walker", "walk");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            int hope = MAPPER.readTree(store.loadSheet(campaign.getId(), "storm")).path("hope").path("on").asInt();
            ObjectNode request = k8Batch("storm", "eye", "Eye of the Storm", "heritage", "action-use", null);
            ObjectNode spend = request.withArray("operations").addObject().put("type", "spend").put("amount", 2).put("before", hope).put("after", hope - 2);
            spend.putObject("resource").putObject("resource").put("actor", "storm").put("track", "hope");
            ObjectNode apply = request.withArray("operations").addObject().put("type", "applyEffect").put("holder", "storm-ally")
                    .put("id", "new-eye").put("source", "eye");
            apply.set("effect", k8Effect(eye.path("automation"), "action-use"));
            apply.putObject("params");
            var response = automationBatchHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "storm-other")).path("effects").size());
            JsonNode held = MAPPER.readTree(store.loadSheet(campaign.getId(), "storm-ally")).path("effects");
            assertEquals(1, held.size());
            assertEquals("storm", held.path(0).path("sourceActorId").asText());

            assertNull(store.loadSheet(campaign.getId(), "goblin"));
            int walkerHope = walker.path("hope").path("on").asInt();
            ObjectNode walk = k8Batch("walker", "walk", "Wall Walk", "card", "action-use", null);
            ObjectNode pay = walk.withArray("operations").addObject().put("type", "spend").put("amount", 1).put("before", walkerHope).put("after", walkerHope - 1);
            pay.putObject("resource").putObject("resource").put("actor", "walker").put("track", "hope");
            ObjectNode onToken = walk.withArray("operations").addObject().put("type", "applyEffect").put("holder", "goblin")
                    .put("id", "walk-1").put("source", "walk");
            onToken.set("effect", k8Effect(walker.path("loadout").path(0).path("automation"), "action-use"));
            onToken.putObject("params");
            response = automationBatchHttp(cookie, walk);
            assertEquals(200, response.statusCode(), response.body());
            JsonNode token = MAPPER.readTree(store.loadSheet(campaign.getId(), "goblin"));
            assertEquals("Wall Walk", token.path("effects").path(0).path("key").asText());
            // A player's character without a sheet that receives it gets a sheet without character data: it is no linked party
            // member afterwards (no copy), so the sheets keep offering it to anyActor alone.
            campaign.getActors().add(Campaign.Actor.builder().id("newcomer").name("Newcomer").ownerId(playerId()).build());
            ObjectNode recast = walk.deepCopy();
            ((ObjectNode) recast.withArray("operations").get(0)).put("before", walkerHope - 1).put("after", walkerHope - 2);
            ((ObjectNode) recast.withArray("operations").get(1)).put("holder", "newcomer").put("id", "walk-2");
            response = automationBatchHttp(cookie, recast);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals("Wall Walk", MAPPER.readTree(store.loadSheet(campaign.getId(), "newcomer")).path("effects").path(0).path("key").asText());
            JsonNode copies = inbox.next("linkedActors");
            while (java.util.stream.StreamSupport.stream(copies.path("actors").spliterator(), false)
                    .noneMatch(copy -> "walker".equals(copy.path("id").asText()) && copy.path("hope").path("on").asInt() == walkerHope - 2))
                copies = inbox.next("linkedActors");
            assertTrue(java.util.stream.StreamSupport.stream(copies.path("actors").spliterator(), false)
                    .noneMatch(copy -> "newcomer".equals(copy.path("id").asText())));
            // A token without a sheet still has no track to change.
            ObjectNode heal = k8Batch("walker", "walk", "Wall Walk", "card", "action-use", null);
            ObjectNode change = heal.withArray("operations").addObject().put("type", "change").put("operation", "gain").put("requested", 1)
                    .put("amount", 1).put("before", 0).put("after", 1);
            change.putObject("resource").putObject("resource").put("actor", "npc-without-sheet").put("track", "hope");
            campaign.getActors().add(Campaign.Actor.builder().id("npc-without-sheet").name("Kobold").build());
            assertEquals(403, automationBatchHttp(cookie, heal).statusCode());
        } finally { ws.abort(); }
    }

    /**
     * Task L3: the live Shield Aura is v2 (its endEffectIfNoHp converted); the v1 test above is pinned to the v1 catalog. Each cast
     * marks the caster's Stress and gives the chosen character the aura (stacking replaceSourceEverywhere); recasting moves only the
     * casting character's aura, as v1's exclusiveSource did.
     */
    @Test
    void liveV2ShieldAuraRecastMovesOnlyTheCastingActorsProtection() throws Exception {
        for (String id : List.of("caster-a", "caster-b")) {
            ObjectNode sheet = splendorActor(id, "Shield Aura");
            for (JsonNode card : sheet.withArray("loadout"))
                if ("Shield Aura".equals(card.path("name").asText())) ((ObjectNode) card).put("instanceId", "aura-" + id);
            store.saveSheet(campaign.getId(), id, sheet.toString());
        }
        for (String id : List.of("recipient-a", "recipient-b", "recipient-c")) splendorActor(id);
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            String[][] casts = {{"caster-a", "recipient-a"}, {"caster-b", "recipient-b"}, {"caster-a", "recipient-c"}};
            for (int i = 0; i < casts.length; i++) {
                String caster = casts[i][0];
                ObjectNode sheet = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), caster));
                int stress = sheet.path("stress").path("on").asInt();
                ObjectNode request = k8Batch(caster, "aura-" + caster, "Shield Aura", "card", "action-use", null);
                ObjectNode spend = request.withArray("operations").addObject().put("type", "spend").put("amount", 1)
                        .put("before", stress).put("after", stress + 1);
                spend.putObject("resource").putObject("resource").put("actor", caster).put("track", "stress");
                ObjectNode apply = request.withArray("operations").addObject().put("type", "applyEffect").put("holder", casts[i][1])
                        .put("id", "aura-" + i).put("source", "aura-" + caster);
                JsonNode aura = null;
                for (JsonNode card : MAPPER.readTree(LIVE.resolve("domain-cards.json").toFile()).path("entries"))
                    if ("shield-aura".equals(card.path("id").asText())) aura = card;
                assertNotNull(aura);
                apply.set("effect", k8Effect(aura.path("automation"), "action-use"));
                apply.putObject("params");
                var response = automationBatchHttp(cookie, request);
                assertEquals(200, response.statusCode(), response.body());
            }
            assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "recipient-a")).path("effects").isEmpty());
            JsonNode b = MAPPER.readTree(store.loadSheet(campaign.getId(), "recipient-b")).path("effects");
            assertEquals("caster-b", b.path(0).path("sourceActorId").asText());
            JsonNode c = MAPPER.readTree(store.loadSheet(campaign.getId(), "recipient-c")).path("effects");
            assertEquals("caster-a", c.path(0).path("sourceActorId").asText());
            // The held aura carries its damage.before option (and the counterfactual end) as the effect's own rule.
            assertTrue(c.path(0).path("automation").toString().contains("markedHpWithout"));
            assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "caster-a")).path("stress").path("on").asInt());
        } finally { ws.abort(); }
    }

    @Test
    void splendorSmiteDoublesAllDamageIncludingHostBonusesAndAttributesExtraSeparately() throws Exception {
        splendorActor("smiter", "Smite");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            ObjectNode input = MAPPER.createObjectNode().put("type", "roll").put("actorId", "smiter")
                    .put("expression", "(2d6+3+8+1d4+2)*2").put("source", "damage");
            var parts = input.putArray("contributions");
            parts.addObject().put("label", "Weapon").put("expression", "(2d6+3)*2")
                    .putArray("notes").addObject().put("label", "Smite").put("impact", "Double the rolled damage total");
            parts.addObject().put("label", "Critical").put("expression", "(8)*2");
            parts.addObject().put("label", "Other bonus").put("expression", "(1d4+2)*2");
            input.putObject("damageRules").put("comboDie", 4).put("matchingDice", true);
            ws.sendText(input.toString(), true).join();
            JsonNode roll = inbox.next("roll");
            int base = 0;
            JsonNode smite = null;
            for (JsonNode part : roll.path("breakdown"))
                if ("Smite".equals(part.path("label").asText())) smite = part;
                else base += part.path("total").asInt();
            assertNotNull(smite);
            assertEquals(base, smite.path("total").asInt());
            assertEquals(base * 2, roll.path("total").asInt());
            assertEquals(8, roll.path("breakdown").path(1).path("total").asInt());
            assertEquals(roll.path("rolls").path(0).asInt() + roll.path("rolls").path(1).asInt() + 3,
                    roll.path("breakdown").path(0).path("total").asInt());
        } finally { ws.abort(); }
    }

    @Test
    void splendorSmiteRecognizesBrowserLabelAndKeepsEachBonusUndoubled() throws Exception {
        splendorActor("smiter", "Smite");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            long seed = 0;
            while (true) {
                var random = new java.util.Random(seed);
                if (random.nextInt(6) == random.nextInt(6)) break;
                seed++;
            }
            diceSeed(seed);
            ObjectNode input = MAPPER.createObjectNode().put("type", "roll").put("actorId", "smiter")
                    .put("expression", "(2d6+3+8+1d4+2+0)*2").put("source", "damage,magicdamage");
            var parts = input.putArray("contributions");
            parts.addObject().put("label", "Cutlass damage (Proficiency 2)").put("expression", "(2d6)*2");
            parts.addObject().put("label", "Cutlass damage bonus").put("expression", "(+3)*2");
            parts.addObject().put("label", "Critical hit (maximum dice)").put("expression", "(8)*2");
            parts.addObject().put("label", "Other bonus").put("expression", "(1d4+2)*2");
            parts.addObject().put("label", "Smite: double weapon damage (magic)").put("expression", "(0)*2");
            for (JsonNode part : parts)
                ((ObjectNode) part).putArray("notes").addObject().put("label", "Smite: double weapon damage (magic)")
                        .put("impact", "Double the rolled damage total");
            input.putObject("damageRules").put("matchingDice", true);
            ws.sendText(input.toString(), true).join();
            JsonNode roll = inbox.next("roll");
            JsonNode breakdown = roll.path("breakdown");
            assertEquals(6, breakdown.size(), breakdown.toString());
            assertEquals(roll.path("rolls").path(0).asInt() + roll.path("rolls").path(1).asInt(),
                    breakdown.path(0).path("total").asInt());
            assertEquals(3, breakdown.path(1).path("total").asInt());
            assertEquals(8, breakdown.path(2).path("total").asInt());
            assertEquals(roll.path("rolls").path(2).asInt() + 2, breakdown.path(3).path("total").asInt());
            assertEquals("Sacred Resonance", breakdown.path(4).path("label").asText());
            assertTrue(breakdown.path(4).path("total").asInt() > 0);
            int base = 0;
            for (int i = 0; i < breakdown.size() - 1; i++) {
                JsonNode part = breakdown.path(i);
                base += part.path("total").asInt();
                assertFalse(part.path("expression").asText().contains("*2"));
                assertTrue(part.path("notes").isMissingNode() || part.path("notes").findValuesAsText("label").stream()
                        .noneMatch(label -> label.startsWith("Smite")));
            }
            assertEquals("Smite", breakdown.path(5).path("label").asText());
            assertEquals(base, breakdown.path(5).path("total").asInt());
            assertEquals(base * 2, roll.path("total").asInt());
        } finally { ws.abort(); }
    }

    @Test
    void splendorZoneClaimsShareCounterAndExpireAfterSixDamageUses() throws Exception {
        splendorActor("zoner", "Zone of Protection");
        String ally = allyCookie("zone-player");
        ObjectNode recipient = splendorActor("protected");
        campaign.actor("protected").setOwnerId("zone-player");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            JsonNode roll = splendorRoll(ws, inbox, "zoner", "Zone of Protection", "2d12+30");
            var response = featureHttp(cookie, splendorRequest("zoner", "Zone of Protection", "activate", roll));
            assertEquals(200, response.statusCode(), response.body());
            JsonNode invitation = dmMessages.stream().filter(m -> m.path("actionBenefits").path("options").path(0).path("id").asText().equals("join"))
                    .findFirst().orElseThrow();
            response = featureHttp(cookie, benefitRequest("zoner", invitation, "join"));
            assertEquals(200, response.statusCode(), response.body());
            response = featureHttp(ally, benefitRequest("protected", invitation, "join"));
            assertEquals(200, response.statusCode(), response.body());
            for (int value = 1; value <= 6; value++) {
                ObjectNode before = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "protected"));
                JsonNode effect = before.path("effects").path(0);
                assertEquals(value, effect.path("mitigation").path(0).path("reduce").asInt());
                JsonNode casterBefore = MAPPER.readTree(store.loadSheet(campaign.getId(), "zoner"));
                assertTrue(java.util.stream.StreamSupport.stream(casterBefore.path("effects").spliterator(), false)
                        .anyMatch(buff -> buff.path("protectionZone").asBoolean()
                                && buff.path("mitigation").path(0).path("reduce").asInt() == effect.path("mitigation").path(0).path("reduce").asInt()));
                ObjectNode body = MAPPER.createObjectNode().put("actorId", "protected");
                ObjectNode damage = body.putObject("incomingDamage").put("report", "Protected damage");
                damage.set("sheet", before.deepCopy());
                ObjectNode input = damage.putObject("input").put("damage", 12).put("type", "physical").put("armor", false);
                String key = "effect:" + effect.path("id").asText();
                input.putArray("selected").add(key + "/protection");
                damage.putObject("result").put("armorUsed", 0).put("armorMarked", 0).put("hp", 0).put("final", 0)
                        .putArray("applied").addObject().put("key", key).put("id", "protection");
                response = featureHttp(ally, body);
                assertEquals(200, response.statusCode(), response.body());
                assertEquals(400, featureHttp(ally, body).statusCode(), "Stale shared damage cannot be replayed.");
                if (value < 6) {
                    JsonNode caster = MAPPER.readTree(store.loadSheet(campaign.getId(), "zoner"));
                    assertEquals(value + 1, caster.path("resources").path("protection").asInt());
                }
            }
            assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "protected")).path("effects").isEmpty());
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "zoner")).path("resources").path("protection").asInt());
            assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "zoner")).path("effects").isEmpty());
        } finally { ws.abort(); }
    }

    private ObjectNode performanceSheet() throws Exception {
        return (ObjectNode) MAPPER.readTree("""
                {"name":"Hero","featureRevision":0,"notes":"Keep me","usage":{},"resources":{},
                 "hope":{"on":3,"slots":6},"hp":{"on":0,"slots":6},"stress":{"on":0,"slots":6},
                 "effects":[],"features":[{"name":"Check","automation":{"actions":[
                   {"id":"check","label":"Check","check":{"dice":"1d6","unless":0,"mark":"stress"}}]}}]}
                """);
    }

    private HttpResponse<String> sheetRead(String cookie, String actorId) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/" + actorId))
                .header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> patchSheet(String cookie, String actorId, JsonNode patch, String version) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/" + actorId))
                .header("Cookie", cookie).header("Content-Type", "application/json").header("X-DMMT-Sheet-Patch", "1");
        if (version != null) request.header("If-Match", version);
        return http.send(request.PUT(HttpRequest.BodyPublishers.ofString(patch.toString())).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void referencedFeaturesRemainFullOnWireAcrossPatchesAndCatalogChanges() throws Exception {
        compendiumDir = Files.createDirectories(temp.resolve("reference-catalog"));
        Path classes = compendiumDir.resolve("classes.json");
        Files.writeString(classes, """
                {"category":"classes","entries":[{"id":"bard","name":"Bard","kind":"class","features":[
                {"name":"Check","text":"Original rules","automation":{"actions":[
                {"id":"check","label":"Check","check":{"dice":"1d6","unless":0,"mark":"stress"}}]}}]}]}
                """);
        campaign.getActors().add(Campaign.Actor.builder().id("reference").name("Hero").ownerId(playerId()).build());
        ObjectNode initial = performanceSheet().put("className", "Bard");
        ((ObjectNode) initial.path("features").get(0)).put("source", "Class feature - Bard").put("text", "Original rules");
        store.saveSheet(campaign.getId(), "reference", initial.toString());
        String cookie = cookie();
        JsonNode baseline = MAPPER.readTree(sheetRead(cookie, "reference").body());
        ObjectNode patch = MAPPER.createObjectNode();
        patch.putObject("fields").put("notes", "Saved");
        patch.putArray("removed");
        var saved = patchSheet(cookie, "reference", patch, baseline.path("version").asText());
        assertEquals(200, saved.statusCode(), saved.body());
        JsonNode full = MAPPER.readTree(saved.body());
        assertEquals("Original rules", full.path("sheet").path("features").get(0).path("text").asText());
        assertFalse(store.loadSheet(campaign.getId(), "reference").contains("Original rules"));
        assertFalse(full.toString().contains("_storedFields"));
        Files.writeString(classes, Files.readString(classes).replace("Original rules", "Updated rules"));
        var updated = sheetRead(cookie, "reference");
        assertEquals(200, updated.statusCode(), updated.body());
        JsonNode current = MAPPER.readTree(updated.body());
        assertEquals("Updated rules", current.path("sheet").path("features").get(0).path("text").asText());
        assertEquals("Saved", current.path("sheet").path("notes").asText());
        patch.withObject("/fields").put("notes", "Second save");
        var second = patchSheet(cookie, "reference", patch, current.path("version").asText());
        assertEquals(200, second.statusCode(), second.body());
        assertEquals(409, patchSheet(cookie, "reference", patch, current.path("version").asText()).statusCode());
        Files.delete(classes);
        var missing = sheetRead(cookie, "reference");
        assertEquals(500, missing.statusCode());
        assertTrue(missing.body().contains("Missing catalog reference classes/bard"));
    }

    @Test
    void featureRepresentationsAreOptionalOwnedCommittedAndVersioned() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("performance").name("Hero").ownerId(playerId()).testingCharacter(true).build());
        campaign.getActors().add(Campaign.Actor.builder().id("other-performance").name("Other").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "performance", performanceSheet().toString());
        store.saveSheet(campaign.getId(), "other-performance", performanceSheet().toString());
        String cookie = cookie();
        ObjectNode action = MAPPER.createObjectNode().put("actorId", "performance").put("key", "feat:Check").put("actionId", "check");
        HttpResponse<String> legacy = featureHttp(cookie, action);
        assertEquals(200, legacy.statusCode(), legacy.body());
        assertEquals(MAPPER.readTree("{\"ok\":true}"), MAPPER.readTree(legacy.body()));
        Inbox inbox = new Inbox();
        WebSocket ws = http.newWebSocketBuilder().header("Cookie", cookie)
                .buildAsync(URI.create("ws://localhost:" + port + "/ws?sheet-sync=1"), inbox).join();
        try {
            JsonNode hello = inbox.next("hello");
            assertTrue(hello.path("sheetActionResponses").asBoolean());
            assertTrue(hello.path("sheetPatches").asBoolean());
            var response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/feature"))
                    .header("Cookie", cookie).header("X-DMMT-Sheet-Response", "1").header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(action.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode(), response.body());
            JsonNode represented = MAPPER.readTree(response.body()).path("sheetState");
            assertEquals(4, represented.size());
            assertEquals("performance", represented.path("actorId").asText());
            assertTrue(represented.path("testingCharacter").asBoolean());
            assertEquals(2, represented.path("sheet").path("stress").path("on").asInt());
            JsonNode push = inbox.next("sheetChanged");
            assertEquals(represented.path("version"), push.path("version"));
            JsonNode read = MAPPER.readTree(sheetRead(cookie, "performance").body());
            assertEquals(read.path("version"), represented.path("version"));
            assertEquals(read.path("sheet"), represented.path("sheet"));
            String grant = URI.create(server.dmSheetUrl("performance")).getFragment();
            var dmAction = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/feature"))
                    .header("Authorization", "Bearer " + grant).header("X-DMMT-Sheet-Response", "1")
                    .header("Content-Type", "application/json");
            response = http.send(dmAction.POST(HttpRequest.BodyPublishers.ofString(action.toString())).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode(), response.body());
            assertEquals("performance", MAPPER.readTree(response.body()).path("sheetState").path("actorId").asText());
            response = http.send(dmAction.POST(HttpRequest.BodyPublishers.ofString(action.put("actorId", "other-performance").toString())).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(403, response.statusCode());
            assertFalse(MAPPER.readTree(response.body()).has("sheetState"));
            String ally = allyCookie("performance-outsider");
            response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/feature"))
                    .header("Cookie", ally).header("X-DMMT-Sheet-Response", "1")
                    .POST(HttpRequest.BodyPublishers.ofString(action.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(400, response.statusCode());
            assertFalse(MAPPER.readTree(response.body()).has("sheetState"));
        } finally {
            ws.abort();
        }
    }

    @Test
    void compactSheetSavesRequireCurrentVersionAndRetainAllNormalValidation() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("performance").name("Hero").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "performance", performanceSheet().toString());
        String cookie = cookie();
        JsonNode baseline = MAPPER.readTree(sheetRead(cookie, "performance").body());
        ObjectNode patch = MAPPER.createObjectNode();
        patch.putObject("fields").put("notes", "Compact edit");
        patch.putArray("removed").add("usage");
        assertEquals(428, patchSheet(cookie, "performance", patch, null).statusCode());
        assertEquals(400, patchSheet(cookie, "performance", patch, "invalid").statusCode());
        var saved = patchSheet(cookie, "performance", patch, baseline.path("version").asText());
        assertEquals(200, saved.statusCode(), saved.body());
        JsonNode current = MAPPER.readTree(saved.body());
        assertEquals("Compact edit", current.path("sheet").path("notes").asText());
        assertEquals(baseline.path("sheet").path("features"), current.path("sheet").path("features"));
        assertFalse(current.path("sheet").has("usage"));
        assertEquals(1, server.sheetDiagnostics().normalizations(), "Saving must not normalize again to construct its response.");
        assertTrue(server.sheetDiagnostics().hydrationCacheHits() > 0);
        var stale = patchSheet(cookie, "performance", patch, baseline.path("version").asText());
        assertEquals(409, stale.statusCode());
        assertEquals(current.path("version"), MAPPER.readTree(stale.body()).path("version"));
        ObjectNode invalid = patch.deepCopy();
        invalid.withObject("/fields").put("featureRevision", 999);
        assertEquals(409, patchSheet(cookie, "performance", invalid, current.path("version").asText()).statusCode());
        invalid = patch.deepCopy();
        invalid.withObject("/fields").put("name", "");
        assertEquals(400, patchSheet(cookie, "performance", invalid, current.path("version").asText()).statusCode());
        invalid = patch.deepCopy();
        invalid.withObject("/fields").put("__proto__", "bad");
        assertEquals(400, patchSheet(cookie, "performance", invalid, current.path("version").asText()).statusCode());
        invalid = patch.deepCopy();
        invalid.withArray("removed").add("notes");
        assertEquals(400, patchSheet(cookie, "performance", invalid, current.path("version").asText()).statusCode());
        assertEquals(current.path("version"), MAPPER.readTree(sheetRead(cookie, "performance").body()).path("version"));
    }

    @Test
    void compactSavesBoundReconstructedSizeAndDetectIndependentSameRevisionWrites() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("performance").name("Hero").ownerId(playerId()).build());
        ObjectNode initial = performanceSheet().put("largeNotes", "a".repeat(280_000));
        store.saveSheet(campaign.getId(), "performance", initial.toString());
        String cookie = cookie();
        JsonNode baseline = MAPPER.readTree(sheetRead(cookie, "performance").body());
        ObjectNode patch = MAPPER.createObjectNode();
        patch.putObject("fields").put("otherNotes", "b".repeat(280_000));
        patch.putArray("removed");
        var oversized = patchSheet(cookie, "performance", patch, baseline.path("version").asText());
        assertEquals(413, oversized.statusCode(), oversized.body());
        assertEquals(baseline.path("version"), MAPPER.readTree(sheetRead(cookie, "performance").body()).path("version"));
        ObjectNode independent = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "performance"));
        independent.withObject("/stress").put("on", 2);
        java.nio.file.Files.writeString(store.root().resolve(campaign.getId()).resolve("sheets").resolve("performance.json"),
                independent.toString());
        patch.withObject("/fields").removeAll().put("notes", "Stale edit");
        var stale = patchSheet(cookie, "performance", patch, baseline.path("version").asText());
        assertEquals(409, stale.statusCode(), stale.body());
        JsonNode fresh = MAPPER.readTree(stale.body());
        assertEquals(2, fresh.path("sheet").path("stress").path("on").asInt());
        assertEquals(baseline.path("sheet").path("featureRevision"), fresh.path("sheet").path("featureRevision"));
        assertEquals("Keep me", fresh.path("sheet").path("notes").asText());
    }

    @Test
    void catalogHttpRevalidatesContentAndNeverReturnsAuthenticated304ToLoggedOutClients() throws Exception {
        dmCompendiumData();
        String cookie = cookie();
        String uri = "http://localhost:" + port + "/api/compendium/items";
        var first = http.send(HttpRequest.newBuilder(URI.create(uri)).header("Cookie", cookie).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, first.statusCode(), first.body());
        String etag = first.headers().firstValue("ETag").orElseThrow();
        assertEquals("private, no-cache", first.headers().firstValue("Cache-Control").orElseThrow());
        long parses = server.catalogDiagnostics().parses();
        var same = http.send(HttpRequest.newBuilder(URI.create(uri)).header("Cookie", cookie)
                .header("If-None-Match", etag).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(304, same.statusCode(), same.body());
        assertTrue(same.body().isEmpty());
        assertEquals(parses, server.catalogDiagnostics().parses(), "Unchanged files must not be reparsed.");
        assertEquals(401, http.send(HttpRequest.newBuilder(URI.create(uri)).header("If-None-Match", etag).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        Path file = compendiumDir.resolve("items.json");
        var timestamp = java.nio.file.Files.getLastModifiedTime(file);
        java.nio.file.Files.writeString(file, java.nio.file.Files.readString(file).replace("Light.", "Flame."));
        java.nio.file.Files.setLastModifiedTime(file, timestamp);
        var edited = http.send(HttpRequest.newBuilder(URI.create(uri)).header("Cookie", cookie)
                .header("If-None-Match", etag).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, edited.statusCode(), edited.body());
        assertNotNull(edited.headers().firstValue("ETag").orElse(null));
        assertFalse(etag.equals(edited.headers().firstValue("ETag").orElseThrow()));
        assertTrue(edited.body().contains("Flame."));
        String indexUri = "http://localhost:" + port + "/api/compendium";
        var index = http.send(HttpRequest.newBuilder(URI.create(indexUri)).header("Cookie", cookie).build(),
                HttpResponse.BodyHandlers.ofString());
        assertTrue(MAPPER.readTree(index.body()).path("categories").get(0).has("revision"));
        assertEquals(304, http.send(HttpRequest.newBuilder(URI.create(indexUri)).header("Cookie", cookie)
                .header("If-None-Match", index.headers().firstValue("ETag").orElseThrow()).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    @Test
    void catalogsAndSheetsActuallyCompressForGzipHttpClients() throws Exception {
        dmCompendiumData();
        ObjectNode catalog = (ObjectNode) MAPPER.readTree(compendiumDir.resolve("items.json").toFile());
        ((ObjectNode) catalog.path("entries").get(0)).put("text", "Long catalog rules. ".repeat(600));
        java.nio.file.Files.writeString(compendiumDir.resolve("items.json"), catalog.toString());
        ObjectNode sheet = performanceSheet().put("notes", "Long character notes. ".repeat(600));
        store.saveSheet(campaign.getId(), "target", sheet.toString());
        String cookie = cookie();
        for (String endpoint : List.of("/api/compendium/items", "/api/sheet/target")) {
            var response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + endpoint))
                    .header("Cookie", cookie).header("Accept-Encoding", "gzip").build(), HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, response.statusCode());
            assertEquals("gzip", response.headers().firstValue("Content-Encoding").orElse("identity"), endpoint);
            try (var gzip = new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(response.body()))) {
                byte[] plain = gzip.readAllBytes();
                assertTrue(response.body().length < plain.length / 2);
                assertTrue(MAPPER.readTree(plain).isObject());
            }
        }
    }

    @Test
    void fullSheetClientsSkipRedundantPartialPayloadsWhileLegacyAndDmScopesRemainCorrect() throws Exception {
        Campaign.Actor actor = Campaign.Actor.builder().id("performance").name("Hero").ownerId(playerId()).build();
        campaign.getActors().add(actor);
        campaign.getActors().add(Campaign.Actor.builder().id("other-performance").name("Other").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), actor.getId(), performanceSheet().toString());
        store.saveSheet(campaign.getId(), "other-performance", performanceSheet().toString());
        String cookie = cookie();
        Inbox full = new Inbox(), legacy = new Inbox(), scopedDm = new Inbox();
        WebSocket fullWs = http.newWebSocketBuilder().header("Cookie", cookie)
                .buildAsync(URI.create("ws://localhost:" + port + "/ws?sheet-sync=1"), full).join();
        WebSocket legacyWs = connect(cookie, legacy);
        String grant = URI.create(server.dmSheetUrl("other-performance")).getFragment();
        WebSocket dmWs = http.newWebSocketBuilder()
                .buildAsync(URI.create("ws://127.0.0.1:" + port + "/ws?dm-sheet=" + grant), scopedDm).join();
        try {
            full.next("hello"); legacy.next("hello"); scopedDm.next("hello");
            ObjectNode action = MAPPER.createObjectNode().put("actorId", actor.getId()).put("key", "feat:Check").put("actionId", "check");
            assertEquals(200, featureHttp(cookie, action).statusCode());
            var inventoryChanged = OnlineSessionServer.class.getDeclaredMethod("inventoryChanged", Campaign.Actor.class, ObjectNode.class);
            inventoryChanged.setAccessible(true);
            inventoryChanged.invoke(server, actor, MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId())));
            server.dmChat("sheet-performance-barrier", null);
            List<String> fullTypes = sheetMessagesBeforeBarrier(full);
            List<String> legacyTypes = sheetMessagesBeforeBarrier(legacy);
            List<String> scopedTypes = sheetMessagesBeforeBarrier(scopedDm);
            assertTrue(fullTypes.contains("sheetChanged"));
            assertTrue(fullTypes.contains("cardStock"));
            assertFalse(fullTypes.contains("sheetFeature"));
            assertFalse(fullTypes.contains("sheetInventory"));
            assertTrue(legacyTypes.contains("sheetFeature"));
            assertTrue(legacyTypes.contains("sheetInventory"));
            assertFalse(scopedTypes.contains("sheetFeature"));
            assertFalse(scopedTypes.contains("sheetInventory"));
            assertFalse(scopedTypes.contains("sheetChanged"));
        } finally {
            fullWs.abort(); legacyWs.abort(); dmWs.abort();
        }
    }

    private List<String> sheetMessagesBeforeBarrier(Inbox inbox) throws Exception {
        List<String> types = new ArrayList<>();
        long end = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < end) {
            JsonNode message = inbox.messages.poll(200, TimeUnit.MILLISECONDS);
            if (message == null) continue;
            if ("sheet-performance-barrier".equals(message.path("text").asText())) return types;
            types.add(message.path("type").asText());
        }
        throw new AssertionError("No sheet synchronization barrier");
    }

    private ObjectNode bloodSheet(String... ids) throws Exception {
        compendiumDir = catalogs;
        ObjectNode sheet = witchHostSheet();
        sheet.putArray("features");
        var cards = sheet.putArray("loadout");
        for (JsonNode card : MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile()).path("entries"))
            if (List.of(ids).contains(card.path("id").asText())) cards.add(card.deepCopy());
        return sheet;
    }

    @Test
    void lifebloodHostCreationPaysHpAndRecastReplacesTheUniqueItem() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("blood").name("Blood").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "blood", bloodSheet("lifeblood-talisman").toString());
        ObjectNode request = MAPPER.createObjectNode().put("actorId", "blood")
                .put("key", "card:Lifeblood Talisman").put("actionId", "use");
        String cookie = cookie();
        var response = featureHttp(cookie, request);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode first = MAPPER.readTree(store.loadSheet(campaign.getId(), "blood"));
        assertEquals(1, first.path("hp").path("on").asInt());
        assertEquals(1, first.path("inventory").size());
        assertEquals(6, first.path("hope").path("on").asInt());
        response = featureHttp(cookie, request);
        assertEquals(200, response.statusCode(), response.body());
        ObjectNode second = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "blood"));
        assertEquals(2, second.path("hp").path("on").asInt());
        assertEquals(1, second.path("inventory").size());
        assertFalse(first.path("inventory").get(0).path("witchTalisman")
                .equals(second.path("inventory").get(0).path("witchTalisman")));
        second.withObject("/hp").put("on", 0);
        response = saveDeathSheet(cookie, "blood", second);
        assertEquals(200, response.statusCode(), response.body());
        assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "blood")).path("inventory").isEmpty());
    }

    @Test
    void vitalWardClaimsAreBoundToOneCircleAndExpireForAlliesOnRecastOrSourceRemoval() throws Exception {
        String ally = allyCookie("ward-player");
        campaign.getActors().add(Campaign.Actor.builder().id("ward").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ward-ally").name("Ally").ownerId("ward-player").build());
        store.saveSheet(campaign.getId(), "ward", bloodSheet("vital-ward").toString());
        store.saveSheet(campaign.getId(), "ward-ally", bloodSheet().toString());
        String cookie = cookie();
        ObjectNode action = MAPPER.createObjectNode().put("actorId", "ward").put("key", "card:Vital Ward").put("actionId", "physical");
        var response = featureHttp(cookie, action);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode first = dmMessages.stream().filter(m -> m.has("actionBenefits")).toList().getLast();
        response = featureHttp(ally, benefitRequest("ward-ally", first, "enter"));
        assertEquals(200, response.statusCode(), response.body());
        JsonNode buff = MAPPER.readTree(store.loadSheet(campaign.getId(), "ward-ally")).path("effects").get(0);
        assertEquals("physical", buff.path("mitigation").get(0).path("when").path("type").asText());
        action.put("actionId", "magic");
        response = featureHttp(cookie, action);
        assertEquals(200, response.statusCode(), response.body());
        assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "ward-ally")).path("effects").isEmpty());
        assertEquals(400, featureHttp(ally, benefitRequest("ward-ally", first, "enter")).statusCode());
        JsonNode current = dmMessages.stream().filter(m -> m.has("actionBenefits")).toList().getLast();
        response = featureHttp(ally, benefitRequest("ward-ally", current, "enter"));
        assertEquals(200, response.statusCode(), response.body());
        ObjectNode source = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "ward"));
        source.putArray("effects");
        response = saveDeathSheet(cookie, "ward", source);
        assertEquals(200, response.statusCode(), response.body());
        assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "ward-ally")).path("effects").isEmpty());
    }

    /** The caster's Vital Ward batch of rule {@code kind} (the circle, replacing the previous one) inviting allies into it. */
    private ObjectNode wardCast(JsonNode card, String kind, String id, String previous) {
        ObjectNode request = inviting(v2ClaimBatch("ward", "ward-card", "Vital Ward", "card", "action-" + kind), "Vital Ward", "ward-card", "action-" + kind);
        if (previous != null)
            request.withArray("operations").addObject().put("type", "removeEffect").put("holder", "ward").put("id", previous)
                    .put("key", "Vital Ward").put("reason", "replaced");
        request.withArray("operations").addObject().put("type", "applyEffect").put("holder", "ward").put("id", id).put("source", "ward-card")
                .<ObjectNode>set("effect", appliedEffect(card, "action-" + kind).deepCopy()).putObject("params");
        return request;
    }

    private static ObjectNode wardClaim(JsonNode card, JsonNode message, String kind, String id) {
        String source = "claim:ward:ward-card", rule = "action-" + kind + "-claim-enter";
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "ward-ally").put("rule", rule).put("label", "Enter Vital Ward");
        request.putObject("source").put("key", source).put("name", "Vital Ward");
        request.putObject("sources").putObject(source).putNull("expected").put("kind", "card").put("name", "Vital Ward");
        request.putArray("operations").addObject().put("type", "applyEffect").put("holder", "ward-ally").put("id", id).put("source", source)
                .<ObjectNode>set("effect", appliedEffect(card, rule).deepCopy()).putObject("params");
        request.putArray("reports").addObject().put("title", "Enter Vital Ward").putArray("lines").add("gained Vital Ward benefits");
        request.putObject("claim").put("benefit", rule).putObject("message").put("id", message.path("id").asLong()).put("ts", message.path("ts").asLong());
        return request;
    }

    @Test
    void liveV2VitalWardClaimsAreBoundToOneCircleAndExpireOnRecastOrSourceRemoval() throws Exception {
        // Task K9: the live Vital Ward is v2 (the v1 test above is pinned to the v1 catalog): the same circle-bound claims.
        String ally = allyCookie("ward-player");
        campaign.getActors().add(Campaign.Actor.builder().id("ward").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ward-ally").name("Ally").ownerId("ward-player").build());
        ObjectNode caster = bloodSheet("vital-ward");
        ObjectNode card = null;
        for (JsonNode row : caster.path("loadout")) if ("Vital Ward".equals(row.path("name").asText())) card = (ObjectNode) row;
        assertNotNull(card);
        assertTrue(card.path("automation").has("rules"), "the live Vital Ward ships as v2");
        card.put("instanceId", "ward-card");
        store.saveSheet(campaign.getId(), "ward", caster.toString());
        store.saveSheet(campaign.getId(), "ward-ally", bloodSheet().toString());
        String cookie = cookie();
        var cast = automationBatchHttp(cookie, wardCast(card, "physical", "ward-1", null));
        assertEquals(200, cast.statusCode(), cast.body());
        JsonNode first = lastInvitation();
        assertEquals("ward-1", first.path("actionBenefits").path("sourceEffects").path("Vital Ward").asText());
        var entered = automationBatchHttp(ally, wardClaim(card, first, "physical", "benefit-1"));
        assertEquals(200, entered.statusCode(), entered.body());
        JsonNode buff = savedSheet("ward-ally").path("effects").get(0);
        assertNotNull(buff, "the claimed ward");
        assertEquals("ward-1", buff.path("sourceEffectId").asText());
        assertTrue(buff.path("automation").toString().contains("event.damage.type == \\\"physical\\\""), buff.toString());
        // Casting again (magic) ends the allies' wards of the first circle, and its invitation is refused.
        var recast = automationBatchHttp(cookie, wardCast(card, "magic", "ward-2", "ward-1"));
        assertEquals(200, recast.statusCode(), recast.body());
        assertTrue(savedSheet("ward-ally").path("effects").isEmpty());
        assertEquals(409, automationBatchHttp(ally, wardClaim(card, first, "physical", "benefit-2")).statusCode());
        JsonNode current = lastInvitation();
        var again = automationBatchHttp(ally, wardClaim(card, current, "magic", "benefit-3"));
        assertEquals(200, again.statusCode(), again.body());
        assertEquals("ward-2", savedSheet("ward-ally").path("effects").get(0).path("sourceEffectId").asText());
        // The caster's circle removed by a sheet save ends the ally's ward too.
        ObjectNode source = (ObjectNode) savedSheet("ward");
        source.putArray("effects");
        var saved = saveDeathSheet(cookie, "ward", source);
        assertEquals(200, saved.statusCode(), saved.body());
        assertTrue(savedSheet("ward-ally").path("effects").isEmpty());
    }

    @Test
    void bloodbathRollPaysHopeAndRestUseAtomicallyAndAlliesPayStressForOneRecovery() throws Exception {
        String ally = allyCookie("bath-player");
        campaign.getActors().add(Campaign.Actor.builder().id("bath").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("bath-ally").name("Ally").ownerId("bath-player").build());
        store.saveSheet(campaign.getId(), "bath", bloodSheet("bloodbath").toString());
        ObjectNode recipient = bloodSheet();
        recipient.withObject("/hp").put("on", 2);
        recipient.withObject("/stress").put("on", 6);
        store.saveSheet(campaign.getId(), "bath-ally", recipient.toString());
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            assertTrue(inbox.next("hello").path("bloodAutomation").asBoolean());
            String cast = """
                    {"type":"roll","kind":"duality","expression":"2d12","actorId":"bath",
                     "source":"action,spellcast,card:Bloodbath,featureAction:card:Bloodbath:use"}
                    """;
            ws.sendText(cast, true).join();
            JsonNode roll = inbox.next("roll");
            assertTrue(roll.has("actionBenefits"));
            JsonNode paid = MAPPER.readTree(store.loadSheet(campaign.getId(), "bath"));
            assertEquals(5, paid.path("hope").path("on").asInt());
            assertEquals(1, paid.path("usage").path("card:Bloodbath").path("used").asInt());
            ObjectNode claim = benefitRequest("bath-ally", roll, "heal");
            assertEquals(400, featureHttp(ally, claim).statusCode());
            assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "bath-ally")).path("hp").path("on").asInt());
            recipient.withObject("/stress").put("on", 1);
            store.saveSheet(campaign.getId(), "bath-ally", recipient.toString());
            var response = featureHttp(ally, claim);
            assertEquals(200, response.statusCode(), response.body());
            JsonNode healed = MAPPER.readTree(store.loadSheet(campaign.getId(), "bath-ally"));
            assertEquals(1, healed.path("hp").path("on").asInt());
            assertEquals(2, healed.path("stress").path("on").asInt());
            assertEquals(400, featureHttp(ally, claim).statusCode());
            ws.sendText(cast, true).join();
            inbox.next("error");
            assertEquals(5, MAPPER.readTree(store.loadSheet(campaign.getId(), "bath")).path("hope").path("on").asInt());
        } finally { ws.abort(); }
    }

    @Test
    void sanguineFeastChoicesShareOnePaymentAndRefundOnlyTheirCasterOnce() throws Exception {
        String ally = allyCookie("feast-player");
        campaign.getActors().add(Campaign.Actor.builder().id("feast-ally").name("Ally").ownerId("feast-player").build());
        store.saveSheet(campaign.getId(), "feast-ally", bloodSheet().toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            for (int hp = 1; hp <= 3; hp++) {
                String id = "feast-" + hp;
                campaign.getActors().add(Campaign.Actor.builder().id(id).name("Caster").ownerId(playerId()).build());
                store.saveSheet(campaign.getId(), id, bloodSheet("sanguine-feast").toString());
                ObjectNode cast = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                        .put("expression", "2d12+100").put("actorId", id).put("source", "action,spellcast,card:Sanguine Feast")
                        .put("difficulty", 1);
                ws.sendText(cast.toString(), true).join();
                JsonNode roll = inbox.next("roll");
                ObjectNode action = MAPPER.createObjectNode().put("actorId", id).put("key", "card:Sanguine Feast")
                        .put("actionId", List.of("one", "two", "three").get(hp - 1));
                action.putObject("roll").setAll((ObjectNode) MAPPER.createObjectNode().put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong()));
                var response = featureHttp(cookie, action);
                assertEquals(200, response.statusCode(), response.body());
                JsonNode paid = MAPPER.readTree(store.loadSheet(campaign.getId(), id));
                assertEquals(hp, paid.path("hp").path("on").asInt());
                assertEquals(4, paid.path("hope").path("on").asInt());
                action.put("actionId", hp == 1 ? "three" : "one");
                assertEquals(400, featureHttp(cookie, action).statusCode());
                JsonNode report = dmMessages.stream().filter(m -> m.has("actionBenefits")).toList().getLast();
                assertTrue(report.path("text").asText().contains("target marks " + hp * 2 + " HP"));
                assertEquals(400, featureHttp(ally, benefitRequest("feast-ally", report, "refund")).statusCode());
                response = featureHttp(cookie, benefitRequest(id, report, "refund"));
                assertEquals(200, response.statusCode(), response.body());
                assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), id)).path("hp").path("on").asInt());
                assertEquals(400, featureHttp(cookie, benefitRequest(id, report, "refund")).statusCode());
            }
        } finally { ws.abort(); }
    }

    @Test
    void vitalityMigrationAndEditRemovalAreVersionedAndCannotBeUndoneByStaleSaves() throws Exception {
        var actor = Campaign.Actor.builder().id("vitality-hero").name("Hero").ownerId(playerId()).build();
        campaign.getActors().add(actor);
        ObjectNode initial = witchHostSheet();
        initial.putArray("features");
        initial.putArray("loadout");
        initial.putArray("vault").addObject().put("name", "Vitality");
        initial.putArray("vitalityBenefits").add("hp").add("thresholds");
        initial.withObject("/hp").put("slots", 7).put("total", 12).put("on", 7);
        store.saveSheet(campaign.getId(), actor.getId(), initial.toString());
        String cookie = cookie();
        URI uri = URI.create("http://localhost:" + port + "/api/sheet/" + actor.getId());
        var loaded = http.send(HttpRequest.newBuilder(uri).header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
        JsonNode data = MAPPER.readTree(loaded.body());
        ObjectNode sheet = (ObjectNode) data.path("sheet");
        assertEquals(7, sheet.path("hp").path("slots").asInt());
        assertTrue(sheet.path("effects").get(0).path("vitality").asBoolean());
        ObjectNode stale = sheet.deepCopy();
        sheet.putArray("effects");
        var save = HttpRequest.newBuilder(uri).header("Cookie", cookie).header("Content-Type", "application/json");
        assertEquals(400, http.send(save.header("If-Match", data.path("version").asText())
                .PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        sheet.withObject("/hp").put("slots", 6);
        sheet.put("vitalityEffectRemoved", true);
        sheet.putObject("vitalityRemoval").put("effectId", "vitality-permanent").put("editMode", true);
        var unversioned = HttpRequest.newBuilder(uri).header("Cookie", cookie).header("Content-Type", "application/json");
        assertEquals(400, http.send(unversioned.PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        var removed = http.send(save.PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, removed.statusCode(), removed.body());
        JsonNode result = MAPPER.readTree(removed.body());
        assertTrue(result.path("sheet").path("vitalityEffectRemoved").asBoolean());
        assertFalse(result.path("sheet").has("vitalityRemoval"));
        assertEquals(6, result.path("sheet").path("hp").path("slots").asInt());
        assertEquals(6, result.path("sheet").path("hp").path("on").asInt());
        assertTrue(result.path("sheet").path("effects").isEmpty());
        var oldSave = http.send(save.PUT(HttpRequest.BodyPublishers.ofString(stale.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(409, oldSave.statusCode());
        var unversionedStale = http.send(unversioned.PUT(HttpRequest.BodyPublishers.ofString(stale.toString())).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(400, unversionedStale.statusCode());
        JsonNode persisted = MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId()));
        assertTrue(persisted.path("vitalityEffectRemoved").asBoolean());
        assertEquals(6, persisted.path("hp").path("slots").asInt());
        assertTrue(persisted.path("effects").isEmpty());
        assertEquals(1, persisted.path("vault").size());
    }

    @Test
    void specialCardsCommitPermanentChoicesCountdownAndLiveFearWithRestLimit() throws Exception {
        compendiumDir = catalogs;
        var actor = Campaign.Actor.builder().id("special-hero").name("Hero").ownerId(playerId()).build();
        campaign.getActors().add(actor);
        ObjectNode sheet = witchHostSheet();
        sheet.putArray("features");
        var cards = sheet.putArray("loadout");
        for (JsonNode card : MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile()).path("entries"))
            if (List.of("Vitality", "Mass Disguise", "Night Terror").contains(card.path("name").asText())) cards.add(card.deepCopy());
        store.saveSheet(campaign.getId(), actor.getId(), sheet.toString());
        store.save(campaign);
        String cookie = cookie();
        ObjectNode request = MAPPER.createObjectNode().put("actorId", actor.getId()).put("key", "card:Vitality").put("actionId", "choose");
        request.putArray("choices").add("hp").add("hp");
        assertEquals(400, featureHttp(cookie, request).statusCode());
        assertFalse(MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId())).has("vitalityBenefits"));
        request.putArray("choices").add("hp").add("thresholds");
        int hp = sheet.path("hp").path("slots").asInt();
        var response = featureHttp(cookie, request);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId()));
        assertEquals(hp + 1, saved.path("hp").path("slots").asInt());
        assertEquals(2, saved.path("vitalityBenefits").size());
        assertEquals("Vitality", saved.path("vault").get(0).path("name").asText());
        assertEquals(400, featureHttp(cookie, request).statusCode());
        request.remove("choices");
        request.put("key", "card:Mass Disguise").put("actionId", "use");
        actor.setDisabled(true);
        assertEquals(403, featureHttp(cookie, request).statusCode());
        actor.setDisabled(false);
        response = featureHttp(cookie, request);
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(8, campaign.getCountdowns().getFirst().value());
        assertEquals(8, new CampaignStore(temp.resolve("campaigns")).load(campaign.getId()).getCountdowns().getFirst().value());
        saved = MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId()));
        assertEquals(sheet.path("stress").path("on").asInt() + 1, saved.path("stress").path("on").asInt());
        campaign.setFear(3);
        store.save(campaign);
        request.put("key", "card:Night Terror").put("amount", 4);
        assertEquals(400, featureHttp(cookie, request).statusCode());
        assertEquals(3, campaign.getFear());
        request.put("amount", 2);
        response = featureHttp(cookie, request);
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(1, campaign.getFear());
        assertEquals(1, new CampaignStore(temp.resolve("campaigns")).load(campaign.getId()).getFear());
        assertEquals(400, featureHttp(cookie, request).statusCode());
        saved = MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId()));
        assertEquals(1, saved.path("usage").path("card:Night Terror").path("used").asInt());
    }

    /**
     * Task I5: the live (v2) Mass Disguise. v1's special card path refuses it; its batch marks the Stress and starts the countdown
     * in one transaction, saved with the campaign as v1's special card journal saved it, and Night Terror's batch clears the Fear.
     */
    @Test
    void v2MassDisguiseAndNightTerrorCommitTheCountdownAndFearThroughTheBatch() throws Exception {
        compendiumDir = catalogs;
        var actor = Campaign.Actor.builder().id("special-v2").name("Ana").ownerId(playerId()).build();
        campaign.getActors().add(actor);
        ObjectNode sheet = witchHostSheet();
        var cards = sheet.putArray("loadout");
        for (JsonNode card : MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile()).path("entries"))
            if (List.of("Mass Disguise", "Night Terror").contains(card.path("name").asText()))
                cards.add(((ObjectNode) card.deepCopy()).put("instanceId", "Mass Disguise".equals(card.path("name").asText()) ? "c1" : "c2"));
        store.saveSheet(campaign.getId(), actor.getId(), sheet.toString());
        campaign.setFear(3);
        store.save(campaign);
        String cookie = cookie();
        ObjectNode legacy = MAPPER.createObjectNode().put("actorId", actor.getId()).put("key", "card:Mass Disguise").put("actionId", "use");
        var refused = featureHttp(cookie, legacy);
        assertEquals(400, refused.statusCode());
        assertTrue(refused.body().contains("automation v2"), refused.body());

        int stress = sheet.path("stress").path("on").asInt();
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", actor.getId()).put("rule", "action-use");
        request.putObject("source").put("key", "c1").put("name", "Mass Disguise");
        request.putObject("sources").putObject("c1").putNull("expected").put("kind", "card").put("name", "Mass Disguise");
        var operations = request.putArray("operations");
        operations.addObject().put("type", "spend").put("amount", 1).put("before", stress).put("after", stress + 1)
                .putObject("resource").putObject("resource").put("actor", actor.getId()).put("track", "stress");
        operations.addObject().put("type", "startCountdown").put("source", "c1").put("name", "Mass Disguise — Ana").put("start", 8);
        request.putArray("reports").addObject().put("title", "Mass Disguise").putArray("lines").add("spent 1 Stress");
        var committed = automationBatchHttp(cookie, request);
        assertEquals(200, committed.statusCode(), committed.body());
        assertEquals("Mass Disguise — Ana", campaign.getCountdowns().getLast().name());
        assertEquals(8, campaign.getCountdowns().getLast().value());
        Campaign reloaded = new CampaignStore(temp.resolve("campaigns")).load(campaign.getId());
        assertEquals(campaign.getCountdowns(), reloaded.getCountdowns());
        assertEquals(3, reloaded.getFear());
        assertEquals(stress + 1, MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId())).path("stress").path("on").asInt());

        // Night Terror: the dialog read 3 Fear, then another roll gave the GM 2 more before the player submitted. The one request
        // steals 2 from the live pool, pays the use and has the host post one roll that reads the Fear it left.
        ObjectNode terror = MAPPER.createObjectNode().put("version", 1).put("actorId", actor.getId()).put("rule", "action-use");
        terror.putObject("source").put("key", "c2").put("name", "Night Terror");
        terror.putObject("sources").putObject("c2").putNull("expected").put("kind", "card").put("name", "Night Terror");
        var terrorOps = terror.putArray("operations");
        terrorOps.addObject().put("type", "use").put("source", "c2").put("counter", "source").put("used", 1).put("max", 1).put("per", "longRest");
        terrorOps.addObject().put("type", "changeFear").put("operation", "clear").put("requested", 2).put("before", 3).put("after", 1);
        terrorOps.addObject().put("type", "hostRoll").put("source", "c2").put("label", "Night Terror damage").put("count", 2).put("sides", 6)
                .put("damage", "physical")
                .put("consequence", "Stole and discarded 2 GM Fear (remaining: {fear}). Damage to each Horrified target: {result}.");
        terror.putArray("reports");
        campaign.setFear(5);
        long rollsBefore = dmMessages.stream().filter(message -> "roll".equals(message.path("type").asText())).count();
        committed = automationBatchHttp(cookie, terror);
        assertEquals(200, committed.statusCode(), committed.body());
        assertEquals(3, campaign.getFear());
        assertEquals(3, new CampaignStore(temp.resolve("campaigns")).load(campaign.getId()).getFear());
        List<JsonNode> rolls = dmMessages.stream().filter(message -> "roll".equals(message.path("type").asText())).skip(rollsBefore).toList();
        assertEquals(1, rolls.size());
        JsonNode posted = rolls.getFirst();
        assertEquals(2, posted.path("rolls").size());
        assertEquals("damage", posted.path("source").asText());
        assertEquals("Night Terror damage", posted.path("label").asText());
        assertEquals("Stole and discarded 2 GM Fear (remaining: 3). Damage to each Horrified target: " + posted.path("total").asInt() + ".",
                posted.path("featureRoll").path("consequence").asText());
        assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId()))
                .path("automationState").path("sources").path("c2").path("counters").path("source").path("used").asInt());
        // With the pool now below what is asked, the request is refused and nothing is posted or paid.
        campaign.setFear(1);
        terrorOps.remove(0);
        ((ObjectNode) terror.path("sources").path("c2")).set("expected", MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId()))
                .path("automationState").path("sources").path("c2").deepCopy());
        var refused2 = automationBatchHttp(cookie, terror);
        assertEquals(409, refused2.statusCode(), refused2.body());
        assertEquals(rollsBefore + 1, dmMessages.stream().filter(message -> "roll".equals(message.path("type").asText())).count());
        assertEquals(1, campaign.getFear());
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path temp;

    private CampaignStore store;
    private Campaign campaign;
    private OnlineSessionServer server;
    private int port;
    private final HttpClient http = HttpClient.newHttpClient();
    private final List<String> moves = new java.util.concurrent.CopyOnWriteArrayList<>();
    private volatile CompletableFuture<OnlineSessionServer.MoveResult> pendingMove;
    private final List<String> drawings = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final List<JsonNode> dmMessages = new java.util.concurrent.CopyOnWriteArrayList<>();
    private volatile boolean drawingSupported;
    private volatile boolean rotationSupported;
    private volatile boolean portalSupported;
    private volatile boolean mapPingsSupported;
    private final List<String> mapPings = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final List<String> portals = new java.util.concurrent.CopyOnWriteArrayList<>();
    private volatile OnlineSessionServer.MoveResult portalResult = OnlineSessionServer.MoveResult.accepted();
    private final List<Double> rotations = new java.util.concurrent.CopyOnWriteArrayList<>();
    private volatile Path compendiumDir;
    /** The maintained catalogs as served (R3: converting entries are v2). */
    private static final Path LIVE = Path.of("dmmap-daggerheart");
    /**
     * Tests of the v1 host feature-action, claim and chat-benefit paths for entries R3 rewrote as v2. Against the live catalogs
     * the host refuses those paths ("... uses automation v2. Use its controls on the character sheet or the roll's chat
     * card."), and the live entries run through v2 batches instead (the AutomationBatch*, G2/G3/K and v2... tests, and the
     * converted-v1 halves of the v2-vs-v1 tests below). These tests keep exercising the v1 interpreter, which still runs
     * external and unconverted v1 sources, so they read the pre-R3 v1 catalogs ({@link V1Catalogs}). Every other test reads
     * the live catalogs.
     */
    private static final java.util.Set<String> V1_ENGINE_TESTS = java.util.Set.of(
            // Task RD1 released the Warlock class entry (Favor) and Superior Alconite Crystal as v2 (their downtime moves run in the rest
            // dialog). These test v1's /api/roll-reward "favor" value and v1's host expendOn on a posted roll; the live v2 behaviour is
            // v2WarlockFavorRewardIsExclusiveAndClosesTheClaimInOneTransaction and v2SuperiorAlconiteExpendsItsChargeThroughTheAfterRollBatch.
            "warlockFavorRewardIsExclusivePersistsAtFullHopeAndRejectsOtherOutcomes",
            "itemRollOptionsExpendTheirChargeWhenTheirOwnDieShowsTheConfiguredFace",
            // Task RD5 released Stance Fighter (v2 stance declaration). This tests v1's /api/feature Invigorating check; the live v2 commit is
            // v2InvigoratingGainsFocusOnceThroughTheAfterRollBatch.
            "invigoratingChecksEachAttackOnceCapsFocusAndRequiresItsActiveStance",
            // Task K9 rewrote Conjured Steeds as v2 (benefitsPerAmount, requiresSourceEffect); this tests v1's /api/feature cast and
            // claim. The live v2 cast and claims are liveV2ConjuredSteedsLimitsClaimsAndEndsThemWithTheCast.
            "conjuredSteedsPaysSelectedHopeAndRestrictsClaimsToThePurchasedMounts",
            // Task K9 rewrote Vital Ward as v2 (requiresSourceEffect); v1's /api/feature cast and claims. The live v2 counterpart is
            // liveV2VitalWardClaimsAreBoundToOneCircleAndExpireOnRecastOrSourceRemoval.
            "vitalWardClaimsAreBoundToOneCircleAndExpireForAlliesOnRecastOrSourceRemoval",
            // Task L3 rewrote Shield Aura as v2 (endEffectIfNoHp converted); this tests v1's /api/feature cast. The live v2 cast is
            // liveV2ShieldAuraRecastMovesOnlyTheCastingActorsProtection.
            "shieldAuraRecastMovesOnlyTheCastingActorsProtection",
            // Task L2c rewrote the Guardian class entry as v2 (Unstoppable's mitigation converted); this tests v1's /api/feature advance.
            // The live v2 claim is liveV2UnstoppableAdvancesOncePerDamageRollEndsOnOverflowAndSceneEnd.
            "unstoppableAdvancesOncePerDamageRollEndsOnOverflowAndSceneEnd",
            // Task L2b rewrote the Juggernaut mastery (Pummeljoy) as v2; these test v1's /api/roll-reward claim, where the client names no
            // bonus. The live v2 claim is liveV2PummeljoyJoinsTheSingleClaimLikeV1 and convertedCriticalMeleeRewardJoinsTheSingleClaimLikeV1.
            "pummeljoyCriticalMeleeRewardsAreAtomicCappedAndClaimedOnlyOnce",
            "companionMeleeAttackInheritsOwnerCriticalBenefitsButNotWhenUnavailableOrOutOfRange",
            // Task L2a rewrote the Werewolf as v2 (its Wolf Form mitigation converted); its v1 host path stays for v1 sources.
            "wolfHopeStressRequiresActiveFormAcceptsCriticalAndRejectsFearOrDuplicate",
            // Task K1 rewrote the help sources as v2; v1's help request stays for v1 sources (stored copies, homebrew).
            "helpDiceFollowActiveHelperFeaturesAndRemainSnapshottedInTheBuff", "helpFeatureVariantsPreserveTheirHopeCostsAndIndependentUseLimits",
            "helpAllyAppliesHelperArmorOnceAndTacticianExperienceCostsRecipientHope", "enchantedAidSwapsAllySpellcastDiceIndependentlyOfHelpAndOnlyOncePerLongRest",
            // Task I4b rewrote these entries as v2; their v1 host paths stay for v1 sources (stored copies, homebrew).
            "consumedLuckCharmResolvesCanonicalRerollAndEndsItsBuffOnActionDamageAndOrdinaryDice",
            "manipulateMagicSelectsOneActionBenefitAndPaysStressOnceWithoutChangingDualityDice",
            "notGoodEnoughRerollsOnlyEligibleDamageDiceAndPersistsTheUpdatedRoll",
            "sorcererDamageSelectionEditsTheOriginalRollAtomicallyAndRejectsStaleDuplicateAndPhysicalChoices",
            "weaponSpecialistRerollsOnlySlayerOnesOncePerLongRestOnAttackAndDamage",
            "warlockPatronActionsValidateSpendRollHealAndShareRestLimits",
            "warlockReachDiminishAndRepeatableRerollsValidateChatContextAndPersist",
            "warlockV1HostAndV2BatchesLeaveTheSameFavorAndHp",
            "anEffectAClaimAppliesReplacesTheSameCastersEffectAndKeepsAnotherCastersOne",
            "arcanaTouchedSwapRequiresFourActiveCardsAndSharesRestLimit",
            "assassinReactionsValidateRollKindsPayCostsAndPersistTheMark",
            // Task H1: a v1-format Deathrun source keeps v1's host run until task M retires v1.
            "boneValorDeathrunCommitsFirstDiceThenReusesAndRejectsStaleCounters", "deathrunWithBrawlersStrikeRemovesDiceFromEitherOriginalPool",
            "banishHostRollMatchesTheSharedParityFixture",
            // Task J2 rewrote the Beastbound entries as v2; the v1 host feature reaction stays for v1 sources until task M.
            "companionHopeCommandOffersOnePersistedAdvantageReactionAndRejectsUnavailableCompanions",
            // Task K2 rewrote the Blood Hunter entry as v2 (the Warlock tests are listed above).
            "grimPsychometryRequiresSuccessfulFeatureRollAndChargesStressOnce",
            "banishRollStoresHighestDieAndRejectsInactiveCardAndNonpositiveTrait",
            "blinkOutValidatesSuccessActiveCardAndHopeBeforeSpending",
            "bloodbathRollPaysHopeAndRestUseAtomicallyAndAlliesPayStressForOneRecovery",
            "boneValorSupportTankRerollsAllyAndChargesOnlyFeatureOwnerAtomically",
            "boneValorUtilityActionsRollActualDiceAndPersistTheirPaymentAndChat",
            "chargeReactionsRollFixedDamageOnceForBothAncestries",
            "contactsDieBonusConsumesOneEffectUpdatesTheRollAndAwardsAdjustedCriticals",
            "copycatListsUniqueOtherActorLoadoutsChargesRoundedHopeAndExpiresOnSourceVaulting",
            "counterspellVaultsOnlyAfterSuccessfulReactionAndBlightingChoicesAreExclusive",
            "courageRejectsReactionsAndClaimsEachFailedFearRollOnce",
            "dreadDarkArmyRequiresASuccessAndDireStrikeRemovesFearOnlyFromWeaponDamage",
            "dreadHideousRetributionPaysStressOnlyAfterItsReactionAndDamnationRollsSelectedStress",
            "dreadImmediateDamageUsesSpellcastAndDarkfireChargesTheSelectedPositiveHope",
            "dreadSiphonHealingIsBoundToDamageAndRemainsAvailableAfterItsLongRestUse",
            "dreadTouchedPreventsFearOnlyForEligibleRollsWithoutUsingRestBonus",
            "dreadVeilAndMistEndWithSceneAndMistAlsoEndsOnAnAction",
            "feedValidatesFangsAndAmountPaysStressCapsTokensAndRejectsDuplicateClaims",
            "flightActivatesOnlyAfterSuccessAndItsLastTransactionalActionRemovesTheBuff",
            "foragerSixOffersOneInventoryChoiceAndThePartyCarryLimitRejectsFurtherForaging",
            "glancingBlowAcceptsNormalDamageOptionsButRejectsStaleOrForgedWeaponPoolsWithoutCost",
            "glancingBlowAcceptsV2DamageOptionsReadThroughTheAccessor",
            "glancingBlowAtomicallyPaysOnceAndRollsOnlyTheFailedAttacksWeaponPrivately",
            "graceCastFollowUpsSpendRestUsesOnlyWhenActivatedFromChat",
            "heartOfAPoetAddsAHostRolledD4ToTheOriginalActionOnce",
            "layerRollOfV1RollsADieForEachLayerAndDestroysOneLayerOrAll",
            "maestroAndRousingSpeechClaimsValidateChoicesCapacityAndSession",
            "maestrosV2ClaimsAreOfferedOnV1RallyAndClaimedThroughTheClaimBatch",
            "nemesisSwapsActualAttackDiceAndBreakdownOnceWithAnActiveBuff",
            "nestedDomainReactionsUseCanonicalBooksAndRejectVaultedSources",
            "octarineWallSuccessCommitsFearUseAndDamageReportTogether",
            "recipeDowntimeMovesCraftTheirCatalogConsumableWithinTheCarryCap",
            "sanguineFeastChoicesShareOnePaymentAndRefundOnlyTheirCasterOnce",
            "shadowedGritRejectsReactionsButAllowsFearActionRolls",
            "shareTheBurdenTransfersStressAndHopeAtomicallyToOnlyOneClaimant",
            // Task I5: Mass Disguise and Night Terror are v2 in the live catalog; this keeps testing v1's special card path.
            "specialCardsCommitPermanentChoicesCountdownAndLiveFearWithRestLimit",
            "stealthExpertiseRejectsOwnAndAllyAttacksButAcceptsNonAttackFearActions",
            "thoughtDelverPublishesSpellcastFollowUpOnlyAfterHopePayment",
            "thriveInChaosRequiresDamagePaysStressAndPostsOneFeatureReport",
            "troublemakerKeepsHighestD4AndEndlessCharismaRevisesOnlyChosenDie",
            "v2ChatClaimAfterAHostingSessionRestartIsRefusedLikeV1",
            "v2ChatClaimMatchesV1BattleCryAndAllowsOneClaimPerPlayer",
            "v2ChatClaimsKeepV1sExclusiveMaxClaimsSourceOnlyAndSourceOwnerRules",
            "v2ClaimsOfRousingStrikeHealingFieldAndBottledSongMatchV1sClaims",
            "v2NemesisSwapsAPostedAttackThroughTheAutomationBatchLikeV1",
            "v2ShareTheBurdenMatchesV1sStressTransferAndOnlyOneClaimantGetsIt",
            "v2TriggerEntriesApplyTheSameStateAsV1",
            "viciousEntangleChatActionsRollDamageAndPayHopeWithoutBypassingTriggerValidation",
            "weaponTriggersApplyOnlyToTheirOwnWeaponAndRunSuccessCheckSteps",
            "wildSurgeRejectsStaleBonusesAndItsSeventhTokenEndsTheFormWithStressAndChat",
            // Task I7 rewrote the Pact of the Wrathful specialization (Menacing Reach, Diminish My Foes) as v2; the other Warlock
            // tests are listed above (I4b).
            "menacingReachV1HostMatchesTheI7Fixture",
            // Task K3 rewrote Stunning Sunlight as v2; v1's host path stays for v1 sources.
            "splendorSunlightV1HostRollsBothDamageCasesAndMatchesTheK3Fixture",
            // Task K4 rewrote the Troubadour foundation (the songs) as v2; the v2 song tests are beside them.
            "bardSongsApplyOwnerBenefitsAndPersistOneClaimPerPlayerWithVirtuosoLimits", "interruptedSongClaimRecoversTheSheetAndMarkerBeforeRetrying",
            // Task I8 rewrote the Winged Sentinel (Ethereal Visage) as v2; /api/roll-reward {reward: "removeFear"} stays for v1 sources.
            "etherealVisageRemovesFearInsteadOfHopeAndCannotClaimBothOrUseReactions",
            // Task K7 rewrote these entries as v2 (host-linked actors: target actions, transferHope, distributeHope, the Splendor healing
            // kinds and the released Summoner entries); their v1 feature endpoint stays for v1 sources. The live v2 behaviour is tested
            // through the batch by AutomationBatchK7Test (Hallowed Hope's extra Hope die by AutomationBatchG2eTest), and Invigoration's
            // restore of a live v2 counter below.
            "closeKnitValidatesAmountAndAllyThenTransfersHopeAndCountsOneUse", "closeKnitReportKeepsDefaultTextWithoutConfiguredTexts",
            "configuredReportTextsReplaceTitleAndLinesOfHostActions", "devoutSparingTouchHasTwoSharedUsesAndReportsSelfRecipient",
            "druidRegenerationRollsHealingOnTheHostAndReportsActualRecovery", "mendingTouchSharesUpgradeLimitButNotBaseHealing",
            "splendorHealingHandsUsesActualSuccessAndTargetLongRestLock", "splendorInvigorationOffersSpentUsesAndRestoresExactlyOneFromHostDice",
            "splendorSalvationAllocationsAreAtomicAndBoundedByStressAndWounds", "splendorSecondWindAcceptsHiddenDifficultyButRejectsKnownFailedAttack",
            "splendorSecondWindReportsAllyStressInTitleCase", "splendorSecondWindSharesCardAndAttackLimitAndOnlyHopeCanTargetAllies",
            "summonerAidOfTheSpiritsDistributesExactlyTwoHopeToOtherPlayersAndPaysItsCost",
            "summonerHallowedHopeRollsTheExtraHopeDieSpendsItAndDismissesTheManifestationWhenEmpty",
            "summonerHopefulStrikeUsesTheArchangelDieOnlyWithAThirdCircleAndSpendsOneAngel",
            "summonerHungerSpendsACorpseOnlyOnASuccessfulCastAndReportsManualDamage",
            // The Necromancy mastery (L2b converted its Knightly Bulwark; K7 released it): its v2 Deathly Warrior is in k7-host-linked-actors.test.ts.
            "summonerDeathKnightRequiresTheFourthCircleConvertsHopeToFearAndRejectsDuplicateUse",
            // Task K8 rewrote Resurrection, Reassurance and the Bard class (Rally, allActors) as v2; their v1 feature endpoint stays for v1
            // sources. The live v2 behaviour: liveV2ResurrectionVaultsItsCardForGoodThroughTheBatch,
            // liveV2ReassuranceRerollsAnotherPlayersRollAndRefusesItsOwnPlayers and liveV2RallyGivesEveryCharacterWithASheetTheBardsDie.
            "splendorResurrectionVaultsPermanently", "splendorReassuranceRerollsOtherPlayersDiceOnHostAndPreservesModifiers",
            "bardRallyGrantsResolvedDiceToOfflineActorsAndClearsThemOnlyOnNewSessions",
            // Task G3x rewrote the Druid class entry as v2 (Cannonball's featureAction converted); these test v1's /api/feature claim and
            // trigger paths. The live v2 behaviour: liveV2CannonballInvitationCanBeClaimedByExactlyOneAllyUsingTheChosenTrait and
            // liveV2BeastformMeleeTriggersUseTheFormWeaponAndClaimOncePerRoll.
            "cannonballInvitationCanBeClaimedByExactlyOneAllyUsingTheChosenTrait", "beastformMeleeTriggersUseTheFormWeaponInsteadOfEquippedWeapons",
            // Task RD4 rewrote Life Ward as v2 (a targeted action whose ward effect declares deathMove lifeWard); v1's feature endpoint
            // (its Life Ward branch) stays for v1 sources. The live v2 behaviour: liveV2LifeWardMovesOnRecastEndsOnTheCastersLongRestAndSavesAtLastHp.
            "deathExtensionsLifeWardSupportsOfflineAlliesRecastLongRestAndLastHpSaves");
    /** The catalog folder this test reads: the live one, or the pre-R3 v1 one for {@link #V1_ENGINE_TESTS}. */
    private Path catalogs = LIVE;

    @BeforeEach
    void chooseCatalogs(org.junit.jupiter.api.TestInfo info) {
        catalogs = info.getTestMethod().map(method -> V1_ENGINE_TESTS.contains(method.getName())).orElse(false)
                ? V1Catalogs.directory() : LIVE;
    }

    @Test
    void versionedStressSavesReturnAutomaticVulnerabilityAndPreserveOutsideSources() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("stress-hero").name("Hero").ownerId(playerId()).build());
        ObjectNode initial = MAPPER.createObjectNode();
        initial.putObject("stress").put("slots", 6).put("on", 5);
        initial.putArray("effects");
        store.saveSheet(campaign.getId(), "stress-hero", initial.toString());
        String cookie = cookie();
        String uri = "http://localhost:" + port + "/api/sheet/stress-hero";
        var loaded = http.send(HttpRequest.newBuilder(URI.create(uri)).header("Cookie", cookie).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        var data = MAPPER.readTree(loaded.body());
        var sheet = (ObjectNode) data.path("sheet");
        sheet.withObject("/stress").put("on", 6);
        var full = http.send(HttpRequest.newBuilder(URI.create(uri)).header("Cookie", cookie)
                .header("Content-Type", "application/json").header("If-Match", data.path("version").asText())
                .PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, full.statusCode(), full.body());
        var result = MAPPER.readTree(full.body());
        assertTrue(result.path("sheet").path("effects").get(0).path("appliedByFullStress").asBoolean());
        sheet = (ObjectNode) result.path("sheet");
        sheet.withArray("effects").addObject().put("id", "outside").put("name", "Vulnerable").put("kind", "debuff");
        sheet.withObject("/stress").put("on", 5);
        var cleared = http.send(HttpRequest.newBuilder(URI.create(uri)).header("Cookie", cookie)
                .header("Content-Type", "application/json").header("If-Match", result.path("version").asText())
                .PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, cleared.statusCode(), cleared.body());
        var effects = MAPPER.readTree(cleared.body()).path("sheet").path("effects");
        assertEquals(1, effects.size());
        assertEquals("outside", effects.get(0).path("id").asText());
        var stale = http.send(HttpRequest.newBuilder(URI.create(uri)).header("Cookie", cookie)
                .header("Content-Type", "application/json").header("If-Match", data.path("version").asText())
                .PUT(HttpRequest.BodyPublishers.ofString(initial.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(409, stale.statusCode());
    }

    private HttpResponse<String> preferencesHttp(String cookie, String token, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/preferences"));
        if (cookie != null) request.header("Cookie", cookie);
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (body == null) request.GET();
        else request.header("Content-Type", "application/json").PUT(HttpRequest.BodyPublishers.ofString(body));
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> artworkHttp(String actorId, String cookie, String token, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/actors/" + actorId + "/artwork"));
        if (cookie != null) request.header("Cookie", cookie);
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (body == null) request.GET();
        else request.header("Content-Type", "application/json").PUT(HttpRequest.BodyPublishers.ofString(body));
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void characterTokenArtworkKeepsSourceAndCropAndEnforcesOwnershipAndDisabledActors() throws Exception {
        var actor = Campaign.Actor.builder().id("token-art").name("Actor").ownerId(playerId()).build();
        campaign.getActors().add(actor);
        var other = Campaign.Actor.builder().id("other-art").name("Other").ownerId("other").build();
        campaign.getActors().add(other);
        String cookie = cookie();
        assertEquals(401, artworkHttp(actor.getId(), null, null, null).statusCode());
        assertEquals(403, artworkHttp(other.getId(), cookie, null, null).statusCode());
        var initial = MAPPER.readTree(artworkHttp(actor.getId(), cookie, null, null).body());
        assertEquals(campaign.player(playerId()).getColor(), initial.path("color").asText());
        assertEquals(1, initial.path("sizeTiles").asDouble());
        assertFalse(initial.has("source"));
        assertEquals(400, artworkHttp(actor.getId(), cookie, null, "{\"color\":\"#ff0000\"}").statusCode());
        var bytes = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(8, 4, java.awt.image.BufferedImage.TYPE_INT_ARGB), "png", bytes);
        ObjectNode request = MAPPER.createObjectNode().put("color", "#ff0000").put("sizeTiles", 1.5)
                .put("zoom", 2).put("centerX", .25).put("centerY", .75)
                .put("source", "forged").put("border", false).put("shape", "square")
                .put("image", "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(bytes.toByteArray()));
        var saved = artworkHttp(actor.getId(), cookie, null, request.toString());
        assertEquals(200, saved.statusCode(), saved.body());
        assertFalse(MAPPER.readTree(saved.body()).path("artwork").asText().isBlank());
        var persisted = store.load(campaign.getId()).actor(actor.getId());
        assertEquals(1.5, persisted.getTokenArtwork().getSizeTiles());
        assertEquals(.25, persisted.getTokenArtwork().getCenterX());
        assertFalse("forged".equals(persisted.getTokenArtwork().getSource()));
        var rendered = javax.imageio.ImageIO.read(store.artworkPath(campaign.getId(), actor.getArtwork()).toFile());
        assertEquals(0, rendered.getRGB(0, 0) >>> 24);
        assertEquals(java.awt.Color.RED.getRGB(), rendered.getRGB(128, 2));
        request.remove("image");
        request.put("color", "#0000ff").put("sizeTiles", 2);
        assertEquals(200, artworkHttp(actor.getId(), cookie, null, request.toString()).statusCode());
        assertEquals(persisted.getTokenArtwork().getSource(), actor.getTokenArtwork().getSource());
        var loaded = MAPPER.readTree(artworkHttp(actor.getId(), cookie, null, null).body());
        assertEquals("#0000ff", loaded.path("color").asText());
        assertEquals(2, loaded.path("sizeTiles").asDouble());
        assertFalse(loaded.path("source").asText().isBlank());
        String previous = actor.getArtwork();
        request.put("sizeTiles", .75);
        assertEquals(400, artworkHttp(actor.getId(), cookie, null, request.toString()).statusCode());
        assertEquals(previous, actor.getArtwork());
        actor.setDisabled(true);
        assertEquals(403, artworkHttp(actor.getId(), cookie, null, request.toString()).statusCode());
        String grant = URI.create(server.dmSheetUrl(actor.getId())).getFragment();
        request.put("sizeTiles", 1);
        assertEquals(200, artworkHttp(actor.getId(), null, grant, request.toString()).statusCode());
        assertEquals(403, artworkHttp(other.getId(), null, grant, null).statusCode());
        server.revokeDmSheet("http://127.0.0.1:" + port + "/sheet/" + actor.getId() + "#" + grant);
        assertEquals(403, artworkHttp(actor.getId(), null, grant, null).statusCode());
    }

    @Test
    void domainCardPreferencesAreAuthenticatedValidatedAndPersistedPerAccount() throws Exception {
        assertEquals(401, preferencesHttp(null, null, null).statusCode());
        assertEquals(401, preferencesHttp(null, null, "{\"domainCardView\":\"list\"}").statusCode());
        String cookie = cookie();
        var initial = preferencesHttp(cookie, null, null);
        assertEquals(200, initial.statusCode());
        assertEquals("card", MAPPER.readTree(initial.body()).path("domainCardView").asText());
        assertFalse(MAPPER.readTree(initial.body()).has("passwordHash"));
        Campaign.Player bob = Campaign.Player.builder().name("Bob").build();
        campaign.getPlayers().add(bob);
        for (String body : List.of("{}", "null", "{", "{\"domainCardView\":1}", "{\"domainCardView\":\"grid\"}"))
            assertEquals(400, preferencesHttp(cookie, null, body).statusCode(), body);
        var saved = preferencesHttp(cookie, null, "{\"domainCardView\":\"list\",\"playerId\":\"" + bob.getId() + "\"}");
        assertEquals(200, saved.statusCode(), saved.body());
        assertEquals("list", campaign.player(playerId()).getDomainCardView());
        assertEquals("card", bob.getDomainCardView());
        assertEquals("card", campaign.getDmDomainCardView());
        assertEquals("list", store.load(campaign.getId()).player(playerId()).getDomainCardView());
        assertEquals("list", MAPPER.readTree(preferencesHttp(cookie, null, null).body()).path("domainCardView").asText());
        assertEquals("card", MAPPER.readValue("{\"name\":\"Legacy\"}", Campaign.Player.class).getDomainCardView());
    }

    @Test
    void domainCardPreferencesKeepDmAndPlayerChoicesSeparateAndRejectExpiredGrants() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("preference-sheet").name("Sheet").ownerId(playerId()).build());
        String token = URI.create(server.dmSheetUrl("preference-sheet")).getFragment();
        var saved = preferencesHttp(null, token, "{\"domainCardView\":\"list\"}");
        assertEquals(200, saved.statusCode(), saved.body());
        assertEquals("dm:" + campaign.getId(), MAPPER.readTree(saved.body()).path("userId").asText());
        assertEquals("list", store.load(campaign.getId()).getDmDomainCardView());
        assertEquals("card", campaign.player(playerId()).getDomainCardView());
        assertEquals(403, preferencesHttp(null, "invalid", null).statusCode());
    }

    @Test
    void domainCardPreferenceSaveFailureRestoresThePreviousChoice() throws Exception {
        String cookie = cookie();
        Path file = store.root().resolve(campaign.getId()).resolve("campaign.json");
        java.nio.file.Files.delete(file);
        java.nio.file.Files.createDirectory(file);
        java.nio.file.Files.writeString(file.resolve("block"), "block replacement");
        var saved = preferencesHttp(cookie, null, "{\"domainCardView\":\"list\"}");
        assertEquals(500, saved.statusCode(), saved.body());
        assertEquals("card", campaign.player(playerId()).getDomainCardView());
        assertTrue(MAPPER.readTree(saved.body()).path("error").asText().contains("Could not save"));
    }

    @Test
    void copycatListsUniqueOtherActorLoadoutsChargesRoundedHopeAndExpiresOnSourceVaulting() throws Exception {
        compendiumDir = catalogs;
        JsonNode catalog = MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile()).path("entries");
        JsonNode definition = java.util.stream.StreamSupport.stream(catalog.spliterator(), false)
                .filter(entry -> "Copycat".equals(entry.path("name").asText())).findFirst().orElseThrow();
        ObjectNode own = (ObjectNode) MAPPER.readTree("""
                {"level":9,"hope":{"on":6,"slots":6},"hp":{"on":0,"slots":6},"stress":{"on":0,"slots":6},
                "traits":[{"name":"Presence","mod":2,"spellcast":true}],"effects":[],"resources":{},"usage":{},"loadout":[],"vault":[]}
                """);
        own.withArray("loadout").add(definition.deepCopy());
        ObjectNode other = own.deepCopy();
        other.putArray("loadout").addObject().put("name", "Flight");
        other.withArray("loadout").addObject().put("name", "Armorer");
        ObjectNode duplicate = other.deepCopy();
        duplicate.putArray("loadout").addObject().put("name", "Flight");
        for (String id : List.of("copycat", "source", "duplicate"))
            campaign.getActors().add(Campaign.Actor.builder().id(id).name(id).ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "copycat", own.toString());
        store.saveSheet(campaign.getId(), "source", other.toString());
        store.saveSheet(campaign.getId(), "duplicate", duplicate.toString());
        String cookie = cookie();
        HttpResponse<String> choices = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/copycat/copycat"))
                .header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, choices.statusCode(), choices.body());
        JsonNode candidates = MAPPER.readTree(choices.body()).path("cards");
        assertEquals(2, candidates.size());
        assertEquals("Flight", candidates.get(0).path("card").path("name").asText());
        assertEquals("Armorer", candidates.get(1).path("card").path("name").asText());
        String actionId = definition.path("automation").path("actions").get(0).path("id").asText();
        ObjectNode request = MAPPER.createObjectNode().put("actorId", "copycat").put("key", "card:Copycat")
                .put("actionId", actionId).put("copyActorId", "copycat").put("copyCardName", "Copycat");
        assertEquals(400, featureHttp(cookie, request).statusCode());
        request.put("copyActorId", "source").put("copyCardName", "Flight");
        HttpResponse<String> copied = featureHttp(cookie, request);
        assertEquals(200, copied.statusCode(), copied.body());
        JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "copycat"));
        assertEquals(4, saved.path("hope").path("on").asInt());
        assertEquals(1, saved.path("usage").path("card:Copycat").path("used").asInt());
        assertEquals("Flight", saved.path("loadout").get(0).path("borrowedCard").path("card").path("name").asText());
        assertEquals("Copycat/Flight/flight", saved.path("loadout").get(0).path("borrowedCard").path("card")
                .path("automation").path("resources").get(0).path("id").asText());
        campaign.actor("source").setDisabled(true);
        var filtered = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/copycat/copycat"))
                .header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, filtered.statusCode(), filtered.body());
        assertEquals(1, MAPPER.readTree(filtered.body()).path("cards").size());
        assertEquals("duplicate", MAPPER.readTree(filtered.body()).path("cards").get(0).path("actorId").asText());
        var savedWhileDisabled = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/copycat"))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(saved.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, savedWhileDisabled.statusCode(), savedWhileDisabled.body());
        assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "copycat")).path("loadout").get(0).has("borrowedCard"));
        campaign.actor("source").setDisabled(false);
        assertEquals(400, featureHttp(cookie, request).statusCode());
        assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), "copycat")).path("hope").path("on").asInt());
        JsonNode vaulted = other.withArray("loadout").remove(0);
        other.withArray("vault").add(vaulted);
        HttpResponse<String> sourceSave = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/source"))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(other.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, sourceSave.statusCode(), sourceSave.body());
        JsonNode expired = MAPPER.readTree(store.loadSheet(campaign.getId(), "copycat"));
        assertFalse(expired.path("loadout").get(0).has("borrowedCard"));
        assertTrue(expired.path("usage").has("card:Copycat"));
        assertFalse(expired.path("resources").has("Copycat/Flight/flight"));
    }

    /** The live catalogs, except that Copycat is the v1 entry (a stored or homebrew v1 source), for the v1-borrows-v2 cases of task J3. */
    private Path catalogsWithV1Copycat() throws Exception {
        Path mixed = Files.createDirectories(temp.resolve("v1-copycat-catalog"));
        try (var files = Files.list(LIVE)) {
            for (Path file : files.filter(path -> path.getFileName().toString().endsWith(".json")).toList())
                Files.copy(file, mixed.resolve(file.getFileName().toString()), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        ObjectNode cards = (ObjectNode) MAPPER.readTree(LIVE.resolve("domain-cards.json").toFile());
        JsonNode v1 = java.util.stream.StreamSupport.stream(V1Catalogs.catalog("domain-cards.json").path("entries").spliterator(), false)
                .filter(entry -> "Copycat".equals(entry.path("name").asText())).findFirst().orElseThrow();
        assertTrue(v1.path("automation").has("actions"), "the archived Copycat is v1");
        var entries = (com.fasterxml.jackson.databind.node.ArrayNode) cards.path("entries");
        for (int i = 0; i < entries.size(); i++)
            if ("Copycat".equals(entries.get(i).path("name").asText())) entries.set(i, v1);
        Files.writeString(mixed.resolve("domain-cards.json"), cards.toString());
        return mixed;
    }

    private ObjectNode copycatTable(JsonNode copycatCard) throws Exception {
        ObjectNode own = (ObjectNode) MAPPER.readTree("""
                {"level":9,"hope":{"on":6,"slots":6},"hp":{"on":0,"slots":6},"stress":{"on":0,"slots":6},
                "traits":[{"name":"Presence","mod":2,"spellcast":true}],"effects":[],"resources":{},"usage":{},"loadout":[],"vault":[]}
                """);
        ObjectNode row = (ObjectNode) copycatCard.deepCopy();
        row.put("instanceId", "copycat-1");
        own.withArray("loadout").add(row);
        ObjectNode lender = own.deepCopy();
        lender.putArray("loadout").addObject().put("name", "Flight").put("instanceId", "flight-1");
        for (String id : List.of("copycat", "source"))
            campaign.getActors().add(Campaign.Actor.builder().id(id).name(id.equals("source") ? "Lena" : id).ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "copycat", own.toString());
        store.saveSheet(campaign.getId(), "source", lender.toString());
        return lender;
    }

    /** What playing a borrowed v2 Flight leaves on the borrower's sheet: saved state under its source key, an effect and a pool value. */
    private void playBorrowedFlight(String actorId) throws Exception {
        ObjectNode sheet = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), actorId));
        ObjectNode state = sheet.withObject("/automationState");
        state.put("version", 1);
        ObjectNode sources = state.withObject("/sources");
        sources.putObject("copycat-1/borrowed").<ObjectNode>set("source", MAPPER.createObjectNode().put("kind", "borrowed").put("name", "Flight"))
                .putObject("counters").putObject("flight").put("used", 1).put("per", "rest");
        sources.putObject("copycat-1/borrowed/spell:Lift").<ObjectNode>set("source", MAPPER.createObjectNode().put("kind", "spell").put("name", "Lift"));
        // Another character's record that merely shares the prefix characters is not the borrowed card's.
        sources.putObject("copycat-10/borrowed").<ObjectNode>set("source", MAPPER.createObjectNode().put("kind", "borrowed").put("name", "Other"));
        sheet.withArray("effects").addObject().put("id", "flying-1").put("name", "Copycat/Flight: Flying").put("kind", "buff").put("until", "rest")
                .put("source", "Flight").put("sourceActorId", actorId).put("sourceKey", "copycat-1/borrowed").putObject("params");
        sheet.withArray("effects").addObject().put("id", "own-1").put("name", "Own effect").put("kind", "buff").put("until", "rest")
                .put("source", "Copycat").put("sourceActorId", actorId).put("sourceKey", "copycat-1").putObject("params");
        sheet.withObject("/resources").put("Copycat/Flight/flight", 2);
        store.saveSheet(campaign.getId(), actorId, sheet.toString());
    }

    private void assertBorrowedFlightEnded(JsonNode sheet) {
        assertFalse(sheet.path("loadout").get(0).has("borrowedCard"));
        assertFalse(sheet.path("automationState").path("sources").has("copycat-1/borrowed"));
        assertFalse(sheet.path("automationState").path("sources").has("copycat-1/borrowed/spell:Lift"));
        assertTrue(sheet.path("automationState").path("sources").has("copycat-10/borrowed"), "another character's record stays");
        assertEquals(List.of("own-1"), java.util.stream.StreamSupport.stream(sheet.path("effects").spliterator(), false)
                .map(effect -> effect.path("id").asText()).toList());
        assertFalse(sheet.path("resources").has("Copycat/Flight/flight"));
    }

    /**
     * Task J3 (R3 carried item): a v1 Copycat (a stored or homebrew v1 source) borrows a live v2 card (Flight) through
     * {@code /api/copycat}: the list shows Flight's v2 rules, the borrow charges v1's Hope and use and embeds the v2 copy, and the
     * source vaulting the card ends it with the v2 state keys, effects and pool that playing it left.
     */
    @Test
    void aV1CopycatBorrowsALiveV2CardThroughTheHostAndTheVaultingClearsItsV2State() throws Exception {
        compendiumDir = catalogsWithV1Copycat();
        JsonNode copycatCard = java.util.stream.StreamSupport.stream(MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile())
                .path("entries").spliterator(), false).filter(entry -> "Copycat".equals(entry.path("name").asText())).findFirst().orElseThrow();
        ObjectNode lender = copycatTable(copycatCard);
        String cookie = cookie();
        HttpResponse<String> choices = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/copycat/copycat"))
                .header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, choices.statusCode(), choices.body());
        JsonNode listed = MAPPER.readTree(choices.body()).path("cards").get(0).path("card");
        assertEquals("Flight", listed.path("name").asText());
        assertTrue(listed.path("automation").has("rules"), "Flight is a v2 card in the live catalog");
        ObjectNode request = MAPPER.createObjectNode().put("actorId", "copycat").put("key", "card:Copycat")
                .put("actionId", copycatCard.path("automation").path("actions").get(0).path("id").asText())
                .put("copyActorId", "source").put("copyCardName", "Flight");
        HttpResponse<String> copied = featureHttp(cookie, request);
        assertEquals(200, copied.statusCode(), copied.body());
        JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "copycat"));
        assertEquals(4, saved.path("hope").path("on").asInt());
        assertEquals(1, saved.path("usage").path("card:Copycat").path("used").asInt());
        JsonNode borrowed = saved.path("loadout").get(0).path("borrowedCard");
        assertEquals("source", borrowed.path("sourceActorId").asText());
        assertEquals("Flight", borrowed.path("card").path("name").asText());
        assertTrue(borrowed.path("card").path("automation").has("rules"));
        assertFalse(saved.path("resources").has("Copycat/Flight/flight"), "a v2 pool is not seeded");
        // The borrowed v2 card is a source of its own: it is keyed by the Copycat row's instance ID.
        assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "copycat")).path("loadout").size());
        playBorrowedFlight("copycat");
        ObjectNode other = lender.deepCopy();
        JsonNode vaulted = other.withArray("loadout").remove(0);
        other.withArray("vault").add(vaulted);
        HttpResponse<String> sourceSave = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/source"))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(other.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, sourceSave.statusCode(), sourceSave.body());
        assertBorrowedFlightEnded(MAPPER.readTree(store.loadSheet(campaign.getId(), "copycat")));
        assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "copycat")).path("usage").has("card:Copycat"), "the use stays spent");
    }

    /**
     * Task J3: the live (v2) Copycat borrows through the automation batch the browser builds (the fixture the browser test pins),
     * leaving the sheet v1's host action left (Hope, the spent use, the copied card), and ends the card like v1.
     */
    @Test
    void aV2CopycatBorrowsThroughTheBatchLikeV1AndTheVaultingClearsItsV2State() throws Exception {
        compendiumDir = LIVE;
        JsonNode copycatCard = java.util.stream.StreamSupport.stream(MAPPER.readTree(LIVE.resolve("domain-cards.json").toFile())
                .path("entries").spliterator(), false).filter(entry -> "Copycat".equals(entry.path("name").asText())).findFirst().orElseThrow();
        assertTrue(copycatCard.path("automation").has("rules"), "Copycat is v2 in the live catalog");
        ObjectNode lender = copycatTable(copycatCard);
        String cookie = cookie();
        JsonNode hydrated = MAPPER.readTree(http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/copycat"))
                .header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString()).body()).path("sheet");
        String fixture = Files.readString(Path.of("src/test/resources/daggerheart/automation-v2/j3-copycat-batch.json"))
                .replace("ACTOR", "copycat").replace("LENDER", "source").replace("ROW", "copycat-1");
        ObjectNode request = (ObjectNode) MAPPER.readTree(fixture).path("request");
        JsonNode record = hydrated.path("automationState").path("sources").path("copycat-1");
        ((ObjectNode) request.path("sources").path("copycat-1")).set("expected", record.isMissingNode() ? MAPPER.nullNode() : record);

        // Refused before anything changes: a lender that vaulted the card, itself, Copycat, a disabled actor, another level.
        ObjectNode forged = request.deepCopy();
        ((ObjectNode) forged.path("operations").get(0)).put("actor", "copycat");
        assertEquals(400, automationBatchHttp(cookie, forged).statusCode());
        forged = request.deepCopy();
        ((ObjectNode) forged.path("operations").get(0)).put("card", "Copycat");
        assertEquals(400, automationBatchHttp(cookie, forged).statusCode());
        forged = request.deepCopy();
        ((ObjectNode) forged.path("operations").get(0)).put("level", 4);
        assertEquals(409, automationBatchHttp(cookie, forged).statusCode());
        forged = request.deepCopy();
        ((ObjectNode) forged.path("operations").get(0)).put("level", 9).put("maxLevel", 8);
        assertEquals(400, automationBatchHttp(cookie, forged).statusCode());
        campaign.actor("source").setDisabled(true);
        assertEquals(400, automationBatchHttp(cookie, request).statusCode());
        campaign.actor("source").setDisabled(false);
        assertFalse(MAPPER.readTree(store.loadSheet(campaign.getId(), "copycat")).path("loadout").get(0).has("borrowedCard"));
        assertEquals(6, MAPPER.readTree(store.loadSheet(campaign.getId(), "copycat")).path("hope").path("on").asInt());

        HttpResponse<String> committed = automationBatchHttp(cookie, request);
        assertEquals(200, committed.statusCode(), committed.body());
        JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "copycat"));
        // The outcome v1's host action leaves (aV1Copycat... above): 6 - ceil(3 / 2) Hope, the use spent, the catalog's Flight copied.
        assertEquals(4, saved.path("hope").path("on").asInt());
        assertEquals(1, saved.path("automationState").path("sources").path("copycat-1").path("counters").path("source").path("used").asInt());
        JsonNode borrowed = saved.path("loadout").get(0).path("borrowedCard");
        assertEquals("source", borrowed.path("sourceActorId").asText());
        assertEquals("Lena", borrowed.path("sourceActorName").asText());
        assertEquals("Flight", borrowed.path("card").path("name").asText());
        assertTrue(borrowed.path("card").path("automation").has("rules"));
        assertTrue(saved.path("compendiumRevision").asLong() > hydrated.path("compendiumRevision").asLong(0));
        assertTrue(dmMessages.stream().anyMatch(message -> message.path("text").asText().contains("Copied Flight from Lena")));
        // The same request again is a stale use of the spent counter.
        ObjectNode again = request.deepCopy();
        assertEquals(409, automationBatchHttp(cookie, again).statusCode());

        playBorrowedFlight("copycat");
        ObjectNode vaultedSheet = lender.deepCopy();
        JsonNode vaulted = vaultedSheet.withArray("loadout").remove(0);
        vaultedSheet.withArray("vault").add(vaulted);
        HttpResponse<String> sourceSave = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/source"))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(vaultedSheet.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, sourceSave.statusCode(), sourceSave.body());
        JsonNode expired = MAPPER.readTree(store.loadSheet(campaign.getId(), "copycat"));
        assertBorrowedFlightEnded(expired);
        assertEquals(1, expired.path("automationState").path("sources").path("copycat-1").path("counters").path("source").path("used").asInt(),
                "the Copycat's own use stays spent");

        // A lender that no longer holds the card is refused.
        ObjectNode late = request.deepCopy();
        ((ObjectNode) late.path("sources").path("copycat-1")).set("expected",
                expired.path("automationState").path("sources").path("copycat-1"));
        ((ObjectNode) late.path("operations").get(1)).put("before", 4).put("after", 2);
        ((ObjectNode) late.path("operations").get(2)).put("used", 2).put("max", 2);
        assertEquals(409, automationBatchHttp(cookie, late).statusCode());
        assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), "copycat")).path("hope").path("on").asInt());
    }

    private ObjectNode communitySheet(String name) throws Exception {
        compendiumDir = catalogs;
        JsonNode entry = java.util.stream.StreamSupport.stream(
                MAPPER.readTree(compendiumDir.resolve("communities.json").toFile()).path("entries").spliterator(), false)
                .filter(item -> name.equals(item.path("name").asText())).findFirst().orElseThrow();
        ObjectNode sheet = MAPPER.createObjectNode().put("level", 3);
        sheet.set("heritage", entry.path("features").deepCopy());
        for (JsonNode feature : sheet.path("heritage")) ((ObjectNode) feature).put("source", "Community - " + name);
        sheet.putObject("usage");
        sheet.putObject("resources");
        sheet.putObject("hope").put("on", 5).put("slots", 6);
        sheet.putObject("hp").put("on", 4).put("slots", 6);
        sheet.putObject("stress").put("on", 3).put("slots", 6);
        sheet.putObject("armorTrack").put("on", 3).put("slots", 6);
        return sheet;
    }

    private HttpResponse<String> featureHttp(String cookie, ObjectNode body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/feature"))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void automationBatchCommitsAtomicallyAndTrustsOnlyStructurallyValidRolls() throws Exception {
        Campaign.Actor actor = Campaign.Actor.builder().id("batch-hero").name("Hero").ownerId(playerId()).build();
        campaign.getActors().add(actor);
        ObjectNode sheet = communitySheet("Seaborne");
        // The v2 "Rally" below is a synthetic copy; the maintained catalog's v1 Rally would win over it (task R2, catalog wins).
        compendiumDir = Files.createDirectories(temp.resolve("no-catalog"));
        // The workflow source declares the state it writes (task N2 checks setState against the v2 declarations).
        sheet.putArray("features").addObject().put("instanceId", "feature-1").put("name", "Rally").set("automation", MAPPER.readTree(
                "{\"rules\": [{\"id\": \"state\", \"trigger\": {\"type\": \"passive\"}, \"steps\": [{\"type\": \"state\", \"id\": \"usedToday\","
                        + " \"valueType\": \"boolean\", \"initial\": false}]}]}"));
        sheet.putObject("automationState").put("version", 1).putObject("sources")
                .putObject("feature-1").putObject("source").put("kind", "feature").put("name", "Rally");
        store.saveSheet(campaign.getId(), actor.getId(), sheet.toString());
        String sessionCookie = cookie();

        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", actor.getId()).put("rule", "rally");
        request.putObject("source").put("key", "feature-1").put("name", "Rally");
        ObjectNode sources = request.putObject("sources");
        sources.putObject("feature-1").set("expected",
                MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId())).path("automationState").path("sources").path("feature-1"));
        ((ObjectNode) sources.path("feature-1")).put("kind", "feature").put("name", "Rally");
        var operations = request.putArray("operations");
        ObjectNode change = operations.addObject().put("type", "change");
        change.putObject("resource").putObject("resource").put("actor", actor.getId()).put("track", "hope");
        change.put("operation", "clear").put("requested", 1).put("amount", 1).put("before", 5).put("after", 4);
        operations.addObject().put("type", "changeFear").put("operation", "gain")
                .put("requested", 1).put("before", 0).put("after", 1);
        operations.addObject().put("type", "setState").put("source", "feature-1").put("state", "usedToday").put("value", true);
        ObjectNode chatRoll = operations.addObject().put("type", "chatRoll").put("label", "Fortune");
        ObjectNode roll = chatRoll.putObject("roll").putObject("roll");
        roll.put("kind", "plain").putArray("tags");
        roll.put("weapon", false).put("magic", false).put("weaponName", "").put("weaponRange", "")
                .put("ownWeapon", false).put("damageSource", "").put("spellCard", "").put("spellDomain", "")
                .put("total", 99).put("hasDuality", false).put("hope", 0).put("fear", 0)
                .put("critical", false).put("outcome", "").put("successKnown", true).put("success", false)
                .put("difficulty", 9);
        roll.putArray("dice").addObject().put("face", 6).put("sides", 6).put("kept", true).put("source", "Rally").put("pool", "dice");

        var committed = automationBatchHttp(sessionCookie, request);
        assertEquals(200, committed.statusCode(), committed.body());
        JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId()));
        assertEquals(4, saved.path("hope").path("on").asInt());
        assertTrue(saved.path("automationState").path("sources").path("feature-1").path("state").path("usedToday").asBoolean());
        assertEquals(1, campaign.getFear());
        assertEquals(1, saved.path("featureRevision").asInt());
        JsonNode actionMessage = dmMessages.stream().filter(message -> "chat".equals(message.path("type").asText())
                && message.path("text").asText().startsWith("ACTION USED")).findFirst().orElseThrow();
        assertEquals(1, dmMessages.stream().filter(message -> "chat".equals(message.path("type").asText())
                && message.path("text").asText().startsWith("ACTION USED")).count());
        assertEquals(99, actionMessage.path("automationRolls").get(0).path("roll").path("roll").path("total").asInt());

        ObjectNode atomicFailure = request.deepCopy();
        ((ObjectNode) atomicFailure.path("sources").path("feature-1")).set("expected",
                saved.path("automationState").path("sources").path("feature-1").deepCopy());
        var failureOps = (com.fasterxml.jackson.databind.node.ArrayNode) atomicFailure.path("operations");
        failureOps.removeAll();
        ObjectNode failureChange = failureOps.addObject().put("type", "change");
        failureChange.putObject("resource").putObject("resource").put("actor", actor.getId()).put("track", "hope");
        failureChange.put("operation", "clear").put("requested", 1).put("amount", 1).put("before", 4).put("after", 3);
        failureOps.addObject().put("type", "modify");
        assertEquals(400, automationBatchHttp(sessionCookie, atomicFailure).statusCode());
        saved = MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId()));
        assertEquals(4, saved.path("hope").path("on").asInt());
        assertEquals(1, campaign.getFear());
        assertEquals(1, dmMessages.stream().filter(message -> "chat".equals(message.path("type").asText())
                && message.path("text").asText().startsWith("ACTION USED")).count());

        ObjectNode stale = request.deepCopy();
        ObjectNode currentSource = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId()))
                .path("automationState").path("sources").path("feature-1");
        ((ObjectNode) stale.path("sources").path("feature-1")).set("expected", currentSource);
        var staleOps = (com.fasterxml.jackson.databind.node.ArrayNode) stale.path("operations");
        staleOps.removeAll();
        ObjectNode staleChange = staleOps.addObject().put("type", "change");
        staleChange.putObject("resource").putObject("resource").put("actor", actor.getId()).put("track", "hope");
        staleChange.put("operation", "clear").put("requested", 1).put("amount", 1).put("before", 1).put("after", 0);
        var staleResponse = automationBatchHttp(sessionCookie, stale);
        assertEquals(409, staleResponse.statusCode());
        assertTrue(MAPPER.readTree(staleResponse.body()).has("sheet"));
        assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId())).path("hope").path("on").asInt());

        ObjectNode malformedRoll = stale.deepCopy();
        var malformedOps = (com.fasterxml.jackson.databind.node.ArrayNode) malformedRoll.path("operations");
        malformedOps.removeAll();
        ObjectNode malformed = malformedOps.addObject().put("type", "chatRoll").put("label", "Malformed")
                .putObject("roll").putObject("roll");
        malformed.put("kind", "plain").putArray("tags");
        malformed.put("weapon", false).put("magic", false).put("weaponName", "").put("weaponRange", "")
                .put("ownWeapon", false).put("damageSource", "").put("spellCard", "").put("spellDomain", "")
                .put("total", 4).put("hasDuality", false).put("hope", 1).put("fear", 0)
                .put("critical", false).put("outcome", "").put("successKnown", false).put("success", false).put("difficulty", 0)
                .putArray("dice");
        assertEquals(400, automationBatchHttp(sessionCookie, malformedRoll).statusCode());

        ObjectNode notOwned = request.deepCopy().put("actorId", "not-owned");
        assertEquals(403, automationBatchHttp(sessionCookie, notOwned).statusCode());
        ObjectNode missingTarget = request.deepCopy();
        var targetOps = (com.fasterxml.jackson.databind.node.ArrayNode) missingTarget.path("operations");
        targetOps.removeAll();
        ObjectNode targetChange = targetOps.addObject().put("type", "change");
        targetChange.putObject("resource").putObject("resource").put("actor", "not-active").put("track", "hope");
        targetChange.put("operation", "clear").put("requested", 1).put("amount", 1).put("before", 5).put("after", 4);
        assertEquals(403, automationBatchHttp(sessionCookie, missingTarget).statusCode());
    }

    @Test
    void automationBatchPostsTheClientReportsWithItsRollsOrNothingForAnEmptyList() throws Exception {
        Campaign.Actor actor = Campaign.Actor.builder().id("report-hero").name("Hero").ownerId(playerId()).build();
        campaign.getActors().add(actor);
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.putArray("features").addObject().put("instanceId", "feature-1").put("name", "Rally");
        store.saveSheet(campaign.getId(), actor.getId(), sheet.toString());
        String sessionCookie = cookie();
        java.util.function.IntFunction<ObjectNode> request = hope -> {
            ObjectNode body = MAPPER.createObjectNode().put("version", 1).put("actorId", actor.getId()).put("rule", "rally");
            body.putObject("source").put("key", "feature-1").put("name", "Rally");
            body.putObject("sources").putObject("feature-1").putNull("expected").put("kind", "feature").put("name", "Rally");
            ObjectNode spend = body.putArray("operations").addObject().put("type", "spend");
            spend.putObject("resource").putObject("resource").put("actor", actor.getId()).put("track", "hope");
            spend.put("amount", 1).put("before", hope).put("after", hope - 1);
            return body;
        };
        java.util.function.Supplier<java.util.List<JsonNode>> reports = () -> dmMessages.stream()
                .filter(message -> "chat".equals(message.path("type").asText()) && message.path("text").asText().startsWith("ACTION USED"))
                .toList();

        ObjectNode reported = request.apply(5);
        ObjectNode chatRoll = ((com.fasterxml.jackson.databind.node.ArrayNode) reported.path("operations")).addObject()
                .put("type", "chatRoll").put("label", "Fortune");
        ObjectNode roll = chatRoll.putObject("roll").putObject("roll");
        roll.put("kind", "plain").putArray("tags");
        roll.put("weapon", false).put("magic", false).put("weaponName", "").put("weaponRange", "")
                .put("ownWeapon", false).put("damageSource", "").put("spellCard", "").put("spellDomain", "")
                .put("total", 7).put("hasDuality", false).put("hope", 0).put("fear", 0)
                .put("critical", false).put("outcome", "").put("successKnown", false).put("success", false).put("difficulty", 0);
        roll.putArray("dice").addObject().put("face", 7).put("sides", 8).put("kept", true).put("source", "Rally").put("pool", "dice");
        var list = reported.putArray("reports");
        ObjectNode first = list.addObject().put("title", "Class - Rally");
        first.putArray("lines").add("spent 1 Hope").add("Fortune: 7");
        first.putObject("rollSource").put("name", "Rally").put("text", "Inspire your allies.").put("source", "Class feature");
        list.addObject().put("title", "Ward").putArray("lines").add("gained Warded");
        var committed = automationBatchHttp(sessionCookie, reported);
        assertEquals(200, committed.statusCode(), committed.body());
        assertEquals(2, reports.get().size());
        JsonNode message = reports.get().getFirst();
        assertEquals("ACTION USED\nClass - Rally\nHero\n• spent 1 Hope\n• Fortune: 7", message.path("text").asText());
        assertEquals("Inspire your allies.", message.path("rollSource").path("text").asText());
        assertEquals(7, message.path("automationRolls").get(0).path("roll").path("roll").path("total").asInt());
        assertEquals("ACTION USED\nWard\nHero\n• gained Warded", reports.get().get(1).path("text").asText());
        assertTrue(reports.get().get(1).path("automationRolls").isMissingNode());

        ObjectNode silent = request.apply(4);
        silent.putArray("reports");
        assertEquals(200, automationBatchHttp(sessionCookie, silent).statusCode());
        assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId())).path("hope").path("on").asInt());
        assertEquals(2, reports.get().size());

        ObjectNode invalid = request.apply(3);
        invalid.putArray("reports").addObject().put("title", "").putArray("lines");
        assertEquals(400, automationBatchHttp(sessionCookie, invalid).statusCode());
        assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId())).path("hope").path("on").asInt());
        assertEquals(2, reports.get().size());

        // A request whose answer was lost is resent with the same ID: the host answers success and applies nothing twice.
        ObjectNode once = request.apply(3).put("requestId", "lost-answer-0001");
        once.putArray("reports").addObject().put("title", "Rally").putArray("lines").add("spent 1 Hope");
        assertEquals(200, automationBatchHttp(sessionCookie, once).statusCode());
        assertEquals(200, automationBatchHttp(sessionCookie, once).statusCode());
        assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId())).path("hope").path("on").asInt());
        assertEquals(3, reports.get().size());
        // A rejected request is not remembered, so the same ID can still be applied once it is valid.
        ObjectNode stale = request.apply(9).put("requestId", "retry-after-409");
        assertEquals(409, automationBatchHttp(sessionCookie, stale).statusCode());
        assertEquals(200, automationBatchHttp(sessionCookie, request.apply(2).put("requestId", "retry-after-409")).statusCode());
        assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId())).path("hope").path("on").asInt());
        assertEquals(400, automationBatchHttp(sessionCookie, request.apply(1).put("requestId", "short")).statusCode());
        assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId())).path("hope").path("on").asInt());
    }

    @Test
    void automationBatchStoresStagedEntityStatsWithinBounds() throws Exception {
        Campaign.Actor actor = Campaign.Actor.builder().id("entity-hero").name("Hero").ownerId(playerId()).build();
        campaign.getActors().add(actor);
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.putArray("features").addObject().put("instanceId", "feature-1").put("name", "Summon");
        store.saveSheet(campaign.getId(), actor.getId(), sheet.toString());
        String sessionCookie = cookie();

        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", actor.getId()).put("rule", "summon");
        request.putObject("source").put("key", "feature-1").put("name", "Summon");
        request.putObject("sources").putObject("feature-1").putNull("expected").put("kind", "feature").put("name", "Summon");
        var operations = request.putArray("operations");
        operations.addObject().put("type", "createEntity").put("source", "feature-1").put("id", "wolf-1")
                .put("kind", "wolf").put("name", "Wolf").putObject("stats").put("hp", 900000);
        ObjectNode update = operations.addObject().put("type", "updateEntity").put("source", "feature-1")
                .put("id", "wolf-1").put("operation", "add");
        update.putObject("stats").put("hp", 1800000);

        var rejected = automationBatchHttp(sessionCookie, request);
        assertEquals(400, rejected.statusCode(), rejected.body());
        assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId())).path("automationState").isMissingNode());

        ((ObjectNode) update.path("stats")).put("hp", 900003);
        var committed = automationBatchHttp(sessionCookie, request);
        assertEquals(200, committed.statusCode(), committed.body());
        JsonNode entity = MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId()))
                .path("automationState").path("sources").path("feature-1").path("entities").get(0);
        assertEquals(900003, entity.path("stats").path("hp").asInt());
    }

    /**
     * Task I6: Shapeshifter's Change Shape commits through the automation batch (the browser's v2 run, pinned in
     * i6-ancestry-batches.json): the host replaces the ancestry from its served catalog as v1's replaceAncestry does, and the
     * replaced ancestry survives a hydrate-then-save of the sheet. A plain save that changes the ancestry (v1's sheet path) is still
     * refused for a character that is not a testing character, as before.
     */
    @Test
    void shapeshifterAncestryReplacementCommitsThroughTheBatchAndSurvivesHydrateThenSave() throws Exception {
        compendiumDir = catalogs;
        campaign.getActors().add(Campaign.Actor.builder().id("shifter").name("Shifter").ownerId(playerId()).build());
        JsonNode scenario = MAPPER.readTree(MAPPER.readTree(Path.of("src/test/resources/daggerheart/automation-v2/i6-ancestry-batches.json")
                .toFile()).get(0).toString().replace("\"ACTOR\"", "\"shifter\""));
        store.saveSheet(campaign.getId(), "shifter", scenario.path("start").toString());
        String cookie = cookie();
        var committed = automationBatchHttp(cookie, (ObjectNode) scenario.path("request").deepCopy());
        assertEquals(200, committed.statusCode(), committed.body());
        JsonNode stored = MAPPER.readTree(store.loadSheet(campaign.getId(), "shifter"));
        JsonNode expected = scenario.path("expected");
        for (String field : List.of("ancestry", "ancestryFeature", "hp", "stress", "evasion"))
            assertEquals(expected.path(field), stored.path(field), field);
        List<String> rows = new ArrayList<>();
        for (JsonNode row : stored.path("heritage")) rows.add(row.path("source").asText() + ": " + row.path("name").asText());
        List<String> v1Rows = new ArrayList<>();
        for (JsonNode row : expected.path("heritage")) v1Rows.add(row.path("source").asText() + ": " + row.path("name").asText());
        assertEquals(v1Rows, rows);
        // A stale replay (the ancestry the run read is gone) changes nothing.
        var stale = automationBatchHttp(cookie, (ObjectNode) scenario.path("request").deepCopy());
        assertEquals(409, stale.statusCode(), stale.body());

        // Hydrate, then save the sheet unchanged: the replaced ancestry and its rows are kept.
        URI uri = URI.create("http://localhost:" + port + "/api/sheet/shifter");
        JsonNode loaded = MAPPER.readTree(sheetRead(cookie, "shifter").body());
        ObjectNode sheet = (ObjectNode) loaded.path("sheet").deepCopy();
        assertEquals("Giant", sheet.path("ancestry").asText());
        var save = HttpRequest.newBuilder(uri).header("Cookie", cookie).header("Content-Type", "application/json")
                .header("If-Match", loaded.path("version").asText());
        var saved = http.send(save.PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, saved.statusCode(), saved.body());
        JsonNode resaved = MAPPER.readTree(store.loadSheet(campaign.getId(), "shifter"));
        for (String field : List.of("ancestry", "ancestryFeature", "hp", "stress", "evasion"))
            assertEquals(expected.path(field), resaved.path(field), "after a hydrate-then-save: " + field);
        rows.clear();
        for (JsonNode row : resaved.path("heritage")) rows.add(row.path("source").asText() + ": " + row.path("name").asText());
        assertEquals(v1Rows, rows);

        // v1's sheet path changed the ancestry with a plain save, which the save check refuses for a character that is not a testing one.
        loaded = MAPPER.readTree(sheetRead(cookie, "shifter").body());
        ObjectNode changed = ((ObjectNode) loaded.path("sheet").deepCopy()).put("ancestry", "Human");
        var refused = http.send(HttpRequest.newBuilder(uri).header("Cookie", cookie).header("Content-Type", "application/json")
                .header("If-Match", loaded.path("version").asText()).PUT(HttpRequest.BodyPublishers.ofString(changed.toString())).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(403, refused.statusCode(), refused.body());
        assertTrue(refused.body().contains("Free class and heritage changes require a DM-marked testing character."), refused.body());

        // A rest whose downtime move changed the ancestry is committed through the rest request (rest-view.ts restChangesAncestry),
        // which refuses it visibly for this character and changes nothing.
        ObjectNode before = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "shifter"));
        ObjectNode request = MAPPER.createObjectNode().put("actorId", "shifter");
        ObjectNode rest = request.putObject("rest").put("kind", "long").put("report", "Long rest.");
        rest.set("sheet", before.deepCopy().put("shortRestsInRow", 0).put("ancestry", "Human"));
        rest.putArray("picks");
        var restRefused = featureHttp(cookie, request);
        assertEquals(400, restRefused.statusCode(), restRefused.body());
        assertTrue(restRefused.body().contains("Free class and heritage changes require a DM-marked testing character."), restRefused.body());
        assertEquals(before, MAPPER.readTree(store.loadSheet(campaign.getId(), "shifter")));
    }

    private HttpResponse<String> automationBatchHttp(String cookie, ObjectNode body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/automation/batch"))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofString());
    }

    private ObjectNode sageArcanaSheet(String... names) throws Exception {
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.putArray("traits").addObject().put("name", "Instinct").put("mod", 3).put("spellcast", true);
        sheet.withArray("traits").addObject().put("name", "Agility").put("mod", 2);
        sheet.putArray("loadout");
        sheet.putArray("vault");
        for (String name : names)
            for (JsonNode card : MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile()).path("entries"))
                if (name.equals(card.path("name").asText())) sheet.withArray("loadout").add(card.deepCopy());
        assertEquals(names.length, sheet.path("loadout").size());
        return sheet;
    }

    @Test
    void faneCriticalRewardAcceptsSageSpellcastsButRejectsOtherRollsAndDuplicateClaims() throws Exception {
        ObjectNode sheet = sageArcanaSheet("Fane of the Wilds", "Vicious Entangle", "Flight");
        sheet.withObject("/resources").put("fane", 0);
        campaign.getActors().add(Campaign.Actor.builder().id("sage").name("Sage").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "sage", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket socket = connect(cookie, inbox);
        try {
            long criticalSeed = 0, noncriticalSeed = 0;
            while (true) {
                var random = new java.util.Random(criticalSeed);
                if (random.nextInt(12) == random.nextInt(12)) break;
                criticalSeed++;
            }
            while (true) {
                var random = new java.util.Random(noncriticalSeed);
                if (random.nextInt(12) != random.nextInt(12)) break;
                noncriticalSeed++;
            }
            ObjectNode message = MAPPER.createObjectNode().put("type", "roll").put("actorId", "sage")
                    .put("expression", "2d12").put("source", "action,spellcast,card:Vicious Entangle").put("kind", "duality");
            ObjectNode claim = MAPPER.createObjectNode().put("actorId", "sage")
                    .put("key", "card:Fane of the Wilds").put("actionId", "crit");
            for (String scenario : List.of("sage", "noncritical", "arcana", "attack", "dice")) {
                diceSeed("noncritical".equals(scenario) ? noncriticalSeed : criticalSeed);
                message.put("source", switch (scenario) {
                    case "arcana" -> "action,spellcast,card:Flight";
                    case "attack" -> "action,attack";
                    default -> "action,spellcast,card:Vicious Entangle";
                });
                message.put("kind", "dice".equals(scenario) ? "dice" : "duality");
                socket.sendText(message.toString(), true).join();
                JsonNode roll = inbox.next("roll");
                claim.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
                var response = featureHttp(cookie, claim);
                assertEquals("sage".equals(scenario) ? 200 : 400, response.statusCode(), scenario + ": " + response.body());
                assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "sage")).path("resources").path("fane").asInt());
                if ("sage".equals(scenario)) {
                    assertEquals(roll.path("rolls").get(0), roll.path("rolls").get(1));
                    assertEquals(400, featureHttp(cookie, claim).statusCode());
                }
            }
        } finally { socket.abort(); }
    }

    @Test
    void viciousEntangleChatActionsRollDamageAndPayHopeWithoutBypassingTriggerValidation() throws Exception {
        ObjectNode sheet = sageArcanaSheet("Vicious Entangle");
        campaign.getActors().add(Campaign.Actor.builder().id("entangler").name("Caster").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "entangler", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket socket = connect(cookie, inbox);
        try {
            ObjectNode message = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                    .put("actorId", "entangler").put("expression", "2d12+100")
                    .put("source", "action,spellcast,card:Vicious Entangle").put("difficulty", 10);
            socket.sendText(message.toString(), true).join();
            JsonNode original = inbox.next("roll");
            ObjectNode action = MAPPER.createObjectNode().put("actorId", "entangler")
                    .put("key", "card:Vicious Entangle").put("actionId", "damage");
            assertEquals(400, featureHttp(cookie, action).statusCode());
            action.putObject("roll").put("id", original.path("id").asLong()).put("ts", original.path("ts").asLong());
            var response = featureHttp(cookie, action);
            assertEquals(200, response.statusCode(), response.body());
            JsonNode damage = inbox.next("roll");
            assertEquals("1d8+1", damage.path("expression").asText());
            assertEquals(5, MAPPER.readTree(store.loadSheet(campaign.getId(), "entangler")).path("hope").path("on").asInt());
            assertEquals(400, featureHttp(cookie, action).statusCode());
            action.put("actionId", "restrain");
            response = featureHttp(cookie, action);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), "entangler")).path("hope").path("on").asInt());
            assertEquals(400, featureHttp(cookie, action).statusCode());

            message.put("source", "action,spellcast,card:Flight");
            socket.sendText(message.toString(), true).join();
            JsonNode unrelated = inbox.next("roll");
            action.withObject("/roll").put("id", unrelated.path("id").asLong()).put("ts", unrelated.path("ts").asLong());
            assertEquals(400, featureHttp(cookie, action).statusCode());

            long seed = 0;
            while (true) {
                var random = new java.util.Random(seed);
                if (random.nextInt(12) != random.nextInt(12)) break;
                seed++;
            }
            diceSeed(seed);
            message.put("source", "action,spellcast,card:Vicious Entangle").put("expression", "2d12-100");
            socket.sendText(message.toString(), true).join();
            JsonNode failed = inbox.next("roll");
            action.withObject("/roll").put("id", failed.path("id").asLong()).put("ts", failed.path("ts").asLong());
            for (String id : List.of("damage", "restrain")) {
                action.put("actionId", id);
                assertEquals(400, featureHttp(cookie, action).statusCode());
            }
            assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), "entangler")).path("hope").path("on").asInt());
        } finally { socket.abort(); }
    }

    @Test
    void chaosSessionRefillsAndCastDamageUsesTheSavedSpendNotTheCurrentPool() throws Exception {
        ObjectNode sheet = sageArcanaSheet("Unleash Chaos");
        sheet.remove("resources");
        campaign.getActors().add(Campaign.Actor.builder().id("chaos").name("Caster").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "chaos", sheet.toString());
        assertNull(server.newSession());
        assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "chaos")).path("resources").path("chaos").asInt());
        String cookie = cookie();
        ObjectNode body = MAPPER.createObjectNode().put("actorId", "chaos");
        ObjectNode cast = body.putObject("transactionalRoll").put("ref", "chaos-cast").put("kind", "duality")
                .put("expression", "2d12+100").put("source", "action,spellcast,card:Unleash Chaos,featureAction:card:Unleash Chaos:cast");
        cast.putObject("hostAction").put("key", "card:Unleash Chaos").put("id", "cast").put("amount", 0);
        assertEquals(400, featureHttp(cookie, body).statusCode());
        cast.withObject("/hostAction").put("amount", 2);
        var response = featureHttp(cookie, body);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode original = dmMessages.stream().filter(m -> "chaos-cast".equals(m.path("ref").asText())).findFirst().orElseThrow();
        assertEquals(2, original.path("spentTokens").path("amount").asInt());
        assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "chaos")).path("resources").path("chaos").asInt());
        ObjectNode damage = MAPPER.createObjectNode().put("actorId", "chaos").put("key", "card:Unleash Chaos").put("actionId", "damage");
        damage.putObject("roll").put("id", original.path("id").asLong()).put("ts", original.path("ts").asLong());
        response = featureHttp(cookie, damage);
        assertEquals(200, response.statusCode(), response.body());
        assertTrue(dmMessages.stream().anyMatch(m -> "2d10".equals(m.path("expression").asText())));
        assertEquals(400, featureHttp(cookie, damage).statusCode());
    }

    @Test
    void flightActivatesOnlyAfterSuccessAndItsLastTransactionalActionRemovesTheBuff() throws Exception {
        ObjectNode sheet = sageArcanaSheet("Flight");
        campaign.getActors().add(Campaign.Actor.builder().id("flier").name("Caster").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "flier", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket socket = connect(cookie, inbox);
        try {
            long seed = 0;
            while (true) {
                var random = new java.util.Random(seed);
                if (random.nextInt(12) != random.nextInt(12)) break;
                seed++;
            }
            diceSeed(seed);
            ObjectNode message = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                    .put("actorId", "flier").put("expression", "2d12-100").put("source", "action,spellcast,card:Flight");
            socket.sendText(message.toString(), true).join();
            inbox.next("roll");
            assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "flier")).path("effects").isEmpty());
            message.put("expression", "2d12+100");
            socket.sendText(message.toString(), true).join();
            inbox.next("roll");
            ObjectNode active = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "flier"));
            assertEquals(2, active.path("resources").path("flight").asInt());
            JsonNode effect = active.path("effects").get(0);
            String effectKey = "effect:" + effect.path("id").asText();
            for (int i = 0; i < 2; i++) {
                ObjectNode body = MAPPER.createObjectNode().put("actorId", "flier");
                ObjectNode roll = body.putObject("transactionalRoll").put("ref", "flying-action-" + i).put("kind", "duality")
                        .put("expression", "2d12").put("source", "action,option:" + effectKey + ":flying");
                roll.putArray("hostOptions").addObject().put("key", effectKey).put("id", "flying");
                var response = featureHttp(cookie, body);
                assertEquals(200, response.statusCode(), response.body());
            }
            JsonNode depleted = MAPPER.readTree(store.loadSheet(campaign.getId(), "flier"));
            assertEquals(0, depleted.path("resources").path("flight").asInt());
            assertTrue(depleted.path("effects").isEmpty());
        } finally { socket.abort(); }
    }

    @Test
    void wildSurgeRejectsStaleBonusesAndItsSeventhTokenEndsTheFormWithStressAndChat() throws Exception {
        ObjectNode sheet = sageArcanaSheet("Wild Surge");
        campaign.getActors().add(Campaign.Actor.builder().id("surger").name("Caster").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "surger", sheet.toString());
        String cookie = cookie();
        var response = featureHttp(cookie, MAPPER.createObjectNode().put("actorId", "surger").put("key", "card:Wild Surge").put("actionId", "use"));
        assertEquals(200, response.statusCode(), response.body());
        ObjectNode active = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "surger"));
        active.withObject("/resources").put("wild-surge", 6);
        store.saveSheet(campaign.getId(), "surger", active.toString());
        String key = "effect:" + active.path("effects").get(0).path("id").asText();
        ObjectNode body = MAPPER.createObjectNode().put("actorId", "surger");
        ObjectNode roll = body.putObject("transactionalRoll").put("ref", "surge-final").put("kind", "duality")
                .put("expression", "2d12+5").put("source", "action,option:" + key + ":surge");
        roll.putArray("hostOptions").addObject().put("key", key).put("id", "surge");
        var contributions = roll.putArray("contributions");
        contributions.addObject().put("label", "Hope die").put("expression", "1d12");
        contributions.addObject().put("label", "Fear die").put("expression", "1d12");
        ObjectNode bonus = contributions.addObject().put("label", "Wild Surge die").put("expression", "5");
        assertEquals(400, featureHttp(cookie, body).statusCode());
        bonus.put("expression", "6");
        roll.put("expression", "2d12+6");
        response = featureHttp(cookie, body);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode ended = MAPPER.readTree(store.loadSheet(campaign.getId(), "surger"));
        assertTrue(ended.path("effects").isEmpty());
        assertEquals(0, ended.path("resources").path("wild-surge").asInt());
        assertEquals(5, ended.path("stress").path("on").asInt());
        assertTrue(dmMessages.stream().anyMatch(m -> m.path("featureRoll").path("consequence").asText().contains("exceeded 6")));
    }

    @Test
    void consumedLuckCharmResolvesCanonicalRerollAndEndsItsBuffOnActionDamageAndOrdinaryDice() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("gatherer").name("Gatherer").ownerId(playerId()).build());
        ObjectNode sheet = sageArcanaSheet("Forager");
        ObjectNode charm = (ObjectNode) deathEntry("consumables.json", "Foraged Luck Charm");
        ObjectNode effect = (ObjectNode) charm.path("automation").path("actions").get(0)
                .path("steps").get(0).path("effect").deepCopy();
        effect.put("id", "prepared-charm").put("source", "Foraged Luck Charm");
        sheet.putArray("inventory");
        sheet.putArray("effects").add(effect);
        store.saveSheet(campaign.getId(), "gatherer", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket socket = connect(cookie, inbox);
        try {
            for (String scenario : List.of("action", "damage", "dice")) {
                ObjectNode saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "gatherer"));
                ObjectNode prepared = effect.deepCopy();
                if ("damage".equals(scenario)) prepared.put("sourceKey", "item:Foraged Luck Charm");
                // Saved client rules cannot widen the canonical one-die reroll.
                ((ObjectNode) prepared.path("rollTriggers").get(0)).put("rerollAnyDie", false);
                saved.putArray("effects").add(prepared);
                store.saveSheet(campaign.getId(), "gatherer", saved.toString());
                ObjectNode message = MAPPER.createObjectNode().put("type", "roll").put("actorId", "gatherer")
                        .put("expression", "action".equals(scenario) ? "2d12" : "2d6")
                        .put("source", scenario).put("kind", "action".equals(scenario) ? "duality" : "dice");
                socket.sendText(message.toString(), true).join();
                JsonNode roll = inbox.next("roll");
                ObjectNode request = MAPPER.createObjectNode().put("actorId", "gatherer")
                        .put("key", "effect:prepared-charm").put("actionId", "reroll");
                request.putObject("roll").set("id", roll.path("id"));
                request.withObject("/roll").set("ts", roll.path("ts"));
                request.set("expectedDice", roll.path("rolls"));
                request.putArray("dice").add(0).add(1);
                assertEquals(400, featureHttp(cookie, request).statusCode());
                assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "gatherer")).path("effects").size());
                request.putArray("dice").add(0);
                request.putArray("expectedDice").add(-1);
                assertEquals(400, featureHttp(cookie, request).statusCode());
                request.set("expectedDice", roll.path("rolls"));
                diceSeed(0);
                var response = featureHttp(cookie, request);
                assertEquals(200, response.statusCode(), response.body());
                JsonNode update = inbox.next("rollUpdate");
                assertEquals(new java.util.Random(0).nextInt("action".equals(scenario) ? 12 : 6) + 1,
                        update.path("rolls").get(0).asInt());
                assertEquals(roll.path("rolls").get(1), update.path("rolls").get(1));
                assertEquals(update.path("rolls").get(0).asInt() + update.path("rolls").get(1).asInt(),
                        update.path("total").asInt());
                saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "gatherer"));
                assertTrue(saved.path("inventory").isEmpty());
                assertTrue(saved.path("effects").isEmpty());
                assertEquals(400, featureHttp(cookie, request).statusCode());
            }
        } finally { socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").join(); }
    }

    @Test
    void foragerRepeatedVialsStackForRolledAndChosenRewardsWithoutMergingDifferentItems() throws Exception {
        ObjectNode before = sageArcanaSheet("Forager");
        campaign.getActors().add(Campaign.Actor.builder().id("gatherer").name("Gatherer").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "gatherer", before.toString());
        String cookie = cookie();
        long vialSeed = 0, choiceSeed = 0;
        while (new java.util.Random(vialSeed).nextInt(6) != 3) vialSeed++;
        while (new java.util.Random(choiceSeed).nextInt(6) != 5) choiceSeed++;
        for (int attempt = 0; attempt < 3; attempt++) {
            ObjectNode saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "gatherer"));
            if (attempt == 1) {
                ObjectNode customized = saved.path("inventory").get(0).deepCopy();
                customized.put("note", "Personalized vial");
                saved.withArray("inventory").add(customized);
                store.saveSheet(campaign.getId(), "gatherer", saved.toString());
            }
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "gatherer");
            ObjectNode rest = request.putObject("rest").put("kind", "long");
            rest.set("sheet", saved.deepCopy().put("shortRestsInRow", 0));
            rest.putArray("picks").addObject().put("move", "act:card:Forager|action-forage");
            diceSeed(attempt == 2 ? choiceSeed : vialSeed);
            var response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            if (attempt == 2) {
                JsonNode reward = dmMessages.stream().filter(m -> m.path("actionBenefits").path("options").size() == 5)
                        .reduce((first, last) -> last).orElseThrow();
                response = featureHttp(cookie, benefitRequest("gatherer", reward, "foraged-vial"));
                assertEquals(200, response.statusCode(), response.body());
            }
            JsonNode inventory = MAPPER.readTree(store.loadSheet(campaign.getId(), "gatherer")).path("inventory");
            assertEquals(attempt == 0 ? 1 : 2, inventory.size(), inventory.toString());
            assertEquals(attempt + 1, inventory.get(0).path("qty").asInt());
            assertEquals("Foraged Healing Vial", inventory.get(0).path("name").asText());
            assertTrue(inventory.get(0).path("automation").isObject());
            if (attempt > 0) {
                assertEquals(1, inventory.get(1).path("qty").asInt());
                assertEquals("Personalized vial", inventory.get(1).path("note").asText());
            }
        }
    }

    @Test
    void foragerSixOffersOneInventoryChoiceAndThePartyCarryLimitRejectsFurtherForaging() throws Exception {
        ObjectNode before = sageArcanaSheet("Forager");
        campaign.getActors().add(Campaign.Actor.builder().id("forager").name("Forager").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "forager", before.toString());
        String cookie = cookie();
        ObjectNode request = MAPPER.createObjectNode().put("actorId", "forager");
        ObjectNode rest = request.putObject("rest").put("kind", "short");
        rest.set("sheet", before.deepCopy().put("shortRestsInRow", 1));
        rest.putArray("picks").addObject().put("move", "act:card:Forager|forage");
        long seed = 0;
        while (new java.util.Random(seed).nextInt(6) != 5) seed++;
        diceSeed(seed);
        var response = featureHttp(cookie, request);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode reward = dmMessages.stream().filter(m -> m.path("actionBenefits").path("options").size() == 5).findFirst().orElseThrow();
        ObjectNode claim = benefitRequest("forager", reward, "foraged-rune");
        response = featureHttp(cookie, claim);
        assertEquals(200, response.statusCode(), response.body());
        ObjectNode saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "forager"));
        assertEquals("Foraged Arcane Rune", saved.path("inventory").get(0).path("name").asText());
        assertEquals(2, saved.path("inventory").get(0).path("automation").path("rollOptions").get(0).path("value").asInt());
        claim.put("benefitId", "foraged-vial");
        assertEquals(400, featureHttp(cookie, claim).statusCode());
        ((ObjectNode) saved.path("inventory").get(0)).put("qty", 5);
        store.saveSheet(campaign.getId(), "forager", saved.toString());
        rest.set("sheet", saved.deepCopy().put("shortRestsInRow", 2));
        assertEquals(400, featureHttp(cookie, request).statusCode());
        assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "forager")).path("shortRestsInRow").asInt());
    }

    @Test
    void recipeDowntimeMovesCraftTheirCatalogConsumableWithinTheCarryCap() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("brewer").name("Brewer").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        ObjectNode recipe = (ObjectNode) deathEntry("items.json", "Minor Health Potion Recipe");
        sheet.putArray("inventory").addObject().put("name", recipe.path("name").asText()).put("type", "gear").put("qty", 1)
                .set("automation", recipe.path("automation").deepCopy());
        sheet.putArray("effects");
        store.saveSheet(campaign.getId(), "brewer", sheet.toString());
        String cookie = cookie();
        for (int attempt = 0; attempt < 2; attempt++) {
            ObjectNode saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "brewer"));
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "brewer");
            ObjectNode rest = request.putObject("rest").put("kind", "long").put("report", "Long rest.");
            rest.set("sheet", saved.deepCopy().put("shortRestsInRow", 0));
            rest.putArray("picks").addObject().put("move", "act:item:Minor Health Potion Recipe|downtime-narrative");
            var response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
        }
        JsonNode inventory = MAPPER.readTree(store.loadSheet(campaign.getId(), "brewer")).path("inventory");
        assertEquals(2, inventory.size(), inventory.toString());
        JsonNode potion = inventory.get(1);
        assertEquals("Minor Health Potion", potion.path("name").asText());
        assertEquals("consumable", potion.path("type").asText());
        assertEquals(deathEntry("consumables.json", "Minor Health Potion").path("image"), potion.path("image"));
        assertEquals(2, potion.path("qty").asInt());
        assertEquals("1d4", potion.path("automation").path("actions").path(0).path("steps").path(0).path("amount").asText());
        assertTrue(dmMessages.stream().anyMatch(m -> m.path("text").asText().contains("crafted Minor Health Potion")));

        ObjectNode saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "brewer"));
        ((ObjectNode) saved.path("inventory").get(1)).put("qty", 5);
        store.saveSheet(campaign.getId(), "brewer", saved.toString());
        ObjectNode request = MAPPER.createObjectNode().put("actorId", "brewer");
        ObjectNode rest = request.putObject("rest").put("kind", "long");
        rest.set("sheet", saved.deepCopy().put("shortRestsInRow", 0));
        rest.putArray("picks").addObject().put("move", "act:item:Minor Health Potion Recipe|downtime-narrative");
        var response = featureHttp(cookie, request);
        assertEquals(400, response.statusCode());
        assertTrue(response.body().contains("already carry 5"), response.body());
    }

    /**
     * Task RD1: the live v2 recipe (a downtime action rule whose restConfig names the crafted consumable) crafts through the same host
     * rest as v1's downtime.craft (recipeDowntimeMovesCraftTheirCatalogConsumableWithinTheCarryCap, pinned to v1 catalogs), keyed by
     * the v2 move ID the rest dialog sends; a v1 move ID of the v2 source crafts nothing.
     */
    @Test
    void v2RecipeDowntimeMovesCraftTheirCatalogConsumableWithinTheCarryCap() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("v2-brewer").name("Brewer").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        ObjectNode recipe = (ObjectNode) deathEntry("items.json", "Minor Health Potion Recipe");
        assertTrue(recipe.path("automation").has("rules"), "the live recipe is v2");
        sheet.putArray("inventory").addObject().put("name", recipe.path("name").asText()).put("type", "gear").put("qty", 1)
                .set("automation", recipe.path("automation").deepCopy());
        sheet.putArray("effects");
        store.saveSheet(campaign.getId(), "v2-brewer", sheet.toString());
        String cookie = cookie();
        java.util.function.BiFunction<ObjectNode, String, ObjectNode> restRequest = (saved, move) -> {
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "v2-brewer");
            ObjectNode rest = request.putObject("rest").put("kind", "long").put("report", "Long rest.");
            rest.set("sheet", saved.deepCopy().put("shortRestsInRow", 0));
            rest.putArray("picks").addObject().put("move", move);
            return request;
        };
        String v2Move = "act:item:Minor Health Potion Recipe|action-downtime-narrative";
        ObjectNode saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "v2-brewer"));
        assertEquals(200, featureHttp(cookie, restRequest.apply(saved, "act:item:Minor Health Potion Recipe|downtime-narrative")).statusCode());
        assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "v2-brewer")).path("inventory").size());
        for (int attempt = 0; attempt < 2; attempt++) {
            saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "v2-brewer"));
            var response = featureHttp(cookie, restRequest.apply(saved, v2Move));
            assertEquals(200, response.statusCode(), response.body());
        }
        JsonNode inventory = MAPPER.readTree(store.loadSheet(campaign.getId(), "v2-brewer")).path("inventory");
        assertEquals(2, inventory.size(), inventory.toString());
        JsonNode potion = inventory.get(1);
        assertEquals("Minor Health Potion", potion.path("name").asText());
        assertEquals("consumable", potion.path("type").asText());
        assertEquals(2, potion.path("qty").asInt());
        assertEquals(deathEntry("consumables.json", "Minor Health Potion").path("automation"), potion.path("automation"));
        assertTrue(dmMessages.stream().anyMatch(m -> m.path("text").asText().contains("crafted Minor Health Potion")));
        saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "v2-brewer"));
        ((ObjectNode) saved.path("inventory").get(1)).put("qty", 5);
        store.saveSheet(campaign.getId(), "v2-brewer", saved.toString());
        var response = featureHttp(cookie, restRequest.apply(saved, v2Move));
        assertEquals(400, response.statusCode());
        assertTrue(response.body().contains("already carry 5"), response.body());
    }

    private JsonNode rd2Automation(boolean v1, String file, String id) throws Exception {
        JsonNode catalog = v1 ? V1Catalogs.catalog(file) : MAPPER.readTree(catalogs.resolve(file).toFile());
        for (JsonNode entry : catalog.path("entries"))
            if (id.equals(entry.path("id").asText())) return entry.path("automation").deepCopy();
        throw new AssertionError("Missing catalog entry " + id);
    }

    /**
     * Task RD2: the host takes the rest a sheet commits with each newly live rest benefit (an item the rest uses up, the Hope a
     * benefit needs as the rest starts, a move modifier) as it takes its v1 original's. The benefit runs on the rest's sheet, which the
     * host validates (identity, tracks, Hope gained only by Prepare, one commit per rest); nothing of the v2 form reaches the host's
     * own rest steps (its ally and craft/forage steps read other fields), so the same committed sheet is accepted for both forms
     * and a Hope gain no move grants is refused for both.
     */
    @Test
    void restsOfTheRd2EntriesAreCommittedLikeTheirV1Originals() throws Exception {
        // file, id, row kind (loadout card, consumable, item), rest kind, picks
        String[][] cases = {
                {"consumables.json", "potion-of-stability", "consumable", "short", "tend,stress,prepare"},
                {"consumables.json", "sleeping-sap", "consumable", "long", ""},
                {"consumables.json", "sweet-moss", "consumable", "short", ""},
                {"consumables.json", "pipeweed", "consumable", "short", "stress"},
                {"items.json", "hopekeeper-locket", "gear", "long", ""},
                {"domain-cards.json", "soothing-speech", "card", "short", "tend"},
        };
        String cookie = cookie();
        for (String[] item : cases) {
            String file = item[0], id = item[1], row = item[2], kind = item[3];
            JsonNode[] saved = new JsonNode[2];
            int[] status = new int[2];
            for (int form = 0; form < 2; form++) {
                boolean v1 = form == 0;
                String actorId = "rd2-" + (v1 ? "v1-" : "v2-") + id;
                campaign.getActors().add(Campaign.Actor.builder().id(actorId).name("Rester " + actorId).ownerId(playerId()).build());
                ObjectNode sheet = bloodSheet();
                sheet.putObject("hope").put("on", 5).put("slots", 6);
                sheet.putObject("hp").put("on", 4).put("slots", 6);
                sheet.putObject("stress").put("on", 3).put("slots", 6);
                sheet.putObject("armorTrack").put("on", 0).put("slots", 4);
                sheet.putArray("effects");
                sheet.put("shortRestsInRow", 0);
                JsonNode automation = rd2Automation(v1, file, id);
                assertEquals(v1, !automation.has("rules"), id + (v1 ? " v1 original" : " live entry is v2"));
                if (row.equals("card")) {
                    for (JsonNode card : MAPPER.readTree(catalogs.resolve(file).toFile()).path("entries"))
                        if (id.equals(card.path("id").asText())) sheet.withArray("loadout").add(((ObjectNode) card.deepCopy()).set("automation", automation));
                } else {
                    String name = null;
                    for (JsonNode entry : MAPPER.readTree(catalogs.resolve(file).toFile()).path("entries"))
                        if (id.equals(entry.path("id").asText())) name = entry.path("name").asText();
                    sheet.putArray("inventory").addObject().put("name", name).put("type", row).put("qty", 2).set("automation", automation);
                }
                store.saveSheet(campaign.getId(), actorId, sheet.toString());
                ObjectNode next = sheet.deepCopy().put("shortRestsInRow", kind.equals("short") ? 1 : 0);
                switch (id) {
                    case "potion-of-stability" -> { next.withObject("/hope").put("on", 6); next.withObject("/stress").put("on", 1); next.withObject("/hp").put("on", 2); }
                    case "sleeping-sap" -> next.withObject("/stress").put("on", 0);
                    case "sweet-moss" -> next.withObject("/hp").put("on", 1);
                    case "pipeweed" -> next.withObject("/stress").put("on", 0);
                    case "hopekeeper-locket" -> next.withObject("/hope").put("on", 4);
                    default -> next.withObject("/hp").put("on", 2);
                }
                if (row.equals("consumable") || row.equals("gear")) ((ObjectNode) next.path("inventory").get(0)).put("qty", 1);
                ObjectNode body = MAPPER.createObjectNode().put("actorId", actorId);
                ObjectNode rest = body.putObject("rest").put("kind", kind).put("report", "Rested with " + id + ".");
                rest.set("sheet", next);
                var picks = rest.putArray("picks");
                if (!item[4].isEmpty()) for (String move : item[4].split(",")) {
                    var pick = picks.addObject().put("move", move);
                    if (move.equals("tend") && id.equals("soothing-speech")) pick.put("ally", true);
                }
                var response = featureHttp(cookie, body);
                status[form] = response.statusCode();
                assertEquals(200, response.statusCode(), id + ": " + response.body());
                saved[form] = MAPPER.readTree(store.loadSheet(campaign.getId(), actorId));
                // A Hope gain no picked move grants is refused for either form (the rest was committed, so reset the actor first).
                store.saveSheet(campaign.getId(), actorId, sheet.toString());
                ObjectNode greedy = next.deepCopy();
                greedy.withObject("/hope").put("on", 6);
                greedy.withObject("/stress").put("on", 3);
                if (!id.equals("potion-of-stability")) {
                    ObjectNode forged = MAPPER.createObjectNode().put("actorId", actorId);
                    forged.putObject("rest").put("kind", kind).put("report", "Forged.").set("sheet", greedy);
                    forged.path("rest").withArray("picks");
                    assertEquals(400, featureHttp(cookie, forged).statusCode(), id + " forged Hope");
                }
            }
            // The same rest leaves the same tracks and inventory counts whichever form the source has.
            for (String track : List.of("hope", "hp", "stress"))
                assertEquals(saved[0].path(track).path("on").asInt(), saved[1].path(track).path("on").asInt(), id + " " + track);
            assertEquals(saved[0].path("shortRestsInRow").asInt(), saved[1].path("shortRestsInRow").asInt(), id);
            for (int i = 0; i < saved[0].path("inventory").size(); i++)
                assertEquals(saved[0].path("inventory").get(i).path("qty").asInt(), saved[1].path("inventory").get(i).path("qty").asInt(), id);
            assertEquals(status[0], status[1], id);
        }
    }

    @Test
    void conjuredSteedsPaysSelectedHopeAndRestrictsClaimsToThePurchasedMounts() throws Exception {
        String first = allyCookie("first-rider"), second = allyCookie("second-rider");
        campaign.getActors().add(Campaign.Actor.builder().id("summoner").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("rider-one").name("First Rider").ownerId("first-rider").build());
        campaign.getActors().add(Campaign.Actor.builder().id("rider-two").name("Second Rider").ownerId("second-rider").build());
        store.saveSheet(campaign.getId(), "summoner", sageArcanaSheet("Conjured Steeds").toString());
        store.saveSheet(campaign.getId(), "rider-one", sageArcanaSheet().toString());
        store.saveSheet(campaign.getId(), "rider-two", sageArcanaSheet().toString());
        String cookie = cookie();
        var response = featureHttp(cookie, MAPPER.createObjectNode().put("actorId", "summoner").put("key", "card:Conjured Steeds")
                .put("actionId", "conjure").put("amount", 2));
        assertEquals(200, response.statusCode(), response.body());
        JsonNode invitation = dmMessages.stream().filter(m -> m.path("actionBenefits").path("maxClaims").asInt() == 1).findFirst().orElseThrow();
        assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "summoner")).path("hope").path("on").asInt());
        assertEquals(400, featureHttp(cookie, benefitRequest("summoner", invitation, "ride")).statusCode());
        response = featureHttp(first, benefitRequest("rider-one", invitation, "ride"));
        assertEquals(200, response.statusCode(), response.body());
        JsonNode mounted = MAPPER.readTree(store.loadSheet(campaign.getId(), "rider-one")).path("effects").get(0);
        assertEquals("longRest", mounted.path("until").asText());
        assertEquals(-2, mounted.path("rollOptions").get(0).path("value").asInt());
        assertEquals(2, mounted.path("rollOptions").get(1).path("value").asInt());
        assertEquals(400, featureHttp(second, benefitRequest("rider-two", invitation, "ride")).statusCode());
    }

    /** The effect of the first applyEffect step of the live v2 rule {@code rule} of {@code card}. */
    private static JsonNode appliedEffect(JsonNode card, String rule) {
        for (JsonNode item : card.path("automation").path("rules"))
            if (rule.equals(item.path("id").asText()))
                for (JsonNode step : item.path("steps")) if ("applyEffect".equals(step.path("type").asText())) return step.path("effect");
        throw new AssertionError(rule);
    }

    /** The caster's Conjured Steeds batch: the Hope spent, the caster's own steed (the marker) and the report's claim limit. */
    private ObjectNode conjure(JsonNode card, String marker, int amount, int hopeBefore) {
        ObjectNode request = inviting(v2ClaimBatch("summoner", "steeds", "Conjured Steeds", "card", "action-conjure"), "Conjured Steeds",
                "steeds", "action-conjure");
        ((ObjectNode) request.path("reports").get(0).path("invite")).put("maxClaims", Math.max(0, amount - 1));
        ObjectNode spend = request.withArray("operations").addObject().put("type", "spend");
        spend.putObject("resource").putObject("resource").put("actor", "summoner").put("track", "hope");
        spend.put("amount", amount).put("before", hopeBefore).put("after", hopeBefore - amount);
        // The runtime replaces the caster's earlier steed (stacking replaceSource) with a removal of it.
        if (!marker.equals("steed-1"))
            request.withArray("operations").addObject().put("type", "removeEffect").put("holder", "summoner").put("id", "steed-1")
                    .put("key", "Conjured Steed").put("reason", "replaced");
        request.withArray("operations").addObject().put("type", "applyEffect").put("holder", "summoner").put("id", marker)
                .put("source", "steeds").<ObjectNode>set("effect", appliedEffect(card, "action-conjure").deepCopy()).putObject("params");
        return request;
    }

    /** A rider's claim batch of the live claim rule (the steed tied to the cast the invitation recorded). */
    private static ObjectNode ride(JsonNode card, JsonNode message, String rider, String id) {
        String source = "claim:summoner:steeds";
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", rider).put("rule", "action-conjure-claim-ride")
                .put("label", "Ride a conjured steed");
        request.putObject("source").put("key", source).put("name", "Conjured Steeds");
        request.putObject("sources").putObject(source).putNull("expected").put("kind", "card").put("name", "Conjured Steeds");
        request.putArray("operations").addObject().put("type", "applyEffect").put("holder", rider).put("id", id).put("source", source)
                .<ObjectNode>set("effect", appliedEffect(card, "action-conjure-claim-ride").deepCopy()).putObject("params");
        request.putArray("reports").addObject().put("title", "Ride a conjured steed").putArray("lines").add("gained Conjured Steed");
        request.putObject("claim").put("benefit", "action-conjure-claim-ride").putObject("message")
                .put("id", message.path("id").asLong()).put("ts", message.path("ts").asLong());
        return request;
    }

    @Test
    void liveV2ConjuredSteedsLimitsClaimsAndEndsThemWithTheCast() throws Exception {
        // Task K9: the live Conjured Steeds is v2 (the v1 test above is pinned to the v1 catalog). As v1: 2 Hope conjure one steed for
        // an ally (the caster has its own), a second rider is refused, the caster cannot claim, and a claimed steed lasts with its cast.
        String first = allyCookie("first-rider"), second = allyCookie("second-rider");
        campaign.getActors().add(Campaign.Actor.builder().id("summoner").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("rider-one").name("First Rider").ownerId("first-rider").build());
        campaign.getActors().add(Campaign.Actor.builder().id("rider-two").name("Second Rider").ownerId("second-rider").build());
        ObjectNode caster = sageArcanaSheet("Conjured Steeds");
        ObjectNode card = (ObjectNode) caster.path("loadout").get(0);
        assertTrue(card.path("automation").has("rules"), "the live Conjured Steeds ships as v2");
        card.put("instanceId", "steeds");
        int hope = caster.path("hope").path("on").asInt();
        store.saveSheet(campaign.getId(), "summoner", caster.toString());
        store.saveSheet(campaign.getId(), "rider-one", sageArcanaSheet().toString());
        store.saveSheet(campaign.getId(), "rider-two", sageArcanaSheet().toString());
        String cookie = cookie();
        var cast = automationBatchHttp(cookie, conjure(card, "steed-1", 2, hope));
        assertEquals(200, cast.statusCode(), cast.body());
        JsonNode invitation = lastInvitation();
        JsonNode claims = invitation.path("actionBenefits");
        assertEquals(1, claims.path("maxClaims").asInt());
        assertTrue(claims.path("excludeSourceActor").asBoolean());
        assertEquals("steed-1", claims.path("sourceEffects").path("Conjured Steed").asText());
        assertEquals(hope - 2, savedSheet("summoner").path("hope").path("on").asInt());
        // The caster already has its steed (excludeSourceActor), as v1 refuses it.
        assertEquals(409, automationBatchHttp(cookie, ride(card, invitation, "summoner", "own")).statusCode());
        var claimed = automationBatchHttp(first, ride(card, invitation, "rider-one", "ride-1"));
        assertEquals(200, claimed.statusCode(), claimed.body());
        JsonNode steed = savedSheet("rider-one").path("effects").get(0);
        assertNotNull(steed, "the claimed steed");
        assertEquals("longRest", steed.path("until").asText());
        assertEquals("steed-1", steed.path("sourceEffectId").asText());
        assertEquals("summoner", steed.path("sourceActorId").asText());
        // One steed per Hope beyond the first: the second rider is refused, as v1's maxClaims.
        var refused = automationBatchHttp(second, ride(card, invitation, "rider-two", "ride-2"));
        assertEquals(409, refused.statusCode(), refused.body());
        assertEquals(0, savedSheet("rider-two").path("effects").size());
        // A new cast replaces the caster's steed: the first cast's claimed steed ends with it, and that invitation is spent.
        var recast = automationBatchHttp(cookie, conjure(card, "steed-2", 1, hope - 2));
        assertEquals(200, recast.statusCode(), recast.body());
        assertEquals(0, lastInvitation().path("actionBenefits").path("maxClaims").asInt());
        assertEquals(0, savedSheet("rider-one").path("effects").size());
        List<String> held = new ArrayList<>();
        for (JsonNode effect : savedSheet("summoner").path("effects")) held.add(effect.path("id").asText());
        assertEquals(List.of("steed-2"), held);
    }

    @Test
    void boneValorSupportTankRerollsAllyAndChargesOnlyFeatureOwnerAtomically() throws Exception {
        compendiumDir = catalogs;
        campaign.getActors().add(Campaign.Actor.builder().id("tank").name("Tank").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "tank", bloodSheet("support-tank").toString());
        store.saveSheet(campaign.getId(), "ally", witchHostSheet().toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
        ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12\",\"source\":\"action,attack\",\"actorId\":\"ally\"}", true).join();
        JsonNode roll = inbox.next("roll");
        ObjectNode request = MAPPER.createObjectNode().put("actorId", "tank").put("key", "card:Support Tank").put("actionId", "use");
        request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
        var response = featureHttp(cookie, request);
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), "tank")).path("hope").path("on").asInt());
        assertEquals(6, MAPPER.readTree(store.loadSheet(campaign.getId(), "ally")).path("hope").path("on").asInt());
        assertTrue(dmMessages.stream().anyMatch(m -> m.path("type").asText().equals("rollUpdate")
                && m.path("rolls").path(1).asInt() == roll.path("rolls").path(1).asInt()));
        assertEquals(400, featureHttp(cookie, request).statusCode());
        request.put("actionId", "fear");
        assertEquals(400, featureHttp(cookie, request).statusCode());
        assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), "tank")).path("hope").path("on").asInt());
        } finally { ws.abort(); }
    }

    @Test
    void boneValorUtilityActionsRollActualDiceAndPersistTheirPaymentAndChat() throws Exception {
        compendiumDir = catalogs;
        campaign.getActors().add(Campaign.Actor.builder().id("bone").name("Bone").ownerId(playerId()).build());
        ObjectNode sheet = bloodSheet("i-see-it-coming", "redirect", "hold-the-line");
        sheet.putObject("proficiency").put("on", 3);
        store.saveSheet(campaign.getId(), "bone", sheet.toString());
        String cookie = cookie();
        ObjectNode request = MAPPER.createObjectNode().put("actorId", "bone").put("key", "card:I See It Coming").put("actionId", "use");
        var response = featureHttp(cookie, request);
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "bone")).path("stress").path("on").asInt());
        assertTrue(dmMessages.stream().anyMatch(m -> m.path("kind").asText().equals("dice")
                && m.path("rolls").size() == 1 && m.path("rolls").path(0).asInt() >= 1
                && m.path("rolls").path(0).asInt() <= 4));
        request.put("key", "card:Redirect");
        long seed = 0;
        while (new java.util.Random(seed).nextInt(6) != 5) seed++;
        diceSeed(seed);
        response = featureHttp(cookie, request);
        assertEquals(200, response.statusCode(), response.body());
        assertTrue(dmMessages.stream().anyMatch(m -> m.path("expression").asText().equals("3d6")));
        assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "bone")).path("stress").path("on").asInt());
        JsonNode redirect = dmMessages.stream().filter(m -> m.path("expression").asText().equals("3d6")).findFirst().orElseThrow();
        request.put("actionId", "redirect").putObject("roll").put("id", redirect.path("id").asLong()).put("ts", redirect.path("ts").asLong());
        response = featureHttp(cookie, request);
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "bone")).path("stress").path("on").asInt());
        assertEquals(400, featureHttp(cookie, request).statusCode());
        request.remove("roll");
        request.put("actionId", "use");
        request.put("key", "card:Hold the Line");
        response = featureHttp(cookie, request);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "bone"));
        assertEquals(5, saved.path("hope").path("on").asInt());
        assertTrue(java.util.stream.StreamSupport.stream(saved.path("effects").spliterator(), false)
                .anyMatch(effect -> effect.path("name").asText().equals("Hold the Line")));
    }

    @Test
    void boneValorRestPaysRecoveryOnceRepairsNamedAlliesAndRejectsDuplicateCommit() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("resting").name("Resting").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("rest-ally").name("Repaired Ally").ownerId(playerId()).build());
        ObjectNode before = bloodSheet("recovery", "armorer");
        before.putObject("description").put("Notes", "r".repeat(70_000));
        before.putObject("armorTrack").put("on", 3).put("slots", 6);
        store.saveSheet(campaign.getId(), "resting", before.toString());
        ObjectNode ally = bloodSheet();
        ally.putObject("armorTrack").put("on", 2).put("slots", 6);
        store.saveSheet(campaign.getId(), "rest-ally", ally.toString());
        ObjectNode body = MAPPER.createObjectNode().put("actorId", "resting");
        ObjectNode rest = body.putObject("rest").put("kind", "short").put("report", "Repair Armor.");
        ObjectNode next = before.deepCopy().put("shortRestsInRow", 1);
        next.withObject("/armorTrack").put("on", 0);
        rest.set("sheet", next);
        rest.putArray("picks").addObject().put("move", "repair");
        ObjectNode options = rest.putObject("options");
        options.putObject("passives").put("card:Recovery|ally", true);
        options.putObject("allies").put("card:Recovery|ally", "rest-ally");
        String cookie = cookie();
        var response = featureHttp(cookie, body);
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(5, MAPPER.readTree(store.loadSheet(campaign.getId(), "resting")).path("hope").path("on").asInt());
        JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "rest-ally"));
        assertEquals(1, saved.path("armorTrack").path("on").asInt());
        assertTrue(saved.path("effects").path(0).path("consumeLongRestMove").asBoolean());
        assertTrue(dmMessages.stream().anyMatch(m -> m.path("text").asText().contains("Repaired Ally cleared 1 Armor Slot")));
        assertEquals(400, featureHttp(cookie, body).statusCode());
    }

    @Test
    void versionedRestAndDamageActionsReturnLatestSheetWithoutApplyingStaleSnapshots() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("versioned-rest").name("Resting").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("versioned-damage").name("Damaged").ownerId(playerId()).build());
        ObjectNode beforeRest = bloodSheet();
        beforeRest.putObject("armorTrack").put("on", 0).put("slots", 6);
        store.saveSheet(campaign.getId(), "versioned-rest", beforeRest.toString());
        String cookie = cookie();
        String staleRestVersion = MAPPER.readTree(sheetRead(cookie, "versioned-rest").body()).path("version").asText();
        ObjectNode latestRest = beforeRest.deepCopy().put("notes", "DM note").put("gold", 25);
        store.saveSheet(campaign.getId(), "versioned-rest", latestRest.toString());

        ObjectNode restBody = MAPPER.createObjectNode().put("actorId", "versioned-rest").put("expectedSheetVersion", staleRestVersion);
        ObjectNode staleRest = restBody.putObject("rest").put("kind", "short").put("report", "Short rest.");
        staleRest.set("sheet", beforeRest.deepCopy().put("shortRestsInRow", 1));
        staleRest.putArray("picks");
        staleRest.putObject("options");
        var restConflict = featureHttp(cookie, restBody);
        assertEquals(409, restConflict.statusCode(), restConflict.body());
        JsonNode restConflictBody = MAPPER.readTree(restConflict.body());
        assertEquals("DM note", restConflictBody.path("sheet").path("notes").asText());
        assertEquals(25, restConflictBody.path("sheet").path("gold").asInt());
        assertEquals(latestRest, MAPPER.readTree(store.loadSheet(campaign.getId(), "versioned-rest")));

        restBody.put("expectedSheetVersion", restConflictBody.path("version").asText());
        ((ObjectNode) restBody.path("rest")).set("sheet", latestRest.deepCopy().put("shortRestsInRow", 1));
        var restRetry = featureHttp(cookie, restBody);
        assertEquals(200, restRetry.statusCode(), restRetry.body());
        JsonNode savedRest = MAPPER.readTree(store.loadSheet(campaign.getId(), "versioned-rest"));
        assertEquals("DM note", savedRest.path("notes").asText());
        assertEquals(25, savedRest.path("gold").asInt());
        assertEquals(1, savedRest.path("shortRestsInRow").asInt());

        ObjectNode beforeDamage = bloodSheet("octarine-brace");
        store.saveSheet(campaign.getId(), "versioned-damage", beforeDamage.toString());
        String staleDamageVersion = MAPPER.readTree(sheetRead(cookie, "versioned-damage").body()).path("version").asText();
        ObjectNode latestDamage = beforeDamage.deepCopy().put("notes", "Updated by DM").put("gold", 17);
        store.saveSheet(campaign.getId(), "versioned-damage", latestDamage.toString());
        ObjectNode damageBody = MAPPER.createObjectNode().put("actorId", "versioned-damage").put("expectedSheetVersion", staleDamageVersion);
        damageBody.putObject("incomingDamage").set("sheet", beforeDamage);
        var damageConflict = featureHttp(cookie, damageBody);
        assertEquals(409, damageConflict.statusCode(), damageConflict.body());
        JsonNode damageConflictBody = MAPPER.readTree(damageConflict.body());
        assertEquals("Updated by DM", damageConflictBody.path("sheet").path("notes").asText());
        assertEquals(17, damageConflictBody.path("sheet").path("gold").asInt());
        assertEquals(latestDamage, MAPPER.readTree(store.loadSheet(campaign.getId(), "versioned-damage")));
    }

    @Test
    void boneValorIncomingDamageGrantsFearAndClearsRiseUpStressOnlyOnce() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("braced").name("Braced").ownerId(playerId()).build());
        ObjectNode before = bloodSheet("octarine-brace", "rise-up");
        before.putObject("description").put("Notes", "d".repeat(70_000));
        before.putObject("armorTrack").put("on", 0).put("slots", 6);
        before.withObject("/stress").put("on", 3);
        store.saveSheet(campaign.getId(), "braced", before.toString());
        ObjectNode body = MAPPER.createObjectNode().put("actorId", "braced");
        ObjectNode damage = body.putObject("incomingDamage").put("report", "Damage taken.");
        ObjectNode next = before.deepCopy();
        next.withObject("/armorTrack").put("on", 1);
        next.withObject("/hp").put("on", 1);
        next.withObject("/stress").put("on", 2);
        damage.set("sheet", next);
        ObjectNode input = damage.putObject("input").put("damage", 12).put("type", "physical").put("armor", true);
        // Task L2b: both cards are v2 in the live catalog; a rule's ID is mitigation-<option id>.
        input.putArray("selected").add("card:Octarine Brace/mitigation-octarine");
        ObjectNode result = damage.putObject("result").put("armorUsed", 1).put("armorMarked", 1).put("hp", 1).put("final", 1);
        var applied = result.putArray("applied");
        applied.addObject().put("key", "card:Octarine Brace").put("id", "mitigation-octarine");
        applied.addObject().put("key", "card:Rise Up").put("id", "mitigation-rise");
        int fear = campaign.getFear();
        String cookie = cookie();
        assertTrue(MAPPER.writeValueAsBytes(body).length > 65536);
        ObjectNode oversizedSheet = body.deepCopy();
        ((ObjectNode) oversizedSheet.path("incomingDamage").path("sheet").path("description")).put("Notes", "s".repeat(OnlineSessionServer.MAX_SHEET_BYTES));
        var rejectedSheet = featureHttp(cookie, oversizedSheet);
        assertEquals(413, rejectedSheet.statusCode());
        assertEquals("Sheet is too large", MAPPER.readTree(rejectedSheet.body()).path("error").asText());
        ObjectNode oversizedMetadata = body.deepCopy();
        ((ObjectNode) oversizedMetadata.path("incomingDamage")).put("report", "m".repeat(65536));
        assertEquals(413, featureHttp(cookie, oversizedMetadata).statusCode());
        assertEquals(fear, campaign.getFear());
        assertEquals(before, MAPPER.readTree(store.loadSheet(campaign.getId(), "braced")));
        var response = featureHttp(cookie, body);
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(fear + 1, campaign.getFear());
        assertTrue(dmMessages.stream().anyMatch(m -> m.path("actorId").asText().equals("braced") && m.path("incomingDamage").asBoolean()));
        assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "braced")).path("stress").path("on").asInt());
        assertEquals(400, featureHttp(cookie, body).statusCode());
        assertEquals(fear + 1, campaign.getFear());
    }

    @Test
    void ordinaryFeatureRequestsKeepTheMessageSizeLimit() throws Exception {
        ObjectNode body = MAPPER.createObjectNode().put("actorId", "ordinary")
                .put("key", "card:Hold the Line").put("actionId", "use").put("padding", "x".repeat(65536));
        var response = featureHttp(cookie(), body);
        assertEquals(413, response.statusCode(), response.body());
        assertEquals("Feature request is too large.", MAPPER.readTree(response.body()).path("error").asText());
    }

    @Test
    void boneValorIncomingDamagePreservesExistingRecoveryAndQuantityCosts() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("recovering").name("Recovering").ownerId(playerId()).build());
        ObjectNode before = bloodSheet("rise-up");
        before.putObject("armorTrack").put("on", 0).put("slots", 6);
        before.withObject("/stress").put("on", 3);
        before.withObject("/hope").put("on", 6);
        ObjectNode auto = before.withArray("features").addObject().put("name", "Mitigation").putObject("automation");
        var options = auto.putArray("mitigation");
        options.addObject().put("id", "recover").put("label", "Not Done Yet").put("passive", true).put("recoveryChoice", true);
        options.addObject().put("id", "paid").put("label", "Paid").put("quantity", true).putObject("cost").put("hope", 1);
        store.saveSheet(campaign.getId(), "recovering", before.toString());
        ObjectNode body = MAPPER.createObjectNode().put("actorId", "recovering");
        ObjectNode damage = body.putObject("incomingDamage").put("report", "Damage taken.");
        ObjectNode next = before.deepCopy();
        next.withObject("/hp").put("on", 3);
        next.withObject("/stress").put("on", 1);
        next.withObject("/hope").put("on", 4);
        damage.set("sheet", next);
        ObjectNode input = damage.putObject("input").put("damage", 30).put("type", "physical").put("recovery", "stress");
        input.putArray("selected").add("feat:Mitigation/paid");
        input.putObject("quantities").put("feat:Mitigation/paid", 2);
        ObjectNode result = damage.putObject("result").put("armorUsed", 0).put("armorMarked", 0).put("hp", 3).put("final", 3);
        var applied = result.putArray("applied");
        applied.addObject().put("key", "card:Rise Up").put("id", "mitigation-rise");
        applied.addObject().put("key", "feat:Mitigation").put("id", "recover");
        applied.addObject().put("key", "feat:Mitigation").put("id", "paid");
        var response = featureHttp(cookie(), body);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "recovering"));
        assertEquals(1, saved.path("stress").path("on").asInt());
        assertEquals(4, saved.path("hope").path("on").asInt());
    }

    /**
     * Task L1: the host's incoming-damage path reads a v2 source's damage.before rules (through the P4 accessor) exactly as it read
     * the v1 options they were converted from: the same costs (including v1's "@hp"), Armor Slot costs and gates.
     */
    @Test
    void boneValorIncomingDamageReadsV2MitigationRulesLikeTheirV1Options() throws Exception {
        String v1 = """
                {"mitigation":[{"id":"paid","label":"Paid","cost":{"hope":1,"stress":"@hp"}},
                  {"id":"plate","label":"Plate","passive":true,"when":{"armor":true},"armorCost":{"stress":1}}]}""";
        // The converter's output for those options (l1-mitigation.test.ts pins the converter).
        String v2 = """
                {"rules":[
                  {"id":"mitigation-paid","label":"Paid","trigger":{"type":"event","event":"damage.before","activation":"optional"},
                   "steps":[{"type":"spend","resource":{"track":"hope"},"amount":1},
                            {"type":"spend","resource":{"track":"stress"},"amount":{"expr":"event.damage.markedHp"}}]},
                  {"id":"mitigation-plate","label":"Plate","trigger":{"type":"event","event":"damage.before","activation":"automatic"},
                   "steps":[{"type":"damageGate","gate":"armorMarked"},
                            {"type":"adjustDamage","operation":"armorCost","resource":{"track":"stress"},"amount":1}]}]}""";
        JsonNode one = guardedDamage("guarded-v1", v1, "paid", "plate");
        JsonNode two = guardedDamage("guarded-v2", v2, "mitigation-paid", "mitigation-plate");
        for (String track : List.of("hp", "stress", "hope", "armorTrack"))
            assertEquals(one.path(track).path("on").asInt(), two.path(track).path("on").asInt(), track);
        // Rise Up clears 1 Stress; the HP (2) the damage marks is paid as Stress, the marked Armor Slot costs 1 Stress.
        assertEquals(1 + 2 + 1 - 1, one.path("stress").path("on").asInt());
        assertEquals(5, one.path("hope").path("on").asInt());
        // The same rules on equipped armor: the host finds the armor row and validates it as armor.
        JsonNode armor = guardedDamage("guarded-v2-armor", v2, "mitigation-paid", "mitigation-plate");
        JsonNode armorV1 = guardedDamage("guarded-v1-armor", v1, "paid", "plate");
        for (String track : List.of("hp", "stress", "hope", "armorTrack"))
            assertEquals(armorV1.path(track).path("on").asInt(), armor.path(track).path("on").asInt(), "armor " + track);
        assertEquals(one.path("stress").path("on").asInt(), armor.path("stress").path("on").asInt());

        // A gate the host checks: the v2 Plate rule without a marked Armor Slot is refused like the v1 option.
        assertEquals(400, guardedDamageResponse("guarded-v2-unarmored", v2, false, "mitigation-paid", "mitigation-plate").statusCode());
        assertEquals(400, guardedDamageResponse("guarded-v1-unarmored", v1, false, "paid", "plate").statusCode());
    }

    /**
     * Task L2b: the host's incoming-damage path reads the options it settles itself (quantity, gained Hope, marked and cleared Stress,
     * the recovery choice, Fear) from a v2 rule exactly as from the v1 option it was converted from.
     */
    @Test
    void boneValorIncomingDamageReadsV2L2bFieldsLikeTheirV1Options() throws Exception {
        String v1 = """
                {"mitigation":[
                  {"id":"paid","label":"Paid","quantity":true,"cost":{"hope":1},"gainHope":2,"markStress":1,"giveFear":1},
                  {"id":"rec","label":"Rec","passive":true,"recoveryChoice":true},
                  {"id":"clr","label":"Clr","passive":true,"when":{"markingHp":true},"clearStress":1}]}""";
        // The converter's output for those options (l2b-mitigation.test.ts pins the converter).
        String v2 = """
                {"rules":[
                 {"id":"mitigation-paid","trigger":{"type":"event","event":"damage.before","activation":"optional"},"label":"Paid","steps":[
                  {"type":"requestAmount","prompt":"How many to spend","min":1,"max":20,"as":"quantity","inline":true,"costSuffix":" each"},
                  {"type":"spend","resource":{"track":"hope"},"amount":1},
                  {"type":"adjustDamage","operation":"markStress","amount":1},
                  {"type":"changeFear","operation":"gain","amount":1},
                  {"type":"change","resource":{"track":"hope"},"operation":"gain","amount":2,"as":"hopeGained"},
                  {"type":"report","text":"Paid: gained {gained} Hope.","values":{"gained":{"expr":"results.hopeGained"}}}]},
                 {"id":"mitigation-rec","trigger":{"type":"event","event":"damage.before","activation":"automatic"},"label":"Rec","steps":[
                  {"type":"choose","prompt":"Not Done Yet (automatic on Severe damage)","min":1,"max":1,"as":"recovery",
                   "options":[{"id":"hope","label":"Gain 1 Hope"},{"id":"stress","label":"Clear 1 Stress"}],
                   "inline":{"default":{"expr":"actor.tracks.hope.current < actor.tracks.hope.max ? \\\"hope\\\" : \\\"stress\\\""},"ariaLabel":"Not Done Yet recovery"}},
                  {"type":"branch","condition":{"expr":"contains(results.recovery, \\\"stress\\\")"},
                   "then":[{"type":"change","resource":{"track":"stress"},"operation":"clear","amount":1,"as":"cleared"},
                           {"type":"report","text":"Not Done Yet: cleared {amount} Stress.","values":{"amount":{"expr":"results.cleared"}}}],
                   "else":[{"type":"change","resource":{"track":"hope"},"operation":"gain","amount":1,"as":"gained"},
                           {"type":"report","text":"Not Done Yet: gained {amount} Hope.","values":{"amount":{"expr":"results.gained"}}}]}]},
                 {"id":"mitigation-clr","trigger":{"type":"event","event":"damage.before","activation":"automatic"},"label":"Clr","steps":[
                  {"type":"damageGate","gate":"markingHp"},{"type":"damageGate","gate":"marksHp"},
                  {"type":"change","resource":{"track":"stress"},"operation":"clear","amount":1,"as":"stressCleared"},
                  {"type":"report","text":"{source}: cleared {cleared} Stress.","values":{"cleared":{"expr":"results.stressCleared"}}}]}]}""";
        int fear = campaign.getFear();
        JsonNode one = l2bDamage("l2b-v1", v1, "");
        assertEquals(fear + 1, campaign.getFear());
        JsonNode two = l2bDamage("l2b-v2", v2, "mitigation-");
        assertEquals(fear + 2, campaign.getFear());
        for (String track : List.of("hp", "stress", "hope"))
            assertEquals(one.path(track).path("on").asInt(), two.path(track).path("on").asInt(), track);
        // Stress 3: +1 marked by Paid, -1 by Clr, -1 by the recovery choice; Hope 4: -2 for two of Paid, +2 gained.
        assertEquals(2, one.path("stress").path("on").asInt());
        assertEquals(4, one.path("hope").path("on").asInt());
    }

    /**
     * Task L2c: the live Blood-Touched and Valor-Touched cards are v2 (damage.after rules), and an effect's mitigation option is a v2
     * effect instance's damage.before rule. When the damage commits through the host (Rise Up clears Stress), the host recomputes Hope
     * from the cards' rewards (Blood-Touched's Hope, Valor-Touched's Armor clear with the armor's Overflowing Hope) and accepts the held
     * effect's option, exactly as for the archived v1 cards and the v1 effect.
     */
    @Test
    void boneValorIncomingDamageReadsLiveV2DamageRewardsAndEffectOptionsLikeV1() throws Exception {
        JsonNode one = rewardDamage("rewards-v1", V1Catalogs.directory(), "rise", "incorporeal");
        JsonNode two = rewardDamage("rewards-v2", LIVE, "mitigation-rise", "mitigation-incorporeal");
        for (String track : List.of("hp", "stress", "hope", "armorTrack"))
            assertEquals(one.path(track).path("on").asInt(), two.path(track).path("on").asInt(), track);
        // Hope 2: +1 Blood-Touched (2 HP marked), +1 Overflowing (Valor-Touched clears 1 Armor Slot with none marked).
        assertEquals(4, two.path("hope").path("on").asInt());
        // The v2 cards' conditions are read, not skipped: below the Valor gate (Valor-Touched, Rise Up and one more Valor card), only
        // Blood-Touched's Hope is added.
        JsonNode fewer = rewardDamage("rewards-v2-fewer", LIVE, "mitigation-rise", "mitigation-incorporeal", 1);
        assertEquals(3, fewer.path("hope").path("on").asInt());
    }

    private JsonNode rewardDamage(String actorId, Path folder, String riseId, String effectOptionId) throws Exception {
        return rewardDamage(actorId, folder, riseId, effectOptionId, 3);
    }

    private JsonNode rewardDamage(String actorId, Path folder, String riseId, String effectOptionId, int valorCards) throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id(actorId).name("Touched").ownerId(playerId()).build());
        ObjectNode before = witchHostSheet();
        before.putArray("features");
        var cards = before.putArray("loadout");
        for (JsonNode card : MAPPER.readTree(folder.resolve("domain-cards.json").toFile()).path("entries"))
            if (List.of("rise-up", "blood-touched", "valor-touched").contains(card.path("id").asText()))
                cards.add(((ObjectNode) card.deepCopy()).put("instanceId", "card-" + card.path("id").asText()));
        for (int i = 1; i <= 3; i++) cards.addObject().put("name", "Blood card " + i).put("domain", "Blood");
        for (int i = 1; i <= valorCards; i++) cards.addObject().put("name", "Valor card " + i).put("domain", "Valor");
        before.putObject("activeArmor").put("name", "Reservoir").put("score", 3).putObject("automation").put("overflowHope", 1);
        before.putObject("armorTrack").put("on", 0).put("slots", 3);
        before.withObject("/stress").put("on", 3);
        before.withObject("/hope").put("on", 2).put("slots", 6);
        // The held Soulweave Cloak effect (its passive physical resistance), as the item's action applies it in each version.
        JsonNode cloak = null;
        for (JsonNode item : MAPPER.readTree(folder.resolve("items.json").toFile()).path("entries"))
            if ("soulweave-cloak".equals(item.path("id").asText())) cloak = item.path("automation");
        assertNotNull(cloak);
        ObjectNode effect = null;
        java.util.ArrayDeque<JsonNode> queue = new java.util.ArrayDeque<>(List.of(cloak));
        while (!queue.isEmpty()) {
            JsonNode node = queue.poll();
            if (node.isObject() && "Incorporeal (Soulweave Cloak)".equals(node.path("name").asText()) && node.has("kind")) effect = node.deepCopy();
            node.forEach(queue::add);
        }
        assertNotNull(effect);
        if (effect.has("duration")) effect.set("until", effect.remove("duration"));
        effect.put("id", "cloak").put("source", "Soulweave Cloak");
        before.withArray("effects").add(effect);
        store.saveSheet(campaign.getId(), actorId, before.toString());
        ObjectNode body = MAPPER.createObjectNode().put("actorId", actorId);
        ObjectNode damage = body.putObject("incomingDamage").put("report", "Damage taken.");
        ObjectNode next = before.deepCopy();
        next.withObject("/hp").put("on", 2);
        damage.set("sheet", next);
        damage.putObject("input").put("damage", 20).put("type", "physical").putArray("selected");
        ObjectNode result = damage.putObject("result").put("armorUsed", 0).put("armorMarked", 0).put("hp", 2)
                .put("hpBeforeReplace", 2).put("final", 2).put("damage", 10);
        var applied = result.putArray("applied");
        applied.addObject().put("key", "card:Rise Up").put("id", riseId);
        applied.addObject().put("key", "effect:cloak").put("id", effectOptionId);
        if (guardedCookie == null) guardedCookie = cookie();
        var response = featureHttp(guardedCookie, body);
        assertEquals(200, response.statusCode(), response.body());
        return MAPPER.readTree(store.loadSheet(campaign.getId(), actorId));
    }

    private JsonNode l2bDamage(String actorId, String automation, String prefix) throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id(actorId).name("Guarded").ownerId(playerId()).build());
        ObjectNode before = bloodSheet();
        before.putObject("armorTrack").put("on", 0).put("slots", 6);
        before.withObject("/stress").put("on", 3);
        before.withObject("/hope").put("on", 4);
        before.withArray("features").addObject().put("name", "Guard").set("automation", MAPPER.readTree(automation));
        store.saveSheet(campaign.getId(), actorId, before.toString());
        ObjectNode body = MAPPER.createObjectNode().put("actorId", actorId);
        ObjectNode damage = body.putObject("incomingDamage").put("report", "Damage taken.");
        ObjectNode next = before.deepCopy();
        next.withObject("/hp").put("on", 2);
        damage.set("sheet", next);
        ObjectNode input = damage.putObject("input").put("damage", 20).put("type", "physical").put("recovery", "stress");
        input.putArray("selected").add("feat:Guard/" + prefix + "paid");
        input.putObject("quantities").put("feat:Guard/" + prefix + "paid", 2);
        ObjectNode result = damage.putObject("result").put("armorUsed", 0).put("armorMarked", 0).put("hp", 2)
                .put("hpBeforeReplace", 2).put("final", 2);
        var applied = result.putArray("applied");
        for (String id : List.of("paid", "rec", "clr")) applied.addObject().put("key", "feat:Guard").put("id", prefix + id);
        if (guardedCookie == null) guardedCookie = cookie();
        var response = featureHttp(guardedCookie, body);
        assertEquals(200, response.statusCode(), response.body());
        return MAPPER.readTree(store.loadSheet(campaign.getId(), actorId));
    }

    /**
     * Task L2b: the Juggernaut mastery is v2 in the live catalog. The host reads Pummeljoy's reward rule from it (the catalog row, not
     * a stored copy) and gives the same single claim as the v1 /api/roll-reward test, the client naming the applicable rule.
     */
    @Test
    void liveV2PummeljoyJoinsTheSingleClaimLikeV1() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Brawler").ownerId(playerId()).build());
        rewardSheet(2, 3);
        ObjectNode sheet = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        // The live catalog's Pummeljoy (v2), as the browser stores it on the row.
        ObjectNode feature = sheet.putArray("features").addObject().put("name", "Pummeljoy").put("instanceId", "feat-7");
        for (JsonNode entry : MAPPER.readTree(LIVE.resolve("classes.json").toFile()).path("entries"))
            if ("brawler-juggernaut-mastery".equals(entry.path("id").asText()))
                for (JsonNode candidate : entry.path("features"))
                    if ("Pummeljoy".equals(candidate.path("name").asText())) feature.set("automation", candidate.path("automation").deepCopy());
        assertTrue(feature.path("automation").has("rules"), "the live Pummeljoy is v2");
        sheet.putArray("activeWeapons").addObject().put("name", "Brawler's Strike").put("range", "Melee");
        store.saveSheet(campaign.getId(), "reward-actor", sheet.toString());
        String cookie = cookie();
        ObjectNode roll = rewardRoll(5520, 7, 7);
        roll.put("source", "attack,action").put("weapon", "Brawler's Strike");
        store.replaceHistoryEntry(campaign.getId(), 5520, 1234, roll);
        assertEquals(400, rewardHttp(cookie, "reward-actor", roll, "feat-9", "critical-melee-reward").statusCode());
        var claimed = rewardHttp(cookie, "reward-actor", roll, "feat-7", "critical-melee-reward");
        assertEquals(200, claimed.statusCode(), claimed.body());
        JsonNode updated = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        assertEquals(4, updated.path("hope").path("on").asInt());
        assertEquals(1, updated.path("stress").path("on").asInt());
        assertEquals(400, rewardHttp(cookie, "reward-actor", roll, "feat-7", "critical-melee-reward").statusCode());
    }

    private JsonNode guardedDamage(String actorId, String automation, String paid, String plate) throws Exception {
        var response = guardedDamageResponse(actorId, automation, true, paid, plate);
        assertEquals(200, response.statusCode(), response.body());
        return MAPPER.readTree(store.loadSheet(campaign.getId(), actorId));
    }

    private java.net.http.HttpResponse<String> guardedDamageResponse(String actorId, String automation, boolean armor, String paid,
                                                                      String plate) throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id(actorId).name("Guarded").ownerId(playerId()).build());
        ObjectNode before = bloodSheet("rise-up");
        before.putObject("armorTrack").put("on", 0).put("slots", 6);
        before.withObject("/stress").put("on", 1);
        before.withObject("/hope").put("on", 6);
        // An actor ID ending in "-armor" holds the source as its equipped armor (key armor:Guard, category inferred from the key).
        boolean armorSlot = actorId.endsWith("-armor");
        if (armorSlot) before.putObject("activeArmor").put("name", "Guard").put("score", 3).put("major", 5).put("severe", 11)
                .put("tier", 1).set("automation", MAPPER.readTree(automation));
        else before.withArray("features").addObject().put("name", "Guard").set("automation", MAPPER.readTree(automation));
        String key = armorSlot ? "armor:Guard" : "feat:Guard";
        store.saveSheet(campaign.getId(), actorId, before.toString());
        ObjectNode body = MAPPER.createObjectNode().put("actorId", actorId);
        ObjectNode damage = body.putObject("incomingDamage").put("report", "Damage taken.");
        ObjectNode next = before.deepCopy();
        next.withObject("/hp").put("on", 2);
        next.withObject("/armorTrack").put("on", armor ? 1 : 0);
        damage.set("sheet", next);
        ObjectNode input = damage.putObject("input").put("damage", 20).put("type", "physical").put("armor", armor);
        input.putArray("selected").add(key + "/" + paid);
        ObjectNode result = damage.putObject("result").put("armorUsed", armor ? 1 : 0).put("armorMarked", armor ? 1 : 0)
                .put("hp", 2).put("hpBeforeReplace", 2).put("final", 2);
        var applied = result.putArray("applied");
        applied.addObject().put("key", "card:Rise Up").put("id", "mitigation-rise");
        applied.addObject().put("key", key).put("id", paid);
        applied.addObject().put("key", key).put("id", plate);
        if (guardedCookie == null) guardedCookie = cookie();
        return featureHttp(guardedCookie, body);
    }

    private String guardedCookie;

    @Test
    void boneValorDeathrunCommitsFirstDiceThenReusesAndRejectsStaleCounters() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("runner").name("Runner").ownerId(playerId()).build());
        ObjectNode sheet = bloodSheet("deathrun");
        sheet.putObject("proficiency").put("on", 2);
        sheet.putArray("activeWeapons").addObject().put("name", "Sword").put("damage", "d8").put("trait", "Strength");
        store.saveSheet(campaign.getId(), "runner", sheet.toString());
        String cookie = cookie();
        ObjectNode action = MAPPER.createObjectNode().put("actorId", "runner").put("key", "card:Deathrun").put("actionId", "use");
        var response = featureHttp(cookie, action);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode effect = MAPPER.readTree(store.loadSheet(campaign.getId(), "runner")).path("effects").path(0);
        String effectId = effect.path("id").asText();
        ObjectNode body = MAPPER.createObjectNode().put("actorId", "runner");
        ObjectNode roll = body.putObject("transactionalRoll").put("ref", "run-first").put("kind", "dice")
                .put("source", "damage").put("weapon", "Sword").put("expression", "3d8");
        roll.putArray("contributions").addObject().put("label", "Sword").put("expression", "3d8");
        roll.putArray("hostOptions").addObject().put("key", "effect:" + effectId).put("id", "damage");
        roll.putObject("deathrun").put("effectId", effectId).put("count", 0);
        response = featureHttp(cookie, body);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode first = dmMessages.stream().filter(m -> m.path("ref").asText().equals("run-first")).findFirst().orElseThrow();
        assertEquals(200, featureHttp(cookie, body).statusCode());
        roll.put("ref", "stale-first");
        assertEquals(400, featureHttp(cookie, body).statusCode());
        roll.withObject("/deathrun").put("count", 1);
        roll.put("ref", "run-second").put("deathrunRemove", 1);
        response = featureHttp(cookie, body);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode second = dmMessages.stream().filter(m -> m.path("ref").asText().equals("run-second")).findFirst().orElseThrow();
        assertEquals(first.path("total").asInt() - first.path("rolls").path(1).asInt(), second.path("total").asInt());
        assertEquals(2, second.path("rolls").size());
        assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "runner")).path("hope").path("on").asInt());
    }

    @Test
    void deathrunWithBrawlersStrikeRemovesDiceFromEitherOriginalPool() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("runner").name("Runner").ownerId(playerId()).build());
        ObjectNode sheet = bloodSheet("deathrun");
        sheet.putObject("proficiency").put("on", 2);
        sheet.putArray("activeWeapons").addObject().put("name", "Brawler's Strike").put("damage", "d8+d6").put("trait", "Strength");
        store.saveSheet(campaign.getId(), "runner", sheet.toString());
        String cookie = cookie();
        ObjectNode action = MAPPER.createObjectNode().put("actorId", "runner").put("key", "card:Deathrun").put("actionId", "use");
        var response = featureHttp(cookie, action);
        assertEquals(200, response.statusCode(), response.body());
        String effectId = MAPPER.readTree(store.loadSheet(campaign.getId(), "runner")).path("effects").path(0).path("id").asText();
        ObjectNode body = MAPPER.createObjectNode().put("actorId", "runner");
        ObjectNode roll = body.putObject("transactionalRoll").put("ref", "mixed-first").put("kind", "dice")
                .put("source", "damage").put("weapon", "Brawler's Strike").put("expression", "3d8+3d6");
        roll.putArray("contributions").addObject().put("label", "Brawler's Strike").put("expression", "3d8+3d6");
        roll.putArray("hostOptions").addObject().put("key", "effect:" + effectId).put("id", "damage");
        roll.putObject("deathrun").put("effectId", effectId).put("count", 0);
        response = featureHttp(cookie, body);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode first = dmMessages.stream().filter(m -> m.path("ref").asText().equals("mixed-first")).findFirst().orElseThrow();
        assertEquals(6, first.path("rolls").size());
        roll.withObject("/deathrun").put("count", 1);
        roll.put("ref", "mixed-second").put("deathrunRemove", 4);
        response = featureHttp(cookie, body);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode second = dmMessages.stream().filter(m -> m.path("ref").asText().equals("mixed-second")).findFirst().orElseThrow();
        assertEquals(first.path("total").asInt() - first.path("rolls").path(4).asInt(), second.path("total").asInt());
        assertEquals("3d8+2d6", second.path("expression").asText());
        roll.withObject("/deathrun").put("count", 2);
        roll.put("ref", "mixed-third").put("deathrunRemove", 0);
        response = featureHttp(cookie, body);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode third = dmMessages.stream().filter(m -> m.path("ref").asText().equals("mixed-third")).findFirst().orElseThrow();
        assertEquals(second.path("total").asInt() - first.path("rolls").path(0).asInt(), third.path("total").asInt());
        assertEquals("2d8+2d6", third.path("expression").asText());
        roll.put("ref", "mixed-stale");
        assertEquals(400, featureHttp(cookie, body).statusCode());
    }

    /**
     * Task H1 end to end: an after-roll rule's repostRoll (v2 multi-target dice, Deathrun's continuation) makes the batch post
     * the roll in chat again without the chosen dice. The new roll is the batch's own result (no host round trip before it),
     * persisted with the claim on the original in one transaction, delivered to the roll's recipients, and a repeat on the same
     * roll is rejected by the claim. The reused card is a differently named feature with other parameters (two dice, a label).
     */
    @Test
    void repostRollPostsTheRollAgainWithoutTheChosenDiceInTheBatchTransaction() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("hero").name("Hero").ownerId(playerId()).build());
        ObjectNode hero = communitySheet("Seaborne");
        hero.putArray("loadout").add(claimsCard("Chain Lightning", "chain", MAPPER.readTree("""
                {"rules":[{"id":"arc","label":"Arc to the next target","trigger":{"type":"roll","phase":"after","on":"damage","activation":"optional"},
                  "presentation":{"noReport":true},
                  "steps":[{"type":"repostRoll","where":{"expr":"die.kept"},"count":2,"prompt":"Remove two dice","label":"Chain Lightning arc",
                    "consequence":"Arcs on with {result} damage.","as":"left"}]}]}""")));
        store.saveSheet(campaign.getId(), "hero", hero.toString());
        compendiumDir = null;
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            ws.sendText("""
                    {"type":"roll","expression":"4d10+3","source":"damage","actorId":"hero","label":"Lightning damage",
                    "contributions":[{"label":"Lightning","expression":"4d10"},{"label":"Bonus","expression":"3"}]}
                    """, true).join();
            JsonNode roll = inbox.next("roll");
            java.util.function.Supplier<ObjectNode> batch = () -> {
                ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "hero").put("rule", "arc")
                        .put("label", "Arc to the next target");
                request.putObject("source").put("key", "chain").put("name", "Chain Lightning");
                request.putObject("sources").putObject("chain").putNull("expected").put("kind", "card").put("name", "Chain Lightning");
                ObjectNode op = request.putArray("operations").addObject().put("type", "repostRoll").put("source", "chain")
                        .put("from", "event-roll").put("label", "Chain Lightning arc").put("consequence", "Arcs on with {result} damage.");
                op.putArray("dice").add(0).add(2);
                request.putArray("reports");
                ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
                reference.set("rolls", roll.path("rolls").deepCopy());
                reference.set("total", roll.path("total").deepCopy());
                return request;
            };
            var applied = automationBatchHttp(cookie, batch.get());
            assertEquals(200, applied.statusCode(), applied.body());
            JsonNode arc = inbox.next("roll");
            int removed = roll.path("rolls").get(0).asInt() + roll.path("rolls").get(2).asInt();
            assertEquals(roll.path("total").asInt() - removed, arc.path("total").asInt());
            assertEquals("2d10+3", arc.path("expression").asText());
            assertEquals(List.of(roll.path("rolls").get(1).asInt(), roll.path("rolls").get(3).asInt()),
                    List.of(arc.path("rolls").get(0).asInt(), arc.path("rolls").get(1).asInt()));
            assertEquals("Chain Lightning arc", arc.path("label").asText());
            assertEquals("Arcs on with " + arc.path("total").asInt() + " damage.", arc.path("featureRoll").path("consequence").asText());
            assertEquals("Chain Lightning", arc.path("featureRoll").path("name").asText());
            assertEquals("damage", arc.path("source").asText());
            assertEquals("hero", arc.path("actorId").asText());
            assertTrue(arc.path("id").asLong() > roll.path("id").asLong());
            assertEquals(arc.path("total"), savedRoll(arc).path("total"));
            assertEquals("[\"hero:v2:chain:arc\"]", savedRoll(roll).path("featureUses").toString());
            assertEquals(roll.path("total"), savedRoll(roll).path("total"));
            // The claim keeps the same roll from being continued twice.
            assertEquals(409, automationBatchHttp(cookie, batch.get()).statusCode());
            // The reposted roll can be continued in turn, from its own faces.
            ObjectNode next = batch.get();
            ((ObjectNode) next.path("roll")).put("id", arc.path("id").asLong()).put("ts", arc.path("ts").asLong())
                    .set("rolls", arc.path("rolls").deepCopy());
            ((ObjectNode) next.path("roll")).set("total", arc.path("total").deepCopy());
            ((com.fasterxml.jackson.databind.node.ArrayNode) next.path("operations").get(0).path("dice")).set(1, 1);
            var last = automationBatchHttp(cookie, next);
            assertEquals(400, last.statusCode(), "removing both remaining dice leaves the entry without dice: " + last.body());
        } finally {
            ws.abort();
        }
    }

    @Test
    void invisibilityCastsOnOfflineSheetsReplacesRecipientAndSpendsCasterTokensOnlyOnCommittedActions() throws Exception {
        compendiumDir = catalogs;
        campaign.getActors().add(Campaign.Actor.builder().id("invisible-caster").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("invisible-recipient").name("Recipient").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("invisible-offline").name("Offline sheet").build());
        ObjectNode caster = witchHostSheet();
        caster.putArray("features");
        caster.putObject("resources").put("invisibility", 9);
        JsonNode card = java.util.stream.StreamSupport.stream(
                MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile()).path("entries").spliterator(), false)
                .filter(entry -> "Invisibility".equals(entry.path("name").asText())).findFirst().orElseThrow();
        caster.putArray("loadout").add(card.deepCopy());
        store.saveSheet(campaign.getId(), "invisible-caster", caster.toString());
        ObjectNode target = witchHostSheet();
        target.putArray("features");
        store.saveSheet(campaign.getId(), "invisible-recipient", target.toString());
        store.saveSheet(campaign.getId(), "invisible-offline", target.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            for (String actorId : List.of("invisible-offline", "invisible-recipient")) {
                ws.sendText("""
                        {"type":"roll","kind":"duality","expression":"2d12+30","source":"action,spellcast,card:Invisibility","actorId":"invisible-caster"}
                        """, true).join();
                JsonNode rolled = inbox.next("roll");
                ObjectNode cast = MAPPER.createObjectNode().put("actorId", "invisible-caster")
                        .put("key", "card:Invisibility").put("actionId", "cast").put("targetActorId", actorId);
                cast.putObject("roll").put("id", rolled.path("id").asLong()).put("ts", rolled.path("ts").asLong());
                var response = featureHttp(cookie, cast);
                assertEquals(200, response.statusCode(), response.body());
                assertEquals(400, featureHttp(cookie, cast).statusCode());
                JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "invisible-caster"));
                assertEquals(3, saved.path("resources").path("invisibility").asInt());
                assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), actorId)).path("stress").path("on").asInt());
            }
            assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "invisible-offline")).path("effects").isEmpty());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "invisible-caster"));
            assertEquals(2, saved.path("stress").path("on").asInt());
            JsonNode recipient = MAPPER.readTree(store.loadSheet(campaign.getId(), "invisible-recipient"));
            String effectId = recipient.path("effects").get(0).path("id").asText();
            ObjectNode action = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                    .put("actorId", "invisible-recipient").put("expression", "2d12")
                    .put("source", "trait:Agility,action,option:effect:" + effectId + ":spend-token").put("ref", "invisible-action");
            ws.sendText(action.toString(), true).join();
            JsonNode rolled = inbox.next("roll");
            assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "invisible-caster")).path("resources").path("invisibility").asInt());
            ws.sendText(action.toString(), true).join();
            assertEquals(rolled.path("id").asLong(), inbox.next("roll").path("id").asLong());
            assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "invisible-caster")).path("resources").path("invisibility").asInt());
            action.put("expression", "bad-expression").put("ref", "invalid");
            ws.sendText(action.toString(), true).join();
            inbox.next("error");
            assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "invisible-caster")).path("resources").path("invisibility").asInt());
            action.put("expression", "2d12");
            for (int i = 0; i < 2; i++) {
                action.put("ref", "next-" + i);
                ws.sendText(action.toString(), true).join();
                inbox.next("roll");
            }
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "invisible-caster")).path("resources").path("invisibility").asInt());
            assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "invisible-recipient")).path("effects").isEmpty());
            ws.sendText(action.put("ref", "ended").toString(), true).join();
            inbox.next("error");
        } finally { ws.abort(); }
    }

    private ObjectNode witchHostSheet() throws Exception {
        return (ObjectNode) MAPPER.readTree("""
                {"className":"Witch","hope":{"on":6,"slots":6},"hp":{"on":0,"slots":6},
                 "stress":{"on":0,"slots":6},"traits":[{"name":"Presence","mod":3,"spellcast":true}],
                 "effects":[],"inventory":[],"resources":{},"usage":{},
                 "features":[{"name":"Enchanted Talisman","automation":{
                   "uses":{"max":1,"per":"rest"},
                   "resources":[{"id":"enchanted-talisman","initial":0,"resetOn":"rest","whileEffect":"Enchanted Talisman source"}],
                   "actions":[{"id":"use","label":"Enchanted Talisman","witchAction":"talisman"}]}},
                  {"name":"Walk Between Worlds","automation":{
                   "uses":{"max":1,"per":"rest"},
                   "resources":[{"id":"walk-between-worlds","label":"Walk Between Worlds","initial":0,"whileEffect":"Walk Between Worlds"}],
                   "rollTriggers":[{"id":"enter","label":"Walk Between Worlds","on":"feat:Walk Between Worlds",
                     "when":"success","difficulty":13,"cost":{"stress":1},
                     "steps":[{"op":"clear","resource":"walk-between-worlds","amount":"all"},
                       {"op":"gain","resource":"walk-between-worlds","amount":"@spellcast"},
                       {"op":"effect","effect":{"name":"Walk Between Worlds","kind":"buff","until":"scene","tokenResource":"walk-between-worlds"}}]}]}}]}
                """);
    }

    @Test
    void witchHostTalismanActionTransfersSpendsAtomicallyRejectsStaleCopiesAndExpiresOnRest() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("witch").name("Witch").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("holder").name("Holder").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "witch", witchHostSheet().toString());
        ObjectNode ally = witchHostSheet();
        ally.putArray("features");
        store.saveSheet(campaign.getId(), "holder", ally.toString());
        String cookie = cookie();
        ObjectNode action = MAPPER.createObjectNode().put("actorId", "witch")
                .put("key", "feat:Enchanted Talisman").put("actionId", "use");
        for (JsonNode amount : List.of(MAPPER.nullNode(), MAPPER.valueToTree(0), MAPPER.valueToTree(-1),
                MAPPER.valueToTree(1.5), MAPPER.valueToTree(7))) {
            action.set("amount", amount);
            assertEquals(400, featureHttp(cookie, action).statusCode());
        }
        assertEquals(6, MAPPER.readTree(store.loadSheet(campaign.getId(), "witch")).path("hope").path("on").asInt());
        action.put("amount", 3);
        var activation = featureHttp(cookie, action);
        assertEquals(200, activation.statusCode(), activation.body());
        assertEquals(400, featureHttp(cookie, action).statusCode());
        ObjectNode witch = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "witch"));
        assertEquals(3, witch.path("hope").path("on").asInt());
        assertEquals(3, witch.path("resources").path("enchanted-talisman").asInt());
        assertEquals(1, witch.path("usage").path("feat:Enchanted Talisman").path("used").asInt());
        JsonNode item = witch.path("inventory").get(0);
        String mirror = "talisman-tokens:witch:" + item.path("witchTalisman").path("activationId").asText();
        ObjectNode offer = MAPPER.createObjectNode().put("actorId", "witch").put("category", "item").put("offerQuantity", 1);
        offer.set("item", item);
        var offered = cardHttp(cookie, "", offer);
        assertEquals(200, offered.statusCode(), offered.body());
        String cardId = MAPPER.readTree(offered.body()).path("cardId").asText();
        ObjectNode grab = MAPPER.createObjectNode().put("actorId", "holder");
        var transfer = cardHttp(cookie, "/" + cardId + "/grab", grab);
        assertEquals(200, transfer.statusCode(), transfer.body());
        assertEquals(409, cardHttp(cookie, "/" + cardId + "/grab", grab).statusCode());
        ObjectNode holder = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "holder"));
        assertEquals(item, holder.path("inventory").get(0));
        assertEquals(3, holder.path("resources").path(mirror).asInt());
        ObjectNode stale = holder.deepCopy();
        holder.withObject("/resources").put(mirror, 1);
        var spend = saveDeathSheet(cookie, "holder", holder);
        assertEquals(200, spend.statusCode(), spend.body());
        assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "witch")).path("resources").path("enchanted-talisman").asInt());
        assertEquals(409, saveDeathSheet(cookie, "holder", stale).statusCode());
        holder = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "holder"));
        ObjectNode copied = holder.deepCopy();
        copied.withArray("inventory").add(item.deepCopy());
        assertEquals(400, saveDeathSheet(cookie, "holder", copied).statusCode());
        holder.withObject("/resources").put(mirror, 2);
        assertEquals(400, saveDeathSheet(cookie, "holder", holder).statusCode());
        witch = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "witch"));
        witch.put("shortRestsInRow", 1);
        witch.putObject("usage");
        var rest = saveDeathSheet(cookie, "witch", witch);
        assertEquals(200, rest.statusCode(), rest.body());
        holder = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "holder"));
        assertTrue(holder.path("inventory").isEmpty());
        assertTrue(holder.path("effects").isEmpty());
        assertEquals(0, holder.path("resources").path(mirror).asInt());
        assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "witch")).path("resources").path("enchanted-talisman").asInt());
        assertEquals(0, MAPPER.readTree(cardHttp(cookie, "/" + cardId, null).body()).path("available").asInt());
        action.put("amount", 1);
        assertEquals(200, featureHttp(cookie, action).statusCode());
        assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "witch")).path("inventory").size());
    }

    @Test
    void witchHostCircleAndMoonbeamPersistOfflineGrantsAndManualDismissal() throws Exception {
        campaign.getPlayers().add(Campaign.Player.builder().id("offline-player").name("Offline player").build());
        campaign.getActors().add(Campaign.Actor.builder().id("witch").name("Witch").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("offline").name("Offline").ownerId("offline-player").build());
        campaign.getActors().add(Campaign.Actor.builder().id("npc").name("NPC").build());
        ObjectNode witch = witchHostSheet();
        witch.withObject("/resources").put("circle-of-power", 3);
        witch.withArray("effects").addObject().put("id", "circle").put("witchGrant", "circle")
                .put("name", "Circle of Power").put("kind", "buff").put("until", "rest");
        witch.withArray("effects").addObject().put("id", "moon").put("witchGrant", "moonbeam")
                .put("name", "Moonbeam source").put("kind", "buff").put("until", "scene");
        store.saveSheet(campaign.getId(), "witch", witch.toString());
        store.saveSheet(campaign.getId(), "offline", witchHostSheet().toString());
        store.saveSheet(campaign.getId(), "npc", witchHostSheet().toString());
        String cookie = cookie();
        var read = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/witch"))
                .header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, read.statusCode(), read.body());
        assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "offline")).path("effects").size());
        assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "npc")).path("effects").isEmpty());
        witch = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "witch"));
        for (int i = witch.withArray("effects").size() - 1; i >= 0; i--)
            if (witch.withArray("effects").get(i).has("witchLinked")) witch.withArray("effects").remove(i);
        var dismissed = saveDeathSheet(cookie, "witch", witch);
        assertEquals(200, dismissed.statusCode(), dismissed.body());
        witch = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "witch"));
        assertEquals(2, witch.path("effects").size());
        witch.withObject("/resources").put("circle-of-power", 0);
        assertEquals(200, saveDeathSheet(cookie, "witch", witch).statusCode());
        assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "offline")).path("effects").size());
        assertNull(server.endScene());
        assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "offline")).path("effects").isEmpty());
    }

    @Test
    void witchHostWalkBetweenWorldsTriggerClearsThenGainsSpellcastAndConsumesOneRestUse() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("witch").name("Witch").ownerId(playerId()).build());
        ObjectNode witch = witchHostSheet();
        witch.withObject("/resources").put("walk-between-worlds", 9);
        witch.withArray("features").addObject().put("name", "Passive Spellcast bonus")
                .putObject("automation").putArray("modifiers").addObject().put("stat", "trait.Presence").put("value", 2);
        store.saveSheet(campaign.getId(), "witch", witch.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            assertTrue(inbox.next("hello").path("witchAutomation").asBoolean());
            ws.sendText("""
                    {"type":"roll","kind":"duality","expression":"2d12+30","source":"action,spellcast,feat:Walk Between Worlds","actorId":"witch"}
                    """, true).join();
            JsonNode roll = inbox.next("roll");
            ObjectNode enter = MAPPER.createObjectNode().put("actorId", "witch")
                    .put("key", "feat:Walk Between Worlds").put("actionId", "enter");
            enter.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            var response = featureHttp(cookie, enter);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(400, featureHttp(cookie, enter).statusCode());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "witch"));
            assertEquals(5, saved.path("resources").path("walk-between-worlds").asInt());
            assertEquals(1, saved.path("stress").path("on").asInt());
            assertEquals(1, saved.path("usage").path("feat:Walk Between Worlds").path("used").asInt());
            assertEquals("Walk Between Worlds", saved.path("effects").get(0).path("name").asText());
            assertEquals("scene", saved.path("effects").get(0).path("until").asText());
            assertNull(server.endScene());
            saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "witch"));
            assertTrue(saved.path("effects").isEmpty());
            assertEquals(0, saved.path("resources").path("walk-between-worlds").asInt());
            assertEquals(1, saved.path("usage").path("feat:Walk Between Worlds").path("used").asInt());
        } finally { ws.abort(); }
    }

    @Test
    void witchHostGlamourPreservesPaidStressAndEndsOnUnpaidHpMarks() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("witch").name("Witch").ownerId(playerId()).build());
        ObjectNode witch = witchHostSheet();
        witch.withArray("effects").addObject().put("id", "glamour").put("name", "Night's Glamour")
                .put("kind", "buff").put("until", "scene").put("endOnMarkedHp", true);
        store.saveSheet(campaign.getId(), "witch", witch.toString());
        String cookie = cookie();
        witch.withObject("/hp").put("on", 1);
        witch.withObject("/stress").put("on", 1);
        var paid = saveDeathSheet(cookie, "witch", witch);
        assertEquals(200, paid.statusCode(), paid.body());
        witch = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "witch"));
        assertEquals("Night's Glamour", witch.path("effects").get(0).path("name").asText());
        witch.withObject("/hp").put("on", 2);
        ((ObjectNode) witch.path("effects").get(0)).put("hpMaintenance", 1);
        var recoveredStress = saveDeathSheet(cookie, "witch", witch);
        assertEquals(200, recoveredStress.statusCode(), recoveredStress.body());
        witch = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "witch"));
        assertEquals("Night's Glamour", witch.path("effects").get(0).path("name").asText(),
                "A maintenance receipt preserves Glamour even when Stress recovery offsets the payment");
        witch.withObject("/hp").put("on", 3);
        var unpaid = saveDeathSheet(cookie, "witch", witch);
        assertEquals(200, unpaid.statusCode(), unpaid.body());
        assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "witch")).path("effects").isEmpty());
    }

    @Test
    void witchHostGlamourAutomaticallyActivatesOnlyOnItsOwnSuccessfulRollIncludingCriticals() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("witch").name("Witch").ownerId(playerId()).build());
        ObjectNode witch = witchHostSheet();
        witch.withArray("features").add(MAPPER.readTree("""
                {"name":"Night’s Glamour","automation":{"rollTriggers":[{
                 "id":"glamour","automatic":true,"on":"feat:Night’s Glamour","when":"success","difficulty":13,
                 "steps":[{"op":"effect","effect":{"name":"Night's Glamour","kind":"buff","until":"manual"}}]}]}}
                """));
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            long nonCriticalSeed = 0, criticalSeed = 0;
            while (true) {
                var random = new java.util.Random(nonCriticalSeed);
                if (random.nextInt(12) != random.nextInt(12)) break;
                nonCriticalSeed++;
            }
            while (true) {
                var random = new java.util.Random(criticalSeed);
                if (random.nextInt(12) == random.nextInt(12)) break;
                criticalSeed++;
            }
            for (int scenario = 0; scenario < 4; scenario++) {
                store.saveSheet(campaign.getId(), "witch", witch.toString());
                diceSeed(scenario == 3 ? criticalSeed : nonCriticalSeed);
                ObjectNode message = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                        .put("actorId", "witch").put("expression", scenario == 1 || scenario == 3 ? "2d12-30" : "2d12+30")
                        .put("source", scenario == 0 ? "action,spellcast,feat:Other spell" : "action,spellcast,feat:Night’s Glamour");
                ws.sendText(message.toString(), true).join();
                boolean expected = scenario >= 2;
                if (expected) assertEquals(1, inbox.next("sheetFeature").path("effects").size());
                JsonNode roll = inbox.next("roll");
                JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "witch"));
                assertEquals(expected ? 1 : 0, saved.path("effects").size(), "scenario " + scenario);
                assertEquals(expected ? 1 : 0, roll.path("featureUses").size());
                assertEquals(0, saved.path("stress").path("on").asInt());
                assertEquals(0, saved.path("usage").size());
                ObjectNode manual = MAPPER.createObjectNode().put("actorId", "witch")
                        .put("key", "feat:Night’s Glamour").put("actionId", "glamour");
                manual.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
                assertEquals(400, featureHttp(cookie, manual).statusCode());
                if (expected) {
                    assertEquals("Night's Glamour", saved.path("effects").get(0).path("name").asText());
                    assertEquals(409, saveDeathSheet(cookie, "witch", witch.deepCopy()).statusCode(),
                            "A pre-roll debounced save cannot overwrite the automatic grant");
                    ObjectNode current = (ObjectNode) saved;
                    current.withObject("/hope").put("on", 5);
                    var followUp = saveDeathSheet(cookie, "witch", current);
                    assertEquals(200, followUp.statusCode(), followUp.body());
                    current = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "witch"));
                    assertEquals("Night's Glamour", current.path("effects").get(0).path("name").asText());
                    current.withArray("effects").removeAll();
                    assertEquals(200, saveDeathSheet(cookie, "witch", current).statusCode());
                    assertEquals(400, featureHttp(cookie, manual).statusCode(),
                            "An old successful roll cannot recreate the expired Glamour");
                    assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "witch")).path("effects").isEmpty());
                }
            }
            assertEquals(4, store.historyTail(campaign.getId(), 20).size(), "No extra automatic action chat report");
        } finally { ws.abort(); }
    }

    private ObjectNode warriorSheet(String subclass) throws Exception {
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.put("className", "Warrior").put("subclass", "Call of the " + subclass).put("level", 5);
        sheet.putObject("proficiency").put("on", 3).put("slots", 6);
        sheet.putArray("effects");
        var features = sheet.putArray("features");
        for (JsonNode entry : MAPPER.readTree(compendiumDir.resolve("classes.json").toFile()).path("entries"))
            if ("warrior".equals(entry.path("id").asText()) || entry.path("id").asText().startsWith("warrior-call-of-the-" + subclass.toLowerCase(java.util.Locale.ROOT))) {
                for (JsonNode feature : entry.path("features")) {
                    ObjectNode learned = feature.deepCopy();
                    learned.put("source", "class".equals(entry.path("kind").asText()) ? "Class feature - Warrior"
                            : "Subclass " + entry.path("stage").asText() + " - Call of the " + subclass);
                    features.add(learned);
                }
            }
        return sheet;
    }

    @Test
    void slayerRewardIsExclusiveRejectsReactionsAndConvertsUnspentDiceOnNewSessionOnly() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Warrior").ownerId(playerId()).build());
        ObjectNode sheet = warriorSheet("Slayer");
        sheet.withObject("/resources").put("slayer-dice", 1);
        sheet.withObject("/hope").put("on", 6);
        store.saveSheet(campaign.getId(), "reward-actor", sheet.toString());
        String cookie = cookie();
        ObjectNode roll = rewardRoll(5500, 10, 3);
        roll.put("source", "action,attack");
        store.replaceHistoryEntry(campaign.getId(), 5500, 1234, roll);
        ObjectNode request = MAPPER.createObjectNode().put("actorId", "reward-actor").put("reward", "slayer");
        request.putObject("roll").put("id", 5500).put("ts", 1234);
        var response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/roll-reward"))
                .header("Cookie", cookie).POST(HttpRequest.BodyPublishers.ofString(request.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        assertEquals(2, saved.path("resources").path("slayer-dice").asInt());
        assertEquals(6, saved.path("hope").path("on").asInt());
        assertEquals(400, rewardHttp(cookie, "reward-actor", roll).statusCode());
        for (int i = 0; i < 3; i++) {
            roll = rewardRoll(5501 + i, i == 0 ? 2 : 10, i == 1 ? 10 : 3);
            roll.put("source", i == 2 ? "reaction,action" : "action");
            store.replaceHistoryEntry(campaign.getId(), 5501 + i, 1234, roll);
            request.withObject("/roll").put("id", 5501 + i);
            response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/roll-reward"))
                    .header("Cookie", cookie).POST(HttpRequest.BodyPublishers.ofString(request.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(400, response.statusCode(), response.body());
        }
        sheet = (ObjectNode) saved;
        sheet.withObject("/hope").put("on", 3);
        store.saveSheet(campaign.getId(), "reward-actor", sheet.toString());
        assertNull(server.endScene());
        assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("resources").path("slayer-dice").asInt());
        assertNull(server.newSession());
        saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        assertEquals(0, saved.path("resources").path("slayer-dice").asInt());
        assertEquals(5, saved.path("hope").path("on").asInt());
        assertNull(server.newSession());
        assertEquals(5, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("hope").path("on").asInt());
    }

    @Test
    void weaponSpecialistRerollsOnlySlayerOnesOncePerLongRestOnAttackAndDamage() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("warrior").name("Warrior").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "warrior", warriorSheet("Slayer").toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            assertTrue(inbox.next("hello").path("warriorAutomation").asBoolean());
            for (String source : List.of("attack,action", "damage")) {
                ObjectNode message = MAPPER.createObjectNode().put("type", "roll").put("actorId", "warrior")
                        .put("source", source).put("expression", "2d12+2d6");
                if (source.contains("attack")) message.put("kind", "duality");
                var parts = message.putArray("contributions");
                parts.addObject().put("label", "Hope").put("expression", "1d12");
                parts.addObject().put("label", "Fear").put("expression", "1d12");
                parts.addObject().put("label", "Slayer").put("expression", "2d6").putArray("notes")
                        .addObject().put("label", "Dice resource").put("impact", "slayer-dice");
                long seed = 0;
                while (true) {
                    var random = new java.util.Random(seed);
                    random.nextInt(12); random.nextInt(12);
                    if (random.nextInt(6) == 0) break;
                    seed++;
                }
                diceSeed(seed);
                ws.sendText(message.toString(), true).join();
                JsonNode roll = inbox.next("roll");
                ObjectNode request = MAPPER.createObjectNode().put("actorId", "warrior")
                        .put("key", "feat:Weapon Specialist").put("actionId", "reroll");
                request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
                var response = featureHttp(cookie, request);
                assertEquals(200, response.statusCode(), response.body());
                JsonNode update = inbox.next("rollUpdate");
                assertEquals(roll.path("rolls").path(0), update.path("rolls").path(0));
                assertEquals(roll.path("rolls").path(1), update.path("rolls").path(1));
                assertEquals(400, featureHttp(cookie, request).statusCode());
                ObjectNode saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "warrior"));
                assertEquals(1, saved.path("usage").path("feat:Weapon Specialist").path("used").asInt());
                assertEquals("longRest", saved.path("usage").path("feat:Weapon Specialist").path("per").asText());
                saved.putObject("usage");
                store.saveSheet(campaign.getId(), "warrior", saved.toString());
            }
        } finally { ws.abort(); }
    }

    @Test
    void martialPreparationAccessIsPersistedForOfflineCampaignActorsOnSheetRead() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("warrior").name("Warrior").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("offline").name("Offline").ownerId("offline-owner").build());
        store.saveSheet(campaign.getId(), "warrior", warriorSheet("Slayer").toString());
        ObjectNode ally = communitySheet("Seaborne");
        ally.putArray("effects");
        store.saveSheet(campaign.getId(), "offline", ally.toString());
        String cookie = cookie();
        var response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/warrior"))
                .header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "offline"));
        assertEquals("train", saved.path("effects").path(0).path("actions").path(0).path("id").asText());
        assertTrue(saved.path("effects").path(0).path("partyDowntimeGrant").asBoolean());
        assertFalse(saved.path("resources").has("slayer-dice"));
        String previous = store.loadSheet(campaign.getId(), "offline");
        response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/warrior"))
                .header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(previous, store.loadSheet(campaign.getId(), "offline"));
    }

    @Test
    void staleLegacyPartyDowntimeActionIsRejectedWhileSourceIsDisabled() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("warrior").name("Warrior").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "warrior", warriorSheet("Slayer").toString());
        store.saveSheet(campaign.getId(), "ally", communitySheet("Seaborne").toString());
        String cookie = cookie();
        URI allySheet = URI.create("http://localhost:" + port + "/api/sheet/ally");
        assertEquals(200, http.send(HttpRequest.newBuilder(allySheet).header("Cookie", cookie).GET().build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        ObjectNode saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "ally"));
        ((ObjectNode) saved.path("effects").get(0)).remove("sourceActorId");
        store.saveSheet(campaign.getId(), "ally", saved.toString());
        campaign.actor("warrior").setDisabled(true);
        ObjectNode action = MAPPER.createObjectNode().put("actorId", "ally")
                .put("key", "effect:party-martial-preparation").put("actionId", "train");
        var rejected = featureHttp(cookie, action);
        assertEquals(400, rejected.statusCode(), rejected.body());
        assertEquals(200, http.send(HttpRequest.newBuilder(allySheet).header("Cookie", cookie).GET().build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals("warrior", MAPPER.readTree(store.loadSheet(campaign.getId(), "ally"))
                .path("effects").get(0).path("sourceActorId").asText());
        campaign.actor("warrior").setDisabled(false);
        assertEquals(200, http.send(HttpRequest.newBuilder(allySheet).header("Cookie", cookie).GET().build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals("warrior", MAPPER.readTree(store.loadSheet(campaign.getId(), "ally"))
                .path("effects").get(0).path("sourceActorId").asText());
    }

    @Test
    void courageRejectsReactionsAndClaimsEachFailedFearRollOnce() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("warrior").name("Warrior").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "warrior", warriorSheet("Brave").toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            for (String source : List.of("reaction,action", "action")) {
                diceSeed(0);
                ObjectNode message = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                        .put("expression", "2d12").put("actorId", "warrior").put("source", source);
                ws.sendText(message.toString(), true).join();
                JsonNode roll = inbox.next("roll");
                assertTrue(roll.path("rolls").path(0).asInt() < roll.path("rolls").path(1).asInt());
                ObjectNode request = MAPPER.createObjectNode().put("actorId", "warrior")
                        .put("key", "feat:Courage").put("actionId", "gain");
                request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
                var response = featureHttp(cookie, request);
                assertEquals(source.contains("reaction") ? 400 : 200, response.statusCode(), response.body());
                assertEquals(source.contains("reaction") ? 5 : 6,
                        MAPPER.readTree(store.loadSheet(campaign.getId(), "warrior")).path("hope").path("on").asInt());
                if (!source.contains("reaction")) assertEquals(400, featureHttp(cookie, request).statusCode());
            }
        } finally { ws.abort(); }
    }

    private ObjectNode bardSheet(String subclass) throws Exception {
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.put("className", "Bard").put("subclass", subclass).put("level", 5);
        sheet.putArray("effects");
        var features = sheet.putArray("features");
        for (JsonNode entry : MAPPER.readTree(compendiumDir.resolve("classes.json").toFile()).path("entries")) {
            if ("bard".equals(entry.path("id").asText()) || entry.path("id").asText().startsWith("bard-" + subclass.toLowerCase(java.util.Locale.ROOT))) {
                for (JsonNode feature : entry.path("features")) {
                    ObjectNode learned = feature.deepCopy();
                    learned.put("source", "class".equals(entry.path("kind").asText()) ? "Class feature - Bard"
                            : "Subclass " + entry.path("stage").asText() + " - " + subclass);
                    features.add(learned);
                }
            }
        }
        return sheet;
    }

    private ObjectNode guardianSheet(int level) throws Exception {
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.put("className", "Guardian").put("subclass", "Vengeance").put("level", level);
        sheet.putArray("effects");
        var features = sheet.putArray("features");
        for (JsonNode entry : MAPPER.readTree(compendiumDir.resolve("classes.json").toFile()).path("entries")) {
            if ("guardian".equals(entry.path("id").asText()) || entry.path("id").asText().startsWith("guardian-vengeance-")) {
                for (JsonNode feature : entry.path("features")) {
                    ObjectNode learned = feature.deepCopy();
                    learned.put("source", "class".equals(entry.path("kind").asText()) ? "Class feature - Guardian"
                            : "Subclass " + entry.path("stage").asText() + " - Vengeance");
                    features.add(learned);
                }
            }
        }
        return sheet;
    }

    private void guardianBuff(ObjectNode sheet, String featureName) {
        for (JsonNode feature : sheet.path("features")) {
            if (!featureName.equals(feature.path("name").asText())) continue;
            ObjectNode effect = feature.path("automation").path("actions").path(0).path("steps").path(0).path("effect").deepCopy();
            effect.put("id", "guardian-buff");
            sheet.withArray("effects").add(effect);
        }
    }

    private ObjectNode seraphSheet(String subclass) throws Exception {
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.put("className", "Seraph").put("subclass", subclass).put("level", 8);
        sheet.putArray("effects");
        var features = sheet.putArray("features");
        String prefix = "seraph-" + subclass.toLowerCase(java.util.Locale.ROOT).replace(' ', '-') + "-";
        for (JsonNode entry : MAPPER.readTree(compendiumDir.resolve("classes.json").toFile()).path("entries")) {
            if (!"seraph".equals(entry.path("id").asText()) && !entry.path("id").asText().startsWith(prefix)) continue;
            for (JsonNode feature : entry.path("features")) {
                ObjectNode learned = feature.deepCopy();
                learned.put("source", "class".equals(entry.path("kind").asText()) ? "Class feature - Seraph"
                        : "Subclass " + entry.path("stage").asText() + " - " + subclass);
                features.add(learned);
            }
        }
        return sheet;
    }

    private ObjectNode warlockSheet(int level) throws Exception {
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.put("className", "Warlock").put("subclass", "Pact Of The Wrathful").put("level", level);
        sheet.putArray("effects");
        sheet.withObject("/resources").put("favor", 12);
        var features = sheet.putArray("features");
        for (JsonNode entry : MAPPER.readTree(compendiumDir.resolve("classes.json").toFile()).path("entries")) {
            if (!"warlock".equals(entry.path("id").asText()) && !entry.path("id").asText().startsWith("warlock-pact-")) continue;
            for (JsonNode feature : entry.path("features")) {
                ObjectNode learned = feature.deepCopy();
                learned.put("source", "class".equals(entry.path("kind").asText()) ? "Class feature - Warlock"
                        : "Subclass " + entry.path("stage").asText() + " - " + entry.path("name").asText());
                features.add(learned);
            }
        }
        sheet.putArray("activeWeapons").addObject().put("name", "Blade").put("slot", "Primary").put("range", "Melee");
        sheet.withArray("activeWeapons").addObject().put("name", "Dagger").put("slot", "Secondary").put("range", "Melee");
        return sheet;
    }

    @Test
    void warlockPatronActionsValidateSpendRollHealAndShareRestLimits() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("warlock").name("Warlock").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "warlock", warlockSheet(3).toString());
        String cookie = cookie();
        ObjectNode request = MAPPER.createObjectNode().put("actorId", "warlock").put("key", "feat:Deathless Embrace").put("actionId", "use");
        for (double invalid : new double[]{0, -1, 1.5, 13}) {
            request.put("amount", invalid);
            assertEquals(400, featureHttp(cookie, request).statusCode());
        }
        assertEquals(12, MAPPER.readTree(store.loadSheet(campaign.getId(), "warlock")).path("resources").path("favor").asInt());
        request.put("amount", 3);
        diceSeed(1);
        var healRandom = new java.util.Random(1);
        List<Integer> faces = java.util.stream.IntStream.range(0, 3).map(i -> healRandom.nextInt(6) + 1).boxed().toList();
        assertTrue(faces.stream().anyMatch(n -> n >= 4) && faces.stream().anyMatch(n -> n < 4));
        var response = featureHttp(cookie, request);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "warlock"));
        assertEquals(9, saved.path("resources").path("favor").asInt());
        assertEquals(4 - faces.stream().filter(n -> n >= 4).count(), saved.path("hp").path("on").asInt());
        assertEquals(1, saved.path("usage").path("feat:Deathless Embrace").path("used").asInt());
        String report = store.historyTail(campaign.getId(), 1).getLast().path("text").asText();
        assertTrue(report.contains("3d6: " + faces), report);
        assertTrue(report.contains("cleared " + faces.stream().filter(n -> n >= 4).count() + " HP"), report);
        assertEquals(400, featureHttp(cookie, request).statusCode());

        request.put("key", "feat:Deadly Vengeance").put("amount", 2);
        diceSeed(1);
        response = featureHttp(cookie, request);
        assertEquals(200, response.statusCode(), response.body());
        saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "warlock"));
        assertEquals(8, saved.path("resources").path("favor").asInt());
        report = store.historyTail(campaign.getId(), 1).getLast().path("text").asText();
        assertTrue(report.contains("2d6: " + faces.subList(0, 2)), report);
        assertTrue(report.contains("For 2 HP marked from the attack, the attacker marks"), report);
        assertEquals(4 - faces.stream().filter(n -> n >= 4).count(), saved.path("hp").path("on").asInt());
        request.put("amount", 7);
        assertEquals(400, featureHttp(cookie, request).statusCode());

        ObjectNode upgraded = (ObjectNode) saved;
        upgraded.put("level", 5);
        store.saveSheet(campaign.getId(), "warlock", upgraded.toString());
        request.put("key", "feat:Otherworldly Ire").put("amount", 3);
        diceSeed(123);
        var random = new java.util.Random(123);
        List<Integer> ireFaces = new ArrayList<>();
        for (int i = 0; i < 3; i++) ireFaces.add(random.nextInt(8) + 1);
        response = featureHttp(cookie, request);
        assertEquals(200, response.statusCode(), response.body());
        saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "warlock"));
        assertEquals(5, saved.path("resources").path("favor").asInt());
        report = store.historyTail(campaign.getId(), 1).getLast().path("text").asText();
        assertTrue(report.contains("3d8: " + ireFaces), report);
        assertTrue(report.contains("Highest result: " + ireFaces.stream().mapToInt(Integer::intValue).max().orElseThrow()), report);
        assertTrue(report.contains("each target marks 1 HP"), report);
        assertEquals(400, featureHttp(cookie, request).statusCode());
        assertEquals(5, MAPPER.readTree(store.loadSheet(campaign.getId(), "warlock")).path("resources").path("favor").asInt());
        request.put("key", "feat:Diminish My Foes").put("amount", 2);
        response = featureHttp(cookie, request);
        assertEquals(200, response.statusCode(), response.body());
        assertTrue(store.historyTail(campaign.getId(), 1).getLast().path("text").asText().contains("the target marks 2 Stress"));
    }

    /**
     * Task I2: v1's real host path ({@code resolveWarlockAction}) and the v2 batches pinned in {@code i2-warlock-batches.json} leave
     * the same Favor and marked HP for the same dice. Each scenario's dice are found as a seed of the host's dice source. Report
     * wording is not compared (v2 words its lines differently).
     */
    @Test
    void warlockV1HostAndV2BatchesLeaveTheSameFavorAndHp() throws Exception {
        JsonNode scenarios = MAPPER.readTree(Path.of("src/test/resources/daggerheart/automation-v2/i2-warlock-batches.json").toFile());
        String cookie = cookie();
        int n = 0;
        for (JsonNode scenario : scenarios) {
            String name = scenario.path("name").asText();
            JsonNode v1 = scenario.path("v1");
            int level = v1.path("level").asInt();
            int sides = level >= 5 ? 8 : 6;
            List<Integer> faces = new ArrayList<>();
            for (JsonNode face : v1.path("faces")) faces.add(face.asInt());
            long seed = 0;
            if (!faces.isEmpty()) {
                search:
                for (seed = 0; ; seed++) {
                    var random = new java.util.Random(seed);
                    for (int face : faces) if (random.nextInt(sides) + 1 != face) continue search;
                    break;
                }
                diceSeed(seed);
            }
            String id = "i2-" + n++;
            campaign.getActors().add(Campaign.Actor.builder().id(id).name("Warlock").ownerId(playerId()).build());
            ObjectNode sheet = warlockSheet(level);
            sheet.withObject("/hp").put("on", v1.path("hpOn").asInt()).put("slots", 6);
            sheet.put("permanentHp", v1.path("permanentHp").asInt());
            store.saveSheet(campaign.getId(), id, sheet.toString());
            var response = featureHttp(cookie, MAPPER.createObjectNode().put("actorId", id).put("key", v1.path("key").asText())
                    .put("actionId", "use").put("amount", v1.path("amount").asInt()));
            assertEquals(200, response.statusCode(), name + ": " + response.body());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), id));
            // v1's real result, the restatement the browser test computed, and the v2 batch on the host all agree.
            assertEquals(scenario.path("expected").path("resources").path("favor").asInt(), saved.path("resources").path("favor").asInt(), name + ": v1 Favor");
            assertEquals(scenario.path("expected").path("hpOn").asInt(), saved.path("hp").path("on").asInt(), name + ": v1 marked HP");
        }
    }

    /**
     * Task I7: v1's real host path ({@code resolveWarlockAction}) on the Menacing Reach cases of {@code i7-parity.json}, whose browser
     * test runs the converted v2 action on the same weapons: the same effect text, or v1's refusal for the v2 row blocker.
     */
    @Test
    void menacingReachV1HostMatchesTheI7Fixture() throws Exception {
        JsonNode cases = MAPPER.readTree(Path.of("src/test/resources/daggerheart/automation-v2/i7-parity.json").toFile()).path("menacingReach");
        String cookie = cookie();
        int n = 0;
        for (JsonNode item : cases) {
            String name = item.path("name").asText();
            String id = "i7-" + n++;
            campaign.getActors().add(Campaign.Actor.builder().id(id).name("Warlock").ownerId(playerId()).build());
            ObjectNode sheet = warlockSheet(5);
            sheet.set("activeWeapons", item.path("weapons").deepCopy());
            if (item.path("active").asBoolean())
                sheet.withArray("effects").addObject().put("id", "mr").put("name", "Menacing Reach").put("kind", "buff").put("until", "manual");
            store.saveSheet(campaign.getId(), id, sheet.toString());
            var response = featureHttp(cookie, MAPPER.createObjectNode().put("actorId", id).put("key", "feat:Menacing Reach").put("actionId", "use"));
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), id));
            if (item.has("text")) {
                assertEquals(200, response.statusCode(), name + ": " + response.body());
                assertEquals(item.path("text").asText(), saved.path("effects").path(0).path("text").asText(), name);
                assertEquals(11, saved.path("resources").path("favor").asInt(), name);
            } else {
                assertEquals(400, response.statusCode(), name);
                assertTrue(response.body().contains(item.path("v1HostError").asText()), name + ": " + response.body());
                assertEquals(12, saved.path("resources").path("favor").asInt(), name + ": nothing is paid");
            }
        }
    }

    @Test
    void warlockReachDiminishAndRepeatableRerollsValidateChatContextAndPersist() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("warlock").name("Warlock").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "warlock", warlockSheet(5).toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            assertTrue(inbox.next("hello").path("warlockAutomation").asBoolean());
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "warlock").put("key", "feat:Menacing Reach").put("actionId", "use");
            var response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "warlock"));
            assertEquals(11, saved.path("resources").path("favor").asInt());
            assertTrue(saved.path("effects").path(0).path("text").asText().contains("Blade reach: Very Close"));
            assertEquals(400, featureHttp(cookie, request).statusCode());
            ObjectNode message = MAPPER.createObjectNode().put("type", "roll").put("actorId", "warlock")
                    .put("source", "attack,action").put("weapon", "Dagger").put("kind", "duality").put("expression", "2d12");
            ws.sendText(message.toString(), true).join();
            JsonNode roll = inbox.next("roll");
            request.put("actionId", "end");
            request.putObject("roll").set("id", roll.path("id"));
            request.withObject("/roll").set("ts", roll.path("ts"));
            assertEquals(400, featureHttp(cookie, request).statusCode());
            message.put("weapon", "Blade");
            ws.sendText(message.toString(), true).join();
            roll = inbox.next("roll");
            request.putObject("roll").set("id", roll.path("id"));
            request.withObject("/roll").set("ts", roll.path("ts"));
            response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            inbox.next("rollUpdate");
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "warlock")).path("effects").size());

            message.remove("kind");
            message.put("source", "damage").put("expression", "2d8+3");
            ws.sendText(message.toString(), true).join();
            roll = inbox.next("roll");
            request.put("key", "feat:Fearsome Attack").put("actionId", "reroll");
            request.putObject("roll").set("id", roll.path("id"));
            request.withObject("/roll").set("ts", roll.path("ts"));
            request.putArray("dice").add(0);
            request.set("expectedDice", roll.path("rolls"));
            for (int i = 0; i < 2; i++) {
                response = featureHttp(cookie, request);
                assertEquals(200, response.statusCode(), response.body());
                JsonNode updated = inbox.next("rollUpdate");
                assertEquals(roll.path("rolls").path(1), updated.path("rolls").path(1));
                assertEquals(updated.path("rolls").path(0).asInt() + updated.path("rolls").path(1).asInt() + 3, updated.path("total").asInt());
                assertEquals(10 - i, MAPPER.readTree(store.loadSheet(campaign.getId(), "warlock")).path("resources").path("favor").asInt());
                request.set("expectedDice", updated.path("rolls"));
            }
            request.putArray("expectedDice").add(-1);
            assertEquals(400, featureHttp(cookie, request).statusCode());
            request.remove(List.of("dice", "expectedDice"));
            request.put("key", "feat:Diminish My Foes").put("actionId", "use").put("amount", 2);
            assertEquals(400, featureHttp(cookie, request).statusCode());
            message.put("kind", "duality").put("source", "action").put("expression", "2d12");
            diceSeed(0);
            ws.sendText(message.toString(), true).join();
            roll = inbox.next("roll");
            request.putObject("roll").set("id", roll.path("id"));
            request.withObject("/roll").set("ts", roll.path("ts"));
            assertTrue(roll.path("rolls").path(0).asInt() < roll.path("rolls").path(1).asInt());
            assertEquals(400, featureHttp(cookie, request).statusCode());
            diceSeed(1);
            ws.sendText(message.toString(), true).join();
            roll = inbox.next("roll");
            assertTrue(roll.path("rolls").path(0).asInt() > roll.path("rolls").path(1).asInt());
            request.putObject("roll").set("id", roll.path("id"));
            request.withObject("/roll").set("ts", roll.path("ts"));
            response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(400, featureHttp(cookie, request).statusCode());
            assertEquals(7, MAPPER.readTree(store.loadSheet(campaign.getId(), "warlock")).path("resources").path("favor").asInt());
        } finally { ws.abort(); }
    }

    @Test
    void warlockFavorRewardIsExclusivePersistsAtFullHopeAndRejectsOtherOutcomes() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Warlock").ownerId(playerId()).build());
        ObjectNode sheet = warlockSheet(3);
        sheet.withObject("/hope").put("on", 6);
        store.saveSheet(campaign.getId(), "reward-actor", sheet.toString());
        String cookie = cookie();
        ObjectNode roll = rewardRoll(5500, 10, 3);
        roll.put("source", "action,attack");
        store.replaceHistoryEntry(campaign.getId(), 5500, 1234, roll);
        ObjectNode request = MAPPER.createObjectNode().put("actorId", "reward-actor").put("reward", "favor");
        request.putObject("roll").put("id", 5500).put("ts", 1234);
        var response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/roll-reward"))
                .header("Cookie", cookie).POST(HttpRequest.BodyPublishers.ofString(request.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        assertEquals(13, saved.path("resources").path("favor").asInt());
        assertEquals(6, saved.path("hope").path("on").asInt());
        assertEquals(400, rewardHttp(cookie, "reward-actor", roll).statusCode());
        assertTrue(store.historyTail(campaign.getId(), 1).getLast().path("text").asText().contains("Instead of gaining Hope"));
        for (int i = 0; i < 4; i++) {
            roll = rewardRoll(5501 + i, i == 0 ? 2 : 10, i == 1 ? 10 : 3);
            roll.put("source", i == 2 ? "reaction" : "action");
            if (i == 3) roll.put("difficulty", 99);
            store.replaceHistoryEntry(campaign.getId(), 5501 + i, 1234, roll);
            request.withObject("/roll").put("id", 5501 + i);
            response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/roll-reward"))
                    .header("Cookie", cookie).POST(HttpRequest.BodyPublishers.ofString(request.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(400, response.statusCode(), response.body());
            assertEquals(13, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("resources").path("favor").asInt());
        }
    }

    private ObjectNode sorcererSheet() throws Exception {
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.put("className", "Sorcerer").put("subclass", "Primal Origin");
        sheet.putArray("effects");
        var features = sheet.putArray("features");
        for (JsonNode entry : MAPPER.readTree(compendiumDir.resolve("classes.json").toFile()).path("entries")) {
            if (!"sorcerer".equals(entry.path("id").asText()) && !entry.path("id").asText().startsWith("sorcerer-primal-origin-")) continue;
            for (JsonNode feature : entry.path("features")) {
                ObjectNode learned = feature.deepCopy();
                learned.put("source", "class".equals(entry.path("kind").asText()) ? "Class feature - Sorcerer"
                        : "Subclass " + entry.path("stage").asText() + " - Primal Origin");
                features.add(learned);
            }
        }
        sheet.putArray("activeWeapons").addObject().put("name", "Wand").put("damageType", "magic");
        return sheet;
    }

    @Test
    void sorcererDamageSelectionEditsTheOriginalRollAtomicallyAndRejectsStaleDuplicateAndPhysicalChoices() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("sorcerer").name("Sorcerer").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "sorcerer", sorcererSheet().toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            assertTrue(inbox.next("hello").path("sorcererAutomation").asBoolean());
            ObjectNode msg = MAPPER.createObjectNode().put("type", "roll").put("actorId", "sorcerer")
                    .put("source", "damage").put("weapon", "Wand").put("expression", "(2d8+1d4+3)*2").put("toId", "dm");
            var contributions = msg.putArray("contributions");
            contributions.addObject().put("label", "Weapon").put("expression", "(2d8)*2");
            contributions.addObject().put("label", "Bonus die").put("expression", "(1d4)*2");
            contributions.addObject().put("label", "Flat bonus").put("expression", "(3)*2");
            ws.sendText(msg.toString(), true).join();
            JsonNode roll = inbox.next("roll");
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "sorcerer").put("key", "feat:Volatile Magic").put("actionId", "reroll");
            request.putObject("roll").set("id", roll.path("id"));
            request.withObject("/roll").set("ts", roll.path("ts"));
            request.set("expectedDice", roll.path("rolls"));
            request.putArray("dice").add(0).add(0);
            assertEquals(400, featureHttp(cookie, request).statusCode());
            assertEquals(5, MAPPER.readTree(store.loadSheet(campaign.getId(), "sorcerer")).path("hope").path("on").asInt());
            request.putArray("dice").add(0).add(2);
            var response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            JsonNode update = inbox.next("rollUpdate");
            assertEquals(roll.path("id"), update.path("id"));
            assertEquals(roll.path("rolls").path(1), update.path("rolls").path(1));
            int total = (update.path("rolls").path(0).asInt() + update.path("rolls").path(1).asInt()
                    + update.path("rolls").path(2).asInt() + 3) * 2;
            assertEquals(total, update.path("total").asInt());
            assertEquals(total, java.util.stream.StreamSupport.stream(update.path("breakdown").spliterator(), false)
                    .mapToInt(detail -> detail.path("total").asInt()).sum());
            JsonNode rerollReport = inbox.next("chat");
            String rerollText = rerollReport.path("text").asText();
            assertEquals("dm", rerollReport.path("toId").asText());
            assertEquals("Volatile Magic", rerollReport.path("rollSource").path("name").asText());
            for (int i : List.of(0, 2)) assertTrue(rerollText.contains("Rerolled damage die " + (i + 1) + ": "
                    + roll.path("rolls").path(i).asInt() + " -> " + update.path("rolls").path(i).asInt() + "."));
            assertTrue(rerollText.contains("Damage total: " + roll.path("total").asInt() + " -> " + total + "."));
            assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "sorcerer")).path("hope").path("on").asInt());
            assertEquals(400, featureHttp(cookie, request).statusCode());
            request.put("key", "feat:Manipulate Magic").put("actionId", "damage");
            request.putArray("dice").add(1);
            request.putArray("expectedDice").add(-1);
            assertEquals(400, featureHttp(cookie, request).statusCode());
            request.set("expectedDice", update.path("rolls"));
            response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            JsonNode doubled = inbox.next("rollUpdate");
            assertEquals(update.path("rolls").path(1).asInt() * 2, doubled.path("rolls").path(1).asInt());
            assertEquals(total + update.path("rolls").path(1).asInt() * 2, doubled.path("total").asInt());
            JsonNode doubleReport = inbox.next("chat");
            assertEquals("dm", doubleReport.path("toId").asText());
            assertEquals("Manipulate Magic", doubleReport.path("rollSource").path("name").asText());
            assertTrue(doubleReport.path("text").asText().contains("Doubled damage die 2: "
                    + update.path("rolls").path(1).asInt() + " -> " + doubled.path("rolls").path(1).asInt() + "."));
            assertTrue(doubleReport.path("text").asText().contains("Damage total: " + total + " -> " + doubled.path("total").asInt() + "."));
            assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), "sorcerer")).path("stress").path("on").asInt());
            JsonNode persisted = store.historyTail(campaign.getId(), 20).stream()
                    .filter(entry -> entry.path("id").equals(roll.path("id"))).findFirst().orElseThrow();
            assertEquals(doubled.path("rolls"), persisted.path("rolls"));
            assertEquals(doubled.path("total"), persisted.path("total"));
            assertTrue(store.historyTail(campaign.getId(), 20).contains(rerollReport));
            assertTrue(store.historyTail(campaign.getId(), 20).contains(doubleReport));
            msg.put("weapon", "Sword");
            ws.sendText(msg.toString(), true).join();
            JsonNode physical = inbox.next("roll");
            request.withObject("/roll").set("id", physical.path("id"));
            request.withObject("/roll").set("ts", physical.path("ts"));
            request.set("expectedDice", physical.path("rolls"));
            assertEquals(400, featureHttp(cookie, request).statusCode());
        } finally { ws.abort(); }
    }

    @Test
    void manipulateMagicSelectsOneActionBenefitAndPaysStressOnceWithoutChangingDualityDice() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("sorcerer").name("Sorcerer").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "sorcerer", sorcererSheet().toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            for (String choice : List.of("bonus", "reach", "target")) {
                ws.sendText("""
                        {"type":"roll","actorId":"sorcerer","source":"spellcast,action","kind":"duality","expression":"2d12+3"}
                        """, true).join();
                JsonNode roll = inbox.next("roll");
                ObjectNode request = MAPPER.createObjectNode().put("actorId", "sorcerer").put("key", "feat:Manipulate Magic")
                        .put("actionId", "action");
                request.putObject("roll").set("id", roll.path("id"));
                request.withObject("/roll").set("ts", roll.path("ts"));
                assertEquals(400, featureHttp(cookie, request).statusCode());
                request.put("choiceId", choice);
                var response = featureHttp(cookie, request);
                assertEquals(200, response.statusCode(), response.body());
                JsonNode updated = inbox.next("rollUpdate");
                assertEquals(roll.path("rolls"), updated.path("rolls"));
                assertEquals(roll.path("total").asInt() + ("bonus".equals(choice) ? 2 : 0), updated.path("total").asInt());
                String report = inbox.next("chat").path("text").asText();
                if ("bonus".equals(choice)) {
                    assertTrue(report.contains("Added 2 to the original roll."));
                    assertFalse(report.contains("2 = 2"));
                }
                request.put("choiceId", "target".equals(choice) ? "bonus" : "target");
                assertEquals(400, featureHttp(cookie, request).statusCode());
            }
            assertEquals(6, MAPPER.readTree(store.loadSheet(campaign.getId(), "sorcerer")).path("stress").path("on").asInt());
        } finally { ws.abort(); }
    }

    @Test
    void enchantedAidSwapsAllySpellcastDiceIndependentlyOfHelpAndOnlyOncePerLongRest() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("sorcerer").name("Sorcerer").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "sorcerer", sorcererSheet().toString());
        store.saveSheet(campaign.getId(), "ally", communitySheet("Seaborne").toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            JsonNode roll;
            do {
                ws.sendText("""
                        {"type":"roll","actorId":"ally","source":"spellcast,action","kind":"duality","expression":"2d12"}
                        """, true).join();
                roll = inbox.next("roll");
            } while (roll.path("rolls").path(0).equals(roll.path("rolls").path(1)));
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "sorcerer").put("key", "feat:Enchanted Aid").put("actionId", "swap");
            request.putObject("roll").set("id", roll.path("id"));
            request.withObject("/roll").set("ts", roll.path("ts"));
            var response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            JsonNode update = inbox.next("rollUpdate");
            assertEquals(roll.path("rolls").path(0), update.path("rolls").path(1));
            assertEquals(roll.path("rolls").path(1), update.path("rolls").path(0));
            assertEquals(roll.path("total"), update.path("total"));
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "sorcerer"));
            assertEquals(1, saved.path("usage").path("feat:Enchanted Aid").path("used").asInt());
            assertEquals(5, saved.path("hope").path("on").asInt());
            assertEquals(3, saved.path("stress").path("on").asInt());
            assertEquals(400, featureHttp(cookie, request).statusCode());
            do {
                ws.sendText("""
                        {"type":"roll","actorId":"ally","source":"spellcast,action","kind":"duality","expression":"2d12"}
                        """, true).join();
                roll = inbox.next("roll");
            } while (roll.path("rolls").path(0).equals(roll.path("rolls").path(1)));
            request.withObject("/roll").set("id", roll.path("id"));
            request.withObject("/roll").set("ts", roll.path("ts"));
            assertEquals(400, featureHttp(cookie, request).statusCode());
        } finally { ws.abort(); }
    }

    @Test
    void sacredResonanceDoublesMatchingBonusDiceAndKeepsBreakdownConsistent() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            assertTrue(inbox.next("hello").path("seraphAutomation").asBoolean());
            ObjectNode msg = MAPPER.createObjectNode().put("type", "roll").put("expression", "2d1+1d1+9").put("source", "damage");
            msg.putObject("damageRules").put("matchingDice", true);
            var contributions = msg.putArray("contributions");
            contributions.addObject().put("label", "Weapon").put("expression", "2d1");
            contributions.addObject().put("label", "Bonus dice").put("expression", "1d1");
            contributions.addObject().put("label", "Flat modifier").put("expression", "9");
            ws.sendText(msg.toString(), true).join();
            JsonNode result = inbox.next("roll");
            assertEquals(15, result.path("total").asInt());
            assertEquals(2, result.path("breakdown").path(0).path("total").asInt());
            assertEquals(1, result.path("breakdown").path(1).path("total").asInt());
            assertEquals(9, result.path("breakdown").path(2).path("total").asInt());
            assertEquals("Sacred Resonance", result.path("breakdown").path(3).path("label").asText());
            assertEquals(3, result.path("breakdown").path(3).path("total").asInt());
            assertEquals(1, result.path("rolls").path(0).asInt());
            assertFalse(result.path("breakdown").path(1).has("notes"));
            contributions.addObject().put("label", "Divine Wielder - Sacred Resonance").put("expression", "0");
            ws.sendText(msg.toString(), true).join();
            result = inbox.next("roll");
            assertEquals(4, result.path("breakdown").size());
            assertEquals("Divine Wielder - Sacred Resonance", result.path("breakdown").path(3).path("label").asText());
            assertEquals(3, result.path("breakdown").path(3).path("total").asInt());
            int sum = 0;
            for (JsonNode detail : result.path("breakdown")) sum += detail.path("total").asInt();
            assertEquals(result.path("total").asInt(), sum);
            msg.remove("damageRules");
            ws.sendText(msg.toString(), true).join();
            assertEquals(12, inbox.next("roll").path("total").asInt());
            msg.put("expression", "4d8");
            msg.putObject("damageRules").put("matchingDice", true);
            contributions.removeAll();
            contributions.addObject().put("label", "Weapon").put("expression", "4d8");
            contributions.addObject().put("label", "Divine Wielder - Sacred Resonance").put("expression", "0");
            diceSeed(25332);
            ws.sendText(msg.toString(), true).join();
            result = inbox.next("roll");
            assertEquals(MAPPER.readTree("[4,4,3,2]"), result.path("rolls"));
            assertEquals(13, result.path("breakdown").path(0).path("total").asInt());
            assertEquals(8, result.path("breakdown").path(1).path("total").asInt());
            assertEquals(21, result.path("total").asInt());
            assertEquals(result, store.historyTail(campaign.getId(), 1).getLast());

            msg.put("expression", "(4d8)*2");
            ((ObjectNode) contributions.get(0)).put("expression", "(4d8)*2");
            ((ObjectNode) contributions.get(1)).put("expression", "(0)*2");
            diceSeed(25332);
            ws.sendText(msg.toString(), true).join();
            result = inbox.next("roll");
            assertEquals(26, result.path("breakdown").path(0).path("total").asInt());
            assertEquals(16, result.path("breakdown").path(1).path("total").asInt());
            assertEquals(42, result.path("total").asInt());
        } finally { ws.abort(); }
    }

    @Test
    void prayerDiceSpendOnPlainAndAllyRollsOnceAndExpireWithSession() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("seraph").name("Seraph").ownerId(playerId()).build());
        ObjectNode sheet = seraphSheet("Divine Wielder");
        var effects = sheet.withArray("effects");
        for (int i = 0; i < 2; i++)
            effects.addObject().put("id", "pool-prayer-" + i).put("name", "Prayer Dice " + i + " (3)")
                    .put("dicePool", "prayer").put("kind", "buff").put("until", "session")
                    .putObject("counter").put("value", 3).put("max", 4);
        store.saveSheet(campaign.getId(), "seraph", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            ws.sendText("{\"type\":\"roll\",\"expression\":\"1d1\"}", true).join();
            JsonNode roll = inbox.next("roll");
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "seraph").put("key", "effect:pool-prayer-0").put("actionId", "spend");
            request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            var response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(4, inbox.next("rollUpdate").path("total").asInt());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "seraph")).path("effects").size());
            assertEquals(400, featureHttp(cookie, request).statusCode());
            campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId(playerId()).build());
            ws.sendText("{\"type\":\"roll\",\"expression\":\"1d1\",\"source\":\"damage\",\"actorId\":\"ally\"}", true).join();
            roll = inbox.next("roll");
            request.put("key", "effect:pool-prayer-1");
            request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(4, inbox.next("rollUpdate").path("total").asInt());
            sheet = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "seraph"));
            sheet.withArray("effects").addObject().put("id", "pool-prayer-session").put("name", "Prayer Dice")
                    .put("dicePool", "prayer").put("kind", "buff").put("until", "session");
            sheet.withObject("/usage").putObject("feat:Prayer Dice").put("used", 1).put("per", "session");
            store.saveSheet(campaign.getId(), "seraph", sheet.toString());
            assertNull(server.newSession());
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "seraph")).path("effects").size());
            assertFalse(MAPPER.readTree(store.loadSheet(campaign.getId(), "seraph")).path("usage").has("feat:Prayer Dice"));
        } finally { ws.abort(); }
    }

    @Test
    void etherealVisageRemovesFearInsteadOfHopeAndCannotClaimBothOrUseReactions() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Seraph").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "reward-actor", seraphSheet("Winged Sentinel").toString());
        campaign.setFear(3);
        store.save(campaign);
        String cookie = cookie();
        ObjectNode roll = rewardRoll(5500, 10, 3);
        roll.put("source", "trait:Presence,action");
        store.replaceHistoryEntry(campaign.getId(), 5500, 1234, roll);
        ObjectNode request = MAPPER.createObjectNode().put("actorId", "reward-actor").put("reward", "removeFear");
        request.putObject("roll").put("id", 5500).put("ts", 1234);
        var response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/roll-reward"))
                .header("Cookie", cookie).POST(HttpRequest.BodyPublishers.ofString(request.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(2, campaign.getFear());
        assertEquals(2, new CampaignStore(store.root()).load(campaign.getId()).getFear());
        assertEquals(5, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("hope").path("on").asInt());
        assertTrue(store.historyTail(campaign.getId(), 10).getLast().path("text").asText()
                .contains("Removed 1 GM Fear instead of gaining Hope (GM Fear: 2)."));
        assertEquals(400, rewardHttp(cookie, "reward-actor", roll).statusCode());
        for (String source : List.of("trait:Presence,reaction", "trait:Agility,action", "trait:Presence,action")) {
            roll = rewardRoll(5501, 10, 3);
            roll.put("source", source);
            if (source.endsWith("Presence,action")) roll.put("difficulty", 99);
            store.replaceHistoryEntry(campaign.getId(), 5501, 1234, roll);
            request.withObject("/roll").put("id", 5501);
            response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/roll-reward"))
                    .header("Cookie", cookie).POST(HttpRequest.BodyPublishers.ofString(request.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(400, response.statusCode(), response.body());
            assertEquals(2, campaign.getFear());
        }
    }

    /** Task I8: the live (v2) Ethereal Visage as a batch of its alternative reward rule on a roll in chat. */
    private ObjectNode visageBatch(String actorId, JsonNode roll, int fearBefore) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", actorId)
                .put("rule", "hope-reward-fear").put("label", "Remove 1 Fear instead");
        request.putObject("source").put("key", "visage").put("name", "Ethereal Visage");
        request.putObject("sources").putObject("visage").putNull("expected").put("kind", "feature").put("name", "Ethereal Visage");
        var operations = request.putArray("operations");
        operations.addObject().put("type", "rollReward").put("source", "visage").put("instead", true);
        operations.addObject().put("type", "changeFear").put("operation", "clear").put("requested", 1)
                .put("before", fearBefore).put("after", fearBefore - 1);
        ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
        reference.set("rolls", roll.path("rolls").deepCopy());
        reference.set("total", roll.path("total").deepCopy());
        return request;
    }

    /** Task I8: a Presence action roll of {@code actorId} that came out with Hope and is not critical, posted through the session. */
    private JsonNode presenceHopeRoll(WebSocket ws, Inbox inbox, String actorId) throws Exception {
        for (int i = 0; i < 60; i++) {
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12+2\",\"source\":\"trait:Presence,action\",\"actorId\":\""
                    + actorId + "\",\"contributions\":[{\"label\":\"Hope\",\"expression\":\"1d12\"},{\"label\":\"Fear\",\"expression\":\"1d12\"},"
                    + "{\"label\":\"Modifier\",\"expression\":\"2\"}]}", true).join();
            JsonNode candidate = inbox.next("roll");
            if (candidate.path("rolls").path(0).asInt() > candidate.path("rolls").path(1).asInt()) return candidate;
        }
        throw new AssertionError("No roll with Hope in 60 tries.");
    }

    /**
     * Task RD1 released the Warlock class entry as v2: its Favor reward is the I8 alternative claim (rule hope-reward-favor), which gains
     * Favor at full Hope and closes the roll's one claim in the same host transaction (v1's /api/roll-reward "favor" finds no v1 source).
     */
    @Test
    void v2WarlockFavorRewardIsExclusiveAndClosesTheClaimInOneTransaction() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Warlock").ownerId(playerId()).build());
        ObjectNode sheet = warlockSheet(3);
        for (JsonNode feature : sheet.path("features"))
            if ("Favor".equals(feature.path("name").asText())) {
                assertTrue(feature.path("automation").has("rules"), "the live Favor feature is v2");
                ((ObjectNode) feature).put("instanceId", "favor");
            }
        sheet.withObject("/hope").put("on", 6);
        store.saveSheet(campaign.getId(), "reward-actor", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            JsonNode roll = presenceHopeRoll(ws, inbox, "reward-actor");
            ObjectNode v1Request = MAPPER.createObjectNode().put("actorId", "reward-actor").put("reward", "favor");
            v1Request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            var v1 = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/roll-reward"))
                    .header("Cookie", cookie).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(v1Request.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(400, v1.statusCode(), v1.body());
            var response = automationBatchHttp(cookie, favorBatch("reward-actor", roll, 12));
            assertEquals(200, response.statusCode(), response.body());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
            assertEquals(13, saved.path("resources").path("favor").asInt());
            assertEquals(6, saved.path("hope").path("on").asInt());
            JsonNode update = inbox.next("rollUpdate");
            assertTrue(update.path("rewardClaimed").asBoolean(), update.toString());
            // The roll pays once: neither the Hope claim nor the Favor again.
            assertEquals(400, rewardHttp(cookie, "reward-actor", roll).statusCode());
            assertTrue(List.of(400, 409).contains(automationBatchHttp(cookie, favorBatch("reward-actor", roll, 13)).statusCode()));
            assertEquals(13, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("resources").path("favor").asInt());
            // The v1 test's other outcomes: the host refuses the alternative on a roll with Fear, a critical and a reaction (the claim's
            // own checks). A missed difficulty is the rule's condition, which the roll card checks (the host does not re-check rule
            // conditions, user decision): i8-parity.test.ts offers no Favor button there, as v1.
            for (int i = 0; i < 3; i++) {
                ObjectNode other = rewardRoll(5601 + i, i == 0 ? 2 : 10, i == 1 ? 10 : 3);
                other.put("source", i == 2 ? "reaction" : "action");
                store.replaceHistoryEntry(campaign.getId(), 5601 + i, 1234, other);
                var refused = automationBatchHttp(cookie, favorBatch("reward-actor", other, 13));
                assertEquals(400, refused.statusCode(), refused.body());
                assertEquals(13, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("resources").path("favor").asInt());
            }
        } finally { ws.abort(); }
    }

    private ObjectNode favorBatch(String actorId, JsonNode roll, int favorBefore) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", actorId)
                .put("rule", "hope-reward-favor").put("label", "Gain 1 Favor instead of Hope");
        request.putObject("source").put("key", "favor").put("name", "Favor");
        request.putObject("sources").putObject("favor").putNull("expected").put("kind", "feature").put("name", "Favor");
        var operations = request.putArray("operations");
        operations.addObject().put("type", "rollReward").put("source", "favor").put("instead", true);
        ObjectNode change = operations.addObject().put("type", "change");
        change.putObject("resource").putObject("resource").put("actor", actorId).put("pool", "favor");
        change.put("operation", "gain").put("requested", 1).put("amount", 1).put("before", favorBefore).put("after", favorBefore + 1);
        ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
        reference.set("rolls", roll.path("rolls").deepCopy());
        if (roll.has("total")) reference.set("total", roll.path("total").deepCopy());
        return request;
    }

    @Test
    void v2EtherealVisageRemovesFearInsteadOfHopeInTheClaimTransactionAndCannotClaimBoth() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Seraph").ownerId(playerId()).build());
        ObjectNode sheet = seraphSheet("Winged Sentinel");
        for (JsonNode feature : sheet.path("features"))
            if ("Ethereal Visage".equals(feature.path("name").asText())) ((ObjectNode) feature).put("instanceId", "visage");
        sheet.putObject("hope").put("on", 2).put("slots", 6);
        store.saveSheet(campaign.getId(), "reward-actor", sheet.toString());
        campaign.setFear(3);
        store.save(campaign);
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            // The live entry is v2: the v1 reward request finds no v1 source to pay it.
            JsonNode roll = presenceHopeRoll(ws, inbox, "reward-actor");
            ObjectNode v1Request = MAPPER.createObjectNode().put("actorId", "reward-actor").put("reward", "removeFear");
            v1Request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            var v1 = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/roll-reward"))
                    .header("Cookie", cookie).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(v1Request.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(400, v1.statusCode(), v1.body());
            assertEquals(3, campaign.getFear());

            // The alternative reward: Fear removed and the claim closed in one transaction, Hope untouched.
            var response = automationBatchHttp(cookie, visageBatch("reward-actor", roll, 3));
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(2, campaign.getFear());
            assertEquals(2, new CampaignStore(store.root()).load(campaign.getId()).getFear());
            assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("hope").path("on").asInt());
            JsonNode update = inbox.next("rollUpdate");
            assertTrue(update.path("rewardClaimed").asBoolean(), update.toString());
            assertTrue(update.path("featureUses").toString().contains("hope-reward-fear"), update.toString());
            JsonNode saved = store.historyTail(campaign.getId(), 50).stream().filter(entry -> entry.path("id").asLong() == roll.path("id").asLong())
                    .findFirst().orElseThrow();
            assertTrue(saved.path("rewardClaimed").asBoolean());
            // The roll pays once: neither the Hope claim nor the alternative again.
            assertEquals(400, rewardHttp(cookie, "reward-actor", roll).statusCode());
            assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("hope").path("on").asInt());
            assertTrue(List.of(400, 409).contains(automationBatchHttp(cookie, visageBatch("reward-actor", roll, 2)).statusCode()));
            assertEquals(2, campaign.getFear());

            // The standard claim first: the alternative is refused and changes neither the Fear nor the sheet.
            JsonNode second = presenceHopeRoll(ws, inbox, "reward-actor");
            assertEquals(200, rewardHttp(cookie, "reward-actor", second).statusCode());
            assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("hope").path("on").asInt());
            var refused = automationBatchHttp(cookie, visageBatch("reward-actor", second, 2));
            assertEquals(400, refused.statusCode(), refused.body());
            assertTrue(refused.body().contains("already claimed"), refused.body());
            assertEquals(2, campaign.getFear());
            assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("hope").path("on").asInt());
        } finally { ws.abort(); }
    }

    @Test
    void devoutSparingTouchHasTwoSharedUsesAndReportsSelfRecipient() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("seraph").name("Seraph").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "seraph", seraphSheet("Divine Wielder").toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "seraph").put("key", "feat:Sparing Touch")
                    .put("actionId", "hp").put("targetActorId", "seraph");
            var response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            assertTrue(store.historyTail(campaign.getId(), 10).getLast().path("text").asText().contains("Seraph: Cleared 2 HP"));
            request.put("actionId", "stress");
            response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            assertTrue(store.historyTail(campaign.getId(), 10).getLast().path("text").asText().contains("Seraph: Cleared 2 Stress"));
            assertEquals(400, featureHttp(cookie, request).statusCode());
            campaign.getActors().add(Campaign.Actor.builder().id("healed").name("Healed Ally").ownerId(playerId()).build());
            store.saveSheet(campaign.getId(), "seraph", seraphSheet("Divine Wielder").toString());
            store.saveSheet(campaign.getId(), "healed", seraphSheet("Divine Wielder").toString());
            request.put("targetActorId", "healed");
            response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            assertTrue(store.historyTail(campaign.getId(), 10).getLast().path("text").asText().contains("Healed Ally: Cleared 2 Stress"));
        } finally { ws.abort(); }
    }

    @Test
    void contactsDieBonusConsumesOneEffectUpdatesTheRollAndAwardsAdjustedCriticals() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("rogue").name("Rogue").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.putArray("effects");
        var features = sheet.putArray("features");
        JsonNode classes = MAPPER.readTree(compendiumDir.resolve("classes.json").toFile());
        for (JsonNode entry : classes.path("entries")) {
            if (!"rogue-syndicate-specialization".equals(entry.path("id").asText())) continue;
            for (JsonNode feature : entry.path("features")) features.add(feature);
        }
        JsonNode contact = features.get(0);
        ObjectNode effect = contact.path("automation").path("actions").path(0).path("steps").path(0).path("effect").deepCopy();
        effect.put("id", "contact");
        sheet.withArray("effects").add(effect);
        store.saveSheet(campaign.getId(), "rogue", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            assertTrue(inbox.next("hello").path("dualityDieBonus").asBoolean());
            diceSeed(42);
            JsonNode roll = null;
            for (int i = 0; i < 200; i++) {
                ws.sendText("""
                        {"type":"roll","kind":"duality","expression":"2d12","source":"action,trait:Presence","actorId":"rogue"}
                        """, true).join();
                JsonNode candidate = inbox.next("roll");
                if (Math.abs(candidate.path("rolls").path(0).asInt() - candidate.path("rolls").path(1).asInt()) == 3) {
                    roll = candidate;
                    break;
                }
            }
            assertNotNull(roll);
            int hope = roll.path("rolls").path(0).asInt(), fear = roll.path("rolls").path(1).asInt();
            String chosen = hope < fear ? "hope" : "fear";
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "rogue")
                    .put("key", "effect:contact").put("actionId", chosen);
            request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            var response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            JsonNode update = inbox.next("rollUpdate");
            assertEquals(update.path("rolls").path(0), update.path("rolls").path(1));
            assertEquals(roll.path("total").asInt() + 3, update.path("total").asInt());
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "rogue")).path("effects").size());
            request.put("actionId", "hope".equals(chosen) ? "fear" : "hope");
            assertEquals(400, featureHttp(cookie, request).statusCode());
            response = rewardHttp(cookie, "rogue", roll);
            assertEquals(200, response.statusCode(), response.body());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "rogue"));
            assertEquals(6, saved.path("hope").path("on").asInt());
            assertEquals(2, saved.path("stress").path("on").asInt());
            ObjectNode reactivated = (ObjectNode) saved;
            reactivated.withArray("effects").add(effect);
            reactivated.withObject("/hope").put("on", 5);
            store.saveSheet(campaign.getId(), "rogue", reactivated.toString());
            assertEquals(400, featureHttp(cookie, request).statusCode());
            roll = null;
            for (int i = 0; i < 200; i++) {
                ws.sendText("""
                        {"type":"roll","kind":"duality","expression":"2d12","source":"action","actorId":"rogue"}
                        """, true).join();
                JsonNode candidate = inbox.next("roll");
                if (candidate.path("rolls").path(0).asInt() >= 10
                        && candidate.path("rolls").path(0).asInt() != candidate.path("rolls").path(1).asInt()) {
                    roll = candidate;
                    break;
                }
            }
            assertNotNull(roll);
            request.put("actionId", "hope");
            request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            update = inbox.next("rollUpdate");
            assertTrue(update.path("rolls").path(0).asInt() > 12);
            response = rewardHttp(cookie, "rogue", roll);
            assertEquals(200, response.statusCode(), response.body());
        } finally { ws.abort(); }
    }

    @Test
    void unstoppableAdvancesOncePerDamageRollEndsOnOverflowAndSceneEnd() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("guardian").name("Guardian").ownerId(playerId()).build());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            assertTrue(inbox.next("hello").path("guardianRolls").asBoolean());
            for (int level : List.of(1, 5)) {
                ObjectNode sheet = guardianSheet(level);
                guardianBuff(sheet, "Unstoppable");
                sheet.withObject("/usage").putObject("feat:Unstoppable").put("used", 1).put("per", "longRest");
                int max = level == 1 ? 4 : 6;
                ((ObjectNode) sheet.path("effects").path(0).path("counter")).put("value", max - 1);
                store.saveSheet(campaign.getId(), "guardian", sheet.toString());
                for (int value = max; value <= max + 1; value++) {
                    ws.sendText("""
                            {"type":"roll","expression":"1d6","source":"damage","actorId":"guardian","label":"Damage"}
                            """, true).join();
                    JsonNode roll = inbox.next("roll");
                    ObjectNode request = MAPPER.createObjectNode().put("actorId", "guardian")
                            .put("key", "feat:Unstoppable").put("actionId", "advance");
                    request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
                    var response = featureHttp(cookie, request);
                    assertEquals(200, response.statusCode(), response.body());
                    JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "guardian"));
                    assertEquals(1, saved.path("usage").path("feat:Unstoppable").path("used").asInt());
                    if (value <= max) assertEquals(value, saved.path("effects").path(0).path("counter").path("value").asInt());
                    else assertEquals(0, saved.path("effects").size());
                    assertEquals(400, featureHttp(cookie, request).statusCode());
                }
            }
            ObjectNode sheet = guardianSheet(5);
            guardianBuff(sheet, "Unstoppable");
            store.saveSheet(campaign.getId(), "guardian", sheet.toString());
            server.endScene();
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "guardian")).path("effects").size());
            ws.sendText("""
                    {"type":"roll","expression":"1d6","source":"damage","actorId":"guardian","label":"Damage"}
                    """, true).join();
            JsonNode roll = inbox.next("roll");
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "guardian")
                    .put("key", "feat:Unstoppable").put("actionId", "advance");
            request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            assertEquals(400, featureHttp(cookie, request).statusCode());
        } finally { ws.abort(); }
    }

    /** The live v2 effect named {@code key} that a rule of {@code sheet}'s feature {@code featureName} applies, as a held instance. */
    private static ObjectNode liveV2EffectInstance(ObjectNode sheet, String featureName, String key, String id) {
        for (JsonNode feature : sheet.path("features")) {
            if (!featureName.equals(feature.path("name").asText())) continue;
            assertTrue(feature.path("automation").has("rules"), featureName + " ships as v2");
            java.util.ArrayDeque<JsonNode> queue = new java.util.ArrayDeque<>(List.of(feature.path("automation")));
            while (!queue.isEmpty()) {
                JsonNode node = queue.poll();
                if (node.isObject() && key.equals(node.path("key").asText()) && node.has("stacking")) {
                    ObjectNode instance = node.deepCopy();
                    instance.set("until", instance.remove("duration"));
                    instance.put("id", id).put("source", featureName);
                    return instance;
                }
                node.forEach(queue::add);
            }
        }
        throw new AssertionError("No live v2 effect " + key + " in " + featureName);
    }

    /**
     * Task L2c: the live Guardian is v2, so Unstoppable is a v2 effect instance whose after-roll rule trigger-advance (task F3: the
     * source's advanceEffect trigger moved into the effect) advances its counter state through the v2 batch, once per damage roll,
     * and removes the effect on overflow; the scene end removes it by its duration. v1's /api/feature advance stays pinned above.
     */
    @Test
    void liveV2UnstoppableAdvancesOncePerDamageRollEndsOnOverflowAndSceneEnd() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("guardian").name("Guardian").ownerId(playerId()).build());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            for (int level : List.of(1, 5)) {
                ObjectNode sheet = guardianSheet(level);
                sheet.withArray("effects").add(liveV2EffectInstance(sheet, "Unstoppable", "Unstoppable", "unstoppable"));
                int max = level == 1 ? 4 : 6;
                ObjectNode record = sheet.putObject("automationState").put("version", 1).putObject("sources").putObject("effect:unstoppable");
                record.putObject("source").put("kind", "effect").put("name", "Unstoppable");
                record.putObject("state").put("counter", max - 1);
                store.saveSheet(campaign.getId(), "guardian", sheet.toString());
                for (int value = max; value <= max + 1; value++) {
                    ws.sendText("""
                            {"type":"roll","expression":"1d6","source":"damage","actorId":"guardian","label":"Damage"}
                            """, true).join();
                    JsonNode roll = inbox.next("roll");
                    JsonNode before = MAPPER.readTree(store.loadSheet(campaign.getId(), "guardian"));
                    ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "guardian").put("rule", "trigger-advance")
                            .put("label", "Unstoppable: dealt HP - increase die");
                    request.putObject("source").put("key", "effect:unstoppable").put("name", "Unstoppable");
                    ObjectNode snapshot = request.putObject("sources").putObject("effect:unstoppable").put("kind", "effect").put("name", "Unstoppable");
                    snapshot.set("expected", before.path("automationState").path("sources").path("effect:unstoppable").deepCopy());
                    ArrayNode operations = request.putArray("operations");
                    if (value <= max) operations.addObject().put("type", "setState").put("source", "effect:unstoppable").put("state", "counter").put("value", value);
                    else operations.addObject().put("type", "removeEffect").put("holder", "guardian").put("id", "unstoppable")
                            .put("key", "Unstoppable").put("reason", "removed");
                    ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
                    reference.set("rolls", roll.path("rolls").deepCopy());
                    reference.set("total", roll.path("total").deepCopy());
                    var applied = automationBatchHttp(cookie, request);
                    assertEquals(200, applied.statusCode(), applied.body());
                    JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "guardian"));
                    if (value <= max) assertEquals(value, saved.path("automationState").path("sources").path("effect:unstoppable").path("state").path("counter").asInt());
                    else assertEquals(0, saved.path("effects").size());
                    // A second advance for the same roll (v1: refused with 400) changes nothing: a claimed roll, or an ended effect.
                    var duplicate = automationBatchHttp(cookie, request);
                    assertEquals(value <= max ? 409 : 400, duplicate.statusCode(), duplicate.body());
                    assertEquals(saved, MAPPER.readTree(store.loadSheet(campaign.getId(), "guardian")));
                }
            }
            ObjectNode sheet = guardianSheet(5);
            sheet.withArray("effects").add(liveV2EffectInstance(sheet, "Unstoppable", "Unstoppable", "unstoppable"));
            store.saveSheet(campaign.getId(), "guardian", sheet.toString());
            server.endScene();
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "guardian")).path("effects").size());
        } finally { ws.abort(); }
    }

    @Test
    void nemesisSwapsActualAttackDiceAndBreakdownOnceWithAnActiveBuff() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("guardian").name("Guardian").ownerId(playerId()).build());
        ObjectNode sheet = guardianSheet(10);
        guardianBuff(sheet, "Nemesis");
        store.saveSheet(campaign.getId(), "guardian", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            JsonNode roll = null;
            for (int i = 0; i < 20; i++) {
                ws.sendText("""
                        {"type":"roll","kind":"duality","expression":"2d12+2","source":"attack,action","actorId":"guardian",
                        "contributions":[{"label":"Hope","expression":"1d12"},{"label":"Fear","expression":"1d12"},
                        {"label":"Modifier","expression":"2"}]}
                        """, true).join();
                JsonNode candidate = inbox.next("roll");
                if (candidate.path("rolls").path(0).asInt() != candidate.path("rolls").path(1).asInt()) { roll = candidate; break; }
            }
            assertNotNull(roll);
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "guardian")
                    .put("key", "feat:Nemesis").put("actionId", "swap");
            request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            var response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            JsonNode update = inbox.next("rollUpdate");
            assertEquals(roll.path("rolls").path(1), update.path("rolls").path(0));
            assertEquals(roll.path("rolls").path(0), update.path("rolls").path(1));
            assertEquals(roll.path("total"), update.path("total"));
            assertEquals(roll.path("rolls").path(1), update.path("breakdown").path(0).path("rolls").path(0));
            assertEquals(update.path("rolls").path(0).asInt(), update.path("breakdown").path(0).path("total").asInt());
            assertEquals(update.path("rolls").path(0).asInt() > update.path("rolls").path(1).asInt() ? "hope" : "fear",
                    update.path("outcome").asText());
            assertEquals(400, featureHttp(cookie, request).statusCode());
            JsonNode savedRoll = store.historyTail(campaign.getId(), 50).stream()
                    .filter(entry -> entry.path("id").asLong() == update.path("id").asLong()
                            && entry.path("ts").asLong() == update.path("ts").asLong()).findFirst().orElseThrow();
            assertEquals(update.path("rolls"), savedRoll.path("rolls"));
            sheet = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "guardian"));
            assertEquals(5, sheet.path("hope").path("on").asInt());
            sheet.putArray("effects");
            store.saveSheet(campaign.getId(), "guardian", sheet.toString());
            ws.sendText("""
                    {"type":"roll","kind":"duality","expression":"2d12","source":"attack,action","actorId":"guardian"}
                    """, true).join();
            JsonNode next = inbox.next("roll");
            request.putObject("roll").put("id", next.path("id").asLong()).put("ts", next.path("ts").asLong());
            assertEquals(400, featureHttp(cookie, request).statusCode());
        } finally { ws.abort(); }
    }

    /**
     * G2a end to end: the converted Nemesis (shared fixture, asserted against convert-v1.ts by g2a-entries-parity.test.ts) swaps a
     * posted attack through the automation batch exactly as the v1 trigger does, persists and broadcasts the roll, rejects a stale
     * or repeated change, and is never read as v1 by the feature endpoint.
     */
    @Test
    void v2NemesisSwapsAPostedAttackThroughTheAutomationBatchLikeV1() throws Exception {
        JsonNode fixture = MAPPER.readTree(Path.of("src/test/resources/daggerheart/automation-v2/posted-roll-parity.json").toFile())
                .path("nemesis");
        campaign.getActors().add(Campaign.Actor.builder().id("guardian").name("Guardian").ownerId(playerId()).build());
        ObjectNode sheet = guardianSheet(10);
        sheet.putArray("features").addObject().put("instanceId", "nemesis").put("name", "Nemesis")
                .set("automation", fixture.path("automation").deepCopy());
        sheet.putArray("effects").addObject().put("id", "prioritized").put("key", "Prioritized").put("name", "Prioritized")
                .put("kind", "buff").put("until", "rest");
        store.saveSheet(campaign.getId(), "guardian", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            JsonNode roll = null;
            for (int i = 0; i < 20; i++) {
                ws.sendText("""
                        {"type":"roll","kind":"duality","expression":"2d12+2","source":"attack,action","actorId":"guardian",
                        "contributions":[{"label":"Hope","expression":"1d12"},{"label":"Fear","expression":"1d12"},
                        {"label":"Modifier","expression":"2"}]}
                        """, true).join();
                JsonNode candidate = inbox.next("roll");
                if (candidate.path("rolls").path(0).asInt() != candidate.path("rolls").path(1).asInt()) { roll = candidate; break; }
            }
            assertNotNull(roll);
            ObjectNode v1 = (ObjectNode) roll.deepCopy();
            PostedRollEdits.swapDuality(v1, new ArrayList<>());

            ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "guardian")
                    .put("rule", fixture.path("batch").path("rule").asText()).put("label", "Nemesis: swap Hope and Fear");
            request.putObject("source").put("key", "nemesis").put("name", "Nemesis");
            request.putObject("sources").putObject("nemesis").putNull("expected").put("kind", "feature").put("name", "Nemesis");
            request.set("operations", fixture.path("batch").path("operations").deepCopy());
            ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            reference.set("rolls", roll.path("rolls").deepCopy());
            reference.set("total", roll.path("total").deepCopy());

            // The maintained catalog still indexes Nemesis as v1, and the catalog copy wins over the stored v2 copy: no v2 change.
            compendiumDir = catalogs;
            var catalogV1 = automationBatchHttp(cookie, request);
            assertEquals(403, catalogV1.statusCode(), catalogV1.body());
            compendiumDir = null;

            ObjectNode v1Request = MAPPER.createObjectNode().put("actorId", "guardian").put("key", "feat:Nemesis").put("actionId", "swap");
            v1Request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            var v1Response = featureHttp(cookie, v1Request);
            assertEquals(400, v1Response.statusCode());
            assertTrue(v1Response.body().contains("uses automation v2"), v1Response.body());

            var response = automationBatchHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            JsonNode update = inbox.next("rollUpdate");
            for (String field : List.of("rolls", "total", "outcome", "breakdown", "expression"))
                assertEquals(v1.path(field), update.path(field), field);
            JsonNode savedRoll = store.historyTail(campaign.getId(), 50).stream()
                    .filter(entry -> entry.path("id").asLong() == update.path("id").asLong()
                            && entry.path("ts").asLong() == update.path("ts").asLong()).findFirst().orElseThrow();
            assertEquals(update.path("rolls"), savedRoll.path("rolls"));
            assertTrue(dmMessages.stream().anyMatch(message -> message.path("text").asText().contains("Swapped the original Hope and Fear dice")));

            var stale = automationBatchHttp(cookie, request);
            assertEquals(409, stale.statusCode(), stale.body());
            assertEquals(update.path("rolls"), store.historyTail(campaign.getId(), 50).stream()
                    .filter(entry -> entry.path("id").asLong() == update.path("id").asLong()).findFirst().orElseThrow().path("rolls"));

            ObjectNode other = (ObjectNode) request.deepCopy();
            ((ObjectNode) other.path("roll")).set("rolls", update.path("rolls").deepCopy());
            ((ObjectNode) other.path("operations").get(0)).put("operation", "reroll").put("die", "hope");
            // G2b: the rule already claimed this roll, which the host checks before the operations (AutomationBatchPostedRollTest
            // covers the rejection of a change the rule does not make).
            var claimed = automationBatchHttp(cookie, other);
            assertEquals(409, claimed.statusCode());
            assertTrue(claimed.body().contains("already used on that roll"), claimed.body());
            // F1: a run without a report of its own (reports: []) still shows the host's lines about the roll it changed. G2b: the
            // rule already claimed the first roll, so this runs on a fresh one.
            JsonNode fresh = null;
            for (int i = 0; i < 20 && fresh == null; i++) {
                ws.sendText("""
                        {"type":"roll","kind":"duality","expression":"2d12+2","source":"attack,action","actorId":"guardian",
                        "contributions":[{"label":"Hope","expression":"1d12"},{"label":"Fear","expression":"1d12"},
                        {"label":"Modifier","expression":"2"}]}
                        """, true).join();
                JsonNode candidate = inbox.next("roll");
                if (candidate.path("rolls").path(0).asInt() != candidate.path("rolls").path(1).asInt()) fresh = candidate;
            }
            assertNotNull(fresh);
            ObjectNode silent = (ObjectNode) request.deepCopy();
            ObjectNode freshReference = silent.putObject("roll").put("id", fresh.path("id").asLong()).put("ts", fresh.path("ts").asLong());
            freshReference.set("rolls", fresh.path("rolls").deepCopy());
            freshReference.set("total", fresh.path("total").deepCopy());
            silent.putArray("reports");
            java.util.function.LongSupplier swaps = () -> dmMessages.stream()
                    .filter(message -> message.path("text").asText().contains("Swapped the original Hope and Fear dice")).count();
            long before = swaps.getAsLong();
            var quiet = automationBatchHttp(cookie, silent);
            assertEquals(200, quiet.statusCode(), quiet.body());
            assertEquals(before + 1, swaps.getAsLong());
            String lastAction = dmMessages.stream().filter(message -> message.path("text").asText().startsWith("ACTION USED"))
                    .reduce((first, second) -> second).orElseThrow().path("text").asText();
            assertTrue(lastAction.startsWith("ACTION USED\nNemesis: swap Hope and Fear\n") && lastAction.contains("Swapped"), lastAction);
        } finally { ws.abort(); }
    }

    private ObjectNode claimsBatch(String actorId, String sourceKey, String name, String rule, JsonNode roll, int hopeBefore, int cost, String die) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", actorId).put("rule", rule).put("label", name);
        request.putObject("source").put("key", sourceKey).put("name", name);
        request.putObject("sources").putObject(sourceKey).putNull("expected").put("kind", "card").put("name", name);
        var operations = request.putArray("operations");
        ObjectNode spend = operations.addObject().put("type", "spend");
        spend.putObject("resource").putObject("resource").put("actor", actorId).put("track", "hope");
        spend.put("amount", cost).put("before", hopeBefore).put("after", hopeBefore - cost);
        operations.addObject().put("type", "dualityDice").put("source", sourceKey).put("operation", "reroll").put("die", die);
        ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
        reference.set("rolls", roll.path("rolls").deepCopy());
        reference.set("total", roll.path("total").deepCopy());
        return request;
    }

    private ObjectNode claimsCard(String name, String instanceId, JsonNode automation) {
        ObjectNode card = MAPPER.createObjectNode().put("name", name).put("domain", "Valor").put("level", 1).put("type", "Ability")
                .put("instanceId", instanceId);
        card.set("automation", automation.deepCopy());
        return card;
    }

    /**
     * G2d: the consequences of an after-roll rule (payment, item, Fear) commit with the change of the roll in chat in one
     * transaction, like the v1 host applies them with the trigger; a stale item or Fear changes nothing, roll included.
     */
    @Test
    void postRollConsequencesCommitWithTheRollChangeOrNotAtAll() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("hero").name("Hero").ownerId(playerId()).build());
        ObjectNode hero = communitySheet("Seaborne");
        hero.putArray("loadout").add(claimsCard("Fateful Trick", "trick", MAPPER.readTree("""
                {"rules":[{"id":"bonus","label":"Fateful Trick","trigger":{"type":"roll","phase":"after","on":"any","activation":"optional"},
                  "steps":[{"type":"rollModifier","value":2}]}]}""")));
        hero.putArray("inventory").addObject().put("instanceId", "potion").put("name", "Potion").put("qty", 3);
        store.saveSheet(campaign.getId(), "hero", hero.toString());
        compendiumDir = null;
        campaign.setFear(4);
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            ws.sendText("""
                    {"type":"roll","kind":"duality","expression":"2d12+2","source":"action","actorId":"hero",
                    "contributions":[{"label":"Hope","expression":"1d12"},{"label":"Fear","expression":"1d12"},{"label":"Modifier","expression":"2"}]}
                    """, true).join();
            JsonNode roll = inbox.next("roll");
            java.util.function.Supplier<ObjectNode> batch = () -> {
                ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "hero").put("rule", "bonus").put("label", "Fateful Trick");
                request.putObject("source").put("key", "trick").put("name", "Fateful Trick");
                ObjectNode sources = request.putObject("sources");
                sources.putObject("trick").putNull("expected").put("kind", "card").put("name", "Fateful Trick");
                sources.putObject("potion").putNull("expected").put("kind", "item").put("name", "Potion");
                var operations = request.putArray("operations");
                ObjectNode spend = operations.addObject().put("type", "spend");
                spend.putObject("resource").putObject("resource").put("actor", "hero").put("track", "hope");
                spend.put("amount", 1).put("before", 5).put("after", 4);
                operations.addObject().put("type", "rollModifier").put("source", "trick").put("value", 2);
                operations.addObject().put("type", "consumeItem").put("source", "potion").put("amount", 1).put("before", 3).put("after", 2);
                operations.addObject().put("type", "changeFear").put("operation", "gain").put("requested", 1).put("before", 4).put("after", 5);
                ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
                reference.set("rolls", roll.path("rolls").deepCopy());
                reference.set("total", roll.path("total").deepCopy());
                return request;
            };
            // A stale item quantity rejects the whole batch: no payment, no Fear, no change of the roll in chat or in history.
            ObjectNode stale = batch.get();
            ((ObjectNode) stale.path("operations").get(2)).put("before", 9).put("after", 8);
            var rejected = automationBatchHttp(cookie, stale);
            assertEquals(409, rejected.statusCode(), rejected.body());
            JsonNode unchanged = MAPPER.readTree(store.loadSheet(campaign.getId(), "hero"));
            assertEquals(5, unchanged.path("hope").path("on").asInt());
            assertEquals(3, unchanged.path("inventory").get(0).path("qty").asInt());
            assertEquals(4, campaign.getFear());
            assertEquals(roll.path("total"), savedRoll(roll).path("total"));

            var applied = automationBatchHttp(cookie, batch.get());
            assertEquals(200, applied.statusCode(), applied.body());
            JsonNode update = inbox.next("rollUpdate");
            assertEquals(roll.path("total").asInt() + 2, update.path("total").asInt());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "hero"));
            assertEquals(4, saved.path("hope").path("on").asInt());
            assertEquals(2, saved.path("inventory").get(0).path("qty").asInt());
            assertEquals(5, campaign.getFear());
            assertEquals(update.path("total"), savedRoll(roll).path("total"));
            assertEquals("[\"hero:v2:trick:bonus\"]", savedRoll(roll).path("featureUses").toString());
            // A repeat built from the current state (roll, Hope, item and Fear as they are now) is stale in nothing but the claim.
            ObjectNode repeat = batch.get();
            ((ObjectNode) repeat.path("roll")).set("rolls", update.path("rolls").deepCopy());
            ((ObjectNode) repeat.path("roll")).set("total", update.path("total").deepCopy());
            ((ObjectNode) repeat.path("operations").get(0)).put("before", 4).put("after", 3);
            ((ObjectNode) repeat.path("operations").get(2)).put("before", 2).put("after", 1);
            ((ObjectNode) repeat.path("operations").get(3)).put("before", 5).put("after", 6);
            var claimed = automationBatchHttp(cookie, repeat);
            assertEquals(409, claimed.statusCode(), claimed.body());
            assertTrue(claimed.body().contains("already used on that roll"), claimed.body());
            // The original delivery is stale as well.
            assertEquals(409, automationBatchHttp(cookie, batch.get()).statusCode());
            assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "hero")).path("inventory").get(0).path("qty").asInt());
            assertEquals(5, campaign.getFear());
        } finally { ws.abort(); }
    }

    private JsonNode savedRoll(JsonNode roll) throws Exception {
        return store.historyTail(campaign.getId(), 50).stream().filter(entry -> entry.path("id").asLong() == roll.path("id").asLong()
                && entry.path("ts").asLong() == roll.path("ts").asLong()).findFirst().orElseThrow();
    }

    /**
     * G2b end to end: the converted Endless Charisma and Support Tank (shared fixture, asserted against convert-v1.ts by
     * g2b-parity.test.ts) claim the roll in chat through the automation batch like v1's featureUses. The claims persist with the
     * roll and reach every client, a second rule of the claim group, a repeated or duplicate batch and a batch after a reconnect
     * are rejected unchanged, and an ally rule applies to another character's roll only. The roll carries its host-derived identity.
     */
    @Test
    void v2RollClaimsPersistAcrossReconnectsAndRejectRepeatsLikeV1() throws Exception {
        JsonNode fixture = MAPPER.readTree(Path.of("src/test/resources/daggerheart/automation-v2/roll-claims-parity.json").toFile());
        campaign.getActors().add(Campaign.Actor.builder().id("hero").name("Hero").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("friend").name("Friend").ownerId(playerId()).build());
        ObjectNode hero = communitySheet("Seaborne");
        hero.putArray("loadout").add(claimsCard("Endless Charisma", "charisma", fixture.path("endlessCharisma").path("automation")));
        hero.putArray("activeWeapons").addObject().put("name", "Blade").put("slot", "Primary").put("range", "Melee").put("damageType", "phy")
                .put("instanceId", "blade");
        store.saveSheet(campaign.getId(), "hero", hero.toString());
        ObjectNode friend = communitySheet("Seaborne");
        friend.putArray("loadout").add(claimsCard("Support Tank", "tank", fixture.path("supportTank").path("automation")));
        store.saveSheet(campaign.getId(), "friend", friend.toString());
        compendiumDir = null;
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            ws.sendText("""
                    {"type":"roll","kind":"duality","expression":"2d12+2","source":"trait:Presence,action","actorId":"hero","weapon":"Blade",
                    "contributions":[{"label":"Hope","expression":"1d12"},{"label":"Fear","expression":"1d12"},{"label":"Modifier","expression":"2"}]}
                    """, true).join();
            JsonNode roll = inbox.next("roll");
            assertEquals("{\"weapon\":{\"name\":\"Blade\",\"range\":\"Melee\",\"damageType\":\"phy\",\"own\":true,\"slot\":\"primary\",\"source\":\"blade\"}}",
                    roll.path("rollIdentity").toString());

            ObjectNode hope = claimsBatch("hero", "charisma", "Endless Charisma", "trigger-hope", roll, 5, 1, "hope");
            var applied = automationBatchHttp(cookie, hope);
            assertEquals(200, applied.statusCode(), applied.body());
            JsonNode update = inbox.next("rollUpdate");
            assertEquals("[\"hero:v2:charisma:trigger-hope\",\"hero:v2:charisma:group:charisma-reroll\"]", update.path("featureUses").toString());
            assertEquals(update.path("featureUses"), savedRoll(roll).path("featureUses"));
            assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), "hero")).path("hope").path("on").asInt());

            // Another rule of the claim group (v1: "Another choice from this feature was already used on that roll.") changes nothing.
            ObjectNode current = (ObjectNode) roll.deepCopy();
            current.set("rolls", update.path("rolls").deepCopy());
            current.set("total", update.path("total").deepCopy());
            var group = automationBatchHttp(cookie, claimsBatch("hero", "charisma", "Endless Charisma", "trigger-fear", current, 4, 1, "fear"));
            assertEquals(409, group.statusCode(), group.body());
            assertTrue(group.body().contains("Another choice from this feature was already used on that roll."), group.body());
            // A duplicate delivery of the applied batch is stale, and a repeat against the current roll is claimed.
            assertEquals(409, automationBatchHttp(cookie, hope).statusCode());
            var repeat = automationBatchHttp(cookie, claimsBatch("hero", "charisma", "Endless Charisma", "trigger-hope", current, 4, 1, "hope"));
            assertEquals(409, repeat.statusCode(), repeat.body());
            assertTrue(repeat.body().contains("This feature was already used on that roll."), repeat.body());
            assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), "hero")).path("hope").path("on").asInt());
            assertEquals(update.path("rolls"), savedRoll(roll).path("rolls"));
        } finally { ws.abort(); }

        // Reconnect: a new connection sees the claims on the stored roll, and the host still rejects the claimed rule.
        Inbox reconnected = new Inbox();
        WebSocket again = connect(cookie, reconnected);
        try {
            JsonNode stored = savedRoll(store.historyTail(campaign.getId(), 50).stream()
                    .filter(entry -> "roll".equals(entry.path("type").asText()) && "hero".equals(entry.path("actorId").asText())).reduce((a, b) -> b).orElseThrow());
            assertEquals("[\"hero:v2:charisma:trigger-hope\",\"hero:v2:charisma:group:charisma-reroll\"]", stored.path("featureUses").toString());
            assertEquals(409, automationBatchHttp(cookie, claimsBatch("hero", "charisma", "Endless Charisma", "trigger-fear", stored, 4, 1, "fear")).statusCode());

            // Support Tank (ally audience) applies to Hero's roll and claims it for Friend, not for Hero.
            var ally = automationBatchHttp(cookie, claimsBatch("friend", "tank", "Support Tank", "trigger-use", stored, 5, 2, "hope"));
            assertEquals(200, ally.statusCode(), ally.body());
            JsonNode allyUpdate = reconnected.next("rollUpdate");
            assertTrue(allyUpdate.path("featureUses").toString().contains("\"friend:v2:tank:trigger-use\",\"friend:v2:tank:group:support\""),
                    allyUpdate.toString());
            assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "friend")).path("hope").path("on").asInt());

            // An ally rule does not apply to the holder's own roll.
            again.sendText("""
                    {"type":"roll","kind":"duality","expression":"2d12","source":"action","actorId":"friend",
                    "contributions":[{"label":"Hope","expression":"1d12"},{"label":"Fear","expression":"1d12"}]}
                    """, true).join();
            JsonNode own = reconnected.next("roll");
            assertEquals(403, automationBatchHttp(cookie, claimsBatch("friend", "tank", "Support Tank", "trigger-fear", own, 3, 2, "fear")).statusCode());
        } finally { again.abort(); }
    }

    private JsonNode postDualityRoll(WebSocket ws, Inbox inbox, String actorId, JsonNode spec) throws Exception {
        String expression = spec.path("expression").asText();
        int modifier = expression.contains("+") ? Integer.parseInt(expression.substring(expression.indexOf('+') + 1)) : 0;
        for (int i = 0; i < 40; i++) {
            ObjectNode request = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality").put("expression", expression)
                    .put("source", spec.path("source").asText()).put("actorId", actorId);
            if (spec.has("difficulty")) request.put("difficulty", spec.path("difficulty").asInt());
            var contributions = request.putArray("contributions");
            contributions.addObject().put("label", "Hope").put("expression", "1d12");
            contributions.addObject().put("label", "Fear").put("expression", "1d12");
            if (modifier != 0) contributions.addObject().put("label", "Modifier").put("expression", String.valueOf(modifier));
            ws.sendText(request.toString(), true).join();
            JsonNode roll = inbox.next("roll");
            int hope = roll.path("rolls").path(0).asInt(), fear = roll.path("rolls").path(1).asInt();
            boolean ok = switch (spec.path("need").asText()) {
                case "failed" -> hope != fear;
                case "hope" -> hope > fear;
                default -> true;
            };
            if (ok) return roll;
        }
        throw new AssertionError("No roll met " + spec);
    }

    /**
     * G2b end to end: each maintained entry G2b completes (shared fixture written by g2b-parity.test.ts from convert-v1.ts) applies
     * the same state on the host as its v1 trigger: the v1 entry through the feature endpoint and the converted rule's batch through
     * the automation batch, on identical sheets and rolls that both accept. The tracks, the changed roll entries and the number of
     * per-roll claims match.
     */
    @Test
    void v2TriggerEntriesApplyTheSameStateAsV1() throws Exception {
        JsonNode fixture = MAPPER.readTree(Path.of("src/test/resources/daggerheart/automation-v2/trigger-claims-applied.json").toFile());
        campaign.getActors().add(Campaign.Actor.builder().id("v1").name("V1").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("v2").name("V2").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("roller").name("Roller").ownerId(playerId()).build());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            for (JsonNode test : fixture.path("cases")) {
                String id = test.path("id").asText();
                ObjectNode v1Sheet = communitySheet("Seaborne");
                ObjectNode v2Sheet = communitySheet("Seaborne");
                JsonNode entry = java.util.stream.StreamSupport.stream(MAPPER.readTree(compendiumDir.resolve(test.path("file").asText()).toFile())
                        .path("entries").spliterator(), false).filter(item -> id.equals(item.path("id").asText())).findFirst().orElseThrow();
                ObjectNode v1Row = entry.deepCopy();
                ObjectNode v2Row = entry.deepCopy();
                v2Row.set("automation", test.path("automation").deepCopy());
                v2Row.put("instanceId", test.path("instance").asText());
                if ("activeArmor".equals(test.path("placement").asText())) {
                    v1Sheet.set("activeArmor", v1Row);
                    v2Sheet.set("activeArmor", v2Row);
                } else {
                    v1Sheet.putArray("loadout").add(v1Row);
                    v2Sheet.putArray("loadout").add(v2Row);
                }
                store.saveSheet(campaign.getId(), "v1", v1Sheet.toString());
                store.saveSheet(campaign.getId(), "v2", v2Sheet.toString());
                store.saveSheet(campaign.getId(), "roller", communitySheet("Seaborne").toString());
                // The stored copies are read (the maintained catalog still indexes these entries as v1).
                compendiumDir = null;
                boolean ally = test.path("ally").asBoolean();

                JsonNode v1Roll = postDualityRoll(ws, inbox, ally ? "roller" : "v1", test.path("roll"));
                ObjectNode v1Request = MAPPER.createObjectNode().put("actorId", "v1").put("key", test.path("v1Key").asText())
                        .put("actionId", test.path("v1Action").asText());
                v1Request.putObject("roll").put("id", v1Roll.path("id").asLong()).put("ts", v1Roll.path("ts").asLong());
                if (test.has("amount")) v1Request.put("amount", test.path("amount").asInt());
                var v1Response = featureHttp(cookie, v1Request);
                assertEquals(200, v1Response.statusCode(), id + ": " + v1Response.body());

                JsonNode v2Roll = postDualityRoll(ws, inbox, ally ? "roller" : "v2", test.path("roll"));
                ObjectNode batch = (ObjectNode) test.path("batch").deepCopy();
                ObjectNode reference = batch.putObject("roll").put("id", v2Roll.path("id").asLong()).put("ts", v2Roll.path("ts").asLong());
                reference.set("rolls", v2Roll.path("rolls").deepCopy());
                reference.set("total", v2Roll.path("total").deepCopy());
                var v2Response = automationBatchHttp(cookie, batch);
                assertEquals(200, v2Response.statusCode(), id + ": " + v2Response.body());

                JsonNode v1After = MAPPER.readTree(store.loadSheet(campaign.getId(), "v1"));
                JsonNode v2After = MAPPER.readTree(store.loadSheet(campaign.getId(), "v2"));
                for (String track : List.of("hope", "hp", "stress", "armorTrack"))
                    assertEquals(v1After.path(track).path("on"), v2After.path(track).path("on"), id + " " + track);
                JsonNode v1Saved = savedRoll(v1Roll);
                JsonNode v2Saved = savedRoll(v2Roll);
                List<String> v1Changed = new ArrayList<>(), v2Changed = new ArrayList<>();
                v1Saved.path("breakdown").forEach(detail -> v1Changed.add(detail.path("label").asText() + ":" + detail.path("notes").size()));
                v2Saved.path("breakdown").forEach(detail -> v2Changed.add(detail.path("label").asText() + ":" + detail.path("notes").size()));
                assertEquals(v1Changed, v2Changed, id + " changed roll entries");
                assertEquals(v1Saved.path("featureUses").size(), v2Saved.path("featureUses").size(), id + " claims");
                assertTrue(v2Saved.path("featureUses").get(0).asText().startsWith("v2:v2:" + test.path("instance").asText() + ":"), id);
                compendiumDir = catalogs;
            }
        } finally { ws.abort(); }
    }

    /**
     * G2b v1 proof: a chat roll trigger's `table`, `confirm` and `keepItem` are never read by v1's host (it rolls no table, asks
     * nothing and consumes no item for a trigger), so the conversion drops them; its `costConditions` are not paid either.
     */
    @Test
    void v1ChatRollTriggersIgnoreTableConfirmKeepItemAndPayTheDeclaredCost() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("hero").name("Hero").ownerId(playerId()).build());
        ObjectNode hero = communitySheet("Seaborne");
        ObjectNode trigger = MAPPER.createObjectNode().put("id", "t").put("label", "Charm").put("on", "action").put("keepItem", false)
                .put("confirm", "Sure?");
        trigger.putObject("cost").put("hope", 1);
        trigger.putArray("costConditions").addObject().put("markedHp", 1).putObject("cost").put("hope", 3);
        ObjectNode table = trigger.putObject("table").put("dice", "1d6");
        table.putArray("outcomes").addObject().put("min", 1).put("max", 6).put("text", "Table result")
                .putArray("steps").addObject().put("op", "gain").put("resource", "hope").put("amount", 1);
        ObjectNode item = hero.putArray("inventory").addObject().put("name", "Test Charm").put("qty", 2).put("type", "consumable");
        item.putObject("automation").putArray("rollTriggers").add(trigger);
        store.saveSheet(campaign.getId(), "hero", hero.toString());
        compendiumDir = null;
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            ws.sendText("""
                    {"type":"roll","kind":"duality","expression":"2d12","source":"action","actorId":"hero",
                    "contributions":[{"label":"Hope","expression":"1d12"},{"label":"Fear","expression":"1d12"}]}
                    """, true).join();
            JsonNode roll = inbox.next("roll");
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "hero").put("key", "item:Test Charm").put("actionId", "t");
            request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            var response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "hero"));
            assertEquals(2, saved.path("inventory").get(0).path("qty").asInt());
            // The declared cost (1), not the conditioned one (3; Hero has 4 marked HP), and no table outcome's Hope.
            assertEquals(4, saved.path("hope").path("on").asInt());
        } finally { ws.abort(); }
    }

    @Test
    void shadowedGritRejectsReactionsButAllowsFearActionRolls() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("hunter").name("Hunter").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.put("className", "Blood Hunter").put("subclass", "Order of the Ghost Slayer");
        var features = sheet.putArray("features");
        for (JsonNode entry : MAPPER.readTree(compendiumDir.resolve("classes.json").toFile()).path("entries"))
            if ("blood-hunter-order-of-the-ghost-slayer-foundation".equals(entry.path("id").asText()))
                features.addAll((com.fasterxml.jackson.databind.node.ArrayNode) entry.path("features").deepCopy());
        sheet.putArray("effects");
        store.saveSheet(campaign.getId(), "hunter", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            long seed = 0;
            while (true) {
                var random = new java.util.Random(seed);
                if (random.nextInt(12) < random.nextInt(12)) break;
                seed++;
            }
            for (String source : List.of("reaction,trait:Agility", "action,reaction,trait:Agility", "action,trait:Agility")) {
                diceSeed(seed);
                ObjectNode message = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                        .put("expression", "2d12").put("actorId", "hunter").put("source", source);
                ws.sendText(message.toString(), true).join();
                JsonNode roll = inbox.next("roll");
                ObjectNode request = MAPPER.createObjectNode().put("actorId", "hunter")
                        .put("key", "feat:Shadowed Grit").put("actionId", "hope");
                request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
                var response = featureHttp(cookie, request);
                assertEquals(source.contains("reaction") ? 400 : 200, response.statusCode(), response.body());
                JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "hunter"));
                assertEquals(source.contains("reaction") ? 3 : 4, saved.path("stress").path("on").asInt());
                assertEquals(source.contains("reaction") ? 5 : 6, saved.path("hope").path("on").asInt());
            }
        } finally { ws.abort(); }
    }

    @Test
    void summonerHungerSpendsACorpseOnlyOnASuccessfulCastAndReportsManualDamage() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("summoner").name("Summoner").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.put("className", "Summoner").put("subclass", "Necromancy");
        var features = sheet.putArray("features");
        for (JsonNode entry : MAPPER.readTree(compendiumDir.resolve("classes.json").toFile()).path("entries"))
            if ("summoner".equals(entry.path("id").asText())
                    || "summoner-necromancy-foundation".equals(entry.path("id").asText()))
                features.addAll((ArrayNode) entry.path("features").deepCopy());
        sheet.putArray("effects");
        sheet.withObject("/resources").put("summoner-circle-2", 3);
        store.saveSheet(campaign.getId(), "summoner", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            long seed = 0;
            while (true) {
                var random = new java.util.Random(seed);
                if (random.nextInt(12) != random.nextInt(12)) break;
                seed++;
            }
            for (boolean success : List.of(false, true)) {
                diceSeed(seed);
                ws.sendText(MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                        .put("expression", success ? "2d12+100" : "2d12-100").put("actorId", "summoner")
                        .put("source", "action,attack,spellcast,feat:Hunger of the Grave")
                        .put("difficulty", 15).toString(), true).join();
                JsonNode roll = inbox.next("roll");
                ObjectNode request = MAPPER.createObjectNode().put("actorId", "summoner")
                        .put("key", "feat:Hunger of the Grave").put("actionId", "hit");
                request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
                var response = featureHttp(cookie, request);
                assertEquals(success ? 200 : 400, response.statusCode(), response.body());
                JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "summoner"));
                assertEquals(success ? 2 : 3, saved.path("resources").path("summoner-circle-2").asInt());
                if (success) assertTrue(inbox.next("chat").path("text").asText().contains("Dealt 15 physical damage. One Shambling Corpse removed."));
            }
        } finally { ws.abort(); }
    }

    @Test
    void summonerAidOfTheSpiritsDistributesExactlyTwoHopeToOtherPlayersAndPaysItsCost() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("summoner").name("Summoner").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.put("className", "Summoner").put("subclass", "Necromancy");
        var features = sheet.putArray("features");
        for (JsonNode entry : MAPPER.readTree(compendiumDir.resolve("classes.json").toFile()).path("entries"))
            if ("summoner".equals(entry.path("id").asText())) features.addAll((ArrayNode) entry.path("features").deepCopy());
        sheet.putArray("effects");
        ((ObjectNode) sheet.path("hope")).put("on", 4);
        ObjectNode ally = sheet.deepCopy();
        ((ObjectNode) ally.path("hope")).put("on", 1);
        store.saveSheet(campaign.getId(), "summoner", sheet.toString());
        store.saveSheet(campaign.getId(), "ally", ally.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "summoner").put("key", "feat:Aid of the Spirits")
                    .put("actionId", "use");
            request.putArray("allocations").addObject().put("actorId", "ally").put("amount", 3);
            assertEquals(400, featureHttp(cookie, request).statusCode());
            request.putArray("allocations").addObject().put("actorId", "summoner").put("amount", 2);
            assertEquals(400, featureHttp(cookie, request).statusCode());
            request.putArray("allocations").addObject().put("actorId", "ally").put("amount", 2);
            var result = featureHttp(cookie, request);
            assertEquals(200, result.statusCode(), result.body());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "summoner")).path("hope").path("on").asInt());
            assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "ally")).path("hope").path("on").asInt());
        } finally { ws.abort(); }
    }

    @Test
    void summonerDeathKnightRequiresTheFourthCircleConvertsHopeToFearAndRejectsDuplicateUse() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("summoner").name("Summoner").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.put("className", "Summoner").put("subclass", "Necromancy");
        sheet.put("level", 8);
        var features = sheet.putArray("features");
        for (JsonNode entry : MAPPER.readTree(compendiumDir.resolve("classes.json").toFile()).path("entries"))
            if ("summoner".equals(entry.path("id").asText())
                    || entry.path("id").asText().startsWith("summoner-necromancy-"))
                features.addAll((ArrayNode) entry.path("features").deepCopy());
        sheet.putArray("effects");
        sheet.withObject("/resources").put("summoner-circle-4", 0);
        store.saveSheet(campaign.getId(), "summoner", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            long seed = 0;
            while (true) {
                var random = new java.util.Random(seed);
                if (random.nextInt(12) > random.nextInt(12)) break;
                seed++;
            }
            diceSeed(seed);
            ws.sendText(MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                    .put("expression", "2d12+100").put("actorId", "summoner")
                    .put("source", "action,attack").put("difficulty", 15).toString(), true).join();
            JsonNode roll = inbox.next("roll");
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "summoner")
                    .put("key", "feat:Deathly Warrior").put("actionId", "charge");
            request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            int fear = campaign.getFear();
            var empty = featureHttp(cookie, request);
            assertEquals(400, empty.statusCode());
            assertTrue(empty.body().contains("summoner-circle-4"), empty.body());
            assertEquals(fear, campaign.getFear());
            sheet.withObject("/resources").put("summoner-circle-4", 1);
            store.saveSheet(campaign.getId(), "summoner", sheet.toString());
            var converted = featureHttp(cookie, request);
            assertEquals(200, converted.statusCode(), converted.body());
            assertEquals(fear + 1, campaign.getFear());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "summoner"));
            assertEquals(1, saved.path("resources").path("summoner-circle-4").asInt());
            assertTrue(java.util.stream.StreamSupport.stream(saved.path("effects").spliterator(), false)
                    .anyMatch(e -> "Deathly Warrior damage".equals(e.path("name").asText())
                            && "2d12".equals(e.path("rollOptions").path(0).path("dice").asText())));
            JsonNode historyRoll = store.historyTail(campaign.getId(), 20).stream()
                    .filter(e -> "roll".equals(e.path("type").asText()) && e.path("id").equals(roll.path("id")))
                    .findFirst().orElseThrow();
            assertEquals("fear", historyRoll.path("outcome").asText());
            assertEquals(400, featureHttp(cookie, request).statusCode());
            assertEquals(fear + 1, campaign.getFear());
        } finally { ws.abort(); }
    }

    @Test
    void summonerHopefulStrikeUsesTheArchangelDieOnlyWithAThirdCircleAndSpendsOneAngel() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("summoner").name("Summoner").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.put("className", "Summoner").put("subclass", "Theurgy").put("level", 8);
        var features = sheet.putArray("features");
        for (JsonNode entry : MAPPER.readTree(compendiumDir.resolve("classes.json").toFile()).path("entries"))
            if ("summoner".equals(entry.path("id").asText())
                    || entry.path("id").asText().startsWith("summoner-theurgy-"))
                features.addAll((ArrayNode) entry.path("features").deepCopy());
        sheet.putArray("effects");
        sheet.putObject("resources").put("summoner-circle-2", 2);
        sheet.withObject("/resources").put("summoner-circle-3", 1);
        store.saveSheet(campaign.getId(), "summoner", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            long seed = 0;
            while (true) {
                var random = new java.util.Random(seed);
                if (random.nextInt(12) > random.nextInt(12)) break;
                seed++;
            }
            diceSeed(seed);
            ws.sendText(MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                    .put("expression", "2d12+100").put("actorId", "summoner")
                    .put("source", "action,attack").put("difficulty", 15).toString(), true).join();
            JsonNode roll = inbox.next("roll");
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "summoner")
                    .put("key", "feat:Hopeful Strike").put("actionId", "strike");
            request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            assertEquals(400, featureHttp(cookie, request).statusCode());
            request.put("actionId", "divine-strike");
            var strike = featureHttp(cookie, request);
            assertEquals(200, strike.statusCode(), strike.body());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "summoner"));
            assertTrue(java.util.stream.StreamSupport.stream(saved.path("effects").spliterator(), false)
                    .anyMatch(e -> "Hopeful Strike damage".equals(e.path("name").asText())
                            && "1d12".equals(e.path("rollOptions").path(0).path("dice").asText())));
            assertEquals(1, saved.path("resources").path("summoner-circle-2").asInt());
            assertEquals(1, saved.path("resources").path("summoner-circle-3").asInt());
            assertEquals(400, featureHttp(cookie, request).statusCode());
        } finally { ws.abort(); }
    }

    @Test
    void summonerHallowedHopeRollsTheExtraHopeDieSpendsItAndDismissesTheManifestationWhenEmpty() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("summoner").name("Summoner").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.put("className", "Summoner").put("subclass", "Theurgy").put("level", 8);
        var features = sheet.putArray("features");
        for (JsonNode entry : MAPPER.readTree(compendiumDir.resolve("classes.json").toFile()).path("entries"))
            if ("summoner".equals(entry.path("id").asText())
                    || entry.path("id").asText().startsWith("summoner-theurgy-"))
                features.addAll((ArrayNode) entry.path("features").deepCopy());
        sheet.putArray("effects");
        sheet.putObject("resources").put("summoner-circle-4", 1);
        sheet.withObject("/resources").put("summoner-hallowed-hope", 2);
        store.saveSheet(campaign.getId(), "summoner", sheet.toString());
        String cookie = cookie();
        ObjectNode body = MAPPER.createObjectNode().put("actorId", "summoner");
        ObjectNode roll = body.putObject("transactionalRoll").put("ref", "hope-1").put("kind", "duality")
                .put("expression", "2d12+3").put("source", "action,attack");
        roll.putArray("hostOptions").addObject().put("key", "feat:Hallowed Hope").put("id", "hallowed-hope");
        var parts = roll.putArray("contributions");
        parts.addObject().put("label", "Hope die").put("expression", "1d12");
        parts.addObject().put("label", "Fear die").put("expression", "1d12");
        parts.addObject().put("label", "Attack").put("expression", "3");
        var first = featureHttp(cookie, body);
        assertEquals(200, first.statusCode(), first.body());
        JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "summoner"));
        assertEquals(1, saved.path("resources").path("summoner-hallowed-hope").asInt());
        assertEquals(1, saved.path("resources").path("summoner-circle-4").asInt());
        roll.put("ref", "hope-2");
        assertEquals(200, featureHttp(cookie, body).statusCode());
        saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "summoner"));
        assertEquals(0, saved.path("resources").path("summoner-hallowed-hope").asInt());
        assertEquals(0, saved.path("resources").path("summoner-circle-4").asInt());
        assertTrue(dmMessages.stream().anyMatch(m -> m.path("featureRoll").path("consequence").asText().contains("extra Hope die")
                && m.path("featureRoll").path("consequence").asText().contains("disappears")));
        roll.put("ref", "hope-3");
        assertEquals(400, featureHttp(cookie, body).statusCode());
    }

    @Test
    void grimPsychometryRequiresSuccessfulFeatureRollAndChargesStressOnce() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("hunter").name("Hunter").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.put("className", "Blood Hunter");
        var features = sheet.putArray("features");
        for (JsonNode entry : MAPPER.readTree(compendiumDir.resolve("classes.json").toFile()).path("entries"))
            if ("blood-hunter".equals(entry.path("id").asText()))
                features.addAll((com.fasterxml.jackson.databind.node.ArrayNode) entry.path("features").deepCopy());
        sheet.putArray("effects");
        store.saveSheet(campaign.getId(), "hunter", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            long unequalSeed = 0;
            while (true) {
                var random = new java.util.Random(unequalSeed);
                if (random.nextInt(12) != random.nextInt(12)) break;
                unequalSeed++;
            }
            for (String expression : List.of("2d12-100", "2d12+100")) {
                diceSeed(unequalSeed);
                ObjectNode message = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                        .put("expression", expression).put("actorId", "hunter")
                        .put("source", "action,trait:Agility,spellcast,feat:Grim Psychometry").put("difficulty", 12);
                ws.sendText(message.toString(), true).join();
                JsonNode roll = inbox.next("roll");
                ObjectNode request = MAPPER.createObjectNode().put("actorId", "hunter")
                        .put("key", "feat:Grim Psychometry").put("actionId", "vision");
                request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
                var response = featureHttp(cookie, request);
                if (expression.contains("-")) {
                    assertEquals(400, response.statusCode(), response.body());
                    assertTrue(response.body().contains("successful"));
                    assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "hunter")).path("stress").path("on").asInt());
                } else {
                    assertEquals(200, response.statusCode(), response.body());
                    JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "hunter"));
                    assertEquals(4, saved.path("stress").path("on").asInt());
                    assertEquals("Grim Psychometry", saved.path("effects").path(0).path("name").asText());
                    assertEquals(400, featureHttp(cookie, request).statusCode());
                }
            }
            long criticalSeed = 0;
            while (true) {
                var random = new java.util.Random(criticalSeed);
                if (random.nextInt(12) == random.nextInt(12)) break;
                criticalSeed++;
            }
            diceSeed(criticalSeed);
            ws.sendText("""
                    {"type":"roll","kind":"duality","expression":"2d12-100","actorId":"hunter",
                     "source":"action,spellcast,feat:Grim Psychometry","difficulty":12}
                    """, true).join();
            JsonNode critical = inbox.next("roll");
            ObjectNode claim = MAPPER.createObjectNode().put("actorId", "hunter")
                    .put("key", "feat:Grim Psychometry").put("actionId", "vision");
            claim.putObject("roll").put("id", critical.path("id").asLong()).put("ts", critical.path("ts").asLong());
            assertEquals(200, featureHttp(cookie, claim).statusCode());
        } finally {
            ws.abort();
        }
    }

    @Test
    void volatileToxinsBlocksHealingAndManualRemovalButReleasesOnEitherRest() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("mutant").name("Mutant").ownerId(playerId()).build());
        String cookie = cookie();
        for (boolean longRest : List.of(false, true)) {
            ObjectNode sheet = communitySheet("Seaborne");
            sheet.put("permanentHp", 1);
            sheet.putArray("effects").addObject().put("id", "locked").put("name", "Volatile Toxins")
                    .put("kind", "debuff").put("until", "rest").put("lockedHp", 1);
            store.saveSheet(campaign.getId(), "mutant", sheet.toString());
            assertEquals(2, DeathMoves.recoverableHp(sheet));
            assertEquals(2, DeathMoves.clearHp(sheet, 99));
            assertEquals(2, sheet.path("hp").path("on").asInt());
            sheet.withObject("/hp").put("on", 0);
            var save = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/mutant"))
                    .header("Cookie", cookie);
            var healed = http.send(save.PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, healed.statusCode(), healed.body());
            ObjectNode saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "mutant"));
            assertEquals(2, saved.path("hp").path("on").asInt());
            saved.putArray("effects");
            var removed = http.send(save.PUT(HttpRequest.BodyPublishers.ofString(saved.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(400, removed.statusCode(), removed.body());
            assertTrue(removed.body().contains("locked until"));
            if (longRest) saved.put("longRestRevision", 1);
            else saved.put("shortRestsInRow", 1);
            saved.withObject("/hp").put("on", 1);
            var rested = http.send(save.PUT(HttpRequest.BodyPublishers.ofString(saved.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, rested.statusCode(), rested.body());
            JsonNode afterRest = MAPPER.readTree(store.loadSheet(campaign.getId(), "mutant"));
            assertEquals(1, afterRest.path("hp").path("on").asInt());
            assertEquals(1, afterRest.path("permanentHp").asInt());
            assertEquals(0, afterRest.path("effects").size());
        }
    }

    /**
     * Task J5: the effects of a v2 brew (the converted Mutagens, a downtime action of the rest dialog) hold the same lock: the instance
     * the browser's rest stores carries {@code lockedHp} as v1's did, so healing and manual removal are refused and either rest
     * releases it, with the trait effect's saved params validated for the host's folds.
     */
    @Test
    void aV2MutagensBrewKeepsItsLockedHpLikeV1UntilEitherRest() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("mutant").name("Mutant").ownerId(playerId()).build());
        String cookie = cookie();
        JsonNode brewed = MAPPER.readTree(java.nio.file.Path.of("src/test/resources/daggerheart/automation-v2/j5-mutagens-sheets.json").toFile()).path("v2");
        for (boolean longRest : List.of(false, true)) {
            ObjectNode sheet = communitySheet("Seaborne");
            sheet.put("permanentHp", 1);
            sheet.set("effects", brewed.path("effects").deepCopy());
            assertEquals(1, sheet.path("effects").findValues("lockedHp").size());
            store.saveSheet(campaign.getId(), "mutant", sheet.toString());
            assertEquals(2, DeathMoves.hpHealingFloor(sheet));
            sheet.withObject("/hp").put("on", 0);
            var save = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/mutant"))
                    .header("Cookie", cookie);
            var healed = http.send(save.PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, healed.statusCode(), healed.body());
            ObjectNode saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "mutant"));
            assertEquals(2, saved.path("hp").path("on").asInt());
            ObjectNode withoutLock = saved.deepCopy();
            withoutLock.set("effects", MAPPER.createArrayNode());
            var removed = http.send(save.PUT(HttpRequest.BodyPublishers.ofString(withoutLock.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(400, removed.statusCode(), removed.body());
            assertTrue(removed.body().contains("locked until"));
            if (longRest) saved.put("longRestRevision", 1);
            else saved.put("shortRestsInRow", 1);
            saved.withObject("/hp").put("on", 1);
            saved.set("effects", MAPPER.createArrayNode());
            var rested = http.send(save.PUT(HttpRequest.BodyPublishers.ofString(saved.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, rested.statusCode(), rested.body());
            JsonNode afterRest = MAPPER.readTree(store.loadSheet(campaign.getId(), "mutant"));
            assertEquals(1, afterRest.path("hp").path("on").asInt());
            assertEquals(0, afterRest.path("effects").size());
        }
    }

    private String allyCookie(String id) throws Exception {
        campaign.getPlayers().add(Campaign.Player.builder().id(id).name("Ally")
                .passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build());
        var response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/login"))
                .POST(HttpRequest.BodyPublishers.ofString("{\"playerId\":\"" + id + "\",\"password\":\"secret\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return response.headers().firstValue("Set-Cookie").orElseThrow().split(";")[0];
    }

    private ObjectNode benefitRequest(String actorId, JsonNode message, String benefit) {
        ObjectNode request = MAPPER.createObjectNode().put("actorId", actorId).put("benefitId", benefit);
        request.putObject("roll").put("id", message.path("id").asLong()).put("ts", message.path("ts").asLong());
        return request;
    }

    @Test
    void liveV2RallyGivesEveryCharacterWithASheetTheBardsDie() throws Exception {
        // Task K8: the live Bard class is v2 (Rally: v1 target allActors, every character with a saved sheet without a prompt; the v1
        // test below is pinned to the v1 catalog). The batch gives the bard and the offline ally the bard's d8 Rally Die until the
        // session ends; the unsaved character and the NPC token are not characters with a sheet.
        campaign.getPlayers().add(Campaign.Player.builder().id("offline").name("Offline").build());
        campaign.getActors().add(Campaign.Actor.builder().id("bard").name("Bard").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("offline").build());
        campaign.getActors().add(Campaign.Actor.builder().id("unsaved").name("Unsaved").ownerId("offline").build());
        campaign.getActors().add(Campaign.Actor.builder().id("npc").name("NPC").build());
        store.saveSheet(campaign.getId(), "ally", communitySheet("Seaborne").toString());
        ObjectNode bard = bardSheet("Troubadour");
        ObjectNode rally = null;
        for (JsonNode feature : bard.path("features")) if ("Rally".equals(feature.path("name").asText())) rally = (ObjectNode) feature;
        assertNotNull(rally);
        assertTrue(rally.path("automation").has("rules"), "the live Rally ships as v2");
        rally.put("instanceId", "rally");
        store.saveSheet(campaign.getId(), "bard", bard.toString());
        ObjectNode effect = null;
        for (JsonNode rule : rally.path("automation").path("rules"))
            for (JsonNode step : rule.path("steps"))
                if ("forEach".equals(step.path("type").asText())) effect = (ObjectNode) step.path("steps").path(0).path("effect").deepCopy();
        assertNotNull(effect);
        effect.remove("bindings");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            ObjectNode request = k8Batch("bard", "rally", "Rally", "feature", "action-use", null);
            request.withArray("operations").addObject().put("type", "use").put("source", "rally").put("counter", "source")
                    .put("used", 1).put("max", 1).put("per", "session");
            for (String holder : List.of("bard", "ally")) {
                ObjectNode apply = request.withArray("operations").addObject().put("type", "applyEffect").put("holder", holder)
                        .put("id", "rally-" + holder).put("source", "rally");
                apply.set("effect", effect.deepCopy());
                apply.putObject("params").put("dieCount", 1).put("dieSides", 8).put("dieBonus", 0);
            }
            var response = automationBatchHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            for (String actor : List.of("bard", "ally")) {
                JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), actor));
                assertEquals(1, saved.path("effects").size(), actor);
                assertEquals("session", saved.path("effects").path(0).path("until").asText());
                assertEquals(8, saved.path("effects").path(0).path("params").path("dieSides").asInt());
                assertEquals("bard", saved.path("effects").path(0).path("sourceActorId").asText());
            }
            assertNull(store.loadSheet(campaign.getId(), "unsaved"));
            // Once per session, as v1.
            assertEquals(409, automationBatchHttp(cookie, request).statusCode());
            ws.abort();
            awaitConnections(0);
            server.stop();
            server.start();
            assertNull(server.newSession());
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "ally")).path("effects").size());
        } finally { ws.abort(); }
    }

    @Test
    void bardRallyGrantsResolvedDiceToOfflineActorsAndClearsThemOnlyOnNewSessions() throws Exception {
        campaign.getPlayers().add(Campaign.Player.builder().id("offline").name("Offline").build());
        campaign.getActors().add(Campaign.Actor.builder().id("bard").name("Bard").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("offline").build());
        campaign.getActors().add(Campaign.Actor.builder().id("unsaved").name("Unsaved").ownerId("offline").build());
        campaign.getActors().add(Campaign.Actor.builder().id("npc").name("NPC").build());
        store.saveSheet(campaign.getId(), "ally", communitySheet("Seaborne").toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            assertTrue(inbox.next("hello").path("partyFeatures").asBoolean());
            for (int level : List.of(1, 5, 10)) {
                ObjectNode bard = bardSheet(level == 10 ? "Wordsmith" : "Troubadour");
                bard.put("level", level);
                store.saveSheet(campaign.getId(), "bard", bard.toString());
                ObjectNode request = MAPPER.createObjectNode().put("actorId", "bard").put("key", "feat:Rally").put("actionId", "use");
                var response = featureHttp(cookie, request);
                assertEquals(200, response.statusCode(), response.body());
                String dice = level == 1 ? "1d6" : level == 5 ? "1d8" : "1d10";
                for (String actor : List.of("bard", "ally")) {
                    JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), actor));
                    assertEquals(1, saved.path("effects").size());
                    JsonNode effect = saved.path("effects").path(0);
                    assertEquals("session", effect.path("until").asText());
                    assertEquals(dice, effect.path("rollOptions").path(0).path("dice").asText());
                    assertEquals(dice, effect.path("actions").path(0).path("steps").path(0).path("amount").asText());
                }
                assertEquals(400, featureHttp(cookie, request).statusCode());
            }
            JsonNode before = MAPPER.readTree(store.loadSheet(campaign.getId(), "ally"));
            ws.abort();
            awaitConnections(0);
            ws = connect(cookie, new Inbox());
            assertEquals(before, MAPPER.readTree(store.loadSheet(campaign.getId(), "ally")));
            assertEquals(null, store.loadSheet(campaign.getId(), "unsaved"));
            ws.abort();
            awaitConnections(0);
            server.stop();
            server.start();
            assertEquals(before, MAPPER.readTree(store.loadSheet(campaign.getId(), "ally")));
            assertNull(server.newSession());
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "ally")).path("effects").size());
            assertFalse(MAPPER.readTree(store.loadSheet(campaign.getId(), "bard")).path("usage").has("feat:Rally"));
        } finally { ws.abort(); }
    }

    @Test
    void bardSongsApplyOwnerBenefitsAndPersistOneClaimPerPlayerWithVirtuosoLimits() throws Exception {
        String allyCookie = allyCookie("ally-player");
        campaign.getActors().add(Campaign.Actor.builder().id("bard").name("Bard").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("ally-player").build());
        campaign.getActors().add(Campaign.Actor.builder().id("second").name("Second").ownerId("ally-player").build());
        store.saveSheet(campaign.getId(), "bard", bardSheet("Troubadour").toString());
        store.saveSheet(campaign.getId(), "ally", communitySheet("Seaborne").toString());
        store.saveSheet(campaign.getId(), "second", communitySheet("Seaborne").toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            ObjectNode action = MAPPER.createObjectNode().put("actorId", "bard").put("key", "feat:Relaxing Song").put("actionId", "use");
            for (int use = 0; use < 2; use++) {
                var response = featureHttp(cookie, action);
                assertEquals(200, response.statusCode(), response.body());
                JsonNode message = inbox.nextBenefit();
                assertTrue(message.path("text").asText().contains("Cleared 1 HP."), message.toString());
                assertFalse(message.path("text").asText().contains("(1 = 1)"), message.toString());
                assertEquals(3 - use, MAPPER.readTree(store.loadSheet(campaign.getId(), "bard")).path("hp").path("on").asInt());
                ObjectNode claim = benefitRequest("ally", message, "heal");
                assertEquals(200, featureHttp(allyCookie, claim).statusCode());
                assertEquals(3 - use, MAPPER.readTree(store.loadSheet(campaign.getId(), "ally")).path("hp").path("on").asInt());
                assertEquals(400, featureHttp(allyCookie, claim.put("actorId", "second")).statusCode());
                assertEquals(400, featureHttp(cookie, claim.put("actorId", "bard")).statusCode());
                JsonNode updated = inbox.next("chatUpdate").path("message");
                assertEquals("ally-player", updated.path("actionBenefits").path("claimedBy").path(0).asText());
                assertTrue(store.historyTail(campaign.getId(), Integer.MAX_VALUE).stream().anyMatch(entry -> entry.equals(updated)));
            }
            assertEquals(400, featureHttp(cookie, action).statusCode());
            action.put("key", "feat:Heartbreaking Song");
            assertEquals(200, featureHttp(cookie, action).statusCode());
            JsonNode song = inbox.nextBenefit();
            assertEquals(6, MAPPER.readTree(store.loadSheet(campaign.getId(), "bard")).path("hope").path("on").asInt());
            assertEquals(200, featureHttp(allyCookie, benefitRequest("ally", song, "hope")).statusCode());
            assertEquals(6, MAPPER.readTree(store.loadSheet(campaign.getId(), "ally")).path("hope").path("on").asInt());
            action.put("key", "feat:Epic Song");
            assertEquals(400, featureHttp(cookie, action).statusCode());
        } finally { ws.abort(); }
    }

    @Test
    void maestroAndRousingSpeechClaimsValidateChoicesCapacityAndSession() throws Exception {
        String allyCookie = allyCookie("ally-player");
        campaign.getActors().add(Campaign.Actor.builder().id("bard").name("Bard").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("ally-player").build());
        store.saveSheet(campaign.getId(), "bard", bardSheet("Troubadour").toString());
        ObjectNode ally = communitySheet("Seaborne");
        ((ObjectNode) ally.path("hope")).put("on", 6);
        store.saveSheet(campaign.getId(), "ally", ally.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        JsonNode rally;
        try {
            ObjectNode action = MAPPER.createObjectNode().put("actorId", "bard").put("key", "feat:Rally").put("actionId", "use");
            assertEquals(200, featureHttp(cookie, action).statusCode());
            rally = inbox.next("chat");
            assertEquals(2, rally.path("actionBenefits").path("options").size());
            assertEquals(400, featureHttp(allyCookie, benefitRequest("ally", rally, "hope")).statusCode());
            assertEquals(400, featureHttp(allyCookie, benefitRequest("ally", rally, "invented")).statusCode());
            assertEquals(200, featureHttp(allyCookie, benefitRequest("ally", rally, "stress")).statusCode());
            assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "ally")).path("stress").path("on").asInt());
            assertEquals(400, featureHttp(allyCookie, benefitRequest("ally", rally, "hope")).statusCode());
            store.saveSheet(campaign.getId(), "bard", bardSheet("Wordsmith").toString());
            action.put("key", "feat:Rousing Speech");
            assertEquals(200, featureHttp(cookie, action).statusCode());
            JsonNode speech = inbox.nextBenefit();
            assertEquals(200, featureHttp(allyCookie, benefitRequest("ally", speech, "stress")).statusCode());
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "ally")).path("stress").path("on").asInt());
            assertEquals(400, featureHttp(cookie, action).statusCode());
            assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "bard")).path("stress").path("on").asInt());
        } finally { ws.abort(); }
        server.stop();
        server.start();
        String newAllyCookie = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/login"))
                .POST(HttpRequest.BodyPublishers.ofString("{\"playerId\":\"ally-player\",\"password\":\"secret\"}")).build(),
                HttpResponse.BodyHandlers.ofString()).headers().firstValue("Set-Cookie").orElseThrow().split(";")[0];
        assertEquals(400, featureHttp(newAllyCookie, benefitRequest("ally", rally, "stress")).statusCode());
    }

    @Test
    void interruptedSongClaimRecoversTheSheetAndMarkerBeforeRetrying() throws Exception {
        String allyCookie = allyCookie("ally-player");
        campaign.getActors().add(Campaign.Actor.builder().id("bard").name("Bard").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("ally-player").build());
        store.saveSheet(campaign.getId(), "bard", bardSheet("Troubadour").toString());
        store.saveSheet(campaign.getId(), "ally", communitySheet("Seaborne").toString());
        ObjectNode action = MAPPER.createObjectNode().put("actorId", "bard").put("key", "feat:Relaxing Song").put("actionId", "use");
        assertEquals(200, featureHttp(cookie(), action).statusCode());
        ObjectNode message = (ObjectNode) dmMessages.stream().filter(m -> m.has("actionBenefits")).findFirst().orElseThrow().deepCopy();
        ObjectNode recovered = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "ally"));
        ((ObjectNode) recovered.path("hp")).put("on", 3);
        recovered.put("featureRevision", recovered.path("featureRevision").asLong() + 1);
        ((ObjectNode) message.path("actionBenefits")).withArray("claimedBy").add("ally-player");
        ObjectNode journal = MAPPER.createObjectNode();
        journal.set("ally", recovered);
        journal.set("$roll", message);
        Path journalFile = temp.resolve("campaigns").resolve(campaign.getId()).resolve("sheet-transfer.json");
        java.nio.file.Files.writeString(journalFile, journal.toString());
        assertEquals(400, featureHttp(allyCookie, benefitRequest("ally", message, "heal")).statusCode());
        assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "ally")).path("hp").path("on").asInt());
        assertTrue(java.nio.file.Files.notExists(journalFile));
        assertTrue(store.historyTail(campaign.getId(), Integer.MAX_VALUE).stream().anyMatch(m -> m.equals(message)));
    }

    // ---- K4: the converted (v2) Troubadour songs over the real host path, against v1's song tests above ----

    /** A v2 song claim batch the claimant's sheet sends for the claim rule {@code benefit} of the song source {@code key}. */
    private ObjectNode songClaim(JsonNode message, String caster, String key, String song, String benefit, String label,
            String claimant, String track, String operation, int before, int after) {
        String source = "claim:" + caster + ":" + key;
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", claimant).put("rule", benefit).put("label", label);
        request.putObject("source").put("key", source).put("name", song);
        request.putObject("sources").putObject(source).putNull("expected").put("kind", "feature").put("name", song);
        trackChange(request, claimant, track, operation, 1, before, after);
        request.withArray("reports").addObject().put("title", label).putArray("lines").add((operation.equals("clear") ? "cleared 1 " : "gained 1 ")
                + (track.equals("hp") ? "HP" : "Hope"));
        request.putObject("claim").put("benefit", benefit).putObject("message").put("id", message.path("id").asLong()).put("ts", message.path("ts").asLong());
        return request;
    }

    /** The bard's v2 song invitation: the song's own benefit for the bard (a cleared HP or a gained Hope) and the use of its counter. */
    private ObjectNode songInvite(String key, String song, String track, String operation, int before, int after, int used, int max) throws Exception {
        ObjectNode request = inviting(v2ClaimBatch("bard", key, song, "feature", "action-use"), song, key, "action-use");
        request.withArray("operations").addObject().put("type", "use").put("source", key).put("counter", "source")
                .put("used", used).put("max", max).put("per", "longRest");
        trackChange(request, "bard", track, operation, 1, before, after);
        // The batch names the source's saved state (the first use leaves a counter), as the sheet's own batch does.
        JsonNode saved = savedSheet("bard").path("automationState").path("sources").path(key);
        if (!saved.isMissingNode()) ((ObjectNode) request.path("sources").path(key)).set("expected", saved.deepCopy());
        return request;
    }

    /** The Troubadour's songs as v2 stored copies (the live catalog), keyed by instance. */
    private ObjectNode v2Troubadour() throws Exception {
        ObjectNode bard = bardSheet("Troubadour");
        for (JsonNode feature : bard.path("features"))
            switch (feature.path("name").asText()) {
                case "Relaxing Song" -> ((ObjectNode) feature).put("instanceId", "song-relaxing");
                case "Heartbreaking Song" -> ((ObjectNode) feature).put("instanceId", "song-heartbreaking");
                case "Epic Song" -> ((ObjectNode) feature).put("instanceId", "song-epic");
                default -> { }
            }
        for (JsonNode feature : bard.path("features"))
            if (feature.path("name").asText().endsWith("Song"))
                assertTrue(feature.path("automation").has("rules"), "the live " + feature.path("name").asText() + " is v2");
        return bard;
    }

    @Test
    void v2SongsApplyOwnerBenefitsAndPersistOneClaimPerPlayerLikeV1() throws Exception {
        String allyCookie = allyCookie("ally-player");
        campaign.getActors().add(Campaign.Actor.builder().id("bard").name("Bard").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("ally-player").build());
        campaign.getActors().add(Campaign.Actor.builder().id("second").name("Second").ownerId("ally-player").build());
        store.saveSheet(campaign.getId(), "bard", v2Troubadour().toString());
        store.saveSheet(campaign.getId(), "ally", communitySheet("Seaborne").toString());
        store.saveSheet(campaign.getId(), "second", communitySheet("Seaborne").toString());
        String cookie = cookie();
        // Virtuoso (the v2 Troubadour specialization) allows a second use of each song, as the v1 song test does.
        for (int use = 0; use < 2; use++) {
            var invited = automationBatchHttp(cookie, songInvite("song-relaxing", "Relaxing Song", "hp", "clear", 4 - use, 3 - use, use + 1, 2));
            assertEquals(200, invited.statusCode(), invited.body());
            JsonNode report = lastInvitation();
            JsonNode option = report.path("actionBenefits").path("options").path(0);
            assertEquals("action-use-claim-heal", option.path("rule").asText());
            assertEquals("Within Close range: clear 1 HP", option.path("label").asText());
            assertEquals("claim:bard:song-relaxing", option.path("source").asText());
            assertEquals(3 - use, savedSheet("bard").path("hp").path("on").asInt());
            ObjectNode claim = songClaim(report, "bard", "song-relaxing", "Relaxing Song", "action-use-claim-heal",
                    "Within Close range: clear 1 HP", "ally", "hp", "clear", 4 - use, 3 - use);
            var claimed = automationBatchHttp(allyCookie, claim);
            assertEquals(200, claimed.statusCode(), claimed.body());
            assertEquals(3 - use, savedSheet("ally").path("hp").path("on").asInt());
            // One claim per player: the player's other character is refused, and so is the song's owner.
            assertEquals(409, automationBatchHttp(allyCookie, songClaim(report, "bard", "song-relaxing", "Relaxing Song", "action-use-claim-heal",
                    "Within Close range: clear 1 HP", "second", "hp", "clear", 4, 3)).statusCode());
            assertNotEquals(200, automationBatchHttp(cookie, songClaim(report, "bard", "song-relaxing", "Relaxing Song", "action-use-claim-heal",
                    "Within Close range: clear 1 HP", "bard", "hp", "clear", 3 - use, 2 - use)).statusCode());
            assertEquals(4, savedSheet("second").path("hp").path("on").asInt());
            long id = report.path("id").asLong();
            assertTrue(store.historyTail(campaign.getId(), Integer.MAX_VALUE).stream().anyMatch(entry -> entry.path("id").asLong() == id
                    && "ally-player".equals(entry.path("actionBenefits").path("claimedBy").path(0).asText())));
        }
        var heartbreaking = automationBatchHttp(cookie, songInvite("song-heartbreaking", "Heartbreaking Song", "hope", "gain", 5, 6, 1, 2));
        assertEquals(200, heartbreaking.statusCode(), heartbreaking.body());
        JsonNode song = lastInvitation();
        assertEquals("action-use-claim-hope", song.path("actionBenefits").path("options").path(0).path("rule").asText());
        assertEquals(6, savedSheet("bard").path("hope").path("on").asInt());
        var hope = automationBatchHttp(allyCookie, songClaim(song, "bard", "song-heartbreaking", "Heartbreaking Song", "action-use-claim-hope",
                "Within Close range: gain 1 Hope", "ally", "hope", "gain", 5, 6));
        assertEquals(200, hope.statusCode(), hope.body());
        assertEquals(6, savedSheet("ally").path("hope").path("on").asInt());
    }

    @Test
    void interruptedV2SongClaimRecoversTheSheetAndMarkerBeforeRetrying() throws Exception {
        String allyCookie = allyCookie("ally-player");
        campaign.getActors().add(Campaign.Actor.builder().id("bard").name("Bard").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("ally-player").build());
        store.saveSheet(campaign.getId(), "bard", v2Troubadour().toString());
        store.saveSheet(campaign.getId(), "ally", communitySheet("Seaborne").toString());
        assertEquals(200, automationBatchHttp(cookie(), songInvite("song-relaxing", "Relaxing Song", "hp", "clear", 4, 3, 1, 2)).statusCode());
        ObjectNode message = (ObjectNode) lastInvitation().deepCopy();
        ObjectNode recovered = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "ally"));
        ((ObjectNode) recovered.path("hp")).put("on", 3);
        recovered.put("featureRevision", recovered.path("featureRevision").asLong() + 1);
        ((ObjectNode) message.path("actionBenefits")).withArray("claimedBy").add("ally-player");
        ObjectNode journal = MAPPER.createObjectNode();
        journal.set("ally", recovered);
        journal.set("$roll", message);
        Path journalFile = temp.resolve("campaigns").resolve(campaign.getId()).resolve("sheet-transfer.json");
        java.nio.file.Files.writeString(journalFile, journal.toString());
        assertEquals(409, automationBatchHttp(allyCookie, songClaim(message, "bard", "song-relaxing", "Relaxing Song", "action-use-claim-heal",
                "Within Close range: clear 1 HP", "ally", "hp", "clear", 4, 3)).statusCode());
        assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "ally")).path("hp").path("on").asInt());
        assertTrue(java.nio.file.Files.notExists(journalFile));
        assertTrue(store.historyTail(campaign.getId(), Integer.MAX_VALUE).stream().anyMatch(m -> m.equals(message)));
    }

    // ---- G3b2: v2 chat claims over the real host path, against v1's claim path ----
    // The claim batches are the ones the claimant's sheet sends for the converted claim rules (g3b2-claims.json, produced and
    // checked by web/src/daggerheart/g3b2-claims.test.ts); only the report's message identity and the claimant are filled in.

    private JsonNode g3b2Fixture() throws Exception {
        return MAPPER.readTree(getClass().getResourceAsStream("/daggerheart/automation-v2/g3b2-claims.json"));
    }

    private JsonNode g3b2Converted(String id) throws Exception {
        for (JsonNode entry : g3b2Fixture().path("converted")) if (id.equals(entry.path("id").asText())) return entry.path("automation");
        throw new AssertionError(id);
    }

    private JsonNode g3b2Claim(String name) throws Exception {
        for (JsonNode item : g3b2Fixture().path("claims")) if (name.equals(item.path("name").asText())) return item;
        throw new AssertionError(name);
    }

    /** The fixture's claim batch of case {@code name} for the report {@code message}, sent by {@code claimant}. */
    private ObjectNode fixtureClaim(String name, JsonNode message, String claimant) throws Exception {
        String text = g3b2Claim(name).path("batch").toString();
        if (!"ally".equals(claimant)) text = text.replace("\"ally\"", "\"" + claimant + "\"");
        ObjectNode batch = (ObjectNode) MAPPER.readTree(text);
        batch.remove("requestId");
        ((ObjectNode) batch.path("claim").path("message")).put("id", message.path("id").asLong()).put("ts", message.path("ts").asLong());
        return batch;
    }

    /** The claimant sheet of fixture case {@code name}: the tracks (and effects) its claim batch was produced from. */
    private String fixtureClaimant(String name) throws Exception {
        JsonNode item = g3b2Claim(name);
        JsonNode values = item.path("claimant");
        ObjectNode sheet = claimSheet(values.path("hope").asInt(), values.path("stress").asInt(), values.path("hp").asInt());
        if (item.has("effects")) sheet.set("effects", item.path("effects").deepCopy());
        return sheet.toString();
    }

    private JsonNode catalogEntry(String file, String id) throws Exception {
        for (JsonNode entry : MAPPER.readTree(catalogs.resolve(file).toFile()).path("entries"))
            if (id.equals(entry.path("id").asText())) return entry;
        throw new AssertionError(id);
    }

    private static ObjectNode claimSheet(int hope, int stress, int hp) {
        ObjectNode sheet = MAPPER.createObjectNode().put("level", 1);
        sheet.putObject("hope").put("on", hope).put("slots", 6);
        sheet.putObject("hp").put("on", hp).put("slots", 6);
        sheet.putObject("stress").put("on", stress).put("slots", 6);
        sheet.putObject("armorTrack").put("on", 0).put("slots", 6);
        sheet.putObject("usage");
        sheet.putObject("resources");
        for (String field : List.of("effects", "features", "heritage", "loadout", "vault", "inventory")) sheet.putArray(field);
        return sheet;
    }

    /** A v2 batch of the inviting source {@code key} (no saved state); the inviting run's operations are filled in by the test. */
    private static ObjectNode v2ClaimBatch(String actorId, String key, String name, String kind, String rule) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", actorId).put("rule", rule).put("label", name);
        request.putObject("source").put("key", key).put("name", name);
        request.putObject("sources").putObject(key).putNull("expected").put("kind", kind).put("name", name);
        request.putArray("operations");
        request.putArray("reports");
        return request;
    }

    private static void trackChange(ObjectNode request, String actor, String track, String operation, int amount, int before, int after) {
        ObjectNode change = request.withArray("operations").addObject().put("type", "change");
        change.putObject("resource").putObject("resource").put("actor", actor).put("track", track);
        change.put("operation", operation).put("requested", amount).put("amount", amount).put("before", before).put("after", after);
    }

    private static void sourceUse(ObjectNode request, String key, String per) {
        request.withArray("operations").addObject().put("type", "use").put("source", key).put("counter", "source")
                .put("used", 1).put("max", 1).put("per", per);
    }

    /** The inviting run's report (task G3b2): the host attaches the rule's claims to it. */
    private static ObjectNode inviting(ObjectNode request, String title, String key, String rule) {
        ObjectNode report = request.withArray("reports").addObject().put("title", title);
        report.putArray("lines");
        report.putObject("invite").put("rule", rule).put("source", key);
        return request;
    }

    private JsonNode lastInvitation() {
        return dmMessages.stream().filter(m -> m.path("actionBenefits").isObject()).toList().getLast();
    }

    private JsonNode savedSheet(String id) throws Exception {
        return MAPPER.readTree(store.loadSheet(campaign.getId(), id));
    }

    private static boolean containsText(JsonNode values, String text) {
        for (JsonNode value : values) if (text.equals(value.asText())) return true;
        return false;
    }

    private static long seedWhere(java.util.function.Predicate<java.util.Random> test) {
        long seed = 0;
        while (!test.test(new java.util.Random(seed))) seed++;
        return seed;
    }

    /** The same claimant claims the same benefit through v1's claim request and through the v2 claim batch; the sheets agree. */
    @Test
    void v2ClaimsOfRousingStrikeHealingFieldAndBottledSongMatchV1sClaims() throws Exception {
        String allyCookie = allyCookie("ally-player");
        String cookie = cookie();
        campaign.getActors().add(Campaign.Actor.builder().id("v1caster").name("Old Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("caster").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("ally-player").build());
        ObjectNode v1Caster = claimSheet(2, 3, 3);
        v1Caster.withArray("loadout").add(catalogEntry("domain-cards.json", "rousing-strike").deepCopy());
        v1Caster.withArray("loadout").add(catalogEntry("domain-cards.json", "healing-field").deepCopy());
        v1Caster.withArray("inventory").add(((ObjectNode) catalogEntry("consumables.json", "bottled-song").deepCopy()).put("qty", 1));
        ObjectNode caster = claimSheet(2, 3, 3);
        caster.withArray("loadout").addObject().put("instanceId", "rousing-v2").put("name", "Rousing Strike")
                .set("automation", g3b2Converted("rousing-strike").deepCopy());
        caster.withArray("loadout").addObject().put("instanceId", "field-v2").put("name", "Healing Field")
                .set("automation", g3b2Converted("healing-field").deepCopy());
        caster.withArray("inventory").addObject().put("instanceId", "song-v2").put("name", "Bottled Song").put("qty", 1)
                .set("automation", g3b2Converted("bottled-song").deepCopy());
        compendiumDir = null;
        store.saveSheet(campaign.getId(), "v1caster", v1Caster.toString());
        store.saveSheet(campaign.getId(), "caster", caster.toString());
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            long critical = seedWhere(random -> random.nextInt(12) == random.nextInt(12));
            int face = g3b2Claim("rousing-strike").path("die").asInt();
            long d4 = seedWhere(random -> random.nextInt(4) + 1 == face);
            ObjectNode attack = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality").put("expression", "2d12")
                    .put("source", "action,attack");
            for (String name : List.of("rousing-strike", "healing-field", "bottled-song")) {
                // v1: the host runs the action (or the roll trigger on a critical attack), then applies the claimed benefit.
                store.saveSheet(campaign.getId(), "ally", fixtureClaimant(name));
                ObjectNode v1Action = MAPPER.createObjectNode().put("actorId", "v1caster");
                switch (name) {
                    case "rousing-strike" -> {
                        diceSeed(critical);
                        ws.sendText(attack.deepCopy().put("actorId", "v1caster").toString(), true).join();
                        JsonNode roll = inbox.next("roll");
                        v1Action.put("key", "card:Rousing Strike").put("actionId", "use").putObject("roll")
                                .put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
                    }
                    case "healing-field" -> v1Action.put("key", "card:Healing Field").put("actionId", "base");
                    default -> v1Action.put("key", "item:Bottled Song").put("actionId", "use");
                }
                var used = featureHttp(cookie, v1Action);
                assertEquals(200, used.statusCode(), name + ": " + used.body());
                JsonNode v1Report = lastInvitation();
                // The v2 claim rule <inviting rule>-claim-<benefit id> is v1's benefit of that ID.
                String option = g3b2Claim(name).path("option").asText();
                String v1Option = option.substring(option.lastIndexOf("-claim-") + "-claim-".length());
                diceSeed(d4);
                var v1Claimed = featureHttp(allyCookie, benefitRequest("ally", v1Report, v1Option));
                assertEquals(200, v1Claimed.statusCode(), name + ": " + v1Claimed.body());
                JsonNode v1Ally = savedSheet("ally");

                // v2: the sheet's batch names the inviting rule; the claimant's sheet sends the claim batch of the converted rule.
                store.saveSheet(campaign.getId(), "ally", fixtureClaimant(name));
                ObjectNode invite = switch (name) {
                    case "rousing-strike" -> {
                        diceSeed(critical);
                        ws.sendText(attack.deepCopy().put("actorId", "caster").toString(), true).join();
                        JsonNode roll = inbox.next("roll");
                        ObjectNode batch = inviting(v2ClaimBatch("caster", "rousing-v2", "Rousing Strike", "card", "trigger-use"),
                                "Rousing Strike", "rousing-v2", "trigger-use");
                        ObjectNode reference = batch.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
                        reference.set("rolls", roll.path("rolls").deepCopy());
                        reference.set("total", roll.path("total").deepCopy());
                        sourceUse(batch, "rousing-v2", "rest");
                        yield batch;
                    }
                    case "healing-field" -> {
                        ObjectNode batch = inviting(v2ClaimBatch("caster", "field-v2", "Healing Field", "card", "action-base"),
                                "Healing Field", "field-v2", "action-base");
                        sourceUse(batch, "field-v2", "longRest");
                        trackChange(batch, "caster", "hp", "clear", 1, 3, 2);
                        yield batch;
                    }
                    default -> {
                        // The last bottle: its row leaves the sheet in this batch (G3d), and the claim must still work, as v1's.
                        ObjectNode batch = inviting(v2ClaimBatch("caster", "song-v2", "Bottled Song", "item", "action-use"),
                                "Open the bottle", "song-v2", "action-use");
                        trackChange(batch, "caster", "stress", "clear", 1, 3, 2);
                        batch.withArray("operations").addObject().put("type", "consumeItem").put("source", "song-v2")
                                .put("amount", 1).put("before", 1).put("after", 0);
                        yield batch;
                    }
                };
                var invited = automationBatchHttp(cookie, invite);
                assertEquals(200, invited.statusCode(), name + ": " + invited.body());
                JsonNode report = lastInvitation();
                assertEquals(v1Report.path("actionBenefits").path("actorIds"), report.path("actionBenefits").path("actorIds"), name);
                List<String> v1Labels = new ArrayList<>(), v2Labels = new ArrayList<>();
                v1Report.path("actionBenefits").path("options").forEach(item -> v1Labels.add(item.path("label").asText()));
                report.path("actionBenefits").path("options").forEach(item -> v2Labels.add(item.path("label").asText()));
                assertEquals(v1Labels, v2Labels, name);
                if (name.equals("bottled-song"))
                    assertFalse(savedSheet("caster").path("inventory").toString().contains("song-v2"), "the last bottle is used up");
                var claimed = automationBatchHttp(allyCookie, fixtureClaim(name, report, "ally"));
                assertEquals(200, claimed.statusCode(), name + ": " + claimed.body());
                JsonNode v2Ally = savedSheet("ally");
                for (String track : List.of("hope", "stress", "hp"))
                    assertEquals(v1Ally.path(track).path("on"), v2Ally.path(track).path("on"), name + " " + track);
            }
        } finally { ws.abort(); }
    }

    // ---- G3c: Share the Burden. v1's claimActionBenefit moves the claimant's Stress to the caster and gains the caster's Hope; the
    // v2 claim rule does the same through a claim batch that also changes the inviting character (g3c-transfer.json, produced and
    // checked by web/src/daggerheart/g3c-transfer.test.ts).

    private JsonNode g3cFixture() throws Exception {
        return MAPPER.readTree(getClass().getResourceAsStream("/daggerheart/automation-v2/g3c-transfer.json"));
    }

    /** A caster sheet holding Share the Burden (v1's catalog card, or the converted v2 automation) with the case's tracks. */
    private ObjectNode burdenCaster(JsonNode item, boolean v2) throws Exception {
        ObjectNode caster = claimSheet(item.path("caster").path("hope").path("current").asInt(), item.path("caster").path("stress").path("marked").asInt(), 0);
        if (v2) caster.withArray("loadout").addObject().put("instanceId", "burden-v2").put("name", "Share the Burden")
                .set("automation", g3cFixture().path("converted").path("automation").deepCopy());
        else caster.withArray("loadout").add(catalogEntry("domain-cards.json", "share-the-burden").deepCopy());
        return caster;
    }

    private ObjectNode burdenClaim(JsonNode item, JsonNode report, String claimant) {
        ObjectNode batch = (ObjectNode) item.path("batch").deepCopy();
        batch.remove("requestId");
        ((ObjectNode) batch.path("claim").path("message")).put("id", report.path("id").asLong()).put("ts", report.path("ts").asLong());
        return "ally".equals(claimant) ? batch : (ObjectNode) uncheckedTree(batch.toString().replace("\"ally\"", "\"" + claimant + "\""));
    }

    private static JsonNode uncheckedTree(String text) {
        try { return MAPPER.readTree(text); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    private ObjectNode burdenInvitation() {
        ObjectNode batch = inviting(v2ClaimBatch("caster", "burden-v2", "Share the Burden", "card", "action-use"), "Share the Burden", "burden-v2", "action-use");
        sourceUse(batch, "burden-v2", "rest");
        return batch;
    }

    @Test
    void v2ShareTheBurdenMatchesV1sStressTransferAndOnlyOneClaimantGetsIt() throws Exception {
        String allyCookie = allyCookie("ally-player");
        String thirdCookie = allyCookie("third-player");
        String cookie = cookie();
        campaign.getActors().add(Campaign.Actor.builder().id("v1caster").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("caster").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("ally-player").build());
        campaign.getActors().add(Campaign.Actor.builder().id("third").name("Third").ownerId("third-player").build());
        compendiumDir = null;
        for (JsonNode item : g3cFixture().path("cases")) {
            String name = item.path("name").asText();
            int amount = item.path("amount").asInt();
            ObjectNode claimant = claimSheet(item.path("claimant").path("hope").asInt(), item.path("claimant").path("stress").asInt(), 0);
            store.saveSheet(campaign.getId(), "v1caster", burdenCaster(item, false).toString());
            store.saveSheet(campaign.getId(), "ally", claimant.toString());
            store.saveSheet(campaign.getId(), "third", claimant.toString());
            // v1: the host runs the action, then applies the claimed transfer to both sheets.
            assertEquals(200, featureHttp(cookie, MAPPER.createObjectNode().put("actorId", "v1caster").put("key", "card:Share the Burden").put("actionId", "use")).statusCode(), name);
            JsonNode v1Report = lastInvitation();
            var v1Claimed = featureHttp(allyCookie, benefitRequest("ally", v1Report, "transfer").put("amount", amount));
            assertEquals(200, v1Claimed.statusCode(), name + ": " + v1Claimed.body());
            JsonNode v1Ally = savedSheet("ally"), v1Caster = savedSheet("v1caster");
            String v1Line = dmMessages.stream().map(m -> m.path("text").asText()).filter(text -> text.contains("Transferred ")).reduce((a, b) -> b).orElseThrow();

            // v2: the sheet's batch invites with the rule; the host attaches the claim and the caster's tracks as the report posted them.
            store.saveSheet(campaign.getId(), "caster", burdenCaster(item, true).toString());
            store.saveSheet(campaign.getId(), "ally", claimant.toString());
            assertEquals(200, automationBatchHttp(cookie, burdenInvitation()).statusCode(), name);
            JsonNode report = lastInvitation();
            JsonNode claims = report.path("actionBenefits");
            assertEquals(v1Report.path("actionBenefits").path("actorIds"), claims.path("actorIds"), name);
            assertEquals(v1Report.path("actionBenefits").path("options").path(0).path("label"), claims.path("options").path(0).path("label"), name);
            assertTrue(claims.path("options").path(0).path("exclusiveClaim").asBoolean(), name);
            assertEquals("caster", claims.path("sourceActor").path("id").asText());
            assertEquals(item.path("caster").path("stress"), claims.path("sourceActor").path("tracks").path("stress"), name);
            assertEquals(item.path("caster").path("hope"), claims.path("sourceActor").path("tracks").path("hope"), name);
            var claimed = automationBatchHttp(allyCookie, burdenClaim(item, report, "ally"));
            assertEquals(200, claimed.statusCode(), name + ": " + claimed.body());
            JsonNode v2Ally = savedSheet("ally"), v2Caster = savedSheet("caster");
            for (String track : List.of("hope", "stress", "hp")) {
                assertEquals(v1Ally.path(track).path("on"), v2Ally.path(track).path("on"), name + " claimant " + track);
                assertEquals(v1Caster.path(track).path("on"), v2Caster.path(track).path("on"), name + " caster " + track);
            }
            // The report says what v1's does: the Stress moved and the Hope the caster actually gained.
            assertTrue(dmMessages.stream().anyMatch(m -> m.path("text").asText().contains(v1Line.substring(v1Line.indexOf("Transferred ")).lines().findFirst().orElseThrow())), name);
            long id = report.path("id").asLong();
            assertTrue(store.historyTail(campaign.getId(), Integer.MAX_VALUE).stream().anyMatch(entry -> entry.path("id").asLong() == id
                    && "ally-player".equals(entry.path("actionBenefits").path("claimedBy").path(0).asText())), name);
            // Exclusive, as v1: the first claim closes it, with v1's message, and nothing of the second claimant's changes.
            var closed = automationBatchHttp(thirdCookie, burdenClaim(item, report, "third"));
            assertEquals(409, closed.statusCode(), name);
            assertTrue(closed.body().contains("Another ally has already accepted this action."), closed.body());
            assertEquals(item.path("claimant").path("stress").asInt(), savedSheet("third").path("stress").path("on").asInt(), name);
            assertEquals(v2Caster, savedSheet("caster"), name);
        }
    }

    @Test
    void v2ShareTheBurdenAppliesToTheCastersLiveSheetAndRefusesWhatNoLongerFits() throws Exception {
        String allyCookie = allyCookie("ally-player");
        String cookie = cookie();
        campaign.getActors().add(Campaign.Actor.builder().id("caster").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("ally-player").build());
        compendiumDir = null;
        JsonNode item = g3cFixture().path("cases").path(0);
        store.saveSheet(campaign.getId(), "caster", burdenCaster(item, true).toString());
        store.saveSheet(campaign.getId(), "ally", claimSheet(2, 3, 0).toString());
        assertEquals(200, automationBatchHttp(cookie, burdenInvitation()).statusCode());
        JsonNode report = lastInvitation();

        // The caster marked more Stress since the report (4 -> 5 of 6): 2 no longer fit, so the claim is refused before it changes
        // anything, as v1's host refuses an amount above the caster's free slots, and the claim stays open.
        ObjectNode caster = (ObjectNode) savedSheet("caster");
        caster.withObject("/stress").put("on", 5);
        store.saveSheet(campaign.getId(), "caster", caster.toString());
        var tooMuch = automationBatchHttp(allyCookie, burdenClaim(item, report, "ally"));
        assertEquals(409, tooMuch.statusCode(), tooMuch.body());
        assertEquals(3, savedSheet("ally").path("stress").path("on").asInt());
        assertEquals(5, savedSheet("caster").path("stress").path("on").asInt());
        assertEquals(0, store.historyTail(campaign.getId(), Integer.MAX_VALUE).stream().filter(entry -> entry.path("id").asLong() == report.path("id").asLong())
                .findFirst().orElseThrow().path("actionBenefits").path("claimedBy").size());

        // The caster spent its Hope and cleared 2 Stress: the claim, staged from the report's tracks, applies to the live ones.
        caster.withObject("/stress").put("on", 2);
        caster.withObject("/hope").put("on", 0);
        store.saveSheet(campaign.getId(), "caster", caster.toString());
        var applied = automationBatchHttp(allyCookie, burdenClaim(item, report, "ally"));
        assertEquals(200, applied.statusCode(), applied.body());
        assertEquals(1, savedSheet("ally").path("stress").path("on").asInt());
        assertEquals(4, savedSheet("caster").path("stress").path("on").asInt());
        assertEquals(2, savedSheet("caster").path("hope").path("on").asInt());
    }

    @Test
    void v2ShareTheBurdenReportsTheHopeTheCasterReallyGainedAndRefusesWhatV1Refuses() throws Exception {
        String allyCookie = allyCookie("ally-player");
        String cookie = cookie();
        campaign.getActors().add(Campaign.Actor.builder().id("caster").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("ally-player").build());
        compendiumDir = null;
        // The report is posted at Hope 5/6 (the claim is staged to gain 1); the caster then spends it all, so 2 are gained.
        JsonNode item = g3cFixture().path("cases").path(1);
        store.saveSheet(campaign.getId(), "caster", burdenCaster(item, true).toString());
        store.saveSheet(campaign.getId(), "ally", claimSheet(2, 3, 0).toString());
        assertEquals(200, automationBatchHttp(cookie, burdenInvitation()).statusCode());
        JsonNode report = lastInvitation();
        ObjectNode caster = (ObjectNode) savedSheet("caster");
        caster.withObject("/hope").put("on", 0);
        store.saveSheet(campaign.getId(), "caster", caster.toString());
        var applied = automationBatchHttp(allyCookie, burdenClaim(item, report, "ally"));
        assertEquals(200, applied.statusCode(), applied.body());
        assertEquals(2, savedSheet("caster").path("hope").path("on").asInt());
        JsonNode said = dmMessages.stream().filter(m -> m.path("text").asText().contains("Transferred 2 Stress")).reduce((a, b) -> b).orElseThrow();
        assertTrue(said.path("text").asText().contains("Caster gained 2 Hope."), said.path("text").asText());
        assertTrue(said.path("text").asText().contains("Caster: gained 2 Hope"), said.path("text").asText());
        assertFalse(said.path("text").asText().contains("gained 1 Hope"), said.path("text").asText());
    }

    @Test
    void v2ShareTheBurdenCannotBeClaimedByTheCasterItselfOrOfADisabledCaster() throws Exception {
        String allyCookie = allyCookie("ally-player");
        String cookie = cookie();
        campaign.getActors().add(Campaign.Actor.builder().id("caster").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("ally-player").build());
        compendiumDir = null;
        JsonNode item = g3cFixture().path("cases").path(0);
        ObjectNode casterSheet = burdenCaster(item, true);
        // The caster's own player may claim (allowSourceOwner), so v1's refusal of a transfer to oneself is what stops it.
        ((ObjectNode) casterSheet.path("loadout").path(0).path("automation").path("rules").path(1).path("invite")).put("allowSourceOwner", true);
        casterSheet.withObject("/stress").put("on", 4);
        store.saveSheet(campaign.getId(), "caster", casterSheet.toString());
        store.saveSheet(campaign.getId(), "ally", claimSheet(2, 3, 0).toString());
        assertEquals(200, automationBatchHttp(cookie, burdenInvitation()).statusCode());
        JsonNode report = lastInvitation();
        var self = automationBatchHttp(cookie, burdenClaim(item, report, "caster"));
        assertEquals(409, self.statusCode(), self.body());
        assertTrue(self.body().contains("Choose another willing creature to transfer Stress."), self.body());
        assertEquals(4, savedSheet("caster").path("stress").path("on").asInt());
        assertEquals(1, savedSheet("caster").path("hope").path("on").asInt());
        // A disabled caster is v1's "source actor is disabled" refusal, not a missing workflow target.
        campaign.actor("caster").setDisabled(true);
        var disabled = automationBatchHttp(allyCookie, burdenClaim(item, report, "ally"));
        assertEquals(409, disabled.statusCode(), disabled.body());
        assertTrue(disabled.body().contains("The source actor is disabled or no longer available."), disabled.body());
        assertEquals(3, savedSheet("ally").path("stress").path("on").asInt());
    }

    @Test
    void v2ShareTheBurdenClaimsChangeOnlyTheClaimantAndTheCaster() throws Exception {
        String allyCookie = allyCookie("ally-player");
        String cookie = cookie();
        campaign.getActors().add(Campaign.Actor.builder().id("caster").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("ally-player").build());
        campaign.getActors().add(Campaign.Actor.builder().id("third").name("Third").ownerId(playerId()).build());
        compendiumDir = null;
        JsonNode item = g3cFixture().path("cases").path(0);
        store.saveSheet(campaign.getId(), "caster", burdenCaster(item, true).toString());
        store.saveSheet(campaign.getId(), "ally", claimSheet(2, 3, 0).toString());
        store.saveSheet(campaign.getId(), "third", claimSheet(2, 3, 0).toString());
        assertEquals(200, automationBatchHttp(cookie, burdenInvitation()).statusCode());
        JsonNode report = lastInvitation();
        // Another character's Stress is not the inviting character's: pointing the caster's changes elsewhere is refused.
        ObjectNode elsewhere = burdenClaim(item, report, "ally");
        ((ObjectNode) elsewhere.path("operations").path(1).path("resource").path("resource")).put("actor", "third");
        assertEquals(403, automationBatchHttp(allyCookie, elsewhere).statusCode());
        // The inviting character's Stress is only marked and its Hope only gained: a clear is not a claim's.
        ObjectNode cleared = burdenClaim(item, report, "ally");
        cleared.withArray("operations").insert(0, MAPPER.readTree(cleared.path("operations").path(1).toString()));
        ((ObjectNode) cleared.path("operations").path(0)).put("operation", "clear");
        assertEquals(403, automationBatchHttp(allyCookie, cleared).statusCode());
        assertEquals(3, savedSheet("ally").path("stress").path("on").asInt());
        assertEquals(4, savedSheet("caster").path("stress").path("on").asInt());
        assertEquals(3, savedSheet("third").path("stress").path("on").asInt());
    }

    @Test
    void v2ChatClaimMatchesV1BattleCryAndAllowsOneClaimPerPlayer() throws Exception {
        String allyCookie = allyCookie("ally-player");
        String thirdCookie = allyCookie("third-player");
        String cookie = cookie();
        campaign.getActors().add(Campaign.Actor.builder().id("v1caster").name("Old Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("caster").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("ally-player").build());
        campaign.getActors().add(Campaign.Actor.builder().id("second").name("Second").ownerId("ally-player").build());
        campaign.getActors().add(Campaign.Actor.builder().id("third").name("Third").ownerId("third-player").build());
        ObjectNode v1Caster = claimSheet(2, 3, 3);
        v1Caster.withArray("loadout").add(catalogEntry("domain-cards.json", "battle-cry").deepCopy());
        ObjectNode caster = claimSheet(2, 3, 3);
        caster.withArray("loadout").addObject().put("instanceId", "cry-v2").put("name", "Battle Cry")
                .set("automation", g3b2Converted("battle-cry").deepCopy());
        compendiumDir = null;
        store.saveSheet(campaign.getId(), "v1caster", v1Caster.toString());
        store.saveSheet(campaign.getId(), "caster", caster.toString());
        store.saveSheet(campaign.getId(), "ally", fixtureClaimant("battle-cry"));
        store.saveSheet(campaign.getId(), "second", fixtureClaimant("battle-cry"));
        store.saveSheet(campaign.getId(), "third", fixtureClaimant("battle-cry-full"));

        // v1: the host runs Battle Cry, then applies the claimed benefit to the claimant.
        assertEquals(200, featureHttp(cookie, MAPPER.createObjectNode().put("actorId", "v1caster").put("key", "card:Battle Cry").put("actionId", "use")).statusCode());
        JsonNode v1Report = lastInvitation();
        assertEquals(200, featureHttp(allyCookie, benefitRequest("ally", v1Report, "battle-cry")).statusCode());
        JsonNode v1Ally = savedSheet("ally");
        store.saveSheet(campaign.getId(), "ally", fixtureClaimant("battle-cry"));

        // v2: the host attaches the inviting rule's claim rules in v1's wire shape, keyed by the inviting character.
        ObjectNode invite = inviting(v2ClaimBatch("caster", "cry-v2", "Battle Cry", "card", "action-use"), "Battle Cry", "cry-v2", "action-use");
        sourceUse(invite, "cry-v2", "longRest");
        var invited = automationBatchHttp(cookie, invite);
        assertEquals(200, invited.statusCode(), invited.body());
        JsonNode report = lastInvitation();
        JsonNode claims = report.path("actionBenefits");
        assertEquals(v1Report.path("actionBenefits").path("actorIds"), claims.path("actorIds"));
        JsonNode option = claims.path("options").path(0);
        assertEquals("action-use-claim-battle-cry", option.path("id").asText());
        assertEquals(v1Report.path("actionBenefits").path("options").path(0).path("label"), option.path("label"));
        assertEquals("claim:caster:cry-v2", option.path("source").asText());
        assertEquals("action-use-claim-battle-cry", option.path("rule").asText());
        assertFalse(option.has("$source"));
        assertEquals("card", claims.path("sources").path("claim:caster:cry-v2").path("kind").asText());
        assertEquals("action-use-claim-battle-cry", claims.path("sources").path("claim:caster:cry-v2").path("automation").path("rules").path(0).path("id").asText());

        // The claim batch of the converted rule; the host checks the claim and records it with the commit.
        var claimed = automationBatchHttp(allyCookie, fixtureClaim("battle-cry", report, "ally"));
        assertEquals(200, claimed.statusCode(), claimed.body());
        JsonNode v2Ally = savedSheet("ally");
        assertEquals(v1Ally.path("hope"), v2Ally.path("hope"));
        assertEquals(v1Ally.path("stress"), v2Ally.path("stress"));
        long id = report.path("id").asLong();
        assertTrue(store.historyTail(campaign.getId(), Integer.MAX_VALUE).stream().anyMatch(entry -> entry.path("id").asLong() == id
                && "ally-player".equals(entry.path("actionBenefits").path("claimedBy").path(0).asText())));

        // One claim per player, as v1: the player's other character cannot claim again.
        var repeated = automationBatchHttp(allyCookie, fixtureClaim("battle-cry", report, "second"));
        assertEquals(409, repeated.statusCode());
        assertTrue(repeated.body().contains("You already claimed a benefit from this performance."), repeated.body());
        assertEquals(3, savedSheet("second").path("stress").path("on").asInt());
        // v1's claim request cannot take a v2 benefit.
        assertEquals(400, featureHttp(thirdCookie, benefitRequest("third", report, "action-use-claim-battle-cry")).statusCode());
        // A claim changes only the claimant: the same batch with one change pointed at another character is refused.
        ObjectNode foreign = fixtureClaim("battle-cry", report, "third");
        ((ObjectNode) foreign.path("operations").path(0).path("resource").path("resource")).put("actor", "ally");
        assertEquals(403, automationBatchHttp(thirdCookie, foreign).statusCode());
        // As v1, a claim that changes nothing is refused and not recorded.
        var unchanged = automationBatchHttp(thirdCookie, fixtureClaim("battle-cry-full", report, "third"));
        assertEquals(409, unchanged.statusCode());
        assertTrue(unchanged.body().contains("No benefit available"), unchanged.body());
        store.saveSheet(campaign.getId(), "third", fixtureClaimant("battle-cry"));
        assertEquals(200, automationBatchHttp(thirdCookie, fixtureClaim("battle-cry", report, "third")).statusCode());
        // The inviting character's player is not eligible without allowSourceOwner.
        var refused = automationBatchHttp(cookie, fixtureClaim("battle-cry", report, "caster"));
        assertEquals(409, refused.statusCode());
        assertTrue(refused.body().contains("Choose an eligible ally"), refused.body());
    }

    /**
     * Carried R3 test item (task Q2): a v2 chat claim of an invitation posted before the hosting session restarted is refused, as
     * v1's claim of such an invitation is ("not from this hosting session"), and the refused claim changes and records nothing.
     */
    @Test
    void v2ChatClaimAfterAHostingSessionRestartIsRefusedLikeV1() throws Exception {
        String allyCookie = allyCookie("ally-player");
        String cookie = cookie();
        campaign.getActors().add(Campaign.Actor.builder().id("v1caster").name("Old Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("caster").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("ally-player").build());
        ObjectNode v1Caster = claimSheet(2, 3, 3);
        v1Caster.withArray("loadout").add(catalogEntry("domain-cards.json", "battle-cry").deepCopy());
        ObjectNode caster = claimSheet(2, 3, 3);
        caster.withArray("loadout").addObject().put("instanceId", "cry-v2").put("name", "Battle Cry")
                .set("automation", g3b2Converted("battle-cry").deepCopy());
        compendiumDir = null;
        store.saveSheet(campaign.getId(), "v1caster", v1Caster.toString());
        store.saveSheet(campaign.getId(), "caster", caster.toString());
        store.saveSheet(campaign.getId(), "ally", fixtureClaimant("battle-cry"));

        assertEquals(200, featureHttp(cookie, MAPPER.createObjectNode().put("actorId", "v1caster").put("key", "card:Battle Cry").put("actionId", "use")).statusCode());
        JsonNode v1Report = lastInvitation();
        ObjectNode invite = inviting(v2ClaimBatch("caster", "cry-v2", "Battle Cry", "card", "action-use"), "Battle Cry", "cry-v2", "action-use");
        sourceUse(invite, "cry-v2", "longRest");
        var invited = automationBatchHttp(cookie, invite);
        assertEquals(200, invited.statusCode(), invited.body());
        JsonNode report = lastInvitation();
        assertEquals("claim:caster:cry-v2", report.path("actionBenefits").path("options").path(0).path("source").asText());

        server.stop();
        server.start();
        String restartedAlly = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/login"))
                .POST(HttpRequest.BodyPublishers.ofString("{\"playerId\":\"ally-player\",\"password\":\"secret\"}")).build(),
                HttpResponse.BodyHandlers.ofString()).headers().firstValue("Set-Cookie").orElseThrow().split(";")[0];
        assertFalse(allyCookie.equals(restartedAlly));
        String allyBefore = store.loadSheet(campaign.getId(), "ally");

        // v1: the restarted host refuses the old invitation.
        var v1Refused = featureHttp(restartedAlly, benefitRequest("ally", v1Report, "battle-cry"));
        assertEquals(400, v1Refused.statusCode(), v1Refused.body());
        assertTrue(v1Refused.body().contains("not from this hosting session"), v1Refused.body());
        // v2: the claim batch is refused with v1's reason before anything is applied.
        var v2Refused = automationBatchHttp(restartedAlly, fixtureClaim("battle-cry", report, "ally"));
        assertEquals(409, v2Refused.statusCode(), v2Refused.body());
        assertTrue(v2Refused.body().contains("That performance is not from this hosting session."), v2Refused.body());
        assertEquals(allyBefore, store.loadSheet(campaign.getId(), "ally"), "the refused claim changes nothing");
        long id = report.path("id").asLong();
        assertTrue(store.historyTail(campaign.getId(), Integer.MAX_VALUE).stream().filter(entry -> entry.path("id").asLong() == id)
                .allMatch(entry -> entry.path("actionBenefits").path("claimedBy").isEmpty()), "and records no claim");
    }

    @Test
    void v2ChatClaimsKeepV1sExclusiveMaxClaimsSourceOnlyAndSourceOwnerRules() throws Exception {
        String allyCookie = allyCookie("ally-player");
        String thirdCookie = allyCookie("third-player");
        String cookie = cookie();
        campaign.getActors().add(Campaign.Actor.builder().id("v1caster").name("Old Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("caster").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("alt").name("Alt").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("ally-player").build());
        campaign.getActors().add(Campaign.Actor.builder().id("third").name("Third").ownerId("third-player").build());
        JsonNode authored = g3b2Fixture().path("authored");
        ObjectNode v1Caster = claimSheet(2, 3, 3);
        v1Caster.withArray("loadout").add(catalogEntry("domain-cards.json", "lean-on-me").deepCopy());
        ObjectNode caster = claimSheet(2, 3, 3);
        caster.withArray("loadout").addObject().put("instanceId", "lean-v2").put("name", "Lean on Me")
                .set("automation", g3b2Converted("lean-on-me").deepCopy());
        caster.withArray("loadout").addObject().put("instanceId", "limited").put("name", "Limited Gift").set("automation", authored.path("limited").deepCopy());
        caster.withArray("loadout").addObject().put("instanceId", "refund").put("name", "Feast").set("automation", authored.path("refund").deepCopy());
        compendiumDir = null;
        store.saveSheet(campaign.getId(), "v1caster", v1Caster.toString());
        store.saveSheet(campaign.getId(), "caster", caster.toString());
        for (String actor : List.of("alt", "ally", "third")) store.saveSheet(campaign.getId(), actor, fixtureClaimant("lean-on-me"));

        // Exclusive with allowSourceOwner: v1 and v2 offer it to the same characters, and the first claim closes it.
        assertEquals(200, featureHttp(cookie, MAPPER.createObjectNode().put("actorId", "v1caster").put("key", "card:Lean on Me").put("actionId", "use")).statusCode());
        JsonNode v1Report = lastInvitation();
        assertEquals(200, featureHttp(cookie, benefitRequest("alt", v1Report, "stress")).statusCode());
        JsonNode v1Alt = savedSheet("alt");
        var v1Second = featureHttp(allyCookie, benefitRequest("ally", v1Report, "stress"));
        assertEquals(400, v1Second.statusCode());
        store.saveSheet(campaign.getId(), "alt", fixtureClaimant("lean-on-me"));
        ObjectNode lean = inviting(v2ClaimBatch("caster", "lean-v2", "Lean on Me", "card", "action-use"), "Lean on Me", "lean-v2", "action-use");
        sourceUse(lean, "lean-v2", "longRest");
        trackChange(lean, "caster", "stress", "clear", 2, 3, 1);
        assertEquals(200, automationBatchHttp(cookie, lean).statusCode());
        JsonNode report = lastInvitation();
        assertEquals(v1Report.path("actionBenefits").path("actorIds").size(), report.path("actionBenefits").path("actorIds").size());
        assertTrue(report.path("actionBenefits").path("allowSourceOwner").asBoolean());
        assertTrue(report.path("actionBenefits").path("options").path(0).path("exclusiveClaim").asBoolean());
        assertEquals(200, automationBatchHttp(cookie, fixtureClaim("lean-on-me", report, "alt")).statusCode());
        assertEquals(v1Alt.path("stress"), savedSheet("alt").path("stress"));
        var closed = automationBatchHttp(allyCookie, fixtureClaim("lean-on-me", report, "ally"));
        assertEquals(409, closed.statusCode());
        assertTrue(closed.body().contains(MAPPER.readTree(v1Second.body()).path("error").asText()), closed.body());

        // maxClaims: the host refuses claims past the limit with v1's message.
        assertEquals(200, automationBatchHttp(cookie, inviting(v2ClaimBatch("caster", "limited", "Limited Gift", "card", "use"), "Share", "limited", "use")).statusCode());
        JsonNode limited = lastInvitation();
        assertEquals(1, limited.path("actionBenefits").path("maxClaims").asInt());
        store.saveSheet(campaign.getId(), "ally", fixtureClaimant("limited"));
        store.saveSheet(campaign.getId(), "third", fixtureClaimant("limited"));
        assertEquals(200, automationBatchHttp(allyCookie, fixtureClaim("limited", limited, "ally")).statusCode());
        var full = automationBatchHttp(thirdCookie, fixtureClaim("limited", limited, "third"));
        assertEquals(409, full.statusCode());
        assertTrue(full.body().contains("already claimed"), full.body());

        // sourceOnly: only the inviting character claims it (v1 adds them to the eligible characters).
        ObjectNode feast = inviting(v2ClaimBatch("caster", "refund", "Feast", "card", "use"), "Feast", "refund", "use");
        assertEquals(200, automationBatchHttp(cookie, feast).statusCode());
        JsonNode refund = lastInvitation();
        assertTrue(refund.path("actionBenefits").path("allowSourceOwner").asBoolean());
        assertTrue(containsText(refund.path("actionBenefits").path("actorIds"), "caster"));
        store.saveSheet(campaign.getId(), "ally", fixtureClaimant("refund"));
        var notCaster = automationBatchHttp(allyCookie, fixtureClaim("refund", refund, "ally"));
        assertEquals(409, notCaster.statusCode());
        assertTrue(notCaster.body().contains("Only the original caster can recover this payment."), notCaster.body());
        assertEquals(200, automationBatchHttp(cookie, fixtureClaim("refund", refund, "caster")).statusCode());
        assertEquals(2, savedSheet("caster").path("hp").path("on").asInt());
    }

    /**
     * Carried item D2-b: the effect a chat benefit applies stacks on the host path as v1's claim stacks it. Two characters hold the
     * same item with the same instance key: the claims of one replace each other, and the other's stay apart.
     */
    @Test
    void anEffectAClaimAppliesReplacesTheSameCastersEffectAndKeepsAnotherCastersOne() throws Exception {
        String allyCookie = allyCookie("ally-player");
        String thirdCookie = allyCookie("third-player");
        String cookie = cookie();
        campaign.getActors().add(Campaign.Actor.builder().id("v1caster").name("Old Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("caster").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("other").name("Other").ownerId("third-player").build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("ally-player").build());
        JsonNode prism = g3b2Fixture().path("authored").path("prism");
        ObjectNode v1Caster = claimSheet(2, 3, 3);
        v1Caster.withArray("inventory").add(((ObjectNode) catalogEntry("items.json", "arcane-prism").deepCopy()).put("qty", 1));
        ObjectNode caster = claimSheet(2, 3, 3);
        caster.withArray("inventory").addObject().put("instanceId", "item-20").put("name", "Prism Charm").put("qty", 1).set("automation", prism.deepCopy());
        compendiumDir = null;
        store.saveSheet(campaign.getId(), "caster", caster.toString());
        store.saveSheet(campaign.getId(), "other", caster.toString());
        store.saveSheet(campaign.getId(), "ally", fixtureClaimant("prism"));

        // v1: a second claim from the same caster replaces the effect.
        for (int use = 0; use < 2; use++) {
            store.saveSheet(campaign.getId(), "v1caster", v1Caster.toString());
            assertEquals(200, featureHttp(cookie, MAPPER.createObjectNode().put("actorId", "v1caster").put("key", "item:Arcane Prism").put("actionId", "activate")).statusCode());
            assertEquals(200, featureHttp(allyCookie, benefitRequest("ally", lastInvitation(), "prism")).statusCode());
        }
        assertEquals(1, savedSheet("ally").path("effects").size());
        store.saveSheet(campaign.getId(), "ally", fixtureClaimant("prism"));

        ObjectNode activate = inviting(v2ClaimBatch("caster", "item-20", "Prism Charm", "item", "activate"), "Activate prism", "item-20", "activate");
        assertEquals(200, automationBatchHttp(cookie, activate).statusCode());
        assertEquals(200, automationBatchHttp(allyCookie, fixtureClaim("prism", lastInvitation(), "ally")).statusCode());
        JsonNode effect = savedSheet("ally").path("effects").path(0);
        assertEquals("caster", effect.path("sourceActorId").asText());
        assertEquals("claim:caster:item-20", effect.path("sourceKey").asText());
        assertEquals("Prism Charm", effect.path("source").asText());
        // The same caster's source again: replaceSource stacking needs the runtime's replacement of the first effect.
        assertEquals(200, automationBatchHttp(cookie, activate).statusCode());
        JsonNode second = lastInvitation();
        ObjectNode unreplaced = fixtureClaim("prism-again", second, "ally");
        ((ArrayNode) unreplaced.path("operations")).remove(0);
        assertEquals(409, automationBatchHttp(allyCookie, unreplaced).statusCode());
        assertEquals(200, automationBatchHttp(allyCookie, fixtureClaim("prism-again", second, "ally")).statusCode());
        assertEquals(List.of("claim-prism-again-2"), java.util.stream.StreamSupport.stream(savedSheet("ally").path("effects").spliterator(), false)
                .map(item -> item.path("id").asText()).toList());
        // Another caster's item with the same instance key is another source: both effects stay, as v1 keeps different casters'.
        assertEquals(200, automationBatchHttp(thirdCookie, inviting(v2ClaimBatch("other", "item-20", "Prism Charm", "item", "activate"),
                "Activate prism", "item-20", "activate")).statusCode());
        JsonNode third = lastInvitation();
        assertEquals("claim:other:item-20", third.path("actionBenefits").path("options").path(0).path("source").asText());
        assertEquals(200, automationBatchHttp(allyCookie, fixtureClaim("prism-other", third, "ally")).statusCode());
        assertEquals(2, savedSheet("ally").path("effects").size());
    }

    @Test
    void maestrosV2ClaimsAreOfferedOnV1RallyAndClaimedThroughTheClaimBatch() throws Exception {
        String allyCookie = allyCookie("ally-player");
        campaign.getActors().add(Campaign.Actor.builder().id("bard").name("Bard").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("ally-player").build());
        ObjectNode bard = bardSheet("Troubadour");
        JsonNode v1Maestro = null;
        for (JsonNode feature : bard.path("features"))
            if ("Maestro".equals(feature.path("name").asText())) {
                v1Maestro = feature.path("automation").deepCopy();
                ((ObjectNode) feature).put("instanceId", "maestro-1").set("automation", g3b2Converted("bard-troubadour-specialization").deepCopy());
            }
        assertNotNull(v1Maestro);
        // The stored copies are read (no catalog), so Maestro is v2 and Rally stays v1.
        compendiumDir = null;
        store.saveSheet(campaign.getId(), "bard", bard.toString());
        store.saveSheet(campaign.getId(), "ally", fixtureClaimant("maestro"));
        String cookie = cookie();
        assertEquals(200, featureHttp(cookie, MAPPER.createObjectNode().put("actorId", "bard").put("key", "feat:Rally").put("actionId", "use")).statusCode());
        JsonNode rally = lastInvitation();
        JsonNode options = rally.path("actionBenefits").path("options");
        assertEquals(2, options.size());
        for (int i = 0; i < 2; i++) {
            assertEquals(v1Maestro.path("actionBenefits").path("feat:Rally").path(i).path("label"), options.path(i).path("label"));
            assertEquals("claim:bard:maestro-1", options.path(i).path("source").asText());
        }
        assertEquals("feature", rally.path("actionBenefits").path("sources").path("claim:bard:maestro-1").path("kind").asText());
        var claimed = automationBatchHttp(allyCookie, fixtureClaim("maestro", rally, "ally"));
        assertEquals(200, claimed.statusCode(), claimed.body());
        assertEquals(2, savedSheet("ally").path("stress").path("on").asInt());
    }

    @Test
    void heartOfAPoetAddsAHostRolledD4ToTheOriginalActionOnce() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("bard").name("Bard").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "bard", bardSheet("Wordsmith").toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12\",\"source\":\"action,trait:Presence\",\"actorId\":\"bard\"}", true).join();
            JsonNode original = inbox.next("roll");
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "bard").put("key", "feat:Heart of a Poet").put("actionId", "poet");
            request.putObject("roll").put("id", original.path("id").asLong()).put("ts", original.path("ts").asLong());
            var response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            JsonNode update = inbox.next("rollUpdate");
            int extra = update.path("total").asInt() - original.path("total").asInt();
            assertTrue(extra >= 1 && extra <= 4);
            assertTrue(inbox.next("chat").path("text").asText().contains("Added 1d4 = " + extra + " to the original roll."));
            assertEquals("1d4", update.path("breakdown").path(update.path("breakdown").size() - 1).path("expression").asText());
            assertFalse(update.has("outcome"));
            assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), "bard")).path("hope").path("on").asInt());
            JsonNode saved = store.historyTail(campaign.getId(), Integer.MAX_VALUE).stream()
                    .filter(entry -> entry.path("id").equals(original.path("id"))).findFirst().orElseThrow();
            assertEquals(original.path("rolls").path(0), saved.path("rolls").path(0));
            assertEquals(original.path("rolls").path(1), saved.path("rolls").path(1));
            assertEquals(extra, saved.path("rolls").path(2).asInt());
            assertEquals("2d12+1d4", saved.path("expression").asText());
            assertEquals(update.path("total"), saved.path("total"));
            assertEquals(400, featureHttp(cookie, request).statusCode());
        } finally { ws.abort(); }
    }

    private void diceSeed(long seed) throws Exception {
        var field = OnlineSessionServer.class.getDeclaredField("diceRandom");
        field.setAccessible(true);
        ((java.util.Random) field.get(server)).setSeed(seed);
    }

    private HttpResponse<String> deathMoveHttp(String cookie, String actorId, String move) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/death-move"))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(MAPPER.createObjectNode().put("actorId", actorId)
                        .put("move", move).toString())).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void deathMovesAuthenticateValidateRollPersistAndSynchronizeAllOwnerTabs() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("dying").name("Aria").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("foreign").name("Foreign").ownerId("someone").build());
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.put("level", 10);
        ((ObjectNode) sheet.path("hope")).put("total", 6).put("on", 6);
        store.saveSheet(campaign.getId(), "dying", sheet.toString());
        assertEquals(401, deathMoveHttp("", "dying", "avoid").statusCode());
        String cookie = cookie();
        assertEquals(403, deathMoveHttp(cookie, "foreign", "avoid").statusCode());
        assertEquals(400, deathMoveHttp(cookie, "dying", "avoid").statusCode());
        ((ObjectNode) sheet.path("hp")).put("on", 6);
        store.saveSheet(campaign.getId(), "dying", sheet.toString());
        Inbox first = new Inbox();
        Inbox second = new Inbox();
        WebSocket ws = connect(cookie, first);
        WebSocket other = connect(cookie, second);
        try {
            JsonNode hello = first.next("hello");
            assertTrue(hello.path("deathMoves").asBoolean());
            assertEquals(OnlineProtocol.VERSION, hello.path("protocol").asInt());
            diceSeed(0); // First d12 is 1.
            assertEquals(200, deathMoveHttp(cookie, "dying", "avoid").statusCode());
            for (Inbox inbox : List.of(first, second)) {
                JsonNode update = inbox.next("sheetFeature");
                assertEquals(1, update.path("scars").asInt());
                assertEquals(5, update.path("hope").path("slots").asInt());
                assertTrue(update.path("effects").get(0).path("blocksMovement").asBoolean());
                JsonNode roll = inbox.next("roll");
                assertEquals("avoid", roll.path("deathMove").asText());
                assertEquals(1, roll.path("rolls").get(0).asInt());
                assertFalse(roll.has("rewardClaimed"));
                assertTrue(roll.path("featureRoll").path("consequence").asText().contains("permanent scar"));
            }
            assertEquals(400, deathMoveHttp(cookie, "dying", "avoid").statusCode());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "dying"));
            assertEquals(1, saved.path("scars").asInt());
            assertEquals(1, store.historyTail(campaign.getId(), 20).size());
            var stale = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/dying"))
                    .header("Cookie", cookie).PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(409, stale.statusCode());
            campaign.getActors().add(Campaign.Actor.builder().id("healer").name("Healer").ownerId(playerId()).build());
            store.saveSheet(campaign.getId(), "healer", """
                    {"usage":{},"features":[{"name":"Healing","automation":{"actions":[
                    {"id":"heal","label":"Heal","target":"actor","steps":[{"op":"clear","resource":"hp","amount":1}]}]}}]}
                    """);
            var healed = featureHttp(cookie, MAPPER.createObjectNode().put("actorId", "healer").put("key", "feat:Healing")
                    .put("actionId", "heal").put("targetActorId", "dying"));
            assertEquals(200, healed.statusCode(), healed.body());
            JsonNode awake = MAPPER.readTree(store.loadSheet(campaign.getId(), "dying"));
            assertEquals(5, awake.path("hp").path("on").asInt());
            assertTrue(awake.path("effects").isEmpty());
            assertEquals(1, awake.path("scars").asInt());
            assertEquals(5, awake.path("hope").path("slots").asInt());
        } finally { ws.abort(); other.abort(); }
    }

    @Test
    void blazeAndRiskPublishPublicReportsWithoutOrdinaryRollRewardsOrRecovery() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("dying").name("Aria").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        ((ObjectNode) sheet.path("hp")).put("on", 6);
        store.saveSheet(campaign.getId(), "dying", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            assertEquals(200, deathMoveHttp(cookie, "dying", "blaze").statusCode());
            JsonNode chat = inbox.next("chat");
            assertTrue(chat.path("text").asText().startsWith("ACTION USED\nDeath move - Blaze of Glory\nAria"));
            assertTrue(chat.path("text").asText().contains("critically succeeds"));
            assertFalse(chat.has("toId"));
            assertEquals(200, deathMoveHttp(cookie, "dying", "risk").statusCode());
            JsonNode roll = inbox.next("roll");
            assertEquals("risk", roll.path("deathMove").asText());
            assertEquals(2, roll.path("rolls").size());
            assertEquals("Hope die", roll.path("breakdown").get(0).path("label").asText());
            assertEquals("Fear die", roll.path("breakdown").get(1).path("label").asText());
            assertFalse(roll.has("rewardClaimed"));
            assertFalse(roll.has("toId"));
            assertEquals(400, rewardHttp(cookie, "dying", roll).statusCode());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "dying"));
            assertEquals(6, saved.path("hp").path("on").asInt());
            assertEquals(sheet.path("stress"), saved.path("stress"));
            assertEquals(2, store.historyTail(campaign.getId(), 20).size());
        } finally { ws.abort(); }
    }

    private ObjectNode transformationSheet(String name) throws Exception {
        ObjectNode sheet = communitySheet("Seaborne");
        JsonNode entry = java.util.stream.StreamSupport.stream(
                MAPPER.readTree(compendiumDir.resolve("transformations.json").toFile()).path("entries").spliterator(), false)
                .filter(item -> name.equals(item.path("name").asText())).findFirst().orElseThrow();
        sheet.put("transformation", name);
        sheet.set("heritage", entry.path("features").deepCopy());
        for (JsonNode feature : sheet.path("heritage")) ((ObjectNode) feature).put("source", "Transformation - " + name);
        sheet.putArray("effects");
        return sheet;
    }

    private JsonNode deathEntry(String file, String name) throws Exception {
        for (JsonNode entry : MAPPER.readTree(compendiumDir.resolve(file).toFile()).path("entries"))
            if (name.equals(entry.path("name").asText())) return entry.deepCopy();
        throw new AssertionError("Missing catalog entry " + name);
    }

    private HttpResponse<String> deathRequest(String cookie, String endpoint, ObjectNode body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + endpoint))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> saveDeathSheet(String cookie, String actor, ObjectNode sheet) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/" + actor))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void deathExtensionsResolveCatalogBonusesAndClaimRecoveryOnceAcrossOwnerTabs() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("dying").name("Aria").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        ((ObjectNode) sheet.path("hp")).put("on", 6);
        ((ObjectNode) sheet.path("hope")).put("total", 6);
        sheet.putArray("effects");
        ObjectNode relic = (ObjectNode) deathEntry("items.json", "Reliquary of the Sightless Saint");
        relic.put("qty", 2);
        relic.withObject("/automation").withObject("/deathMove").put("bonus", 99);
        sheet.putArray("inventory").add(relic);
        sheet.set("activeArmor", deathEntry("armor.json", "Hallowed Heroplate"));
        store.saveSheet(campaign.getId(), "dying", sheet.toString());
        String cookie = cookie();
        var options = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/death-move/dying"))
                .header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, options.statusCode(), options.body());
        assertEquals(2, MAPPER.readTree(options.body()).path("bonuses").size());
        Inbox first = new Inbox(), second = new Inbox();
        WebSocket ws = connect(cookie, first), other = connect(cookie, second);
        try {
            assertTrue(first.next("hello").path("deathMoveOptions").asBoolean());
            diceSeed(0);
            var response = deathRequest(cookie, "/api/death-move", MAPPER.createObjectNode().put("actorId", "dying")
                    .put("move", "risk").put("blessedHope", 3));
            assertEquals(200, response.statusCode(), response.body());
            JsonNode roll = first.next("roll");
            assertEquals(1, roll.path("deathResult").path("hope").asInt());
            assertEquals(5, roll.path("deathResult").path("fear").asInt());
            assertEquals(5, roll.path("deathResult").path("adjustedHope").asInt());
            assertEquals("hope", roll.path("deathResult").path("outcome").asText());
            assertEquals(4, roll.path("breakdown").size());
            ObjectNode claim = MAPPER.createObjectNode().put("actorId", "dying").put("hp", 3).put("stress", 2);
            claim.set("roll", MAPPER.createObjectNode().setAll(java.util.Map.of("id", roll.path("id"), "ts", roll.path("ts"))));
            var recovered = deathRequest(cookie, "/api/death-recovery", claim);
            assertEquals(200, recovered.statusCode(), recovered.body());
            for (Inbox inbox : List.of(first, second)) {
                JsonNode update = inbox.next("rollUpdate");
                assertTrue(update.path("deathResult").path("claimed").asBoolean());
                assertTrue(update.path("featureRoll").path("consequence").asText().contains("cleared 3 HP and 2 Stress"));
            }
            assertEquals(400, deathRequest(cookie, "/api/death-recovery", claim).statusCode());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "dying"));
            assertEquals(3, saved.path("hp").path("on").asInt());
            assertEquals(1, saved.path("stress").path("on").asInt());
            assertEquals(2, saved.path("hope").path("on").asInt());
            // Task RD4: the live Hallowed Heroplate is v2, so Blessed's use is its source counter (v1 kept it in usage).
            assertEquals(1, v2Uses(saved, saved.path("activeArmor")));
            assertFalse(saved.path("usage").has("armor:Hallowed Heroplate"));
            assertEquals(1, store.historyTail(campaign.getId(), 10).size());
            assertFalse(saved.has("pendingDeathRoll"));
            assertEquals(409, saveDeathSheet(cookie, "dying", sheet).statusCode());
        } finally { ws.abort(); other.abort(); }
    }

    @Test
    void deathExtensionsConvertFailedRiskAndProtectPermanentHpAgainstOrdinarySaves() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("dying").name("Aria").ownerId(playerId()).build());
        ObjectNode sheet = transformationSheet("Reanimated");
        ((ObjectNode) sheet.path("hp")).put("on", 6);
        store.saveSheet(campaign.getId(), "dying", sheet.toString());
        String cookie = cookie();
        diceSeed(0);
        assertEquals(200, deathMoveHttp(cookie, "dying", "risk").statusCode());
        JsonNode roll = store.historyTail(campaign.getId(), 10).getFirst();
        ObjectNode convert = MAPPER.createObjectNode().put("actorId", "dying").put("undying", true);
        convert.set("roll", MAPPER.createObjectNode().setAll(java.util.Map.of("id", roll.path("id"), "ts", roll.path("ts"))));
        var converted = deathRequest(cookie, "/api/death-recovery", convert);
        assertEquals(200, converted.statusCode(), converted.body());
        assertEquals(400, deathRequest(cookie, "/api/death-recovery", convert).statusCode());
        JsonNode convertedRoll = store.historyTail(campaign.getId(), 10).getFirst();
        assertEquals(roll.path("rolls"), convertedRoll.path("rolls"));
        assertEquals("hope", convertedRoll.path("deathResult").path("outcome").asText());
        ObjectNode claim = convert.deepCopy();
        claim.remove("undying");
        claim.put("hp", 1);
        assertEquals(200, deathRequest(cookie, "/api/death-recovery", claim).statusCode());
        ObjectNode saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "dying"));
        assertEquals(1, saved.path("permanentHp").asInt());
        ((ObjectNode) saved.path("hp")).put("on", 0);
        var healed = saveDeathSheet(cookie, "dying", saved);
        assertEquals(200, healed.statusCode(), healed.body());
        saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "dying"));
        assertEquals(1, saved.path("hp").path("on").asInt());
        saved.put("permanentHp", 0);
        assertEquals(400, saveDeathSheet(cookie, "dying", saved).statusCode());
    }

    @Test
    void deathExtensionsLifeWardSupportsOfflineAlliesRecastLongRestAndLastHpSaves() throws Exception {
        campaign.getPlayers().add(Campaign.Player.builder().id("offline").name("Offline player").build());
        campaign.getActors().add(Campaign.Actor.builder().id("caster").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("offline").build());
        campaign.getActors().add(Campaign.Actor.builder().id("other").name("Other").ownerId("offline").build());
        ObjectNode caster = communitySheet("Seaborne");
        ((ObjectNode) caster.path("hope")).put("on", 6).put("total", 6);
        caster.putArray("loadout").add(deathEntry("domain-cards.json", "Life Ward"));
        ObjectNode ally = communitySheet("Seaborne");
        ally.putArray("effects");
        store.saveSheet(campaign.getId(), "caster", caster.toString());
        store.saveSheet(campaign.getId(), "ally", ally.toString());
        store.saveSheet(campaign.getId(), "other", ally.toString());
        String cookie = cookie();
        ObjectNode ward = MAPPER.createObjectNode().put("actorId", "caster").put("key", "card:Life Ward")
                .put("actionId", "use").put("targetActorId", "ally");
        var cast = featureHttp(cookie, ward);
        assertEquals(200, cast.statusCode(), cast.body());
        JsonNode protectedAlly = MAPPER.readTree(store.loadSheet(campaign.getId(), "ally"));
        assertTrue(protectedAlly.path("effects").get(0).path("lifeWard").asBoolean());
        assertEquals("caster", protectedAlly.path("effects").get(0).path("sourceActorId").asText());
        ward.put("targetActorId", "other");
        assertEquals(200, featureHttp(cookie, ward).statusCode());
        assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "ally")).path("effects").isEmpty());
        assertFalse(MAPPER.readTree(store.loadSheet(campaign.getId(), "other")).path("effects").isEmpty());
        caster = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "caster"));
        caster.put("longRestRevision", 1);
        ((ObjectNode) caster.path("hope")).put("on", 6);
        var rest = saveDeathSheet(cookie, "caster", caster);
        assertEquals(200, rest.statusCode(), rest.body());
        assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "other")).path("effects").isEmpty());
        ward.put("targetActorId", "ally");
        assertEquals(200, featureHttp(cookie, ward).statusCode());
        caster = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "caster"));
        caster.putArray("features").addObject().put("name", "Mark last HP")
                .putObject("automation").putArray("actions").addObject().put("id", "use").put("target", "actor")
                .putArray("steps").addObject().put("op", "mark").put("resource", "hp").put("amount", 2);
        store.saveSheet(campaign.getId(), "caster", caster.toString());
        campaign.actor("ally").setOwnerId(playerId());
        ObjectNode dying = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "ally"));
        ((ObjectNode) dying.path("hp")).put("on", 6);
        var save = saveDeathSheet(cookie, "ally", dying);
        assertEquals(200, save.statusCode(), save.body());
        JsonNode awake = MAPPER.readTree(store.loadSheet(campaign.getId(), "ally"));
        assertEquals(5, awake.path("hp").path("on").asInt());
        assertTrue(awake.path("effects").isEmpty());
        assertEquals(400, deathMoveHttp(cookie, "ally", "avoid").statusCode());
        assertTrue(store.historyTail(campaign.getId(), 10).stream().anyMatch(m -> m.path("text").asText().contains("Life Ward from Caster consumed")));
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            assertEquals(200, featureHttp(cookie, ward).statusCode());
            var marked = featureHttp(cookie, MAPPER.createObjectNode().put("actorId", "caster").put("key", "feat:Mark last HP")
                    .put("actionId", "use").put("targetActorId", "ally"));
            assertEquals(200, marked.statusCode(), marked.body());
            JsonNode protectedAgain = MAPPER.readTree(store.loadSheet(campaign.getId(), "ally"));
            assertEquals(5, protectedAgain.path("hp").path("on").asInt());
            assertTrue(protectedAgain.path("effects").isEmpty());
        } finally { ws.abort(); }
    }

    /** Task RD4: the live Life Ward's batch: 3 Hope (from {@code hope}) and the card's ward effect on {@code target}. */
    private ObjectNode lifeWardBatch(JsonNode effect, String target, int hope, String id) {
        ObjectNode request = k8Batch("caster", "ward", "Life Ward", "card", "action-use", null);
        ObjectNode spend = request.withArray("operations").addObject().put("type", "spend").put("amount", 3).put("before", hope).put("after", hope - 3);
        spend.putObject("resource").putObject("resource").put("actor", "caster").put("track", "hope");
        ObjectNode apply = request.withArray("operations").addObject().put("type", "applyEffect").put("holder", target).put("id", id).put("source", "ward");
        apply.set("effect", effect.deepCopy());
        apply.putObject("params");
        return request;
    }

    /**
     * Task RD4: the live Life Ward is v2 (the v1 test above is pinned to the v1 catalog): its batch gives an offline ally the ward
     * (stacking replaceSourceEverywhere, so a recast moves it), the caster's long rest ends every ward the caster gave, and at the
     * ally's full-HP death trigger the ward clears 1 HP instead of a death move, as v1's host did with its lifeWard flag.
     */
    @Test
    void liveV2LifeWardMovesOnRecastEndsOnTheCastersLongRestAndSavesAtLastHp() throws Exception {
        splendorActor("caster", "Life Ward");
        ObjectNode caster = k8Card("caster", "ward");
        JsonNode effect = k8Effect(caster.path("loadout").path(0).path("automation"), "action-use");
        campaign.getPlayers().add(Campaign.Player.builder().id("offline").name("Offline player").build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("offline").build());
        campaign.getActors().add(Campaign.Actor.builder().id("other").name("Other").ownerId("offline").build());
        ObjectNode ally = communitySheet("Seaborne");
        ally.putArray("effects");
        store.saveSheet(campaign.getId(), "ally", ally.toString());
        store.saveSheet(campaign.getId(), "other", ally.toString());
        String cookie = cookie();
        var cast = automationBatchHttp(cookie, lifeWardBatch(effect, "ally", 6, "ward-1"));
        assertEquals(200, cast.statusCode(), cast.body());
        JsonNode warded = MAPPER.readTree(store.loadSheet(campaign.getId(), "ally")).path("effects");
        assertEquals(1, warded.size());
        assertTrue(DeathMoves.isLifeWard(warded.path(0)));
        assertEquals("caster", warded.path(0).path("sourceActorId").asText());
        // A recast moves the ward: the host removes the caster's ward from the ally it did not stage.
        cast = automationBatchHttp(cookie, lifeWardBatch(effect, "other", 3, "ward-2"));
        assertEquals(200, cast.statusCode(), cast.body());
        assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "ally")).path("effects").isEmpty());
        assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "other")).path("effects").size());
        // The caster's long rest ends every ward the caster gave (not the holder's).
        caster = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "caster"));
        caster.put("longRestRevision", caster.path("longRestRevision").asInt() + 1);
        ((ObjectNode) caster.path("hope")).put("on", 6);
        var rest = saveDeathSheet(cookie, "caster", caster);
        assertEquals(200, rest.statusCode(), rest.body());
        assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "other")).path("effects").isEmpty());
        assertTrue(store.historyTail(campaign.getId(), 10).stream().anyMatch(m -> m.path("text").asText().contains("long rest ended all Life Wards")));
        // At the ally's last HP the ward clears 1 HP instead of a death move and ends.
        cast = automationBatchHttp(cookie, lifeWardBatch(effect, "ally", 6, "ward-3"));
        assertEquals(200, cast.statusCode(), cast.body());
        campaign.actor("ally").setOwnerId(playerId());
        ObjectNode dying = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "ally"));
        ((ObjectNode) dying.path("hp")).put("on", dying.path("hp").path("slots").asInt());
        var save = saveDeathSheet(cookie, "ally", dying);
        assertEquals(200, save.statusCode(), save.body());
        JsonNode awake = MAPPER.readTree(store.loadSheet(campaign.getId(), "ally"));
        assertEquals(awake.path("hp").path("slots").asInt() - 1, awake.path("hp").path("on").asInt());
        assertTrue(awake.path("effects").isEmpty());
        assertEquals(400, deathMoveHttp(cookie, "ally", "avoid").statusCode());
        assertTrue(store.historyTail(campaign.getId(), 10).stream().anyMatch(m -> m.path("text").asText().contains("Life Ward from caster consumed")));
    }

    /**
     * Task RD4: a character last saved before RD4 (its Battle-Hardened and Hallowed Heroplate rows hold the v1 copies, without instance
     * IDs) while the host's catalog holds the v2 copies: every death move still works, and the sources' uses still count once.
     */
    @Test
    void aSheetSavedBeforeRd4StillTakesEveryDeathMove() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("old").name("Old").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        ((ObjectNode) sheet.path("hp")).put("on", 6);
        ((ObjectNode) sheet.path("hope")).put("on", 4).put("total", 6);
        sheet.putArray("effects");
        for (String field : List.of("features", "heritage", "inventory")) sheet.putArray(field);
        JsonNode card = null, armor = null;
        for (JsonNode entry : MAPPER.readTree(V1Catalogs.directory().resolve("domain-cards.json").toFile()).path("entries"))
            if ("battle-hardened".equals(entry.path("id").asText())) card = entry;
        for (JsonNode entry : MAPPER.readTree(V1Catalogs.directory().resolve("armor.json").toFile()).path("entries"))
            if ("hallowed-heroplate".equals(entry.path("id").asText())) armor = entry;
        assertNotNull(card);
        assertNotNull(armor);
        sheet.putArray("loadout").add(MAPPER.createObjectNode().put("name", "Battle-Hardened").set("automation", card.path("automation").deepCopy()));
        sheet.set("activeArmor", MAPPER.createObjectNode().put("name", "Hallowed Heroplate").put("score", 7).put("major", 13).put("severe", 35)
                .set("automation", armor.path("automation").deepCopy()));
        store.saveSheet(campaign.getId(), "old", sheet.toString());
        String cookie = cookie();
        var options = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/death-move/old"))
                .header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, options.statusCode(), options.body());
        assertTrue(options.body().contains("battleHardened"), options.body());
        diceSeed(0);
        var avoid = deathMoveHttp(cookie, "old", "battleHardened");
        assertEquals(200, avoid.statusCode(), avoid.body());
        ObjectNode saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "old"));
        ((ObjectNode) saved.path("hp")).put("on", 6);
        assertEquals(200, saveDeathSheet(cookie, "old", saved).statusCode());
        assertEquals(400, deathMoveHttp(cookie, "old", "battleHardened").statusCode());
        var blaze = deathMoveHttp(cookie, "old", "avoid");
        assertEquals(200, blaze.statusCode(), blaze.body());
    }

    /** Task RD4: the uses a v2 death-move source has spent (its saved {@code source} counter), by its row's instance. */
    private static int v2Uses(JsonNode sheet, JsonNode row) {
        assertFalse(row.path("instanceId").asText().isEmpty(), row.path("name").asText() + " has an instance");
        return sheet.path("automationState").path("sources").path(row.path("instanceId").asText()).path("counters").path("source").path("used").asInt();
    }

    private JsonNode deathFeature(JsonNode node, String name) {
        // Task RD4: a v1 automation.deathMove or a v2 death-move declaration.
        if (name.equals(node.path("name").asText()) && (node.path("automation").path("deathMove").isObject()
                || node.path("automation").toString().contains("\"type\":\"deathMove\"")))
            return node.deepCopy();
        for (JsonNode child : node) {
            JsonNode found = deathFeature(child, name);
            if (found != null) return found;
        }
        return null;
    }

    @Test
    void deathExtensionsCatalogAlternativesConsumeEggVaultCardAndExpireSpectralState() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("hero").name("Hero").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        ((ObjectNode) sheet.path("hp")).put("on", 6);
        sheet.putArray("effects");
        ObjectNode egg = (ObjectNode) deathEntry("consumables.json", "Cathartoid Egg");
        egg.put("qty", 1);
        sheet.putArray("inventory").add(egg);
        sheet.putArray("loadout").add(deathEntry("domain-cards.json", "Battle-Hardened"))
                .add(deathEntry("domain-cards.json", "Unbreakable"));
        JsonNode spectral = deathFeature(MAPPER.readTree(compendiumDir.resolve("classes.json").toFile()), "Spectral Form");
        assertNotNull(spectral);
        sheet.putArray("features").add(spectral);
        store.saveSheet(campaign.getId(), "hero", sheet.toString());
        String cookie = cookie();
        var eggResponse = deathMoveHttp(cookie, "hero", "egg");
        assertEquals(200, eggResponse.statusCode(), eggResponse.body());
        ObjectNode saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "hero"));
        assertEquals(0, saved.path("inventory").get(0).path("qty").asInt());
        assertEquals(1, saved.path("inventoryRevision").asInt());
        assertEquals(6, saved.path("hp").path("on").asInt());
        assertTrue(saved.path("deathNarrative").asText().contains("avian"));
        assertEquals(400, deathMoveHttp(cookie, "hero", "egg").statusCode());
        assertEquals(200, deathMoveHttp(cookie, "hero", "spectral").statusCode());
        saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "hero"));
        assertEquals(5, saved.path("hp").path("on").asInt());
        assertTrue(saved.path("effects").get(0).path("phaseMovement").asBoolean());
        ((ObjectNode) saved.path("hp")).put("on", 6);
        assertEquals(200, saveDeathSheet(cookie, "hero", saved).statusCode());
        saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "hero"));
        assertTrue(saved.path("effects").isEmpty());
        assertTrue(saved.path("spectralBlocked").asBoolean());
        assertEquals(400, deathMoveHttp(cookie, "hero", "spectral").statusCode());
        assertEquals(200, deathMoveHttp(cookie, "hero", "battleHardened").statusCode());
        saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "hero"));
        assertEquals(5, saved.path("hp").path("on").asInt());
        assertEquals(4, saved.path("hope").path("on").asInt());
        // Task RD4: the live Battle-Hardened is v2, so its use is its source counter (v1 kept it in usage).
        assertEquals(1, v2Uses(saved, saved.path("loadout").get(0)));
        assertFalse(saved.path("usage").has("card:Battle-Hardened"));
        ((ObjectNode) saved.path("hp")).put("on", 6);
        assertEquals(200, saveDeathSheet(cookie, "hero", saved).statusCode());
        assertEquals(400, deathMoveHttp(cookie, "hero", "battleHardened").statusCode());
        diceSeed(0);
        assertEquals(200, deathMoveHttp(cookie, "hero", "unbreakable").statusCode());
        saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "hero"));
        assertEquals("Battle-Hardened", saved.path("loadout").get(0).path("name").asText());
        assertEquals("Unbreakable", saved.path("vault").get(0).path("name").asText());
        assertEquals(1, saved.path("compendiumRevision").asInt());
        assertEquals(2, saved.path("inventoryRevision").asInt());
        assertTrue(store.historyTail(campaign.getId(), 20).stream().anyMatch(m -> m.path("text").asText().contains("Spectral Form ended")));
    }

    @Test
    void stealthExpertiseRejectsOwnAndAllyAttacksButAcceptsNonAttackFearActions() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("stealth").name("Stealth").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        var loadout = sheet.putArray("loadout");
        for (JsonNode card : MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile()).path("entries"))
            if ("Stealth Expertise".equals(card.path("name").asText())) loadout.add(card.deepCopy());
        assertEquals(1, loadout.size());
        store.saveSheet(campaign.getId(), "stealth", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            for (String actor : List.of("stealth", "ally")) {
                for (String source : List.of("attack,action,trait:Agility", "action,trait:Agility")) {
                    diceSeed(0);
                    ws.sendText(MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                            .put("expression", "2d12").put("source", source).put("actorId", actor).toString(), true).join();
                    JsonNode roll = inbox.next("roll");
                    assertTrue(roll.path("rolls").path(1).asInt() > roll.path("rolls").path(0).asInt());
                    ObjectNode request = MAPPER.createObjectNode().put("actorId", "stealth")
                            .put("key", "card:Stealth Expertise").put("actionId", "hope");
                    request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
                    JsonNode before = MAPPER.readTree(store.loadSheet(campaign.getId(), "stealth"));
                    var response = featureHttp(cookie, request);
                    if (source.startsWith("attack")) {
                        assertEquals(400, response.statusCode(), response.body());
                        assertEquals(before, MAPPER.readTree(store.loadSheet(campaign.getId(), "stealth")));
                    } else {
                        assertEquals(200, response.statusCode(), response.body());
                        assertEquals(before.path("stress").path("on").asInt() + 1,
                                MAPPER.readTree(store.loadSheet(campaign.getId(), "stealth")).path("stress").path("on").asInt());
                    }
                }
            }
        } finally { ws.abort(); }
    }

    @Test
    void thriveInChaosRequiresDamagePaysStressAndPostsOneFeatureReport() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("wizard").name("Wizard").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.put("className", "Wizard").put("subclass", "School of War");
        var features = sheet.putArray("features");
        for (JsonNode entry : MAPPER.readTree(compendiumDir.resolve("classes.json").toFile()).path("entries")) {
            if ("wizard-school-of-war-mastery".equals(entry.path("id").asText()))
                for (JsonNode feature : entry.path("features")) {
                    ObjectNode learned = feature.deepCopy();
                    learned.put("source", "Subclass mastery - School of War");
                    features.add(learned);
                }
        }
        store.saveSheet(campaign.getId(), "wizard", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "wizard")
                    .put("key", "feat:Thrive in Chaos").put("actionId", "use");
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12\",\"source\":\"attack,action\",\"actorId\":\"wizard\"}", true).join();
            JsonNode attack = inbox.next("roll");
            request.set("roll", MAPPER.createObjectNode().put("id", attack.path("id").asLong()).put("ts", attack.path("ts").asLong()));
            assertEquals(400, featureHttp(cookie, request).statusCode());
            assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "wizard")).path("stress").path("on").asInt());
            ws.sendText("{\"type\":\"roll\",\"expression\":\"1d8\",\"source\":\"damage\",\"actorId\":\"wizard\",\"toId\":\"dm\"}", true).join();
            JsonNode damage = inbox.next("roll");
            request.set("roll", MAPPER.createObjectNode().put("id", damage.path("id").asLong()).put("ts", damage.path("ts").asLong()));
            var response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), "wizard")).path("stress").path("on").asInt());
            JsonNode report = inbox.next("chat");
            assertEquals("dm", report.path("toId").asText());
            assertEquals("Thrive in Chaos", report.path("rollSource").path("name").asText());
            assertTrue(report.path("rollSource").path("text").asText().contains("additional Hit Point"));
            assertEquals(400, featureHttp(cookie, request).statusCode());
            assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), "wizard")).path("stress").path("on").asInt());
            assertTrue(new CampaignStore(store.root()).historyTail(campaign.getId(), 50).contains(report));
        } finally { ws.abort(); }
    }

    @Test
    void assassinReactionsValidateRollKindsPayCostsAndPersistTheMark() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("assassin").name("Assassin").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.put("className", "Assassin");
        sheet.put("subclass", "Executioners Guild");
        sheet.putArray("effects");
        var features = sheet.putArray("features");
        for (JsonNode entry : MAPPER.readTree(compendiumDir.resolve("classes.json").toFile()).path("entries")) {
            if (entry.path("id").asText().startsWith("assassin"))
                for (JsonNode feature : entry.path("features")) {
                    ObjectNode learned = feature.deepCopy();
                    learned.put("source", "Assassin".equals(entry.path("name").asText())
                            ? "Class feature - Assassin" : "Subclass " + entry.path("stage").asText() + " - Executioners Guild");
                    features.add(learned);
                }
        }
        sheet.withObject("/resources").put("poison", 2);
        store.saveSheet(campaign.getId(), "assassin", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "assassin").put("key", "feat:Marked For Death").put("actionId", "use");
            assertTrue(inbox.next("hello").path("rollMultipliers").asBoolean());
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12\",\"source\":\"attack,action\",\"actorId\":\"assassin\"}", true).join();
            JsonNode unarmed = inbox.next("roll");
            request.set("roll", MAPPER.createObjectNode().put("id", unarmed.path("id").asLong()).put("ts", unarmed.path("ts").asLong()));
            assertEquals(400, featureHttp(cookie, request).statusCode());
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12\",\"source\":\"attack,action\",\"weapon\":\"Dagger\",\"actorId\":\"assassin\",\"rollSource\":{\"name\":\"Dagger\",\"text\":\"Weapon description\",\"source\":\"Weapon\"}}", true).join();
            JsonNode attack = inbox.next("roll");
            request.set("roll", MAPPER.createObjectNode().put("id", attack.path("id").asLong()).put("ts", attack.path("ts").asLong()));
            var response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "assassin"));
            assertEquals(4, saved.path("stress").path("on").asInt());
            assertEquals("Marked for Death", saved.path("effects").path(0).path("name").asText());
            assertEquals("rest", saved.path("effects").path(0).path("until").asText());
            JsonNode markReport = inbox.next("chat");
            JsonNode markedFeature = java.util.stream.StreamSupport.stream(features.spliterator(), false)
                    .filter(feature -> "Marked For Death".equals(feature.path("name").asText())).findFirst().orElseThrow();
            assertEquals(markedFeature.path("name"), markReport.path("rollSource").path("name"));
            assertEquals(markedFeature.path("text"), markReport.path("rollSource").path("text"));
            assertEquals("Class feature - Assassin", markReport.path("rollSource").path("source").asText());
            assertFalse(markReport.has("toId"));
            assertEquals(400, featureHttp(cookie, request).statusCode());

            request.put("key", "feat:Toxic Concoctions").put("actionId", "poison");
            response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "assassin")).path("resources").path("poison").asInt());
            assertEquals("Toxic Concoctions", inbox.next("chat").path("rollSource").path("name").asText());
            assertEquals(400, featureHttp(cookie, request).statusCode());

            request.put("key", "feat:True Strike").put("actionId", "use");
            response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "assassin"));
            assertEquals(4, saved.path("hope").path("on").asInt());
            assertEquals(1, saved.path("usage").path("feat:True Strike").path("used").asInt());
            assertEquals("True Strike", inbox.next("chat").path("rollSource").path("name").asText());

            ws.sendText("{\"type\":\"roll\",\"expression\":\"(1d8+2)*2\",\"source\":\"damage\",\"weapon\":\"Dagger\",\"actorId\":\"assassin\",\"toId\":\"dm\"}", true).join();
            JsonNode damage = inbox.next("roll");
            assertEquals(1, damage.path("rolls").size());
            assertEquals((damage.path("rolls").path(0).asInt() + 2) * 2, damage.path("total").asInt());
            request.set("roll", MAPPER.createObjectNode().put("id", damage.path("id").asLong()).put("ts", damage.path("ts").asLong()));
            assertEquals(400, featureHttp(cookie, request).statusCode());
            request.put("key", "feat:Marked For Death");
            assertEquals(400, featureHttp(cookie, request).statusCode());
            request.put("key", "feat:Death Strike");
            response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(5, MAPPER.readTree(store.loadSheet(campaign.getId(), "assassin")).path("stress").path("on").asInt());
            JsonNode deathReport = inbox.next("chat");
            assertEquals("dm", deathReport.path("toId").asText());
            JsonNode deathFeature = java.util.stream.StreamSupport.stream(features.spliterator(), false)
                    .filter(feature -> "Death Strike".equals(feature.path("name").asText())).findFirst().orElseThrow();
            assertEquals(deathFeature.path("name"), deathReport.path("rollSource").path("name"));
            assertEquals(deathFeature.path("text"), deathReport.path("rollSource").path("text"));
            assertEquals("Subclass specialization - Executioners Guild", deathReport.path("rollSource").path("source").asText());
            assertEquals(400, featureHttp(cookie, request).statusCode());
            for (JsonNode feature : features) ((ObjectNode) feature).put("text", "Changed after use");
            store.saveSheet(campaign.getId(), "assassin", sheet.toString());
            List<JsonNode> history = new CampaignStore(store.root()).historyTail(campaign.getId(), 50);
            assertTrue(history.contains(markReport));
            assertTrue(history.contains(deathReport));
        } finally { ws.abort(); }
    }

    @Test
    void feedValidatesFangsAndAmountPaysStressCapsTokensAndRejectsDuplicateClaims() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("vampire").name("Vampire").ownerId(playerId()).build());
        ObjectNode sheet = transformationSheet("Vampire");
        sheet.withObject("/resources").put("feedTokens", 4);
        store.saveSheet(campaign.getId(), "vampire", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "vampire").put("key", "feat:Feed").put("actionId", "feed").put("amount", 3);
            for (String weapon : List.of("Sword", "Fangs")) {
                ws.sendText(MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                        .put("expression", "2d12").put("source", "attack,action").put("weapon", weapon).put("actorId", "vampire").toString(), true).join();
                JsonNode roll = inbox.next("roll");
                request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
                if ("Sword".equals(weapon)) {
                    assertEquals(400, featureHttp(cookie, request).statusCode());
                    continue;
                }
                for (int amount : List.of(0, -1, 7)) assertEquals(400, featureHttp(cookie, request.put("amount", amount)).statusCode());
                assertEquals(sheet, MAPPER.readTree(store.loadSheet(campaign.getId(), "vampire")));
                var response = featureHttp(cookie, request.put("amount", 3));
                assertEquals(200, response.statusCode(), response.body());
                JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "vampire"));
                assertEquals(6, saved.path("resources").path("feedTokens").asInt());
                assertEquals(4, saved.path("stress").path("on").asInt());
                assertTrue(inbox.next("chat").path("text").asText().contains("Feed tokens (6/6)"));
                assertEquals(400, featureHttp(cookie, request).statusCode());
                assertEquals(6, MAPPER.readTree(new CampaignStore(store.root()).loadSheet(campaign.getId(), "vampire"))
                        .path("resources").path("feedTokens").asInt());
            }
        } finally { ws.abort(); }
    }

    /**
     * Task L2a: the live Werewolf is v2, so Wolf Form's "mark Stress" roll trigger is its after-roll rule trigger-hope-stress, claimed
     * through the v2 batch. The host pays the Stress once per roll and rejects a duplicate, as v1. Its condition (Wolf Form held, a
     * Hope result or a critical) is checked by the browser that offers the chat button; by the user's decision the host does not
     * re-check v2 after-roll conditions (see the R3 note), so the v1 test above keeps pinning the v1 host path.
     */
    @Test
    void liveV2WolfFormClaimsItsStressTriggerOncePerRoll() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("wolf").name("Wolf").ownerId(playerId()).build());
        ObjectNode sheet = transformationSheet("Werewolf");
        ObjectNode form = null;
        for (JsonNode feature : sheet.path("heritage")) if ("Wolf Form".equals(feature.path("name").asText())) form = (ObjectNode) feature;
        assertNotNull(form);
        assertTrue(form.path("automation").has("rules"), "the live Werewolf ships as v2");
        form.put("instanceId", "wolf-form");
        sheet.withArray("effects").addObject().put("id", "form").put("name", "Wolf Form").put("kind", "buff").put("until", "rest");
        store.saveSheet(campaign.getId(), "wolf", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12\",\"source\":\"action\",\"actorId\":\"wolf\"}", true).join();
            JsonNode roll = inbox.next("roll");
            int before = MAPPER.readTree(store.loadSheet(campaign.getId(), "wolf")).path("stress").path("on").asInt();
            ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "wolf").put("rule", "trigger-hope-stress")
                    .put("label", "Wolf Form");
            request.putObject("source").put("key", "wolf-form").put("name", "Wolf Form");
            request.putObject("sources").putObject("wolf-form").putNull("expected").put("kind", "heritage").put("name", "Wolf Form");
            ObjectNode spend = request.putArray("operations").addObject().put("type", "spend");
            spend.putObject("resource").putObject("resource").put("actor", "wolf").put("track", "stress");
            spend.put("amount", 1).put("before", before).put("after", before + 1);
            ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            reference.set("rolls", roll.path("rolls").deepCopy());
            reference.set("total", roll.path("total").deepCopy());
            var applied = automationBatchHttp(cookie, request);
            assertEquals(200, applied.statusCode(), applied.body());
            assertEquals(before + 1, MAPPER.readTree(store.loadSheet(campaign.getId(), "wolf")).path("stress").path("on").asInt());
            assertEquals("[\"wolf:v2:wolf-form:trigger-hope-stress\"]", savedRoll(roll).path("featureUses").toString());
            // A second claim of the same roll (v1: "This feature was already used on that roll.") changes nothing.
            ((ObjectNode) request.path("operations").path(0)).put("before", before + 1).put("after", before + 2);
            var duplicate = automationBatchHttp(cookie, request);
            assertEquals(409, duplicate.statusCode(), duplicate.body());
            assertEquals(before + 1, MAPPER.readTree(store.loadSheet(campaign.getId(), "wolf")).path("stress").path("on").asInt());
        } finally { ws.abort(); }
    }

    @Test
    void wolfHopeStressRequiresActiveFormAcceptsCriticalAndRejectsFearOrDuplicate() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("wolf").name("Wolf").ownerId(playerId()).build());
        ObjectNode sheet = transformationSheet("Werewolf");
        store.saveSheet(campaign.getId(), "wolf", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            diceSeed(0);
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12\",\"source\":\"action\",\"actorId\":\"wolf\"}", true).join();
            JsonNode fear = inbox.next("roll");
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "wolf").put("key", "feat:Wolf Form").put("actionId", "hope-stress");
            request.putObject("roll").put("id", fear.path("id").asLong()).put("ts", fear.path("ts").asLong());
            assertEquals(400, featureHttp(cookie, request).statusCode());
            sheet.withArray("effects").addObject().put("name", "Wolf Form").put("kind", "buff").put("until", "rest");
            store.saveSheet(campaign.getId(), "wolf", sheet.toString());
            assertEquals(400, featureHttp(cookie, request).statusCode());
            long seed = 0;
            while (true) {
                java.util.Random random = new java.util.Random(seed);
                if (random.nextInt(12) == random.nextInt(12)) break;
                seed++;
            }
            diceSeed(seed);
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12\",\"source\":\"action\",\"actorId\":\"wolf\"}", true).join();
            JsonNode critical = inbox.next("roll");
            request.putObject("roll").put("id", critical.path("id").asLong()).put("ts", critical.path("ts").asLong());
            var response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), "wolf")).path("stress").path("on").asInt());
            assertEquals(400, featureHttp(cookie, request).statusCode());
        } finally { ws.abort(); }
    }

    @Test
    void fearD20RollsKeepDualityAndRewardClaimsWithEitherHopeDie() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("vampire").name("Vampire").ownerId(playerId()).build());
        ObjectNode sheet = transformationSheet("Vampire");
        store.saveSheet(campaign.getId(), "vampire", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            for (int hopeSides : List.of(12, 20)) {
                sheet = transformationSheet("Vampire");
                store.saveSheet(campaign.getId(), "vampire", sheet.toString());
                long seed = 0;
                while (true) {
                    java.util.Random random = new java.util.Random(seed);
                    if (random.nextInt(hopeSides) >= random.nextInt(20)) break;
                    seed++;
                }
                diceSeed(seed);
                String expression = "1d" + hopeSides + "+1d20+2";
                ws.sendText(MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                        .put("expression", expression).put("source", "action").put("actorId", "vampire").toString(), true).join();
                JsonNode roll = inbox.next("roll");
                assertEquals("duality", roll.path("kind").asText());
                assertTrue(roll.path("rewardClaimed").isBoolean());
                var response = rewardHttp(cookie, "vampire", roll);
                assertEquals(200, response.statusCode(), response.body());
                assertEquals(400, rewardHttp(cookie, "vampire", roll).statusCode());
            }
        } finally { ws.abort(); }
    }

    @Test
    void closeKnitValidatesAmountAndAllyThenTransfersHopeAndCountsOneUse() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("source").name("Giver").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("target").name("Ally").ownerId(playerId()).build());
        ObjectNode source = communitySheet("Hearthborne");
        ObjectNode target = source.deepCopy();
        ((ObjectNode) target.path("hope")).put("on", 1);
        store.saveSheet(campaign.getId(), "source", source.toString());
        store.saveSheet(campaign.getId(), "target", target.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "source").put("key", "feat:Close-Knit")
                    .put("actionId", "use").put("targetActorId", "target").put("amount", 0);
            assertEquals(400, featureHttp(cookie, request).statusCode());
            assertEquals(400, featureHttp(cookie, request.put("amount", 6)).statusCode());
            assertEquals(source, MAPPER.readTree(store.loadSheet(campaign.getId(), "source")));
            assertEquals(400, featureHttp(cookie, request.put("amount", 1).put("targetActorId", "source")).statusCode());
            var result = featureHttp(cookie, request.put("amount", 3).put("targetActorId", "target"));
            assertEquals(200, result.statusCode(), result.body());
            assertTrue(inbox.next("chat").path("text").asText().startsWith("ACTION USED\nHearthborne - Close-Knit\n"));
            assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "source")).path("hope").path("on").asInt());
            assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), "target")).path("hope").path("on").asInt());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "source")).path("usage").path("feat:Close-Knit").path("used").asInt());
            assertEquals(400, featureHttp(cookie, request).statusCode());
        } finally { ws.abort(); }
    }

    @Test
    void closeKnitReportKeepsDefaultTextWithoutConfiguredTexts() throws Exception {
        String text = closeKnitReport(null);
        assertEquals("ACTION USED\nHearthborne - Close-Knit\nGiver\n\u2022 Gave 3 Hope to Ally.", text);
    }

    @Test
    void configuredReportTextsReplaceTitleAndLinesOfHostActions() throws Exception {
        ObjectNode texts = MAPPER.createObjectNode().put("reportTitle", "{actor} shares warmth");
        texts.putArray("report").add("{actor} gave {label}").add("{effects}").add("{missing} {{kept}}");
        String text = closeKnitReport(texts);
        String[] lines = text.split("\n");
        assertEquals("ACTION USED", lines[0]);
        assertEquals("Giver shares warmth", lines[1]);
        assertEquals("Giver", lines[2]);
        assertEquals("\u2022 Giver gave Close-Knit", lines[3]);
        assertEquals("\u2022 {missing} {kept}", lines[lines.length - 1]);
        assertTrue(lines.length > 5, text);
    }

    private String closeKnitReport(ObjectNode texts) throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("source").name("Giver").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("target").name("Ally").ownerId(playerId()).build());
        ObjectNode source = communitySheet("Hearthborne");
        ObjectNode target = source.deepCopy();
        ((ObjectNode) target.path("hope")).put("on", 1);
        store.saveSheet(campaign.getId(), "source", source.toString());
        store.saveSheet(campaign.getId(), "target", target.toString());
        if (texts != null) {
            ObjectNode catalog = (ObjectNode) MAPPER.readTree(catalogs.resolve("communities.json").toFile());
            for (JsonNode community : catalog.path("entries"))
                for (JsonNode feature : community.path("features"))
                    if ("Close-Knit".equals(feature.path("name").asText()))
                        ((ObjectNode) feature.path("automation").path("actions").get(0)).set("texts", texts);
            compendiumDir = temp.resolve("texts-compendium");
            java.nio.file.Files.createDirectories(compendiumDir);
            java.nio.file.Files.writeString(compendiumDir.resolve("communities.json"), catalog.toString());
        }
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "source").put("key", "feat:Close-Knit")
                    .put("actionId", "use").put("targetActorId", "target").put("amount", 3);
            var result = featureHttp(cookie, request);
            assertEquals(200, result.statusCode(), result.body());
            return inbox.next("chat").path("text").asText();
        } finally { ws.abort(); }
    }

    @Test
    void oasisUpdatesAnAlliesRestAndRecoveryOnlyByTheImprovementAndRejectsDuplicateAndHistoricalUses() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("source").name("Dune").ownerId(playerId()).build());
        Campaign.Player bob = Campaign.Player.builder().name("Bob").passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build();
        campaign.getPlayers().add(bob);
        campaign.getActors().add(Campaign.Actor.builder().id("target").name("Ally").ownerId(bob.getId()).build());
        store.saveSheet(campaign.getId(), "source", communitySheet("Duneborne").toString());
        store.saveSheet(campaign.getId(), "target", communitySheet("Freeborne").toString());
        String cookie = cookie();
        Inbox sourceInbox = new Inbox();
        Inbox targetInbox = new Inbox();
        WebSocket ws = connect(cookie, sourceInbox);
        WebSocket targetWs = connect(playerCookie(bob), targetInbox);
        try {
            ObjectNode chat = MAPPER.createObjectNode().put("type", "chat").put("actorId", "target")
                    .put("text", "SHORT REST\nAlly\n\u2022 Tend to Wounds on self: clears 2 HP (1d4+1 = 2)");
            chat.putArray("restDice").addObject().put("line", 0).put("expression", "1d4+1").put("value", 2)
                    .put("resource", "hp").put("recovery", 4).put("cleared", 2);
            targetWs.sendText(chat.toString(), true).join();
            JsonNode report = sourceInbox.next("chat");
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "source").put("key", "feat:Oasis")
                    .put("actionId", "reroll").put("restDie", 0);
            request.putObject("roll").put("id", report.path("id").asLong()).put("ts", report.path("ts").asLong());
            diceSeed(0);
            var result = featureHttp(cookie, request);
            assertEquals(200, result.statusCode(), result.body());
            assertEquals(1, sourceInbox.next("sheetFeature").path("usage").path("feat:Oasis").path("used").asInt());
            JsonNode updated = sourceInbox.next("chatUpdate").path("message");
            assertTrue(updated.path("text").asText().contains("2/4, kept 4"));
            assertTrue(updated.path("text").asText().contains("clears 4 HP"));
            assertEquals(2, targetInbox.next("sheetFeature").path("hp").path("on").asInt());
            assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "target")).path("hp").path("on").asInt());
            JsonNode action = sourceInbox.next("chat");
            assertTrue(action.path("text").asText().startsWith("ACTION USED\nDuneborne - Oasis - Reroll downtime die\nDune\n"));
            assertTrue(action.path("text").asText().contains("Ally's downtime die"));
            assertTrue(action.path("text").asText().contains("kept 4"));
            assertTrue(action.path("text").asText().contains("cleared 2 additional HP"));
            assertEquals(400, featureHttp(cookie, request).statusCode());
            assertTrue(new CampaignStore(store.root()).historyTail(campaign.getId(), 2).contains(updated));
            for (int previous : List.of(2, 5)) {
                chat.put("text", "SHORT REST\nAlly\n\u2022 Tend to Wounds on self: clears 2 HP (1d4+1 = " + previous + ")");
                ObjectNode die = (ObjectNode) chat.path("restDice").get(0);
                die.put("value", previous).put("recovery", 0);
                targetWs.sendText(chat.toString(), true).join();
                JsonNode cappedReport = sourceInbox.next("chat");
                request.putObject("roll").put("id", cappedReport.path("id").asLong()).put("ts", cappedReport.path("ts").asLong());
                assertEquals(400, featureHttp(cookie, request).statusCode(), "Oasis is shared across all allies' rest reports");
                ObjectNode refreshed = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "source"));
                ((ObjectNode) refreshed.path("usage")).remove("feat:Oasis");
                store.saveSheet(campaign.getId(), "source", refreshed.toString());
                diceSeed(0);
                assertEquals(200, featureHttp(cookie, request).statusCode());
                assertEquals(1, sourceInbox.next("sheetFeature").path("usage").path("feat:Oasis").path("used").asInt());
                JsonNode capped = sourceInbox.next("chatUpdate").path("message");
                assertTrue(capped.path("text").asText().contains("clears 2 HP"));
                assertTrue(capped.path("text").asText().contains("kept " + Math.max(previous, 4)));
                assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "target")).path("hp").path("on").asInt());
                assertTrue(sourceInbox.next("chat").path("text").asText().contains("No additional HP cleared."));
            }
            ObjectNode restedSource = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "source"));
            ((ObjectNode) restedSource.path("usage")).remove("feat:Oasis");
            store.saveSheet(campaign.getId(), "source", restedSource.toString());
            chat.put("actorId", "source").put("text", "SHORT REST\nDune\n\u2022 Clear Stress: clears 2 Stress (1d4+1 = 2)");
            ((ObjectNode) chat.path("restDice").get(0)).put("resource", "stress").put("value", 2).put("recovery", 4);
            ws.sendText(chat.toString(), true).join();
            JsonNode ownReport = sourceInbox.next("chat");
            request.putObject("roll").put("id", ownReport.path("id").asLong()).put("ts", ownReport.path("ts").asLong());
            diceSeed(0);
            assertEquals(200, featureHttp(cookie, request).statusCode());
            JsonNode ownState = sourceInbox.next("sheetFeature");
            assertEquals(1, ownState.path("usage").path("feat:Oasis").path("used").asInt());
            assertEquals(restedSource.path("stress").path("on").asInt() - 2, ownState.path("stress").path("on").asInt());
            assertEquals(restedSource.path("featureRevision").asInt() + 1, ownState.path("featureRevision").asInt());
            sourceInbox.next("chatUpdate");
            assertTrue(sourceInbox.next("chat").path("text").asText().contains("cleared 2 additional Stress."));
            assertEquals(400, featureHttp(cookie, request).statusCode());
            server.stop();
            server.start();
            assertEquals(400, featureHttp(cookie(), request).statusCode());
        } finally { ws.abort(); targetWs.abort(); }
    }

    @Test
    void tideFearReactionIsCappedIdempotentAndSessionOnlyAndDedicatedD20KeepsDualityAndRewards() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("source").name("Sailor").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        ((ObjectNode) sheet.path("resources")).put("tide", 2);
        store.saveSheet(campaign.getId(), "source", sheet.toString());
        server.stop();
        server.start();
        server.publish(state("m1", 0), "m1/l1");
        assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "source")).path("resources").path("tide").asInt());
        assertNull(server.newSession());
        assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "source")).path("resources").path("tide").asInt());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "source").put("key", "feat:Know the Tide").put("actionId", "gain");
            for (int i = 0; i < 4; i++) {
                diceSeed(0);
                ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12\",\"actorId\":\"source\",\"source\":\"action\"}", true).join();
                JsonNode roll = inbox.next("roll");
                assertTrue(roll.path("rolls").path(1).asInt() > roll.path("rolls").path(0).asInt());
                request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
                var result = featureHttp(cookie, request);
                assertEquals(200, result.statusCode(), result.body());
                assertEquals(Math.min(3, i + 1), inbox.next("sheetFeature").path("resources").path("tide").asInt());
                assertEquals(400, featureHttp(cookie, request).statusCode());
            }
            assertEquals(3, MAPPER.readTree(new CampaignStore(store.root()).loadSheet(campaign.getId(), "source")).path("resources").path("tide").asInt());
            long hopeSeed = 0;
            while (new java.util.Random(hopeSeed).nextInt(20) < 12) hopeSeed++;
            diceSeed(hopeSeed);
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"1d20+1d12+2\",\"actorId\":\"source\",\"source\":\"action\"}", true).join();
            JsonNode dedicated = inbox.next("roll");
            assertEquals("duality", dedicated.path("kind").asText());
            assertTrue(dedicated.path("rewardClaimed").isBoolean());
            assertEquals("1d20+1d12+2", dedicated.path("expression").asText());
            assertTrue(dedicated.path("rolls").path(0).asInt() > 12);
            var reward = rewardHttp(cookie, "source", dedicated);
            assertEquals(200, reward.statusCode(), reward.body());
            assertEquals(6, inbox.next("sheetFeature").path("hope").path("on").asInt());
        } finally { ws.abort(); }
        server.stop();
        server.start();
        assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "source")).path("resources").path("tide").asInt());
        assertNull(server.newSession());
        assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "source")).path("resources").path("tide").asInt());
    }

    private HttpResponse<String> dmCompendiumHttp(String action, JsonNode body, String token) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/dm/compendium/" + action))
                .header("Content-Type", "application/json");
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (body != null) request.POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String dmCompendiumData() throws Exception {
        compendiumDir = temp.resolve("dm-compendium");
        java.nio.file.Files.createDirectories(compendiumDir);
        java.nio.file.Files.writeString(compendiumDir.resolve("items.json"), """
                {"category":"items","label":"Items","entries":[{"id":"torch","name":"Host torch","text":"Light.","automation":{"uses":{"max":1,"per":"session"}}}]}
                """);
        java.nio.file.Files.writeString(compendiumDir.resolve("domain-cards.json"), """
                {"category":"domain-cards","label":"Domain cards","entries":[{"id":"spell","name":"Host spell","domain":"Grace","level":1,"cardType":"Spell","text":"Spell.","recall":2}]}
                """);
        campaign.getActors().add(Campaign.Actor.builder().id("target").name("Hero").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("unowned").name("NPC").build());
        store.saveSheet(campaign.getId(), "target", """
                {"className":"Bard","inventory":[],"carriedArmor":[],"carriedWeapons":[],"loadout":[],"vault":[],
                "traits":[{"name":"Presence","spellcast":true}],"notes":"Keep me"}
                """);
        return URI.create(server.dmCompendiumUrl()).getFragment();
    }

    @Test
    void dmCatalogCopiesRequireTheHostOnlyAppendAndDirectEditsRefreshExistingSheetsWithoutResettingThem() throws Exception {
        String token = dmCompendiumData();
        server.publish(state("m1", 0), "m1/l1");
        Path file = compendiumDir.resolve("items.json");
        ObjectNode document = (ObjectNode) MAPPER.readTree(file.toFile());
        document.put("format", "dmmap-daggerheart").put("version", 1);
        java.nio.file.Files.writeString(file, document.toString());
        ObjectNode savedSheet = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "target"));
        CompendiumEntries.add(savedSheet, "items", document.path("entries").get(0));
        savedSheet.putObject("hope").put("slots", 6).put("on", 2);
        savedSheet.putObject("usage").putObject("item:Host torch").put("used", 1).put("per", "session");
        store.saveSheet(campaign.getId(), "target", savedSheet.toString());
        String url = "http://127.0.0.1:" + port + "/api/dm/catalog/items";
        assertEquals(403, http.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        String cookie = cookie();
        assertEquals(403, http.send(HttpRequest.newBuilder(URI.create(url)).header("Cookie", cookie).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        var read = http.send(HttpRequest.newBuilder(URI.create(url)).header("Authorization", "Bearer " + token).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, read.statusCode(), read.body());
        JsonNode loaded = MAPPER.readTree(read.body());
        assertFalse(loaded.has("editable"));
        String unchanged = java.nio.file.Files.readString(file);
        ObjectNode edit = ((ObjectNode) loaded.path("file").path("entries").get(0)).deepCopy();
        edit.put("name", "Renamed torch").put("text", "New rules");
        ObjectNode editRequest = MAPPER.createObjectNode().put("revision", loaded.path("revision").asText()).put("existingId", "torch");
        editRequest.set("entry", edit);
        var rejectedEdit = http.send(HttpRequest.newBuilder(URI.create(url)).header("Authorization", "Bearer " + token)
                .PUT(HttpRequest.BodyPublishers.ofString(editRequest.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(400, rejectedEdit.statusCode(), rejectedEdit.body());
        assertTrue(rejectedEdit.body().contains("Edit items.json directly"), rejectedEdit.body());
        assertEquals(unchanged, java.nio.file.Files.readString(file));
        var classes = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/dm/catalog/classes"))
                .header("Authorization", "Bearer " + token).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(404, classes.statusCode(), classes.body());
        ObjectNode copy = MAPPER.createObjectNode().put("id", "torch-custom").put("name", "Host torch (custom)")
                .put("text", "Brighter.").put("variantOf", "torch");
        ObjectNode request = MAPPER.createObjectNode().put("revision", loaded.path("revision").asText()).put("existingId", "");
        request.set("entry", copy);
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello"); inbox.next("snapshot"); inbox.next("roster");
            var appended = http.send(HttpRequest.newBuilder(URI.create(url)).header("Authorization", "Bearer " + token)
                    .PUT(HttpRequest.BodyPublishers.ofString(request.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, appended.statusCode(), appended.body());
            assertEquals("catalogChanged", inbox.next("catalogChanged").path("type").asText());
            JsonNode disk = MAPPER.readTree(file.toFile());
            assertEquals(document.path("entries").get(0), disk.path("entries").get(0));
            assertEquals("torch", disk.path("entries").get(1).path("variantOf").asText());
            assertEquals(409, http.send(HttpRequest.newBuilder(URI.create(url)).header("Authorization", "Bearer " + token)
                    .PUT(HttpRequest.BodyPublishers.ofString(request.toString())).build(), HttpResponse.BodyHandlers.ofString()).statusCode());

            // Saving the sheet stores its catalog ID link, so a later direct rename stays attached.
            var linkedSheet = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/target"))
                    .header("Cookie", cookie).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, linkedSheet.statusCode(), linkedSheet.body());
            var link = saveDeathSheet(cookie, "target", (ObjectNode) MAPPER.readTree(linkedSheet.body()).path("sheet"));
            assertEquals(200, link.statusCode(), link.body());
            assertEquals("torch", MAPPER.readTree(store.loadSheet(campaign.getId(), "target"))
                    .path("inventory").get(0).path("catalog").path("id").asText());

            ObjectNode edited = (ObjectNode) disk.deepCopy();
            ObjectNode entry = (ObjectNode) edited.path("entries").get(0);
            entry.put("name", "Renamed torch").put("text", "New rules");
            entry.putObject("automation").putObject("uses").put("max", 2).put("per", "session");
            java.nio.file.Files.writeString(file, edited.toPrettyString());
            var current = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/target"))
                    .header("Cookie", cookie).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, current.statusCode(), current.body());
            JsonNode sheet = MAPPER.readTree(current.body()).path("sheet");
            assertEquals("Renamed torch", sheet.path("inventory").get(0).path("name").asText());
            assertEquals("New rules", sheet.path("inventory").get(0).path("note").asText());
            assertEquals(2, sheet.path("inventory").get(0).path("automation").path("uses").path("max").asInt());
            assertEquals(1, sheet.path("usage").path("item:Renamed torch").path("used").asInt());
            assertEquals(2, sheet.path("hope").path("on").asInt());
            assertEquals("Keep me", sheet.path("notes").asText());
            var persist = saveDeathSheet(cookie, "target", (ObjectNode) sheet);
            assertEquals(200, persist.statusCode(), persist.body());
            assertEquals("Renamed torch", MAPPER.readTree(store.loadSheet(campaign.getId(), "target")).path("inventory").get(0).path("name").asText());
        } finally { ws.abort(); }
    }

    private HttpResponse<String> dmSheetHttp(String actorId, String token, JsonNode body, String version) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/sheet/" + actorId))
                .header("Authorization", "Bearer " + token);
        if (version != null) request.header("If-Match", version);
        if (body != null) request.header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(body.toString()));
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void actorAndSheetRenamesStayInSyncAndChangeFutureChat() throws Exception {
        Campaign.Actor actor = Campaign.Actor.builder().id("hero").name("Actor").ownerId(playerId()).build();
        campaign.getActors().add(actor);
        store.save(campaign);
        store.saveSheet(campaign.getId(), actor.getId(),
                "{\"name\":\"Old sheet\",\"description\":{\"Name\":\"Old sheet\"},\"notes\":\"Keep\"}");
        String cookie = cookie();
        String token = URI.create(server.dmSheetUrl(actor.getId())).getFragment();
        Inbox inbox = new Inbox();
        WebSocket socket = connect(cookie, inbox);
        try {
            inbox.next("hello");
            socket.sendText("{\"type\":\"chat\",\"text\":\"before\"}", true).join();
            assertEquals("Actor", inbox.next("chat").path("from").asText());
            JsonNode initial = MAPPER.readTree(dmSheetHttp("hero", token, null, null).body());
            assertEquals("Actor", initial.path("sheet").path("name").asText());
            assertEquals("Actor", initial.path("sheet").path("description").path("Name").asText());
            ObjectNode edit = initial.path("sheet").deepCopy();
            edit.put("name", "Player name");
            var response = saveDeathSheet(cookie, "hero", edit);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals("Player name", store.load(campaign.getId()).actor("hero").getName());
            assertEquals("Player name", MAPPER.readTree(store.loadSheet(campaign.getId(), "hero"))
                    .path("description").path("Name").asText());
            socket.sendText("{\"type\":\"chat\",\"text\":\"after\"}", true).join();
            assertEquals("Player name", inbox.next("chat").path("from").asText());
            JsonNode playerSaved = MAPPER.readTree(response.body());
            server.renameActor("hero", "DM name");
            assertEquals("DM name", actor.getName());
            assertEquals("DM name", store.load(campaign.getId()).actor("hero").getName());
            JsonNode renamed = MAPPER.readTree(dmSheetHttp("hero", token, null, null).body());
            assertEquals("DM name", renamed.path("sheet").path("name").asText());
            assertEquals("DM name", renamed.path("sheet").path("description").path("Name").asText());
            assertEquals("Keep", renamed.path("sheet").path("notes").asText());
            assertEquals(409, dmSheetHttp("hero", token, edit, playerSaved.path("version").asText()).statusCode());
            socket.sendText("{\"type\":\"chat\",\"text\":\"DM renamed\"}", true).join();
            assertEquals("DM name", inbox.next("chat").path("from").asText());
            assertEquals("Actor", store.historyTail(campaign.getId(), 50).stream()
                    .filter(item -> "before".equals(item.path("text").asText())).findFirst().orElseThrow().path("from").asText());
            ObjectNode dmEdit = renamed.path("sheet").deepCopy();
            dmEdit.put("name", "Sheet DM name");
            dmEdit.put("longRestRevision", 1);
            assertEquals(200, dmSheetHttp("hero", token, dmEdit, renamed.path("version").asText()).statusCode());
            assertEquals("Sheet DM name", store.load(campaign.getId()).actor("hero").getName());
            assertEquals("Sheet DM name", MAPPER.readTree(store.loadSheet(campaign.getId(), "hero")).path("name").asText());
        } finally {
            socket.abort();
        }
    }

    @Test
    void renamingActorWithoutSavedSheetInvalidatesStaleSheetEdits() throws Exception {
        Campaign.Actor actor = Campaign.Actor.builder().id("new-hero").name("Before").ownerId(playerId()).build();
        campaign.getActors().add(actor);
        store.save(campaign);
        String token = URI.create(server.dmSheetUrl(actor.getId())).getFragment();
        JsonNode before = MAPPER.readTree(dmSheetHttp(actor.getId(), token, null, null).body());
        assertTrue(before.path("sheet").isNull());
        server.renameActor(actor.getId(), "After");
        assertEquals(Optional.empty(), changedActorSheets.get(actor.getId()));
        JsonNode after = MAPPER.readTree(dmSheetHttp(actor.getId(), token, null, null).body());
        assertTrue(after.path("sheet").isNull());
        assertEquals("After", after.path("name").asText());
        assertFalse(before.path("version").asText().equals(after.path("version").asText()));
        ObjectNode stale = MAPPER.createObjectNode().put("name", "Before");
        assertEquals(409, dmSheetHttp(actor.getId(), token, stale, before.path("version").asText()).statusCode());
        assertNull(store.loadSheet(campaign.getId(), actor.getId()));
    }

    @Test
    void disabledActorIsReadableButRejectsPlayerEditsAndRollsWhileDmCanEdit() throws Exception {
        dmCompendiumData();
        Campaign.Actor actor = campaign.actor("target");
        actor.setDisabled(true);
        store.save(campaign);
        assertTrue(store.load(campaign.getId()).actor("target").isDisabled());
        String cookie = cookie();
        String url = "http://localhost:" + port + "/api/sheet/target";
        var read = http.send(HttpRequest.newBuilder(URI.create(url)).header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, read.statusCode(), read.body());
        JsonNode response = MAPPER.readTree(read.body());
        assertTrue(response.path("disabled").asBoolean());
        ObjectNode edited = response.path("sheet").deepCopy();
        edited.put("notes", "Player edit");
        var save = http.send(HttpRequest.newBuilder(URI.create(url)).header("Cookie", cookie)
                .PUT(HttpRequest.BodyPublishers.ofString(edited.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(403, save.statusCode());
        assertEquals(403, featureHttp(cookie, MAPPER.createObjectNode().put("actorId", "target")
                .put("key", "feat:Example").put("actionId", "use")).statusCode());
        String dmToken = URI.create(server.dmSheetUrl("target")).getFragment();
        edited.put("notes", "DM edit");
        assertEquals(200, dmSheetHttp("target", dmToken, edited, null).statusCode());
        assertEquals("DM edit", MAPPER.readTree(store.loadSheet(campaign.getId(), "target")).path("notes").asText());
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            ws.sendText("{\"type\":\"roll\",\"actorId\":\"target\",\"expression\":\"1d6\"}", true).join();
            assertTrue(inbox.next("error").path("message").asText().contains("disabled"));
            actor.setDisabled(false);
            ws.sendText("{\"type\":\"roll\",\"actorId\":\"target\",\"expression\":\"1d6\"}", true).join();
            assertEquals("target", inbox.next("roll").path("actorId").asText());
        } finally { ws.abort(); }
        edited.put("notes", "Player edit after enabling");
        assertEquals(200, http.send(HttpRequest.newBuilder(URI.create(url)).header("Cookie", cookie)
                .PUT(HttpRequest.BodyPublishers.ofString(edited.toString())).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    @Test
    void dmSheetsAreActorScopedRevocableAndSynchronizeOfflineOwnerEdits() throws Exception {
        dmCompendiumData();
        String url = server.dmSheetUrl("target");
        String token = URI.create(url).getFragment();
        assertEquals(403, dmSheetHttp("target", "wrong", null, null).statusCode());
        assertEquals(403, dmSheetHttp("unowned", token, null, null).statusCode());
        assertThrows(IllegalArgumentException.class, () -> server.dmSheetUrl("unowned"));
        Inbox dm = new Inbox();
        WebSocket socket = http.newWebSocketBuilder().buildAsync(
                URI.create("ws://127.0.0.1:" + port + "/ws?sheet-sync=1&dm-sheet=" + token), dm).join();
        try {
            assertTrue(dm.next("hello").path("sheetSync").asBoolean());
            assertTrue(server.roster().isEmpty(), "Opening an offline owner's sheet must not connect that player");
            JsonNode initial = MAPPER.readTree(dmSheetHttp("target", token, null, null).body());
            ObjectNode edited = initial.path("sheet").deepCopy();
            edited.put("notes", "DM edit");
            var saved = dmSheetHttp("target", token, edited, initial.path("version").asText());
            assertEquals(200, saved.statusCode(), saved.body());
            assertEquals("target", dm.next("sheetChanged").path("actorId").asText());
            String version = MAPPER.readTree(saved.body()).path("version").asText();
            assertFalse(version.equals(initial.path("version").asText()));
            var stale = dmSheetHttp("target", token, edited.put("notes", "Stale"), initial.path("version").asText());
            assertEquals(409, stale.statusCode());
            assertEquals("DM edit", MAPPER.readTree(stale.body()).path("sheet").path("notes").asText());
            assertEquals("DM edit", MAPPER.readTree(store.loadSheet(campaign.getId(), "target")).path("notes").asText());
            edited.put("notes", "Player edit");
            var playerSave = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/target"))
                    .header("Cookie", cookie()).header("If-Match", version)
                    .PUT(HttpRequest.BodyPublishers.ofString(edited.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, playerSave.statusCode(), playerSave.body());
            assertEquals("target", dm.next("sheetChanged").path("actorId").asText());
            assertEquals("Player edit", MAPPER.readTree(dmSheetHttp("target", token, null, null).body()).path("sheet").path("notes").asText());
            socket.sendText("{\"type\":\"roll\",\"actorId\":\"unowned\",\"expression\":\"1d6\"}", true).join();
            assertTrue(dm.next("error").path("message").asText().contains("own character"));
            server.revokeDmSheet(url);
            assertEquals(403, dmSheetHttp("target", token, null, null).statusCode());
        } finally { socket.abort(); }
        String restartedToken = URI.create(server.dmSheetUrl("target")).getFragment();
        server.stop();
        server.start();
        assertEquals(403, dmSheetHttp("target", restartedToken, null, null).statusCode());
    }

    @Test
    void dmSheetArtworkUploadsRemainActorScopedAndRevocable() throws Exception {
        dmCompendiumData();
        String url = server.dmSheetUrl("target");
        String token = URI.create(url).getFragment();
        var bytes = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_ARGB), "png", bytes);
        byte[] image = bytes.toByteArray();
        var upload = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/actors/target/artwork"))
                .header("Authorization", "Bearer " + token).header("Content-Type", "image/png")
                .PUT(HttpRequest.BodyPublishers.ofByteArray(image)).build();
        campaign.actor("target").setDisabled(true);
        var saved = http.send(upload, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, saved.statusCode(), saved.body());
        assertFalse(MAPPER.readTree(saved.body()).path("artwork").asText().isBlank());
        assertNotNull(store.load(campaign.getId()).actor("target").getArtwork());
        var other = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/actors/unowned/artwork"))
                .header("Authorization", "Bearer " + token).header("Content-Type", "image/png")
                .PUT(HttpRequest.BodyPublishers.ofByteArray(image)).build();
        assertEquals(403, http.send(other, HttpResponse.BodyHandlers.ofString()).statusCode());
        server.revokeDmSheet(url);
        assertEquals(403, http.send(upload, HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    @Test
    void dmCompendiumRejectsMissingForgedAndPlayerCredentialsAndListsOfflineActors() throws Exception {
        String token = dmCompendiumData();
        assertEquals(403, dmCompendiumHttp("actors", null, null).statusCode());
        assertEquals(403, dmCompendiumHttp("actors", null, "wrong").statusCode());
        var playerRequest = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/dm/compendium/actors"))
                .header("Cookie", cookie()).header("X-Forwarded-For", "127.0.0.1").build();
        assertEquals(403, http.send(playerRequest, HttpResponse.BodyHandlers.ofString()).statusCode());
        JsonNode actors = MAPPER.readTree(dmCompendiumHttp("actors", null, token).body());
        assertEquals(1, actors.size());
        assertEquals("target", actors.get(0).path("id").asText());
        assertEquals("Hero (Alice)", actors.get(0).path("name").asText());
        var index = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/compendium"))
                .header("Authorization", "Bearer " + token).build();
        assertEquals(200, http.send(index, HttpResponse.BodyHandlers.ofString()).statusCode());
        assertFalse(http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/session")).build(),
                HttpResponse.BodyHandlers.ofString()).body().contains(token));
    }

    @Test
    void dmCompendiumAddsOfflinePersistsCapsAndRejectsBadTargetsAndStaleSaves() throws Exception {
        String token = dmCompendiumData();
        ObjectNode request = MAPPER.createObjectNode().put("category", "items").put("entryId", "torch").put("actorId", "target");
        request.putObject("entry").put("name", "Forged");
        ObjectNode previous = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "target"));
        assertEquals(200, dmCompendiumHttp("add", request, token).statusCode());
        JsonNode saved = MAPPER.readTree(new CampaignStore(store.root()).loadSheet(campaign.getId(), "target"));
        assertEquals("Host torch", saved.path("inventory").get(0).path("name").asText());
        assertTrue(saved.path("inventory").get(0).has("automation"));
        assertEquals("Keep me", saved.path("notes").asText());
        assertEquals(1, saved.path("inventoryRevision").asInt());
        var staleSave = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/target"))
                .header("Cookie", cookie()).PUT(HttpRequest.BodyPublishers.ofString(previous.toString())).build();
        assertEquals(409, http.send(staleSave, HttpResponse.BodyHandlers.ofString()).statusCode());
        ObjectNode capped = (ObjectNode) saved;
        ((ObjectNode) capped.path("inventory").get(0)).put("qty", 99);
        store.saveSheet(campaign.getId(), "target", capped.toString());
        assertEquals(400, dmCompendiumHttp("add", request, token).statusCode());
        assertEquals(capped, MAPPER.readTree(store.loadSheet(campaign.getId(), "target")));
        assertEquals(400, dmCompendiumHttp("add", request.put("actorId", "unowned"), token).statusCode());
        assertEquals(400, dmCompendiumHttp("add", request.put("actorId", "missing"), token).statusCode());
        assertEquals(400, dmCompendiumHttp("add", request.put("actorId", "target").put("category", "../items"), token).statusCode());
        assertEquals(400, dmCompendiumHttp("add", request.put("category", "items").put("entryId", "missing"), token).statusCode());
    }

    @Test
    void dmCompendiumLinksPublicChatAndUpdatesLiveDomainCardsWithoutGrantingTransfers() throws Exception {
        String token = dmCompendiumData();
        server.publish(state("m1", 0), "m1/l1");
        Inbox inbox = new Inbox();
        String cookie = cookie();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("snapshot");
            ObjectNode request = MAPPER.createObjectNode().put("category", "domain-cards").put("entryId", "spell").put("actorId", "target");
            assertEquals(200, dmCompendiumHttp("add", request, token).statusCode());
            JsonNode update = inbox.next("sheetInventory").path("inventory");
            assertEquals(1, update.path("compendiumRevision").asInt());
            assertEquals("Host spell", update.path("vault").get(0).path("name").asText());
            assertEquals("Presence", update.path("vault").get(0).path("spellcast").asText());
            ObjectNode oldClient = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "target"));
            oldClient.remove("compendiumRevision");
            var stale = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/target"))
                    .header("Cookie", cookie).PUT(HttpRequest.BodyPublishers.ofString(oldClient.toString())).build();
            assertEquals(409, http.send(stale, HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(200, dmCompendiumHttp("link", request, token).statusCode());
            JsonNode chat = inbox.next("chat");
            assertEquals("dm", chat.path("fromId").asText());
            assertEquals("Compendium - Domain cards", chat.path("sharedCard").path("actorName").asText());
            assertFalse(chat.path("sharedCard").has("offerQuantity"));
            assertEquals(0, chat.path("sharedCard").path("available").asInt());
            assertEquals(chat, dmMessages.getLast());
            assertTrue(new CampaignStore(store.root()).historyTail(campaign.getId(), 20).contains(chat));
        } finally { ws.abort(); }
    }

    @Test
    void allyFearReactionUpdatesTheOriginalRollAndBothSheetsWithoutASecondRoll() throws Exception {
        Campaign.Player bob = Campaign.Player.builder().name("Bob")
                .passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build();
        campaign.getPlayers().add(bob);
        campaign.getActors().add(Campaign.Actor.builder().id("caster").name("Alice").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("roller").name("Bob").ownerId(bob.getId()).build());
        String sourceJson = """
                {"featureRevision":0,"usage":{},"hope":{"on":0,"slots":5},"features":[{"name":"Hallowed Aura",
                "automation":{"uses":{"max":1,"per":"longRest"},"rollTriggers":[{"id":"hope","label":"Hallowed Aura",
                "on":"action","when":"fear","outcome":"hope","audience":"ally"}]}}]}
                """;
        String rollerJson = """
                {"featureRevision":0,"usage":{},"hope":{"on":0,"slots":5},"stress":{"on":0,"slots":6},
                "hp":{"on":0,"slots":6},"effects":[]}
                """;
        store.saveSheet(campaign.getId(), "caster", sourceJson);
        store.saveSheet(campaign.getId(), "roller", rollerJson);
        ObjectNode stale = (ObjectNode) MAPPER.readTree(sourceJson);
        String aliceCookie = cookie();
        Inbox inbox = new Inbox();
        Inbox bobInbox = new Inbox();
        WebSocket ws = connect(aliceCookie, inbox);
        String bobCookie = playerCookie(bob);
        WebSocket bobWs = connect(bobCookie, bobInbox);
        try {
            JsonNode fearRoll = null;
            for (int attempt = 0; attempt < 20; attempt++) {
                bobWs.sendText("""
                        {"type":"roll","kind":"duality","expression":"2d12","source":"action",
                        "actorId":"roller","label":"Test action"}
                        """, true).join();
                JsonNode message = inbox.next("roll");
                if (message.path("rolls").get(1).asInt() > message.path("rolls").get(0).asInt()) {
                    fearRoll = message;
                    break;
                }
            }
            assertNotNull(fearRoll, "Expected to roll Fear within a reasonable number of attempts");
            JsonNode rolledFear = java.util.Objects.requireNonNull(fearRoll);
            ObjectNode reaction = MAPPER.createObjectNode().put("actorId", "caster")
                    .put("key", "feat:Hallowed Aura").put("actionId", "hope");
            reaction.putObject("roll").put("id", rolledFear.path("id").asLong()).put("ts", rolledFear.path("ts").asLong());
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/feature"))
                    .header("Cookie", aliceCookie).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(reaction.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode(), response.body());
            JsonNode update = inbox.next("rollUpdate");
            assertEquals("hope", bobInbox.next("rollUpdate").path("outcome").asText());
            assertEquals(rolledFear.path("id").asLong(), update.path("id").asLong());
            assertEquals("hope", update.path("outcome").asText());
            JsonNode persistedRoll = store.historyTail(campaign.getId(), 50).stream()
                    .filter(entry -> entry.path("id").asLong() == rolledFear.path("id").asLong()
                            && entry.path("ts").asLong() == rolledFear.path("ts").asLong()).findFirst().orElseThrow();
            assertEquals(rolledFear.path("rolls"), persistedRoll.path("rolls"));
            assertEquals("hope", persistedRoll.path("outcome").asText());
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "roller")).path("hope").path("on").asInt());
            assertEquals(400, rewardHttp(aliceCookie, "caster", persistedRoll).statusCode());
            assertEquals(200, rewardHttp(bobCookie, "roller", persistedRoll).statusCode());
            assertEquals(1, bobInbox.next("sheetFeature").path("hope").path("on").asInt());
            assertTrue(bobInbox.next("rollUpdate").path("rewardClaimed").asBoolean());
            assertEquals(400, rewardHttp(bobCookie, "roller", persistedRoll).statusCode());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "caster")).path("usage")
                    .path("feat:Hallowed Aura").path("used").asInt());
            assertEquals(1, store.historyTail(campaign.getId(), 50).stream()
                    .filter(entry -> "chat".equals(entry.path("type").asText())
                            && entry.path("text").asText().contains("ACTION USED")).count());
            var staleSave = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/caster"))
                    .header("Cookie", aliceCookie).PUT(HttpRequest.BodyPublishers.ofString(stale.toString())).build();
            assertEquals(409, http.send(staleSave, HttpResponse.BodyHandlers.ofString()).statusCode());
        } finally {
            ws.abort();
            bobWs.abort();
        }
    }

    /**
     * G3e: v1's host gives the GM 1 Fear (capped at the campaign maximum) or removes 1, and refuses a removal while there is
     * none ("There is no GM Fear to remove."). The converted v2 steps (`changeFear`, see AutomationBatchEffectToggleAndFearTest and
     * g3e-parity.test.ts) reproduce these results, including the refusal (a `require`) and the cap.
     */
    @Test
    void v1RollTriggersGiveAndRemoveFearAsTheConvertedFearStepsDo() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("fear-caster").name("Alice").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "fear-caster", """
                {"featureRevision":0,"usage":{},"hope":{"on":0,"slots":5},"stress":{"on":0,"slots":6},"hp":{"on":0,"slots":6},
                "effects":[],"features":[{"name":"Fear Source","automation":{"rollTriggers":[
                {"id":"give","label":"Give","on":"action","giveFear":1},
                {"id":"take","label":"Take","on":"action","removeFear":1}]}}]}
                """);
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            java.util.function.BiFunction<String, JsonNode, HttpResponse<String>> trigger = (id, roll) -> {
                try {
                    ObjectNode body = MAPPER.createObjectNode().put("actorId", "fear-caster").put("key", "feat:Fear Source").put("actionId", id);
                    body.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
                    return featureHttp(cookie, body);
                } catch (Exception e) { throw new IllegalStateException(e); }
            };
            java.util.function.Supplier<JsonNode> postRoll = () -> {
                ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12\",\"source\":\"action\",\"actorId\":\"fear-caster\","
                        + "\"label\":\"Act\"}", true).join();
                try { return inbox.next("roll"); }
                catch (Exception e) { throw new IllegalStateException(e); }
            };
            campaign.setFear(0);
            HttpResponse<String> refused = trigger.apply("take", postRoll.get());
            assertEquals(400, refused.statusCode());
            assertTrue(refused.body().contains("There is no GM Fear to remove."), refused.body());
            assertEquals(0, campaign.getFear());
            assertEquals(200, trigger.apply("give", postRoll.get()).statusCode());
            assertEquals(1, campaign.getFear());
            assertEquals(200, trigger.apply("take", postRoll.get()).statusCode());
            assertEquals(0, campaign.getFear());
            campaign.setFear(Campaign.MAX_FEAR);
            assertEquals(200, trigger.apply("give", postRoll.get()).statusCode());
            assertEquals(Campaign.MAX_FEAR, campaign.getFear());
        } finally { ws.abort(); }
    }

    private HttpResponse<String> rewardHttp(String cookie, String actorId, JsonNode roll) throws Exception {
        ObjectNode body = MAPPER.createObjectNode().put("actorId", actorId);
        body.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/roll-reward"))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void pummeljoyCriticalMeleeRewardsAreAtomicCappedAndClaimedOnlyOnce() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Brawler").ownerId(playerId()).build());
        rewardSheet(2, 3);
        compendiumDir = catalogs;
        ObjectNode sheet = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        sheet.putArray("features").addObject().put("name", "Pummeljoy");
        sheet.putArray("activeWeapons").addObject().put("name", "Brawler's Strike").put("range", "Melee");
        store.saveSheet(campaign.getId(), "reward-actor", sheet.toString());
        String cookie = cookie();
        ObjectNode roll = rewardRoll(5500, 7, 7);
        roll.put("source", "attack,action").put("weapon", "Brawler's Strike");
        store.replaceHistoryEntry(campaign.getId(), 5500, 1234, roll);
        assertEquals(200, rewardHttp(cookie, "reward-actor", roll).statusCode());
        JsonNode updated = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        assertEquals(4, updated.path("hope").path("on").asInt());
        assertEquals(1, updated.path("stress").path("on").asInt());
        assertEquals(400, rewardHttp(cookie, "reward-actor", roll).statusCode());
        ObjectNode ranged = rewardRoll(5501, 7, 7);
        ranged.put("source", "attack,action").put("weapon", "Bow");
        store.replaceHistoryEntry(campaign.getId(), 5501, 1234, ranged);
        assertEquals(200, rewardHttp(cookie, "reward-actor", ranged).statusCode());
        updated = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        assertEquals(5, updated.path("hope").path("on").asInt());
        assertEquals(0, updated.path("stress").path("on").asInt());
    }

    /**
     * Task F4: the converted Pummeljoy (a v2 roll reward bonus rule) gives the same single claim as the v1 test above. The client
     * names the applicable rule; the host reads its amounts through the P4 accessor and rejects a name that is no reward rule.
     */
    @Test
    void convertedCriticalMeleeRewardJoinsTheSingleClaimLikeV1() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Brawler").ownerId(playerId()).build());
        rewardSheet(2, 3);
        ObjectNode sheet = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        // The converter output of the real Pummeljoy (written by the browser into the shared fixture), under another name so the
        // catalog's v1 copy is not read, plus an action rule that is no reward rule.
        ObjectNode feature = sheet.putArray("features").addObject().put("name", "Crushing Joy").put("instanceId", "feat-7");
        ObjectNode automation = GeneratedWeaponHostTest.fixture().get("pummeljoy").deepCopy();
        automation.withArray("rules").add(MAPPER.readTree("{\"id\":\"use\",\"label\":\"Use\",\"trigger\":{\"type\":\"action\"},\"steps\":[]}"));
        feature.set("automation", automation);
        sheet.putArray("activeWeapons").addObject().put("name", "Brawler's Strike").put("range", "Melee");
        store.saveSheet(campaign.getId(), "reward-actor", sheet.toString());
        String cookie = cookie();
        ObjectNode roll = rewardRoll(5510, 7, 7);
        roll.put("source", "attack,action").put("weapon", "Brawler's Strike");
        store.replaceHistoryEntry(campaign.getId(), 5510, 1234, roll);
        assertEquals(400, rewardHttp(cookie, "reward-actor", roll, "feat-7", "use").statusCode());
        assertEquals(400, rewardHttp(cookie, "reward-actor", roll, "feat-9", "critical-melee-reward").statusCode());
        assertEquals(200, rewardHttp(cookie, "reward-actor", roll, "feat-7", "critical-melee-reward").statusCode());
        JsonNode updated = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        assertEquals(4, updated.path("hope").path("on").asInt());
        assertEquals(1, updated.path("stress").path("on").asInt());
        assertEquals(400, rewardHttp(cookie, "reward-actor", roll, "feat-7", "critical-melee-reward").statusCode());
        // A ranged critical: the client names no bonus, so the claim is the standard one, as v1's.
        ObjectNode ranged = rewardRoll(5511, 7, 7);
        ranged.put("source", "attack,action").put("weapon", "Bow");
        store.replaceHistoryEntry(campaign.getId(), 5511, 1234, ranged);
        assertEquals(200, rewardHttp(cookie, "reward-actor", ranged).statusCode());
        updated = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        assertEquals(5, updated.path("hope").path("on").asInt());
        assertEquals(0, updated.path("stress").path("on").asInt());
    }

    private HttpResponse<String> rewardHttp(String cookie, String actorId, JsonNode roll, String source, String rule) throws Exception {
        ObjectNode body = MAPPER.createObjectNode().put("actorId", actorId);
        body.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
        body.putArray("bonuses").addObject().put("source", source).put("rule", rule);
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/roll-reward"))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofString());
    }

    private ObjectNode companionRewardSheet() throws Exception {
        compendiumDir = catalogs;
        rewardSheet(1, 3);
        ObjectNode sheet = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        var features = sheet.putArray("features");
        for (JsonNode entry : MAPPER.readTree(compendiumDir.resolve("classes.json").toFile()).path("entries"))
            if ("ranger-beastbound-foundation".equals(entry.path("id").asText()))
                for (JsonNode feature : entry.path("features")) features.add(feature.deepCopy());
        features.addObject().put("name", "Pummeljoy");
        ObjectNode companion = sheet.putObject("companion").put("name", "Ash").put("attack", "Bite").put("range", "Melee");
        companion.putObject("stress").put("on", 0).put("slots", 3);
        sheet.putArray("effects");
        sheet.putObject("usage");
        store.saveSheet(campaign.getId(), "reward-actor", sheet.toString());
        return sheet;
    }

    @Test
    void companionMeleeAttackInheritsOwnerCriticalBenefitsButNotWhenUnavailableOrOutOfRange() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Ranger").ownerId(playerId()).build());
        companionRewardSheet();
        String cookie = cookie();
        ObjectNode roll = rewardRoll(5600, 7, 7);
        roll.put("source", "companion,attack,spellcast,action").put("weapon", "Ash: Bite");
        store.replaceHistoryEntry(campaign.getId(), 5600, 1234, roll);
        assertEquals(200, rewardHttp(cookie, "reward-actor", roll).statusCode());
        JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        assertEquals(3, saved.path("hope").path("on").asInt());
        assertEquals(1, saved.path("stress").path("on").asInt());
        for (String state : List.of("range", "unavailable")) {
            ObjectNode sheet = companionRewardSheet();
            if ("range".equals(state)) ((ObjectNode) sheet.path("companion")).put("range", "Far");
            else ((ObjectNode) sheet.path("companion")).put("unavailable", true);
            store.saveSheet(campaign.getId(), "reward-actor", sheet.toString());
            long id = "range".equals(state) ? 5601 : 5602;
            ObjectNode other = rewardRoll(id, 7, 7);
            other.put("source", "companion,attack,spellcast,action").put("weapon", "Ash: Bite");
            store.replaceHistoryEntry(campaign.getId(), id, 1234, other);
            assertEquals(200, rewardHttp(cookie, "reward-actor", other).statusCode());
            saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
            assertEquals(2, saved.path("hope").path("on").asInt());
            assertEquals(2, saved.path("stress").path("on").asInt());
        }
    }

    @Test
    void companionHopeCommandOffersOnePersistedAdvantageReactionAndRejectsUnavailableCompanions() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Ranger").ownerId(playerId()).build());
        companionRewardSheet();
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            for (boolean unavailable : List.of(false, true)) {
                if (unavailable) {
                    ObjectNode sheet = companionRewardSheet();
                    ((ObjectNode) sheet.path("companion")).put("unavailable", true);
                    store.saveSheet(campaign.getId(), "reward-actor", sheet.toString());
                }
                ws.sendText("""
                        {"type":"roll","kind":"duality","expression":"2d12","source":"companion,spellcast,action","actorId":"reward-actor"}
                        """, true).join();
                ObjectNode roll = (ObjectNode) inbox.next("roll");
                roll.putArray("rolls").add(9).add(3);
                roll.put("total", 12);
                store.replaceHistoryEntry(campaign.getId(), roll.path("id").asLong(), roll.path("ts").asLong(), roll);
                ObjectNode request = MAPPER.createObjectNode().put("actorId", "reward-actor")
                        .put("key", "feat:Companion").put("actionId", "build-on-companion");
                request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
                HttpResponse<String> response = featureHttp(cookie, request);
                if (unavailable) {
                    assertEquals(400, response.statusCode());
                    assertTrue(response.body().contains("unavailable"), response.body());
                } else {
                    assertEquals(200, response.statusCode(), response.body());
                    JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
                    assertEquals("Build on companion success", saved.path("effects").path(0).path("name").asText());
                    assertEquals("advantage", saved.path("effects").path(0).path("rollOptions").path(0).path("advantage").asText());
                    assertEquals(400, featureHttp(cookie, request).statusCode());
                }
            }
        } finally { ws.abort(); }
    }

    /**
     * Task J2: the live v2 path of Beastbound's "Build on companion success" (the catalog entry is v2 since J2). The batch the
     * browser runtime builds for the after-roll rule (pinned by j2-companion-parity.test.ts) commits through the batch endpoint on
     * a posted companion command roll, persists the advantage effect, and a second claim of the same roll is refused.
     */
    @Test
    void liveV2BuildOnCompanionSuccessPersistsTheAdvantageOnceForAPostedCompanionRoll() throws Exception {
        JsonNode fixture = MAPPER.readTree(Path.of("src/test/resources/daggerheart/automation-v2/j2-companion-trigger.json").toFile());
        campaign.getActors().add(Campaign.Actor.builder().id("beast-actor").name("Ranger").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "beast-actor", fixture.path("start").toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            ws.sendText("""
                    {"type":"roll","kind":"duality","expression":"2d12","source":"companion,spellcast,action","actorId":"beast-actor"}
                    """, true).join();
            ObjectNode roll = (ObjectNode) inbox.next("roll");
            roll.putArray("rolls").add(9).add(3);
            roll.put("total", 12);
            store.replaceHistoryEntry(campaign.getId(), roll.path("id").asLong(), roll.path("ts").asLong(), roll);
            ObjectNode request = (ObjectNode) MAPPER.readTree(fixture.path("request").toString().replace("ACTOR", "beast-actor"));
            ((ObjectNode) request.path("roll")).put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            var committed = automationBatchHttp(cookie, request);
            assertEquals(200, committed.statusCode(), committed.body());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "beast-actor"));
            assertEquals(1, saved.path("effects").size());
            assertEquals("Build on companion success", saved.path("effects").path(0).path("name").asText());
            var repeated = automationBatchHttp(cookie, request);
            assertEquals(409, repeated.statusCode(), repeated.body());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "beast-actor")).path("effects").size());
        } finally { ws.abort(); }
    }

    @Test
    void comboAndFirstStrikeEachHaveOneDamageRowWithTheirOwnSource() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            for (String name : List.of("Combo Strike", "Combo Strike - Flow State: Combo Strike", "First Strike (double damage)")) {
                boolean doubled = name.startsWith("First Strike");
                ObjectNode msg = MAPPER.createObjectNode().put("type", "roll").put("source", "damage")
                        .put("expression", doubled ? "(1d8+3+0)*2" : "1d8+3+0");
                ArrayNode parts = msg.putArray("contributions");
                parts.addObject().put("label", "Sword damage").put("expression", doubled ? "(1d8)*2" : "1d8");
                parts.addObject().put("label", "Sword damage bonus").put("expression", doubled ? "(3)*2" : "3");
                ObjectNode selected = parts.addObject().put("label", name).put("expression", doubled ? "(0)*2" : "0");
                selected.putObject("rollSource").put("name", doubled ? "First Strike" : "Combo Strike")
                        .put("text", "Original feature rules").put("source", "Class");
                if (doubled) {
                    for (JsonNode part : parts) ((ObjectNode) part).putArray("notes").addObject()
                            .put("label", name).put("impact", "Double the rolled damage total");
                } else msg.putObject("damageRules").put("comboDie", 4);
                ws.sendText(msg.toString(), true).join();
                JsonNode result = inbox.next("roll");
                assertEquals(3, result.path("breakdown").size(), result.toString());
                JsonNode feature = result.path("breakdown").path(2);
                assertEquals(doubled ? "First Strike" : "Combo Strike rolls", feature.path("label").asText());
                assertEquals(doubled ? "First Strike" : "Combo Strike", feature.path("rollSource").path("name").asText());
                assertEquals("Original feature rules", feature.path("rollSource").path("text").asText());
                assertTrue(feature.path("total").asInt() > 0);
                assertEquals(3, result.path("breakdown").path(1).path("total").asInt());
                int total = 0;
                for (JsonNode part : result.path("breakdown")) total += part.path("total").asInt();
                assertEquals(result.path("total").asInt(), total);
                if (doubled) assertEquals(result.path("breakdown").path(0).path("total").asInt() + 3, feature.path("total").asInt());
            }
        } finally { ws.abort(); }
    }

    @Test
    void extraWeaponRuleDiceRetainTheFeatureSourceRatherThanTheWeapon() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            ObjectNode msg = MAPPER.createObjectNode().put("type", "roll").put("source", "damage").put("expression", "1d1");
            msg.putArray("contributions").addObject().put("label", "Weapon").put("expression", "1d1");
            ObjectNode rule = msg.putObject("damageRules").putObject("weaponRules").put("onesBonus", 10).put("label", "Rampage");
            rule.putObject("rollSource").put("name", "Rampage").put("text", "Rampage rules").put("source", "Beastform");
            ws.sendText(msg.toString(), true).join();
            JsonNode result = inbox.next("roll");
            JsonNode extra = result.path("breakdown").path(1);
            assertEquals("Rampage: extra dice", extra.path("label").asText());
            assertEquals("Rampage", extra.path("rollSource").path("name").asText());
            assertTrue(extra.path("total").asInt() > 0);
            assertEquals(1 + extra.path("total").asInt(), result.path("total").asInt());
        } finally { ws.abort(); }
    }

    @Test
    void comboSourceKeepsHostDiceOrderWhenAnotherBonusFollowsItsSelection() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            ObjectNode msg = MAPPER.createObjectNode().put("type", "roll").put("source", "damage").put("expression", "1d8+0+1d6");
            msg.putObject("damageRules").put("comboDie", 4);
            ArrayNode parts = msg.putArray("contributions");
            parts.addObject().put("label", "Sword").put("expression", "1d8");
            parts.addObject().put("label", "Combo Strike").put("expression", "0")
                    .putObject("rollSource").put("name", "Combo Strike").put("text", "Combo rules").put("source", "Brawler");
            parts.addObject().put("label", "Sneak Attack").put("expression", "1d6");
            ws.sendText(msg.toString(), true).join();
            JsonNode result = inbox.next("roll");
            assertEquals("Sneak Attack", result.path("breakdown").path(1).path("label").asText());
            assertEquals("Combo Strike rolls", result.path("breakdown").path(2).path("label").asText());
            ArrayNode faces = MAPPER.createArrayNode();
            for (JsonNode detail : result.path("breakdown")) for (JsonNode face : detail.path("rolls")) faces.add(face);
            assertEquals(result.path("rolls"), faces);
        } finally { ws.abort(); }
    }

    @Test
    void damageRowsMergeRepeatedSourcesAndRejectInvalidSourceDescriptions() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            ObjectNode msg = MAPPER.createObjectNode().put("type", "roll").put("source", "damage").put("expression", "1d8+1d6+2");
            ArrayNode parts = msg.putArray("contributions");
            parts.addObject().put("label", "Sword").put("expression", "1d8");
            for (String expression : List.of("1d6", "2")) {
                parts.addObject().put("label", "Feature").put("expression", expression)
                        .putObject("rollSource").put("name", "Feature").put("text", "Rules").put("source", "Class");
            }
            ws.sendText(msg.toString(), true).join();
            JsonNode result = inbox.next("roll");
            assertEquals(2, result.path("breakdown").size());
            JsonNode feature = result.path("breakdown").path(1);
            assertEquals("1d6+2", feature.path("expression").asText());
            assertEquals(feature.path("rolls").path(0).asInt() + 2, feature.path("total").asInt());
            assertEquals("Rules", feature.path("rollSource").path("text").asText());
            ((ObjectNode) parts.get(1).path("rollSource")).put("name", "");
            ws.sendText(msg.toString(), true).join();
            assertTrue(inbox.next("error").path("message").asText().contains("roll source"));
        } finally { ws.abort(); }
    }

    @Test
    void brawlerDamageResolvesExactingThenUnmodifiedComboOnHostWithAccurateBreakdown() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            assertTrue(inbox.next("hello").path("brawlerRolls").asBoolean());
            diceSeed(42);
            ObjectNode msg = MAPPER.createObjectNode().put("type", "roll").put("expression", "2d8+2d6+3").put("source", "damage");
            msg.putObject("damageRules").put("maximumOnes", true).put("comboDie", 4);
            msg.putArray("contributions").addObject().put("label", "Strike").put("expression", "2d8+2d6+3");
            ws.sendText(msg.toString(), true).join();
            JsonNode result = inbox.next("roll");
            int total = 0;
            for (JsonNode part : result.path("breakdown")) total += part.path("total").asInt();
            assertEquals(result.path("total").asInt(), total);
            assertEquals(2, result.path("breakdown").size());
            JsonNode combo = result.path("breakdown").path(1);
            int count = combo.path("rolls").size();
            assertTrue(count >= 2);
            assertTrue(combo.path("rolls").path(count - 1).asInt() < combo.path("rolls").path(count - 2).asInt());
            int sum = 0;
            for (JsonNode face : combo.path("rolls")) sum += face.asInt();
            assertEquals(sum, combo.path("total").asInt());
            msg.put("source", "attack").put("kind", "duality");
            ws.sendText(msg.toString(), true).join();
            assertTrue(inbox.next("error").toString().contains("only to damage"));
        } finally { ws.abort(); }
    }

    @Test
    void invigoratingChecksEachAttackOnceCapsFocusAndRequiresItsActiveStance() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("martial").name("Martial Artist").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.putObject("resources").put("focus", 5);
        var features = sheet.putArray("features");
        for (JsonNode entry : MAPPER.readTree(compendiumDir.resolve("classes.json").toFile()).path("entries"))
            if ("brawler-martial-artist-foundation".equals(entry.path("id").asText()))
                features.addAll((com.fasterxml.jackson.databind.node.ArrayNode) entry.path("features").deepCopy());
        sheet.putArray("effects").addObject().put("name", "Invigorating").put("id", "stance").put("stance", true);
        store.saveSheet(campaign.getId(), "martial", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            long seed = 0;
            while (new java.util.Random(seed).nextInt(4) != 3) seed++;
            for (int i = 0; i < 2; i++) {
                ws.sendText("""
                        {"type":"roll","kind":"duality","expression":"2d12","source":"attack,action","actorId":"martial"}
                        """, true).join();
                JsonNode roll = inbox.next("roll");
                ObjectNode request = MAPPER.createObjectNode().put("actorId", "martial").put("key", "feat:Stance Fighter").put("actionId", "invigorating");
                request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
                diceSeed(seed);
                var response = featureHttp(cookie, request);
                assertEquals(200, response.statusCode(), response.body());
                assertEquals(6, MAPPER.readTree(store.loadSheet(campaign.getId(), "martial")).path("resources").path("focus").asInt());
                assertEquals(400, featureHttp(cookie, request).statusCode());
                inbox.next("roll"); // The host's d4 check report.
            }
            sheet = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "martial"));
            sheet.putArray("effects");
            store.saveSheet(campaign.getId(), "martial", sheet.toString());
            ws.sendText("""
                    {"type":"roll","kind":"duality","expression":"2d12","source":"attack,action","actorId":"martial"}
                    """, true).join();
            JsonNode roll = inbox.next("roll");
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "martial").put("key", "feat:Stance Fighter").put("actionId", "invigorating");
            request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            assertEquals(400, featureHttp(cookie, request).statusCode());
        } finally { ws.abort(); }
    }

    private ObjectNode weaponSheet(String... weaponIds) throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("gunner").name("Gunner").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        var weapons = sheet.putArray("activeWeapons");
        for (JsonNode entry : MAPPER.readTree(compendiumDir.resolve("weapons.json").toFile()).path("entries"))
            if (List.of(weaponIds).contains(entry.path("id").asText()))
                weapons.addObject().put("name", entry.path("name").asText())
                        .put("slot", "secondary".equals(entry.path("weapon").path("slot").asText()) ? "Secondary" : "Primary")
                        .put("range", entry.path("weapon").path("range").asText())
                        .set("automation", entry.path("automation").deepCopy());
        sheet.putArray("effects");
        store.saveSheet(campaign.getId(), "gunner", sheet.toString());
        return sheet;
    }

    private static long seedFor(java.util.function.Predicate<java.util.Random> matches) {
        long seed = 0;
        while (!matches.test(new java.util.Random(seed))) seed++;
        return seed;
    }

    @Test
    void itemRollOptionsExpendTheirChargeWhenTheirOwnDieShowsTheConfiguredFace() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("caster").name("Caster").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        ObjectNode crystal = (ObjectNode) deathEntry("items.json", "Superior Alconite Crystal");
        sheet.putArray("inventory").addObject().put("name", crystal.path("name").asText()).put("type", "gear").put("qty", 1)
                .set("automation", crystal.path("automation").deepCopy());
        sheet.putObject("resources").put("superior_alconite", 1);
        sheet.putArray("effects");
        store.saveSheet(campaign.getId(), "caster", sheet.toString());
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            inbox.next("hello");
            ObjectNode msg = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality").put("expression", "2d12+1d4")
                    .put("source", "action,spellcast,trait:Knowledge,option:item:Superior Alconite Crystal:crystal").put("actorId", "caster");
            var parts = msg.putArray("contributions");
            parts.addObject().put("label", "Hope die").put("expression", "1d12");
            parts.addObject().put("label", "Fear die").put("expression", "1d12");
            parts.addObject().put("label", "Superior Alconite Crystal").put("expression", "1d4");

            diceSeed(seedFor(random -> { random.nextInt(12); random.nextInt(12); return random.nextInt(4) != 3; }));
            ws.sendText(msg.toString(), true).join();
            JsonNode kept = inbox.next("roll");
            assertFalse(kept.has("featureRoll"), kept.toString());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "caster")).path("resources").path("superior_alconite").asInt());

            diceSeed(seedFor(random -> { random.nextInt(12); random.nextInt(12); return random.nextInt(4) == 3; }));
            ws.sendText(msg.toString(), true).join();
            JsonNode expended = inbox.next("roll");
            assertTrue(expended.path("featureRoll").path("consequence").asText().contains("expended"), expended.toString());
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "caster")).path("resources").path("superior_alconite").asInt());
        } finally { ws.abort(); }
        assertEquals("Superior Alconite Crystal", OnlineSessionServer.optionContributionLabel("Superior Alconite Crystal", "Superior Alconite Crystal"));
        assertEquals("Ring - Bonus", OnlineSessionServer.optionContributionLabel("Ring", "Bonus"));
    }

    /**
     * Task RD1 released Superior Alconite Crystal as v2: its expendOn is an automatic after-roll rule of the item (option-crystal-expend)
     * that the roll owner runs on a roll carrying its option tag and commits as a batch naming the roll; v1's host expend on the posted roll
     * no longer runs for the v2 source.
     */
    @Test
    void v2SuperiorAlconiteExpendsItsChargeThroughTheAfterRollBatch() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("caster").name("Caster").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        ObjectNode crystal = (ObjectNode) deathEntry("items.json", "Superior Alconite Crystal");
        assertTrue(crystal.path("automation").has("rules"), "the live crystal is v2");
        sheet.putArray("inventory").addObject().put("name", crystal.path("name").asText()).put("type", "gear").put("qty", 1)
                .put("instanceId", "crystal").set("automation", crystal.path("automation").deepCopy());
        sheet.putObject("resources").put("superior_alconite", 1);
        sheet.putArray("effects");
        store.saveSheet(campaign.getId(), "caster", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            ObjectNode msg = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality").put("expression", "2d12+1d4")
                    .put("source", "action,spellcast,trait:Knowledge,option:item:Superior Alconite Crystal:crystal").put("actorId", "caster");
            var parts = msg.putArray("contributions");
            parts.addObject().put("label", "Hope die").put("expression", "1d12");
            parts.addObject().put("label", "Fear die").put("expression", "1d12");
            parts.addObject().put("label", "Superior Alconite Crystal").put("expression", "1d4");
            diceSeed(seedFor(random -> { random.nextInt(12); random.nextInt(12); return random.nextInt(4) == 3; }));
            ws.sendText(msg.toString(), true).join();
            JsonNode roll = inbox.next("roll");
            // The host no longer expends a v2 source's charge on its own.
            assertFalse(roll.has("featureRoll"), roll.toString());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "caster")).path("resources").path("superior_alconite").asInt());
            ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "caster")
                    .put("rule", "option-crystal-expend").put("label", "Superior Alconite Crystal");
            request.putObject("source").put("key", "crystal").put("name", "Superior Alconite Crystal");
            request.putObject("sources").putObject("crystal").putNull("expected").put("kind", "item").put("name", "Superior Alconite Crystal");
            ObjectNode change = request.putArray("operations").addObject().put("type", "change");
            change.putObject("resource").putObject("resource").put("actor", "caster").put("pool", "superior_alconite");
            change.put("operation", "set").put("requested", 0).put("amount", 1).put("before", 1).put("after", 0);
            ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            reference.set("rolls", roll.path("rolls").deepCopy());
            reference.set("total", roll.path("total").deepCopy());
            var response = automationBatchHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "caster")).path("resources").path("superior_alconite").asInt());
            // A stale second commit (the charge is already spent) changes nothing.
            assertEquals(409, automationBatchHttp(cookie, request).statusCode());
        } finally { ws.abort(); }
    }

    @Test
    void v2InvigoratingGainsFocusOnceThroughTheAfterRollBatch() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("martial").name("Martial Artist").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.putObject("resources").put("focus", 5);
        var features = sheet.putArray("features");
        for (JsonNode entry : MAPPER.readTree(compendiumDir.resolve("classes.json").toFile()).path("entries"))
            if ("brawler-martial-artist-foundation".equals(entry.path("id").asText()))
                for (JsonNode feature : entry.path("features")) {
                    // Focus (a separate feature of the subclass) declares the pool Stance Fighter binds.
                    if ("Stance Fighter".equals(feature.path("name").asText()))
                        assertTrue(feature.path("automation").has("rules"), "the live Stance Fighter is v2");
                    String name = feature.path("name").asText();
                    ObjectNode row = features.addObject().put("name", name).put("source", "Subclass foundation")
                            .put("text", "").put("instanceId", "Stance Fighter".equals(name) ? "stance-fighter" : "f" + features.size());
                    row.set("automation", feature.path("automation").deepCopy());
                }
        sheet.putArray("effects");
        store.saveSheet(campaign.getId(), "martial", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            ws.sendText("""
                    {"type":"roll","kind":"duality","expression":"2d12","source":"attack,action","actorId":"martial"}
                    """, true).join();
            JsonNode roll = inbox.next("roll");
            ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "martial")
                    .put("rule", "trigger-invigorating").put("label", "Invigorating: successful attack");
            request.putObject("source").put("key", "stance-fighter").put("name", "Stance Fighter");
            request.putObject("sources").putObject("stance-fighter").putNull("expected").put("kind", "feature").put("name", "Stance Fighter");
            ObjectNode change = request.putArray("operations").addObject().put("type", "change");
            change.putObject("resource").putObject("resource").put("actor", "martial").put("pool", "focus");
            change.put("operation", "gain").put("requested", 1).put("amount", 1).put("before", 5).put("after", 6);
            ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            reference.set("rolls", roll.path("rolls").deepCopy());
            reference.set("total", roll.path("total").deepCopy());
            var response = automationBatchHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(6, MAPPER.readTree(store.loadSheet(campaign.getId(), "martial")).path("resources").path("focus").asInt());
            // The same attack never pays twice: a second commit of the trigger for the roll is refused.
            assertEquals(409, automationBatchHttp(cookie, request).statusCode());
            assertEquals(6, MAPPER.readTree(store.loadSheet(campaign.getId(), "martial")).path("resources").path("focus").asInt());
        } finally { ws.abort(); }
    }

    @Test
    void reloadingRollsAfterNewAttacksUnloadsOnOneAndBlocksUntilReloaded() throws Exception {
        weaponSheet("blunderbuss");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            assertTrue(inbox.next("hello").path("weaponAutomation").asBoolean());
            String attack = """
                    {"type":"roll","kind":"duality","expression":"2d12","source":"attack,trait:Finesse,action","actorId":"gunner","weapon":"Blunderbuss"}
                    """;
            diceSeed(seedFor(random -> { random.nextInt(12); random.nextInt(12); return random.nextInt(6) != 0; }));
            ws.sendText(attack, true).join();
            JsonNode loaded = inbox.next("roll");
            assertTrue(loaded.path("featureRoll").path("consequence").asText().contains("stays loaded"), loaded.toString());
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "gunner")).path("effects").size());

            diceSeed(seedFor(random -> { random.nextInt(12); random.nextInt(12); return random.nextInt(6) == 0; }));
            ws.sendText(attack, true).join();
            JsonNode unloaded = inbox.next("roll");
            assertTrue(unloaded.path("featureRoll").path("consequence").asText().contains("unloaded"), unloaded.toString());
            JsonNode effect = MAPPER.readTree(store.loadSheet(campaign.getId(), "gunner")).path("effects").path(0);
            assertEquals("Blunderbuss", effect.path("unloadedWeapon").asText());
            assertEquals("Blunderbuss: Unloaded", effect.path("actions").path(0).path("endEffect").asText());
            assertEquals(1, effect.path("actions").path(0).path("cost").path("stress").asInt());

            ws.sendText(attack, true).join();
            assertTrue(inbox.next("error").toString().contains("unloaded"));
            ws.sendText(attack.replace("attack,trait", "attack,reroll,trait"), true).join();
            JsonNode reroll = inbox.next("roll");
            assertFalse(reroll.has("featureRoll"), "Rerolls of the same attack do not roll Reloading again");
        } finally { ws.abort(); }
    }

    @Test
    void weaponDamageRulesReplaceOnesAndAddExplodedDiceWithAccurateBreakdown() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            inbox.next("hello");
            diceSeed(seedFor(random -> random.nextInt(8) == 0 && random.nextInt(8) == 7));
            ObjectNode msg = MAPPER.createObjectNode().put("type", "roll").put("expression", "2d8+9").put("source", "damage");
            msg.putObject("damageRules").putObject("weaponRules").put("onesAs", 8).put("label", "Serrated");
            msg.putArray("contributions").addObject().put("label", "Curved Dagger damage").put("expression", "2d8+9");
            ws.sendText(msg.toString(), true).join();
            JsonNode serrated = inbox.next("roll");
            assertEquals(List.of(8, 8), List.of(serrated.path("rolls").path(0).asInt(), serrated.path("rolls").path(1).asInt()));
            assertEquals(25, serrated.path("total").asInt());
            assertTrue(serrated.path("breakdown").path(0).path("notes").toString().contains("Serrated"));

            diceSeed(seedFor(random -> random.nextInt(10) == 9 && random.nextInt(10) != 9));
            msg = MAPPER.createObjectNode().put("type", "roll").put("expression", "2d10+6").put("source", "damage");
            msg.putObject("damageRules").putObject("weaponRules").put("explode", "once").put("label", "Brutal");
            msg.putArray("contributions").addObject().put("label", "Knuckle Blades damage").put("expression", "2d10+6");
            ws.sendText(msg.toString(), true).join();
            JsonNode brutal = inbox.next("roll");
            assertEquals(3, brutal.path("rolls").size());
            assertEquals("Brutal: extra dice", brutal.path("breakdown").path(1).path("label").asText());
            int total = 0;
            for (JsonNode part : brutal.path("breakdown")) total += part.path("total").asInt();
            assertEquals(brutal.path("total").asInt(), total);

            msg.withObject("/damageRules/weaponRules").put("explode", "sometimes");
            ws.sendText(msg.toString(), true).join();
            assertTrue(inbox.next("error").toString().contains("weapon damage rules"));

            diceSeed(seedFor(random -> random.nextInt(10) == 0 && random.nextInt(10) != 0));
            msg = MAPPER.createObjectNode().put("type", "roll").put("expression", "2d10+4").put("source", "damage");
            msg.putObject("damageRules").putObject("weaponRules").put("onesBonus", 10).put("label", "Rampage");
            msg.putArray("contributions").addObject().put("label", "Beastform: Powerful Beast damage").put("expression", "2d10+4");
            ws.sendText(msg.toString(), true).join();
            JsonNode rampage = inbox.next("roll");
            assertEquals(3, rampage.path("rolls").size());
            assertEquals(1, rampage.path("rolls").path(0).asInt());
            assertEquals("Rampage: extra dice", rampage.path("breakdown").path(1).path("label").asText());
            total = 0;
            for (JsonNode part : rampage.path("breakdown")) total += part.path("total").asInt();
            assertEquals(rampage.path("total").asInt(), total);

            msg.withObject("/damageRules/weaponRules").put("onesBonus", 1);
            ws.sendText(msg.toString(), true).join();
            assertTrue(inbox.next("error").toString().contains("weapon damage rules"));
        } finally { ws.abort(); }
    }

    @Test
    void beastformMeleeTriggersUseTheFormWeaponInsteadOfEquippedWeapons() throws Exception {
        ObjectNode sheet = weaponSheet("scepter-of-elias");
        ObjectNode form = sheet.withArray("effects").addObject().put("name", "Beastform: Pack Predator").put("beastform", true);
        form.putObject("weapon").put("name", "Beastform: Pack Predator").put("range", "Melee").put("trait", "Strength").put("damage", "d8+2");
        var features = form.putArray("features");
        for (JsonNode entry : MAPPER.readTree(compendiumDir.resolve("classes.json").toFile()).path("entries"))
            if ("druid".equals(entry.path("id").asText()))
                for (JsonNode feature : entry.path("features"))
                    for (JsonNode category : feature.path("automation").path("beastforms"))
                        if ("Pack Predator".equals(category.path("name").asText()))
                            features.addAll((com.fasterxml.jackson.databind.node.ArrayNode) category.path("features"));
        store.saveSheet(campaign.getId(), "gunner", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            ws.sendText("""
                    {"type":"roll","kind":"duality","expression":"2d12","source":"attack,trait:Strength,action","actorId":"gunner","weapon":"Beastform: Pack Predator"}
                    """, true).join();
            JsonNode attack = inbox.next("roll");
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "gunner").put("key", "feat:Hobbling Strike").put("actionId", "hobble");
            request.putObject("roll").put("id", attack.path("id").asLong()).put("ts", attack.path("ts").asLong());
            var response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(sheet.path("stress").path("on").asInt() + 1,
                    MAPPER.readTree(store.loadSheet(campaign.getId(), "gunner")).path("stress").path("on").asInt());
        } finally { ws.abort(); }
    }

    @Test
    void weaponTriggersApplyOnlyToTheirOwnWeaponAndRunSuccessCheckSteps() throws Exception {
        ObjectNode sheet = weaponSheet("scepter-of-elias", "vorpal-shard");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            ws.sendText("""
                    {"type":"roll","kind":"duality","expression":"2d12","source":"attack,action","actorId":"gunner","weapon":"Vorpal Shard"}
                    """, true).join();
            JsonNode other = inbox.next("roll");
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "gunner").put("key", "weapon:Scepter of Elias").put("actionId", "invigorating");
            request.putObject("roll").put("id", other.path("id").asLong()).put("ts", other.path("ts").asLong());
            var rejected = featureHttp(cookie, request);
            assertEquals(400, rejected.statusCode());
            assertTrue(rejected.body().contains("only to rolls with Scepter of Elias"), rejected.body());

            ws.sendText("""
                    {"type":"roll","kind":"duality","expression":"2d12","source":"attack,action","actorId":"gunner","weapon":"Scepter of Elias"}
                    """, true).join();
            JsonNode own = inbox.next("roll");
            request.putObject("roll").put("id", own.path("id").asLong()).put("ts", own.path("ts").asLong());
            diceSeed(seedFor(random -> random.nextInt(4) == 3));
            var response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(sheet.path("stress").path("on").asInt() - 1,
                    MAPPER.readTree(store.loadSheet(campaign.getId(), "gunner")).path("stress").path("on").asInt());
            assertTrue(inbox.next("roll").toString().contains("Invigorating"));
        } finally { ws.abort(); }
    }

    private ObjectNode rewardRoll(long id, int hope, int fear) throws Exception {
        ObjectNode roll = MAPPER.createObjectNode().put("type", "roll").put("id", id).put("ts", 1234)
                .put("fromId", playerId()).put("actorId", "reward-actor").put("kind", "duality")
                .put("rewardClaimed", false);
        roll.putArray("rolls").add(hope).add(fear);
        store.appendHistoryChecked(campaign.getId(), roll);
        return roll;
    }

    private void rewardSheet(int hope, int stress) throws Exception {
        ObjectNode sheet = MAPPER.createObjectNode().put("featureRevision", 0);
        sheet.putObject("hope").put("on", hope).put("slots", 6);
        sheet.putObject("stress").put("on", stress).put("slots", 6);
        store.saveSheet(campaign.getId(), "reward-actor", sheet.toString());
    }

    @Test
    void reactionRollsCannotClaimHopeOrCriticalStressRecoveryEvenWithLegacyRewardMarker() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Hero").ownerId(playerId()).build());
        rewardSheet(3, 2);
        String cookie = cookie();
        for (int fear : new int[]{3, 10}) {
            ObjectNode roll = rewardRoll(5100 + fear, 10, fear);
            roll.put("source", "trait:Agility,reaction");
            store.replaceHistoryEntry(campaign.getId(), roll.path("id").asLong(), 1234, roll);
            var response = rewardHttp(cookie, "reward-actor", roll);
            assertEquals(400, response.statusCode());
            assertTrue(response.body().contains("Reaction rolls"), response.body());
        }
        JsonNode sheet = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        assertEquals(3, sheet.path("hope").path("on").asInt());
        assertEquals(2, sheet.path("stress").path("on").asInt());
    }

    @Test
    void rollRewardsValidateOutcomeOwnershipCapsAndPersistOneClaimAcrossReloads() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Hero").ownerId(playerId()).build());
        rewardSheet(3, 2);
        String cookie = cookie();
        ObjectNode hope = rewardRoll(5001, 10, 3);
        ObjectNode stale = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        assertEquals(200, rewardHttp(cookie, "reward-actor", hope).statusCode());
        assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("hope").path("on").asInt());
        assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("stress").path("on").asInt());
        assertEquals(400, rewardHttp(cookie, "reward-actor", hope).statusCode());
        assertTrue(new CampaignStore(store.root()).historyTail(campaign.getId(), 20).getFirst().path("rewardClaimed").asBoolean());
        var staleSave = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/reward-actor"))
                .header("Cookie", cookie).PUT(HttpRequest.BodyPublishers.ofString(stale.toString())).build();
        assertEquals(409, http.send(staleSave, HttpResponse.BodyHandlers.ofString()).statusCode());

        assertEquals(400, rewardHttp(cookie, "reward-actor", rewardRoll(5002, 2, 11)).statusCode());
        ObjectNode converted = rewardRoll(5003, 2, 11);
        converted.put("outcome", "hope");
        store.replaceHistoryEntry(campaign.getId(), 5003, 1234, converted);
        assertEquals(200, rewardHttp(cookie, "reward-actor", converted).statusCode());
        assertEquals(5, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("hope").path("on").asInt());

        ObjectNode nonDuality = rewardRoll(5004, 10, 3);
        nonDuality.put("kind", "dice");
        store.replaceHistoryEntry(campaign.getId(), 5004, 1234, nonDuality);
        assertEquals(400, rewardHttp(cookie, "reward-actor", nonDuality).statusCode());
        ObjectNode legacy = rewardRoll(5005, 10, 3);
        legacy.remove("rewardClaimed");
        store.replaceHistoryEntry(campaign.getId(), 5005, 1234, legacy);
        assertEquals(400, rewardHttp(cookie, "reward-actor", legacy).statusCode());
        ObjectNode otherRoller = rewardRoll(5006, 10, 3);
        otherRoller.put("fromId", "someone-else");
        store.replaceHistoryEntry(campaign.getId(), 5006, 1234, otherRoller);
        assertEquals(400, rewardHttp(cookie, "reward-actor", otherRoller).statusCode());
        assertEquals(400, rewardHttp(cookie, "not-owned", hope).statusCode());

        rewardSheet(6, 2);
        ObjectNode capped = rewardRoll(5007, 10, 3);
        assertEquals(400, rewardHttp(cookie, "reward-actor", capped).statusCode());
        assertFalse(store.historyTail(campaign.getId(), 20).getLast().path("rewardClaimed").asBoolean());
        ObjectNode critical = rewardRoll(5008, 8, 8);
        assertEquals(200, rewardHttp(cookie, "reward-actor", critical).statusCode());
        JsonNode sheet = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        assertEquals(6, sheet.path("hope").path("on").asInt());
        assertEquals(1, sheet.path("stress").path("on").asInt());
        assertEquals(400, rewardHttp(cookie, "reward-actor", critical).statusCode());
        rewardSheet(6, 0);
        assertEquals(400, rewardHttp(cookie, "reward-actor", rewardRoll(5009, 8, 8)).statusCode());
        rewardSheet(5, 1);
        assertEquals(200, rewardHttp(cookie, "reward-actor", rewardRoll(5010, 8, 8)).statusCode());
        sheet = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        assertEquals(6, sheet.path("hope").path("on").asInt());
        assertEquals(0, sheet.path("stress").path("on").asInt());
    }

    @Test
    void newDualityRollAdvertisesRewardAndClaimSynchronizesChatAndSheet() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Hero").ownerId(playerId()).build());
        rewardSheet(0, 2);
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            assertTrue(inbox.next("hello").path("rollRewards").asBoolean());
            ws.sendText("""
                    {"type":"roll","kind":"duality","expression":"2d12","source":"trait:Agility,reaction","actorId":"reward-actor"}
                    """, true).join();
            JsonNode reaction = inbox.next("roll");
            assertEquals("trait:Agility,reaction", reaction.path("source").asText());
            assertEquals("duality", reaction.path("kind").asText());
            assertFalse(reaction.has("rewardClaimed"));
            assertEquals(400, rewardHttp(cookie, "reward-actor", reaction).statusCode());
            JsonNode roll = null;
            for (int attempt = 0; attempt < 50; attempt++) {
                ws.sendText("""
                        {"type":"roll","kind":"duality","expression":"2d12","source":"action","actorId":"reward-actor"}
                        """, true).join();
                JsonNode message = inbox.next("roll");
                assertTrue(message.path("rewardClaimed").isBoolean());
                if (message.path("rolls").path(0).asInt() >= message.path("rolls").path(1).asInt()) {
                    roll = message;
                    break;
                }
            }
            assertNotNull(roll);
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("hope").path("on").asInt());
            assertEquals(200, rewardHttp(cookie, "reward-actor", roll).statusCode());
            assertEquals(1, inbox.next("sheetFeature").path("hope").path("on").asInt());
            JsonNode update = inbox.next("rollUpdate");
            assertTrue(update.path("rewardClaimed").asBoolean());
            assertEquals(roll.path("id"), update.path("id"));
            assertTrue(dmMessages.stream().anyMatch(m -> "rollUpdate".equals(m.path("type").asText())
                    && m.path("rewardClaimed").asBoolean()));
        } finally { ws.abort(); }
    }

    @Test
    void simultaneousRewardClaimsGrantOnlyOnce() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Hero").ownerId(playerId()).build());
        rewardSheet(0, 2);
        JsonNode roll = rewardRoll(6001, 7, 7);
        String cookie = cookie();
        ObjectNode body = MAPPER.createObjectNode().put("actorId", "reward-actor");
        body.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/roll-reward"))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
        var first = http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        var second = http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(List.of(200, 400), java.util.stream.Stream.of(first.join().statusCode(), second.join().statusCode()).sorted().toList());
        JsonNode sheet = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        assertEquals(1, sheet.path("hope").path("on").asInt());
        assertEquals(1, sheet.path("stress").path("on").asInt());
        assertEquals(1, sheet.path("featureRevision").asInt());
    }

    @Test
    void hpRecoveryReportsKeepOnlyMeaningfulBreakdowns() {
        assertEquals("Cleared 1 HP.", OnlineSessionServer.hpRecoveryReport(1, MAPPER.valueToTree(1), 1));
        assertEquals("Cleared 0 HP.", OnlineSessionServer.hpRecoveryReport(0, MAPPER.valueToTree(" 1 "), 1));
        assertEquals("Cleared 1 HP (1d4 = 3).", OnlineSessionServer.hpRecoveryReport(1, MAPPER.valueToTree("1d4"), 3));
        assertEquals("Cleared 1 HP (@level = 2).", OnlineSessionServer.hpRecoveryReport(1, MAPPER.valueToTree("@level"), 2));
    }

    @Test
    void arcanaTouchedSwapRequiresFourActiveCardsAndSharesRestLimit() throws Exception {
        ObjectNode caster = communitySheet("Seaborne");
        JsonNode card = java.util.stream.StreamSupport.stream(
                MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile()).path("entries").spliterator(), false)
                .filter(item -> "arcana-touched".equals(item.path("id").asText())).findFirst().orElseThrow();
        var loadout = caster.putArray("loadout");
        loadout.add(card.deepCopy());
        loadout.addObject().put("name", "A").put("domain", "Arcana");
        loadout.addObject().put("name", "B").put("domain", "arcana");
        JsonNode fourth = MAPPER.createObjectNode().put("name", "C").put("domain", "Arcana");
        caster.putArray("vault").add(fourth);
        campaign.getActors().add(Campaign.Actor.builder().id("arcana").name("Caster").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "arcana", caster.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket socket = connect(cookie, inbox);
        try {
            long seed = 0;
            while (true) {
                var random = new java.util.Random(seed);
                if (random.nextInt(12) != random.nextInt(12)) break;
                seed++;
            }
            diceSeed(seed);
            socket.sendText(MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                    .put("actorId", "arcana").put("expression", "2d12").put("source", "action").toString(), true).join();
            JsonNode roll = inbox.next("roll");
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "arcana").put("key", "card:Arcana-Touched").put("actionId", "swap");
            request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            assertEquals(400, featureHttp(cookie, request).statusCode());
            caster.withArray("loadout").add(fourth);
            caster.withArray("vault").removeAll();
            store.saveSheet(campaign.getId(), "arcana", caster.toString());
            var result = featureHttp(cookie, request);
            assertEquals(200, result.statusCode(), result.body());
            JsonNode updated = inbox.next("rollUpdate");
            assertEquals(roll.path("rolls").get(0), updated.path("rolls").get(1));
            assertEquals(roll.path("rolls").get(1), updated.path("rolls").get(0));
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "arcana")).path("usage").path("card:Arcana-Touched").path("used").asInt());
            assertEquals(400, featureHttp(cookie, request).statusCode());
        } finally { socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").join(); }
    }

    @Test
    void dreadTouchedPreventsFearOnlyForEligibleRollsWithoutUsingRestBonus() throws Exception {
        ObjectNode caster = communitySheet("Seaborne");
        JsonNode card = java.util.stream.StreamSupport.stream(
                MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile()).path("entries").spliterator(), false)
                .filter(item -> "dread-touched".equals(item.path("id").asText())).findFirst().orElseThrow();
        var loadout = caster.putArray("loadout");
        loadout.add(card.deepCopy());
        loadout.addObject().put("name", "A").put("domain", "Dread");
        loadout.addObject().put("name", "B").put("domain", "dread");
        JsonNode fourth = MAPPER.createObjectNode().put("name", "C").put("domain", "Dread");
        caster.putArray("vault").add(fourth);
        caster.withObject("/usage").putObject("card:Dread-Touched").put("used", 1).put("per", "rest");
        campaign.getActors().add(Campaign.Actor.builder().id("dread").name("Caster").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "dread", caster.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket socket = connect(cookie, inbox);
        try {
            long seed = 0;
            while (true) {
                var random = new java.util.Random(seed);
                if (random.nextInt(12) < random.nextInt(12)) break;
                seed++;
            }
            diceSeed(seed);
            ObjectNode msg = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                    .put("actorId", "dread").put("expression", "2d12").put("source", "action").put("difficulty", 100);
            socket.sendText(msg.toString(), true).join();
            JsonNode roll = inbox.next("roll");
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "dread").put("key", "card:Dread-Touched").put("actionId", "prevent-fear");
            request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            assertEquals(400, featureHttp(cookie, request).statusCode());
            caster.withArray("loadout").add(fourth);
            caster.withArray("vault").removeAll();
            store.saveSheet(campaign.getId(), "dread", caster.toString());
            assertEquals(400, featureHttp(cookie, request).statusCode());
            diceSeed(seed);
            msg.remove("difficulty");
            socket.sendText(msg.toString(), true).join();
            roll = inbox.next("roll");
            request.withObject("/roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            var result = featureHttp(cookie, request);
            assertEquals(200, result.statusCode(), result.body());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "dread"));
            assertEquals(5, saved.path("stress").path("on").asInt());
            assertEquals(1, saved.path("usage").path("card:Dread-Touched").path("used").asInt());
            assertEquals(400, featureHttp(cookie, request).statusCode());
        } finally { socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").join(); }
    }

    @Test
    void banishRollStoresHighestDieAndRejectsInactiveCardAndNonpositiveTrait() throws Exception {
        ObjectNode caster = communitySheet("Seaborne");
        caster.putArray("traits").addObject().put("name", "Knowledge").put("mod", 3).put("spellcast", true);
        JsonNode card = java.util.stream.StreamSupport.stream(
                MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile()).path("entries").spliterator(), false)
                .filter(item -> "banish".equals(item.path("id").asText())).findFirst().orElseThrow();
        caster.putArray("loadout").add(card.deepCopy());
        caster.putArray("vault");
        campaign.getActors().add(Campaign.Actor.builder().id("banish").name("Caster").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "banish", caster.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket socket = connect(cookie, inbox);
        try {
            ObjectNode message = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                    .put("actorId", "banish").put("expression", "2d12")
                    .put("source", "action,spellcast,card:Banish");
            socket.sendText(message.toString(), true).join();
            JsonNode original = inbox.next("roll");
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "banish").put("key", "card:Banish").put("actionId", "difficulty");
            request.putObject("roll").put("id", original.path("id").asLong()).put("ts", original.path("ts").asLong());
            caster.withArray("loadout").removeAll();
            caster.withArray("vault").add(card.deepCopy());
            store.saveSheet(campaign.getId(), "banish", caster.toString());
            assertEquals(400, featureHttp(cookie, request).statusCode());
            caster.withArray("loadout").add(card.deepCopy());
            caster.withArray("vault").removeAll();
            ((ObjectNode) caster.path("traits").get(0)).put("mod", 0);
            store.saveSheet(campaign.getId(), "banish", caster.toString());
            assertEquals(400, featureHttp(cookie, request).statusCode());
            ((ObjectNode) caster.path("traits").get(0)).put("mod", 3);
            store.saveSheet(campaign.getId(), "banish", caster.toString());
            var result = featureHttp(cookie, request);
            assertEquals(200, result.statusCode(), result.body());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "banish"));
            int difficulty = saved.path("loadout").get(0).path("banishDifficulty").asInt();
            assertEquals(1, saved.path("compendiumRevision").asInt());
            JsonNode rolled = inbox.next("roll");
            assertEquals("3d20", rolled.path("expression").asText());
            int highest = java.util.stream.StreamSupport.stream(rolled.path("rolls").spliterator(), false)
                    .mapToInt(JsonNode::asInt).max().orElseThrow();
            assertEquals(highest, difficulty);
            assertEquals(400, featureHttp(cookie, request).statusCode());
        } finally { socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").join(); }
    }

    /**
     * Task N2: the v1 host Banish branch against the shared fixture banish-parity.json, which n2-banish-parity.test.ts
     * asserts against the converted v2 trigger: the d20 faces, the stored difficulty, the report and the errors.
     */
    @Test
    void banishHostRollMatchesTheSharedParityFixture() throws Exception {
        compendiumDir = catalogs;
        JsonNode fixture = MAPPER.readTree(getClass().getResource("/daggerheart/automation-v2/banish-parity.json"));
        JsonNode card = java.util.stream.StreamSupport.stream(
                MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile()).path("entries").spliterator(), false)
                .filter(item -> "banish".equals(item.path("id").asText())).findFirst().orElseThrow();
        campaign.getActors().add(Campaign.Actor.builder().id("banish-parity").name("Caster").ownerId(playerId()).build());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket socket = connect(cookie, inbox);
        var field = OnlineSessionServer.class.getDeclaredField("diceRandom");
        field.setAccessible(true);
        java.util.Random original = (java.util.Random) field.get(server);
        try {
            for (JsonNode item : fixture.path("cases")) {
                String name = item.path("name").asText();
                ObjectNode caster = communitySheet("Seaborne");
                caster.putArray("traits").addObject().put("name", "Knowledge").put("mod", item.path("spellcast").asInt()).put("spellcast", true);
                caster.putArray("loadout").add(card.deepCopy());
                caster.putArray("vault");
                store.saveSheet(campaign.getId(), "banish-parity", caster.toString());
                field.set(server, original);
                socket.sendText(MAPPER.createObjectNode().put("type", "roll").put("kind", "duality").put("actorId", "banish-parity")
                        .put("expression", "2d12").put("source", "action,spellcast,card:Banish").toString(), true).join();
                JsonNode posted = inbox.next("roll");
                java.util.Iterator<JsonNode> faces = item.path("faces").iterator();
                field.set(server, new java.util.Random() {
                    @Override public int nextInt(int bound) { return faces.hasNext() ? faces.next().asInt() - 1 : 0; }
                });
                ObjectNode request = MAPPER.createObjectNode().put("actorId", "banish-parity").put("key", "card:Banish").put("actionId", "difficulty");
                request.putObject("roll").put("id", posted.path("id").asLong()).put("ts", posted.path("ts").asLong());
                var response = featureHttp(cookie, request);
                JsonNode expected = item.path("v1");
                JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "banish-parity"));
                if (expected.has("error")) {
                    assertEquals(400, response.statusCode(), name);
                    assertTrue(response.body().contains(expected.path("error").asText()), name + ": " + response.body());
                    assertTrue(saved.path("loadout").get(0).path("banishDifficulty").isMissingNode(), name);
                    continue;
                }
                assertEquals(200, response.statusCode(), name + ": " + response.body());
                assertEquals(expected.path("stored").asInt(), saved.path("loadout").get(0).path("banishDifficulty").asInt(), name);
                JsonNode rolled = inbox.next("roll");
                assertEquals(expected.path("expression").asText(), rolled.path("expression").asText(), name);
                assertEquals(item.path("faces").toString(), rolled.path("rolls").toString(), name);
                assertTrue(rolled.toString().contains(expected.path("report").asText()), name + ": " + rolled);
            }
        } finally {
            field.set(server, original);
            socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").join();
        }
    }

    @Test
    void hometSpellsTrackOnlySuccessfulRollsSeparately() throws Exception {
        ObjectNode caster = communitySheet("Seaborne");
        JsonNode card = java.util.stream.StreamSupport.stream(
                MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile()).path("entries").spliterator(), false)
                .filter(item -> "book-of-homet".equals(item.path("id").asText())).findFirst().orElseThrow();
        caster.putArray("loadout").add(card.deepCopy());
        caster.putArray("vault");
        campaign.getActors().add(Campaign.Actor.builder().id("homet").name("Caster").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "homet", caster.toString());
        Inbox inbox = new Inbox();
        WebSocket socket = connect(cookie(), inbox);
        try {
            long seed = 0;
            while (true) {
                var random = new java.util.Random(seed);
                if (random.nextInt(12) != random.nextInt(12)) break;
                seed++;
            }
            diceSeed(seed);
            ObjectNode message = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                    .put("actorId", "homet").put("expression", "2d12-30")
                    .put("source", "action,spellcast,card:Book of Homet,card:Pass Through").put("difficulty", 1);
            socket.sendText(message.toString(), true).join();
            assertEquals(13, inbox.next("roll").path("difficulty").asInt());
            assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "homet")).path("usage").isEmpty());
            message.put("expression", "2d12+30");
            socket.sendText(message.toString(), true).join();
            assertEquals(1, inbox.next("sheetFeature").path("usage").path("card:Book of Homet/Pass Through").path("used").asInt());
            assertEquals(13, inbox.next("roll").path("difficulty").asInt());
            message.put("source", "action,spellcast,card:Book of Homet,card:Plane Gate");
            socket.sendText(message.toString(), true).join();
            JsonNode sheet = inbox.next("sheetFeature");
            assertEquals(1, sheet.path("usage").path("card:Book of Homet/Pass Through").path("used").asInt());
            assertEquals(1, sheet.path("usage").path("card:Book of Homet/Plane Gate").path("used").asInt());
            assertEquals(14, inbox.next("roll").path("difficulty").asInt());
            socket.sendText(message.toString(), true).join();
            assertTrue(inbox.next("error").path("message").asText().contains("no uses remaining"));
            ObjectNode saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "homet"));
            saved.withArray("loadout").removeAll();
            saved.withArray("vault").add(card.deepCopy());
            store.saveSheet(campaign.getId(), "homet", saved.toString());
            socket.sendText(message.toString(), true).join();
            assertTrue(inbox.next("error").path("message").asText().contains("active loadout"));
            saved.withArray("vault").removeAll();
            store.saveSheet(campaign.getId(), "homet", saved.toString());
            socket.sendText(message.toString(), true).join();
            assertTrue(inbox.next("error").path("message").asText().contains("active loadout"));
        } finally { socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").join(); }
    }

    @Test
    void runicLockConsumesItsRestUseOnlyOnSuccess() throws Exception {
        ObjectNode caster = communitySheet("Seaborne");
        JsonNode card = java.util.stream.StreamSupport.stream(
                MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile()).path("entries").spliterator(), false)
                .filter(item -> "book-of-vagras".equals(item.path("id").asText())).findFirst().orElseThrow();
        caster.putArray("loadout").add(card.deepCopy());
        caster.putArray("vault");
        campaign.getActors().add(Campaign.Actor.builder().id("runic").name("Caster").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "runic", caster.toString());
        Inbox inbox = new Inbox();
        WebSocket socket = connect(cookie(), inbox);
        try {
            long seed = 0;
            while (true) {
                var random = new java.util.Random(seed);
                if (random.nextInt(12) != random.nextInt(12)) break;
                seed++;
            }
            diceSeed(seed);
            ObjectNode msg = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                    .put("actorId", "runic").put("expression", "2d12-30")
                    .put("source", "action,spellcast,card:Book of Vagras,card:Runic Lock");
            socket.sendText(msg.toString(), true).join();
            assertEquals(15, inbox.next("roll").path("difficulty").asInt());
            assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "runic")).path("usage").isEmpty());
            diceSeed(seed);
            msg.put("expression", "2d12+30");
            socket.sendText(msg.toString(), true).join();
            assertEquals(1, inbox.next("sheetFeature").path("usage").path("card:Book of Vagras/Runic Lock").path("used").asInt());
            assertEquals(15, inbox.next("roll").path("difficulty").asInt());
            socket.sendText(msg.toString(), true).join();
            assertTrue(inbox.next("error").path("message").asText().contains("no uses remaining"));
        } finally { socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").join(); }
    }

    @Test
    void glancingBlowAtomicallyPaysOnceAndRollsOnlyTheFailedAttacksWeaponPrivately() throws Exception {
        ObjectNode fighter = communitySheet("Seaborne");
        JsonNode card = java.util.stream.StreamSupport.stream(
                MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile()).path("entries").spliterator(), false)
                .filter(item -> "glancing-blow".equals(item.path("id").asText())).findFirst().orElseThrow();
        fighter.withArray("loadout").add(card.deepCopy());
        fighter.withObject("/proficiency").put("on", 5);
        fighter.withObject("/stress").put("on", 6).put("slots", 6);
        fighter.putArray("activeWeapons").addObject().put("name", "Blade").put("slot", "Primary")
                .put("damage", "d8+2").put("damageType", "physical");
        campaign.getActors().add(Campaign.Actor.builder().id("fighter").name("Fighter").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "fighter", fighter.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket socket = connect(cookie, inbox);
        try {
            assertTrue(inbox.next("hello").path("glancingBlowDamage").asBoolean());
            diceSeed(0);
            ObjectNode message = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                    .put("actorId", "fighter").put("source", "action,attack").put("weapon", "Blade")
                    .put("difficulty", 99).put("expression", "2d12").put("toId", "dm");
            socket.sendText(message.toString(), true).join();
            JsonNode attack = inbox.next("roll");
            assertTrue(attack.path("rolls").path(0).asInt() != attack.path("rolls").path(1).asInt());
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "fighter").put("key", "card:Glancing Blow")
                    .put("actionId", "use").put("expression", "99d20").put("proficiency", 99);
            request.putObject("roll").put("id", attack.path("id").asLong()).put("ts", attack.path("ts").asLong());
            int before = store.historyTail(campaign.getId(), 100).size();
            assertEquals(400, featureHttp(cookie, request).statusCode());
            assertEquals(before, store.historyTail(campaign.getId(), 100).size());
            assertEquals(6, MAPPER.readTree(store.loadSheet(campaign.getId(), "fighter")).path("stress").path("on").asInt());
            fighter.withObject("/stress").put("on", 0);
            store.saveSheet(campaign.getId(), "fighter", fighter.toString());
            var response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            JsonNode damage = inbox.next("roll");
            assertEquals("3d8+2", damage.path("expression").asText());
            assertEquals(3, damage.path("rolls").size());
            assertEquals("Blade", damage.path("weapon").asText());
            assertEquals("dm", damage.path("toId").asText());
            assertEquals(attack.path("id"), damage.path("linkedAttack").path("id"));
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "fighter")).path("stress").path("on").asInt());
            assertEquals(before + 1, store.historyTail(campaign.getId(), 100).size());
            assertEquals(400, featureHttp(cookie, request).statusCode());
            assertEquals(before + 1, store.historyTail(campaign.getId(), 100).size());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "fighter")).path("stress").path("on").asInt());
            message.put("difficulty", 1);
            socket.sendText(message.toString(), true).join();
            JsonNode success = inbox.next("roll");
            request.withObject("/roll").put("id", success.path("id").asLong()).put("ts", success.path("ts").asLong());
            assertEquals(400, featureHttp(cookie, request).statusCode());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "fighter")).path("stress").path("on").asInt());
        } finally { socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").join(); }
    }

    @Test
    void glancingBlowAcceptsNormalDamageOptionsButRejectsStaleOrForgedWeaponPoolsWithoutCost() throws Exception {
        ObjectNode fighter = communitySheet("Seaborne");
        JsonNode card = java.util.stream.StreamSupport.stream(
                MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile()).path("entries").spliterator(), false)
                .filter(item -> "glancing-blow".equals(item.path("id").asText())).findFirst().orElseThrow();
        fighter.withArray("loadout").add(card.deepCopy());
        fighter.withObject("/proficiency").put("on", 5);
        fighter.withObject("/stress").put("on", 0).put("slots", 6);
        fighter.putArray("activeWeapons").addObject().put("name", "Blade").put("slot", "Primary")
                .put("damage", "d8+2").put("damageType", "physical");
        ObjectNode effect = fighter.withArray("effects").addObject().put("id", "empowered").put("name", "Empowered");
        effect.putArray("rollOptions").addObject().put("id", "double").put("label", "Double damage")
                .put("roll", "damage").put("multiplier", 2).put("maximizeDie", true);
        campaign.getActors().add(Campaign.Actor.builder().id("fighter").name("Fighter").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "fighter", fighter.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket socket = connect(cookie, inbox);
        try {
            diceSeed(0);
            ObjectNode message = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                    .put("actorId", "fighter").put("source", "action,attack").put("weapon", "Blade")
                    .put("difficulty", 99).put("expression", "2d12").put("toId", "dm");
            socket.sendText(message.toString(), true).join();
            JsonNode attack = inbox.next("roll");
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "fighter").put("key", "card:Glancing Blow")
                    .put("actionId", "use");
            request.putObject("roll").put("id", attack.path("id").asLong()).put("ts", attack.path("ts").asLong());
            ObjectNode damage = request.putObject("damage").put("expression", "(2d8+8+2+1d6+4)*2");
            ObjectNode context = damage.putObject("weaponDamage").put("proficiency", 3)
                    .put("proficiencyBonus", 0).put("multiplier", 2).put("maximizeDie", 0);
            context.putArray("options").addObject().put("key", "effect:empowered").put("id", "double");
            var contributions = damage.putArray("contributions");
            contributions.addObject().put("label", "Blade damage (Proficiency 3)").put("expression", "(2d8+8)*2");
            contributions.addObject().put("label", "Blade damage bonus").put("expression", "(2)*2");
            contributions.addObject().put("label", "Other damage option").put("expression", "(1d6+4)*2");
            int before = store.historyTail(campaign.getId(), 100).size();
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "fighter")).path("stress").path("on").asInt());
            context.put("proficiency", 99);
            assertEquals(400, featureHttp(cookie, request).statusCode());
            context.put("proficiency", 3);
            ((ObjectNode) contributions.get(0)).put("expression", "(99d20)*2");
            assertEquals(400, featureHttp(cookie, request).statusCode());
            ((ObjectNode) contributions.get(0)).put("expression", "(2d8+8)*2");
            damage.put("expression", "99d20");
            assertEquals(400, featureHttp(cookie, request).statusCode());
            damage.put("expression", "(2d8+8+2+1d6+4)*2");
            assertEquals(before, store.historyTail(campaign.getId(), 100).size());
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "fighter")).path("stress").path("on").asInt());
            var response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            JsonNode rolled = inbox.next("roll");
            assertEquals("(2d8+8+2+1d6+4)*2", rolled.path("expression").asText());
            assertEquals(3, rolled.path("rolls").size());
            assertEquals(3, rolled.path("breakdown").size());
            assertEquals("dm", rolled.path("toId").asText());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "fighter")).path("stress").path("on").asInt());
            assertEquals(400, featureHttp(cookie, request).statusCode());
            assertEquals(before + 1, store.historyTail(campaign.getId(), 100).size());
            diceSeed(0);
            socket.sendText(message.toString(), true).join();
            JsonNode disconnectedAttack = inbox.next("roll");
            request.withObject("/roll").put("id", disconnectedAttack.path("id").asLong())
                    .put("ts", disconnectedAttack.path("ts").asLong());
            socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").join();
            awaitConnections(0);
            assertEquals(400, featureHttp(cookie, request).statusCode());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "fighter")).path("stress").path("on").asInt());
        } finally { if (!socket.isOutputClosed()) socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").join(); }
    }

    /**
     * Task R2 (carried D2-c1): the half-Proficiency weapon-damage path reads the selected v2 options ({source, rule}) through the
     * P4 accessor, so a v2 option's Proficiency, maximized die and multiplier are accepted as a v1 option's are.
     */
    @Test
    void glancingBlowAcceptsV2DamageOptionsReadThroughTheAccessor() throws Exception {
        ObjectNode fighter = communitySheet("Seaborne");
        JsonNode card = java.util.stream.StreamSupport.stream(
                MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile()).path("entries").spliterator(), false)
                .filter(item -> "glancing-blow".equals(item.path("id").asText())).findFirst().orElseThrow();
        fighter.withArray("loadout").add(card.deepCopy());
        fighter.withObject("/proficiency").put("on", 5);
        fighter.withObject("/stress").put("on", 0).put("slots", 6);
        fighter.putArray("activeWeapons").addObject().put("name", "Blade").put("slot", "Primary")
                .put("damage", "d8+2").put("damageType", "physical");
        ObjectNode effect = fighter.withArray("effects").addObject().put("id", "empowered").put("name", "Empowered");
        effect.set("automation", MAPPER.readTree("""
                {"rules":[{"id":"double","label":"Double damage","trigger":{"type":"roll","phase":"before","on":"damage","activation":"optional"},
                  "steps":[{"type":"outgoingDamage","multiplier":2,"maximizeDie":true,"proficiency":1}]}]}"""));
        campaign.getActors().add(Campaign.Actor.builder().id("fighter").name("Fighter").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "fighter", fighter.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket socket = connect(cookie, inbox);
        try {
            diceSeed(0);
            ObjectNode message = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                    .put("actorId", "fighter").put("source", "action,attack").put("weapon", "Blade")
                    .put("difficulty", 99).put("expression", "2d12").put("toId", "dm");
            socket.sendText(message.toString(), true).join();
            JsonNode attack = inbox.next("roll");
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "fighter").put("key", "card:Glancing Blow")
                    .put("actionId", "use");
            request.putObject("roll").put("id", attack.path("id").asLong()).put("ts", attack.path("ts").asLong());
            ObjectNode damage = request.putObject("damage").put("expression", "(3d8+8+2)*2");
            ObjectNode context = damage.putObject("weaponDamage").put("proficiency", 3)
                    .put("proficiencyBonus", 1).put("multiplier", 2).put("maximizeDie", 0);
            context.putArray("options");
            var contributions = damage.putArray("contributions");
            contributions.addObject().put("label", "Blade damage (Proficiency 4)").put("expression", "(3d8+8)*2");
            contributions.addObject().put("label", "Blade damage bonus").put("expression", "(2)*2");
            // Without the v2 option named, the multiplier, maximized die and extra Proficiency are refused as before.
            assertEquals(400, featureHttp(cookie, request).statusCode());
            context.putArray("v2Options").addObject().put("source", "effect:missing").put("rule", "double");
            assertEquals(400, featureHttp(cookie, request).statusCode());
            ((ObjectNode) context.path("v2Options").get(0)).put("source", "effect:empowered");
            var response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            JsonNode rolled = inbox.next("roll");
            assertEquals("(3d8+8+2)*2", rolled.path("expression").asText());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "fighter")).path("stress").path("on").asInt());
        } finally { socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").join(); }
    }

    @Test
    void notGoodEnoughRerollsOnlyEligibleDamageDiceAndPersistsTheUpdatedRoll() throws Exception {
        ObjectNode fighter = communitySheet("Seaborne");
        JsonNode card = java.util.stream.StreamSupport.stream(
                MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile()).path("entries").spliterator(), false)
                .filter(item -> "not-good-enough".equals(item.path("id").asText())).findFirst().orElseThrow();
        fighter.withArray("loadout").add(card.deepCopy());
        campaign.getActors().add(Campaign.Actor.builder().id("fighter").name("Fighter").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "fighter", fighter.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket socket = connect(cookie, inbox);
        try {
            socket.sendText(MAPPER.createObjectNode().put("type", "roll").put("actorId", "fighter")
                    .put("source", "damage").put("expression", "1d1-1d1").toString(), true).join();
            JsonNode roll = inbox.next("roll");
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "fighter")
                    .put("key", "card:Not Good Enough").put("actionId", "reroll");
            request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            request.set("expectedDice", roll.path("rolls"));
            request.putArray("dice").add(1);
            assertEquals(400, featureHttp(cookie, request).statusCode());
            request.putArray("dice").add(0);
            var response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            JsonNode updated = inbox.next("rollUpdate");
            assertEquals(0, updated.path("total").asInt());
            assertTrue(store.historyTail(campaign.getId(), 1).getLast().path("text").asText().contains("Rerolled damage die"));
            request.putArray("expectedDice").add(99);
            assertEquals(400, featureHttp(cookie, request).statusCode());
        } finally { socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").join(); }
    }

    @Test
    void nestedDomainReactionsUseCanonicalBooksAndRejectVaultedSources() throws Exception {
        ObjectNode caster = communitySheet("Seaborne");
        caster.withObject("/hope").put("on", 5);
        JsonNode catalog = MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile());
        for (JsonNode card : catalog.path("entries"))
            if (List.of("book-of-vagras", "book-of-tyfar").contains(card.path("id").asText()))
                caster.withArray("loadout").add(card.deepCopy());
        campaign.getActors().add(Campaign.Actor.builder().id("books").name("Caster").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "books", caster.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket socket = connect(cookie, inbox);
        try {
            long seed = 0;
            while (true) {
                var random = new java.util.Random(seed);
                if (random.nextInt(12) != random.nextInt(12)) break;
                seed++;
            }
            diceSeed(seed);
            ObjectNode cast = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                    .put("actorId", "books").put("expression", "2d12-30").put("difficulty", 13)
                    .put("source", "action,spellcast,card:Book of Vagras,card:Arcane Door");
            socket.sendText(cast.toString(), true).join();
            JsonNode failed = inbox.next("roll");
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "books")
                    .put("key", "card:Book of Vagras/Arcane Door").put("actionId", "portal");
            request.putObject("roll").put("id", failed.path("id").asLong()).put("ts", failed.path("ts").asLong());
            assertEquals(400, featureHttp(cookie, request).statusCode());
            cast.put("expression", "2d12+30");
            socket.sendText(cast.toString(), true).join();
            JsonNode success = inbox.next("roll");
            request.withObject("/roll").put("id", success.path("id").asLong()).put("ts", success.path("ts").asLong());
            assertEquals(200, featureHttp(cookie, request).statusCode());
            assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), "books")).path("hope").path("on").asInt());
            assertEquals(400, featureHttp(cookie, request).statusCode());
            cast.put("source", "action,spellcast,card:Book of Tyfar,card:Wild Flame");
            socket.sendText(cast.toString(), true).join();
            JsonNode flame = inbox.next("roll");
            request.put("key", "card:Book of Tyfar/Wild Flame").put("actionId", "damage");
            request.withObject("/roll").put("id", flame.path("id").asLong()).put("ts", flame.path("ts").asLong());
            assertEquals(200, featureHttp(cookie, request).statusCode());
            assertTrue(inbox.next("roll").path("source").asText().contains("magicdamage"));
            ObjectNode stored = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "books"));
            stored.withArray("vault").add(stored.withArray("loadout").remove(0));
            store.saveSheet(campaign.getId(), "books", stored.toString());
            request.put("key", "card:Book of Vagras/Arcane Door").put("actionId", "portal");
            request.withObject("/roll").put("id", success.path("id").asLong()).put("ts", success.path("ts").asLong());
            assertEquals(400, featureHttp(cookie, request).statusCode());
        } finally { socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").join(); }
    }

    @Test
    void shieldAuraRecastMovesOnlyTheCastingActorsProtection() throws Exception {
        communitySheet("Seaborne");
        JsonNode card = java.util.stream.StreamSupport.stream(
                MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile()).path("entries").spliterator(), false)
                .filter(item -> "shield-aura".equals(item.path("id").asText())).findFirst().orElseThrow();
        for (String id : List.of("caster-a", "caster-b", "recipient-a", "recipient-b", "recipient-c")) {
            ObjectNode sheet = communitySheet("Seaborne");
            sheet.withObject("/stress").put("on", 0);
            if (id.startsWith("caster")) sheet.withArray("loadout").add(card.deepCopy());
            campaign.getActors().add(Campaign.Actor.builder().id(id).name(id).ownerId(playerId()).build());
            store.saveSheet(campaign.getId(), id, sheet.toString());
        }
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket socket = connect(cookie, inbox);
        try {
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "caster-a").put("key", "card:Shield Aura")
                    .put("actionId", "use").put("targetActorId", "recipient-a");
            assertEquals(200, featureHttp(cookie, request).statusCode());
            request.put("actorId", "caster-b").put("targetActorId", "recipient-b");
            assertEquals(200, featureHttp(cookie, request).statusCode());
            request.put("actorId", "caster-a").put("targetActorId", "recipient-c");
            assertEquals(200, featureHttp(cookie, request).statusCode());
            assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "recipient-a")).path("effects").isEmpty());
            assertEquals("caster-b", MAPPER.readTree(store.loadSheet(campaign.getId(), "recipient-b"))
                    .path("effects").path(0).path("sourceActorId").asText());
            assertEquals("caster-a", MAPPER.readTree(store.loadSheet(campaign.getId(), "recipient-c"))
                    .path("effects").path(0).path("sourceActorId").asText());
            assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "caster-a")).path("stress").path("on").asInt());
        } finally { socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").join(); }
    }

    @Test
    void counterspellVaultsOnlyAfterSuccessfulReactionAndBlightingChoicesAreExclusive() throws Exception {
        ObjectNode caster = communitySheet("Seaborne");
        caster.withObject("/hope").put("on", 5);
        JsonNode catalog = MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile());
        for (JsonNode card : catalog.path("entries"))
            if (List.of("counterspell", "blighting-strike").contains(card.path("id").asText()))
                caster.withArray("loadout").add(card.deepCopy());
        campaign.getActors().add(Campaign.Actor.builder().id("reactions").name("Caster").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "reactions", caster.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket socket = connect(cookie, inbox);
        try {
            long noncritical = 0;
            while (true) {
                var random = new java.util.Random(noncritical);
                if (random.nextInt(12) != random.nextInt(12)) break;
                noncritical++;
            }
            diceSeed(noncritical);
            ObjectNode cast = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                    .put("actorId", "reactions").put("expression", "2d12-30").put("difficulty", 15)
                    .put("source", "reaction,spellcast,featureAction:card:Counterspell:reaction,card:Counterspell");
            socket.sendText(cast.toString(), true).join();
            JsonNode failed = inbox.next("roll");
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "reactions").put("key", "card:Counterspell").put("actionId", "stop");
            request.putObject("roll").put("id", failed.path("id").asLong()).put("ts", failed.path("ts").asLong());
            assertEquals(400, featureHttp(cookie, request).statusCode());
            assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "reactions")).path("vault").isEmpty());
            cast.put("expression", "2d12+30");
            socket.sendText(cast.toString(), true).join();
            JsonNode success = inbox.next("roll");
            request.withObject("/roll").put("id", success.path("id").asLong()).put("ts", success.path("ts").asLong());
            assertEquals(200, featureHttp(cookie, request).statusCode());
            assertEquals("Counterspell", MAPPER.readTree(store.loadSheet(campaign.getId(), "reactions")).path("vault").path(0).path("name").asText());
            assertEquals(400, featureHttp(cookie, request).statusCode());

            cast.put("expression", "2d12-30").put("source", "action,spellcast,card:Blighting Strike");
            diceSeed(noncritical);
            socket.sendText(cast.toString(), true).join();
            JsonNode blighting = inbox.next("roll");
            request.put("key", "card:Blighting Strike").put("actionId", "fail-hope");
            request.withObject("/roll").put("id", blighting.path("id").asLong()).put("ts", blighting.path("ts").asLong());
            assertEquals(200, featureHttp(cookie, request).statusCode());
            request.put("actionId", "fail-stress");
            assertEquals(400, featureHttp(cookie, request).statusCode());
            long critical = 0;
            while (true) {
                var random = new java.util.Random(critical);
                if (random.nextInt(12) == random.nextInt(12)) break;
                critical++;
            }
            diceSeed(critical);
            socket.sendText(cast.toString(), true).join();
            JsonNode crit = inbox.next("roll");
            request.withObject("/roll").put("id", crit.path("id").asLong()).put("ts", crit.path("ts").asLong());
            assertEquals(400, featureHttp(cookie, request).statusCode());
        } finally { socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").join(); }
    }

    @Test
    void teleportConsumesLongRestUseOnFailedAndSuccessfulAttemptsIncludingCopiedCards() throws Exception {
        ObjectNode caster = communitySheet("Seaborne");
        JsonNode teleport = java.util.stream.StreamSupport.stream(
                MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile()).path("entries").spliterator(), false)
                .filter(card -> "teleport".equals(card.path("id").asText())).findFirst().orElseThrow();
        campaign.getActors().add(Campaign.Actor.builder().id("teleport").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("original").name("Original").ownerId(playerId()).build());
        ObjectNode original = caster.deepCopy();
        original.putArray("loadout").add(teleport.deepCopy());
        store.saveSheet(campaign.getId(), "original", original.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            for (boolean copied : List.of(false, true)) for (int bonus : List.of(-30, 30)) {
                ObjectNode fresh = caster.deepCopy();
                String key;
                if (copied) {
                    ObjectNode copycat = fresh.putArray("loadout").addObject().put("name", "Copycat");
                    copycat.putObject("borrowedCard").put("sourceActorId", "original")
                            .set("card", CopycatCards.prepare(teleport, fresh));
                    key = "card:Copycat/Teleport";
                } else {
                    fresh.putArray("loadout").add(teleport.deepCopy());
                    key = "card:Teleport";
                }
                store.saveSheet(campaign.getId(), "teleport", fresh.toString());
                ObjectNode request = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                        .put("actorId", "teleport").put("expression", "2d12" + (bonus > 0 ? "+" : "") + bonus)
                        .put("source", "action,spellcast," + key);
                diceSeed(0);
                ws.sendText(request.toString(), true).join();
                JsonNode roll = inbox.next("roll");
                assertEquals(16, roll.path("difficulty").asInt());
                assertEquals(bonus > 0, roll.path("total").asInt() >= 16);
                JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "teleport"));
                assertEquals(1, saved.path("usage").path(key).path("used").asInt());
                request.put("expression", "2d12+30");
                ws.sendText(request.toString(), true).join();
                assertTrue(inbox.next("error").toString().contains("no uses remaining"));
                assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "teleport")).path("usage").path(key).path("used").asInt());
            }
        } finally { ws.abort(); }
    }

    @Test
    void blinkOutValidatesSuccessActiveCardAndHopeBeforeSpending() throws Exception {
        ObjectNode caster = communitySheet("Seaborne");
        caster.withObject("/hope").put("on", 5);
        JsonNode card = java.util.stream.StreamSupport.stream(
                MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile()).path("entries").spliterator(), false)
                .filter(item -> "blink-out".equals(item.path("id").asText())).findFirst().orElseThrow();
        caster.putArray("loadout").add(card.deepCopy());
        caster.putArray("vault");
        campaign.getActors().add(Campaign.Actor.builder().id("blink").name("Caster").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "blink", caster.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket socket = connect(cookie, inbox);
        try {
            long seed = 0;
            while (true) {
                var random = new java.util.Random(seed);
                if (random.nextInt(12) != random.nextInt(12)) break;
                seed++;
            }

            diceSeed(seed);
            ObjectNode message = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                    .put("actorId", "blink").put("expression", "2d12-30")
                    .put("source", "action,spellcast,card:Blink Out").put("difficulty", 12);
            socket.sendText(message.toString(), true).join();
            JsonNode failed = inbox.next("roll");
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "blink").put("key", "card:Blink Out")
                    .put("actionId", "teleport").put("amount", 2);
            request.putObject("roll").put("id", failed.path("id").asLong()).put("ts", failed.path("ts").asLong());
            assertEquals(400, featureHttp(cookie, request).statusCode());
            message.put("expression", "2d12+30");
            socket.sendText(message.toString(), true).join();
            JsonNode success = inbox.next("roll");
            request.withObject("/roll").put("id", success.path("id").asLong()).put("ts", success.path("ts").asLong());
            for (int invalid : List.of(0, -1, 6)) {
                request.put("amount", invalid);
                assertEquals(400, featureHttp(cookie, request).statusCode());
            }
            caster.withArray("loadout").removeAll();
            caster.withArray("vault").add(card.deepCopy());
            store.saveSheet(campaign.getId(), "blink", caster.toString());
            request.put("amount", 2);
            assertEquals(400, featureHttp(cookie, request).statusCode());
            caster.withArray("loadout").add(card.deepCopy());
            caster.withArray("vault").removeAll();
            store.saveSheet(campaign.getId(), "blink", caster.toString());
            var result = featureHttp(cookie, request);
            assertEquals(200, result.statusCode(), result.body());
            assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "blink")).path("hope").path("on").asInt());
            assertEquals(400, featureHttp(cookie, request).statusCode());
        } finally { socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").join(); }
    }

    @Test
    void shareTheBurdenTransfersStressAndHopeAtomicallyToOnlyOneClaimant() throws Exception {
                String ally = allyCookie("burden-ally");
                ObjectNode caster = communitySheet("Seaborne");
                caster.withObject("/hope").put("on", 1);
                caster.withObject("/stress").put("on", 4);
                JsonNode catalog = MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile());
                for (JsonNode card : catalog.path("entries"))
                    if ("share-the-burden".equals(card.path("id").asText())) caster.withArray("loadout").add(card.deepCopy());
                campaign.getActors().add(Campaign.Actor.builder().id("burden-caster").name("Caster").ownerId(playerId()).build());
                campaign.getActors().add(Campaign.Actor.builder().id("burden-target").name("Ally").ownerId("burden-ally").build());
                store.saveSheet(campaign.getId(), "burden-caster", caster.toString());
                store.saveSheet(campaign.getId(), "burden-target", communitySheet("Seaborne").toString());
                ObjectNode action = MAPPER.createObjectNode().put("actorId", "burden-caster").put("key", "card:Share the Burden").put("actionId", "use");
                assertEquals(200, featureHttp(cookie(), action).statusCode());
                ObjectNode invitation = (ObjectNode) dmMessages.stream().filter(m -> m.has("actionBenefits")).findFirst().orElseThrow();
                ObjectNode claim = benefitRequest("burden-target", invitation, "transfer").put("amount", 3);
                assertEquals(400, featureHttp(ally, claim).statusCode());
                assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), "burden-caster")).path("stress").path("on").asInt());
                claim.put("amount", 2);
                var result = featureHttp(ally, claim);
                assertEquals(200, result.statusCode(), result.body());
                JsonNode savedCaster = MAPPER.readTree(store.loadSheet(campaign.getId(), "burden-caster"));
                assertEquals(6, savedCaster.path("stress").path("on").asInt());
                assertEquals(3, savedCaster.path("hope").path("on").asInt());
                assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "burden-target")).path("stress").path("on").asInt());
                assertEquals(400, featureHttp(ally, claim).statusCode());
                assertTrue(dmMessages.stream().anyMatch(m -> m.path("text").asText().contains("Transferred 2 Stress")));
            }

            @Test
            void octarineWallSuccessCommitsFearUseAndDamageReportTogether() throws Exception {
                ObjectNode caster = communitySheet("Seaborne");
                JsonNode catalog = MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile());
                for (JsonNode card : catalog.path("entries"))
                    if ("octarine-wall".equals(card.path("id").asText())) caster.withArray("loadout").add(card.deepCopy());
                campaign.getActors().add(Campaign.Actor.builder().id("octarine").name("Caster").ownerId(playerId()).build());
                store.saveSheet(campaign.getId(), "octarine", caster.toString());
                String cookie = cookie();
                Inbox inbox = new Inbox();
                WebSocket ws = connect(cookie, inbox);
                try {
                    ObjectNode roll = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                            .put("actorId", "octarine").put("expression", "2d12-30").put("difficulty", 14)
                            .put("source", "action,spellcast,card:Octarine Wall");
                    diceSeed(0);
                    ws.sendText(roll.toString(), true).join();
                    JsonNode failed = inbox.next("roll");
                    ObjectNode request = MAPPER.createObjectNode().put("actorId", "octarine").put("key", "card:Octarine Wall").put("actionId", "create");
                    request.putObject("roll").put("id", failed.path("id").asLong()).put("ts", failed.path("ts").asLong());
                    int before = campaign.getFear();
                    assertEquals(400, featureHttp(cookie, request).statusCode());
                    assertEquals(before, campaign.getFear());
                    roll.put("expression", "2d12+30");
                    ws.sendText(roll.toString(), true).join();
                    JsonNode success = inbox.next("roll");
                    request.withObject("/roll").put("id", success.path("id").asLong()).put("ts", success.path("ts").asLong());
                    var result = featureHttp(cookie, request);
                    assertEquals(200, result.statusCode(), result.body());
                    assertEquals(before + 1, campaign.getFear());
                    assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "octarine")).path("usage").path("card:Octarine Wall").path("used").asInt());
                    assertTrue(dmMessages.stream().anyMatch(m -> "d12".equals(m.path("actionDamage").path("damage").path("dice").asText())));
                    assertEquals(400, featureHttp(cookie, request).statusCode());
                    assertEquals(before + 1, campaign.getFear());
                } finally { ws.abort(); }
            }

            @Test
            void troublemakerKeepsHighestD4AndEndlessCharismaRevisesOnlyChosenDie() throws Exception {
                ObjectNode caster = communitySheet("Seaborne");
                caster.putObject("proficiency").put("on", 3);
                JsonNode catalog = MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile());
                for (JsonNode card : catalog.path("entries"))
                    if (List.of("troublemaker", "endless-charisma").contains(card.path("id").asText())) caster.withArray("loadout").add(card.deepCopy());
                campaign.getActors().add(Campaign.Actor.builder().id("charisma").name("Caster").ownerId(playerId()).build());
                store.saveSheet(campaign.getId(), "charisma", caster.toString());
                String cookie = cookie();
                Inbox inbox = new Inbox();
                WebSocket ws = connect(cookie, inbox);
                try {
                    ws.sendText("""
                            {"type":"roll","kind":"duality","expression":"2d12+30","actorId":"charisma",
                            "source":"action,trait:Presence,featureAction:card:Troublemaker:use,card:Troublemaker"}
                            """, true).join();
                    JsonNode original = inbox.next("roll");
                    ObjectNode request = MAPPER.createObjectNode().put("actorId", "charisma").put("key", "card:Troublemaker").put("actionId", "stress");
                    request.putObject("roll").put("id", original.path("id").asLong()).put("ts", original.path("ts").asLong());
                    var result = featureHttp(cookie, request);
                    assertEquals(200, result.statusCode(), result.body());
                    JsonNode dice = inbox.next("roll");
                    assertEquals("3d4kh1", dice.path("expression").asText());
                    int highest = java.util.stream.StreamSupport.stream(dice.path("rolls").spliterator(), false).mapToInt(JsonNode::asInt).max().orElseThrow();
                    assertEquals(highest, dice.path("total").asInt());
                    assertTrue(dice.path("featureRoll").path("consequence").asText().contains("target marks " + highest + " Stress"));
                    assertEquals(400, featureHttp(cookie, request).statusCode());
                    request.put("key", "card:Endless Charisma").put("actionId", "fear");
                    assertEquals(200, featureHttp(cookie, request).statusCode());
                    JsonNode saved = store.historyTail(campaign.getId(), Integer.MAX_VALUE).stream()
                            .filter(m -> m.path("id").equals(original.path("id")) && m.path("ts").equals(original.path("ts"))).findFirst().orElseThrow();
                    assertEquals(original.path("rolls").path(0), saved.path("rolls").path(0));
                    assertEquals(original.path("total").asInt() - original.path("rolls").path(1).asInt() + saved.path("rolls").path(1).asInt(), saved.path("total").asInt());
                    assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), "charisma")).path("hope").path("on").asInt());
                    assertEquals(400, featureHttp(cookie, request).statusCode());
                    request.put("actionId", "hope");
                    assertEquals(400, featureHttp(cookie, request).statusCode());
                    assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), "charisma")).path("hope").path("on").asInt());
                    ws.sendText("""
                            {"type":"roll","kind":"duality","expression":"2d12","actorId":"charisma","source":"action,trait:Presence"}
                            """, true).join();
                    JsonNode next = inbox.next("roll");
                    request.withObject("/roll").put("id", next.path("id").asLong()).put("ts", next.path("ts").asLong());
                    assertEquals(200, featureHttp(cookie, request).statusCode());
                    request.put("actionId", "fear");
                    assertEquals(400, featureHttp(cookie, request).statusCode());
                    assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "charisma")).path("hope").path("on").asInt());
                    ws.sendText("""
                            {"type":"roll","kind":"duality","expression":"2d12","actorId":"charisma","source":"action,attack,trait:Presence"}
                            """, true).join();
                    JsonNode attack = inbox.next("roll");
                    request.withObject("/roll").put("id", attack.path("id").asLong()).put("ts", attack.path("ts").asLong());
                    assertEquals(400, featureHttp(cookie, request).statusCode());
                    request.put("actionId", "hope");
                    assertEquals(400, featureHttp(cookie, request).statusCode());
                    assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "charisma")).path("hope").path("on").asInt());
                } finally { ws.abort(); }
            }

            @Test
            void safeHavenGrantsCasterAndClaimingAllyRestEffectsAndReportsTheirChoices() throws Exception {
                String ally = allyCookie("haven-ally");
                ObjectNode caster = communitySheet("Seaborne");
                JsonNode catalog = MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile());
                for (JsonNode card : catalog.path("entries"))
                    if ("safe-haven".equals(card.path("id").asText())) caster.withArray("loadout").add(card.deepCopy());
                campaign.getActors().add(Campaign.Actor.builder().id("haven-caster").name("Caster").ownerId(playerId()).build());
                campaign.getActors().add(Campaign.Actor.builder().id("haven-target").name("Ally").ownerId("haven-ally").build());
                campaign.getActors().add(Campaign.Actor.builder().id("haven-disabled").name("Disabled").ownerId("haven-ally").disabled(true).build());
                store.saveSheet(campaign.getId(), "haven-caster", caster.toString());
                store.saveSheet(campaign.getId(), "haven-target", communitySheet("Seaborne").toString());
                store.saveSheet(campaign.getId(), "haven-disabled", communitySheet("Seaborne").toString());
                ObjectNode action = MAPPER.createObjectNode().put("actorId", "haven-caster").put("key", "card:Safe Haven").put("actionId", "use");
                var result = featureHttp(cookie(), action);
                assertEquals(200, result.statusCode(), result.body());
                JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "haven-caster"));
                assertEquals(3, saved.path("hope").path("on").asInt());
                assertEquals(1, saved.path("effects").path(0).path("rest").path("extraMoves").asInt());
                ObjectNode invitation = (ObjectNode) dmMessages.stream().filter(m -> m.has("actionBenefits")).findFirst().orElseThrow();
                assertEquals(1, invitation.path("actionBenefits").path("actorIds").size());
                assertEquals("haven-target", invitation.path("actionBenefits").path("actorIds").get(0).asText());
                assertEquals(403, featureHttp(ally, benefitRequest("haven-disabled", invitation, "enter")).statusCode());
                campaign.actor("haven-target").setDisabled(true);
                assertEquals(403, featureHttp(ally, benefitRequest("haven-target", invitation, "enter")).statusCode());
                campaign.actor("haven-target").setDisabled(false);
                assertEquals(200, featureHttp(ally, benefitRequest("haven-target", invitation, "enter")).statusCode());
                JsonNode target = MAPPER.readTree(store.loadSheet(campaign.getId(), "haven-target"));
                assertEquals("rest", target.path("effects").path(0).path("until").asText());
                assertEquals(1, target.path("effects").path(0).path("rest").path("extraMoves").asInt());
                campaign.actor("haven-caster").setDisabled(true);
                var targetRead = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/haven-target"))
                        .header("Cookie", ally).GET().build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(200, targetRead.statusCode(), targetRead.body());
                assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "haven-target")).path("effects").size());
                assertTrue(dmMessages.stream().anyMatch(m -> m.path("text").asText().contains("Enter Safe Haven")));
    }

    @Test
    void graceCastFollowUpsSpendRestUsesOnlyWhenActivatedFromChat() throws Exception {
        ObjectNode base = communitySheet("Seaborne");
        JsonNode catalog = MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile()).path("entries");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket socket = connect(cookie, inbox);
        try {
            for (String id : List.of("enrapture", "hypnotic-shimmer")) {
                JsonNode card = java.util.stream.StreamSupport.stream(catalog.spliterator(), false)
                        .filter(item -> id.equals(item.path("id").asText())).findFirst().orElseThrow();
                String key = "card:" + card.path("name").asText();
                ObjectNode caster = base.deepCopy();
                caster.withObject("/stress").put("on", 0);
                caster.putArray("loadout").add(card.deepCopy());
                campaign.getActors().add(Campaign.Actor.builder().id(id).name("Caster").ownerId(playerId()).build());
                store.saveSheet(campaign.getId(), id, caster.toString());
                ObjectNode cast = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                        .put("actorId", id).put("expression", "2d12+30").put("source", "action,spellcast," + key);
                socket.sendText(cast.toString(), true).join();
                JsonNode roll = inbox.next("roll");
                JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), id));
                assertEquals(0, saved.path("stress").path("on").asInt());
                assertEquals(0, saved.path("usage").path(key).path("used").asInt());
                ObjectNode request = MAPPER.createObjectNode().put("actorId", id).put("key", key).put("actionId", "use");
                request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
                var activated = featureHttp(cookie, request);
                assertEquals(200, activated.statusCode(), activated.body());
                saved = MAPPER.readTree(store.loadSheet(campaign.getId(), id));
                assertEquals(id.equals("enrapture") ? 1 : 0, saved.path("stress").path("on").asInt());
                assertEquals(1, saved.path("usage").path(key).path("used").asInt());
                assertEquals(400, featureHttp(cookie, request).statusCode());
                socket.sendText(cast.toString(), true).join();
                assertEquals(id, inbox.next("roll").path("actorId").asText());
            }
        } finally { socket.abort(); }
    }

    @Test
    void thoughtDelverPublishesSpellcastFollowUpOnlyAfterHopePayment() throws Exception {
        ObjectNode caster = communitySheet("Seaborne");
        caster.withObject("/hope").put("on", 1);
        JsonNode card = java.util.stream.StreamSupport.stream(
                MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile()).path("entries").spliterator(), false)
                .filter(item -> "thought-delver".equals(item.path("id").asText())).findFirst().orElseThrow();
        caster.putArray("loadout").add(card.deepCopy());
        campaign.getActors().add(Campaign.Actor.builder().id("delver").name("Delver").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "delver", caster.toString());
        String cookie = cookie();
        WebSocket socket = connect(cookie, new Inbox());
        try {
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "delver").put("key", "card:Thought Delver").put("actionId", "use");
            var paid = featureHttp(cookie, request);
            assertEquals(200, paid.statusCode(), paid.body());
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "delver")).path("hope").path("on").asInt());
            JsonNode report = store.historyTail(campaign.getId(), 20).stream()
                    .filter(message -> message.has("actionFollowUp")).findFirst().orElseThrow();
            assertEquals("delver", report.path("actorId").asText());
            assertEquals(playerId(), report.path("fromId").asText());
            assertEquals("Thought Delver", report.path("actionFollowUp").path("name").asText());
            assertEquals("delve", report.path("actionFollowUp").path("id").asText());
            assertTrue(report.path("actionFollowUp").path("label").asText().contains("Spellcast"));
            long reports = store.historyTail(campaign.getId(), 20).stream().filter(message -> message.has("actionFollowUp")).count();
            var unpaid = featureHttp(cookie, request);
            assertEquals(400, unpaid.statusCode(), unpaid.body());
            assertEquals(reports, store.historyTail(campaign.getId(), 20).stream().filter(message -> message.has("actionFollowUp")).count());
        } finally { socket.abort(); }
    }

    @Test
    void mendingTouchSharesUpgradeLimitButNotBaseHealing() throws Exception {
        ObjectNode caster = communitySheet("Seaborne");
        caster.withObject("/hope").put("on", 6);
        JsonNode card = java.util.stream.StreamSupport.stream(
                MAPPER.readTree(compendiumDir.resolve("domain-cards.json").toFile()).path("entries").spliterator(), false)
                .filter(item -> "mending-touch".equals(item.path("id").asText())).findFirst().orElseThrow();
        caster.putArray("loadout").add(card.deepCopy());
        campaign.getActors().add(Campaign.Actor.builder().id("mender").name("Mender").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("patient").name("Patient").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "mender", caster.toString());
        store.saveSheet(campaign.getId(), "patient", communitySheet("Seaborne").toString());
        String cookie = cookie();
        WebSocket socket = connect(cookie, new Inbox());
        try {
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "mender").put("key", "card:Mending Touch")
                    .put("targetActorId", "patient").put("actionId", "greater-hp");
            var upgraded = featureHttp(cookie, request);
            assertEquals(200, upgraded.statusCode(), upgraded.body());
            assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "patient")).path("hp").path("on").asInt());
            var repeated = featureHttp(cookie, request.put("actionId", "greater-stress"));
            assertEquals(400, repeated.statusCode(), repeated.body());
            var normal = featureHttp(cookie, request.put("actionId", "stress"));
            assertEquals(200, normal.statusCode(), normal.body());
            assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "patient")).path("stress").path("on").asInt());
            assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "mender")).path("hope").path("on").asInt());
        } finally { socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").join(); }
    }

    @Test
    void druidRegenerationRollsHealingOnTheHostAndReportsActualRecovery() throws Exception {
        ObjectNode source = communitySheet("Seaborne");
        var features = source.putArray("features");
        for (JsonNode entry : MAPPER.readTree(compendiumDir.resolve("classes.json").toFile()).path("entries"))
            if ("druid-warden-of-renewal-foundation".equals(entry.path("id").asText()))
                features.addAll((com.fasterxml.jackson.databind.node.ArrayNode) entry.path("features"));
        campaign.getActors().add(Campaign.Actor.builder().id("druid").name("Druid").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("patient").name("Patient").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "druid", source.toString());
        ObjectNode patient = communitySheet("Seaborne");
        store.saveSheet(campaign.getId(), "patient", patient.toString());
        String cookie = cookie();
        WebSocket socket = connect(cookie, new Inbox());
        try {
        HttpResponse<String> healed = featureHttp(cookie, MAPPER.createObjectNode().put("actorId", "druid")
                .put("key", "feat:Regeneration").put("actionId", "use").put("targetActorId", "patient"));
        assertEquals(200, healed.statusCode(), healed.body());
        JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "patient"));
        assertTrue(saved.path("hp").path("on").asInt() >= 0);
        assertTrue(saved.path("hp").path("on").asInt() <= 3);
        assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "druid")).path("hope").path("on").asInt());
        assertTrue(store.historyTail(campaign.getId(), 20).stream()
                .anyMatch(m -> m.path("text").asText().contains("Patient: Cleared") && m.path("text").asText().contains("1d4 = ")));
        } finally { socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").join(); }
    }

    /** The v2 automation of the live Druid class entry's Beastform category {@code name}: its {@code form} step. */
    private JsonNode liveDruidForm(String name) throws Exception {
        for (JsonNode entry : MAPPER.readTree(catalogs.resolve("classes.json").toFile()).path("entries"))
            if ("druid".equals(entry.path("id").asText()))
                for (JsonNode feature : entry.path("features"))
                    for (JsonNode rule : feature.path("automation").path("rules"))
                        for (JsonNode step : rule.path("steps"))
                            if ("form".equals(step.path("type").asText()) && name.equals(step.path("name").asText())) return step;
        throw new AssertionError(name);
    }

    private static JsonNode namedFeature(JsonNode form, String name) {
        for (JsonNode feature : form.path("features")) if (name.equals(feature.path("name").asText())) return feature;
        throw new AssertionError(name);
    }

    /**
     * Task G3x: the live Druid class entry is v2 (the v1 test below keeps pinning /api/feature). Cannonball's invitation and its
     * claim batches go through the real host: the first throw claim closes the report for every other claim (exclusive), and the
     * claimant's effect carries the chosen trait's attack and the d12+2 damage with its end, as v1's claimed benefit does.
     */
    @Test
    void liveV2CannonballInvitationCanBeClaimedByExactlyOneAllyUsingTheChosenTrait() throws Exception {
        JsonNode cannonball = namedFeature(liveDruidForm("Armored Sentry"), "Cannonball").path("automation");
        JsonNode claimRule = null;
        for (JsonNode rule : cannonball.path("rules")) if ("action-launch-claim-strength".equals(rule.path("id").asText())) claimRule = rule;
        assertNotNull(claimRule);
        assertEquals("action-attack", claimRule.path("trigger").path("opens").path("rule").asText());
        campaign.getActors().add(Campaign.Actor.builder().id("druid").name("Druid").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("thrower").name("Thrower").ownerId(playerId()).build());
        ObjectNode source = claimSheet(2, 3, 3);
        source.withArray("features").addObject().put("instanceId", "cannon-1").put("name", "Cannonball").set("automation", cannonball.deepCopy());
        compendiumDir = null;
        store.saveSheet(campaign.getId(), "druid", source.toString());
        store.saveSheet(campaign.getId(), "thrower", claimSheet(2, 3, 3).toString());
        String cookie = cookie();
        ObjectNode launch = inviting(v2ClaimBatch("druid", "cannon-1", "Cannonball", "feature", "action-launch"), "Cannonball", "cannon-1", "action-launch");
        assertEquals(200, automationBatchHttp(cookie, launch).statusCode());
        JsonNode invitation = lastInvitation();
        assertTrue(invitation.path("actionBenefits").path("allowSourceOwner").asBoolean());
        assertEquals(2, invitation.path("actionBenefits").path("options").size());
        String key = "claim:druid:cannon-1";
        ObjectNode claim = v2ClaimBatch("thrower", key, "Cannonball", "feature", "action-launch-claim-strength");
        claim.remove("reports");
        ObjectNode apply = claim.withArray("operations").addObject().put("type", "applyEffect").put("holder", "thrower").put("id", "throw-1")
                .put("source", key);
        apply.putObject("params");
        apply.set("effect", claimRule.path("steps").path(0).path("effect").deepCopy());
        claim.putObject("claim").put("benefit", "action-launch-claim-strength").putObject("message")
                .put("id", invitation.path("id").asLong()).put("ts", invitation.path("ts").asLong());
        var claimed = automationBatchHttp(cookie, claim);
        assertEquals(200, claimed.statusCode(), claimed.body());
        JsonNode grant = savedSheet("thrower").path("effects").get(0);
        assertEquals("druid", grant.path("sourceActorId").asText());
        JsonNode feature = grant.path("features").get(0);
        assertEquals("Strength", feature.path("automation").path("rules").path(0).path("steps").path(0).path("trait").asText());
        // v1's claim closed the exclusive report for the other benefit and for a second claim of the same one.
        claim.put("requestId", "second-claim");
        assertEquals(409, automationBatchHttp(cookie, claim).statusCode());
        ObjectNode other = (ObjectNode) claim.deepCopy();
        other.put("rule", "action-launch-claim-agility").put("requestId", "agility-claim");
        ((ObjectNode) other.path("claim")).put("benefit", "action-launch-claim-agility");
        assertEquals(409, automationBatchHttp(cookie, other).statusCode());
    }

    /**
     * Task G3x: the live Druid class entry is v2, so the Pack Predator form's Hobbling Strike is the after-roll rule trigger-hobble of
     * the effect's nested feature source, claimed through the v2 batch for a roll made with the form weapon. The host pays the Stress
     * once per roll; its attack-only condition is checked by the browser that offers the chat button (the host does not re-check
     * v2 after-roll conditions), so the v1 test below keeps pinning the v1 host path.
     */
    @Test
    void liveV2BeastformMeleeTriggersUseTheFormWeaponAndClaimOncePerRoll() throws Exception {
        ObjectNode sheet = weaponSheet("scepter-of-elias");
        ObjectNode form = sheet.withArray("effects").addObject().put("id", "form").put("name", "Beastform: Pack Predator").put("kind", "buff")
                .put("until", "manual").put("beastform", true);
        form.putObject("weapon").put("name", "Beastform: Pack Predator").put("range", "Melee").put("trait", "Strength").put("damage", "d8+2");
        JsonNode pack = liveDruidForm("Pack Predator");
        form.putArray("features").addAll((com.fasterxml.jackson.databind.node.ArrayNode) pack.path("features").deepCopy());
        store.saveSheet(campaign.getId(), "gunner", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            ws.sendText("""
                    {"type":"roll","kind":"duality","expression":"2d12","source":"attack,trait:Strength,action","actorId":"gunner","weapon":"Beastform: Pack Predator"}
                    """, true).join();
            JsonNode roll = inbox.next("roll");
            int before = savedSheet("gunner").path("stress").path("on").asInt();
            String key = "effect:form/feature:0";
            ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "gunner").put("rule", "trigger-hobble").put("label", "Hobbling Strike");
            request.putObject("source").put("key", key).put("name", "Hobbling Strike");
            request.putObject("sources").putObject(key).putNull("expected").put("kind", "effectFeature").put("name", "Hobbling Strike");
            ObjectNode spend = request.putArray("operations").addObject().put("type", "spend");
            spend.putObject("resource").putObject("resource").put("actor", "gunner").put("track", "stress");
            spend.put("amount", 1).put("before", before).put("after", before + 1);
            ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            reference.set("rolls", roll.path("rolls").deepCopy());
            reference.set("total", roll.path("total").deepCopy());
            var applied = automationBatchHttp(cookie, request);
            assertEquals(200, applied.statusCode(), applied.body());
            assertEquals(before + 1, savedSheet("gunner").path("stress").path("on").asInt());
            ((ObjectNode) request.path("operations").path(0)).put("before", before + 1).put("after", before + 2);
            assertEquals(409, automationBatchHttp(cookie, request).statusCode());
            assertEquals(before + 1, savedSheet("gunner").path("stress").path("on").asInt());
        } finally { ws.abort(); }
    }

    @Test
    void cannonballInvitationCanBeClaimedByExactlyOneAllyUsingTheChosenTrait() throws Exception {
        ObjectNode source = communitySheet("Seaborne");
        var form = source.putArray("effects").addObject().put("name", "Beastform: Armored Sentry").put("beastform", true);
        var features = form.putArray("features");
        for (JsonNode entry : MAPPER.readTree(compendiumDir.resolve("classes.json").toFile()).path("entries"))
            if ("druid".equals(entry.path("id").asText()))
                for (JsonNode feature : entry.path("features"))
                    for (JsonNode category : feature.path("automation").path("beastforms"))
                        if ("Armored Sentry".equals(category.path("name").asText()))
                            features.addAll((com.fasterxml.jackson.databind.node.ArrayNode) category.path("features"));
        campaign.getActors().add(Campaign.Actor.builder().id("druid").name("Druid").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("thrower").name("Thrower").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "druid", source.toString());
        store.saveSheet(campaign.getId(), "thrower", communitySheet("Seaborne").toString());
        String cookie = cookie();
        HttpResponse<String> launched = featureHttp(cookie, MAPPER.createObjectNode().put("actorId", "druid")
                .put("key", "feat:Cannonball").put("actionId", "launch"));
        assertEquals(200, launched.statusCode(), launched.body());
        ObjectNode invitation = (ObjectNode) store.historyTail(campaign.getId(), 20).stream()
                .filter(m -> m.has("actionBenefits")).findFirst().orElseThrow();
        assertTrue(invitation.path("actionBenefits").path("allowSourceOwner").asBoolean());
        assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), "druid")).path("stress").path("on").asInt());
        ObjectNode claim = MAPPER.createObjectNode().put("actorId", "thrower").put("benefitId", "strength");
        claim.putObject("roll").setAll(MAPPER.createObjectNode().put("id", invitation.path("id").asLong())
                .put("ts", invitation.path("ts").asLong()));
        HttpResponse<String> claimed = featureHttp(cookie, claim);
        assertEquals(200, claimed.statusCode(), claimed.body());
        JsonNode grant = MAPPER.readTree(store.loadSheet(campaign.getId(), "thrower")).path("effects").get(0);
        assertEquals("Strength", grant.path("features").get(0).path("automation").path("actions").get(0).path("actionRoll").path("trait").asText());
        assertEquals("d12+2", grant.path("features").get(0).path("automation").path("actions").get(1).path("damage").path("dice").asText());
        assertEquals(400, featureHttp(cookie, claim).statusCode());
    }

    @Test
    void targetFeatureAppliesStepsToTargetAndDamageNotificationEndsSevereSourceEffects() throws Exception {
        Campaign.Player bob = Campaign.Player.builder().name("Bob")
                .passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build();
        campaign.getPlayers().add(bob);
        campaign.getActors().add(Campaign.Actor.builder().id("source").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("target").name("Ally").ownerId(bob.getId()).build());
        store.saveSheet(campaign.getId(), "source", """
                {"featureRevision":0,"usage":{},"hope":{"on":2,"slots":5},"features":[{"name":"Lifespring",
                "automation":{"uses":{"max":1,"per":"session"},"actions":[{"id":"heal","label":"Heal",
                "target":"actor","cost":{"hope":1},"steps":[{"op":"clear","resource":"hp","amount":1}]}]}},
                {"name":"Luckbringer","automation":{"uses":{"max":1,"per":"session"},"actions":[{"id":"share",
                "label":"Share Hope","target":"party","steps":[{"op":"gain","resource":"hope","amount":1}]}]}}]}
                """);
        store.saveSheet(campaign.getId(), "target", """
                {"featureRevision":0,"usage":{},"hope":{"on":4,"slots":5},"hp":{"on":3,"slots":6},"effects":[
                {"name":"Storm Ward","endOnSourceSevere":true,"sourceActorId":"source","sourceKey":"feat:Eye of the Storm"},
                {"name":"Other effect","endOnSourceSevere":false,"sourceActorId":"source","sourceKey":"feat:Other"}]}
                """);
        String cookie = cookie();
        Inbox inbox = new Inbox();
        Inbox aliceInbox = new Inbox();
        WebSocket ws = connect(playerCookie(bob), inbox);
        WebSocket aliceWs = connect(cookie, aliceInbox);
        try {
        ObjectNode heal = MAPPER.createObjectNode().put("actorId", "source").put("key", "feat:Lifespring")
                .put("actionId", "heal").put("targetActorId", "target");
        HttpResponse<String> healed = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/feature"))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(heal.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, healed.statusCode(), healed.body());
        JsonNode sourceAfterHeal = MAPPER.readTree(store.loadSheet(campaign.getId(), "source"));
        JsonNode targetAfterHeal = MAPPER.readTree(store.loadSheet(campaign.getId(), "target"));
        assertEquals(1, sourceAfterHeal.path("hope").path("on").asInt());
        assertEquals(1, sourceAfterHeal.path("usage").path("feat:Lifespring").path("used").asInt());
        assertEquals(2, targetAfterHeal.path("hp").path("on").asInt());

        ObjectNode partyAction = MAPPER.createObjectNode().put("actorId", "source")
                .put("key", "feat:Luckbringer").put("actionId", "share");
        HttpResponse<String> partyResult = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/feature"))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(partyAction.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, partyResult.statusCode(), partyResult.body());
        assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "source")).path("hope").path("on").asInt());
        assertEquals(5, MAPPER.readTree(store.loadSheet(campaign.getId(), "target")).path("hope").path("on").asInt());
        JsonNode actionReport = store.historyTail(campaign.getId(), 50).stream()
                .filter(entry -> entry.path("text").asText().contains("Luckbringer"))
                .findFirst().orElseThrow();
        assertTrue(actionReport.path("text").asText().contains("Caster: Gained 1 hope."));
        assertTrue(actionReport.path("text").asText().contains("Ally: Gained 1 hope."));

        ObjectNode damage = MAPPER.createObjectNode().put("actorId", "source").put("severity", 2);
        HttpResponse<String> minor = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/damage-taken"))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(damage.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, minor.statusCode());
        assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "target")).path("effects").size());
        damage.put("severity", 3);
        HttpResponse<String> severe = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/damage-taken"))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(damage.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, severe.statusCode(), severe.body());
        JsonNode targetAfterSevere = MAPPER.readTree(store.loadSheet(campaign.getId(), "target"));
        assertEquals(1, targetAfterSevere.path("effects").size());
        assertEquals("Other effect", targetAfterSevere.path("effects").get(0).path("name").asText());
        } finally {
            ws.abort();
            aliceWs.abort();
        }
    }

    @Test
    void restartingHostingKeepsUsesUntilTheDmEndsTheSceneOrStartsANewSession() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("actor").name("Alice").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "actor", """
                {"featureRevision":0,"usage":{"session":{"used":1,"per":"session"},
                "scene":{"used":1,"per":"scene"},"rest":{"used":1,"per":"longRest"}},
                "effects":[{"id":"e1","name":"Fury","until":"scene"},{"id":"e2","name":"Rally","until":"session"},
                {"id":"e3","name":"Ward","until":"manual"}]}
                """);
        Inbox initialInbox = new Inbox();
        WebSocket initial = connect(cookie(), initialInbox);
        String oldSession = initialInbox.next("hello").path("sessionId").asText();
        initial.abort();
        server.stop();
        server.start();

        Inbox nextInbox = new Inbox();
        WebSocket next = connect(cookie(), nextInbox);
        try {
            String nextSession = nextInbox.next("hello").path("sessionId").asText();
            assertFalse(oldSession.equals(nextSession));
            JsonNode afterRestart = MAPPER.readTree(store.loadSheet(campaign.getId(), "actor"));
            assertTrue(afterRestart.path("usage").has("session"));
            assertTrue(afterRestart.path("usage").has("scene"));
            assertEquals(3, afterRestart.path("effects").size());

            assertNull(server.endScene());
            JsonNode state = nextInbox.next("sheetFeature");
            assertFalse(state.path("usage").has("scene"));
            assertTrue(state.path("usage").has("session"));
            assertEquals(1, state.path("featureRevision").asInt());
            JsonNode sceneMessage = nextInbox.next("chat");
            assertEquals("sceneEnd", sceneMessage.path("system").asText());
            assertTrue(sceneMessage.path("text").asText().startsWith("SCENE ENDED\n"));
            assertTrue(sceneMessage.path("text").asText().contains("Alice"));
            JsonNode afterScene = MAPPER.readTree(store.loadSheet(campaign.getId(), "actor"));
            assertFalse(afterScene.path("usage").has("scene"));
            assertTrue(afterScene.path("usage").has("session"));
            assertEquals(List.of("Rally", "Ward"), java.util.stream.StreamSupport.stream(afterScene.path("effects").spliterator(), false)
                    .map(e -> e.path("name").asText()).toList());

            assertNull(server.newSession());
            assertEquals("newSession", nextInbox.next("chat").path("system").asText());
            JsonNode afterSession = MAPPER.readTree(store.loadSheet(campaign.getId(), "actor"));
            assertFalse(afterSession.path("usage").has("session"));
            assertEquals(1, afterSession.path("usage").path("rest").path("used").asInt());
            assertEquals(List.of("Ward"), java.util.stream.StreamSupport.stream(afterSession.path("effects").spliterator(), false)
                    .map(e -> e.path("name").asText()).toList());
            assertTrue(store.historyTail(campaign.getId(), 20).stream().anyMatch(m -> "newSession".equals(m.path("system").asText())));
        } finally {
            next.abort();
        }
    }

    @Test
    void sceneEndAndNewSessionRefreshV2UseCountersByTheirRecordedPeriodLikeUsage() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("actor").name("Alice").ownerId(playerId()).build());
        // A v2 source's counters of every period, beside the v1 usage of the same periods; v1 and v2 must refresh alike.
        store.saveSheet(campaign.getId(), "actor", """
                {"featureRevision":0,"usage":{"feat:A":{"used":1,"per":"scene"},"feat:B":{"used":1,"per":"session"},
                "feat:C":{"used":1,"per":"rest"}},
                "automationState":{"version":1,"sources":{
                "feat-1":{"source":{"kind":"feature","name":"Luckbender"},"counters":{
                  "source":{"used":1,"per":"session"},"action-a":{"used":1,"per":"scene"},"action-b":{"used":2,"per":"rest"},
                  "action-c":{"used":1,"per":"shortRest"},"action-d":{"used":1,"per":"longRest"}}},
                "feat-2":{"source":{"kind":"feature","name":"Heartsteel"},"counters":{"source":{"used":1,"per":"scene"}}}}}}
                """);
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            inbox.next("hello");
            assertNull(server.endScene());
            JsonNode state = inbox.next("sheetFeature");
            // The browser receives the refreshed counters with the usage.
            JsonNode counters = state.path("automationState").path("sources").path("feat-1").path("counters");
            assertFalse(counters.has("action-a"));
            assertTrue(counters.has("source"));
            assertFalse(state.path("automationState").path("sources").path("feat-2").has("counters"));
            assertTrue(inbox.next("chat").path("text").asText().contains("3 uses refreshed"));
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "actor"));
            counters = saved.path("automationState").path("sources").path("feat-1").path("counters");
            assertEquals(List.of("action-b", "action-c", "action-d", "source"), dmmt.online.automation.Js.keys(counters).stream().sorted().toList());
            assertFalse(saved.path("usage").has("feat:A"));
            assertTrue(saved.path("usage").has("feat:B"));

            assertNull(server.newSession());
            saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "actor"));
            counters = saved.path("automationState").path("sources").path("feat-1").path("counters");
            assertEquals(List.of("action-b", "action-c", "action-d"), dmmt.online.automation.Js.keys(counters).stream().sorted().toList());
            assertEquals(2, counters.path("action-b").path("used").asInt());
            assertFalse(saved.path("usage").has("feat:B"));
            assertTrue(saved.path("usage").has("feat:C"));
            assertTrue(dmmt.online.automation.SavedAutomationState.valid(saved.path("automationState")));
        } finally {
            ws.abort();
        }
    }

    /**
     * period-resets.json (written by web/src/daggerheart/rest-resets.test.ts): a sheet of v1 originals with every limit spent, the
     * same sheet with the live (partly v2) catalog copies, and what a scene end and a new session must leave on them. The browser
     * test checks those results against v1 parity; this checks the host's real resetPeriod produces them.
     */
    @Test
    void sceneEndAndNewSessionMatchTheSharedPeriodResetFixture() throws Exception {
        JsonNode fixture;
        try (var in = OnlineSessionServerTest.class.getResourceAsStream("/daggerheart/automation-v2/period-resets.json")) {
            assertNotNull(in, "period-resets.json is missing");
            fixture = MAPPER.readTree(in);
        }
        campaign.getActors().add(Campaign.Actor.builder().id("v1").name("Old").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("v2").name("New").ownerId(playerId()).build());
        for (String event : List.of("scene", "session")) {
            store.saveSheet(campaign.getId(), "v1", fixture.path("v1").toString());
            store.saveSheet(campaign.getId(), "v2", fixture.path("v2").toString());
            assertNull("scene".equals(event) ? server.endScene() : server.newSession());
            JsonNode expected = fixture.path("after").path(event);
            for (String actor : List.of("v1", "v2")) {
                JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), actor));
                assertEquals(expected.path("usage"), saved.path("usage"), event + " usage of " + actor);
                assertTrue(dmmt.online.automation.SavedAutomationState.valid(saved.path("automationState")), event + " " + actor);
            }
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "v2"));
            ObjectNode counters = MAPPER.createObjectNode();
            saved.path("automationState").path("sources").fields().forEachRemaining(entry -> {
                if (!entry.getValue().path("legacy").asBoolean() && entry.getValue().has("counters"))
                    counters.set(entry.getKey(), entry.getValue().get("counters"));
            });
            assertEquals(expected.path("counters"), counters, event + " v2 counters");
            // Something was refreshed and something kept.
            assertTrue(fixture.path("v2").path("usage").size() > expected.path("usage").size(), event);
            assertTrue(expected.path("counters").size() > 0, event);
        }
    }

    @Test
    void sceneEndLeavesInvalidSavedAutomationStateUnchanged() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("actor").name("Alice").ownerId(playerId()).build());
        String invalid = "{\"version\":2,\"sources\":{\"feat-1\":{\"source\":{\"kind\":\"feature\",\"name\":\"X\"},"
                + "\"counters\":{\"source\":{\"used\":1,\"per\":\"scene\"}}}}}";
        store.saveSheet(campaign.getId(), "actor", "{\"featureRevision\":0,\"usage\":{\"feat:A\":{\"used\":1,\"per\":\"scene\"}},"
                + "\"automationState\":" + invalid + "}");
        assertNull(server.endScene());
        JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "actor"));
        assertEquals(MAPPER.readTree(invalid), saved.path("automationState"));
        assertFalse(saved.path("usage").has("feat:A"));
    }

    @Test
    void chargeReactionsRollFixedDamageOnceForBothAncestries() throws Exception {
        JsonNode ancestries = MAPPER.readTree(catalogs.resolve("ancestries.json").toFile()).path("entries");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            for (String ancestry : List.of("firbolg", "centaur")) {
                JsonNode charge = java.util.stream.StreamSupport.stream(ancestries.spliterator(), false)
                        .filter(entry -> ancestry.equals(entry.path("id").asText())).findFirst().orElseThrow()
                        .path("features").get(0);
                campaign.getActors().add(Campaign.Actor.builder().id(ancestry).name(ancestry).ownerId(playerId()).build());
                ObjectNode sheet = MAPPER.createObjectNode().put("featureRevision", 0);
                sheet.putObject("stress").put("on", 0).put("slots", 6);
                sheet.putObject("proficiency").put("on", 5).put("total", 5);
                sheet.putArray("heritage").add(charge);
                store.saveSheet(campaign.getId(), ancestry, sheet.toString());
                ws.sendText(MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                        .put("expression", "2d12").put("source", "action,trait:Agility")
                        .put("actorId", ancestry).toString(), true).join();
                JsonNode original = inbox.next("roll");
                ObjectNode action = MAPPER.createObjectNode().put("actorId", ancestry)
                        .put("key", "feat:Charge").put("actionId", "charge");
                action.putObject("roll").put("id", original.path("id").asLong()).put("ts", original.path("ts").asLong());
                var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/feature"))
                        .header("Cookie", cookie).header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(action.toString())).build();
                var response = http.send(request, HttpResponse.BodyHandlers.ofString());
                assertEquals(200, response.statusCode(), response.body());
                JsonNode damage = inbox.next("roll");
                assertEquals(List.of("damage", "featureAction:feat:Charge:charge"), List.of(damage.path("source").asText().split(",")));
                assertEquals(ancestry, damage.path("actorId").asText());
                assertEquals("1d12", damage.path("expression").asText());
                assertEquals(1, damage.path("rolls").size(), "Charge must not scale with Proficiency");
                assertTrue(damage.path("total").asInt() >= 1 && damage.path("total").asInt() <= 12);
                assertEquals(damage.path("rolls").get(0).asInt(), damage.path("total").asInt());
                assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), ancestry)).path("stress").path("on").asInt());
                assertEquals(400, http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode());
                assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), ancestry)).path("stress").path("on").asInt());
                List<JsonNode> history = store.historyTail(campaign.getId(), 50);
                assertEquals(1, history.stream().filter(entry -> entry.path("source").asText().startsWith("damage")
                        && ancestry.equals(entry.path("actorId").asText())).count());
                JsonNode savedOriginal = history.stream().filter(entry -> entry.path("id").equals(original.path("id"))
                        && entry.path("ts").equals(original.path("ts"))).findFirst().orElseThrow();
                assertEquals(original.path("rolls"), savedOriginal.path("rolls"));
                assertEquals(original.path("total"), savedOriginal.path("total"));
                assertTrue(savedOriginal.path("featureUses").toString().contains(ancestry + ":feat:Charge:charge"));
                assertEquals(0, history.stream().filter(entry -> entry.path("text").asText().contains("ACTION USED")).count());
            }
        } finally {
            ws.abort();
        }
    }

    @Test
    void featureCheckPublishesOneRollAndAppliesConfiguredStressConsequence() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("actor").name("Alice").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "actor", """
                {"featureRevision":0,"usage":{},"stress":{"on":0,"slots":6},
                "features":[{"name":"Unshakable","source":"Ancestry - Firbolg",
                "text":"When you would mark a Stress, roll a **d6**. On a result of 6, do not mark it.",
                "automation":{"actions":[{"id":"check","label":"Unshakable",
                "check":{"dice":"1d6","unless":6,"mark":"stress"}}]}}]}
                """);
        String cookie = cookie();
        ObjectNode action = MAPPER.createObjectNode().put("actorId", "actor")
                .put("key", "feat:Unshakable").put("actionId", "check");
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/feature"))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(action.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        JsonNode result = store.historyTail(campaign.getId(), 10).stream()
                .filter(entry -> entry.path("featureRoll").isObject()).findFirst().orElseThrow();
        int die = result.path("featureRoll").path("result").asInt();
        assertTrue(die >= 1 && die <= 6);
        assertEquals(die == 6 ? "No Stress marked." : "Marked 1 Stress.", result.path("featureRoll").path("consequence").asText());
        assertEquals("Unshakable", result.path("rollSource").path("name").asText());
        assertEquals("Ancestry - Firbolg", result.path("rollSource").path("source").asText());
        assertEquals("When you would mark a Stress, roll a **d6**. On a result of 6, do not mark it.",
                result.path("rollSource").path("text").asText());
        assertEquals(die == 6 ? 0 : 1, MAPPER.readTree(store.loadSheet(campaign.getId(), "actor"))
                .path("stress").path("on").asInt());
        assertEquals(0, store.historyTail(campaign.getId(), 10).stream()
                .filter(entry -> entry.path("text").asText().contains("ACTION USED")).count());
    }

    // ---- task G3d: consumables and tokens ----------------------------------------------------------------------------------

    private static final Path G3D_FIXTURE = Path.of("src/test/resources/daggerheart/automation-v2/g3d-conversions.json");

    private JsonNode catalogAutomation(String file, String id) throws Exception {
        for (JsonNode entry : MAPPER.readTree(catalogs.resolve(file).toFile()).path("entries"))
            if (id.equals(entry.path("id").asText())) return entry.path("automation");
        throw new AssertionError(id);
    }

    private static ObjectNode g3dPlainRoll(int... faces) {
        ObjectNode roll = MAPPER.createObjectNode().put("kind", "plain");
        roll.putArray("tags");
        roll.put("weapon", false).put("magic", false).put("weaponName", "").put("weaponRange", "")
                .put("ownWeapon", false).put("damageSource", "").put("spellCard", "").put("spellDomain", "")
                .put("total", java.util.Arrays.stream(faces).sum()).put("hasDuality", false).put("hope", 0).put("fear", 0)
                .put("critical", false).put("outcome", "").put("successKnown", false).put("success", false).put("difficulty", 0);
        for (int face : faces)
            roll.withArray("dice").addObject().put("face", face).put("sides", 6).put("kept", true).put("source", "Confusing Aura").put("pool", "dice");
        return roll;
    }

    /** v1: the host rolls one d6 per layer; any 5 or higher destroys one layer, otherwise every layer ends (the host's reference for G3d). */
    @Test
    void layerRollOfV1RollsADieForEachLayerAndDestroysOneLayerOrAll() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("aura-v1").name("Alice").ownerId(playerId()).build());
        String cookie = cookie();
        for (int attempt = 0; attempt < 10; attempt++) {
            ObjectNode sheet = communitySheet("Seaborne");
            ObjectNode feature = sheet.putArray("features").addObject().put("name", "Confusing Aura").put("source", "Domain card");
            feature.set("automation", catalogAutomation("domain-cards.json", "confusing-aura").deepCopy());
            sheet.withObject("/resources").put("aura-layers", 3);
            sheet.putArray("effects").addObject().put("id", "aura-1").put("name", "Confusing Aura").put("kind", "buff").put("until", "manual")
                    .put("tokenResource", "aura-layers");
            store.saveSheet(campaign.getId(), "aura-v1", sheet.toString());
            HttpResponse<String> response = featureHttp(cookie, MAPPER.createObjectNode().put("actorId", "aura-v1")
                    .put("key", "feat:Confusing Aura").put("actionId", "defend"));
            assertEquals(200, response.statusCode(), response.body());
            JsonNode result = store.historyTail(campaign.getId(), 50).stream().filter(entry -> entry.path("featureRoll").isObject())
                    .reduce((first, second) -> second).orElseThrow();
            assertEquals(3, result.path("rolls").size());
            boolean avoided = java.util.stream.StreamSupport.stream(result.path("rolls").spliterator(), false).anyMatch(face -> face.asInt() >= 5);
            assertEquals(avoided ? 2 : 0, MAPPER.readTree(store.loadSheet(campaign.getId(), "aura-v1")).path("resources").path("aura-layers").asInt());
            assertEquals(avoided ? "Attack fails; one layer is destroyed. 2 layers remain."
                    : "All dice were 4 or lower: take the damage and Confusing Aura ends.", result.path("featureRoll").path("consequence").asText());
        }
    }

    private ObjectNode g3dBatch(String actor, String key, String name, String kind, String rule, JsonNode sheet) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", actor).put("rule", rule);
        request.putObject("source").put("key", key).put("name", name);
        ObjectNode source = request.putObject("sources").putObject(key);
        source.set("expected", sheet.path("automationState").path("sources").path(key).isMissingNode()
                ? MAPPER.nullNode() : sheet.path("automationState").path("sources").path(key).deepCopy());
        source.put("kind", kind).put("name", name);
        request.putArray("operations");
        return request;
    }

    private static void g3dPool(ObjectNode request, String actor, String pool, String operation, int requested, int before, int after) {
        ObjectNode change = request.withArray("operations").addObject().put("type", "change");
        change.putObject("resource").putObject("resource").put("actor", actor).put("pool", pool);
        change.put("operation", operation).put("requested", requested).put("amount", Math.abs(after - before)).put("before", before).put("after", after);
    }

    /** v2: the roll and the layer change commit together; the aura (an effect that lasts while the pool is above 0) ends with the last layer. */
    @Test
    void layerRollOfV2CommitsTheRollAndTheLayerChangeAndTheAuraEndsWithItsLastLayer() throws Exception {
        Campaign.Actor actor = Campaign.Actor.builder().id("aura-v2").name("Alice").ownerId(playerId()).build();
        campaign.getActors().add(actor);
        JsonNode converted = MAPPER.readTree(G3D_FIXTURE.toFile()).path("confusing-aura");
        ObjectNode effect = null;
        for (JsonNode rule : converted.path("rules")) if ("trigger-activate".equals(rule.path("id").asText()))
            for (JsonNode step : rule.path("steps")) if ("applyEffect".equals(step.path("type").asText())) effect = step.path("effect").deepCopy();
        effect.put("until", effect.path("duration").asText()).remove("duration");
        effect.put("id", "aura-1").put("source", "Confusing Aura").put("sourceActorId", actor.getId()).put("sourceKey", "feature-1");
        effect.putObject("params");
        ObjectNode sheet = communitySheet("Seaborne");
        // The converted copy stands in for the catalog's after task R3; until then the catalog's v1 copy would win (task R2).
        compendiumDir = Files.createDirectories(temp.resolve("no-catalog"));
        sheet.putArray("features").addObject().put("instanceId", "feature-1").put("name", "Confusing Aura").set("automation", converted.deepCopy());
        sheet.withObject("/resources").put("aura-layers", 3);
        sheet.putArray("effects").add(effect);
        sheet.putObject("automationState").put("version", 1).putObject("sources").putObject("feature-1")
                .putObject("source").put("kind", "feature").put("name", "Confusing Aura");
        store.saveSheet(campaign.getId(), actor.getId(), sheet.toString());
        String cookie = cookie();

        ObjectNode save = g3dBatch(actor.getId(), "feature-1", "Confusing Aura", "feature", "action-defend", sheet);
        save.withArray("operations").addObject().put("type", "roll").put("label", "Roll Confusing Aura layers")
                .putObject("roll").set("roll", g3dPlainRoll(1, 5, 2));
        g3dPool(save, actor.getId(), "aura-layers", "clear", 1, 3, 2);
        save.putArray("reports").addObject().put("title", "Confusing Aura - Roll Confusing Aura layers")
                .putArray("lines").add("Attack fails; one layer is destroyed. 2 layers remain.");
        HttpResponse<String> saved = automationBatchHttp(cookie, save);
        assertEquals(200, saved.statusCode(), saved.body());
        JsonNode afterSave = MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId()));
        assertEquals(2, afterSave.path("resources").path("aura-layers").asInt());
        assertEquals(1, afterSave.path("effects").size(), "a layer is left, so the aura lasts");
        JsonNode message = dmMessages.stream().filter(entry -> "chat".equals(entry.path("type").asText())
                && entry.path("text").asText().contains("Roll Confusing Aura layers")).findFirst().orElseThrow();
        assertEquals(8, message.path("automationRolls").get(0).path("roll").path("roll").path("total").asInt());
        assertTrue(message.path("text").asText().contains("2 layers remain."));

        ObjectNode stale = g3dBatch(actor.getId(), "feature-1", "Confusing Aura", "feature", "action-defend", afterSave);
        g3dPool(stale, actor.getId(), "aura-layers", "clear", 1, 3, 2);
        assertEquals(409, automationBatchHttp(cookie, stale).statusCode());
        assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId())).path("resources").path("aura-layers").asInt());

        ObjectNode end = g3dBatch(actor.getId(), "feature-1", "Confusing Aura", "feature", "action-defend", afterSave);
        end.withArray("operations").addObject().put("type", "roll").put("label", "Roll Confusing Aura layers")
                .putObject("roll").set("roll", g3dPlainRoll(4, 1));
        ObjectNode clear = end.withArray("operations").addObject().put("type", "change");
        clear.putObject("resource").putObject("resource").put("actor", actor.getId()).put("pool", "aura-layers");
        clear.put("operation", "clear").put("requested", 2).put("amount", 2).put("before", 2).put("after", 0);
        assertEquals(200, automationBatchHttp(cookie, end).statusCode());
        JsonNode afterEnd = MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId()));
        assertEquals(0, afterEnd.path("resources").path("aura-layers").asInt());
        assertEquals(0, afterEnd.path("effects").size(), "the host's lifecycle ends the aura with its last layer");
    }

    /**
     * The batches the v2 runtime builds for the converted entries (pinned by the browser test in g3d-batches.json) apply on the host
     * and leave the sheet as the runtime staged it: the pools, the quantity (an emptied jar leaves the sheet) and the effects the
     * lifecycle settles.
     */
    @Test
    void batchesOfTheV2RuntimeApplyOnTheHostAsTheRuntimeStagedThem() throws Exception {
        JsonNode scenarios = MAPPER.readTree(Path.of("src/test/resources/daggerheart/automation-v2/g3d-batches.json").toFile());
        String cookie = cookie();
        int n = 0;
        for (JsonNode raw : scenarios) {
            String id = "fx-" + n++;
            campaign.getActors().add(Campaign.Actor.builder().id(id).name("Alice").ownerId(playerId()).build());
            JsonNode scenario = MAPPER.readTree(raw.toString().replace("ACTOR", id));
            String name = scenario.path("name").asText();
            JsonNode start = scenario.path("start");
            ObjectNode sheet = communitySheet("Seaborne");
            // The converted copies stand in for the catalog's after task R3; until then the catalog's v1 copies would win (R2).
            compendiumDir = Files.createDirectories(temp.resolve("no-catalog"));
            sheet.set("resources", start.path("resources").deepCopy());
            sheet.set("effects", start.path("effects").deepCopy());
            sheet.set("inventory", start.path("inventory").deepCopy());
            sheet.set("features", start.path("features").deepCopy());
            store.saveSheet(campaign.getId(), id, sheet.toString());
            HttpResponse<String> response = automationBatchHttp(cookie, (ObjectNode) scenario.path("request"));
            assertEquals(200, response.statusCode(), name + ": " + response.body());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), id));
            JsonNode expected = scenario.path("expected");
            for (var pool : expected.path("resources").properties())
                assertEquals(pool.getValue().asInt(), saved.path("resources").path(pool.getKey()).asInt(), name + ": " + pool.getKey());
            String source = scenario.path("source").asText();
            JsonNode row = null;
            for (JsonNode candidate : saved.path("inventory")) if (source.equals(candidate.path("instanceId").asText())) row = candidate;
            if (expected.path("quantity").isNull() && source.startsWith("item"))
                assertNull(row, name + ": the emptied jar leaves the sheet");
            else if (source.startsWith("item")) assertEquals(expected.path("quantity").asInt(), row.path("qty").asInt(), name);
            List<String> effects = new ArrayList<>();
            for (JsonNode effect : saved.path("effects")) effects.add(effect.path("name").asText());
            List<String> wanted = new ArrayList<>();
            for (JsonNode effect : expected.path("effects")) wanted.add(effect.asText());
            assertEquals(wanted, effects, name);
        }
    }

    /** v2: the unit is used up, and the portion pool refilled, in the same batch that pays the last portion. */
    @Test
    void portionsOfV2RefillThePoolAndUseUpTheJarInOneBatchOnlyWhenThePoolIsEmpty() throws Exception {
        Campaign.Actor actor = Campaign.Actor.builder().id("jam-v2").name("Alice").ownerId(playerId()).build();
        campaign.getActors().add(actor);
        JsonNode converted = MAPPER.readTree(G3D_FIXTURE.toFile()).path("boomberry-jam");
        ObjectNode sheet = communitySheet("Seaborne");
        // The converted copy stands in for the catalog's after task R3; until then the catalog's v1 copy would win (task R2).
        compendiumDir = Files.createDirectories(temp.resolve("no-catalog"));
        sheet.putArray("inventory").addObject().put("instanceId", "jam-1").put("name", "Boomberry Jam").put("type", "consumable")
                .put("qty", 2).set("automation", converted.deepCopy());
        sheet.withObject("/resources").put("jam_portions", 2);
        sheet.putObject("automationState").put("version", 1).putObject("sources").putObject("jam-1")
                .putObject("source").put("kind", "item").put("name", "Boomberry Jam");
        store.saveSheet(campaign.getId(), actor.getId(), sheet.toString());
        String cookie = cookie();
        java.util.function.Function<JsonNode, ObjectNode> eat = current -> g3dBatch(actor.getId(), "jam-1", "Boomberry Jam", "item", "action-eat", current);

        // A portion left in the jar after paying: only the portion is spent.
        ObjectNode first = eat.apply(sheet);
        g3dPool(first, actor.getId(), "jam_portions", "mark", 1, 2, 1);
        assertEquals(200, automationBatchHttp(cookie, first).statusCode());
        JsonNode afterFirst = MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId()));
        assertEquals(1, afterFirst.path("resources").path("jam_portions").asInt());
        assertEquals(2, afterFirst.path("inventory").get(0).path("qty").asInt());

        // The last portion: the refill and the jar's use are part of the same batch, or none of it applies.
        ObjectNode last = eat.apply(afterFirst);
        g3dPool(last, actor.getId(), "jam_portions", "mark", 1, 1, 0);
        g3dPool(last, actor.getId(), "jam_portions", "set", 5, 0, 5);
        last.withArray("operations").addObject().put("type", "consumeItem").put("source", "jam-1").put("amount", 1).put("before", 2).put("after", 1);
        ObjectNode stale = last.deepCopy();
        ((ObjectNode) stale.withArray("operations").get(2)).put("before", 3).put("after", 2);
        assertEquals(409, automationBatchHttp(cookie, stale).statusCode());
        JsonNode untouched = MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId()));
        assertEquals(1, untouched.path("resources").path("jam_portions").asInt());
        assertEquals(2, untouched.path("inventory").get(0).path("qty").asInt());
        assertEquals(200, automationBatchHttp(cookie, last).statusCode());
        JsonNode afterLast = MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId()));
        assertEquals(5, afterLast.path("resources").path("jam_portions").asInt());
        assertEquals(1, afterLast.path("inventory").get(0).path("qty").asInt());

        // Throwing the last jar uses it up and leaves the next one's pool full.
        ObjectNode thrown = g3dBatch(actor.getId(), "jam-1", "Boomberry Jam", "item", "action-throw", afterLast);
        g3dPool(thrown, actor.getId(), "jam_portions", "set", 5, 5, 5);
        thrown.withArray("operations").addObject().put("type", "consumeItem").put("source", "jam-1").put("amount", 1).put("before", 1).put("after", 0);
        assertEquals(200, automationBatchHttp(cookie, thrown).statusCode());
        JsonNode afterThrow = MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId()));
        assertEquals(5, afterThrow.path("resources").path("jam_portions").asInt());
        // An emptied stack leaves the sheet, as in v1; an action of the used-up jar cannot be committed any more.
        assertEquals(0, afterThrow.path("inventory").size());
        ObjectNode again = eat.apply(afterThrow);
        g3dPool(again, actor.getId(), "jam_portions", "mark", 1, 5, 4);
        assertTrue(automationBatchHttp(cookie, again).statusCode() >= 400);
        assertEquals(5, MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId())).path("resources").path("jam_portions").asInt());
    }

    @Test
    void campaignNotesAuthenticateIsolateOwnersAndShareWithLaterPlayers() throws Exception {
        assertEquals(401, notesHttp(null, "", null).statusCode());
        String alice = cookie();
        assertEquals(1, MAPPER.readTree(notesHttp(alice, "", null).body()).size());
        assertEquals(200, notesHttp(alice, "", MAPPER.readTree("""
                {"action":"create","path":"private","name":"Sessions","folder":true}
                """)).statusCode());
        JsonNode created = MAPPER.readTree(notesHttp(alice, "", MAPPER.readTree("""
                {"action":"create","path":"private/Sessions","name":"Secret","folder":false}
                """)).body());
        assertEquals("private/Sessions/Secret.txt", created.path("path").asText());
        Campaign.Player bob = Campaign.Player.builder().name("Bob")
                .passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build();
        campaign.getPlayers().add(bob);
        String bobCookie = playerCookie(bob);
        assertEquals(1, MAPPER.readTree(notesHttp(bobCookie, "", null).body()).size());
        assertEquals(404, notesHttp(bobCookie, "/content?path=private%2FSessions%2FSecret.txt", null).statusCode());
        for (String action : List.of("rename", "delete", "save")) {
            ObjectNode forged = MAPPER.createObjectNode().put("action", action).put("path", created.path("path").asText())
                    .put("name", "Stolen").put("text", "Stolen").put("revision", "").put("playerId", playerId());
            assertEquals(404, notesHttp(bobCookie, "", forged).statusCode());
        }
        JsonNode original = MAPPER.readTree(notesHttp(alice, "/content?path=group.txt", null).body());
        ObjectNode save = MAPPER.createObjectNode().put("action", "save").put("path", "group.txt")
                .put("text", "Shared plans").put("revision", original.path("revision").asText());
        assertEquals(200, notesHttp(alice, "", save).statusCode());
        assertEquals("Shared plans", MAPPER.readTree(notesHttp(bobCookie, "/content?path=group.txt", null).body()).path("text").asText());
        assertEquals(409, notesHttp(bobCookie, "", save.put("text", "Stale draft")).statusCode());
        assertEquals("Shared plans", new CampaignNotes(store.root()).read(campaign.getId(), bob.getId(), "group.txt").text());
        assertEquals(403, notesHttp(bobCookie, "", MAPPER.readTree("""
                {"action":"delete","path":"group.txt"}
                """)).statusCode());
        Inbox inbox = new Inbox();
        WebSocket ws = connect(alice, inbox);
        try {
            assertTrue(inbox.next("hello").path("notes").asBoolean());
        } finally { ws.abort(); }
    }

    @Test
    void campaignNotesRejectMalformedAndTraversalRequestsWithoutLosingText() throws Exception {
        String cookie = cookie();
        for (String body : List.of("null", "[]", "{}", "{\"action\":\"create\",\"path\":\"private\",\"folder\":\"yes\",\"name\":\"X\"}",
                "{\"action\":\"save\",\"path\":\"group.txt\",\"revision\":\"x\",\"text\":42}")) {
            assertEquals(400, notesHttp(cookie, "", MAPPER.readTree(body)).statusCode(), body);
        }
        assertEquals(400, notesHttp(cookie, "/content?path=private%2F..%2Fother.txt", null).statusCode());
        assertEquals(404, notesHttp(cookie, "/content?path=players%2Fsomeone%2Fsecret.txt", null).statusCode());
        assertEquals(404, notesHttp(cookie, "/content", null).statusCode());
        assertEquals("", MAPPER.readTree(notesHttp(cookie, "/content?path=group.txt", null).body()).path("text").asText());
    }

    @Test
    void campaignNotesStorageFailuresReturnExplicitErrors() throws Exception {
        String cookie = cookie();
        Path notesFolder = store.root().resolve(campaign.getId()).resolve("notes");
        java.nio.file.Files.writeString(notesFolder, "not a directory");
        var response = notesHttp(cookie, "", null);
        assertEquals(500, response.statusCode());
        assertTrue(MAPPER.readTree(response.body()).path("error").asText().contains("Could not access campaign notes"));
    }

    private HttpResponse<String> notesHttp(String cookie, String path, JsonNode body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/notes" + path))
                .header("Content-Type", "application/json");
        if (cookie != null) request.header("Cookie", cookie);
        if (body != null) request.POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<byte[]> handoutHttp(String cookie, String path) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/handouts" + path));
        if (cookie != null) request.header("Cookie", cookie);
        return http.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    @Test
    void handoutsAreFilteredPerPlayerServedOnlyWhenGrantedAndBroadcastWhenShown() throws Exception {
        var image = new java.awt.image.BufferedImage(4, 4, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        var png = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image, "png", png);
        CampaignHandouts handouts = server.handouts();
        handouts.createFolder("", "Maps");
        var secret = handouts.addImage("Maps", "Secret", png.toByteArray());
        var open = handouts.addImage("Maps", "Open", png.toByteArray());
        Campaign.Player bob = Campaign.Player.builder().name("Bob")
                .passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build();
        campaign.getPlayers().add(bob);
        String alice = cookie();
        String bobCookie = playerCookie(bob);

        assertEquals(401, handoutHttp(null, "").statusCode());
        assertEquals(0, MAPPER.readTree(handoutHttp(alice, "").body()).path("files").size());
        assertEquals(404, handoutHttp(alice, "/" + secret.id).statusCode());

        handouts.grant(List.of(open.id), false, java.util.Set.of(playerId()));
        JsonNode aliceList = MAPPER.readTree(handoutHttp(alice, "").body());
        assertEquals(1, aliceList.path("files").size());
        assertEquals("Open", aliceList.path("files").get(0).path("name").asText());
        assertEquals("Maps", aliceList.path("files").get(0).path("folder").asText());
        assertEquals(200, handoutHttp(alice, "/" + open.id).statusCode());
        assertEquals(404, handoutHttp(bobCookie, "/" + open.id).statusCode());
        assertEquals(0, MAPPER.readTree(handoutHttp(bobCookie, "").body()).path("files").size());

        Inbox inbox = new Inbox();
        WebSocket ws = connect(alice, inbox);
        try {
            assertTrue(inbox.next("hello").path("handouts").asBoolean());
            assertEquals(1, inbox.next("handouts").path("files").size());
            handouts.show(secret.id);
            assertEquals(secret.id, inbox.next("handoutShow").path("id").asText());
            assertEquals(200, handoutHttp(alice, "/" + secret.id).statusCode());
            assertEquals(200, handoutHttp(bobCookie, "/" + secret.id).statusCode());
        } finally { ws.abort(); }
    }

    @Test
    void onlyHostCanDeleteMessagesAndDeletionPersistsInSnapshots() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        inbox.next("snapshot");
        try {
            ws.sendText("{\"type\":\"chat\",\"text\":\"remove me\"}", true).join();
            JsonNode message = inbox.next("chat");
            long id = message.path("id").asLong();
            long ts = message.path("ts").asLong();
            ws.sendText("{\"type\":\"chatDeleted\",\"id\":" + id + ",\"ts\":" + ts + "}", true).join();
            assertEquals("Unknown message", inbox.next("error").path("message").asText());
            assertEquals(1, server.dmHistory(100).size(), "A forged player deletion does not change history");
            assertEquals(null, server.dmDeleteMessage(id, ts));
            JsonNode deleted = inbox.next("chatDeleted");
            assertEquals(id, deleted.path("id").asLong());
            assertEquals(ts, deleted.path("ts").asLong());
            assertEquals(deleted, dmMessages.getLast());
            assertTrue(server.dmHistory(100).isEmpty());
            assertTrue(new CampaignStore(store.root()).historyTail(campaign.getId(), 100).isEmpty());
            assertNotNull(server.dmDeleteMessage(id, ts), "Deleting a missing message reports an error");
            Inbox late = new Inbox();
            WebSocket later = connect(cookie, late);
            try {
                assertTrue(late.next("snapshot").path("state").path("chatTail").isEmpty());
            } finally { later.abort(); }
            assertEquals(null, server.dmRoll("1d6", null, true));
            JsonNode roll = inbox.next("roll");
            assertEquals(null, server.dmDeleteMessage(roll.path("id").asLong(), roll.path("ts").asLong()));
            inbox.next("chatDeleted");
            assertTrue(server.dmHistory(100).isEmpty(), "Rolls can also be deleted");
        } finally { ws.abort(); }
    }

    @Test
    void whisperDeletionOnlyReachesItsAudienceAndCannotTargetPlayerPrivateChat() throws Exception {
        Campaign.Player bob = Campaign.Player.builder().name("Bob")
                .passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build();
        campaign.getPlayers().add(bob);
        server.publish(state("m1", 0), "m1/l1");
        Inbox aliceInbox = new Inbox();
        Inbox bobInbox = new Inbox();
        WebSocket alice = connect(cookie(), aliceInbox);
        WebSocket bobSocket = connect(playerCookie(bob), bobInbox);
        aliceInbox.next("snapshot");
        bobInbox.next("snapshot");
        try {
            server.dmChat("private DM message", playerId());
            JsonNode whisper = aliceInbox.next("chat");
            assertEquals(null, server.dmDeleteMessage(whisper.path("id").asLong(), whisper.path("ts").asLong()));
            aliceInbox.next("chatDeleted");
            server.dmChat("barrier", null);
            while (true) {
                JsonNode seen = bobInbox.messages.poll(5, TimeUnit.SECONDS);
                assertNotNull(seen, "Public barrier arrives after the private deletion");
                assertFalse("chatDeleted".equals(seen.path("type").asText()));
                assertTrue(seen.path("id").asLong() != whisper.path("id").asLong());
                if ("barrier".equals(seen.path("text").asText())) break;
            }
            alice.sendText("{\"type\":\"chat\",\"text\":\"private player message\",\"toId\":\"" + bob.getId() + "\"}", true).join();
            JsonNode privateChat = bobInbox.next("chat");
            assertNotNull(server.dmDeleteMessage(privateChat.path("id").asLong(), privateChat.path("ts").asLong()));
            assertTrue(store.historyTail(campaign.getId(), 100).contains(privateChat));
        } finally { alice.abort(); bobSocket.abort(); }
    }

    @Test
    void playersOnDifferentMapsOnlyReceiveTheirOwnMapAndMovedPlayersGetSnapshots() throws Exception {
        Campaign.Player bob = Campaign.Player.builder().name("Bob")
                .passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build();
        campaign.getPlayers().add(bob);
        server.publishMaps(Map.of("m1/l1", state("m1", 0), "m2/l1", state("m2", 0)),
                Map.of(bob.getId(), "m2/l1"), "m1/l1", "m1/l1");
        Inbox aliceInbox = new Inbox();
        Inbox bobInbox = new Inbox();
        WebSocket alice = connect(cookie(), aliceInbox);
        WebSocket bobSocket = connect(playerCookie(bob), bobInbox);
        try {
            assertEquals("m1", aliceInbox.next("snapshot").path("state").path("mapId").asText());
            assertEquals("m2", bobInbox.next("snapshot").path("state").path("mapId").asText());
            assertEquals("m2/l1", server.mapKeyOf(bob.getId()));
            assertEquals("m1/l1", server.mapKeyOf(playerId()));

            server.publishMaps(Map.of("m1/l1", state("m1", 0), "m2/l1", state("m2", 5)),
                    Map.of(bob.getId(), "m2/l1"), "m1/l1", "m1/l1");
            JsonNode bobDelta = bobInbox.next("delta");
            assertFalse(bobDelta.path("ops").isEmpty());
            server.dmChat("barrier", null);
            while (true) {
                JsonNode seen = aliceInbox.messages.poll(5, TimeUnit.SECONDS);
                assertNotNull(seen, "Alice receives the barrier");
                assertFalse(java.util.Set.of("delta", "snapshot").contains(seen.path("type").asText()),
                        "Alice must not receive changes of Bob's map");
                if ("barrier".equals(seen.path("text").asText())) break;
            }

            server.publishMaps(Map.of("m2/l1", state("m2", 5)), Map.of(), "m2/l1", "m2/l1");
            assertEquals("m2", aliceInbox.next("snapshot").path("state").path("mapId").asText());
            assertEquals(java.util.Set.of("m2/l1"), server.publishedMapKeys());
            assertFalse(server.isPublished("m1/l1"));
        } finally { alice.abort(); bobSocket.abort(); }
    }

    @Test
    void failedDeletionKeepsMessagesAndDeletingSharedOffersRevokesCachedAccess() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("source").name("Mara").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("target").name("Rook").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "source", "{\"inventory\":[{\"name\":\"Potion\",\"type\":\"consumable\",\"qty\":2}]}");
        store.saveSheet(campaign.getId(), "target", "{\"inventory\":[]}");
        server.publish(state("m1", 0), "m1/l1");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        inbox.next("snapshot");
        try {
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "source").put("category", "item").put("offerQuantity", 2);
            request.set("item", MAPPER.readTree("{\"name\":\"Potion\",\"type\":\"consumable\",\"qty\":2}"));
            var posted = cardHttp(cookie, "", request);
            assertEquals(200, posted.statusCode());
            String cardId = MAPPER.readTree(posted.body()).path("cardId").asText();
            JsonNode message = inbox.next("chat");
            long id = message.path("id").asLong();
            long ts = message.path("ts").asLong();
            Path history = store.root().resolve(campaign.getId()).resolve("history.jsonl");
            java.nio.file.Files.writeString(history, "invalid\n", java.nio.file.StandardOpenOption.APPEND);
            String error = server.dmDeleteMessage(id, ts);
            assertNotNull(error);
            assertTrue(error.startsWith("Could not delete chat message:"));
            assertTrue(server.dmHistory(100).stream().anyMatch(entry -> ((ObjectNode) entry.deepCopy()).without("dmActions").equals(message)));
            assertEquals("chat", dmMessages.getLast().path("type").asText(), "No deletion notification on failure");
            assertEquals(200, cardHttp(cookie, "/" + cardId, null).statusCode());
            java.nio.file.Files.writeString(history, message + "\n");
            assertEquals(null, server.dmDeleteMessage(id, ts));
            inbox.next("chatDeleted");
            assertEquals(404, cardHttp(cookie, "/" + cardId, null).statusCode());
            assertEquals(409, cardHttp(cookie, "/" + cardId + "/grab",
                    MAPPER.createObjectNode().put("actorId", "target")).statusCode());
            assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "source")).path("inventory").get(0).path("qty").asInt());
        } finally { ws.abort(); }
    }

    private HttpResponse<String> cardHttp(String cookie, String path, JsonNode body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/chat-cards" + path))
                .header("Cookie", cookie).header("Content-Type", "application/json");
        if (body != null) builder.POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void sharedCardsTransferLiveStockAtomicallyAndRejectStaleSaves() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("source").name("Mara").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("target").name("Rook").ownerId(playerId()).build());
        ObjectNode original = (ObjectNode) MAPPER.readTree("""
                {"name":"Mara","inventory":[{"name":"Potion","type":"consumable","note":"Clear **HP**","qty":2}]}
                """);
        String image = MAPPER.readTree(Path.of("dmmap-daggerheart", "consumables.json").toFile())
                .path("entries").get(0).path("image").asText();
        ((ObjectNode) original.path("inventory").get(0)).put("image", image);
        store.saveSheet(campaign.getId(), "source", original.toString());
        store.saveSheet(campaign.getId(), "target", "{\"name\":\"Rook\",\"inventory\":[]}");
        server.publish(state("m1", 0), "m1/l1");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        JsonNode hello = inbox.next("hello");
        assertTrue(hello.path("chatCards").asBoolean());
        assertTrue(hello.path("transferOffers").asBoolean());
        inbox.next("snapshot");
        inbox.next("roster");
        try {
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "source").put("category", "item").put("offerQuantity", 2);
            request.set("item", original.path("inventory").get(0));
            HttpResponse<String> post = cardHttp(cookie, "", request);
            assertEquals(200, post.statusCode(), post.body());
            String id = MAPPER.readTree(post.body()).path("cardId").asText();
            JsonNode message = inbox.next("chat");
            assertEquals("Mara", message.path("from").asText());
            assertTrue(message.path("text").asText().contains("Clear **HP**"));
            assertEquals("Potion", message.path("sharedCard").path("item").path("name").asText());
            assertEquals(image, message.path("sharedCard").path("item").path("image").asText());
            assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "source")).path("inventory").get(0).path("qty").asInt());
            HttpResponse<String> duplicate = cardHttp(cookie, "", request);
            assertEquals(200, duplicate.statusCode());
            String duplicateId = MAPPER.readTree(duplicate.body()).path("cardId").asText();
            var grabs = new java.util.ArrayList<CompletableFuture<HttpResponse<String>>>();
            for (int i = 0; i < 3; i++) {
                grabs.add(http.sendAsync(HttpRequest.newBuilder(URI.create("http://localhost:" + port
                                + "/api/chat-cards/" + (i == 1 ? duplicateId : id) + "/grab")).header("Cookie", cookie)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"actorId\":\"target\"}")).build(),
                        HttpResponse.BodyHandlers.ofString()));
            }
            int success = 0;
            for (var grab : grabs) {
                int status = grab.get(5, TimeUnit.SECONDS).statusCode();
                if (status == 200) success++;
                else assertEquals(409, status);
            }
            assertEquals(2, success);
            assertEquals(0, MAPPER.readTree(cardHttp(cookie, "/" + id, null).body()).path("available").asInt());
            assertEquals(0, MAPPER.readTree(cardHttp(cookie, "/" + duplicateId, null).body()).path("available").asInt());
            JsonNode source = MAPPER.readTree(store.loadSheet(campaign.getId(), "source"));
            JsonNode target = MAPPER.readTree(store.loadSheet(campaign.getId(), "target"));
            assertEquals(0, source.path("inventory").size(), "Emptied stacks are removed");
            assertEquals(2, target.path("inventory").get(0).path("qty").asInt());
            assertEquals(image, target.path("inventory").get(0).path("image").asText());
            assertEquals(2, source.path("inventoryRevision").asInt());
            assertEquals("sheetInventory", inbox.next("sheetInventory").path("type").asText());
            var stale = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/source"))
                    .header("Cookie", cookie).PUT(HttpRequest.BodyPublishers.ofString(original.toString())).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(409, stale.statusCode());
            assertEquals(source, MAPPER.readTree(stale.body()).path("sheet"));
            var current = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/source"))
                    .header("Cookie", cookie).PUT(HttpRequest.BodyPublishers.ofString(source.toString())).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, current.statusCode());
            Inbox late = new Inbox();
            WebSocket second = connect(cookie, late);
            try {
                assertEquals(2, late.next("snapshot").path("state").path("chatTail").size());
            } finally { second.abort(); }
        } finally { ws.abort(); }
    }

    @Test
    void sharedWhispersEnforceVisibilityOwnershipAndDescriptionIntegrity() throws Exception {
        Campaign.Player bob = Campaign.Player.builder().name("Bob")
                .passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build();
        campaign.getPlayers().add(bob);
        campaign.getActors().add(Campaign.Actor.builder().id("source").name("Mara").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("target").name("Rook").ownerId(bob.getId()).build());
        ObjectNode source = (ObjectNode) MAPPER.readTree("""
                {"features":[{"source":"Class","name":"Feature","text":"**Feature** description"}],
                 "loadout":[{"name":"Spell","domain":"Sage","level":1,"type":"Spell","recall":1,"text":"Spell description","spellcast":"Instinct"}],
                 "inventory":[{"name":"Torch","type":"gear","qty":1}]}
                """);
        store.saveSheet(campaign.getId(), "source", source.toString());
        store.saveSheet(campaign.getId(), "target", "{\"name\":\"Rook\"}");
        server.publish(state("m1", 0), "m1/l1");
        String aliceCookie = cookie();
        String bobCookie = playerCookie(bob);
        Inbox aliceInbox = new Inbox();
        Inbox bobInbox = new Inbox();
        WebSocket alice = connect(aliceCookie, aliceInbox);
        WebSocket bobSocket = connect(bobCookie, bobInbox);
        try {
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "source").put("category", "domain").put("toId", "dm");
            request.set("item", source.path("loadout").get(0));
            assertEquals(400, cardHttp(bobCookie, "", request).statusCode(), "Cannot post another actor's entries");
            ObjectNode forged = request.deepCopy();
            ((ObjectNode) forged.get("item")).put("text", "Forged");
            assertEquals(400, cardHttp(aliceCookie, "", forged).statusCode());
            var posted = cardHttp(aliceCookie, "", request);
            assertEquals(200, posted.statusCode());
            String id = MAPPER.readTree(posted.body()).path("cardId").asText();
            assertEquals(404, cardHttp(bobCookie, "/" + id, null).statusCode());
            assertEquals(409, cardHttp(bobCookie, "/" + id + "/grab",
                    MAPPER.createObjectNode().put("actorId", "target")).statusCode());
            Inbox late = new Inbox();
            WebSocket later = connect(bobCookie, late);
            try {
                assertTrue(late.next("snapshot").path("state").path("chatTail").isEmpty(), "Private cards stay private in snapshots");
            } finally { later.abort(); }
            request.remove("toId");
            request.put("category", "feature").set("item", source.path("features").get(0));
            var feature = cardHttp(aliceCookie, "", request);
            assertEquals(200, feature.statusCode());
            String featureId = MAPPER.readTree(feature.body()).path("cardId").asText();
            assertEquals(409, cardHttp(bobCookie, "/" + featureId + "/grab",
                    MAPPER.createObjectNode().put("actorId", "target")).statusCode());
            assertEquals(source, MAPPER.readTree(store.loadSheet(campaign.getId(), "source")));
            request.put("category", "item").put("offerQuantity", 1).set("item", source.path("inventory").get(0));
            var item = cardHttp(aliceCookie, "", request);
            assertEquals(200, item.statusCode());
            String itemId = MAPPER.readTree(item.body()).path("cardId").asText();
            assertEquals(409, cardHttp(bobCookie, "/" + itemId + "/grab",
                    MAPPER.createObjectNode().put("actorId", "source")).statusCode(), "Receiving actor must be owned");
            assertEquals(200, cardHttp(bobCookie, "/" + itemId + "/grab",
                    MAPPER.createObjectNode().put("actorId", "target")).statusCode());
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "source")).path("inventory").size());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "target")).path("inventory").get(0).path("qty").asInt());
        } finally { alice.abort(); bobSocket.abort(); }
    }

    @Test
    void linksCannotBeGrabbedAndOfferBudgetsSurviveReloadAndForgedSaves() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("source").name("Mara").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("target").name("Rook").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "source", """
                {"inventory":[{"name":"Potion","type":"consumable","qty":5}],
                 "activeWeapons":[{"name":"Sword"}],"carriedWeapons":[],
                 "activeArmor":{"name":"Leather"},"carriedArmor":[]}
                """);
        store.saveSheet(campaign.getId(), "target", "{\"inventory\":[]}");
        server.publish(state("m1", 0), "m1/l1");
        String cookie = cookie();
        ObjectNode request = MAPPER.createObjectNode().put("actorId", "source").put("category", "item");
        request.set("item", MAPPER.readTree("{\"name\":\"Potion\",\"type\":\"consumable\",\"qty\":5}"));
        var link = cardHttp(cookie, "", request);
        assertEquals(200, link.statusCode());
        String linkId = MAPPER.readTree(link.body()).path("cardId").asText();
        ObjectNode grab = MAPPER.createObjectNode().put("actorId", "target");
        assertEquals(0, MAPPER.readTree(cardHttp(cookie, "/" + linkId, null).body()).path("available").asInt());
        assertEquals(409, cardHttp(cookie, "/" + linkId + "/grab", grab).statusCode());
        for (String invalid : List.of("0", "-1", "6", "1.5", "\"2\"")) {
            request.set("offerQuantity", MAPPER.readTree(invalid));
            assertEquals(400, cardHttp(cookie, "", request).statusCode());
        }
        request.put("offerQuantity", 2);
        var offer = cardHttp(cookie, "", request);
        assertEquals(200, offer.statusCode(), offer.body());
        String id = MAPPER.readTree(offer.body()).path("cardId").asText();
        assertEquals(200, cardHttp(cookie, "/" + id + "/grab", grab).statusCode());
        assertEquals(1, MAPPER.readTree(cardHttp(cookie, "/" + id, null).body()).path("available").asInt());
        assertEquals(200, cardHttp(cookie, "/" + id + "/grab", grab.put("all", true)).statusCode());
        assertEquals(409, cardHttp(cookie, "/" + id + "/grab", grab).statusCode());
        ObjectNode source = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "source"));
        assertEquals(3, source.path("inventory").get(0).path("qty").asInt(), "Only offered quantity moves");
        source.putObject("transferClaims").put(id, 0);
        var saved = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/source"))
                        .header("Cookie", cookie).PUT(HttpRequest.BodyPublishers.ofString(source.toString())).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, saved.statusCode(), saved.body());
        assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "source")).path("transferClaims").path(id).asInt());
        // A new server has neither card cache nor an in-memory claim count.
        server.stop();
        store = new CampaignStore(temp.resolve("campaigns"));
        server = new OnlineSessionServer(new OnlineSessionServer.Config(port, "Game", 4, 65536, 50, 100, 3, 60),
                campaign, store, new AssetRegistry(temp.resolve("cache"), 2048, store), new OnlineSessionServer.Host() {
                    @Override
                    public CompletableFuture<OnlineSessionServer.MoveResult> moveToken(String playerId, String tokenId, double x, double y) {
                        return CompletableFuture.completedFuture(OnlineSessionServer.MoveResult.accepted());
                    }
                    @Override
                    public void rosterChanged() {}
                    @Override
                    public void campaignChanged(Campaign c) {}
                    @Override
                    public void dmMessage(JsonNode message) {}
                });
        server.start();
        server.publish(state("m1", 0), "m1/l1");
        cookie = cookie();
        assertEquals(0, MAPPER.readTree(cardHttp(cookie, "/" + id, null).body()).path("available").asInt());
        assertEquals(409, cardHttp(cookie, "/" + id + "/grab", grab).statusCode());
        request.put("offerQuantity", 3);
        var bulk = cardHttp(cookie, "", request);
        assertEquals(200, bulk.statusCode(), bulk.body());
        String bulkId = MAPPER.readTree(bulk.body()).path("cardId").asText();
        store.saveSheet(campaign.getId(), "target", "{\"inventory\":[{\"name\":\"Potion\",\"type\":\"consumable\",\"qty\":4}]}");
        assertEquals(409, cardHttp(cookie, "/" + bulkId + "/grab", grab).statusCode(), "Grab all fails atomically if the cap would be exceeded");
        assertEquals(3, MAPPER.readTree(cardHttp(cookie, "/" + bulkId, null).body()).path("available").asInt());
        assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), "target")).path("inventory").get(0).path("qty").asInt());
        store.saveSheet(campaign.getId(), "target", "{\"inventory\":[{\"name\":\"Potion\",\"type\":\"consumable\",\"qty\":2}]}");
        var grabbed = cardHttp(cookie, "/" + bulkId + "/grab", grab);
        assertEquals(200, grabbed.statusCode(), grabbed.body());
        assertEquals(3, MAPPER.readTree(grabbed.body()).path("quantity").asInt());
        assertEquals(0, MAPPER.readTree(cardHttp(cookie, "/" + bulkId, null).body()).path("available").asInt());
        assertEquals(5, MAPPER.readTree(store.loadSheet(campaign.getId(), "target")).path("inventory").get(0).path("qty").asInt());
        request.put("category", "weapon").put("offerQuantity", 1).set("item", source.path("activeWeapons").get(0));
        assertEquals(400, cardHttp(cookie, "", request).statusCode(), "Active weapons cannot be offered");
        request.put("category", "armor").set("item", source.path("activeArmor"));
        assertEquals(400, cardHttp(cookie, "", request).statusCode(), "Active armor cannot be offered");
    }

    @Test
    void goldOffersTransferChosenQuantitiesFromPlayersAndTheDm() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("source").name("Mara").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("target").name("Rook").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "source", "{\"gold\":10,\"inventory\":[]}");
        store.saveSheet(campaign.getId(), "target", "{\"gold\":1,\"inventory\":[]}");
        server.publish(state("m1", 0), "m1/l1");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            JsonNode hello = inbox.next("hello");
            assertTrue(hello.path("goldTransfers").asBoolean());
            assertTrue(hello.path("grabQuantity").asBoolean());
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "source").put("category", "gold");
            request.putObject("item").put("name", "Gold");
            assertEquals(400, cardHttp(cookie, "", request).statusCode(), "Gold links are never posted without a quantity");
            request.put("offerQuantity", 11);
            assertEquals(400, cardHttp(cookie, "", request).statusCode(), "Cannot offer more gold than carried");
            request.put("offerQuantity", 6);
            var offer = cardHttp(cookie, "", request);
            assertEquals(200, offer.statusCode(), offer.body());
            String id = MAPPER.readTree(offer.body()).path("cardId").asText();
            ObjectNode grab = MAPPER.createObjectNode().put("actorId", "target").put("quantity", 7);
            assertEquals(409, cardHttp(cookie, "/" + id + "/grab", grab).statusCode(), "Cannot grab more than offered");
            var grabbed = cardHttp(cookie, "/" + id + "/grab", grab.put("quantity", 4));
            assertEquals(200, grabbed.statusCode(), grabbed.body());
            assertEquals(6, MAPPER.readTree(store.loadSheet(campaign.getId(), "source")).path("gold").asInt());
            assertEquals(5, MAPPER.readTree(store.loadSheet(campaign.getId(), "target")).path("gold").asInt());
            assertEquals(2, MAPPER.readTree(cardHttp(cookie, "/" + id, null).body()).path("available").asInt());

            assertNull(server.dmOfferGold(500, ""));
            JsonNode dmCard = null;
            while (dmCard == null) {
                JsonNode chat = inbox.next("chat");
                if (chat.path("sharedCard").path("fromDm").asBoolean()) dmCard = chat.path("sharedCard");
            }
            assertEquals("gold", dmCard.path("category").asText());
            assertEquals(500, dmCard.path("available").asInt());
            String dmId = dmCard.path("cardId").asText();
            ObjectNode dmGrab = MAPPER.createObjectNode().put("actorId", "target").put("quantity", 120);
            grabbed = cardHttp(cookie, "/" + dmId + "/grab", dmGrab);
            assertEquals(200, grabbed.statusCode(), grabbed.body());
            assertEquals(125, MAPPER.readTree(store.loadSheet(campaign.getId(), "target")).path("gold").asInt());
            assertEquals(380, MAPPER.readTree(cardHttp(cookie, "/" + dmId, null).body()).path("available").asInt());
            assertEquals(200, cardHttp(cookie, "/" + dmId + "/grab", MAPPER.createObjectNode().put("actorId", "source").put("all", true)).statusCode());
            assertEquals(386, MAPPER.readTree(store.loadSheet(campaign.getId(), "source")).path("gold").asInt());
            assertEquals(409, cardHttp(cookie, "/" + dmId + "/grab", dmGrab.put("quantity", 1)).statusCode(), "DM budget is exhausted");
            assertNotNull(server.dmOfferGold(0, ""));
        } finally {
            ws.abort();
        }
    }

    @Test
    void compendiumChatLinksResolveHostDataWithoutInventoryAndCannotTransfer() throws Exception {
        Path dir = temp.resolve("chat-compendium");
        java.nio.file.Files.createDirectories(dir);
        String image = MAPPER.readTree(Path.of("dmmap-daggerheart", "items.json").toFile())
                .path("entries").get(0).path("image").asText();
        java.nio.file.Files.writeString(dir.resolve("items.json"), """
                {"category":"items","label":"Items","entries":[{"id":"potion","name":"Host potion","image":"%s","rarity":"Rare","text":"Clear **HP**."}]}
                """.formatted(image));
        compendiumDir = dir;
        server.publish(state("m1", 0), "m1/l1");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            assertTrue(inbox.next("hello").path("compendiumChat").asBoolean());
            inbox.next("snapshot");
            inbox.next("roster");
            ObjectNode request = MAPPER.createObjectNode();
            ObjectNode reference = request.putObject("compendium").put("category", "items").put("entryId", "potion");
            request.putObject("item").put("name", "Forged client name");
            assertEquals(401, cardHttp("", "", request).statusCode());
            HttpResponse<String> posted = cardHttp(cookie, "", request);
            assertEquals(200, posted.statusCode(), posted.body());
            JsonNode card = MAPPER.readTree(posted.body());
            assertEquals("feature", card.path("category").asText());
            assertEquals("Host potion", card.path("item").path("name").asText());
            assertEquals(image, card.path("item").path("image").asText());
            assertEquals("Compendium - Items", card.path("actorName").asText());
            assertEquals(MAPPER.readTree("[\"gear\",\"Rare\"]"), card.path("badges"));
            assertFalse(card.path("item").has("badges"));
            assertEquals("Clear **HP**.", card.path("sections").get(0).path("text").asText());
            assertFalse(card.path("item").has("sections"));
            assertEquals("", card.path("actorId").asText());
            assertEquals(0, card.path("available").asInt());
            assertFalse(card.has("offerQuantity"));
            JsonNode message = inbox.next("chat");
            assertEquals(card, message.path("sharedCard"));
            assertTrue(message.path("text").asText().contains("Clear **HP**."));
            assertTrue(server.dmHistory(100).stream().anyMatch(entry -> ((ObjectNode) entry.deepCopy()).without("dmActions").equals(message)));
            request.put("offerQuantity", 1);
            assertEquals(400, cardHttp(cookie, "", request).statusCode());
            request.remove("offerQuantity");
            reference.put("entryId", "missing");
            assertEquals(400, cardHttp(cookie, "", request).statusCode());
            reference.put("category", "../items").put("entryId", "potion");
            assertEquals(400, cardHttp(cookie, "", request).statusCode());
        } finally { ws.abort(); }
    }

    @Test
    void compendiumRequiresLoginAndServesCategoryFiles() throws Exception {
        Path dir = temp.resolve("dh");
        java.nio.file.Files.createDirectories(dir);
        java.nio.file.Files.writeString(dir.resolve("armor.json"),
                "{\"format\":\"dmmap-daggerheart\",\"category\":\"armor\",\"label\":\"Armor\",\"entries\":[{\"id\":\"a\"}]}");
        compendiumDir = dir;
        String base = "http://localhost:" + port + "/api/compendium";
        assertEquals(401, http.send(HttpRequest.newBuilder(URI.create(base)).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        String cookie = cookie();
        HttpResponse<String> index = http.send(HttpRequest.newBuilder(URI.create(base)).header("Cookie", cookie).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, index.statusCode());
        assertTrue(index.body().contains("armor"));
        HttpResponse<String> armor = http.send(
                HttpRequest.newBuilder(URI.create(base + "/armor")).header("Cookie", cookie).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, armor.statusCode());
        assertEquals("a", MAPPER.readTree(armor.body()).path("entries").get(0).path("id").asText());
        assertEquals(404, http.send(HttpRequest.newBuilder(URI.create(base + "/..%2Fx")).header("Cookie", cookie).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(404, http.send(HttpRequest.newBuilder(URI.create(base + "/missing")).header("Cookie", cookie).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
    }
    @Test
    void testingCharactersAreDmMarkedAndUsableOnlyByTheirAssignedOwner() throws Exception {
        Campaign.Actor tester = Campaign.Actor.builder().id("tester").name("Testing hero")
                .testingCharacter(true).ownerId(playerId()).build();
        campaign.getActors().add(tester);
        campaign.getActors().add(Campaign.Actor.builder().id("normal").name("Normal").ownerId(playerId()).build());
        String cookie = cookie();
        String base = "http://localhost:" + port + "/api/sheet/";
        var read = http.send(HttpRequest.newBuilder(URI.create(base + "tester")).header("Cookie", cookie).build(),
                HttpResponse.BodyHandlers.ofString());
        assertTrue(MAPPER.readTree(read.body()).path("testingCharacter").asBoolean());
        ObjectNode sheet = MAPPER.createObjectNode().put("testingCharacter", true).put("className", "Warrior");
        sheet.putObject("testingBuild").put("className", "Warrior");
        for (int i = 0; i < 30; i++) sheet.withArray("loadout").addObject().put("name", "Card " + i);
        var save = http.send(HttpRequest.newBuilder(URI.create(base + "tester")).header("Cookie", cookie)
                .PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, save.statusCode(), save.body());
        assertEquals(30, MAPPER.readTree(store.loadSheet(campaign.getId(), "tester")).path("loadout").size());
        var forged = http.send(HttpRequest.newBuilder(URI.create(base + "normal")).header("Cookie", cookie)
                .PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(403, forged.statusCode());
        sheet.put("testingCharacter", false);
        assertEquals(403, http.send(HttpRequest.newBuilder(URI.create(base + "normal")).header("Cookie", cookie)
                .PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        sheet.remove("testingBuild");
        assertEquals(403, http.send(HttpRequest.newBuilder(URI.create(base + "normal")).header("Cookie", cookie)
                .PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        tester.setOwnerId("another-player");
        assertEquals(404, http.send(HttpRequest.newBuilder(URI.create(base + "tester")).header("Cookie", cookie).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(403, http.send(HttpRequest.newBuilder(URI.create(base + "tester")).header("Cookie", cookie)
                .PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertTrue(tester.isTestingCharacter());
    }

    @Test
    void sheetsAreStoredPerActorForTheirOwnerOnly() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("mine").name("Mara").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("other").name("Orc").ownerId("someone-else").build());
        String cookie = cookie();
        String base = "http://localhost:" + port + "/api/sheet/";
        JsonNode first = MAPPER.readTree(http.send(HttpRequest.newBuilder(URI.create(base + "mine")).header("Cookie", cookie).build(),
                HttpResponse.BodyHandlers.ofString()).body());
        assertTrue(first.path("sheet").isNull());
        HttpResponse<String> put = http.send(HttpRequest.newBuilder(URI.create(base + "mine")).header("Cookie", cookie)
                .PUT(HttpRequest.BodyPublishers.ofString("{\"name\":\"Mara\",\"level\":2}")).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, put.statusCode());
        JsonNode again = MAPPER.readTree(http.send(HttpRequest.newBuilder(URI.create(base + "mine")).header("Cookie", cookie).build(),
                HttpResponse.BodyHandlers.ofString()).body());
        assertEquals(2, again.path("sheet").path("level").asInt());
        assertEquals(403, http.send(HttpRequest.newBuilder(URI.create(base + "other")).header("Cookie", cookie)
                .PUT(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(400, http.send(HttpRequest.newBuilder(URI.create(base + "mine")).header("Cookie", cookie)
                .PUT(HttpRequest.BodyPublishers.ofString("[1]")).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(413, http.send(HttpRequest.newBuilder(URI.create(base + "mine")).header("Cookie", cookie)
                .PUT(HttpRequest.BodyPublishers.ofString("{\"x\":\"" + "a".repeat(OnlineSessionServer.MAX_SHEET_BYTES) + "\"}"))
                .build(), HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    private volatile OnlineSessionServer.MoveResult drawingResult = OnlineSessionServer.MoveResult.accepted();
    private final Map<String, Optional<String>> changedActorSheets = new java.util.concurrent.ConcurrentHashMap<>();

    @Test
    void savingPlayerResourcesNotifiesTheDmAfterPersistence() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("hero").name("Hero").ownerId(playerId()).build());
        String sheet = "{\"name\":\"Hero\",\"hp\":{\"slots\":6,\"on\":2},\"stress\":{\"slots\":6,\"on\":3}}";
        var response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/hero"))
                .header("Cookie", cookie()).PUT(HttpRequest.BodyPublishers.ofString(sheet)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        JsonNode notifiedSheet = MAPPER.readTree(changedActorSheets.get("hero").orElseThrow());
        assertEquals(2, notifiedSheet.path("hp").path("on").asInt());
        assertEquals(3, notifiedSheet.path("stress").path("on").asInt());
        assertEquals(new ActorTokenResources(2, 6, 3, 6, null, null), ActorTokenResources.load(campaign, store).get("hero"));
    }

    @BeforeEach
    void setUp() throws Exception {
        store = new CampaignStore(temp.resolve("campaigns"));
        campaign = store.create("Test");
        Campaign.Player alice = Campaign.Player.builder().name("Alice")
                .passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build();
        campaign.getPlayers().add(alice);
        store.save(campaign);
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        OnlineSessionServer.Config config = new OnlineSessionServer.Config(port, "Game", 4, 65536, 50, 100, 3, 60);
        server = new OnlineSessionServer(config, campaign, store, new AssetRegistry(temp.resolve("cache"), 2048, store),
                new OnlineSessionServer.Host() {
                    @Override
                    public Path compendiumDirectory() {
                        return compendiumDir;
                    }

                    @Override
                    public boolean supportsDrawing() {
                        return drawingSupported;
                    }

                    @Override
                    public boolean supportsTokenRotation() { return rotationSupported; }

                    @Override
                    public boolean supportsPortalControls() { return portalSupported; }

                    @Override
                    public boolean supportsMapPings() { return mapPingsSupported; }

                    @Override
                    public CompletableFuture<OnlineSessionServer.MoveResult> mapPing(String playerId, String mapId,
                                                                                     String levelId, double x, double y) {
                        assertEquals(OnlineSessionServerTest.this.playerId(), playerId);
                        assertEquals("m1", mapId);
                        assertEquals("l1", levelId);
                        mapPings.add(playerId);
                        ObjectNode next = state(mapId, 5);
                        next.putArray("pings").addObject().put("x", x).put("y", y)
                                .put("startMs", System.currentTimeMillis()).put("durationMs", 2000);
                        server.publish(next, "m1/l1");
                        return CompletableFuture.completedFuture(OnlineSessionServer.MoveResult.accepted());
                    }

                    @Override
                    public CompletableFuture<OnlineSessionServer.MoveResult> togglePortal(String playerId, String id,
                                                                                          String mapId, String levelId) {
                        assertEquals(OnlineSessionServerTest.this.playerId(), playerId);
                        assertEquals("door", id);
                        assertEquals("m1", mapId);
                        assertEquals("l1", levelId);
                        portals.add(id);
                        return CompletableFuture.completedFuture(portalResult);
                    }

                    @Override
                    public CompletableFuture<OnlineSessionServer.MoveResult> rotateToken(String playerId, String tokenId,
                                                                                          String mapId, String levelId, double rotationDeg) {
                        assertEquals(OnlineSessionServerTest.this.playerId(), playerId);
                        assertEquals("t1", tokenId);
                        assertEquals("m1", mapId);
                        assertEquals("l1", levelId);
                        rotations.add(rotationDeg);
                        return CompletableFuture.completedFuture(OnlineSessionServer.MoveResult.accepted());
                    }

                    @Override
                    public CompletableFuture<OnlineSessionServer.MoveResult> editDrawing(String playerId, JsonNode command) {
                        if (!drawingSupported) return OnlineSessionServer.Host.super.editDrawing(playerId, command);
                        drawings.add(playerId + ":" + command.path("id").asText());
                        return CompletableFuture.completedFuture(drawingResult);
                    }

                    @Override
                    public CompletableFuture<OnlineSessionServer.MoveResult> moveToken(String playerId, String tokenId,
                                                                                         double x, double y) {
                        moves.add(playerId + ":" + tokenId);
                        CompletableFuture<OnlineSessionServer.MoveResult> pending = pendingMove;
                        return pending != null ? pending : CompletableFuture.completedFuture(OnlineSessionServer.MoveResult.accepted());
                    }

                    @Override
                    public void rosterChanged() {
                    }

                    @Override
                    public void campaignChanged(Campaign c) {
                    }

                    @Override
                    public void actorSheetChanged(String actorId) {
                        try {
                            changedActorSheets.put(actorId, Optional.ofNullable(store.loadSheet(campaign.getId(), actorId)));
                        } catch (java.io.IOException ex) {
                            throw new AssertionError(ex);
                        }
                    }

                    @Override
                    public void dmMessage(JsonNode message) {
                        dmMessages.add(message.deepCopy());
                    }
                });
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop();
    }

    private String playerId() {
        return campaign.getPlayers().get(0).getId();
    }

    private HttpResponse<String> login(String password) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/login"))
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"playerId\":\"" + playerId() + "\",\"password\":\"" + password + "\"}")).build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String cookie() throws Exception {
        HttpResponse<String> response = login("secret");
        assertEquals(200, response.statusCode());
        String header = response.headers().firstValue("Set-Cookie").orElseThrow();
        assertTrue(header.contains("HttpOnly"));
        return header.substring(0, header.indexOf(';'));
    }

    private JsonNode availablePlayers() throws Exception {
        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/session")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
        return MAPPER.readTree(response.body()).path("players");
    }

    private void awaitConnections(int count) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (server.roster().stream().mapToInt(OnlineSessionServer.RosterEntry::connections).sum() != count
                && System.nanoTime() < end) {
            Thread.sleep(10);
        }
        assertEquals(count, server.roster().stream().mapToInt(OnlineSessionServer.RosterEntry::connections).sum());
    }

    @Test
    void loginAcceptsHashedBlankPasswordsButNotMissingCredentials() throws Exception {
        Campaign.Player player = campaign.getPlayers().get(0);
        player.setPasswordHash(null);
        assertEquals(401, login("").statusCode());
        player.setPasswordHash(PasswordHasher.hash("", 64, 1, 1));
        assertEquals(401, login("a").statusCode());
        assertEquals(200, login("").statusCode());
    }

    @Test
    void loginAcceptsShortPasswordsAndRejectsBlankPassword() throws Exception {
        campaign.getPlayers().get(0).setPasswordHash(PasswordHasher.hash("a", 64, 1, 1));
        assertEquals(401, login("").statusCode());
        assertEquals(200, login("a").statusCode());
    }

    @Test
    void loginReservesAccountAndRejectsAnotherBrowser() throws Exception {
        assertEquals(playerId(), availablePlayers().get(0).path("id").asText());
        String cookie = cookie();
        assertTrue(availablePlayers().isEmpty());
        HttpResponse<String> conflict = login("secret");
        assertEquals(409, conflict.statusCode());
        assertTrue(MAPPER.readTree(conflict.body()).path("error").asText().contains("already connected"));
        HttpResponse<String> sameBrowser = http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/login"))
                        .header("Cookie", cookie)
                        .POST(HttpRequest.BodyPublishers.ofString(
                                "{\"playerId\":\"" + playerId() + "\",\"password\":\"secret\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, sameBrowser.statusCode());
        assertTrue(sameBrowser.headers().firstValue("Set-Cookie").orElseThrow().startsWith(cookie + ";"));
    }

    @Test
    void simultaneousLoginsHaveExactlyOneWinner() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/login"))
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"playerId\":\"" + playerId() + "\",\"password\":\"secret\"}")).build();
        var first = http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        var second = http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(List.of(200, 409),
                java.util.stream.Stream.of(first.join().statusCode(), second.join().statusCode()).sorted().toList());
        assertTrue(availablePlayers().isEmpty());
    }

    @Test
    void sharedCookieTabsHoldAccountUntilLastDisconnect() throws Exception {
        String cookie = cookie();
        Inbox first = new Inbox();
        WebSocket ws = connect(cookie, first);
        first.next("hello");
        Inbox second = new Inbox();
        WebSocket sheet = connect(cookie, second);
        second.next("hello");
        awaitConnections(2);
        assertEquals(409, login("secret").statusCode());
        ws.sendClose(WebSocket.NORMAL_CLOSURE, "Closing map").join();
        awaitConnections(1);
        assertTrue(availablePlayers().isEmpty());
        sheet.sendClose(WebSocket.NORMAL_CLOSURE, "Closing sheet").join();
        awaitConnections(0);
        assertEquals(1, availablePlayers().size());

        Inbox reconnected = new Inbox();
        WebSocket again = connect(cookie, reconnected);
        reconnected.next("hello");
        assertTrue(availablePlayers().isEmpty());
        again.sendClose(WebSocket.NORMAL_CLOSURE, "Done").join();
        awaitConnections(0);
        cookie();
        assertThrows(Exception.class, () -> connect(cookie, new Inbox()));
    }

    @Test
    void logoutClosesAllTabsAndReleasesAccount() throws Exception {
        String cookie = cookie();
        Inbox inbox = new Inbox();
        connect(cookie, inbox);
        inbox.next("hello");
        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/logout"))
                        .header("Cookie", cookie).POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        assertEquals("Logged out", inbox.next("kicked").path("reason").asText());
        awaitConnections(0);
        assertEquals(1, availablePlayers().size());
        assertThrows(Exception.class, () -> connect(cookie, new Inbox()));
        assertEquals(200, login("secret").statusCode());
    }

    @Test
    void kickReleasesAccountAndInvalidatesItsCookie() throws Exception {
        String cookie = cookie();
        Inbox inbox = new Inbox();
        connect(cookie, inbox);
        inbox.next("hello");
        server.kick(playerId(), "Removed by DM");
        assertEquals("Removed by DM", inbox.next("kicked").path("reason").asText());
        awaitConnections(0);
        assertEquals(1, availablePlayers().size());
        assertThrows(Exception.class, () -> connect(cookie, new Inbox()));
        assertEquals(200, login("secret").statusCode());
    }

    @Test
    void secretDmRollsAreMaskedForPlayersButKeptForTheDm() throws Exception {
        String cookie = cookie();
        Inbox inbox = new Inbox();
        connect(cookie, inbox);
        inbox.next("hello");
        assertEquals(null, server.dmRoll("2d6+3", null, true));
        JsonNode seen = inbox.next("roll");
        assertTrue(seen.path("secret").asBoolean());
        assertFalse(seen.has("secretReal"));
        assertEquals("2d6", seen.path("expression").asText());
        assertEquals(0, seen.path("total").asInt());
        assertEquals(2, seen.path("rolls").size());
        seen.path("rolls").forEach(r -> assertEquals(0, r.asInt()));

        JsonNode own = server.dmHistory(10).get(server.dmHistory(10).size() - 1);
        assertEquals("2d6+3", own.path("secretReal").path("expression").asText());
        assertTrue(own.path("secretReal").path("total").asInt() >= 5);

        assertEquals(null, server.dmRoll("1d20", null, false));
        JsonNode open = inbox.next("roll");
        assertFalse(open.path("secret").asBoolean());
        assertTrue(open.path("total").asInt() >= 1);
    }

    @Test
    void maskExpressionKeepsOnlyDiceTerms() {
        assertEquals("2d6+1d8kh1", OnlineSessionServer.maskExpression("2d6+4+1d8kh1"));
        assertEquals("?", OnlineSessionServer.maskExpression("5"));
    }

    @Test
    void abandonedLoginReservationExpires() throws Exception {
        assertEquals(30_000, server.loginReservationMillis);
        server.loginReservationMillis = 500;
        String cookie = cookie();
        assertTrue(availablePlayers().isEmpty());
        Thread.sleep(server.loginReservationMillis + 200);
        assertEquals(1, availablePlayers().size());
        assertEquals(200, login("secret").statusCode());
        assertThrows(Exception.class, () -> connect(cookie, new Inbox()));
    }

    private static final class Inbox implements WebSocket.Listener {
        final BlockingQueue<JsonNode> messages = new LinkedBlockingQueue<>();
        private final StringBuilder buffer = new StringBuilder();

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            buffer.append(data);
            if (last) {
                try {
                    messages.add(MAPPER.readTree(buffer.toString()));
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                buffer.setLength(0);
            }
            webSocket.request(1);
            return null;
        }

        JsonNode next(String type) throws Exception {
            long end = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < end) {
                JsonNode node = messages.poll(200, TimeUnit.MILLISECONDS);
                if (node != null && type.equals(node.path("type").asText())) {
                    return node;
                }
            }
            throw new AssertionError("No " + type + " message");
        }

        JsonNode nextBenefit() throws Exception {
            long end = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < end) {
                JsonNode node = messages.poll(200, TimeUnit.MILLISECONDS);
                if (node != null && "chat".equals(node.path("type").asText()) && node.has("actionBenefits")) return node;
            }
            throw new AssertionError("No claimable action message");
        }
    }

    private WebSocket connect(String cookie, Inbox inbox) {
        return http.newWebSocketBuilder().header("Cookie", cookie)
                .buildAsync(URI.create("ws://localhost:" + port + "/ws"), inbox).orTimeout(5, TimeUnit.SECONDS).join();
    }

    @Test
    void countdownsReplicateAndRejectAllPlayerEdits() throws Exception {
        var countdown = new Campaign.Countdown("clock", "Reinforcements", 6, 4);
        campaign.getCountdowns().add(countdown);
        store.save(campaign);
        ObjectNode first = state("m1", 0);
        first.set("countdowns", MAPPER.valueToTree(campaign.getCountdowns()));
        server.publish(first, "m1/l1");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            assertEquals(4, inbox.next("snapshot").path("state").path("countdowns").get(0).path("value").asInt());
            for (String action : List.of("create", "delete", "step")) {
                ws.sendText("{\"type\":\"command\",\"cmdId\":\"forged\",\"kind\":\"countdown\",\"action\":\""
                        + action + "\",\"id\":\"clock\",\"value\":0,\"name\":\"Forged\",\"initialValue\":1}", true).join();
                assertEquals("unknown command", inbox.next("reject").path("reason").asText());
                assertEquals(List.of(countdown), store.load(campaign.getId()).getCountdowns());
            }
            ObjectNode stepped = first.deepCopy();
            ((ObjectNode) stepped.path("countdowns").get(0)).put("value", 3);
            server.publish(stepped, "m1/l1");
            JsonNode op = inbox.next("delta").path("ops").get(0);
            assertEquals("countdowns", op.path("path").asText());
            assertEquals(3, op.path("value").get(0).path("value").asInt());
            ObjectNode deleted = stepped.deepCopy();
            deleted.putArray("countdowns");
            server.publish(deleted, "m1/l1");
            assertTrue(inbox.next("delta").path("ops").get(0).path("value").isEmpty());
            ws.sendText("{\"type\":\"resync\",\"lastSeq\":0}", true).join();
            assertTrue(inbox.next("snapshot").path("state").path("countdowns").isEmpty());
        } finally {
            ws.abort();
        }
    }

    private ObjectNode state(String mapId, double tokenX) {
        ObjectNode state = MAPPER.createObjectNode();
        state.put("mapId", mapId).put("levelId", "l1");
        state.putArray("walls");
        state.putArray("tokens").addObject().put("id", "t1").put("x", tokenX).put("y", 0);
        return state;
    }

    @Test
    void drawingsUseAuthenticatedIdentityAndReturnHostResultsWhileRespectingPause() throws Exception {
        drawingSupported = true;
        server.publish(state("m1", 0), "m1/l1");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        assertTrue(inbox.next("hello").path("drawingTools").asBoolean());
        inbox.next("snapshot");
        String command = "{\"type\":\"command\",\"cmdId\":\"draw\",\"kind\":\"drawing\",\"id\":\"effect\","
                + "\"action\":\"create\",\"playerId\":\"spoofed\",\"mapId\":\"m1\",\"levelId\":\"l1\"}";
        ws.sendText(command, true).join();
        JsonNode ack = inbox.next("ack");
        assertEquals("draw", ack.path("cmdId").asText());
        assertEquals(server.seq(), ack.path("seq").asLong());
        assertEquals(List.of(playerId() + ":effect"), drawings);
        drawingResult = OnlineSessionServer.MoveResult.rejected("Only the owner or DM may edit this drawing");
        ws.sendText(command, true).join();
        assertEquals(drawingResult.reason(), inbox.next("reject").path("reason").asText());
        server.setPaused(true);
        ws.sendText(command, true).join();
        assertEquals("paused", inbox.next("reject").path("reason").asText());
        assertEquals(2, drawings.size());
        ws.abort();
    }

    @Test
    void loginIsLockedAfterRepeatedFailures() throws Exception {
        assertEquals(401, login("nope").statusCode());
        assertEquals(401, login("nope").statusCode());
        assertEquals(401, login("nope").statusCode());
        HttpResponse<String> locked = login("secret");
        assertEquals(429, locked.statusCode());
        assertTrue(MAPPER.readTree(locked.body()).path("retryAfterSeconds").asInt() > 0);
    }

    @Test
    void tunnelledLoginFailuresAreLimitedPerCloudflareClient() throws Exception {
        for (int i = 0; i < 3; i++) {
            assertEquals(401, tunnelLogin("unknown-player", "nope", "203.0.113.7").statusCode());
        }
        assertEquals(429, tunnelLogin(playerId(), "secret", "203.0.113.7").statusCode());
        assertEquals(200, tunnelLogin(playerId(), "secret", "198.51.100.4").statusCode());
    }

    @Test
    void cloudflareClientAddressIsTrustedOnlyFromLoopback() {
        assertEquals("cf:2001:db8::1", OnlineSessionServer.loginClientAddress("127.0.0.1", " 2001:DB8::1 "));
        assertEquals("cf:203.0.113.7", OnlineSessionServer.loginClientAddress("0:0:0:0:0:0:0:1", "203.0.113.7"));
        assertEquals("192.168.1.20", OnlineSessionServer.loginClientAddress("192.168.1.20", "203.0.113.7"));
        assertEquals("127.0.0.1", OnlineSessionServer.loginClientAddress("127.0.0.1", null));
        assertEquals("127.0.0.1", OnlineSessionServer.loginClientAddress("127.0.0.1", "not an ip"));
    }

    private HttpResponse<String> tunnelLogin(String player, String password, String clientIp) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/login"))
                .header("CF-Connecting-IP", clientIp)
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"playerId\":\"" + player + "\",\"password\":\"" + password + "\"}")).build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void unauthenticatedSocketIsRefused() {
        assertThrows(Exception.class, () -> connect("dmmt_online=bogus", new Inbox()));
    }

    @Test
    void snapshotDeltaAndResyncKeepOrder() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        assertEquals(playerId(), inbox.next("hello").path("playerId").asText());
        JsonNode snapshot = inbox.next("snapshot");
        long seq = snapshot.path("seq").asLong();

        server.publish(state("m1", 10), "m1/l1");
        server.publish(state("m1", 20), "m1/l1");
        JsonNode d1 = inbox.next("delta");
        JsonNode d2 = inbox.next("delta");
        assertEquals(seq + 1, d1.path("seq").asLong());
        assertEquals(seq + 2, d2.path("seq").asLong());
        assertEquals(20, d2.path("ops").get(0).path("upsert").get(0).path("x").asInt());

        ws.sendText("{\"type\":\"resync\",\"lastSeq\":" + seq + "}", true).join();
        assertEquals(seq + 1, inbox.next("delta").path("seq").asLong());
        assertEquals(seq + 2, inbox.next("delta").path("seq").asLong());

        ws.sendText("{\"type\":\"resync\",\"lastSeq\":0}", true).join();
        assertNotNull(inbox.next("snapshot"));
        server.publish(state("m2", 0), "m2/l1");
        assertEquals("m2", inbox.next("snapshot").path("state").path("mapId").asText());
        ws.abort();
    }

    @Test
    void pauseRejectsMovesAndResumeAllowsThem() throws Exception {
        server.publish(state("m1", 5), "m1/l1");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        inbox.next("snapshot");
        server.setPaused(true);
        assertTrue(inbox.next("pause").path("paused").asBoolean());
        ws.sendText("{\"type\":\"command\",\"cmdId\":\"c1\",\"kind\":\"moveToken\",\"tokenId\":\"t1\",\"x\":1,\"y\":1}", true)
                .join();
        JsonNode rejected = inbox.next("reject");
        assertEquals("paused", rejected.path("reason").asText());
        assertEquals(5, rejected.path("token").path("x").asInt());
        assertTrue(moves.isEmpty());

        server.setPaused(false);
        inbox.next("pause");
        ws.sendText("{\"type\":\"command\",\"cmdId\":\"c2\",\"kind\":\"moveToken\",\"tokenId\":\"t1\",\"x\":1,\"y\":1}", true)
                .join();
        assertEquals("c2", inbox.next("ack").path("cmdId").asText());
        assertEquals(1, moves.size());
        ws.abort();
    }

    @Test
    void acceptedMovesAreRelayedToOtherConnectionsOnlyForPublishedTokens() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        String cookie = cookie();
        Inbox mover = new Inbox();
        Inbox watcher = new Inbox();
        WebSocket moverWs = connect(cookie, mover);
        WebSocket watcherWs = connect(cookie, watcher);
        try {
            mover.next("snapshot");
            watcher.next("snapshot");
            long seq = server.seq();
            moverWs.sendText("{\"type\":\"command\",\"cmdId\":\"c1\",\"kind\":\"moveToken\",\"tokenId\":\"t1\",\"x\":1.5,\"y\":2}", true).join();
            assertEquals("c1", mover.next("ack").path("cmdId").asText());
            JsonNode relayed = watcher.next("tokenMoved");
            assertEquals("m1/l1", relayed.path("mapKey").asText());
            assertEquals("t1", relayed.path("id").asText());
            assertEquals(1.5, relayed.path("x").asDouble());
            assertEquals(2, relayed.path("y").asDouble());
            assertEquals(seq, server.seq());
            Thread.sleep(150);
            assertTrue(mover.messages.stream().noneMatch(m -> "tokenMoved".equals(m.path("type").asText())));

            moverWs.sendText("{\"type\":\"command\",\"cmdId\":\"c2\",\"kind\":\"moveToken\",\"tokenId\":\"hidden\",\"x\":3,\"y\":3}", true).join();
            assertEquals("c2", mover.next("ack").path("cmdId").asText());
            Thread.sleep(150);
            assertTrue(watcher.messages.stream().noneMatch(m -> "tokenMoved".equals(m.path("type").asText())));
            server.setPaused(true);
            moverWs.sendText("{\"type\":\"command\",\"cmdId\":\"c3\",\"kind\":\"moveToken\",\"tokenId\":\"t1\",\"x\":4,\"y\":4}", true).join();
            assertEquals("c3", mover.next("reject").path("cmdId").asText());
            Thread.sleep(150);
            assertTrue(watcher.messages.stream().noneMatch(m -> "tokenMoved".equals(m.path("type").asText())));
        } finally {
            moverWs.abort();
            watcherWs.abort();
        }
    }

    @Test
    void acceptedMoveFromPreviousMapIsNotRelayedAfterMapSwitch() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        pendingMove = new CompletableFuture<>();
        String cookie = cookie();
        Inbox mover = new Inbox();
        Inbox watcher = new Inbox();
        WebSocket moverWs = connect(cookie, mover);
        WebSocket watcherWs = connect(cookie, watcher);
        try {
            mover.next("snapshot");
            watcher.next("snapshot");
            moverWs.sendText("{\"type\":\"command\",\"cmdId\":\"c1\",\"kind\":\"moveToken\",\"tokenId\":\"t1\",\"x\":1,\"y\":2}", true).join();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (moves.isEmpty() && System.nanoTime() < deadline) Thread.sleep(10);
            assertFalse(moves.isEmpty());
            server.publish(state("m2", 0), "m2/l1");
            watcher.next("snapshot");
            pendingMove.complete(OnlineSessionServer.MoveResult.accepted());
            mover.next("ack");
            Thread.sleep(150);
            assertTrue(watcher.messages.stream().noneMatch(m -> "tokenMoved".equals(m.path("type").asText())));
        } finally {
            moverWs.abort();
            watcherWs.abort();
        }
    }

    @Test
    void moveMapKeyRejectsStaleAndInvalidKeysWithoutBreakingLegacyClients() throws Exception {
        server.publish(state("m2", 0), "m2/l1");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            inbox.next("snapshot");
            ws.sendText("{\"type\":\"command\",\"cmdId\":\"stale\",\"kind\":\"moveToken\",\"tokenId\":\"t1\","
                    + "\"x\":1,\"y\":2,\"mapKey\":\"m1/l1\"}", true).join();
            assertEquals("Map changed", inbox.next("reject").path("reason").asText());
            assertTrue(moves.isEmpty());
            ws.sendText("{\"type\":\"command\",\"cmdId\":\"invalid\",\"kind\":\"moveToken\",\"tokenId\":\"t1\","
                    + "\"x\":1,\"y\":2,\"mapKey\":42}", true).join();
            assertEquals("Map changed", inbox.next("reject").path("reason").asText());
            assertTrue(moves.isEmpty());
            ws.sendText("{\"type\":\"command\",\"cmdId\":\"current\",\"kind\":\"moveToken\",\"tokenId\":\"t1\","
                    + "\"x\":1,\"y\":2,\"mapKey\":\"m2/l1\"}", true).join();
            assertEquals("current", inbox.next("ack").path("cmdId").asText());
            ws.sendText("{\"type\":\"command\",\"cmdId\":\"legacy\",\"kind\":\"moveToken\",\"tokenId\":\"t1\","
                    + "\"x\":1,\"y\":2}", true).join();
            assertEquals("legacy", inbox.next("ack").path("cmdId").asText());
            assertEquals(2, moves.size());
        } finally {
            ws.abort();
        }
    }

    @Test
    void rotationCapabilityAndCommandsAreAdditiveAndValidated() throws Exception {
        rotationSupported = true;
        server.publish(state("m1", 5), "m1/l1");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            JsonNode hello = inbox.next("hello");
            assertEquals(OnlineProtocol.VERSION, hello.path("protocol").asInt());
            assertTrue(hello.path("tokenRotation").asBoolean());
            ObjectNode command = MAPPER.createObjectNode().put("type", "command").put("cmdId", "rotate")
                    .put("kind", "rotateToken").put("tokenId", "t1").put("mapId", "m1").put("levelId", "l1").put("rotationDeg", 90);
            for (String invalidField : List.of("tokenId", "mapId", "levelId", "rotationDeg")) {
                ObjectNode invalid = command.deepCopy();
                invalid.remove(invalidField);
                ws.sendText(invalid.toString(), true).join();
                assertEquals("rotate", inbox.next("reject").path("cmdId").asText());
            }
            ws.sendText(command.deepCopy().put("rotationDeg", "NaN").toString(), true).join();
            inbox.next("reject");
            assertTrue(rotations.isEmpty());
            server.setPaused(true);
            ws.sendText(command.toString(), true).join();
            assertEquals("paused", inbox.next("reject").path("reason").asText());
            assertTrue(rotations.isEmpty());
            server.setPaused(false);
            ws.sendText(command.toString(), true).join();
            assertEquals("rotate", inbox.next("ack").path("cmdId").asText());
            assertEquals(List.of(90.0), rotations);
        } finally { ws.abort(); }
    }

    @Test
    void mapPingCapabilityValidatesCommandsAndBroadcastsToEveryConnection() throws Exception {
        mapPingsSupported = true;
        server.publish(state("m1", 5), "m1/l1");
        String cookie = cookie();
        Inbox first = new Inbox(), second = new Inbox();
        WebSocket sender = connect(cookie, first), watcher = connect(cookie, second);
        try {
            assertTrue(first.next("hello").path("mapPings").asBoolean());
            assertEquals(OnlineProtocol.VERSION, second.next("hello").path("protocol").asInt());
            first.next("snapshot"); second.next("snapshot");
            ObjectNode command = MAPPER.createObjectNode().put("type", "command").put("cmdId", "ping")
                    .put("kind", "mapPing").put("mapId", "m1").put("levelId", "l1").put("x", 123).put("y", 456);
            for (String field : List.of("mapId", "levelId", "x", "y")) {
                ObjectNode invalid = command.deepCopy();
                invalid.remove(field);
                sender.sendText(invalid.toString(), true).join();
                assertEquals("ping", first.next("reject").path("cmdId").asText());
            }
            sender.sendText(command.deepCopy().put("x", "NaN").toString(), true).join();
            first.next("reject");
            server.setPaused(true);
            sender.sendText(command.toString(), true).join();
            assertEquals("paused", first.next("reject").path("reason").asText());
            assertTrue(mapPings.isEmpty());
            server.setPaused(false);
            sender.sendText(command.toString(), true).join();
            for (Inbox inbox : List.of(first, second)) {
                JsonNode op = inbox.next("delta").path("ops").get(0);
                assertEquals("set", op.path("op").asText());
                assertEquals("pings", op.path("path").asText());
                assertEquals(123, op.path("value").get(0).path("x").asDouble());
                assertEquals(456, op.path("value").get(0).path("y").asDouble());
            }
            assertEquals("ping", first.next("ack").path("cmdId").asText());
            assertEquals(List.of(playerId()), mapPings);
        } finally { sender.abort(); watcher.abort(); }
    }

    @Test
    void hostsWithoutMapPingsRejectOnlyTheAdditiveCommand() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            assertFalse(inbox.next("hello").path("mapPings").asBoolean());
            ws.sendText("{\"type\":\"command\",\"cmdId\":\"p\",\"kind\":\"mapPing\",\"mapId\":\"m1\","
                    + "\"levelId\":\"l1\",\"x\":1,\"y\":2}", true).join();
            assertEquals("p", inbox.next("reject").path("cmdId").asText());
            assertTrue(mapPings.isEmpty());
        } finally { ws.abort(); }
    }

    @Test
    void portalCapabilityCommandsAndPauseAreValidated() throws Exception {
        portalSupported = true;
        server.publish(state("m1", 5), "m1/l1");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            JsonNode hello = inbox.next("hello");
            assertEquals(OnlineProtocol.VERSION, hello.path("protocol").asInt());
            assertTrue(hello.path("portalControls").asBoolean());
            ObjectNode command = MAPPER.createObjectNode().put("type", "command").put("cmdId", "portal")
                    .put("kind", "togglePortal").put("id", "door").put("mapId", "m1").put("levelId", "l1");
            for (String field : List.of("id", "mapId", "levelId")) {
                for (var invalid : List.of(command.deepCopy().putNull(field), command.deepCopy().put(field, ""),
                        command.deepCopy().put(field, 42))) {
                    ws.sendText(invalid.toString(), true).join();
                    assertEquals("portal", inbox.next("reject").path("cmdId").asText());
                }
            }
            assertTrue(portals.isEmpty());
            server.setPaused(true);
            ws.sendText(command.toString(), true).join();
            assertEquals("paused", inbox.next("reject").path("reason").asText());
            assertTrue(portals.isEmpty());
            server.setPaused(false);
            portalResult = OnlineSessionServer.MoveResult.rejected("locked");
            ws.sendText(command.toString(), true).join();
            assertEquals("locked", inbox.next("reject").path("reason").asText());
            portalResult = OnlineSessionServer.MoveResult.accepted();
            ws.sendText(command.toString(), true).join();
            assertEquals("portal", inbox.next("ack").path("cmdId").asText());
            assertEquals(List.of("door", "door"), portals);
        } finally { ws.abort(); }
    }

    @Test
    void hostsWithoutPortalControlsRejectNewCommands() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            assertFalse(inbox.next("hello").path("portalControls").asBoolean());
            ws.sendText("{\"type\":\"command\",\"cmdId\":\"p\",\"kind\":\"togglePortal\",\"id\":\"door\","
                    + "\"mapId\":\"m1\",\"levelId\":\"l1\"}", true).join();
            assertEquals("p", inbox.next("reject").path("cmdId").asText());
            assertTrue(portals.isEmpty());
        } finally { ws.abort(); }
    }

    @Test
    void hostsWithoutRotationKeepLegacyMovementAndRejectUnsupportedRotation() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            assertFalse(inbox.next("hello").path("tokenRotation").asBoolean());
            ws.sendText("{\"type\":\"command\",\"cmdId\":\"r\",\"kind\":\"rotateToken\",\"tokenId\":\"t1\","
                    + "\"mapId\":\"m1\",\"levelId\":\"l1\",\"rotationDeg\":90}", true).join();
            assertEquals("r", inbox.next("reject").path("cmdId").asText());
            assertTrue(rotations.isEmpty());
            ws.sendText("{\"type\":\"command\",\"cmdId\":\"m\",\"kind\":\"moveToken\",\"tokenId\":\"t1\",\"x\":1,\"y\":1}", true).join();
            assertEquals("m", inbox.next("ack").path("cmdId").asText());
            assertEquals(1, moves.size());
        } finally { ws.abort(); }
    }

    @Test
    void exploredFogSurvivesReconnectAndMapSwitches() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        String cookie = cookie();
        Inbox first = new Inbox();
        WebSocket ws = connect(cookie, first);
        first.next("snapshot");
        BitSet cells = new BitSet();
        cells.set(3);
        cells.set(9);
        ws.sendText("{\"type\":\"fogExplored\",\"mapId\":\"m1\",\"levelId\":\"l1\",\"cells\":\""
                + OnlineSessionServer.encodeBits(cells) + "\"}", true).join();
        long end = System.currentTimeMillis() + 3000;
        while (store.loadFog(campaign.getId(), playerId(), "m1", "l1").isEmpty() && System.currentTimeMillis() < end) {
            Thread.sleep(50);
        }
        assertEquals(cells, store.loadFog(campaign.getId(), playerId(), "m1", "l1"));
        ws.abort();

        server.publish(state("m2", 0), "m2/l1");
        server.publish(state("m1", 0), "m1/l1");
        Inbox second = new Inbox();
        WebSocket again = connect(cookie, second);
        JsonNode snapshot = second.next("snapshot");
        BitSet restored = OnlineSessionServer.decodeBits(snapshot.path("state").path("fogMemory").path("cells").asText());
        assertEquals(cells, restored);
        assertFalse(store.loadFog(campaign.getId(), playerId(), "m2", "l1").intersects(cells));
        again.abort();
    }

    @Test
    void keptDiceCapabilityAllowsDamageAndPreservesStrictDualityShape() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        assertTrue(inbox.next("hello").path("keptDice").asBoolean());
        inbox.next("snapshot");
        try {
            ws.sendText("""
                    {"type":"roll","expression":"4d6kh3+6","label":"Powerful damage","contributions":[
                      {"label":"Powerful weapon","expression":"4d6kh3"},
                      {"label":"Weapon modifier","expression":"6"}]}
                    """, true).join();
            JsonNode result = inbox.next("roll");
            assertEquals(4, result.path("rolls").size());
            List<Integer> values = new ArrayList<>();
            result.path("rolls").forEach(value -> values.add(value.asInt()));
            int keptSum = values.stream().mapToInt(Integer::intValue).sum()
                    - values.stream().mapToInt(Integer::intValue).min().orElseThrow();
            assertEquals(keptSum + 6, result.path("total").asInt());
            assertEquals(result.path("rolls"), result.path("breakdown").get(0).path("rolls"));
            assertEquals(keptSum, result.path("breakdown").get(0).path("total").asInt());
            assertEquals(6, result.path("breakdown").get(1).path("total").asInt());
            assertEquals(result, store.historyTail(campaign.getId(), 1).getFirst());
            for (String expression : List.of("3d12kh2", "2d12+2d6kh1", "2d12kh2")) {
                ws.sendText(MAPPER.createObjectNode().put("type", "roll").put("expression", expression)
                        .put("kind", "duality").put("difficulty", 12).toString(), true).join();
                JsonNode notDuality = inbox.next("roll");
                assertFalse(notDuality.has("kind"));
                assertFalse(notDuality.has("difficulty"));
            }
            ws.sendText("{\"type\":\"roll\",\"expression\":\"4d6kh5\"}", true).join();
            assertTrue(inbox.next("error").path("message").asText().contains("Invalid dice"));
        } finally {
            ws.abort();
        }
    }

    @Test
    void chatAndRollsAreBroadcastAndPersisted() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        inbox.next("snapshot");
        ws.sendText("{\"type\":\"roll\",\"expression\":\"2d6+1\"}", true).join();
        JsonNode roll = inbox.next("roll");
        assertEquals(2, roll.path("rolls").size());
        ws.sendText("{\"type\":\"roll\",\"expression\":\"2d12+1d6+2\",\"label\":\"Agility\",\"kind\":\"duality\",\"difficulty\":12}", true).join();
        JsonNode duality = inbox.next("roll");
        assertEquals("Agility", duality.path("label").asText());
        assertEquals("duality", duality.path("kind").asText());
        assertEquals(12, duality.path("difficulty").asInt());
        ws.sendText("""
                {"type":"roll","expression":"2d12-1d6+3+1d4","kind":"duality","contributions":[
                  {"label":"Hope die","expression":"1d12"},{"label":"Fear die","expression":"1d12"},
                  {"label":"Disadvantage","expression":"-1d6"},{"label":"Agility","expression":"2"},
                  {"label":"Potion","expression":"1+1d4","notes":[{"label":"Potion bonus die","impact":"+1d4"}]}]}
                """, true).join();
        JsonNode detailed = inbox.next("roll");
        assertEquals("duality", detailed.path("kind").asText());
        assertEquals(5, detailed.path("breakdown").size());
        assertEquals("Potion", detailed.path("breakdown").get(4).path("label").asText());
        assertEquals("+1d4", detailed.path("breakdown").get(4).path("notes").get(0).path("impact").asText());
        int sum = 0;
        for (JsonNode part : detailed.path("breakdown")) sum += part.path("total").asInt();
        assertEquals(detailed.path("total").asInt(), sum);
        assertEquals(detailed, store.historyTail(campaign.getId(), 1).getFirst());
        ws.sendText("""
                {"type":"roll","expression":"2d12+2","contributions":[{"label":"False bonus","expression":"2d12+99"}]}
                """, true).join();
        assertTrue(inbox.next("error").path("message").asText().contains("breakdown"));
        ws.sendText("{\"type\":\"roll\",\"expression\":\"3d6\",\"kind\":\"duality\"}", true).join();
        assertFalse(inbox.next("roll").has("kind"));
        ws.sendText("{\"type\":\"chat\",\"text\":\"hi\"}", true).join();
        assertEquals("hi", inbox.next("chat").path("text").asText());
        assertEquals(5, store.historyTail(campaign.getId(), 10).size());
        ws.abort();
    }

    @Test
    void rollSourceDescriptionsPersistReplayAndRejectInvalidFields() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        Inbox inbox = new Inbox();
        String cookie = cookie();
        WebSocket ws = connect(cookie, inbox);
        inbox.next("snapshot");
        try {
            ObjectNode source = MAPPER.createObjectNode().put("name", "Arcane Bolt")
                    .put("text", "Make a **Spellcast Roll**.").put("source", "Codex - Level 1 Spell");
            source.putObject("automation").put("untrusted", true);
            ObjectNode request = MAPPER.createObjectNode().put("type", "roll").put("expression", "2d12+2")
                    .put("kind", "duality").put("label", "Spellcast (Knowledge) - Arcane Bolt");
            request.set("rollSource", source);
            ws.sendText(request.toString(), true).join();
            JsonNode roll = inbox.next("roll");
            source.remove("automation");
            assertEquals(source, roll.path("rollSource"));
            assertEquals(2, roll.path("rolls").size());
            assertEquals(roll, store.historyTail(campaign.getId(), 1).getFirst());

            request.put("type", "chat").put("text", "Feature: rolled 1d4 [3]");
            ws.sendText(request.toString(), true).join();
            assertEquals(source, inbox.next("chat").path("rollSource"));
            Inbox late = new Inbox();
            WebSocket second = connect(cookie, late);
            try {
                JsonNode tail = late.next("snapshot").path("state").path("chatTail");
                assertEquals(2, tail.size());
                for (JsonNode entry : tail) assertEquals(source, entry.path("rollSource"));
            } finally { second.abort(); }

            for (String type : List.of("roll", "chat")) {
                request.put("type", type);
                for (JsonNode invalid : List.of(MAPPER.readTree("[]"),
                        source.deepCopy().put("name", ""),
                        source.deepCopy().put("name", "n".repeat(241)),
                        source.deepCopy().put("text", "x".repeat(16_001)),
                        source.deepCopy().put("source", 1))) {
                    request.set("rollSource", invalid);
                    ws.sendText(request.toString(), true).join();
                    assertTrue(inbox.next("error").path("message").asText().contains("roll source"));
                }
            }
            assertEquals(2, store.historyTail(campaign.getId(), 20).size());
        } finally { ws.abort(); }
    }

    @Test
    void rollsEchoRollButtonHints() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        inbox.next("snapshot");
        ws.sendText("{\"type\":\"roll\",\"expression\":\"2d6\",\"ref\":\"r1\",\"actorId\":\"a1\",\"source\":\"attack,trait:Agility\",\"weapon\":\"Sword\"}", true).join();
        JsonNode roll = inbox.next("roll");
        assertEquals("r1", roll.path("ref").asText());
        assertEquals("a1", roll.path("actorId").asText());
        assertEquals("attack,trait:Agility", roll.path("source").asText());
        assertEquals("Sword", roll.path("weapon").asText());
        ws.sendText("{\"type\":\"roll\",\"expression\":\"2d6\"}", true).join();
        assertFalse(inbox.next("roll").has("ref"));
        ws.abort();
    }

    @Test
    void playerWhispersAndRollsReachOnlySenderAndRecipientIncludingTheirOtherTabs() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        Campaign.Player bob = Campaign.Player.builder().name("Bob")
                .passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build();
        Campaign.Player cara = Campaign.Player.builder().name("Cara")
                .passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build();
        campaign.getPlayers().addAll(List.of(bob, cara));
        Inbox sender = new Inbox();
        Inbox senderTab = new Inbox();
        Inbox recipient = new Inbox();
        Inbox outsider = new Inbox();
        String aliceCookie = cookie();
        WebSocket alice = connect(aliceCookie, sender);
        WebSocket aliceTab = connect(aliceCookie, senderTab);
        WebSocket bobSocket = connect(playerCookie(bob), recipient);
        WebSocket caraSocket = connect(playerCookie(cara), outsider);
        assertTrue(sender.next("hello").path("playerWhispers").asBoolean());
        sender.next("snapshot");
        senderTab.next("snapshot");
        recipient.next("snapshot");
        outsider.next("snapshot");
        try {
            alice.sendText(MAPPER.createObjectNode().put("type", "chat").put("text", "Secret")
                    .put("toId", bob.getId()).put("fromId", cara.getId()).put("to", "Forged").toString(), true).join();
            JsonNode chat = sender.next("chat");
            assertEquals(playerId(), chat.path("fromId").asText());
            assertEquals(bob.getId(), chat.path("toId").asText());
            assertEquals("Bob", chat.path("to").asText());
            assertEquals(chat, senderTab.next("chat"));
            assertEquals(chat, recipient.next("chat"));
            ObjectNode source = MAPPER.createObjectNode().put("name", "Private feature")
                    .put("text", "Private rules").put("source", "Class");
            alice.sendText(MAPPER.createObjectNode().put("type", "roll").put("expression", "1d20")
                    .put("toId", bob.getId()).set("rollSource", source).toString(), true).join();
            JsonNode roll = sender.next("roll");
            assertEquals(source, roll.path("rollSource"));
            assertEquals(bob.getId(), roll.path("toId").asText());
            assertEquals("Bob", roll.path("to").asText());
            assertEquals(roll, recipient.next("roll"));
            assertEquals(roll, senderTab.next("roll"));
            assertEquals(List.of(chat, roll), store.historyTail(campaign.getId(), 10));

            caraSocket.sendText("{\"type\":\"chat\",\"text\":\"Public barrier\"}", true).join();
            JsonNode publicMessage;
            do {
                publicMessage = outsider.messages.poll(5, TimeUnit.SECONDS);
                assertNotNull(publicMessage);
                assertFalse(publicMessage.has("toId"), "Other players must not receive private chat or rolls");
            } while (!"chat".equals(publicMessage.path("type").asText()));
            assertEquals("Public barrier", publicMessage.path("text").asText());
            assertFalse(dmMessages.stream().anyMatch(m -> m.has("toId")));
        } finally {
            alice.abort(); aliceTab.abort(); bobSocket.abort(); caraSocket.abort();
        }
    }

    @Test
    void whispersValidateRecipientsAndKeepLegacyDmRouting() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        Campaign.Player offline = Campaign.Player.builder().name("Offline").build();
        campaign.getPlayers().add(offline);
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        inbox.next("snapshot");
        try {
            for (String type : List.of("chat", "roll")) {
                for (String to : List.of("unknown-player", offline.getId())) {
                    ws.sendText(MAPPER.createObjectNode().put("type", type).put("text", "Secret")
                            .put("expression", "1d20").put("toId", to).toString(), true).join();
                    assertTrue(inbox.next("error").path("message").asText().contains("recipient"));
                }
            }
            assertTrue(store.historyTail(campaign.getId(), 10).isEmpty());
            assertTrue(dmMessages.isEmpty());
            ws.sendText("{\"type\":\"chat\",\"text\":\"Legacy DM\",\"whisper\":true}", true).join();
            JsonNode chat = inbox.next("chat");
            assertEquals("dm", chat.path("toId").asText());
            assertEquals("Gamemaster", chat.path("to").asText());
            ws.sendText("{\"type\":\"roll\",\"expression\":\"1d20\",\"whisper\":true}", true).join();
            assertEquals("dm", inbox.next("roll").path("toId").asText());
            ws.sendText("{\"type\":\"chat\",\"text\":\"New DM\",\"toId\":\"dm\"}", true).join();
            assertEquals("dm", inbox.next("chat").path("toId").asText());
            server.dmChat("Reply", playerId());
            assertEquals(playerId(), inbox.next("chat").path("toId").asText());
            ws.sendText("{\"type\":\"chat\",\"text\":\"Public\"}", true).join();
            assertFalse(inbox.next("chat").has("toId"));
            assertEquals(5, store.historyTail(campaign.getId(), 10).size());
        } finally {
            ws.abort();
        }
    }

    private String playerCookie(Campaign.Player player) throws Exception {
        var response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/login"))
                        .POST(HttpRequest.BodyPublishers.ofString(MAPPER.createObjectNode()
                                .put("playerId", player.getId()).put("password", "secret").toString())).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        return response.headers().firstValue("Set-Cookie").orElseThrow().split(";")[0];
    }

    @Test
    void sharedMeasurementsAreOwnedTemporaryAndAvailableToLateJoiners() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        String cookie = cookie();
        Inbox first = new Inbox();
        WebSocket ws = connect(cookie, first);
        JsonNode hello = first.next("hello");
        assertEquals(campaign.player(playerId()).getColor(), hello.path("accountColor").asText());
        assertTrue(hello.path("measurementColors").asBoolean());
        assertEquals(OnlineProtocol.VERSION, hello.path("protocol").asInt());
        first.next("snapshot");
        first.next("measurements");
        JsonNode roster = first.next("roster");
        assertEquals(Campaign.DEFAULT_DM_COLOR, roster.path("dmColor").asText());
        assertEquals(campaign.player(playerId()).getColor(), roster.path("players").get(0).path("color").asText());
        ws.sendText("""
                {"type":"measurement","cmdId":"m1","action":"upsert","mapKey":"m1/l1",
                 "id":"ruler","kind":"distance","x1":0,"y1":0,"x2":30,"y2":40,"ownerId":"forged"}
                """, true).join();
        JsonNode created = first.next("measurements").path("items").get(0);
        assertEquals(playerId(), created.path("ownerId").asText());
        assertEquals(campaign.player(playerId()).getColor(), created.path("color").asText());
        ws.sendText("""
                {"type":"measurement","cmdId":"colored","action":"upsert","mapKey":"m1/l1",
                 "id":"ruler","kind":"distance","x1":0,"y1":0,"x2":30,"y2":40,"color":"#ff9100"}
                """, true).join();
        assertEquals("#ff9100", first.next("measurements").path("items").get(0).path("color").asText());
        ws.sendText("""
                {"type":"measurement","cmdId":"bad-color","action":"upsert","mapKey":"m1/l1",
                 "id":"ruler","kind":"distance","x1":0,"y1":0,"x2":30,"y2":40,"color":"red"}
                """, true).join();
        assertEquals("bad-color", first.next("reject").path("cmdId").asText());
        assertEquals("#ff9100", first.next("measurements").path("items").get(0).path("color").asText());
        Inbox late = new Inbox();
        WebSocket second = connect(cookie, late);
        assertEquals(1, late.next("measurements").path("items").size());
        server.dmMeasurement(server.measurements().getFirst().translate(10, 20), false);
        JsonNode moved = first.next("measurements").path("items").get(0);
        assertEquals(10, moved.path("x1").asInt());
        assertEquals("#ff9100", moved.path("color").asText());
        server.publish(state("m2", 0), "m2/l1");
        assertTrue(first.next("measurements").path("items").isEmpty());
        assertTrue(server.measurements().isEmpty());
        ws.sendText("""
                {"type":"measurement","cmdId":"stale","action":"upsert","mapKey":"m1/l1",
                 "id":"ruler","kind":"distance","x1":0,"y1":0,"x2":30,"y2":40}
                """, true).join();
        assertEquals("stale", first.next("reject").path("cmdId").asText());
        assertTrue(server.measurements().isEmpty());
        ws.abort(); second.abort();
    }

    @Test
    void measurementsRejectNonOwnerEditsAndPauseButAllowDmDeletion() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        Campaign.Player bob = Campaign.Player.builder().name("Bob")
                .passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build();
        campaign.getPlayers().add(bob);
        Inbox aliceInbox = new Inbox();
        WebSocket alice = connect(cookie(), aliceInbox);
        aliceInbox.next("measurements");
        alice.sendText("""
                {"type":"measurement","action":"upsert","mapKey":"m1/l1","id":"r",
                 "kind":"rect","x1":0,"y1":0,"x2":30,"y2":40}
                """, true).join();
        aliceInbox.next("measurements");
        var login = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/login"))
                .POST(HttpRequest.BodyPublishers.ofString("{\"playerId\":\"" + bob.getId() + "\",\"password\":\"secret\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
        String bobCookie = login.headers().firstValue("Set-Cookie").orElseThrow().split(";")[0];
        Inbox bobInbox = new Inbox();
        WebSocket other = connect(bobCookie, bobInbox);
        bobInbox.next("measurements");
        other.sendText("""
                {"type":"measurement","cmdId":"forbidden","action":"delete","mapKey":"m1/l1","id":"r"}
                """, true).join();
        assertTrue(bobInbox.next("reject").path("reason").asText().contains("owner"));
        server.setPaused(true);
        alice.sendText("""
                {"type":"measurement","cmdId":"paused","action":"delete","mapKey":"m1/l1","id":"r"}
                """, true).join();
        assertEquals("paused", aliceInbox.next("reject").path("reason").asText());
        assertEquals(1, server.measurements().size());
        server.dmMeasurement(server.measurements().getFirst(), true);
        assertTrue(server.measurements().isEmpty());
        alice.abort(); other.abort();
    }

    @Test
    void rosterPronounsFollowSavedSheetAndFirstEnabledActor() throws Exception {
        Campaign.Actor first = Campaign.Actor.builder().id("pronouns-first").name("Mara").ownerId(playerId()).build();
        Campaign.Actor second = Campaign.Actor.builder().id("pronouns-second").name("Rook").ownerId(playerId()).build();
        campaign.getActors().add(first);
        campaign.getActors().add(second);
        ObjectNode sheet = warriorSheet("Brave");
        sheet.put("name", "Mara").put("pronouns", "she/her");
        sheet.putObject("description").put("Name", "Mara").put("Pronouns", "they/them");
        store.saveSheet(campaign.getId(), first.getId(), sheet.toString());
        store.saveSheet(campaign.getId(), second.getId(), "{\"pronouns\":\"he/him\"}");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            JsonNode initial = inbox.next("roster").path("players").get(0);
            assertEquals("Mara", initial.path("chatIdentity").asText());
            assertEquals("they/them", initial.path("pronouns").asText());
            sheet.put("pronouns", "xe/xem");
            sheet.withObject("/description").put("Pronouns", "xe/xem");
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(
                            URI.create("http://localhost:" + port + "/api/sheet/" + first.getId()))
                    .header("Cookie", cookie).header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode(), response.body());
            assertEquals("xe/xem", nextRosterIdentity(inbox, "Mara", "xe/xem").path("pronouns").asText());
            first.setDisabled(true);
            server.setCampaign(campaign);
            JsonNode changed = nextRosterIdentity(inbox, "Rook", "he/him");
            assertEquals("Rook", changed.path("chatIdentity").asText());
            assertEquals("he/him", changed.path("pronouns").asText());
            second.setDisabled(true);
            server.setCampaign(campaign);
            changed = nextRosterIdentity(inbox, "", "");
            assertEquals("", changed.path("chatIdentity").asText());
            assertEquals("", changed.path("pronouns").asText());
        } finally {
            ws.abort();
        }
    }

    private static JsonNode nextRosterIdentity(Inbox inbox, String identity, String pronouns) throws Exception {
        long end = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < end) {
            JsonNode message = inbox.messages.poll(200, TimeUnit.MILLISECONDS);
            if (message == null || !"roster".equals(message.path("type").asText())) continue;
            JsonNode player = message.path("players").path(0);
            if (identity.equals(player.path("chatIdentity").asText()) && pronouns.equals(player.path("pronouns").asText()))
                return player;
        }
        throw new AssertionError("No roster for " + identity + " with pronouns " + pronouns);
    }

    @Test
    void chatNamesFollowFirstEnabledActorAndFallbackToAccount() throws Exception {
        campaign.player(playerId()).setChatIdentity("Legacy name");
        Campaign.Actor firstActor = Campaign.Actor.builder().id("first").name("Mara").ownerId(playerId()).build();
        Campaign.Actor secondActor = Campaign.Actor.builder().id("second").name("Rook").ownerId(playerId()).build();
        firstActor.setArtwork("portrait-one");
        secondActor.setArtwork("portrait-two");
        for (String hash : List.of("portrait-one", "portrait-two")) {
            Path file = store.artworkPath(campaign.getId(), hash);
            java.nio.file.Files.createDirectories(file.getParent());
            java.nio.file.Files.write(file, new byte[]{1, 2, 3});
        }
        campaign.getActors().add(Campaign.Actor.builder().id("unowned").name("Other").ownerId("other").build());
        campaign.getActors().add(firstActor);
        campaign.getActors().add(secondActor);
        String cookie = cookie();
        Inbox first = new Inbox();
        WebSocket ws = connect(cookie, first);
        JsonNode hello = first.next("hello");
        assertFalse(hello.path("chatIdentity").asBoolean());
        assertEquals(OnlineProtocol.VERSION, hello.path("protocol").asInt());
        String accountName = hello.path("playerName").asText();
        assertEquals("Mara", first.next("roster").path("players").get(0).path("chatIdentity").asText());
        Inbox second = new Inbox();
        WebSocket other = connect(cookie, second);
        second.next("hello");
        second.next("roster");
        first.next("roster");
        try {
            other.sendText("{\"type\":\"chat\",\"text\":\"hello\"}", true).join();
            JsonNode original = first.next("chat");
            assertEquals("Mara", original.path("from").asText());
            assertEquals("/a/portrait-one.img", original.path("fromArtwork").asText());
            other.sendText("{\"type\":\"roll\",\"expression\":\"1d6\"}", true).join();
            JsonNode roll = first.next("roll");
            assertEquals("Mara", roll.path("from").asText());
            assertEquals("/a/portrait-one.img", roll.path("fromArtwork").asText());
            server.dmChat("private", playerId());
            assertEquals("Mara", first.next("chat").path("to").asText());
            ws.sendText("{\"type\":\"chatIdentity\",\"identity\":\"Override\"}", true).join();
            assertTrue(first.next("error").path("message").asText().contains("automatically"));
            firstActor.setDisabled(true);
            server.setCampaign(campaign);
            assertEquals("Rook", first.next("roster").path("players").get(0).path("chatIdentity").asText());
            other.sendText("{\"type\":\"chat\",\"text\":\"second actor\"}", true).join();
            JsonNode next = first.next("chat");
            assertEquals("Rook", next.path("from").asText());
            assertEquals("/a/portrait-two.img", next.path("fromArtwork").asText());
            assertEquals("/a/portrait-one.img", store.historyTail(campaign.getId(), 50).stream()
                    .filter(item -> item.path("id").equals(original.path("id"))).findFirst().orElseThrow().path("fromArtwork").asText());
            secondActor.setDisabled(true);
            server.setCampaign(campaign);
            assertEquals("", first.next("roster").path("players").get(0).path("chatIdentity").asText());
            other.sendText("{\"type\":\"chat\",\"text\":\"account fallback\"}", true).join();
            JsonNode fallback = first.next("chat");
            assertEquals(accountName, fallback.path("from").asText());
            assertFalse(fallback.has("fromArtwork"));
            firstActor.setDisabled(false);
            server.setCampaign(campaign);
            assertEquals("Mara", first.next("roster").path("players").get(0).path("chatIdentity").asText());
            firstActor.setName("Mara Renamed");
            server.setCampaign(campaign);
            assertEquals("Mara Renamed", first.next("roster").path("players").get(0).path("chatIdentity").asText());
            firstActor.setOwnerId("other");
            secondActor.setDisabled(false);
            server.setCampaign(campaign);
            assertEquals("Rook", first.next("roster").path("players").get(0).path("chatIdentity").asText());
            campaign.getActors().remove(secondActor);
            server.setCampaign(campaign);
            assertEquals("", first.next("roster").path("players").get(0).path("chatIdentity").asText());
            other.sendText("{\"type\":\"chat\",\"text\":\"no actors\"}", true).join();
            assertEquals(accountName, first.next("chat").path("from").asText());
        } finally {
            ws.abort();
            other.abort();
        }
    }

    @Test
    void rosterExposesHostMeasuredLatencyAndToolsAreOptionalForOlderHosts() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        JsonNode hello = inbox.next("hello");
        assertFalse(hello.path("drawingTools").asBoolean());
        assertTrue(hello.path("measurementTools").asBoolean());
        JsonNode roster = inbox.next("roster").path("players").get(0);
        assertEquals(playerId(), roster.path("playerId").asText());
        assertEquals(-1, roster.path("pingMs").asLong());
        server.pingClients();
        long id = inbox.next("ping").path("id").asLong();
        ws.sendText("{\"type\":\"pong\",\"id\":" + id + "}", true).join();
        long end = System.currentTimeMillis() + 4000;
        while (server.roster().getFirst().pingMs() < 0 && System.currentTimeMillis() < end) Thread.sleep(10);
        assertTrue(server.roster().getFirst().pingMs() >= 0);
        ws.abort();
    }
}
