package dmmt.online;

import dmmt.online.text.TextCatalog;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Death moves and the catalog extensions that change them. */
class OnlineServerDeathMovesTest extends OnlineServerTestBase {
    private HttpResponse<String> deathMoveHttp(String cookie, String actorId, String move) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/death-move"))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(MAPPER.createObjectNode().put("actorId", actorId)
                        .put("move", move).toString())).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void blazeAndRiskPublishPublicReportsWithoutOrdinaryRollRewardsOrRecovery() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("dying").name("Aria").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet(COMMUNITY);
        ((ObjectNode) sheet.path("hp")).put("on", 6);
        store.saveSheet(campaign.getId(), "dying", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            assertEquals(200, deathMoveHttp(cookie, "dying", "blaze").statusCode());
            JsonNode chat = inbox.next("chat");
            String text = chat.path("text").asText();
            assertTrue(text.contains(TextCatalog.sharedText("death.title.blaze")) && text.contains("Aria"), text);
            assertTrue(text.contains(TextCatalog.sharedText("death.text.blaze")), text);
            assertFalse(chat.has("toId"));
            assertEquals(200, deathMoveHttp(cookie, "dying", "risk").statusCode());
            JsonNode roll = inbox.next("roll");
            assertEquals("risk", roll.path("deathMove").asText());
            assertEquals(2, roll.path("rolls").size());
            assertEquals(TextCatalog.sharedText("roll.breakdown.hopeDie"), roll.path("breakdown").get(0).path("label").asText());
            assertEquals(TextCatalog.sharedText("roll.breakdown.fearDie"), roll.path("breakdown").get(1).path("label").asText());
            assertFalse(roll.has("rewardClaimed"));
            assertFalse(roll.has("toId"));
            assertEquals(400, rewardHttp(cookie, "dying", roll).statusCode());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "dying"));
            assertEquals(6, saved.path("hp").path("on").asInt());
            assertEquals(sheet.path("stress"), saved.path("stress"));
            assertEquals(2, store.historyTail(campaign.getId(), 20).size());
        } finally { ws.abort(); }
    }

    private HttpResponse<String> deathRequest(String cookie, String endpoint, ObjectNode body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + endpoint))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void deathExtensionsResolveCatalogBonusesAndClaimRecoveryOnceAcrossOwnerTabs() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("dying").name("Aria").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet(COMMUNITY);
        ((ObjectNode) sheet.path("hp")).put("on", 6);
        ((ObjectNode) sheet.path("hope")).put("total", 6);
        sheet.putArray("effects");
        ObjectNode relic = (ObjectNode) deathEntry("items.json", "Test Hope Relic");
        relic.put("qty", 2);
        relic.withObject("/automation").withObject("/deathMove").put("bonus", 99);
        sheet.putArray("inventory").add(relic);
        sheet.set("activeArmor", deathEntry("armor.json", "Test Blessed Armor"));
        store.saveSheet(campaign.getId(), "dying", sheet.toString());
        String cookie = cookie();
        var options = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/death-move/dying"))
                .header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, options.statusCode(), options.body());
        assertEquals(2, MAPPER.readTree(options.body()).path("bonuses").size());
        Inbox first = new Inbox(), second = new Inbox();
        WebSocket ws = connect(cookie, first), other = connect(cookie, second);
        try {
            first.next("hello");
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
                assertTrue(update.path("featureRoll").path("consequence").asText().contains(TextCatalog.sharedText("death.recovery.applied", java.util.Map.of("hp", 3, "stress", 2))));
            }
            assertEquals(400, deathRequest(cookie, "/api/death-recovery", claim).statusCode());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "dying"));
            assertEquals(3, saved.path("hp").path("on").asInt());
            assertEquals(1, saved.path("stress").path("on").asInt());
            assertEquals(2, saved.path("hope").path("on").asInt());
            // Blessed's use is the Hallowed Heroplate's source counter, not an entry of usage.
            assertEquals(1, sourceUses(saved, saved.path("activeArmor")));
            assertFalse(saved.path("usage").has("armor:Test Blessed Armor"));
            assertEquals(1, store.historyTail(campaign.getId(), 10).size());
            assertFalse(saved.has("pendingDeathRoll"));
            assertEquals(409, saveDeathSheet(cookie, "dying", sheet).statusCode());
        } finally { ws.abort(); other.abort(); }
    }

    @Test
    void deathExtensionsConvertFailedRiskAndProtectPermanentHpAgainstOrdinarySaves() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("dying").name("Aria").ownerId(playerId()).build());
        ObjectNode sheet = transformationSheet("Test Undying Transformation");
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

    /** The live Life Ward's batch: 3 Hope (from {@code hope}) and the card's ward effect on {@code target}. */
    private ObjectNode lifeWardBatch(JsonNode effect, String target, int hope, String id) {
        ObjectNode request = k8Batch("caster", "ward", "Test Ward Card", "card", "action-use", null);
        ObjectNode spend = request.withArray("operations").addObject().put("type", "spend").put("amount", 3).put("before", hope).put("after", hope - 3);
        spend.putObject("resource").putObject("resource").put("actor", "caster").put("track", "hope");
        ObjectNode apply = request.withArray("operations").addObject().put("type", "applyEffect").put("holder", target).put("id", id).put("source", "ward");
        apply.set("effect", effect.deepCopy());
        apply.putObject("params");
        return request;
    }

    /**
     * The maintained Life Ward: its batch gives an offline ally the ward (stacking replaceSourceEverywhere, so a recast moves it),
     * the caster's long rest ends every ward the caster gave, and at the ally's full-HP death trigger the ward clears 1 HP instead
     * of a death move.
     */
    @Test
    void lifeWardMovesOnRecastEndsOnTheCastersLongRestAndSavesAtLastHp() throws Exception {
        splendorActor("caster", "Test Ward Card");
        ObjectNode caster = k8Card("caster", "ward");
        JsonNode effect = k8Effect(caster.path("loadout").path(0).path("automation"), "action-use");
        campaign.getPlayers().add(Campaign.Player.builder().id("offline").name("Offline player").build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("offline").build());
        campaign.getActors().add(Campaign.Actor.builder().id("other").name("Other").ownerId("offline").build());
        ObjectNode ally = communitySheet(COMMUNITY);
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
        String restEnded = wardTexts().path("restEnded").asText().replace("{actor}", "caster");
        assertTrue(store.historyTail(campaign.getId(), 10).stream().anyMatch(m -> m.path("text").asText().contains(restEnded.substring(restEnded.indexOf(':')))));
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
        String consumed = wardTexts().path("consumed").asText();
        String part = consumed.substring(consumed.indexOf(':'), consumed.indexOf("{amount}"));
        assertTrue(store.historyTail(campaign.getId(), 10).stream().anyMatch(m -> m.path("text").asText().contains(part.replace("{caster}", "caster"))));
    }

    /**
     * A character whose Battle-Hardened and Hallowed Heroplate rows hold leftover version-1 automation copies, without instance
     * IDs, while the host's catalog holds the current copies: every death move still works, and the sources' uses still count once.
     */
    @Test
    void aSheetWithLeftoverVersion1RowCopiesStillTakesEveryDeathMove() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("old").name("Old").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet(COMMUNITY);
        ((ObjectNode) sheet.path("hp")).put("on", 6);
        ((ObjectNode) sheet.path("hope")).put("on", 4).put("total", 6);
        sheet.putArray("effects");
        for (String field : List.of("features", "heritage", "inventory")) sheet.putArray(field);
        JsonNode card = MAPPER.readTree("""
                {"deathMove":{"kind":"battleHardened"},"uses":{"max":1,"per":"longRest"},
                 "actions":[{"id":"use","label":"Instead of death move: clear HP","deathMove":"battleHardened"}]}""");
        JsonNode armor = MAPPER.readTree("""
                {"deathMove":{"kind":"hopeSpend","moves":["risk"]},"uses":{"max":1,"per":"longRest"},
                 "actions":[{"id":"use","label":"Blessed","deathMove":"risk"}]}""");
        sheet.putArray("loadout").add(MAPPER.createObjectNode().put("name", "Test Hardened Card").set("automation", card));
        sheet.set("activeArmor", MAPPER.createObjectNode().put("name", "Test Blessed Armor").put("score", 7).put("major", 13).put("severe", 35)
                .set("automation", armor));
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

    /** The lifeWard declaration's texts of the test ward card. */
    private static JsonNode wardTexts() {
        return DeathMoves.declarationTexts(TestCatalogs.entry("domain-cards", "test-ward-card"), "lifeWard");
    }

    /** The uses a death-move source has spent (its saved {@code source} counter), by its row's instance. */
    private static int sourceUses(JsonNode sheet, JsonNode row) {
        assertFalse(row.path("instanceId").asText().isEmpty(), row.path("name").asText() + " has an instance");
        return sheet.path("automationState").path("sources").path(row.path("instanceId").asText()).path("counters").path("source").path("used").asInt();
    }

    private JsonNode deathFeature(JsonNode node, String name) {
        // A leftover version-1 automation.deathMove or a death-move declaration.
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
        ObjectNode sheet = communitySheet(COMMUNITY);
        ((ObjectNode) sheet.path("hp")).put("on", 6);
        sheet.putArray("effects");
        ObjectNode egg = (ObjectNode) deathEntry("consumables.json", "Test Death Egg");
        egg.put("qty", 1);
        sheet.putArray("inventory").add(egg);
        sheet.putArray("loadout").add(deathEntry("domain-cards.json", "Test Hardened Card"))
                .add(deathEntry("domain-cards.json", "Test Unbreakable Card"));
        JsonNode spectral = deathFeature(TestCatalogs.read(compendiumDir, "classes"), "Test Spectral Form");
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
        assertEquals(egg.path("automation").path("rules").get(0).path("steps").get(0).path("texts").path("narrative").asText(),
                saved.path("deathNarrative").asText());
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
        // Battle-Hardened's use is its source counter, not an entry of usage.
        assertEquals(1, sourceUses(saved, saved.path("loadout").get(0)));
        assertFalse(saved.path("usage").has("card:Test Hardened Card"));
        ((ObjectNode) saved.path("hp")).put("on", 6);
        assertEquals(200, saveDeathSheet(cookie, "hero", saved).statusCode());
        assertEquals(400, deathMoveHttp(cookie, "hero", "battleHardened").statusCode());
        diceSeed(0);
        assertEquals(200, deathMoveHttp(cookie, "hero", "unbreakable").statusCode());
        saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "hero"));
        assertEquals("Test Hardened Card", saved.path("loadout").get(0).path("name").asText());
        assertEquals("Test Unbreakable Card", saved.path("vault").get(0).path("name").asText());
        assertEquals(1, saved.path("compendiumRevision").asInt());
        assertEquals(2, saved.path("inventoryRevision").asInt());
        String ended = DeathMovesTest.catalogTexts("spectral").path("ended").asText().replace("{actor}", "Hero");
        assertTrue(store.historyTail(campaign.getId(), 20).stream().anyMatch(m -> m.path("text").asText().contains(ended)));
    }

    /**
     * Physical dice: a death move's dice are thrown when a page of the player simulates them, and the move is taken with their
     * faces once they stopped; the HTTP response waits for it. Without a ready page the host rolls at once.
     */
    @Test
    void aDeathMovesDiceAreThrownAndTheMoveTakenWithTheirFaces() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("dying").name("Aria").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet(COMMUNITY);
        ((ObjectNode) sheet.path("hp")).put("on", 6);
        store.saveSheet(campaign.getId(), "dying", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            assertEquals(200, deathMoveHttp(cookie, "dying", "risk").statusCode(), "not ready: rolled at once");
            assertFalse(inbox.next("roll").has("throwId"));
            assertTrue(inbox.all.stream().noneMatch(node -> "diceThrow".equals(node.path("type").asText())));
            store.saveSheet(campaign.getId(), "dying", sheet.toString());

            diceReady(ws, inbox);
            var response = postAsync(cookie, "/api/death-move", MAPPER.createObjectNode().put("actorId", "dying").put("move", "risk"));
            JsonNode thrown = inbox.next("diceThrow");
            assertEquals(playerId(), thrown.path("rollerId").asText());
            assertEquals(List.of("hope", "fear"), thrown.path("dice").findValuesAsText("role"));
            assertEquals(List.of(12, 12), List.of(thrown.path("dice").get(0).path("sides").asInt(), thrown.path("dice").get(1).path("sides").asInt()));
            assertFalse(response.isDone(), "the response waits for the dice");
            assertEquals(6, MAPPER.readTree(store.loadSheet(campaign.getId(), "dying")).path("hp").path("on").asInt());
            ws.sendText(diceResult(thrown, 9, 4), true).join();
            assertEquals(200, response.get(10, java.util.concurrent.TimeUnit.SECONDS).statusCode());
            JsonNode roll = inbox.next("roll");
            assertEquals(List.of(9, 4), List.of(roll.path("rolls").get(0).asInt(), roll.path("rolls").get(1).asInt()));
            assertEquals("hope", roll.path("deathResult").path("outcome").asText());
            assertEquals(9, roll.path("deathResult").path("hope").asInt());
            assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "dying")).path("pendingDeathRoll").isObject());
            // A move without dice is taken at once.
            store.saveSheet(campaign.getId(), "dying", sheet.toString());
            assertEquals(200, deathMoveHttp(cookie, "dying", "blaze").statusCode());
        } finally { ws.abort(); }
    }
}
