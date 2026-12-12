package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.junit.jupiter.api.Test;

import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The automation batch endpoint: atomic commits, rolls, reports and staged state. */
class OnlineServerAutomationBatchTest extends OnlineServerTestBase {
    @Test
    void automationBatchCommitsAtomicallyAndTrustsOnlyStructurallyValidRolls() throws Exception {
        Campaign.Actor actor = Campaign.Actor.builder().id("batch-hero").name("Hero").ownerId(playerId()).build();
        campaign.getActors().add(actor);
        ObjectNode sheet = communitySheet(COMMUNITY);
        // The "Rally" below is a synthetic copy; the maintained catalog's Rally would win over it (catalog wins).
        compendiumDir = Files.createDirectories(temp.resolve("no-catalog"));
        // The workflow source declares the state it writes (setState is checked against the v2 declarations).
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
        ObjectNode sheet = communitySheet(COMMUNITY);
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
        ObjectNode sheet = communitySheet(COMMUNITY);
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

    /**
     * The consequences of an after-roll rule (payment, item, Fear) commit with the change of the roll in chat in one
     * transaction; a stale item or Fear changes nothing, roll included.
     */
    @Test
    void postRollConsequencesCommitWithTheRollChangeOrNotAtAll() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("hero").name("Hero").ownerId(playerId()).build());
        ObjectNode hero = communitySheet(COMMUNITY);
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

