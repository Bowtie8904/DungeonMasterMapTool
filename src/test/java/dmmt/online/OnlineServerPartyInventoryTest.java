package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.text.TextCatalog;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The campaign's shared party inventory: reads, whole-state edits, and players' takes and puts with their chat lines. */
class OnlineServerPartyInventoryTest extends OnlineServerTestBase {
    private String dmToken() {
        return URI.create(server.dmChatUrl()).getFragment();
    }

    private HttpResponse<String> partyHttp(String method, String path, String cookie, String bearer, JsonNode body,
                                           String ifNoneMatch) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/party-inventory" + path))
                .header("Content-Type", "application/json");
        if (cookie != null) builder.header("Cookie", cookie);
        if (bearer != null) builder.header("Authorization", "Bearer " + bearer);
        if (ifNoneMatch != null) builder.header("If-None-Match", ifNoneMatch);
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body.toString()));
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static ObjectNode edit(long revision, int gold, String inventory) throws Exception {
        ObjectNode body = MAPPER.createObjectNode().put("revision", revision).put("gold", gold);
        body.set("inventory", MAPPER.readTree(inventory));
        body.putArray("carriedWeapons");
        body.putArray("carriedArmor");
        return body;
    }

    private static ObjectNode move(String actorId, String category, JsonNode item, int quantity) {
        ObjectNode body = MAPPER.createObjectNode().put("actorId", actorId).put("category", category).put("quantity", quantity);
        if (item != null) body.set("item", item);
        return body;
    }

    private JsonNode storedParty() throws Exception {
        return MAPPER.readTree(store.loadSheet(campaign.getId(), PartyInventory.ID));
    }

    @Test
    void readsEditsSilentlyRejectsStaleSavesAndAnnouncesChanges() throws Exception {
        compendiumDir = catalogs;
        server.publish(state("m1", 0), "m1/l1");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("snapshot");
            assertEquals(401, partyHttp("GET", "", null, null, null, null).statusCode());
            var empty = partyHttp("GET", "", cookie, null, null, null);
            assertEquals(200, empty.statusCode(), empty.body());
            assertEquals("no-store", empty.headers().firstValue("Cache-Control").orElseThrow());
            JsonNode state = MAPPER.readTree(empty.body());
            assertEquals(0, state.path("revision").asLong());
            assertEquals(0, state.path("gold").asInt());
            for (String list : List.of("inventory", "carriedWeapons", "carriedArmor")) assertTrue(state.path(list).isEmpty(), list);
            assertFalse(state.has("transferClaims"));
            assertEquals(304, partyHttp("GET", "", cookie, null, null, "\"0\"").statusCode());

            var saved = partyHttp("PUT", "", cookie, null, edit(0, 7, "[{\"name\":\"Party Rope\",\"type\":\"gear\",\"qty\":3}]"), null);
            assertEquals(200, saved.statusCode(), saved.body());
            assertEquals(1, MAPPER.readTree(saved.body()).path("revision").asLong());
            assertEquals(1, inbox.next("partyInventory").path("revision").asLong());
            assertEquals(7, storedParty().path("gold").asInt());
            assertTrue(storedParty().path("transferClaims").isObject());
            assertEquals(200, partyHttp("GET", "", cookie, null, null, "\"0\"").statusCode(), "a changed revision is read again");

            var stale = partyHttp("PUT", "", cookie, null, edit(0, 1, "[]"), null);
            assertEquals(409, stale.statusCode());
            JsonNode conflict = MAPPER.readTree(stale.body());
            assertEquals(TextCatalog.sharedText("party.error.stale"), conflict.path("error").asText());
            assertEquals(1, conflict.path("party").path("revision").asLong());
            assertEquals(7, conflict.path("party").path("gold").asInt());

            assertEquals(400, partyHttp("PUT", "", cookie, null, edit(1, 1, "[{\"name\":\"Party Rope\",\"qty\":100}]"), null).statusCode());
            assertEquals(400, partyHttp("PUT", "", cookie, null, edit(1, -1, "[]"), null).statusCode());
            assertEquals(400, partyHttp("PUT", "", cookie, null, edit(1, 1, "[{\"qty\":1}]"), null).statusCode());

            // The DM's page uses the DM chat token.
            assertEquals(200, partyHttp("GET", "", null, dmToken(), null, null).statusCode());
            var dmSave = partyHttp("PUT", "", null, dmToken(), edit(1, 9, "[]"), null);
            assertEquals(200, dmSave.statusCode(), dmSave.body());
            assertEquals(2, inbox.next("partyInventory").path("revision").asLong());
            assertEquals(403, partyHttp("GET", "", null, "forged", null, null).statusCode());
            assertTrue(store.historyTail(campaign.getId(), 20).isEmpty(), "edits are silent");
        } finally { ws.abort(); }
    }

    @Test
    void playersTakeAndPutUnitsWithChatLinesAndBothRevisions() throws Exception {
        compendiumDir = catalogs;
        campaign.getActors().add(Campaign.Actor.builder().id("hero").name("Hero").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "hero", """
                {"name":"Hero","gold":5,"inventory":[{"name":"Party Flask","type":"consumable","qty":3}],
                 "carriedWeapons":[{"name":"Party Dagger","slot":"Primary"}],"carriedArmor":[]}
                """);
        server.publish(state("m1", 0), "m1/l1");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("snapshot");
            JsonNode flask = MAPPER.readTree("{\"name\":\"Party Flask\",\"type\":\"consumable\",\"qty\":3}");
            var put = partyHttp("POST", "/put", cookie, null, move("hero", "item", flask, 3), null);
            assertEquals(200, put.statusCode(), put.body());
            assertEquals(3, MAPPER.readTree(put.body()).path("quantity").asInt());
            assertEquals(1, MAPPER.readTree(put.body()).path("party").path("revision").asLong());
            JsonNode line = inbox.next("chat");
            assertEquals(TextCatalog.sharedText("party.chat.put", Map.of("quantity", 3, "item", "Party Flask")), line.path("text").asText());
            assertEquals(playerId(), line.path("fromId").asText());
            assertEquals("put", line.path("partyEvent").path("direction").asText());
            assertEquals("item", line.path("partyEvent").path("category").asText());
            assertEquals(3, line.path("partyEvent").path("quantity").asInt());
            assertEquals("Party Flask", line.path("partyEvent").path("item").path("name").asText());
            assertFalse(line.path("partyEvent").path("item").has("qty"), "the event has its own quantity");
            assertEquals(1, inbox.find("partyInventory", m -> m.path("revision").asLong() == 1).path("revision").asLong());
            JsonNode hero = savedSheet("hero");
            assertEquals(0, hero.path("inventory").size());
            assertEquals(1, hero.path("inventoryRevision").asInt());
            assertEquals(3, storedParty().path("inventory").get(0).path("qty").asInt());

            assertEquals(200, partyHttp("POST", "/put", cookie, null, move("hero", "gold", null, 5), null).statusCode());
            JsonNode goldLine = inbox.next("chat");
            assertEquals(TextCatalog.sharedText("party.chat.putGold", Map.of("amount", 5)), goldLine.path("text").asText());
            assertEquals("gold", goldLine.path("partyEvent").path("category").asText());
            assertFalse(goldLine.path("partyEvent").has("item"));
            assertEquals(200, partyHttp("POST", "/put", cookie, null,
                    move("hero", "weapon", MAPPER.readTree("{\"name\":\"Party Dagger\",\"slot\":\"Primary\"}"), 1), null).statusCode());
            assertEquals(1, storedParty().path("carriedWeapons").size());
            assertEquals(5, storedParty().path("gold").asInt());

            var tooMany = partyHttp("POST", "/take", cookie, null, move("hero", "item", flask, 4), null);
            assertEquals(409, tooMany.statusCode());
            assertEquals(TextCatalog.sharedText("party.error.notAvailable", Map.of("available", 3)),
                    MAPPER.readTree(tooMany.body()).path("error").asText());
            assertEquals(3, MAPPER.readTree(tooMany.body()).path("available").asInt());
            var take = partyHttp("POST", "/take", cookie, null, move("hero", "item", flask, 2), null);
            assertEquals(200, take.statusCode(), take.body());
            assertEquals(4, MAPPER.readTree(take.body()).path("party").path("revision").asLong());
            JsonNode takeLine = inbox.next("chat", m -> m.path("text").asText().contains("take"), "No take line");
            assertEquals(TextCatalog.sharedText("party.chat.take", Map.of("quantity", 2, "item", "Party Flask")), takeLine.path("text").asText());
            assertEquals("take", takeLine.path("partyEvent").path("direction").asText());
            assertEquals(2, takeLine.path("partyEvent").path("quantity").asInt());
            assertEquals(200, partyHttp("POST", "/take", cookie, null, move("hero", "gold", null, 2), null).statusCode());
            assertEquals(TextCatalog.sharedText("party.chat.takeGold", Map.of("amount", 2)),
                    inbox.next("chat", m -> m.path("text").asText().contains("takeGold"), "No gold line").path("text").asText());
            hero = savedSheet("hero");
            assertEquals(2, hero.path("inventory").get(0).path("qty").asInt());
            assertEquals(2, hero.path("gold").asInt());
            assertEquals(5, hero.path("inventoryRevision").asInt());
            assertEquals(1, storedParty().path("inventory").get(0).path("qty").asInt());
            assertEquals(3, storedParty().path("gold").asInt());
            assertEquals(5, storedParty().path("revision").asLong());
            assertEquals(5, store.historyTail(campaign.getId(), 20).size(), "every move is journaled with its line");

            // Party rows hold 99 of any item; a sheet keeps its own 5-per-consumable limit.
            ObjectNode party = (ObjectNode) MAPPER.readTree(partyHttp("GET", "", cookie, null, null, null).body());
            ((ObjectNode) party.path("inventory").get(0)).put("qty", 99);
            assertEquals(200, partyHttp("PUT", "", cookie, null, party, null).statusCode());
            var full = partyHttp("POST", "/take", cookie, null, move("hero", "item", flask, 4), null);
            assertEquals(409, full.statusCode(), "the sheet's consumable cap applies");
            assertEquals(2, savedSheet("hero").path("inventory").get(0).path("qty").asInt());
            assertEquals(409, partyHttp("POST", "/put", cookie, null, move("hero", "item", flask, 1), null).statusCode(),
                    "the party row is full");
        } finally { ws.abort(); }
    }

    @Test
    void refusesOtherCharactersDisabledActorsLinkedItemsAndTheDmPage() throws Exception {
        compendiumDir = catalogs;
        Campaign.Player bob = Campaign.Player.builder().name("Bob").passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build();
        campaign.getPlayers().add(bob);
        campaign.getActors().add(Campaign.Actor.builder().id("hero").name("Hero").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("resting").name("Resting").ownerId(playerId()).disabled(true).build());
        campaign.getActors().add(Campaign.Actor.builder().id("blank").name("Blank").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("bobs").name("Bobs").ownerId(bob.getId()).build());
        String linked = "{\"name\":\"Party Charm\",\"type\":\"gear\",\"qty\":1,\"linkedItem\":{\"sourceActorId\":\"bobs\",\"key\":\"k\"}}";
        for (String id : List.of("hero", "resting", "bobs"))
            store.saveSheet(campaign.getId(), id, "{\"name\":\"" + id + "\",\"gold\":4,\"inventory\":[" + linked + "]}");
        server.publish(state("m1", 0), "m1/l1");
        String cookie = cookie();
        assertEquals(403, partyHttp("POST", "/put", cookie, null, move("resting", "gold", null, 1), null).statusCode());
        var foreign = partyHttp("POST", "/put", cookie, null, move("bobs", "gold", null, 1), null);
        assertEquals(409, foreign.statusCode());
        assertEquals(TextCatalog.sharedText("party.error.noCharacter"), MAPPER.readTree(foreign.body()).path("error").asText());
        var blank = partyHttp("POST", "/take", cookie, null, move("blank", "gold", null, 1), null);
        assertEquals(409, blank.statusCode());
        assertEquals(TextCatalog.sharedText("party.error.notCreated"), MAPPER.readTree(blank.body()).path("error").asText());
        var charm = partyHttp("POST", "/put", cookie, null, move("hero", "item", MAPPER.readTree(linked), 1), null);
        assertEquals(409, charm.statusCode());
        assertEquals(TextCatalog.sharedText("party.error.linkedItem"), MAPPER.readTree(charm.body()).path("error").asText());
        var nothing = partyHttp("POST", "/take", cookie, null, move("hero", "gold", null, 1), null);
        assertEquals(409, nothing.statusCode());
        assertEquals(TextCatalog.sharedText("party.error.notAvailable", Map.of("available", 0)),
                MAPPER.readTree(nothing.body()).path("error").asText());
        assertEquals(409, partyHttp("POST", "/put", cookie, null, move("hero", "gold", null, 0), null).statusCode());
        assertEquals(403, partyHttp("POST", "/put", null, dmToken(), move("hero", "gold", null, 1), null).statusCode());
        assertEquals(4, savedSheet("hero").path("gold").asInt());
        assertNull(store.loadSheet(campaign.getId(), PartyInventory.ID), "nothing was saved");
        assertTrue(store.historyTail(campaign.getId(), 20).isEmpty());
    }

    @Test
    void noActorIsEverThePartyInventory() {
        campaign.getActors().add(Campaign.Actor.builder().id(PartyInventory.ID).name("Impostor").ownerId(playerId()).build());
        assertNull(campaign.actor(PartyInventory.ID));
        assertFalse(PartyInventory.is(Campaign.Actor.builder().name("Fresh").build().getId()));
    }
}
