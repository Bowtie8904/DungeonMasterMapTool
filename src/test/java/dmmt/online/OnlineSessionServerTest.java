package dmmt.online;

import dmmt.online.automation.TestTexts;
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
        JsonNode classes = LiveCatalogs.read(compendiumDir, "classes").path("entries");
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

    /** A live (v2) catalog source by name, with a fixed instance ID for batches. */
    private ObjectNode liveSource(String file, String name, String instanceId) throws Exception {
        for (JsonNode entry : LiveCatalogs.read(compendiumDir, file).path("entries")) {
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
        JsonNode entry = LiveCatalogs.read(catalogs, "items.json").path("entries").get(0);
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
            ObjectNode effect = DmCustomEffects.v1Shape(v1Only);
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
     * Task M3b: the DM creates "-1d6 to attack rolls" again, as a v2 effect whose automatic before-roll rule subtracts the die. The
     * player's attack roll carries it as v1 did (a negative dice term, contribution "0-1d6"), and the host rolls it as a subtracted
     * die: a negative face that lowers the total, like a disadvantage die.
     */
    @Test
    void dmPenaltyDiceAreCreatedAsSubtractedDiceThatTheHostRollsNegative() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("cursed").name("Cursed").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "cursed", sageArcanaSheet("Flight").toString());
        ObjectNode definition = MAPPER.createObjectNode().put("name", "Curse").put("kind", "debuff").put("until", "scene");
        definition.putArray("parts").addObject().put("type", "roll").put("target", "attack").put("value", 0).put("dice", "-1d6");
        server.applyDmEffect(List.of("cursed"), definition, false);
        JsonNode effect = server.dmEffects("cursed").get(0);
        assertTrue(DmCustomEffects.isV2(effect));
        JsonNode rule = effect.path("automation").path("rules").get(0);
        assertEquals("before", rule.path("trigger").path("phase").asText());
        assertEquals("attack", rule.path("trigger").path("on").asText());
        assertEquals(MAPPER.readTree("{\"count\":1,\"sides\":6,\"subtract\":true}"), rule.path("steps").get(0).path("dice"));
        assertTrue(dmmt.online.automation.SourceAutomation.of(effect.path("automation")).validate("classes", "Curse").valid());

        Inbox inbox = new Inbox();
        WebSocket socket = connect(cookie(), inbox);
        try {
            inbox.next("hello");
            socket.sendText("""
                    {"type":"roll","actorId":"cursed","kind":"duality","expression":"2d12+2-1d6","source":"attack,action","contributions":[
                      {"label":"Hope die","expression":"1d12"},{"label":"Fear die","expression":"1d12"},
                      {"label":"Strength","expression":"2"},{"label":"Curse","expression":"0-1d6"}]}
                    """, true).join();
            JsonNode roll = inbox.next("roll");
            JsonNode curse = null;
            int sum = 0;
            for (JsonNode part : roll.path("breakdown")) {
                sum += part.path("total").asInt();
                if ("Curse".equals(part.path("label").asText())) curse = part;
            }
            assertNotNull(curse, roll.toString());
            assertEquals(1, curse.path("rolls").size(), curse.toString());
            int face = curse.path("rolls").get(0).asInt();
            assertTrue(face <= -1 && face >= -6, "the penalty die is rolled as a subtracted die: " + curse);
            assertEquals(face, curse.path("total").asInt());
            assertEquals(roll.path("total").asInt(), sum);
            assertTrue(roll.path("expression").asText().endsWith("-1d6"), roll.toString());
        } finally { socket.abort(); }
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
        ObjectNode v1 = DmCustomEffects.v1Shape(definition).put("dmUsesRemaining", 2);
        // Task M3b: penalty dice convert now; a damage modifier pair differing only in its damage tag still stays v1.
        ObjectNode hex = MAPPER.createObjectNode().put("name", "Hex").put("kind", "debuff").put("until", "scene");
        hex.putArray("parts").addObject().put("type", "roll").put("target", "magicdamage").put("value", 1);
        hex.withArray("parts").addObject().put("type", "roll").put("target", "spelldamage").put("value", 1);
        ObjectNode blocked = DmCustomEffects.v1Shape(hex);
        sheet.withArray("effects").add(v1).add(blocked);
        store.saveSheet(campaign.getId(), "blessed", sheet.toString());
        String stored = store.loadSheet(campaign.getId(), "blessed");

        JsonNode effects = server.dmEffects("blessed");
        assertEquals(DmCustomEffects.toV2(v1), effects.get(0));
        assertEquals(blocked, effects.get(1), "a damage modifier pair differing only in its tag stays on the v1 path");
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

    /**
     * The v2 Adaptability (Human) on a real posted roll: its batch is accepted only for a roll tagged as using an Experience, and the
     * repeat its roller posts, rebuilt from the posted breakdown (whose absent part sources the host writes as null), is rolled.
     */
    @Test
    void v2AdaptabilityRerollsARealPostedRollThatUsedAnExperience() throws Exception {
        ObjectNode sheet = splendorActor("human");
        JsonNode adaptability = null;
        for (JsonNode entry : LiveCatalogs.read(compendiumDir, "ancestries").path("entries"))
            for (JsonNode feature : entry.path("features")) if ("Adaptability".equals(feature.path("name").asText())) adaptability = feature;
        assertNotNull(adaptability);
        assertEquals("source:experience", adaptability.path("automation").path("rules").path(0).path("trigger").path("on").asText());
        sheet.withArray("heritage").add(((ObjectNode) adaptability.deepCopy()).put("instanceId", "adapt"));
        store.saveSheet(campaign.getId(), "human", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            java.util.function.Function<String, JsonNode> post = source -> {
                ObjectNode input = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality").put("actorId", "human")
                        .put("label", "Instinct").put("expression", "2d12+3+2").put("source", source);
                ArrayNode parts = input.putArray("contributions");
                parts.addObject().put("label", "Hope die").put("expression", "1d12");
                parts.addObject().put("label", "Fear die").put("expression", "1d12");
                parts.addObject().put("label", "Instinct trait").put("expression", "3");
                parts.addObject().put("label", "Experience - Trail").put("expression", "2");
                try {
                    ws.sendText(input.toString(), true).join();
                    return inbox.next("roll");
                } catch (Exception e) { throw new IllegalStateException(e); }
            };
            java.util.function.Function<JsonNode, ObjectNode> adapt = roll -> {
                ObjectNode request = k8Batch("human", "adapt", "Adaptability", "heritage", "trigger-reroll", roll);
                ObjectNode spend = request.withArray("operations").addObject().put("type", "spend").put("amount", 1).put("before", 0).put("after", 1);
                spend.putObject("resource").putObject("resource").put("actor", "human").put("track", "stress");
                request.putArray("reports");
                return request;
            };
            // A roll without an Experience is not one Adaptability reacts to; refusing it spends nothing.
            var refused = automationBatchHttp(cookie, adapt.apply(post.apply("action,trait:Instinct")));
            assertEquals(403, refused.statusCode(), refused.body());
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "human")).path("stress").path("on").asInt());
            JsonNode roll = post.apply("action,trait:Instinct,experience");
            assertTrue(roll.path("breakdown").path(0).path("rollSource").isNull(), roll.toString());
            var response = automationBatchHttp(cookie, adapt.apply(roll));
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "human")).path("stress").path("on").asInt());
            // The repeat as the roller's client posts it: the posted roll's parts, null sources included.
            ObjectNode repeat = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality").put("actorId", "human")
                    .put("ref", "adapt-repeat").put("label", "Instinct - Adaptability: reroll").put("expression", roll.path("expression").asText())
                    .put("source", "action,trait:Instinct,experience,reroll");
            ArrayNode parts = repeat.putArray("contributions");
            for (JsonNode part : roll.path("breakdown"))
                parts.addObject().put("label", part.path("label").asText()).put("expression", part.path("expression").asText())
                        .set("rollSource", part.path("rollSource"));
            inbox.messages.clear();
            ws.sendText(repeat.toString(), true).join();
            JsonNode reply = null;
            long end = System.currentTimeMillis() + 5000;
            while (reply == null && System.currentTimeMillis() < end) {
                JsonNode next = inbox.messages.poll(200, TimeUnit.MILLISECONDS);
                if (next != null && List.of("roll", "error").contains(next.path("type").asText())) reply = next;
            }
            assertNotNull(reply);
            assertEquals("roll", reply.path("type").asText(), reply.toString());
            assertEquals("adapt-repeat", reply.path("ref").asText());
            assertEquals(4, reply.path("breakdown").size());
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
            for (JsonNode part : parts) {
                ((ObjectNode) part).putArray("notes").addObject()
                        .put("label", "Invoke Torment: target has full Stress").put("impact", "Double the rolled damage total");
                // Task TX3b: the doubling marker (the rule's texts.doubled and the doubling option's applied label).
                ((ObjectNode) part).putObject("doublingOption").put("label", "Invoke Torment").putArray("options").add("Invoke Torment: target has full Stress");
            }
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
        for (JsonNode entry : LiveCatalogs.read(compendiumDir, "ancestries").path("entries"))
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
                for (JsonNode card : LiveCatalogs.read(LIVE, "domain-cards").path("entries"))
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
                    .put("expression", "(2d6+3+8+1d4+2+0+0)*2").put("source", "damage");
            var parts = input.putArray("contributions");
            parts.addObject().put("label", "Weapon").put("expression", "(2d6+3)*2")
                    .putArray("notes").addObject().put("label", "Smite").put("impact", "Double the rolled damage total");
            parts.addObject().put("label", "Critical").put("expression", "(8)*2");
            parts.addObject().put("label", "Other bonus").put("expression", "(1d4+2)*2");
            // Task TX3b: the combo and matching-dice options' own contributions, marked (not named), take their extra dice.
            parts.addObject().put("label", "Brawler - Combo Strike").put("expression", "(0)*2").put("combo", "Combo Strike rolls");
            parts.addObject().put("label", "Divine Wielder - Sacred Resonance").put("expression", "(0)*2").put("matchingDice", true);
            for (JsonNode part : parts)
                ((ObjectNode) part).putObject("doublingOption").put("label", "Smite").putArray("options").add("Smite");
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
                    .put("expression", "(2d6+3+8+1d4+2+0+0)*2").put("source", "damage,magicdamage");
            var parts = input.putArray("contributions");
            parts.addObject().put("label", "Cutlass damage (Proficiency 2)").put("expression", "(2d6)*2");
            parts.addObject().put("label", "Cutlass damage bonus").put("expression", "(+3)*2");
            parts.addObject().put("label", "Critical hit (maximum dice)").put("expression", "(8)*2");
            parts.addObject().put("label", "Other bonus").put("expression", "(1d4+2)*2");
            parts.addObject().put("label", "Sacred Resonance").put("expression", "(0)*2").put("matchingDice", true);
            parts.addObject().put("label", "Smite: double weapon damage (magic)").put("expression", "(0)*2");
            for (JsonNode part : parts) {
                ((ObjectNode) part).putArray("notes").addObject().put("label", "Smite: double weapon damage (magic)")
                        .put("impact", "Double the rolled damage total");
                ((ObjectNode) part).putObject("doublingOption").put("label", "Smite").putArray("options").add("Smite: double weapon damage (magic)");
            }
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
        // Task C1: the first read converted classes.json to the classes folder; the entry is its own file now.
        assertFalse(Files.exists(classes));
        Path bard = compendiumDir.resolve("classes").resolve("bard.json");
        Files.writeString(bard, Files.readString(bard).replace("Original rules", "Updated rules"));
        var updated = sheetRead(cookie, "reference");
        assertEquals(200, updated.statusCode(), updated.body());
        JsonNode current = MAPPER.readTree(updated.body());
        assertEquals("Updated rules", current.path("sheet").path("features").get(0).path("text").asText());
        assertEquals("Saved", current.path("sheet").path("notes").asText());
        patch.withObject("/fields").put("notes", "Second save");
        var second = patchSheet(cookie, "reference", patch, current.path("version").asText());
        assertEquals(200, second.statusCode(), second.body());
        assertEquals(409, patchSheet(cookie, "reference", patch, current.path("version").asText()).statusCode());
        // The GM removes the learned feature from the entry (here: replaced by another one): the sheet still opens without it,
        // and the player is told once in a whisper.
        String kept = Files.readString(bard);
        Files.writeString(bard, kept.replace("\"Check\"", "\"Other\""));
        for (int read = 0; read < 2; read++) {
            var withoutFeature = sheetRead(cookie, "reference");
            assertEquals(200, withoutFeature.statusCode(), withoutFeature.body());
            JsonNode sheet = MAPPER.readTree(withoutFeature.body()).path("sheet");
            assertEquals(0, sheet.path("features").size(), sheet.toString());
            assertEquals("Second save", sheet.path("notes").asText());
        }
        assertEquals(1, store.historyTail(campaign.getId(), 10).stream()
                .filter(entry -> entry.path("text").asText().startsWith("Hero no longer has Check: the GM removed it from Bard.")).count());
        Files.writeString(bard, kept);
        Files.delete(bard);
        var missing = sheetRead(cookie, "reference");
        assertEquals(500, missing.statusCode());
        assertTrue(missing.body().contains("Missing catalog reference classes/bard"));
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
        ObjectNode initial = performanceSheet().put("largeNotes", "a".repeat(OnlineSessionServer.MAX_SHEET_BYTES / 2 + 24_000));
        store.saveSheet(campaign.getId(), "performance", initial.toString());
        String cookie = cookie();
        JsonNode baseline = MAPPER.readTree(sheetRead(cookie, "performance").body());
        ObjectNode patch = MAPPER.createObjectNode();
        patch.putObject("fields").put("otherNotes", "b".repeat(OnlineSessionServer.MAX_SHEET_BYTES / 2 + 24_000));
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
        Path file = compendiumDir.resolve("items").resolve("torch.json");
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

    /** Task TX2a: the catalog folder's shared texts file is served like a catalog and required when hosting starts. */
    @Test
    void theSharedTextsFileIsServedLikeACatalogAndRequiredToHost() throws Exception {
        dmCompendiumData();
        String cookie = cookie();
        String uri = "http://localhost:" + port + "/api/texts";
        var first = http.send(HttpRequest.newBuilder(URI.create(uri)).header("Cookie", cookie).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, first.statusCode(), first.body());
        assertEquals(java.nio.file.Files.readString(compendiumDir.resolve(TextCatalog.FILE)), first.body());
        assertEquals("private, no-cache", first.headers().firstValue("Cache-Control").orElseThrow());
        assertEquals(304, http.send(HttpRequest.newBuilder(URI.create(uri)).header("Cookie", cookie)
                .header("If-None-Match", first.headers().firstValue("ETag").orElseThrow()).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(401, http.send(HttpRequest.newBuilder(URI.create(uri)).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(404, http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/compendium/texts"))
                .header("Cookie", cookie).build(), HttpResponse.BodyHandlers.ofString()).statusCode(), "texts.json is not a catalog");
        // Task TX2c: the session keeps the texts read when hosting started; an edit mid-session (here an invalid one) changes neither
        // the route nor the host's phrases, and stops the next start.
        java.nio.file.Files.writeString(compendiumDir.resolve(TextCatalog.FILE), "{\"format\":\"dmmap-daggerheart-texts\",\"version\":1,\"texts\":{\"stray\":\"x\"}}");
        var unchanged = http.send(HttpRequest.newBuilder(URI.create(uri)).header("Cookie", cookie).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, unchanged.statusCode());
        assertEquals(first.body(), unchanged.body());
        assertEquals("Not enough Hope", TextTemplates.notEnoughTrack("hope"));
        server.stop();
        TextCatalog.InvalidTexts stopped = assertThrows(TextCatalog.InvalidTexts.class, server::start);
        assertTrue(stopped.getMessage().contains("is invalid"), stopped.getMessage());
        // Task TX2c (user decision 2026-12-04): a folder without the file gets the shipped one and hosts.
        java.nio.file.Files.delete(compendiumDir.resolve(TextCatalog.FILE));
        server.start();
        assertEquals(new String(TextCatalog.shippedBytes(), java.nio.charset.StandardCharsets.UTF_8),
                java.nio.file.Files.readString(compendiumDir.resolve(TextCatalog.FILE)));
        var copied = http.send(HttpRequest.newBuilder(URI.create(uri)).header("Cookie", cookie()).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, copied.statusCode(), copied.body());
    }

    @Test
    void catalogsAndSheetsActuallyCompressForGzipHttpClients() throws Exception {
        dmCompendiumData();
        ObjectNode catalog = (ObjectNode) LiveCatalogs.read(compendiumDir, "items");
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
            // Task M3: the feature state of a committed sheet action (v1's feature request is gone; a batch sends the same).
            var sendFeatureState = OnlineSessionServer.class.getDeclaredMethod("sendFeatureState", Campaign.Actor.class, ObjectNode.class);
            sendFeatureState.setAccessible(true);
            sendFeatureState.invoke(server, actor, MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId())));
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
        for (JsonNode card : LiveCatalogs.read(compendiumDir, "domain-cards").path("entries"))
            if (List.of(ids).contains(card.path("id").asText())) cards.add(card.deepCopy());
        return sheet;
    }

    /** Task Z1: a scenario of the shared fixture z1-witch-linked.json (the batches the v2 runtime builds, z1-witch-linked.test.ts). */
    private static JsonNode z1Scenario(String name) throws Exception {
        for (JsonNode scenario : MAPPER.readTree(Path.of("src/test/resources/daggerheart/automation-v2/z1-witch-linked.json").toFile()))
            if (name.equals(scenario.path("name").asText())) return scenario;
        throw new AssertionError("No Z1 scenario " + name);
    }

    private JsonNode hydratedSheet(String cookie, String actor) throws Exception {
        var read = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/" + actor))
                .header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, read.statusCode(), read.body());
        return MAPPER.readTree(read.body()).path("sheet");
    }

    private static List<JsonNode> linkedItems(JsonNode sheet) {
        List<JsonNode> items = new ArrayList<>();
        for (JsonNode item : sheet.path("inventory")) if (item.has(LinkedGrants.ITEM)) items.add(item);
        return items;
    }

    @Test
    void liveV2LifebloodTalismanPaysHpAndARecastReplacesItsItem() throws Exception {
        // Task Z1: the live Lifeblood Talisman is v2 (the v1 test below is pinned to the v1 catalog). As v1: a cast marks an HP and
        // creates the item that carries its protection, a recast marks another and replaces the item, and no marked HP ends it.
        compendiumDir = catalogs;
        campaign.getActors().add(Campaign.Actor.builder().id("pc-1").name("Blood").ownerId(playerId()).build());
        JsonNode first = z1Scenario("cast Lifeblood Talisman");
        ObjectNode start = (ObjectNode) first.path("start").path("pc-1").deepCopy();
        JsonNode card = start.path("loadout").get(0);
        assertTrue(card.path("automation").has("rules"), "the live Lifeblood Talisman ships as v2");
        store.saveSheet(campaign.getId(), "pc-1", start.toString());
        String cookie = cookie();
        var cast = automationBatchHttp(cookie, (ObjectNode) first.path("request").deepCopy());
        assertEquals(200, cast.statusCode(), cast.body());
        JsonNode once = savedSheet("pc-1");
        assertEquals(1, once.path("hp").path("on").asInt());
        assertEquals(1, linkedItems(once).size());
        assertEquals("Lifeblood Talisman", linkedItems(once).get(0).path("name").asText());
        List<String> names = new ArrayList<>();
        for (JsonNode effect : once.path("effects")) names.add(effect.path("name").asText());
        assertEquals(List.of("Lifeblood Talisman source", "Lifeblood Talisman benefits"), names);
        // The hydrated sheet saved back keeps the grant, the item and the protection (a save cannot change the item).
        ObjectNode hydrated = (ObjectNode) hydratedSheet(cookie, "pc-1");
        var resaved = saveDeathSheet(cookie, "pc-1", hydrated.deepCopy());
        assertEquals(200, resaved.statusCode(), resaved.body());
        assertEquals(linkedItems(once), linkedItems(savedSheet("pc-1")));
        hydrated.withArray("inventory").removeAll();
        assertEquals(400, saveDeathSheet(cookie, "pc-1", hydrated).statusCode());
        var recast = automationBatchHttp(cookie, (ObjectNode) z1Scenario("recast Lifeblood Talisman").path("request").deepCopy());
        assertEquals(200, recast.statusCode(), recast.body());
        ObjectNode twice = (ObjectNode) savedSheet("pc-1");
        assertEquals(2, twice.path("hp").path("on").asInt());
        assertEquals(1, linkedItems(twice).size());
        assertFalse(linkedItems(once).get(0).path(LinkedGrants.ITEM).equals(linkedItems(twice).get(0).path(LinkedGrants.ITEM)));
        ObjectNode healed = (ObjectNode) hydratedSheet(cookie, "pc-1");
        healed.withObject("/hp").put("on", 0);
        var save = saveDeathSheet(cookie, "pc-1", healed);
        assertEquals(200, save.statusCode(), save.body());
        assertTrue(linkedItems(savedSheet("pc-1")).isEmpty());
        assertEquals(0, savedSheet("pc-1").path("effects").size());
    }

    @Test
    void liveV2TalismanTokensAreSpentInAHostResolvedDamage() throws Exception {
        // Task Z1: a damage the host resolves (here because a Stress-clearing option is also chosen) on the talisman's holder spends the
        // creator's tokens from the committed sheet's mirror, and the same commit takes them off the creator's pool, as v1's mirror did.
        compendiumDir = catalogs;
        campaign.getActors().add(Campaign.Actor.builder().id("pc-1").name("Witch").ownerId(playerId()).build());
        JsonNode imbue = z1Scenario("imbue the Enchanted Talisman");
        store.saveSheet(campaign.getId(), "pc-1", imbue.path("start").path("pc-1").toString());
        String cookie = cookie();
        var response = automationBatchHttp(cookie, (ObjectNode) imbue.path("request").deepCopy());
        assertEquals(200, response.statusCode(), response.body());
        ObjectNode stored = (ObjectNode) savedSheet("pc-1");
        assertEquals(3, stored.path("resources").path("source:pc-1:enchanted-talisman").asInt());
        String copy = null;
        for (JsonNode effect : stored.path("effects"))
            if ("Enchanted Talisman benefits".equals(effect.path("name").asText())) copy = "effect:" + effect.path("id").asText();
        assertNotNull(copy);
        stored.withArray("effects").add(MAPPER.readTree("""
                {"id":"calm","key":"Calm","name":"Calm","kind":"buff","until":"manual","stacking":"replaceKey","source":"Calm","params":{},
                 "automation":{"rules":[{"id":"calm","label":"Calm","trigger":{"type":"event","event":"damage.before","activation":"optional"},
                   "steps":[{"type":"damageGate","gate":"marksHp"},{"type":"change","resource":{"track":"stress"},"operation":"clear","amount":1}],
                   "texts":{"name":"Calm","option":"Calm"}}]}}
                """));
        stored.withObject("/stress").put("on", 2);
        store.saveSheet(campaign.getId(), "pc-1", stored.toString());
        ObjectNode before = (ObjectNode) savedSheet("pc-1");
        ObjectNode next = before.deepCopy();
        next.withObject("/hp").put("on", before.path("hp").path("on").asInt() + 1);
        next.withObject("/resources").put("source:pc-1:enchanted-talisman", 2);
        ObjectNode body = MAPPER.createObjectNode().put("actorId", "pc-1");
        ObjectNode damage = body.putObject("incomingDamage").put("report", "Talisman damage");
        damage.set("sheet", next);
        ObjectNode input = damage.putObject("input").put("damage", 10).put("type", "physical").put("armor", false);
        input.putArray("selected").add(copy + "/mitigation-protect").add("effect:calm/calm");
        input.putObject("quantities").put(copy + "/mitigation-protect", 1);
        ArrayNode applied = damage.putObject("result").put("armorUsed", 0).put("armorMarked", 0).put("hp", 1).put("hpBeforeReplace", 2)
                .put("final", 2).putArray("applied");
        applied.addObject().put("key", copy).put("id", "mitigation-protect");
        applied.addObject().put("key", "effect:calm").put("id", "calm");
        response = featureHttp(cookie, body);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode after = savedSheet("pc-1");
        assertEquals(2, after.path("resources").path("enchanted-talisman").asInt());
        assertEquals(2, after.path("resources").path("source:pc-1:enchanted-talisman").asInt());
        assertEquals(1, after.path("stress").path("on").asInt());
    }

    @Test
    void liveV2InvisibilityTokensAreSpentByTheRecipientsBatch() throws Exception {
        // Task Z1: the live Invisibility is v2 (the v1 test below is pinned to the v1 catalog). As v1: the cast gives the chosen character
        // the effect and the caster its Spellcast total in tokens; the recipient's action roll spends one of the caster's tokens (here in
        // the batch the roll commits alongside, from its mirror of the caster's pool), a stale mirror is refused, and the last ends it.
        compendiumDir = catalogs;
        campaign.getActors().add(Campaign.Actor.builder().id("pc-1").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("pc-2").name("Recipient").ownerId(playerId()).build());
        JsonNode castScenario = z1Scenario("cast Invisibility on an ally");
        store.saveSheet(campaign.getId(), "pc-1", castScenario.path("start").path("pc-1").toString());
        store.saveSheet(campaign.getId(), "pc-2", castScenario.path("start").path("pc-2").toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12+30\",\"source\":\"action,spellcast,card:Invisibility\",\"actorId\":\"pc-1\"}", true).join();
            JsonNode rolled = inbox.next("roll");
            ObjectNode cast = (ObjectNode) castScenario.path("request").deepCopy();
            ObjectNode reference = cast.putObject("roll").put("id", rolled.path("id").asLong()).put("ts", rolled.path("ts").asLong());
            reference.set("rolls", rolled.path("rolls").deepCopy());
            reference.set("total", rolled.path("total").deepCopy());
            var response = automationBatchHttp(cookie, cast);
            assertEquals(200, response.statusCode(), response.body());
            int tokens = castScenario.path("spellcast").asInt();
            assertEquals(tokens, savedSheet("pc-1").path("resources").path("invisibility").asInt());
            assertEquals(1, savedSheet("pc-1").path("stress").path("on").asInt());
            JsonNode recipient = savedSheet("pc-2");
            assertEquals("Invisibility", recipient.path("effects").get(0).path("name").asText());
            assertEquals("pc-1", recipient.path("effects").get(0).path("sourceActorId").asText());
            assertEquals(tokens, recipient.path("resources").path("source:pc-1:invisibility").asInt());
            // The hydrated recipient saved back keeps the effect and the mirror.
            var resaved = saveDeathSheet(cookie, "pc-2", (ObjectNode) hydratedSheet(cookie, "pc-2"));
            assertEquals(200, resaved.statusCode(), resaved.body());
            assertEquals(1, savedSheet("pc-2").path("effects").size());
            // The recipient's action roll, tagged with the v2 option as v1's was, is left to its batch by v1's roll transaction.
            String effectId = recipient.path("effects").get(0).path("id").asText();
            ws.sendText(MAPPER.createObjectNode().put("type", "roll").put("kind", "duality").put("actorId", "pc-2").put("expression", "2d12")
                    .put("source", "trait:Agility,action,option:effect:" + effectId + ":spend-token").put("ref", "invisible-action").toString(), true).join();
            inbox.next("roll");
            assertEquals(tokens, savedSheet("pc-1").path("resources").path("invisibility").asInt());
            String spend = z1Scenario("spend the last Invisibility token").path("request").toString().replace("effect:invisible", "effect:" + effectId);
            var spent = automationBatchHttp(cookie, (ObjectNode) MAPPER.readTree(spend));
            assertEquals(200, spent.statusCode(), spent.body());
            assertEquals(tokens - 1, savedSheet("pc-1").path("resources").path("invisibility").asInt());
            if (tokens == 1) {
                assertEquals(0, savedSheet("pc-2").path("effects").size());
                assertFalse(savedSheet("pc-2").path("resources").has("source:pc-1:invisibility"));
            }
            // The same staged spend again is refused: the mirror it read has changed (and here the effect has ended).
            int again = automationBatchHttp(cookie, (ObjectNode) MAPPER.readTree(spend)).statusCode();
            assertTrue(again == 409 || again == 400 || again == 403, String.valueOf(again));
        } finally { ws.abort(); }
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

    /** Task Z5: a claim batch of the live Zone of Protection's join rule by {@code actor}, for the cast the invitation recorded. */
    private static ObjectNode zoneClaim(JsonNode card, JsonNode message, String actor, String id) {
        String source = "claim:zoner:zone-card", rule = "trigger-activate-claim-join";
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", actor).put("rule", rule).put("label", "Join Zone of Protection");
        request.putObject("source").put("key", source).put("name", "Zone of Protection");
        request.putObject("sources").putObject(source).putNull("expected").put("kind", "card").put("name", "Zone of Protection");
        request.putArray("operations").addObject().put("type", "applyEffect").put("holder", actor).put("id", id).put("source", source)
                .<ObjectNode>set("effect", appliedEffect(card, rule).deepCopy()).putObject("params");
        request.putArray("reports").addObject().put("title", "Join Zone of Protection").putArray("lines").add("gained Zone of Protection");
        request.putObject("claim").put("benefit", rule).putObject("message").put("id", message.path("id").asLong()).put("ts", message.path("ts").asLong());
        return request;
    }

    /**
     * Task Z5: the live Zone of Protection is v2 (the v1 test above is pinned to the v1 catalog). After its Spellcast success the cast's
     * batch spends the long-rest use, sets the caster's six remaining steps and applies the marker of the cast; an ally (and the
     * caster, as v1's allowSourceOwner) joins from the invitation, and the claimed zone binds the caster's steps through its mirror.
     * Each damage the ally's dialog reduced with it (by 7 minus the steps, v1's shared value 1 to 6) saves one step fewer, which the
     * host takes off the caster's pool; the sixth use ends the zone on every sheet and the caster's marker, as v1's did above 6.
     */
    @Test
    void liveV2ZoneOfProtectionClaimsSpendTheCastersStepsAndEndAfterSixUses() throws Exception {
        String ally = allyCookie("zone-player");
        campaign.getActors().add(Campaign.Actor.builder().id("zoner").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("protected").name("Ally").ownerId("zone-player").build());
        ObjectNode caster = bloodSheet("zone-of-protection");
        ObjectNode card = (ObjectNode) caster.path("loadout").path(0);
        assertTrue(card.path("automation").has("rules"), "the live Zone of Protection ships as v2");
        card.put("instanceId", "zone-card");
        store.saveSheet(campaign.getId(), "zoner", caster.toString());
        store.saveSheet(campaign.getId(), "protected", bloodSheet().toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            JsonNode roll = splendorRoll(ws, inbox, "zoner", "Zone of Protection", "2d12+30");
            ObjectNode cast = k8Batch("zoner", "zone-card", "Zone of Protection", "card", "trigger-activate", roll);
            inviting(cast, "Zone of Protection", "zone-card", "trigger-activate");
            sourceUse(cast, "zone-card", "longRest");
            ObjectNode steps = cast.withArray("operations").addObject().put("type", "change");
            steps.putObject("resource").putObject("resource").put("actor", "zoner").put("pool", "protection");
            steps.put("operation", "set").put("requested", 6).put("amount", 6).put("before", 0).put("after", 6);
            cast.withArray("operations").addObject().put("type", "applyEffect").put("holder", "zoner").put("id", "zone-marker")
                    .put("source", "zone-card").<ObjectNode>set("effect", appliedEffect(card, "trigger-activate").deepCopy()).putObject("params");
            cast.withArray("operations").addObject().put("type", "report").put("source", "zone-card")
                    .put("text", "Zone of Protection activated with Protection 1. Allies in the zone can join below.");
            var response = automationBatchHttp(cookie, cast);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(6, savedSheet("zoner").path("resources").path("protection").asInt());
            JsonNode invitation = lastInvitation();
            assertEquals("zone-marker", invitation.path("actionBenefits").path("sourceEffects").path("Zone of Protection source").asText());
            response = automationBatchHttp(ally, zoneClaim(card, invitation, "protected", "zone-1"));
            assertEquals(200, response.statusCode(), response.body());
            // The caster joins its own zone too (v1 allowSourceOwner).
            response = automationBatchHttp(cookie, zoneClaim(card, invitation, "zoner", "zone-2"));
            assertEquals(200, response.statusCode(), response.body());
            String mirror = dmmt.online.automation.PassiveStatFold.sourcePoolKey("zoner", "protection");
            for (int value = 1; value <= 6; value++) {
                ObjectNode before = (ObjectNode) savedSheet("protected");
                assertEquals(7 - value, before.path("resources").path(mirror).asInt(), "the shared value " + value);
                assertEquals("zone-marker", before.path("effects").path(0).path("sourceEffectId").asText());
                ObjectNode next = before.deepCopy();
                next.withObject("/resources").put(mirror, 6 - value);
                response = saveDeathSheet(ally, "protected", next);
                assertEquals(200, response.statusCode(), response.body());
                assertEquals(6 - value, savedSheet("zoner").path("resources").path("protection").asInt());
                // The caster's own zone reads the same steps.
                if (value < 6) assertEquals(6 - value, savedSheet("zoner").path("resources").path(mirror).asInt());
            }
            assertTrue(savedSheet("protected").path("effects").isEmpty());
            assertTrue(savedSheet("zoner").path("effects").isEmpty());
            // The spent use refuses a second cast until the long rest (v1's one use per long rest).
            assertEquals(409, automationBatchHttp(cookie, cast).statusCode());
        } finally { ws.abort(); }
    }

    /**
     * Task Z5: the live Invigoration is v2 (the v1 tests above drive v1's feature endpoint and are pinned to the v1 catalog). The host
     * lists each character's spent limited uses in its host-linked copy (a DM-managed effect's use left out); after the card's Hope dice
     * roll the trigger's batch restores one use of another character through that listing, refuses a use no longer spent as listed
     * (409), a rule that does not declare the step (403) and the same roll twice.
     */
    @Test
    void liveV2InvigorationRestoresAnAlliesSpentUseListedInItsHostLinkedCopy() throws Exception {
        splendorActor("invigorator", "Invigoration");
        ObjectNode target = splendorActor("limited", "Second Wind");
        ObjectNode inviting = k8Card("invigorator", "inv-card");
        assertTrue(inviting.path("loadout").path(0).path("automation").toString().contains("restoreUse"));
        String key = null;
        for (JsonNode row : target.withArray("loadout"))
            if ("Second Wind".equals(row.path("name").asText())) {
                ((ObjectNode) row).put("instanceId", "card-wind");
                key = "card-wind";
            }
        ObjectNode sources = target.putObject("automationState").put("version", 1).putObject("sources");
        ObjectNode record = sources.putObject(key);
        record.putObject("source").put("kind", "card").put("name", "Second Wind");
        record.putObject("counters").putObject("source").put("used", 1).put("per", "rest");
        // A DM-managed effect's spent use is never listed (its name stays private).
        target.withArray("effects").addObject().put("id", "curse").put("name", "Secret Curse").put("kind", "debuff").put("until", "manual")
                .put("dmManaged", true);
        ObjectNode curse = sources.putObject("effect:curse");
        curse.putObject("source").put("kind", "effect").put("name", "Secret Curse");
        curse.putObject("counters").putObject("dm").put("used", 1).put("per", "session");
        store.saveSheet(campaign.getId(), "limited", target.toString());
        String restoreKey = "v2:" + key + "/source";
        // The limited character belongs to another player; a third player has no character that can restore a use.
        allyCookie("limited-player");
        campaign.actor("limited").setOwnerId("limited-player");
        String bystander = allyCookie("bystander");
        Inbox seen = new Inbox();
        WebSocket watcher = connect(bystander, seen);
        try {
            for (JsonNode copy : seen.next("linkedActors").path("actors"))
                assertFalse(copy.has("spentUses"), "a player without a restoring character sees no spent uses: " + copy);
        } finally { watcher.abort(); }
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            JsonNode copies = inbox.next("linkedActors");
            JsonNode listed = null;
            for (JsonNode copy : copies.path("actors")) if ("limited".equals(copy.path("id").asText())) listed = copy.path("spentUses");
            assertNotNull(listed, copies.toString());
            assertEquals(1, listed.size(), listed.toString());
            assertEquals(restoreKey, listed.path(0).path("key").asText());
            assertEquals("Second Wind", listed.path(0).path("name").asText());
            assertEquals(1, listed.path(0).path("used").asInt());
            assertFalse(copies.toString().contains("Secret Curse"));
            ObjectNode input = MAPPER.createObjectNode().put("type", "roll").put("kind", "dice").put("actorId", "invigorator")
                    .put("expression", "2d6").put("source", "featureAction:card:Invigoration:restore");
            ws.sendText(input.toString(), true).join();
            JsonNode roll = inbox.next("roll");
            java.util.function.IntFunction<ObjectNode> restore = used -> {
                ObjectNode request = k8Batch("invigorator", "inv-card", "Invigoration", "card", "trigger-restore-use", roll);
                request.withArray("operations").addObject().put("type", "restoreUse").put("source", "inv-card").put("holder", "limited")
                        .put("key", restoreKey).put("used", used).put("name", "Second Wind").put("actorName", "limited");
                request.putArray("reports").addObject().put("title", "Invigoration").putArray("lines").add("limited: restored one use of Second Wind");
                return request;
            };
            assertEquals(409, automationBatchHttp(cookie, restore.apply(2)).statusCode());
            ObjectNode secret = restore.apply(1);
            ((ObjectNode) secret.withArray("operations").get(0)).put("key", "v2:effect:curse/dm");
            assertEquals(403, automationBatchHttp(cookie, secret).statusCode());
            ObjectNode undeclared = restore.apply(1);
            undeclared.put("rule", "action-restore").remove("roll");
            assertEquals(403, automationBatchHttp(cookie, undeclared).statusCode());
            var response = automationBatchHttp(cookie, restore.apply(1));
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(0, savedSheet("limited").path("automationState").path("sources").path(key).path("counters").path("source").path("used").asInt());
            assertEquals(1, savedSheet("limited").path("automationState").path("sources").path("effect:curse").path("counters").path("dm").path("used").asInt());
            assertEquals(409, automationBatchHttp(cookie, restore.apply(1)).statusCode());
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
        for (JsonNode card : LiveCatalogs.read(compendiumDir, "domain-cards").path("entries"))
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

    /** The catalog folder the tests read (task M3: the live one; the pre-R3 v1 catalogs and their tests are gone). */
    private final Path catalogs = LIVE;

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

    /** The live catalogs, except that Copycat is the v1 entry (a stored or homebrew v1 source), for the v1-borrows-v2 cases of task J3. */
    private Path catalogsWithV1Copycat() throws Exception {
        Path mixed = Files.createDirectories(temp.resolve("v1-copycat-catalog"));
        for (String category : LiveCatalogs.categories(LIVE))
            if (!"domain-cards".equals(category)) LiveCatalogs.copy(LIVE, category, mixed);
        ObjectNode cards = (ObjectNode) LiveCatalogs.read(LIVE, "domain-cards");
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
     * Task J3: the live (v2) Copycat borrows through the automation batch the browser builds (the fixture the browser test pins),
     * leaving the sheet v1's host action left (Hope, the spent use, the copied card), and ends the card like v1.
     */
    @Test
    void aV2CopycatBorrowsThroughTheBatchLikeV1AndTheVaultingClearsItsV2State() throws Exception {
        compendiumDir = LIVE;
        JsonNode copycatCard = java.util.stream.StreamSupport.stream(LiveCatalogs.read(LIVE, "domain-cards")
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
                LiveCatalogs.read(compendiumDir, "communities").path("entries").spliterator(), false)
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

    /** Task TX2b: a batch without its label (the browser always sends one) is labelled by its source, as the host used to. */
    private HttpResponse<String> automationBatchHttp(String cookie, ObjectNode body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/automation/batch"))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(TestBatches.labeled(body).toString())).build(), HttpResponse.BodyHandlers.ofString());
    }

    private ObjectNode sageArcanaSheet(String... names) throws Exception {
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.putArray("traits").addObject().put("name", "Instinct").put("mod", 3).put("spellcast", true);
        sheet.withArray("traits").addObject().put("name", "Agility").put("mod", 2);
        sheet.putArray("loadout");
        sheet.putArray("vault");
        for (String name : names)
            for (JsonNode card : LiveCatalogs.read(compendiumDir, "domain-cards").path("entries"))
                if (name.equals(card.path("name").asText())) sheet.withArray("loadout").add(card.deepCopy());
        assertEquals(names.length, sheet.path("loadout").size());
        return sheet;
    }

    /**
     * Task Z4: the live Unleash Chaos is v2 (castTokens records the spent tokens on the cast roll, `requestRoll.record`). Its
     * session refill runs on the host as v1's did; the cast's token spend and the recorded roll commit through the batch
     * (AutomationBatchZ4Test, z4-batches.json), and the damage reads the cast's own record in the browser (z4-remaining.test.ts). The
     * v1 host path above is pinned to the v1 catalog.
     */
    @Test
    void liveV2UnleashChaosRefillsItsTokensOnANewSessionLikeV1() throws Exception {
        ObjectNode sheet = sageArcanaSheet("Unleash Chaos");
        JsonNode card = null;
        for (JsonNode row : sheet.path("loadout")) if ("Unleash Chaos".equals(row.path("name").asText())) card = row;
        assertNotNull(card);
        assertTrue(card.path("automation").has("rules"), card.toString());
        assertTrue(card.path("automation").toString().contains("\"record\""));
        // A v2 row carries its instance ID (the browser's syncAutomationState assigns it before the first save).
        rd3SetInstance(sheet, "loadout", "Unleash Chaos", "chaos-card");
        sheet.put("name", "Caster");
        sheet.putObject("proficiency").put("on", 1).put("total", 1).put("slots", 6);
        sheet.remove("resources");
        campaign.getActors().add(Campaign.Actor.builder().id("chaos-v2").name("Caster").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "chaos-v2", sheet.toString());
        assertNull(server.newSession());
        assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "chaos-v2")).path("resources").path("chaos").asInt(),
                dmMessages.toString() + MAPPER.readTree(store.loadSheet(campaign.getId(), "chaos-v2")).path("resources"));
        // The cast's spend is recorded on the roll the sheet posts (v2record:tokens:2) and kept by the host as it is; the damage
        // roll the sheet posts from that record (2d10) is accepted whatever the pool holds now (3): the host never evaluates
        // rollRecord or reads the pool for it, as v1's damage read the cast's saved spend, not the current pool.
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            ws.sendText(MAPPER.createObjectNode().put("type", "roll").put("kind", "duality").put("actorId", "chaos-v2")
                    .put("expression", "2d12+30").put("source", "action,featureAction:card:Unleash Chaos:cast,trait:Instinct,spellcast,"
                            + "card:Unleash Chaos,v2record:tokens:2").toString(), true).join();
            JsonNode cast = inbox.next("roll");
            assertTrue(List.of(cast.path("source").asText().split(",")).contains("v2record:tokens:2"), cast.toString());
            ws.sendText(MAPPER.createObjectNode().put("type", "roll").put("kind", "dice").put("actorId", "chaos-v2")
                    .put("expression", "2d10").put("source", "damage,magicdamage,featureAction:card:Unleash Chaos:damage").toString(), true).join();
            JsonNode damage = inbox.next("roll");
            assertEquals("2d10", damage.path("expression").asText());
            assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "chaos-v2")).path("resources").path("chaos").asInt());
        } finally { ws.abort(); }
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
        JsonNode catalog = v1 ? V1Catalogs.catalog(file) : LiveCatalogs.read(catalogs, file);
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
                    for (JsonNode card : LiveCatalogs.read(catalogs, file).path("entries"))
                        if (id.equals(card.path("id").asText())) sheet.withArray("loadout").add(((ObjectNode) card.deepCopy()).set("automation", automation));
                } else {
                    String name = null;
                    for (JsonNode entry : LiveCatalogs.read(catalogs, file).path("entries"))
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

    /**
     * Task Z2: the rest request of the live v2 Recovery and Armorer: the rest's own changes (Recovery's Hope) are on its sheet, and
     * its operations on the other characters (the browser's `result.allies`: Armorer's repair, Recovery's effect) as the rest run
     * recorded them from the host-linked copies.
     */
    private ObjectNode z2RestRequest(ObjectNode before, int allyArmorRead) {
        ObjectNode body = MAPPER.createObjectNode().put("actorId", "resting");
        ObjectNode rest = body.putObject("rest").put("kind", "short").put("report", "Repair Armor.");
        ObjectNode next = before.deepCopy().put("shortRestsInRow", 1);
        next.withObject("/armorTrack").put("on", 0);
        next.withObject("/hope").put("on", before.path("hope").path("on").asInt() - 1);
        rest.set("sheet", next);
        rest.putArray("picks").addObject().put("move", "repair");
        ObjectNode options = rest.putObject("options");
        options.putObject("passives").put("recovery|rest-ally", true);
        options.putObject("targets").putArray("recovery|rest-ally").add("rest-ally");
        var allies = rest.putObject("result").putArray("allies");
        ObjectNode armorer = allies.addObject().put("source", "armorer").put("kind", "card").put("name", "Armorer")
                .put("rule", "rest-modifier-0").put("label", "Rest move benefit");
        ObjectNode repair = armorer.putArray("operations").addObject().put("type", "change");
        repair.putObject("resource").putObject("resource").put("actor", "rest-ally").put("track", "armor");
        repair.put("operation", "clear").put("requested", 1).put("amount", Math.min(1, allyArmorRead))
                .put("before", allyArmorRead).put("after", allyArmorRead - Math.min(1, allyArmorRead));
        ObjectNode recovery = allies.addObject().put("source", "recovery").put("kind", "card").put("name", "Recovery")
                .put("rule", "rest-ally").put("label", "Spend 1 Hope: allow an ally one long-rest move");
        ObjectNode grant = recovery.putArray("operations").addObject().put("type", "applyEffect").put("holder", "rest-ally")
                .put("id", "recovery-effect").put("source", "recovery");
        ObjectNode effect = grant.putObject("effect").put("key", "Recovery").put("name", "Recovery").put("kind", "buff")
                .put("duration", "rest").put("stacking", "replaceSource");
        ObjectNode rule = effect.putObject("automation").putArray("rules").addObject().put("id", "rest-config");
        rule.putObject("trigger").put("type", "passive");
        rule.putArray("steps").addObject().put("type", "restConfig").put("longMovesInShort", true);
        grant.putObject("params");
        return body;
    }

    @Test
    void boneValorRestPaysRecoveryOnceRepairsNamedAlliesAndRejectsDuplicateCommit() throws Exception {
        // Task Z2: Recovery and Armorer are v2 now; their rest request carries the operations on the ally (the v1 form of this test,
        // whose host computed them from the v1 cards, is restated by the expectations: v1 left the same tracks and effect).
        campaign.getActors().add(Campaign.Actor.builder().id("resting").name("Resting").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("rest-ally").name("Repaired Ally").ownerId(playerId()).build());
        ObjectNode before = bloodSheet("recovery", "armorer");
        for (JsonNode card : before.path("loadout")) {
            assertTrue(card.path("automation").has("rules"), card.path("name").asText() + " is v2");
            ((ObjectNode) card).put("instanceId", card.path("id").asText());
        }
        before.putObject("description").put("Notes", "r".repeat(70_000));
        before.putObject("armorTrack").put("on", 3).put("slots", 6);
        store.saveSheet(campaign.getId(), "resting", before.toString());
        ObjectNode ally = bloodSheet();
        ally.putObject("armorTrack").put("on", 2).put("slots", 6);
        store.saveSheet(campaign.getId(), "rest-ally", ally.toString());
        String cookie = cookie();
        // A change staged from a stale copy of the ally (it read 3 marked Armor Slots) is refused, and nothing changes.
        var stale = featureHttp(cookie, z2RestRequest(before, 3));
        assertEquals(409, stale.statusCode(), stale.body());
        assertEquals(before, MAPPER.readTree(store.loadSheet(campaign.getId(), "resting")));
        assertEquals(ally, MAPPER.readTree(store.loadSheet(campaign.getId(), "rest-ally")));
        // An operation a rule does not declare (a non-rest rule, the resting character itself) is refused.
        ObjectNode undeclared = z2RestRequest(before, 2);
        ((ObjectNode) undeclared.path("rest").path("result").path("allies").get(0)).put("rule", "conditionalModifiers-0");
        assertEquals(403, featureHttp(cookie, undeclared).statusCode());
        ObjectNode self = z2RestRequest(before, 2);
        ((ObjectNode) self.path("rest").path("result").path("allies").get(1).path("operations").get(0)).put("holder", "resting");
        assertEquals(400, featureHttp(cookie, self).statusCode());
        ObjectNode body = z2RestRequest(before, 2);
        var response = featureHttp(cookie, body);
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(5, MAPPER.readTree(store.loadSheet(campaign.getId(), "resting")).path("hope").path("on").asInt());
        JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "rest-ally"));
        assertEquals(1, saved.path("armorTrack").path("on").asInt());
        JsonNode granted = saved.path("effects").path(0);
        assertEquals("Recovery", granted.path("name").asText());
        assertEquals("rest", granted.path("until").asText());
        assertEquals("resting", granted.path("sourceActorId").asText());
        // The ally's next short rest may take one long-rest move (the host's rest check reads the held effect's declaration).
        assertTrue(BoneValorRules.longMovesInShort(granted.path("automation")));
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

    /**
     * Task Z5: the resting character's own Repair move that asks for more Armor Slots than are marked gains Reservoir Plate's Hope once
     * (the browser's rest applies the armor's rule, `armorOverflowHope`), and the host's rest check accepts that Hope from the live v2
     * armor.cleared rule as it accepted it from v1's overflowHope; it adds nothing of its own.
     */
    @Test
    void restRepairGainsLiveV2ReservoirPlateHopeOnceLikeV1() throws Exception {
        // Task M3: only the live v2 armor (a v1 armor's overflowHope is no longer read).
        for (Path folder : List.of(LIVE)) {
            String actorId = "reservoir-rest-" + (folder == LIVE ? "v2" : "v1");
            campaign.getActors().add(Campaign.Actor.builder().id(actorId).name("Plated").ownerId(playerId()).build());
            ObjectNode before = witchHostSheet();
            ObjectNode armor = before.putObject("activeArmor").put("name", "Reservoir Plate").put("score", 3).put("instanceId", "armor-reservoir");
            for (JsonNode entry : LiveCatalogs.read(folder, "armor").path("entries"))
                if ("reservoir-plate".equals(entry.path("id").asText())) {
                    armor.set("feature", entry.path("feature").deepCopy());
                    armor.set("automation", entry.path("automation").deepCopy());
                }
            assertEquals(folder == LIVE, armor.path("automation").has("rules"));
            before.putObject("armorTrack").put("on", 1).put("slots", 3);
            before.withObject("/hope").put("on", 2).put("slots", 6);
            store.saveSheet(campaign.getId(), actorId, before.toString());
            // Repair asked for 4 slots with 1 marked: the browser cleared it and gained the armor's 1 Hope (no Prepare).
            ObjectNode next = before.deepCopy().put("shortRestsInRow", before.path("shortRestsInRow").asInt() + 1);
            next.withObject("/armorTrack").put("on", 0);
            next.withObject("/hope").put("on", 3);
            ObjectNode body = MAPPER.createObjectNode().put("actorId", actorId);
            ObjectNode rest = body.putObject("rest").put("kind", "short").put("report", "Short rest.");
            rest.set("sheet", next);
            rest.putArray("picks").addObject().put("move", "repair");
            rest.putObject("options");
            if (guardedCookie == null) guardedCookie = cookie();
            var response = featureHttp(guardedCookie, body);
            assertEquals(200, response.statusCode(), folder + ": " + response.body());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), actorId));
            assertEquals(3, saved.path("hope").path("on").asInt(), folder.toString());
            assertEquals(0, saved.path("armorTrack").path("on").asInt(), folder.toString());
        }
        // A sheet without Overflowing keeps v1's Prepare bound.
        campaign.getActors().add(Campaign.Actor.builder().id("plain-rest").name("Plain").ownerId(playerId()).build());
        ObjectNode plain = witchHostSheet();
        plain.withObject("/hope").put("on", 2).put("slots", 6);
        store.saveSheet(campaign.getId(), "plain-rest", plain.toString());
        ObjectNode next = plain.deepCopy().put("shortRestsInRow", plain.path("shortRestsInRow").asInt() + 1);
        next.withObject("/hope").put("on", 3);
        ObjectNode body = MAPPER.createObjectNode().put("actorId", "plain-rest");
        ObjectNode rest = body.putObject("rest").put("kind", "short").put("report", "Short rest.");
        rest.set("sheet", next);
        rest.putArray("picks").addObject().put("move", "repair");
        rest.putObject("options");
        assertEquals(400, featureHttp(guardedCookie, body).statusCode());
    }

    private JsonNode rewardDamage(String actorId, Path folder, String riseId, String effectOptionId) throws Exception {
        return rewardDamage(actorId, folder, riseId, effectOptionId, 3);
    }

    private JsonNode rewardDamage(String actorId, Path folder, String riseId, String effectOptionId, int valorCards) throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id(actorId).name("Touched").ownerId(playerId()).build());
        ObjectNode before = witchHostSheet();
        before.putArray("features");
        var cards = before.putArray("loadout");
        for (JsonNode card : LiveCatalogs.read(folder, "domain-cards").path("entries"))
            if (List.of("rise-up", "blood-touched", "valor-touched").contains(card.path("id").asText()))
                cards.add(((ObjectNode) card.deepCopy()).put("instanceId", "card-" + card.path("id").asText()));
        for (int i = 1; i <= 3; i++) cards.addObject().put("name", "Blood card " + i).put("domain", "Blood");
        for (int i = 1; i <= valorCards; i++) cards.addObject().put("name", "Valor card " + i).put("domain", "Valor");
        // Task Z4: Reservoir Plate's Overflowing as the folder holds it (v1 overflowHope, or the live v2 armor.cleared rule).
        ObjectNode armor = before.putObject("activeArmor").put("name", "Reservoir Plate").put("score", 3).put("instanceId", "armor-reservoir");
        for (JsonNode entry : LiveCatalogs.read(folder, "armor").path("entries"))
            if ("reservoir-plate".equals(entry.path("id").asText())) {
                armor.set("feature", entry.path("feature").deepCopy());
                armor.set("automation", entry.path("automation").deepCopy());
            }
        assertTrue(armor.has("automation"));
        before.putObject("armorTrack").put("on", 0).put("slots", 3);
        before.withObject("/stress").put("on", 3);
        before.withObject("/hope").put("on", 2).put("slots", 6);
        // The held Soulweave Cloak effect (its passive physical resistance), as the item's action applies it in each version.
        JsonNode cloak = null;
        for (JsonNode item : LiveCatalogs.read(folder, "items").path("entries"))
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
        for (JsonNode entry : LiveCatalogs.read(LIVE, "classes").path("entries"))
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
                    "consequence":"Arcs on with {result} damage.","as":"left","unavailable":"Chain Lightning: no dice are left to remove"}]}]}""")));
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

    // The v1 Witch host grants (witchGrant markers, endOnMarkedHp) were retired with WitchEffects (task M2c); their v2 forms are
    // checked by LinkedGrantsTest, Z1HostTest and HostEffectLifecycleTest.

    private ObjectNode warriorSheet(String subclass) throws Exception {
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.put("className", "Warrior").put("subclass", "Call of the " + subclass).put("level", 5);
        sheet.putObject("proficiency").put("on", 3).put("slots", 6);
        sheet.putArray("effects");
        var features = sheet.putArray("features");
        for (JsonNode entry : LiveCatalogs.read(compendiumDir, "classes").path("entries"))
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

    private ObjectNode bardSheet(String subclass) throws Exception {
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.put("className", "Bard").put("subclass", subclass).put("level", 5);
        sheet.putArray("effects");
        var features = sheet.putArray("features");
        for (JsonNode entry : LiveCatalogs.read(compendiumDir, "classes").path("entries")) {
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
        for (JsonNode entry : LiveCatalogs.read(compendiumDir, "classes").path("entries")) {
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
        for (JsonNode entry : LiveCatalogs.read(compendiumDir, "classes").path("entries")) {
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
        for (JsonNode entry : LiveCatalogs.read(compendiumDir, "classes").path("entries")) {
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

    private ObjectNode sorcererSheet() throws Exception {
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.put("className", "Sorcerer").put("subclass", "Primal Origin");
        sheet.putArray("effects");
        var features = sheet.putArray("features");
        for (JsonNode entry : LiveCatalogs.read(compendiumDir, "classes").path("entries")) {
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
    void sacredResonanceDoublesMatchingBonusDiceAndKeepsBreakdownConsistent() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            assertTrue(inbox.next("hello").path("seraphAutomation").asBoolean());
            ObjectNode msg = MAPPER.createObjectNode().put("type", "roll").put("expression", "2d1+1d1+9+0").put("source", "damage");
            msg.putObject("damageRules").put("matchingDice", true);
            var contributions = msg.putArray("contributions");
            contributions.addObject().put("label", "Weapon").put("expression", "2d1");
            contributions.addObject().put("label", "Bonus dice").put("expression", "1d1");
            contributions.addObject().put("label", "Flat modifier").put("expression", "9");
            // Task TX3b: the matching-dice option's own contribution is marked; the bonus shows under its label.
            ObjectNode anchor = contributions.addObject().put("label", "Sacred Resonance").put("expression", "0").put("matchingDice", true);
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
            anchor.put("label", "Divine Wielder - Sacred Resonance");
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
            contributions.addObject().put("label", "Divine Wielder - Sacred Resonance").put("expression", "0").put("matchingDice", true);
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

    /**
     * Task Z3: the die effect the live v2 Prayer Dice roll applies for one kept die, as its applyEffect operation carries it: the
     * definition without bindings, its name and rule labels and descriptions filled from them (runtime.ts fillBoundTexts).
     */
    private static ObjectNode prayerDie(ObjectNode sheet, int n, int value) {
        ObjectNode effect = liveV2EffectInstance(sheet, "Prayer Dice", "Prayer Dice", "unused");
        assertTrue(effect.path("bindings").isObject(), "the die effect binds its position and face");
        effect.remove(List.of("bindings", "id", "source"));
        effect.set("duration", effect.remove("until"));
        java.util.function.UnaryOperator<String> fill = text -> text.replace("{n}", String.valueOf(n)).replace("{value}", String.valueOf(value));
        effect.put("name", fill.apply(effect.path("name").asText()));
        for (JsonNode rule : effect.path("automation").path("rules"))
            for (String field : List.of("label", "description"))
                if (rule.has(field)) ((ObjectNode) rule).put(field, fill.apply(rule.path(field).asText()));
        return effect;
    }

    private ObjectNode prayerBatch(String rule, String key, String kind, String name) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "seraph").put("rule", rule).put("label", name);
        request.putObject("source").put("key", key).put("name", name);
        request.putObject("sources").putObject(key).putNull("expected").put("kind", kind).put("name", name);
        request.putArray("operations");
        return request;
    }

    /**
     * Task Z3: the live Seraph class entry is v2. Rolling Prayer Dice commits its session use and one die effect per kept die through the
     * batch (a second roll in the session is refused); the Seraph spends a die on an ally's roll through the die's own after-roll rule
     * (audience any), which adds its face to the roll and ends only that die (removeEffect self); another die is spent for Hope through
     * the die's own action; a new session ends the dice and resets the use, as v1. The v1 /api/feature test above stays pinned to v1.
     */
    @Test
    void liveV2PrayerDiceRollSpendOnAnAllysRollHopeAndSessionEnd() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("seraph").name("Seraph").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId(playerId()).build());
        ObjectNode sheet = seraphSheet("Divine Wielder");
        rd3SetInstance(sheet, "features", "Prayer Dice", "prayer");
        sheet.putObject("hope").put("slots", 6).put("on", 3);
        store.saveSheet(campaign.getId(), "seraph", sheet.toString());
        store.saveSheet(campaign.getId(), "ally", communitySheet("Seaborne").toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            ObjectNode roll = prayerBatch("action-roll", "prayer", "feature", "Prayer Dice");
            roll.withArray("operations").addObject().put("type", "use").put("source", "prayer").put("counter", "source")
                    .put("used", 1).put("max", 1).put("per", "session");
            int[][] dice = {{1, 4}, {2, 2}};
            // The run's plain roll of the pool (the roll step's operation, as the browser sends it).
            ObjectNode rolledDice = roll.withArray("operations").addObject().put("type", "roll").putObject("roll").putObject("roll");
            rolledDice.put("kind", "plain").putArray("tags");
            for (String field : List.of("weapon", "magic", "ownWeapon", "hasDuality", "critical", "successKnown", "success")) rolledDice.put(field, false);
            for (String field : List.of("weaponName", "weaponRange", "damageSource", "spellCard", "spellDomain", "outcome")) rolledDice.put(field, "");
            rolledDice.put("total", 6).put("hope", 0).put("fear", 0).put("difficulty", 0);
            for (int[] die : dice)
                rolledDice.withArray("dice").addObject().put("face", die[1]).put("sides", 4).put("kept", true).put("source", "Prayer Dice").put("pool", "dice");
            for (int[] die : dice) {
                ObjectNode apply = roll.withArray("operations").addObject().put("type", "applyEffect").put("holder", "seraph")
                        .put("id", "die-" + die[0]).put("source", "prayer");
                apply.set("effect", prayerDie(sheet, die[0], die[1]));
                apply.putObject("params").put("n", die[0]).put("value", die[1]);
            }
            var rolled = automationBatchHttp(cookie, roll);
            assertEquals(200, rolled.statusCode(), rolled.body());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "seraph"));
            assertEquals(List.of("Prayer Dice 1 (4)", "Prayer Dice 2 (2)"),
                    java.util.stream.StreamSupport.stream(saved.path("effects").spliterator(), false).map(e -> e.path("name").asText()).toList());
            assertEquals("session", saved.path("effects").path(0).path("until").asText());
            assertEquals("Prayer Dice", saved.path("effects").path(0).path("source").asText());
            assertEquals(4, saved.path("effects").path(0).path("params").path("value").asInt());
            assertEquals(1, saved.path("automationState").path("sources").path("prayer").path("counters").path("source").path("used").asInt());
            // The pool rolls once per session (v1: uses {max: 1, per: session}).
            ObjectNode again = prayerBatch("action-roll", "prayer", "feature", "Prayer Dice");
            again.withArray("operations").addObject().put("type", "use").put("source", "prayer").put("counter", "source")
                    .put("used", 2).put("max", 1).put("per", "session");
            assertEquals(409, automationBatchHttp(cookie, again).statusCode());

            // The ally rolls; the Seraph spends die 1 on it (v1: the die's trigger adds 4 and ends that die only).
            ws.sendText("{\"type\":\"roll\",\"expression\":\"1d1\",\"actorId\":\"ally\"}", true).join();
            JsonNode allyRoll = inbox.next("roll");
            ObjectNode spend = prayerBatch("trigger-spend", "effect:die-1", "effect", "Prayer Dice 1 (4)");
            spend.withArray("operations").addObject().put("type", "removeEffect").put("holder", "seraph").put("id", "die-1")
                    .put("key", "Prayer Dice").put("reason", "removed");
            spend.withArray("operations").addObject().put("type", "rollModifier").put("source", "effect:die-1").put("value", 4);
            ObjectNode reference = spend.putObject("roll").put("id", allyRoll.path("id").asLong()).put("ts", allyRoll.path("ts").asLong());
            reference.set("rolls", allyRoll.path("rolls").deepCopy());
            reference.set("total", allyRoll.path("total").deepCopy());
            var spent = automationBatchHttp(cookie, spend);
            assertEquals(200, spent.statusCode(), spent.body());
            assertEquals(5, inbox.next("rollUpdate").path("total").asInt());
            saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "seraph"));
            assertEquals(1, saved.path("effects").size());
            assertEquals("die-2", saved.path("effects").path(0).path("id").asText());
            // The die is gone: spending it again changes nothing.
            var twice = automationBatchHttp(cookie, spend);
            assertTrue(twice.statusCode() >= 400, twice.body());
            assertEquals(saved, MAPPER.readTree(store.loadSheet(campaign.getId(), "seraph")));
            // A die's rule cannot make a change of the roll it does not declare.
            ObjectNode forged = prayerBatch("trigger-spend", "effect:die-2", "effect", "Prayer Dice 2 (2)");
            forged.withArray("operations").addObject().put("type", "dualityDice").put("source", "effect:die-2").put("operation", "reroll").put("die", "hope");
            forged.set("roll", reference.deepCopy());
            assertTrue(automationBatchHttp(cookie, forged).statusCode() >= 400);

            // Die 2 is spent for Hope through its own action (v1: gain the face, capped by the Hope slots, and end the die).
            ObjectNode hope = prayerBatch("action-hope", "effect:die-2", "effect", "Prayer Dice 2 (2)");
            hope.withArray("operations").addObject().put("type", "removeEffect").put("holder", "seraph").put("id", "die-2")
                    .put("key", "Prayer Dice").put("reason", "removed");
            ObjectNode change = hope.withArray("operations").addObject().put("type", "change");
            change.putObject("resource").putObject("resource").put("actor", "seraph").put("track", "hope");
            change.put("operation", "gain").put("requested", 2).put("amount", 2).put("before", 3).put("after", 5);
            var gained = automationBatchHttp(cookie, hope);
            assertEquals(200, gained.statusCode(), gained.body());
            saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "seraph"));
            assertEquals(5, saved.path("hope").path("on").asInt());
            assertEquals(0, saved.path("effects").size());

            // A new session ends held dice (duration session) and resets the session use, as v1.
            ObjectNode held = (ObjectNode) saved.deepCopy();
            ObjectNode die = prayerDie(sheet, 1, 3);
            die.set("until", die.remove("duration"));
            die.put("id", "die-3").put("source", "Prayer Dice").put("sourceKey", "prayer").put("sourceActorId", "seraph");
            die.putObject("params").put("n", 1).put("value", 3);
            held.withArray("effects").add(die);
            store.saveSheet(campaign.getId(), "seraph", held.toString());
            assertNull(server.newSession());
            saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "seraph"));
            assertEquals(0, saved.path("effects").size());
            assertFalse(saved.path("automationState").path("sources").path("prayer").path("counters").has("source"));
        } finally { ws.abort(); }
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

    // ---- Task RD3: the live v2 counterparts of the six tests pinned to v1 (Tide, Teleport, Fane, Homet, Runic Lock, Slayer) ----

    /** A posted duality roll of the actor with the given source tags whose dice satisfy {@code wanted} (hope, fear or equal), tried up to 80 times. */
    private JsonNode rd3Roll(WebSocket ws, Inbox inbox, String actorId, String source, String wanted) throws Exception {
        for (int i = 0; i < 80; i++) {
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12+2\",\"source\":\"" + source + "\",\"actorId\":\""
                    + actorId + "\",\"contributions\":[{\"label\":\"Hope\",\"expression\":\"1d12\"},{\"label\":\"Fear\",\"expression\":\"1d12\"},"
                    + "{\"label\":\"Modifier\",\"expression\":\"2\"}]}", true).join();
            JsonNode candidate = inbox.next("roll");
            int hope = candidate.path("rolls").path(0).asInt(), fear = candidate.path("rolls").path(1).asInt();
            if ("any".equals(wanted) || "hope".equals(wanted) && hope > fear || "fear".equals(wanted) && fear > hope || "equal".equals(wanted) && hope == fear)
                return candidate;
        }
        throw new AssertionError("No " + wanted + " roll in 80 tries.");
    }

    private ObjectNode rd3Batch(String actorId, String rule, String key, String kind, String name, JsonNode roll) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", actorId).put("rule", rule).put("label", name);
        request.putObject("source").put("key", key).put("name", name);
        request.putObject("sources").putObject(key).putNull("expected").put("kind", kind).put("name", name);
        request.putArray("operations");
        ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
        reference.set("rolls", roll.path("rolls").deepCopy());
        if (roll.has("total")) reference.set("total", roll.path("total").deepCopy());
        return request;
    }

    private void rd3Pool(ObjectNode request, String key, String actorId, String pool, int before, int amount) {
        ObjectNode change = request.withArray("operations").addObject().put("type", "change");
        change.putObject("resource").putObject("resource").put("actor", actorId).put("pool", pool);
        change.put("operation", "gain").put("requested", amount).put("amount", amount).put("before", before).put("after", before + amount);
    }

    private ObjectNode rd3UseBatch(String actorId, String key, String kind, String name, JsonNode roll, String per) {
        ObjectNode request = rd3Batch(actorId, "rest-use", key, kind, name, roll);
        request.withArray("operations").addObject().put("type", "use").put("source", key).put("counter", "source")
                .put("used", 1).put("max", 1).put("per", per);
        return request;
    }

    private void rd3SetInstance(ObjectNode sheet, String list, String name, String instanceId) {
        for (JsonNode row : sheet.path(list)) if (name.equals(row.path("name").asText())) ((ObjectNode) row).put("instanceId", instanceId);
    }

    private ObjectNode rd3SlayerClaim(JsonNode roll, int before) {
        ObjectNode claim = rd3Batch("reward-actor", "hope-reward-pool", "slayer", "feature", "Slayer", roll);
        claim.withArray("operations").addObject().put("type", "rollReward").put("source", "slayer").put("instead", true);
        rd3Pool(claim, "slayer", "reward-actor", "slayer-dice", before, 1);
        return claim;
    }

    /**
     * Task RD3: the live v2 Slayer foundation: the roll's reward is the alternative claim (rule hope-reward-pool) that adds a Slayer
     * Die instead of Hope and closes the claim; unspent dice become Hope (capped) only at a new session, never at a scene end, and are
     * cleared once (the v1 test slayerRewardIsExclusiveRejectsReactionsAndConvertsUnspentDiceOnNewSessionOnly pins v1's /api/roll-reward).
     */
    @Test
    void v2SlayerRewardIsExclusiveAndUnspentDiceBecomeHopeOnNewSessionOnly() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Warrior").ownerId(playerId()).build());
        ObjectNode sheet = warriorSheet("Slayer");
        for (JsonNode feature : sheet.path("features"))
            if ("Slayer".equals(feature.path("name").asText())) assertTrue(feature.path("automation").has("rules"), "the live Slayer feature is v2");
        sheet.put("name", "Warrior");
        sheet.putObject("proficiency").put("on", 3).put("total", 3).put("slots", 6);
        rd3SetInstance(sheet, "features", "Slayer", "slayer");
        sheet.withObject("/resources").put("slayer-dice", 1);
        sheet.withObject("/hope").put("on", 6);
        store.saveSheet(campaign.getId(), "reward-actor", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            JsonNode roll = rd3Roll(ws, inbox, "reward-actor", "action,attack", "hope");
            var response = automationBatchHttp(cookie, rd3SlayerClaim(roll, 1));
            assertEquals(200, response.statusCode(), response.body());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
            assertEquals(2, saved.path("resources").path("slayer-dice").asInt());
            assertEquals(6, saved.path("hope").path("on").asInt());
            // One claim per roll: neither the Hope claim nor a second Slayer Die.
            assertEquals(400, rewardHttp(cookie, "reward-actor", roll).statusCode());
            assertTrue(List.of(400, 409).contains(automationBatchHttp(cookie, rd3SlayerClaim(roll, 2)).statusCode()));
            // A reaction roll, a critical and a roll with Fear are refused by the claim's own host checks.
            for (String[] other : new String[][] {{"reaction,action", "hope"}, {"action", "equal"}, {"action", "fear"}}) {
                JsonNode refusedRoll = rd3Roll(ws, inbox, "reward-actor", other[0], other[1]);
                assertTrue(List.of(400, 403).contains(automationBatchHttp(cookie, rd3SlayerClaim(refusedRoll, 2)).statusCode()), other[0] + " " + other[1]);
            }
        } finally { ws.abort(); }
        ObjectNode stored = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        assertEquals(2, stored.path("resources").path("slayer-dice").asInt());
        stored.withObject("/hope").put("on", 3);
        store.saveSheet(campaign.getId(), "reward-actor", stored.toString());
        assertNull(server.endScene());
        assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("resources").path("slayer-dice").asInt());
        assertNull(server.newSession());
        JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        assertEquals(0, saved.path("resources").path("slayer-dice").asInt());
        assertEquals(5, saved.path("hope").path("on").asInt());
        assertNull(server.newSession());
        assertEquals(5, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("hope").path("on").asInt());
    }

    /** Task RD3: the live v2 Seaborne: Tide is gained on a Fear roll up to the level, and cleared at a new session only. */
    @Test
    void v2TideIsGainedUpToTheLevelAndClearedAtANewSessionOnly() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Sailor").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        assertTrue(sheet.path("heritage").get(0).path("automation").has("rules"), "the live Seaborne feature is v2");
        sheet.put("name", "Sailor");
        sheet.putObject("proficiency").put("on", 3).put("total", 3).put("slots", 6);
        rd3SetInstance(sheet, "heritage", "Know the Tide", "tide");
        sheet.withObject("/resources").put("tide", 2);
        store.saveSheet(campaign.getId(), "reward-actor", sheet.toString());
        String cookie = cookie();
        assertNull(server.endScene());
        assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("resources").path("tide").asInt());
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            JsonNode roll = rd3Roll(ws, inbox, "reward-actor", "action", "fear");
            ObjectNode gain = rd3Batch("reward-actor", "trigger-gain", "tide", "heritage", "Know the Tide", roll);
            rd3Pool(gain, "tide", "reward-actor", "tide", 2, 1);
            var response = automationBatchHttp(cookie, gain);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("resources").path("tide").asInt());
            // The pool holds at most the level (3): a further gain is refused.
            JsonNode more = rd3Roll(ws, inbox, "reward-actor", "action", "fear");
            ObjectNode over = rd3Batch("reward-actor", "trigger-gain", "tide", "heritage", "Know the Tide", more);
            rd3Pool(over, "tide", "reward-actor", "tide", 3, 1);
            assertTrue(automationBatchHttp(cookie, over).statusCode() >= 400);
            assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("resources").path("tide").asInt());
        } finally { ws.abort(); }
        assertNull(server.newSession());
        assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("resources").path("tide").asInt());
    }

    /** Task RD3: the live v2 Fane of the Wilds: a critical Sage spellcast gains a token (a claim, once per roll). */
    @Test
    void v2FaneGainsATokenOncePerCriticalSpellcastRoll() throws Exception {
        ObjectNode sheet = sageArcanaSheet("Fane of the Wilds");
        for (String list : List.of("loadout", "vault")) rd3SetInstance(sheet, list, "Fane of the Wilds", "fane");
        sheet.withObject("/resources").put("fane", 0);
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Sage").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "reward-actor", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            JsonNode roll = rd3Roll(ws, inbox, "reward-actor", "action,spellcast,card:Vicious Entangle", "equal");
            ObjectNode claim = rd3Batch("reward-actor", "trigger-crit", "fane", "card", "Fane of the Wilds", roll);
            rd3Pool(claim, "fane", "reward-actor", "fane", 0, 1);
            var response = automationBatchHttp(cookie, claim);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("resources").path("fane").asInt());
            assertTrue(automationBatchHttp(cookie, claim).statusCode() >= 400, "one claim per roll");
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("resources").path("fane").asInt());
        } finally { ws.abort(); }
    }

    /**
     * Task RD3: the live v2 Teleport, Pass Through (Book of Homet) and Runic Lock (Book of Vagras): the automatic rest-use rule's `use` of
     * the source's counter commits with its roll, is stored with its period, and cannot be spent twice (a stale or exhausted use is
     * refused). Which rolls spend it is the rule's condition, which the roll card checks (rd3-resets.test.ts against v1's host rule).
     */
    @Test
    void v2SpellcastRestUsesCommitThroughTheBatchAndCannotBeSpentTwice() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Caster").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.putArray("loadout");
        sheet.putArray("vault");
        for (String id : List.of("teleport", "book-of-homet", "book-of-vagras")) {
            JsonNode card = java.util.stream.StreamSupport.stream(
                    LiveCatalogs.read(compendiumDir, "domain-cards").path("entries").spliterator(), false)
                    .filter(item -> id.equals(item.path("id").asText())).findFirst().orElseThrow();
            ((ObjectNode) card).put("instanceId", id);
            sheet.withArray("loadout").add(card.deepCopy());
        }
        store.saveSheet(campaign.getId(), "reward-actor", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        record Case(String key, String kind, String name, String per) { }
        try {
            inbox.next("hello");
            for (Case spend : List.of(new Case("teleport", "card", "Teleport", "longRest"), new Case("book-of-homet/spell:Pass Through", "spell", "Pass Through", "rest"),
                    new Case("book-of-vagras/spell:Runic Lock", "spell", "Runic Lock", "rest"))) {
                JsonNode roll = rd3Roll(ws, inbox, "reward-actor", "action,spellcast,card:" + spend.name(), "any");
                ObjectNode use = rd3UseBatch("reward-actor", spend.key(), spend.kind(), spend.name(), roll, spend.per());
                var response = automationBatchHttp(cookie, use);
                assertEquals(200, response.statusCode(), spend.name() + ": " + response.body());
                JsonNode record = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("automationState").path("sources").path(spend.key());
                assertEquals(1, record.path("counters").path("source").path("used").asInt(), spend.name());
                assertEquals(spend.per(), record.path("counters").path("source").path("per").asText(), spend.name());
                // The same use again (now stale, and exhausted) is refused.
                ((ObjectNode) use.path("sources").path(spend.key())).set("expected", record);
                assertEquals(409, automationBatchHttp(cookie, use).statusCode(), spend.name());
                assertNull(server.endScene());
                assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("automationState").path("sources")
                        .path(spend.key()).path("counters").path("source").path("used").asInt(), spend.name() + " survives a scene end");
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
        // Task TX2b: the card's rules get their required texts, named by the card.
        card.set("automation", TestTexts.filled(automation, name));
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
        for (JsonNode entry : LiveCatalogs.read(catalogs, file).path("entries"))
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

    /**
     * Task TX4: the claim rule's own report line is restated from the report operation's template and values, so a reworded report
     * step still shows the Hope the caster really gained (the host no longer looks for "gained N Hope" in the text), and a report
     * whose text does not fill from its template is refused.
     */
    @Test
    void v2ShareTheBurdenRestatesARewordedClaimReportFromItsTemplate() throws Exception {
        String allyCookie = allyCookie("ally-player");
        String cookie = cookie();
        campaign.getActors().add(Campaign.Actor.builder().id("caster").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("ally-player").build());
        compendiumDir = null;
        JsonNode item = g3cFixture().path("cases").path(1);
        store.saveSheet(campaign.getId(), "caster", burdenCaster(item, true).toString());
        store.saveSheet(campaign.getId(), "ally", claimSheet(2, 3, 0).toString());
        assertEquals(200, automationBatchHttp(cookie, burdenInvitation()).statusCode());
        JsonNode report = lastInvitation();
        ObjectNode caster = (ObjectNode) savedSheet("caster");
        caster.withObject("/hope").put("on", 0);
        store.saveSheet(campaign.getId(), "caster", caster.toString());
        String reworded = "Ally passes 2 Stress over; Caster takes +1 Hoffnung in return.";
        java.util.function.UnaryOperator<ObjectNode> reword = batch -> {
            for (JsonNode op : batch.path("operations"))
                if ("report".equals(op.path("type").asText()))
                    ((ObjectNode) op).put("text", reworded).put("template", "{from} passes {amount} Stress over; {to} takes +{hope} Hoffnung in return.");
            ArrayNode lines = (ArrayNode) batch.path("reports").path(0).path("lines");
            for (int i = 0; i < lines.size(); i++) if (lines.get(i).asText().startsWith("Transferred")) lines.set(i, MAPPER.getNodeFactory().textNode(reworded));
            return batch;
        };
        ObjectNode mismatched = reword.apply(burdenClaim(item, report, "ally"));
        for (JsonNode op : mismatched.path("operations"))
            if ("report".equals(op.path("type").asText())) ((ObjectNode) op).put("text", "Something else entirely.");
        assertEquals(400, automationBatchHttp(allyCookie, mismatched).statusCode());
        var applied = automationBatchHttp(allyCookie, reword.apply(burdenClaim(item, report, "ally")));
        assertEquals(200, applied.statusCode(), applied.body());
        assertEquals(2, savedSheet("caster").path("hope").path("on").asInt());
        JsonNode said = dmMessages.stream().filter(m -> m.path("text").asText().contains("passes 2 Stress")).reduce((a, b) -> b).orElseThrow();
        assertTrue(said.path("text").asText().contains("Caster takes +2 Hoffnung in return."), said.path("text").asText());
        assertFalse(said.path("text").asText().contains("+1 Hoffnung"), said.path("text").asText());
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
                LiveCatalogs.read(compendiumDir, "transformations").path("entries").spliterator(), false)
                .filter(item -> name.equals(item.path("name").asText())).findFirst().orElseThrow();
        sheet.put("transformation", name);
        sheet.set("heritage", entry.path("features").deepCopy());
        for (JsonNode feature : sheet.path("heritage")) ((ObjectNode) feature).put("source", "Transformation - " + name);
        sheet.putArray("effects");
        return sheet;
    }

    private JsonNode deathEntry(String file, String name) throws Exception {
        for (JsonNode entry : LiveCatalogs.read(compendiumDir, file).path("entries"))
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
        for (JsonNode entry : LiveCatalogs.read(V1Catalogs.directory(), "domain-cards.json").path("entries"))
            if ("battle-hardened".equals(entry.path("id").asText())) card = entry;
        for (JsonNode entry : LiveCatalogs.read(V1Catalogs.directory(), "armor.json").path("entries"))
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
        JsonNode spectral = deathFeature(LiveCatalogs.read(compendiumDir, "classes"), "Spectral Form");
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

    private String closeKnitReport(ObjectNode texts) throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("source").name("Giver").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("target").name("Ally").ownerId(playerId()).build());
        ObjectNode source = communitySheet("Hearthborne");
        ObjectNode target = source.deepCopy();
        ((ObjectNode) target.path("hope")).put("on", 1);
        store.saveSheet(campaign.getId(), "source", source.toString());
        store.saveSheet(campaign.getId(), "target", target.toString());
        if (texts != null) {
            ObjectNode catalog = (ObjectNode) LiveCatalogs.read(catalogs, "communities.json");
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

    /**
     * Task Z2: the v2 counterpart of the pinned v1 Safe Haven test: the live card's cast (the action its rest choice's restConfig cast
     * names, which the rest dialog runs before the rest) commits through the batch: 2 Hope and the Safe Haven effect, whose automation
     * declares the extra move, with the "Enter Safe Haven" invitation on the report; the rest then commits as any rest.
     */
    @Test
    void liveV2SafeHavenCastCommitsThroughTheBatchAndItsEffectGivesTheRestAnExtraMove() throws Exception {
        ObjectNode caster = communitySheet("Seaborne");
        JsonNode card = null;
        for (JsonNode entry : LiveCatalogs.read(compendiumDir, "domain-cards").path("entries"))
            if ("safe-haven".equals(entry.path("id").asText())) card = entry;
        assertNotNull(card);
        assertTrue(card.path("automation").has("rules"), "the live Safe Haven is v2");
        caster.withArray("loadout").add(((ObjectNode) card.deepCopy()).put("instanceId", "haven"));
        campaign.getActors().add(Campaign.Actor.builder().id("haven-caster").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("haven-target").name("Ally").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "haven-caster", caster.toString());
        store.saveSheet(campaign.getId(), "haven-target", communitySheet("Seaborne").toString());
        JsonNode effect = null;
        for (JsonNode rule : card.path("automation").path("rules"))
            if ("action-use".equals(rule.path("id").asText()))
                for (JsonNode step : rule.path("steps")) if ("applyEffect".equals(step.path("type").asText())) effect = step.path("effect");
        assertNotNull(effect);
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "haven-caster").put("rule", "action-use").put("label", "Safe Haven");
        request.putObject("source").put("key", "haven").put("name", "Safe Haven");
        request.putObject("sources").putObject("haven").putNull("expected").put("kind", "card").put("name", "Safe Haven");
        var operations = request.putArray("operations");
        ObjectNode spend = operations.addObject().put("type", "spend");
        spend.putObject("resource").putObject("resource").put("actor", "haven-caster").put("track", "hope");
        spend.put("amount", 2).put("before", 5).put("after", 3);
        ObjectNode apply = operations.addObject().put("type", "applyEffect").put("holder", "haven-caster").put("id", "haven-effect").put("source", "haven");
        apply.set("effect", effect.deepCopy());
        apply.putObject("params");
        operations.addObject().put("type", "report").put("source", "haven").put("text", "Summoned Safe Haven for 2 Hope.");
        ObjectNode report = request.putArray("reports").addObject().put("title", "Safe Haven");
        report.putArray("lines").add("spent 2 Hope").add("Summoned Safe Haven for 2 Hope.");
        report.putObject("invite").put("rule", "action-use").put("source", "haven");
        String cookie = cookie();
        var result = automationBatchHttp(cookie, request);
        assertEquals(200, result.statusCode(), result.body());
        JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "haven-caster"));
        assertEquals(3, saved.path("hope").path("on").asInt());
        JsonNode held = saved.path("effects").path(0);
        assertEquals("Safe Haven", held.path("name").asText());
        assertEquals("rest", held.path("until").asText());
        assertEquals(1, held.path("automation").path("rules").path(0).path("steps").path(0).path("extraMoves").asInt());
        ObjectNode invitation = (ObjectNode) dmMessages.stream().filter(m -> m.has("actionBenefits")).reduce((a, b) -> b).orElseThrow();
        assertTrue(invitation.path("actionBenefits").toString().contains("Enter Safe Haven"), invitation.toString());
        // The rest with the effect's extra move (three picks) commits; it is the rest that ends the effect.
        ObjectNode body = MAPPER.createObjectNode().put("actorId", "haven-caster");
        ObjectNode rest = body.putObject("rest").put("kind", "long").put("report", "Rested in the Safe Haven.");
        ObjectNode next = ((ObjectNode) saved.deepCopy()).put("shortRestsInRow", 0);
        next.putArray("effects");
        next.withObject("/hp").put("on", 0);
        next.withObject("/stress").put("on", 0);
        next.withObject("/armorTrack").put("on", 0);
        rest.set("sheet", next);
        var picks = rest.putArray("picks");
        for (String move : List.of("tend-all", "stress-all", "repair-all")) picks.addObject().put("move", move);
        var rested = featureHttp(cookie, body);
        assertEquals(200, rested.statusCode(), rested.body());
        assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "haven-caster")).path("effects").size());
    }

    /**
     * Task Z2: the live Cockerel Claw Tea's refreshUses through the batch: the v1 usage entries and the saved counters (legacy mirrors
     * included) of a short, any or long rest are cleared on every other source, other periods and the tea's own counters are kept, as
     * v1's runAction refreshes them; a rule without the step, or that declares another period, is refused (403).
     */
    @Test
    void liveV2CockerelClawTeaRefreshesTheOtherSourcesRestUsesThroughTheBatch() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("tea-drinker").name("Drinker").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        JsonNode tea = null;
        for (JsonNode entry : LiveCatalogs.read(compendiumDir, "consumables").path("entries"))
            if ("cockerel-claw-tea".equals(entry.path("id").asText())) tea = entry;
        assertNotNull(tea);
        assertTrue(tea.path("automation").has("rules"), "the live tea is v2");
        sheet.putArray("inventory").addObject().put("name", tea.path("name").asText()).put("type", "consumable").put("qty", 2)
                .put("instanceId", "tea").set("automation", tea.path("automation").deepCopy());
        ObjectNode usage = sheet.putObject("usage");
        usage.putObject("feat:A").put("used", 1).put("per", "shortRest");
        usage.putObject("feat:B").put("used", 1).put("per", "longRest");
        usage.putObject("feat:C").put("used", 1).put("per", "session");
        // The tea's own spent use (its legacy usage key) is not refreshed by its own action, as v1 skips the acting key.
        usage.putObject("item:Cockerel Claw Tea").put("used", 1).put("per", "shortRest");
        ObjectNode sources = sheet.putObject("automationState").put("version", 1).putObject("sources");
        ObjectNode own = sources.putObject("tea");
        own.putObject("source").put("kind", "item").put("name", tea.path("name").asText());
        own.putObject("counters").putObject("own").put("used", 1).put("per", "rest");
        store.saveSheet(campaign.getId(), "tea-drinker", sheet.toString());
        JsonNode stored = MAPPER.readTree(store.loadSheet(campaign.getId(), "tea-drinker"));
        java.util.function.Function<String, ObjectNode> batch = through -> {
            ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "tea-drinker").put("rule", "action-drink")
                    .put("label", "Drink: refresh features");
            request.putObject("source").put("key", "tea").put("name", "Cockerel Claw Tea");
            ObjectNode declaration = request.putObject("sources").putObject("tea");
            declaration.set("expected", stored.path("automationState").path("sources").path("tea").deepCopy());
            declaration.put("kind", "item").put("name", "Cockerel Claw Tea");
            var operations = request.putArray("operations");
            operations.addObject().put("type", "refreshUses").put("source", "tea").put("through", through).put("refreshed", 2);
            operations.addObject().put("type", "consumeItem").put("source", "tea").put("amount", 1).put("before", 2).put("after", 1);
            request.putArray("reports").addObject().put("title", "Cockerel Claw Tea").putArray("lines")
                    .add("refreshed 2 limited feature uses as if after a " + through + " rest");
            return request;
        };
        String cookie = cookie();
        assertEquals(403, automationBatchHttp(cookie, batch.apply("short")).statusCode());
        var result = automationBatchHttp(cookie, batch.apply("long"));
        assertEquals(200, result.statusCode(), result.body());
        JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "tea-drinker"));
        assertEquals(List.of("feat:C", "item:Cockerel Claw Tea"), dmmt.online.automation.Js.keys(saved.path("usage")));
        assertEquals(1, saved.path("automationState").path("sources").path("tea").path("counters").path("own").path("used").asInt());
        assertEquals(1, saved.path("inventory").path(0).path("qty").asInt());
    }

    /** Task Z2: the batch of the live v2 Oasis's rest.reported rule for die 0 of a rest report, rolled by the sheet to {@code rolled}. */
    private ObjectNode oasisRerollBatch(String actorId, JsonNode report, JsonNode expected, int previous, int rolled) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", actorId).put("rule", "rest-reroll")
                .put("label", "Reroll downtime die");
        request.putObject("source").put("key", "oasis").put("name", "Oasis");
        ObjectNode declaration = request.putObject("sources").putObject("oasis");
        declaration.set("expected", expected == null ? MAPPER.nullNode() : expected);
        declaration.put("kind", "heritage").put("name", "Oasis");
        var operations = request.putArray("operations");
        operations.addObject().put("type", "use").put("source", "oasis").put("counter", "source").put("used", 1).put("max", 1).put("per", "rest");
        ObjectNode reroll = operations.addObject().put("type", "rerollRestDie").put("source", "oasis");
        reroll.putObject("message").put("id", report.path("id").asLong()).put("ts", report.path("ts").asLong());
        reroll.put("die", 0).put("expression", "1d4+1").put("previous", previous).put("rolled", rolled).put("kept", Math.max(previous, rolled));
        request.putArray("reports").addObject().put("title", "Oasis - Reroll downtime die").putArray("lines");
        return request;
    }

    /**
     * Task Z2: the v2 counterpart of the v1 Oasis test below (pinned to the v1 catalog, which drives v1's feature endpoint): the live
     * Oasis's rest.reported rule rerolls a die of an ally's posted short-rest report through the batch. The sheet rolls the die; the
     * host keeps the higher value on the stored report and clears the ally's track by the improvement within the die's recovery, as
     * v1's host did, spends the use, and refuses a die already rerolled (409), a stale value (409) and a rule without the step (403).
     */
    @Test
    void liveV2OasisRerollsAnAlliesRestDieThroughTheBatchAndRefusesARerolledOrStaleDie() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("source").name("Dune").ownerId(playerId()).build());
        Campaign.Player bob = Campaign.Player.builder().name("Bob").passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build();
        campaign.getPlayers().add(bob);
        campaign.getActors().add(Campaign.Actor.builder().id("target").name("Ally").ownerId(bob.getId()).build());
        ObjectNode dune = communitySheet("Duneborne");
        assertTrue(dune.path("heritage").get(0).path("automation").has("rules"), "the live Oasis is v2");
        ((ObjectNode) dune.path("heritage").get(0)).put("instanceId", "oasis");
        store.saveSheet(campaign.getId(), "source", dune.toString());
        store.saveSheet(campaign.getId(), "target", communitySheet("Freeborne").toString());
        String cookie = cookie();
        Inbox sourceInbox = new Inbox();
        Inbox targetInbox = new Inbox();
        WebSocket ws = connect(cookie, sourceInbox);
        WebSocket targetWs = connect(playerCookie(bob), targetInbox);
        try {
            ObjectNode chat = MAPPER.createObjectNode().put("type", "chat").put("actorId", "target")
                    .put("text", "SHORT REST\nAlly\n• Tend to Wounds on self: clears 2 HP (1d4+1 = 2)");
            ArrayNode restDice = chat.putArray("restDice");
            ObjectNode restDie = restDice.addObject().put("line", 0).put("expression", "1d4+1").put("value", 2)
                    .put("resource", "hp").put("recovery", 4).put("cleared", 2);
            // Task TX4: the die's line as data; a die without it (or whose line it does not fill to) is not kept.
            restDie.putObject("text").put("template", "Tend to Wounds on self: clears {cleared} HP (1d4+1 = {roll})")
                    .putObject("values").put("roll", "2").put("cleared", "2");
            restDice.addObject().put("line", 0).put("expression", "1d4+1").put("value", 2);
            restDice.addObject().put("line", 0).put("expression", "1d4+1").put("value", 2).putObject("text")
                    .put("template", "Clear Stress: {roll}").putObject("values").put("roll", "2");
            targetWs.sendText(chat.toString(), true).join();
            JsonNode report = sourceInbox.next("chat");
            assertEquals(1, report.path("restDice").size(), report.toString());
            // A stale value (the report shows 2) and a rule without the step are refused, changing nothing.
            assertEquals(409, automationBatchHttp(cookie, oasisRerollBatch("source", report, null, 3, 4)).statusCode());
            ObjectNode foreign = oasisRerollBatch("source", report, null, 2, 4).put("rule", "limits");
            assertEquals(403, automationBatchHttp(cookie, foreign).statusCode());
            assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), "target")).path("hp").path("on").asInt());
            var result = automationBatchHttp(cookie, oasisRerollBatch("source", report, null, 2, 4));
            assertEquals(200, result.statusCode(), result.body());
            JsonNode updated = sourceInbox.next("chatUpdate").path("message");
            // v1's edit of the report line, the ally's HP and the action report lines.
            assertTrue(updated.path("text").asText().contains("2/4, kept 4"), updated.path("text").asText());
            assertTrue(updated.path("text").asText().contains("clears 4 HP"));
            assertTrue(updated.path("restDice").get(0).path("used").asBoolean());
            assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "target")).path("hp").path("on").asInt());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "source")).path("automationState").path("sources")
                    .path("oasis").path("counters").path("source").path("used").asInt());
            JsonNode action = sourceInbox.next("chat");
            assertTrue(action.path("text").asText().contains("Ally's downtime die"), action.path("text").asText());
            assertTrue(action.path("text").asText().contains("cleared 2 additional HP"));
            assertTrue(new CampaignStore(store.root()).historyTail(campaign.getId(), 3).contains(updated));
            // The rerolled die again (with the use refreshed) is refused.
            JsonNode record = MAPPER.readTree(store.loadSheet(campaign.getId(), "source")).path("automationState").path("sources").path("oasis");
            ObjectNode again = oasisRerollBatch("source", report, record, 4, 4);
            ((ObjectNode) again.path("operations").get(0)).put("used", 2).put("max", 2);
            assertEquals(409, automationBatchHttp(cookie, again).statusCode());
        } finally { ws.abort(); targetWs.abort(); }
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
        // Task TX2a: hosting (re)starts only with the catalog folder's shared texts file.
        java.nio.file.Files.copy(LiveCatalogs.LIVE.resolve(TextCatalog.FILE), compendiumDir.resolve(TextCatalog.FILE));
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
        // Task C1: the read converted items.json to the items folder; each entry is its own file.
        assertFalse(java.nio.file.Files.exists(file));
        Path torchFile = compendiumDir.resolve("items").resolve("torch.json");
        String unchanged = java.nio.file.Files.readString(torchFile);
        // Task CE3: the old append-only PUT is gone; copies are saved as new entries.
        assertEquals(404, http.send(HttpRequest.newBuilder(URI.create(url)).header("Authorization", "Bearer " + token)
                .PUT(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        var classes = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/dm/catalog/classes"))
                .header("Authorization", "Bearer " + token).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(404, classes.statusCode(), classes.body());
        ObjectNode copy = MAPPER.createObjectNode().put("id", "torch-custom").put("name", "Host torch (custom)")
                .put("text", "Brighter.").put("variantOf", "torch");
        ObjectNode request = MAPPER.createObjectNode().put("name", "Host torch (custom)");
        request.set("entry", copy);
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello"); inbox.next("snapshot"); inbox.next("roster");
            var appended = http.send(HttpRequest.newBuilder(URI.create(url + "/entries")).header("Authorization", "Bearer " + token)
                    .POST(HttpRequest.BodyPublishers.ofString(request.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, appended.statusCode(), appended.body());
            assertEquals("host-torch-custom", MAPPER.readTree(appended.body()).path("id").asText());
            assertEquals("catalogChanged", inbox.next("catalogChanged").path("type").asText());
            JsonNode disk = LiveCatalogs.read(compendiumDir, "items");
            assertEquals(document.path("entries").get(0), disk.path("entries").get(0));
            assertEquals(unchanged, java.nio.file.Files.readString(torchFile), "the copy is a new file; the base is not rewritten");
            assertEquals(disk.path("entries").get(1), MAPPER.readTree(compendiumDir.resolve("items").resolve("host-torch-custom.json").toFile()));
            assertEquals("torch", disk.path("entries").get(1).path("variantOf").asText());
            assertEquals(409, http.send(HttpRequest.newBuilder(URI.create(url + "/entries")).header("Authorization", "Bearer " + token)
                    .POST(HttpRequest.BodyPublishers.ofString(request.toString())).build(), HttpResponse.BodyHandlers.ofString()).statusCode());

            // Saving the sheet stores its catalog ID link, so a later direct rename stays attached.
            var linkedSheet = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/target"))
                    .header("Cookie", cookie).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, linkedSheet.statusCode(), linkedSheet.body());
            var link = saveDeathSheet(cookie, "target", (ObjectNode) MAPPER.readTree(linkedSheet.body()).path("sheet"));
            assertEquals(200, link.statusCode(), link.body());
            assertEquals("torch", MAPPER.readTree(store.loadSheet(campaign.getId(), "target"))
                    .path("inventory").get(0).path("catalog").path("id").asText());

            ObjectNode entry = (ObjectNode) disk.path("entries").get(0).deepCopy();
            entry.put("name", "Renamed torch").put("text", "New rules");
            entry.putObject("automation").putObject("uses").put("max", 2).put("per", "session");
            java.nio.file.Files.writeString(torchFile, entry.toPrettyString());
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

    private HttpResponse<String> dmEntryHttp(String method, String path, JsonNode body, String token, String cookie) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/dm/catalog/items/entries" + path));
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (cookie != null) request.header("Cookie", cookie);
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body.toString()));
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    /**
     * Task CE3: the hosting DM saves an entry in place (same id and file, revision-checked, validated, backed up) or as a new
     * entry under a unique name; every save broadcasts catalogChanged, and a character holding a linked copy follows the
     * overwritten entry as it follows a catalog update.
     */
    @Test
    void dmEntrySavesOverwriteInPlaceCreateNewEntriesAndLinkedCharactersFollow() throws Exception {
        String token = dmCompendiumData();
        Files.delete(compendiumDir.resolve("items.json"));
        Path items = Files.createDirectories(compendiumDir.resolve("items"));
        Files.writeString(items.resolve("_category.json"), "{\r\n \"format\": \"dmmap-daggerheart\",\r\n \"version\": 2,\r\n"
                + " \"category\": \"items\",\r\n \"label\": \"Items\",\r\n \"order\": [\r\n  \"torch\"\r\n ]\r\n}\r\n");
        String original = "{\r\n \"id\": \"torch\",\r\n \"name\": \"Host torch\",\r\n \"text\": \"Light.\"\r\n}\r\n";
        Files.writeString(items.resolve("torch.json"), original);
        server.publish(state("m1", 0), "m1/l1");
        ObjectNode savedSheet = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "target"));
        CompendiumEntries.add(savedSheet, "items", MAPPER.readTree(original));
        store.saveSheet(campaign.getId(), "target", savedSheet.toString());
        String cookie = cookie();
        ObjectNode edit = (ObjectNode) MAPPER.readTree(original);
        edit.put("name", "Bright torch").put("text", "Brighter.");

        // Hosting DM only: no token and a player cookie are refused, and nothing is written.
        for (String auth : new String[] {null, cookie}) {
            assertEquals(403, dmEntryHttp("GET", "/torch", null, null, auth).statusCode());
            assertEquals(403, dmEntryHttp("PUT", "/torch", MAPPER.createObjectNode().put("revision", "x").set("entry", edit), null, auth).statusCode());
            assertEquals(403, dmEntryHttp("POST", "", MAPPER.createObjectNode().put("name", "Other").set("entry", edit), null, auth).statusCode());
        }
        assertEquals(original, Files.readString(items.resolve("torch.json")));

        // The sheet is saved once, which stores its catalog link (the linked copy).
        var linkedSheet = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/target"))
                .header("Cookie", cookie).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, linkedSheet.statusCode(), linkedSheet.body());
        var link = saveDeathSheet(cookie, "target", (ObjectNode) MAPPER.readTree(linkedSheet.body()).path("sheet"));
        assertEquals(200, link.statusCode(), link.body());
        assertEquals("torch", MAPPER.readTree(store.loadSheet(campaign.getId(), "target")).path("inventory").get(0).path("catalog").path("id").asText());

        var read = dmEntryHttp("GET", "/torch", null, token, null);
        assertEquals(200, read.statusCode(), read.body());
        JsonNode opened = MAPPER.readTree(read.body());
        assertEquals("items/torch.json", opened.path("file").asText());
        assertEquals(CampaignStore.sha256(original.getBytes(java.nio.charset.StandardCharsets.UTF_8)), opened.path("revision").asText());
        assertEquals(MAPPER.readTree(original), opened.path("entry"));
        assertEquals(404, dmEntryHttp("GET", "/missing", null, token, null).statusCode());

        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello"); inbox.next("snapshot"); inbox.next("roster");
            ObjectNode save = MAPPER.createObjectNode().put("revision", opened.path("revision").asText());
            save.set("entry", edit);
            var saved = dmEntryHttp("PUT", "/torch", save, token, null);
            assertEquals(200, saved.statusCode(), saved.body());
            assertEquals("catalogChanged", inbox.next("catalogChanged").path("type").asText());
            JsonNode result = MAPPER.readTree(saved.body());
            assertEquals("torch", result.path("id").asText());
            assertEquals("items/torch.json", result.path("file").asText());
            String written = Files.readString(items.resolve("torch.json"));
            // The rename records the entry as it was (_editorOriginal), so sheets still using the old name follow it.
            assertEquals("{\r\n \"id\": \"torch\",\r\n \"name\": \"Bright torch\",\r\n \"text\": \"Brighter.\",\r\n"
                    + " \"_editorOriginal\": {\r\n  \"id\": \"torch\",\r\n  \"name\": \"Host torch\",\r\n  \"text\": \"Light.\"\r\n }\r\n}\r\n", written);
            assertEquals(CampaignStore.sha256(written.getBytes(java.nio.charset.StandardCharsets.UTF_8)), result.path("revision").asText());
            assertTrue(result.path("backup").asText().startsWith(".entry-backups/items/torch/"), saved.body());
            assertEquals(original, Files.readString(compendiumDir.resolve(result.path("backup").asText())), "the backup holds the replaced text");

            // The linked copy follows the overwritten entry on the next sheet read, as after a catalog update.
            var current = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/target"))
                    .header("Cookie", cookie).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, current.statusCode(), current.body());
            JsonNode row = MAPPER.readTree(current.body()).path("sheet").path("inventory").get(0);
            assertEquals("Bright torch", row.path("name").asText());
            assertEquals("Brighter.", row.path("note").asText());
            assertEquals("Keep me", MAPPER.readTree(current.body()).path("sheet").path("notes").asText());

            // A save that started from the old revision is refused; nothing changes.
            ObjectNode stale = save.deepCopy();
            ((ObjectNode) stale.get("entry")).put("text", "Lost update");
            var conflict = dmEntryHttp("PUT", "/torch", stale, token, null);
            assertEquals(409, conflict.statusCode(), conflict.body());
            assertTrue(MAPPER.readTree(conflict.body()).path("error").asText().contains("items/torch.json changed since you opened it"), conflict.body());
            assertEquals(written, Files.readString(items.resolve("torch.json")));

            String revision = result.path("revision").asText();
            ObjectNode renamed = MAPPER.createObjectNode().put("revision", revision);
            renamed.set("entry", edit.deepCopy().put("id", "other"));
            assertEquals(400, dmEntryHttp("PUT", "/torch", renamed, token, null).statusCode(), "Save keeps the id");
            ObjectNode broken = edit.deepCopy();
            broken.putObject("automation").putArray("rules").addObject().put("id", "r").putObject("trigger").put("type", "bogus");
            ObjectNode invalid = MAPPER.createObjectNode().put("revision", revision);
            invalid.set("entry", broken);
            var rejected = dmEntryHttp("PUT", "/torch", invalid, token, null);
            assertEquals(400, rejected.statusCode(), rejected.body());
            JsonNode diagnostics = MAPPER.readTree(rejected.body()).path("diagnostics");
            assertTrue(diagnostics.size() > 0, rejected.body());
            assertEquals("torch", diagnostics.get(0).path("entryId").asText(), rejected.body());
            assertTrue(diagnostics.get(0).path("path").asText().startsWith("/automation"), rejected.body());
            assertEquals(written, Files.readString(items.resolve("torch.json")), "an entry with errors is not saved");

            // Save as new: a required, unique name; the id comes from it and the file is appended to the order.
            ObjectNode unnamed = MAPPER.createObjectNode();
            unnamed.set("entry", edit);
            assertEquals(400, dmEntryHttp("POST", "", unnamed, token, null).statusCode());
            var duplicate = dmEntryHttp("POST", "", unnamed.deepCopy().put("name", " bright TORCH "), token, null);
            assertEquals(409, duplicate.statusCode(), duplicate.body());
            assertTrue(duplicate.body().contains("already exists in the items catalog"), duplicate.body());
            var created = dmEntryHttp("POST", "", unnamed.deepCopy().put("name", "Torch: Deluxe"), token, null);
            assertEquals(200, created.statusCode(), created.body());
            assertEquals("catalogChanged", inbox.next("catalogChanged").path("type").asText());
            assertEquals("torch-deluxe", MAPPER.readTree(created.body()).path("id").asText());
            assertEquals("items/torch-deluxe.json", MAPPER.readTree(created.body()).path("file").asText());
            JsonNode header = MAPPER.readTree(items.resolve("_category.json").toFile());
            assertEquals("[\"torch\",\"torch-deluxe\"]", header.path("order").toString());
            JsonNode copy = MAPPER.readTree(items.resolve("torch-deluxe.json").toFile());
            assertEquals("Torch: Deluxe", copy.path("name").asText());
            assertEquals(written, Files.readString(items.resolve("torch.json")), "the original is unchanged");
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

    private HttpResponse<String> rewardHttp(String cookie, String actorId, JsonNode roll) throws Exception {
        ObjectNode body = MAPPER.createObjectNode().put("actorId", actorId);
        body.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/roll-reward"))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofString());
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
        TestTexts.fill(automation, "Crushing Joy");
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
        for (JsonNode entry : LiveCatalogs.read(compendiumDir, "classes").path("entries"))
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
                    for (JsonNode part : parts) {
                        ((ObjectNode) part).putArray("notes").addObject()
                                .put("label", name).put("impact", "Double the rolled damage total");
                        ((ObjectNode) part).putObject("doublingOption").put("label", "First Strike").putArray("options").add(name);
                    }
                } else {
                    msg.putObject("damageRules").put("comboDie", 4);
                    selected.put("combo", "Combo Strike rolls");
                }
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
    void markedComboAndMatchingContributionsMayCarryTheirOwnValue() throws Exception {
        // Task TX3b: the browser marks a combo or matching-dice option's own contribution, which may add a modifier too.
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            ObjectNode msg = MAPPER.createObjectNode().put("type", "roll").put("source", "damage").put("expression", "1d8+2");
            msg.putObject("damageRules").put("comboDie", 4);
            ArrayNode parts = msg.putArray("contributions");
            parts.addObject().put("label", "Sword").put("expression", "1d8");
            parts.addObject().put("label", "Ward - Option").put("expression", "2").put("combo", "Combo Strike rolls");
            ws.sendText(msg.toString(), true).join();
            JsonNode result = inbox.next("roll");
            JsonNode breakdown = result.path("breakdown");
            assertEquals(3, breakdown.size(), result.toString());
            assertEquals("Ward - Option", breakdown.path(1).path("label").asText());
            assertEquals(2, breakdown.path(1).path("total").asInt());
            assertFalse(breakdown.path(1).has("comboDice"));
            assertEquals("Combo Strike rolls", breakdown.path(2).path("label").asText());
            assertTrue(breakdown.path(2).path("comboDice").asBoolean());
            assertTrue(result.path("markedEntries").asBoolean());
            int sum = 0;
            for (JsonNode detail : breakdown) sum += detail.path("total").asInt();
            assertEquals(result.path("total").asInt(), sum);

            msg = MAPPER.createObjectNode().put("type", "roll").put("source", "damage").put("expression", "2d1+2");
            msg.putObject("damageRules").put("matchingDice", true);
            parts = msg.putArray("contributions");
            parts.addObject().put("label", "Weapon").put("expression", "2d1");
            parts.addObject().put("label", "Divine Wielder - Sacred Resonance").put("expression", "2").put("matchingDice", true);
            ws.sendText(msg.toString(), true).join();
            result = inbox.next("roll");
            breakdown = result.path("breakdown");
            assertEquals(2, breakdown.size(), result.toString());
            assertEquals("Divine Wielder - Sacred Resonance", breakdown.path(1).path("label").asText());
            assertTrue(breakdown.path(1).path("total").asInt() > 2);
            assertEquals(result.path("total").asInt(), breakdown.path(0).path("total").asInt() + breakdown.path(1).path("total").asInt());

            // A request without a marked contribution is refused (the current browser always sends one).
            ((ObjectNode) parts.get(1)).remove("matchingDice");
            ws.sendText(msg.toString(), true).join();
            assertTrue(inbox.next("error").toString().contains("Invalid roll contribution"));
        } finally { ws.abort(); }
        // In a roll with marked entries an unmarked entry is never Combo Dice, whatever its label; older rolls keep the label read.
        JsonNode entry = MAPPER.readTree("{\"label\":\"Combo Strike - Flow State\",\"rolls\":[]}");
        assertFalse(PostedRollEdits.isComboEntry(MAPPER.readTree("{\"markedEntries\":true}"), entry));
        assertTrue(PostedRollEdits.isComboEntry(MAPPER.createObjectNode(), entry));
        assertTrue(PostedRollEdits.isComboEntry(MAPPER.readTree("{\"markedEntries\":true}"),
                MAPPER.readTree("{\"label\":\"Anything\",\"comboDice\":true}")));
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
            parts.addObject().put("label", "Combo Strike").put("expression", "0").put("combo", "Combo Strike rolls")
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
            ObjectNode msg = MAPPER.createObjectNode().put("type", "roll").put("expression", "2d8+2d6+3+0").put("source", "damage");
            // Task TX3c: the browser names the maximum-ones note by the damage rules that set it.
            msg.putObject("damageRules").put("maximumOnes", true).put("maximumOnesLabel", "Exacting").put("comboDie", 4);
            msg.putArray("contributions").addObject().put("label", "Strike").put("expression", "2d8+2d6+3");
            ((ArrayNode) msg.path("contributions")).addObject().put("label", "Combo Strike").put("expression", "0").put("combo", "Combo Strike rolls");
            ws.sendText(msg.toString(), true).join();
            JsonNode result = inbox.next("roll");
            assertTrue(result.toString().contains("{\"label\":\"Exacting\",\"impact\":\"Damage dice showing 1 count as maximum; Combo Dice remain unmodified.\"}"),
                    result.toString());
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

    private ObjectNode weaponSheet(String... weaponIds) throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("gunner").name("Gunner").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        var weapons = sheet.putArray("activeWeapons");
        for (JsonNode entry : LiveCatalogs.read(compendiumDir, "weapons").path("entries"))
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
        for (JsonNode entry : LiveCatalogs.read(compendiumDir, "classes").path("entries"))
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
            // Task M2: a v2 instance whose Reload action rule spends 1 Stress and ends it (ReloadingUnloadedEffectTest).
            assertEquals("Blunderbuss: Unloaded", effect.path("key").asText());
            assertEquals("action-reload", effect.path("automation").path("rules").path(0).path("id").asText());
            assertTrue(effect.path("actions").isMissingNode());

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

    /** The v2 automation of the live Druid class entry's Beastform category {@code name}: its {@code form} step. */
    private JsonNode liveDruidForm(String name) throws Exception {
        for (JsonNode entry : LiveCatalogs.read(catalogs, "classes.json").path("entries"))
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
     * period-resets.json (written by web/src/daggerheart/rest-resets.test.ts): a sheet of live v2 catalog sources with every limit
     * spent, and what a scene end and a new session must leave on it. The browser test checks those results against its own counter
     * rule; this checks the host's real resetPeriod produces them.
     */
    @Test
    void sceneEndAndNewSessionMatchTheSharedPeriodResetFixture() throws Exception {
        JsonNode fixture;
        try (var in = OnlineSessionServerTest.class.getResourceAsStream("/daggerheart/automation-v2/period-resets.json")) {
            assertNotNull(in, "period-resets.json is missing");
            fixture = MAPPER.readTree(in);
        }
        campaign.getActors().add(Campaign.Actor.builder().id("v2").name("New").ownerId(playerId()).build());
        for (String event : List.of("scene", "session")) {
            store.saveSheet(campaign.getId(), "v2", fixture.path("v2").toString());
            assertNull("scene".equals(event) ? server.endScene() : server.newSession());
            JsonNode expected = fixture.path("after").path(event);
            for (String actor : List.of("v2")) {
                JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), actor));
                assertEquals(expected.path("usage"), saved.path("usage"), event + " usage of " + actor);
                assertTrue(dmmt.online.automation.SavedAutomationState.valid(saved.path("automationState")), event + " " + actor);
                // Task RD3: session resources (v1 `session`, v2 `reset {per: "session"}`) are cleared at a new session, and the
                // Slayer Dice first become Hope (v1 `sessionHope`, v2 a `session.started` rule).
                expected.path("pools").fields().forEachRemaining(pool ->
                        assertEquals(pool.getValue().asInt(), saved.path("resources").path(pool.getKey()).asInt(), event + " pool " + pool.getKey() + " of " + actor));
                assertEquals(expected.path("hope").asInt(), saved.path("hope").path("on").asInt(), event + " Hope of " + actor);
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

    // ---- task G3d: consumables and tokens ----------------------------------------------------------------------------------

    private static final Path G3D_FIXTURE = Path.of("src/test/resources/daggerheart/automation-v2/g3d-conversions.json");

    private JsonNode catalogAutomation(String file, String id) throws Exception {
        for (JsonNode entry : LiveCatalogs.read(catalogs, file).path("entries"))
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
        String image = LiveCatalogs.read("consumables")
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
        String image = LiveCatalogs.read("items")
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