    /**
     * End to end: the fictional reroll rules of roll-claims-parity.json (a self pair in one claim group, an ally pair)
     * claim the roll in chat through the automation batch, in the roll's featureUses. The claims persist with the
     * roll and reach every client, a second rule of the claim group, a repeated or duplicate batch and a batch after a reconnect
     * are rejected unchanged, and an ally rule applies to another character's roll only. The roll carries its host-derived identity.
     */
    @Test
    void rollClaimsPersistAcrossReconnectsAndRejectRepeats() throws Exception {
        JsonNode fixture = MAPPER.readTree(Path.of("src/test/resources/daggerheart/automation-v2/roll-claims-parity.json").toFile());
        campaign.getActors().add(Campaign.Actor.builder().id("hero").name("Hero").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("friend").name("Friend").ownerId(playerId()).build());
        ObjectNode hero = communitySheet(COMMUNITY);
        hero.putArray("loadout").add(claimsCard("Test Self Reroll", "charisma", fixture.path("endlessCharisma").path("automation")));
        hero.putArray("activeWeapons").addObject().put("name", "Blade").put("slot", "Primary").put("range", "Melee").put("damageType", "phy")
                .put("instanceId", "blade");
        store.saveSheet(campaign.getId(), "hero", hero.toString());
        ObjectNode friend = communitySheet(COMMUNITY);
        friend.putArray("loadout").add(claimsCard("Test Ally Reroll", "tank", fixture.path("supportTank").path("automation")));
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

            ObjectNode hope = claimsBatch("hero", "charisma", "Test Self Reroll", "trigger-hope", roll, 5, 1, "hope");
            var applied = automationBatchHttp(cookie, hope);
            assertEquals(200, applied.statusCode(), applied.body());
            JsonNode update = inbox.next("rollUpdate");
            assertEquals("[\"hero:v2:charisma:trigger-hope\",\"hero:v2:charisma:group:charisma-reroll\"]", update.path("featureUses").toString());
            assertEquals(update.path("featureUses"), savedRoll(roll).path("featureUses"));
            assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), "hero")).path("hope").path("on").asInt());

            // Another rule of the claim group changes nothing.
            ObjectNode current = (ObjectNode) roll.deepCopy();
            current.set("rolls", update.path("rolls").deepCopy());
            current.set("total", update.path("total").deepCopy());
            var group = automationBatchHttp(cookie, claimsBatch("hero", "charisma", "Test Self Reroll", "trigger-fear", current, 4, 1, "fear"));
            assertEquals(409, group.statusCode(), group.body());
            assertTrue(group.body().contains("Another choice from this feature was already used on that roll."), group.body());
            // A duplicate delivery of the applied batch is stale, and a repeat against the current roll is claimed.
            assertEquals(409, automationBatchHttp(cookie, hope).statusCode());
            var repeat = automationBatchHttp(cookie, claimsBatch("hero", "charisma", "Test Self Reroll", "trigger-hope", current, 4, 1, "hope"));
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
            assertEquals(409, automationBatchHttp(cookie, claimsBatch("hero", "charisma", "Test Self Reroll", "trigger-fear", stored, 4, 1, "fear")).statusCode());

            // The ally reroll (ally audience) applies to Hero's roll and claims it for Friend, not for Hero.
            var ally = automationBatchHttp(cookie, claimsBatch("friend", "tank", "Test Ally Reroll", "trigger-use", stored, 5, 2, "hope"));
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
            assertEquals(403, automationBatchHttp(cookie, claimsBatch("friend", "tank", "Test Ally Reroll", "trigger-fear", own, 3, 2, "fear")).statusCode());
        } finally { again.abort(); }
    }

    // ---- consumables and tokens ----------------------------------------------------------------------------------

    /** The test layer aura card (layers created by a cast, an effect lasting while a layer is left, a layer roll). */
    private static final String LAYER_CARD = "Test Layer Aura Card";
    /** The test jar of portions (a pool spent per portion, the jar used up with the last one). */
    private static final String JAR = "Test Portion Jar";

    private static ObjectNode g3dPlainRoll(int... faces) {
        ObjectNode roll = MAPPER.createObjectNode().put("kind", "plain");
        roll.putArray("tags");
        roll.put("weapon", false).put("magic", false).put("weaponName", "").put("weaponRange", "")
                .put("ownWeapon", false).put("damageSource", "").put("spellCard", "").put("spellDomain", "")
                .put("total", java.util.Arrays.stream(faces).sum()).put("hasDuality", false).put("hope", 0).put("fear", 0)
                .put("critical", false).put("outcome", "").put("successKnown", false).put("success", false).put("difficulty", 0);
        for (int face : faces)
            roll.withArray("dice").addObject().put("face", face).put("sides", 6).put("kept", true).put("source", LAYER_CARD).put("pool", "dice");
        return roll;
    }

    /**
     * gainItem: the host adds the catalog entry the stored action rule names from its own catalog, stacking within the carry cap;
     * an item the rule does not name is refused, and a full stack refuses the whole batch.
     */
    @Test
    void gainItemAddsTheRuleItemFromTheHostCatalogWithinTheCap() throws Exception {
        Campaign.Actor actor = Campaign.Actor.builder().id("baker").name("Baker").ownerId(playerId()).build();
        campaign.getActors().add(actor);
        ObjectNode sheet = communitySheet(COMMUNITY);
        sheet.put("className", "Test Class").putArray("traits");
        JsonNode cloak = TestCatalogs.entry("items", "test-baking-cloak");
        sheet.putArray("inventory").addObject().put("instanceId", "cloak-1").put("name", cloak.path("name").asText())
                .put("type", "gear").put("qty", 1).set("automation", cloak.path("automation").deepCopy());
        store.saveSheet(campaign.getId(), actor.getId(), sheet.toString());
        String cookie = cookie();
        java.util.function.BiFunction<JsonNode, String, ObjectNode> bake = (current, item) -> {
            ObjectNode request = g3dBatch(actor.getId(), "cloak-1", "Test Baking Cloak", "item", "action-bake", current);
            request.withArray("operations").addObject().put("type", "gainItem").put("source", "cloak-1").put("item", item);
            return request;
        };

        // An item the rule does not name is refused and changes nothing.
        assertEquals(403, automationBatchHttp(cookie, bake.apply(sheet, "Test Other Draught")).statusCode());
        assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId())).path("inventory").size());

        var added = automationBatchHttp(cookie, bake.apply(sheet, "Test Healing Draught"));
        assertEquals(200, added.statusCode(), added.body());
        JsonNode stored = MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId()));
        JsonNode draught = stored.path("inventory").get(1);
        assertEquals("Test Healing Draught", draught.path("name").asText());
        assertEquals("consumable", draught.path("type").asText());
        assertEquals(1, draught.path("qty").asInt());
        assertTrue(draught.path("instanceId").isTextual());
        assertTrue(draught.path("automation").isObject());

        // A full stack (5 consumables) refuses the batch.
        ObjectNode full = (ObjectNode) stored.deepCopy();
        ((ObjectNode) full.path("inventory").get(1)).put("qty", 5);
        store.saveSheet(campaign.getId(), actor.getId(), full.toString());
        assertEquals(400, automationBatchHttp(cookie, bake.apply(full, "Test Healing Draught")).statusCode());
        assertEquals(5, MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId())).path("inventory").get(1).path("qty").asInt());
    }

    /** consumeItem of a weapon source: the weapon is one unit, and using it up removes it from its weapon list. */
    @Test
    void consumeItemOfAWeaponRemovesTheWeapon() throws Exception {
        Campaign.Actor actor = Campaign.Actor.builder().id("shiv-owner").name("Shiv").ownerId(playerId()).build();
        campaign.getActors().add(actor);
        ObjectNode sheet = communitySheet(COMMUNITY);
        compendiumDir = Files.createDirectories(temp.resolve("no-catalog"));
        sheet.putArray("activeWeapons").addObject().put("instanceId", "shiv-1").put("name", "Test Shiv").put("slot", "Secondary")
                .set("automation", MAPPER.readTree("""
                        {"rules":[{"id":"action-break","label":"Break","trigger":{"type":"action"},
                          "steps":[{"type":"consumeItem","amount":1}],"texts":{"button":"Break","reportTitle":"{source} - Break"}}]}"""));
        sheet.putArray("carriedWeapons").addObject().put("instanceId", "spare-1").put("name", "Test Spare");
        store.saveSheet(campaign.getId(), actor.getId(), sheet.toString());
        String cookie = cookie();
        ObjectNode request = g3dBatch(actor.getId(), "shiv-1", "Test Shiv", "weapon", "action-break", sheet);
        request.withArray("operations").addObject().put("type", "consumeItem").put("source", "shiv-1").put("amount", 1)
                .put("before", 1).put("after", 0);
        var used = automationBatchHttp(cookie, request);
        assertEquals(200, used.statusCode(), used.body());
        JsonNode stored = MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId()));
        assertEquals(0, stored.path("activeWeapons").size());
        assertEquals("Test Spare", stored.path("carriedWeapons").get(0).path("name").asText());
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
    void layerRollCommitsTheRollAndTheLayerChangeAndTheAuraEndsWithItsLastLayer() throws Exception {
        Campaign.Actor actor = Campaign.Actor.builder().id("aura-v2").name("Alice").ownerId(playerId()).build();
        campaign.getActors().add(actor);
        JsonNode converted = TestCatalogs.entry("domain-cards", "test-layer-aura-card").path("automation");
        ObjectNode effect = null;
        for (JsonNode rule : converted.path("rules")) if ("trigger-activate".equals(rule.path("id").asText()))
            for (JsonNode step : rule.path("steps")) if ("applyEffect".equals(step.path("type").asText())) effect = step.path("effect").deepCopy();
        effect.put("until", effect.path("duration").asText()).remove("duration");
        effect.put("id", "aura-1").put("source", LAYER_CARD).put("sourceActorId", actor.getId()).put("sourceKey", "feature-1");
        effect.putObject("params");
        ObjectNode sheet = communitySheet(COMMUNITY);
        // The embedded automation stands in for the catalog's.
        compendiumDir = Files.createDirectories(temp.resolve("no-catalog"));
        sheet.putArray("features").addObject().put("instanceId", "feature-1").put("name", LAYER_CARD).set("automation", converted.deepCopy());
        sheet.withObject("/resources").put("test-layers", 3);
        sheet.putArray("effects").add(effect);
        sheet.putObject("automationState").put("version", 1).putObject("sources").putObject("feature-1")
                .putObject("source").put("kind", "feature").put("name", LAYER_CARD);
        store.saveSheet(campaign.getId(), actor.getId(), sheet.toString());
        String cookie = cookie();

        ObjectNode save = g3dBatch(actor.getId(), "feature-1", LAYER_CARD, "feature", "action-defend", sheet);
        save.withArray("operations").addObject().put("type", "roll").put("label", "Roll the layers")
                .putObject("roll").set("roll", g3dPlainRoll(1, 5, 2));
        g3dPool(save, actor.getId(), "test-layers", "clear", 1, 3, 2);
        save.putArray("reports").addObject().put("title", LAYER_CARD + " - Roll the layers")
                .putArray("lines").add("Test text: one layer is destroyed, 2 left.");
        HttpResponse<String> saved = automationBatchHttp(cookie, save);
        assertEquals(200, saved.statusCode(), saved.body());
        JsonNode afterSave = MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId()));
        assertEquals(2, afterSave.path("resources").path("test-layers").asInt());
        assertEquals(1, afterSave.path("effects").size(), "a layer is left, so the aura lasts");
        JsonNode message = dmMessages.stream().filter(entry -> "chat".equals(entry.path("type").asText())
                && entry.path("text").asText().contains("Roll the layers")).findFirst().orElseThrow();
        assertEquals(8, message.path("automationRolls").get(0).path("roll").path("roll").path("total").asInt());
        assertTrue(message.path("text").asText().contains("2 left."));

        ObjectNode stale = g3dBatch(actor.getId(), "feature-1", LAYER_CARD, "feature", "action-defend", afterSave);
        g3dPool(stale, actor.getId(), "test-layers", "clear", 1, 3, 2);
        assertEquals(409, automationBatchHttp(cookie, stale).statusCode());
        assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId())).path("resources").path("test-layers").asInt());

        ObjectNode end = g3dBatch(actor.getId(), "feature-1", LAYER_CARD, "feature", "action-defend", afterSave);
        end.withArray("operations").addObject().put("type", "roll").put("label", "Roll the layers")
                .putObject("roll").set("roll", g3dPlainRoll(4, 1));
        ObjectNode clear = end.withArray("operations").addObject().put("type", "change");
        clear.putObject("resource").putObject("resource").put("actor", actor.getId()).put("pool", "test-layers");
        clear.put("operation", "clear").put("requested", 2).put("amount", 2).put("before", 2).put("after", 0);
        assertEquals(200, automationBatchHttp(cookie, end).statusCode());
        JsonNode afterEnd = MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId()));
        assertEquals(0, afterEnd.path("resources").path("test-layers").asInt());
        assertEquals(0, afterEnd.path("effects").size(), "the host's lifecycle ends the aura with its last layer");
    }

    /**
     * The batches the v2 runtime builds for the test entries (pinned by the browser test in consumable-batches.json) apply on the host
     * and leave the sheet as the runtime staged it: the pools, the quantity (an emptied jar leaves the sheet) and the effects the
     * lifecycle settles.
     */
    @Test
    void batchesApplyOnTheHostAsTheRuntimeStagedThem() throws Exception {
        JsonNode scenarios = MAPPER.readTree(Path.of("src/test/resources/daggerheart/automation-v2/consumable-batches.json").toFile());
        String cookie = cookie();
        int n = 0;
        for (JsonNode raw : scenarios) {
            String id = "fx-" + n++;
            campaign.getActors().add(Campaign.Actor.builder().id(id).name("Alice").ownerId(playerId()).build());
            JsonNode scenario = MAPPER.readTree(raw.toString().replace("ACTOR", id));
            String name = scenario.path("name").asText();
            JsonNode start = scenario.path("start");
            ObjectNode sheet = communitySheet(COMMUNITY);
            // The embedded automation stands in for the catalog's.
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

    /** The unit is used up, and the portion pool refilled, in the same batch that pays the last portion. */
    @Test
    void portionsRefillThePoolAndUseUpTheJarInOneBatchOnlyWhenThePoolIsEmpty() throws Exception {
        Campaign.Actor actor = Campaign.Actor.builder().id("jam-v2").name("Alice").ownerId(playerId()).build();
        campaign.getActors().add(actor);
        JsonNode converted = TestCatalogs.entry("consumables", "test-portion-jar").path("automation");
        ObjectNode sheet = communitySheet(COMMUNITY);
        // The embedded automation stands in for the catalog's.
        compendiumDir = Files.createDirectories(temp.resolve("no-catalog"));
        sheet.putArray("inventory").addObject().put("instanceId", "jam-1").put("name", JAR).put("type", "consumable")
                .put("qty", 2).set("automation", converted.deepCopy());
        sheet.withObject("/resources").put("test-portions", 2);
        sheet.putObject("automationState").put("version", 1).putObject("sources").putObject("jam-1")
                .putObject("source").put("kind", "item").put("name", JAR);
        store.saveSheet(campaign.getId(), actor.getId(), sheet.toString());
        String cookie = cookie();
        java.util.function.Function<JsonNode, ObjectNode> eat = current -> g3dBatch(actor.getId(), "jam-1", JAR, "item", "action-eat", current);

        // A portion left in the jar after paying: only the portion is spent.
        ObjectNode first = eat.apply(sheet);
        g3dPool(first, actor.getId(), "test-portions", "mark", 1, 2, 1);
        assertEquals(200, automationBatchHttp(cookie, first).statusCode());
        JsonNode afterFirst = MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId()));
        assertEquals(1, afterFirst.path("resources").path("test-portions").asInt());
        assertEquals(2, afterFirst.path("inventory").get(0).path("qty").asInt());

        // The last portion: the refill and the jar's use are part of the same batch, or none of it applies.
        ObjectNode last = eat.apply(afterFirst);
        g3dPool(last, actor.getId(), "test-portions", "mark", 1, 1, 0);
        g3dPool(last, actor.getId(), "test-portions", "set", 5, 0, 5);
        last.withArray("operations").addObject().put("type", "consumeItem").put("source", "jam-1").put("amount", 1).put("before", 2).put("after", 1);
        ObjectNode stale = last.deepCopy();
        ((ObjectNode) stale.withArray("operations").get(2)).put("before", 3).put("after", 2);
        assertEquals(409, automationBatchHttp(cookie, stale).statusCode());
        JsonNode untouched = MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId()));
        assertEquals(1, untouched.path("resources").path("test-portions").asInt());
        assertEquals(2, untouched.path("inventory").get(0).path("qty").asInt());
        assertEquals(200, automationBatchHttp(cookie, last).statusCode());
        JsonNode afterLast = MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId()));
        assertEquals(5, afterLast.path("resources").path("test-portions").asInt());
        assertEquals(1, afterLast.path("inventory").get(0).path("qty").asInt());

        // Throwing the last jar uses it up and leaves the next one's pool full.
        ObjectNode thrown = g3dBatch(actor.getId(), "jam-1", JAR, "item", "action-throw", afterLast);
        g3dPool(thrown, actor.getId(), "test-portions", "set", 5, 5, 5);
        thrown.withArray("operations").addObject().put("type", "consumeItem").put("source", "jam-1").put("amount", 1).put("before", 1).put("after", 0);
        assertEquals(200, automationBatchHttp(cookie, thrown).statusCode());
        JsonNode afterThrow = MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId()));
        assertEquals(5, afterThrow.path("resources").path("test-portions").asInt());
        // An emptied stack leaves the sheet; an action of the used-up jar cannot be committed any more.
        assertEquals(0, afterThrow.path("inventory").size());
        ObjectNode again = eat.apply(afterThrow);
        g3dPool(again, actor.getId(), "test-portions", "mark", 1, 5, 4);
        assertTrue(automationBatchHttp(cookie, again).statusCode() >= 400);
        assertEquals(5, MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId())).path("resources").path("test-portions").asInt());
    }
}
