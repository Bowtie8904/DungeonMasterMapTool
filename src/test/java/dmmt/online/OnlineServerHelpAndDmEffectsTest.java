package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.junit.jupiter.api.Test;

import java.net.http.WebSocket;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Help an Ally rules and the effects the DM creates and applies. */
class OnlineServerHelpAndDmEffectsTest extends OnlineServerTestBase {
    /** The die of a help effect: its help option's {@code helperDie}. */
    private static int helpBuffDie(JsonNode effect) {
        for (JsonNode step : effect.path("automation").path("rules").path(0).path("steps"))
            if ("helperDie".equals(step.path("operation").asText())) return step.path("size").asInt();
        return 0;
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

    /** A v2 help rule's batch: its Hope cost and the helpAlly operation naming the ally, without a report. */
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
     * V2 help rules help through the batch: the host gives the ally a v2 help effect with the die raised by the helper's v2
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

    /** The helper and ally of the live (v2) help tests, the helper with the given live features at fixed instance IDs. */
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
     * The v2 Eloquent helps without Hope by spending its once-per-session use, and the v2 Enchanted Aid helps only a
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
     * The v2 Enchanted Aid swaps an ally's Spellcast Duality dice once per long rest, independently of its help (which spends no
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
     * The ally's help option with a helper Experience commits after the send: the ally's Hope spend and the help effect's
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
     * A roll with a v2 help is sent first through the ordinary roll path (no host request before it): it carries the helper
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

    /**
     * The DM dialog creates a typed v2 instance; the host reads its uses through its use state, a plain roll of a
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
     * The DM creates "-1d6 to attack rolls" again, as a v2 effect whose automatic before-roll rule subtracts the die. The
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
}
