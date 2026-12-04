package dmmt.online;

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

    private HttpResponse<String> deathRequest(String cookie, String endpoint, ObjectNode body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + endpoint))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofString());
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
            // The live Hallowed Heroplate is v2, so Blessed's use is its source counter (v1 kept it in usage).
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

    /** The live Life Ward's batch: 3 Hope (from {@code hope}) and the card's ward effect on {@code target}. */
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
     * The live Life Ward is v2 (the v1 test above is pinned to the v1 catalog): its batch gives an offline ally the ward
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
     * A character last saved before RD4 (its Battle-Hardened and Hallowed Heroplate rows hold the v1 copies, without instance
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

    /** The uses a v2 death-move source has spent (its saved {@code source} counter), by its row's instance. */
    private static int v2Uses(JsonNode sheet, JsonNode row) {
        assertFalse(row.path("instanceId").asText().isEmpty(), row.path("name").asText() + " has an instance");
        return sheet.path("automationState").path("sources").path(row.path("instanceId").asText()).path("counters").path("source").path("used").asInt();
    }

    private JsonNode deathFeature(JsonNode node, String name) {
        // A v1 automation.deathMove or a v2 death-move declaration.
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
        // The live Battle-Hardened is v2, so its use is its source counter (v1 kept it in usage).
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
}
