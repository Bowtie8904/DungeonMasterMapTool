package dmmt.online;

import dmmt.online.text.TextCatalog;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Shared cards, offers and links in chat, and the transfers they allow. */
class OnlineServerCardSharingTest extends OnlineServerTestBase {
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

    private HttpResponse<String> dmOfferHttp(String token, JsonNode body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/dm/compendium/offer"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** The DM offers 1 to 99 units of a compendium item in chat; players grab them or move them to the party until none are left. */
    @Test
    void dmCompendiumOffersAreGrabbedIntoSheetsAndThePartyUpToTheOfferedQuantity() throws Exception {
        String token = dmCompendiumData();
        server.publish(state("m1", 0), "m1/l1");
        String cookie = cookie();
        ObjectNode request = MAPPER.createObjectNode().put("category", "items").put("entryId", "torch").put("quantity", 3);
        assertEquals(403, dmOfferHttp(null, request).statusCode());
        assertEquals(400, dmOfferHttp(token, request.deepCopy().put("quantity", 0)).statusCode());
        assertEquals(400, dmOfferHttp(token, request.deepCopy().put("quantity", 100)).statusCode());
        assertEquals(400, dmOfferHttp(token, request.deepCopy().put("quantity", "3")).statusCode());
        assertEquals(400, dmOfferHttp(token, request.deepCopy().put("category", "domain-cards").put("entryId", "spell")).statusCode());
        var offer = dmOfferHttp(token, request);
        assertEquals(200, offer.statusCode(), offer.body());
        JsonNode card = MAPPER.readTree(offer.body());
        assertTrue(card.path("fromDm").asBoolean());
        assertEquals("item", card.path("category").asText());
        assertEquals("Host torch", card.path("item").path("name").asText());
        assertEquals("gear", card.path("item").path("type").asText());
        assertFalse(card.path("item").has("qty"));
        assertEquals(3, card.path("offerQuantity").asInt());
        String id = card.path("cardId").asText();

        var grabbed = cardHttp(cookie, "/" + id + "/grab", MAPPER.createObjectNode().put("actorId", "target").put("quantity", 2));
        assertEquals(200, grabbed.statusCode(), grabbed.body());
        JsonNode torch = MAPPER.readTree(store.loadSheet(campaign.getId(), "target")).path("inventory").get(0);
        assertEquals("Host torch", torch.path("name").asText());
        assertEquals(2, torch.path("qty").asInt());
        assertTrue(torch.has("automation"));
        assertEquals(1, MAPPER.readTree(cardHttp(cookie, "/" + id, null).body()).path("available").asInt());
        var moved = cardHttp(cookie, "/" + id + "/to-party", MAPPER.createObjectNode().put("all", true));
        assertEquals(200, moved.statusCode(), moved.body());
        assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), PartyInventory.ID)).path("inventory").get(0).path("qty").asInt());
        assertEquals(0, MAPPER.readTree(cardHttp(cookie, "/" + id, null).body()).path("available").asInt());
        assertEquals(409, cardHttp(cookie, "/" + id + "/grab", MAPPER.createObjectNode().put("actorId", "target").put("quantity", 1)).statusCode());
        assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "target")).path("inventory").get(0).path("qty").asInt());
    }

    @Test
    void sharedCardsTransferLiveStockAtomicallyAndRejectStaleSaves() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("source").name("Mara").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("target").name("Rook").ownerId(playerId()).build());
        ObjectNode original = (ObjectNode) MAPPER.readTree("""
                {"name":"Mara","inventory":[{"name":"Potion","type":"consumable","note":"Clear **HP**","qty":2}]}
                """);
        String image = TestCatalogs.entry("consumables", "test-pictured-draught").path("image").asText();
        ((ObjectNode) original.path("inventory").get(0)).put("image", image);
        store.saveSheet(campaign.getId(), "source", original.toString());
        store.saveSheet(campaign.getId(), "target", "{\"name\":\"Rook\",\"inventory\":[]}");
        server.publish(state("m1", 0), "m1/l1");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        inbox.next("hello");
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
                int status = grab.get(30, TimeUnit.SECONDS).statusCode();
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
            inbox.next("hello");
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

    private HttpResponse<String> dmCardHttp(String path, JsonNode body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/chat-cards" + path))
                .header("Authorization", "Bearer " + URI.create(server.dmChatUrl()).getFragment())
                .header("Content-Type", "application/json");
        if (body != null) builder.POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode party() throws Exception {
        return MAPPER.readTree(store.loadSheet(campaign.getId(), PartyInventory.ID));
    }

    @Test
    void offersMoveToThePartyFromPlayersAndDmGoldWithPartyMessages() throws Exception {
        compendiumDir = catalogs;
        campaign.getActors().add(Campaign.Actor.builder().id("source").name("Mara").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "source", "{\"name\":\"Mara\",\"inventory\":[{\"name\":\"Party Flask\",\"type\":\"consumable\",\"qty\":3}]}");
        server.publish(state("m1", 0), "m1/l1");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("snapshot");
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "source").put("category", "item").put("offerQuantity", 2);
            request.set("item", MAPPER.readTree("{\"name\":\"Party Flask\",\"type\":\"consumable\",\"qty\":3}"));
            var offer = cardHttp(cookie, "", request);
            assertEquals(200, offer.statusCode(), offer.body());
            String id = MAPPER.readTree(offer.body()).path("cardId").asText();
            var moved = cardHttp(cookie, "/" + id + "/to-party", MAPPER.createObjectNode().put("quantity", 1));
            assertEquals(200, moved.statusCode(), moved.body());
            assertEquals(1, MAPPER.readTree(moved.body()).path("quantity").asInt());
            JsonNode putLine = inbox.next("chat", m -> !m.has("sharedCard"), "No put line");
            assertEquals(TextCatalog.sharedText("party.chat.put", java.util.Map.of("quantity", 1, "item", "Party Flask")),
                    putLine.path("text").asText());
            assertEquals(playerId(), putLine.path("fromId").asText());
            assertEquals("put", putLine.path("partyEvent").path("direction").asText());
            assertEquals("Party Flask", putLine.path("partyEvent").path("item").path("name").asText());
            assertEquals(1, inbox.find("partyInventory", m -> m.path("revision").asLong() == 1).path("revision").asLong());
            assertEquals(1, party().path("inventory").get(0).path("qty").asInt());
            JsonNode source = MAPPER.readTree(store.loadSheet(campaign.getId(), "source"));
            assertEquals(2, source.path("inventory").get(0).path("qty").asInt());
            assertEquals(1, source.path("transferClaims").path(id).asInt());
            assertEquals(1, MAPPER.readTree(cardHttp(cookie, "/" + id, null).body()).path("available").asInt());
            int lines = store.historyTail(campaign.getId(), 50).size();
            var dmMoved = dmCardHttp("/" + id + "/to-party", MAPPER.createObjectNode().put("all", true));
            assertEquals(200, dmMoved.statusCode(), dmMoved.body());
            assertEquals(1, MAPPER.readTree(dmMoved.body()).path("quantity").asInt());
            assertEquals(lines + 1, store.historyTail(campaign.getId(), 50).size(), "the DM's move is journaled with its message");
            JsonNode dmLine = inbox.next("chat", m -> "dm".equals(m.path("fromId").asText()) && m.has("partyEvent"), "No DM put message");
            assertEquals(TextCatalog.sharedText("party.chat.put", java.util.Map.of("quantity", 1, "item", "Party Flask")),
                    dmLine.path("text").asText());
            assertEquals("put", dmLine.path("partyEvent").path("direction").asText());
            assertEquals("item", dmLine.path("partyEvent").path("category").asText());
            assertEquals(1, dmLine.path("partyEvent").path("quantity").asInt());
            assertEquals(2, party().path("inventory").get(0).path("qty").asInt());
            assertEquals(409, cardHttp(cookie, "/" + id + "/to-party", MAPPER.createObjectNode().put("quantity", 1)).statusCode());

            assertNull(server.dmOfferGold(50, ""));
            JsonNode dmCard = inbox.next("chat", m -> m.path("sharedCard").path("fromDm").asBoolean(), "No DM offer").path("sharedCard");
            String dmId = dmCard.path("cardId").asText();
            var gold = cardHttp(cookie, "/" + dmId + "/to-party", MAPPER.createObjectNode().put("quantity", 20));
            assertEquals(200, gold.statusCode(), gold.body());
            assertEquals(20, party().path("gold").asInt());
            assertEquals(30, MAPPER.readTree(cardHttp(cookie, "/" + dmId, null).body()).path("available").asInt());
            assertEquals(TextCatalog.sharedText("party.chat.putGold", java.util.Map.of("amount", 20)),
                    inbox.next("chat", m -> !m.has("sharedCard"), "No gold line").path("text").asText());
            assertEquals(409, cardHttp(cookie, "/" + dmId + "/to-party", MAPPER.createObjectNode().put("quantity", 31)).statusCode());
        } finally { ws.abort(); }
    }

    @Test
    void onlyTheOffererCancelsAnOfferWhichStopsFurtherTransfersButKeepsPastOnes() throws Exception {
        compendiumDir = catalogs;
        campaign.getActors().add(Campaign.Actor.builder().id("source").name("Mara").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "source", "{\"name\":\"Mara\",\"inventory\":[{\"name\":\"Party Flask\",\"type\":\"consumable\",\"qty\":3}]}");
        server.publish(state("m1", 0), "m1/l1");
        String cookie = cookie();
        ObjectNode request = MAPPER.createObjectNode().put("actorId", "source").put("category", "item").put("offerQuantity", 3);
        request.set("item", MAPPER.readTree("{\"name\":\"Party Flask\",\"type\":\"consumable\",\"qty\":3}"));
        var offer = cardHttp(cookie, "", request);
        assertEquals(200, offer.statusCode(), offer.body());
        String id = MAPPER.readTree(offer.body()).path("cardId").asText();
        assertEquals(200, cardHttp(cookie, "/" + id + "/to-party", MAPPER.createObjectNode().put("quantity", 1)).statusCode());

        var notOwner = dmCardHttp("/" + id + "/cancel", MAPPER.createObjectNode());
        assertEquals(409, notOwner.statusCode(), "the DM did not make this offer");
        assertEquals(TextCatalog.sharedText("offer.error.notOwner"), MAPPER.readTree(notOwner.body()).path("error").asText());

        var cancelled = cardHttp(cookie, "/" + id + "/cancel", MAPPER.createObjectNode());
        assertEquals(200, cancelled.statusCode(), cancelled.body());
        JsonNode stock = MAPPER.readTree(cardHttp(cookie, "/" + id, null).body());
        assertEquals(0, stock.path("available").asInt());
        assertTrue(stock.path("cancelled").asBoolean());
        var refused = cardHttp(cookie, "/" + id + "/to-party", MAPPER.createObjectNode().put("quantity", 1));
        assertEquals(409, refused.statusCode());
        assertEquals(TextCatalog.sharedText("offer.error.cancelled"), MAPPER.readTree(refused.body()).path("error").asText());
        assertEquals(200, cardHttp(cookie, "/" + id + "/cancel", MAPPER.createObjectNode()).statusCode(), "cancelling twice is a no-op");

        assertEquals(1, party().path("inventory").get(0).path("qty").asInt(), "units already moved stay in the party");
        JsonNode source = MAPPER.readTree(store.loadSheet(campaign.getId(), "source"));
        assertEquals(2, source.path("inventory").get(0).path("qty").asInt());
        assertTrue(store.historyTail(campaign.getId(), 50).stream()
                .anyMatch(m -> id.equals(m.path("sharedCard").path("cardId").asText()) && m.path("sharedCard").path("cancelled").asBoolean()),
                "the cancellation is persisted in the chat history");
    }

    @Test
    void anOfferRecordsWhoTookHowManyWithOneMergedRowPerTaker() throws Exception {
        compendiumDir = catalogs;
        campaign.getActors().add(Campaign.Actor.builder().id("source").name("Mara").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("target").name("Rook").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "source", "{\"name\":\"Mara\",\"inventory\":[{\"name\":\"Party Flask\",\"type\":\"consumable\",\"qty\":5}]}");
        store.saveSheet(campaign.getId(), "target", "{\"name\":\"Rook\",\"inventory\":[]}");
        server.publish(state("m1", 0), "m1/l1");
        String cookie = cookie();
        ObjectNode request = MAPPER.createObjectNode().put("actorId", "source").put("category", "item").put("offerQuantity", 5);
        request.set("item", MAPPER.readTree("{\"name\":\"Party Flask\",\"type\":\"consumable\",\"qty\":5}"));
        var offer = cardHttp(cookie, "", request);
        assertEquals(200, offer.statusCode(), offer.body());
        String id = MAPPER.readTree(offer.body()).path("cardId").asText();
        assertFalse(MAPPER.readTree(cardHttp(cookie, "/" + id, null).body()).has("takes"), "nothing taken yet");

        assertEquals(200, cardHttp(cookie, "/" + id + "/grab", MAPPER.createObjectNode().put("actorId", "target")).statusCode());
        assertEquals(200, cardHttp(cookie, "/" + id + "/to-party", MAPPER.createObjectNode().put("quantity", 1)).statusCode());
        assertEquals(200, cardHttp(cookie, "/" + id + "/grab", MAPPER.createObjectNode().put("actorId", "target").put("quantity", 2)).statusCode());

        JsonNode expected = MAPPER.readTree("[{\"id\":\"target\",\"name\":\"Rook\",\"quantity\":3},{\"id\":\""
                + PartyInventory.ID + "\",\"name\":\"" + TextCatalog.sharedText("party.title") + "\",\"quantity\":1}]");
        JsonNode stock = MAPPER.readTree(cardHttp(cookie, "/" + id, null).body());
        assertEquals(1, stock.path("available").asInt());
        assertEquals(expected, stock.path("takes"), "a second take by the same character adds to its row");
        assertEquals(expected, store.historyTail(campaign.getId(), 50).stream()
                .filter(m -> id.equals(m.path("sharedCard").path("cardId").asText())).findFirst().orElseThrow()
                .path("sharedCard").path("takes"), "the takes are persisted in the chat history");

        assertNull(server.dmOfferGold(10, ""));
        String gold = store.historyTail(campaign.getId(), 50).stream().filter(m -> m.path("sharedCard").path("fromDm").asBoolean())
                .findFirst().orElseThrow().path("sharedCard").path("cardId").asText();
        for (int amount : new int[] { 2, 3 })
            assertEquals(200, cardHttp(cookie, "/" + gold + "/grab", MAPPER.createObjectNode().put("actorId", "target").put("quantity", amount)).statusCode());
        JsonNode goldStock = MAPPER.readTree(cardHttp(cookie, "/" + gold, null).body());
        assertEquals(5, goldStock.path("available").asInt());
        assertEquals(MAPPER.readTree("[{\"id\":\"target\",\"name\":\"Rook\",\"quantity\":5}]"), goldStock.path("takes"));
    }

    @Test
    void partyEntriesArePostedAndOnlyTheDmOffersThemForPlayersToGrab() throws Exception {
        compendiumDir = catalogs;
        campaign.getActors().add(Campaign.Actor.builder().id("target").name("Rook").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "target", "{\"name\":\"Rook\",\"inventory\":[]}");
        store.saveSheet(campaign.getId(), PartyInventory.ID, """
                {"gold":0,"inventory":[{"name":"Party Flask","type":"consumable","qty":4}],"carriedWeapons":[],"carriedArmor":[],
                 "transferClaims":{},"revision":3}
                """);
        server.publish(state("m1", 0), "m1/l1");
        String cookie = cookie();
        ObjectNode request = MAPPER.createObjectNode().put("party", true).put("category", "item");
        request.set("item", MAPPER.readTree("{\"name\":\"Party Flask\",\"type\":\"consumable\",\"qty\":4}"));
        var link = cardHttp(cookie, "", request);
        assertEquals(200, link.statusCode(), link.body());
        assertEquals(PartyInventory.ID, MAPPER.readTree(link.body()).path("actorId").asText());
        assertEquals(TextCatalog.sharedText("party.title"), MAPPER.readTree(link.body()).path("actorName").asText());
        assertEquals(400, cardHttp(cookie, "", request.deepCopy().put("offerQuantity", 1)).statusCode(), "players never offer the party");
        var offer = dmCardHttp("", request.deepCopy().put("offerQuantity", 3));
        assertEquals(200, offer.statusCode(), offer.body());
        JsonNode card = MAPPER.readTree(offer.body());
        assertFalse(card.has("fromDm"));
        String id = card.path("cardId").asText();
        assertEquals(3, MAPPER.readTree(cardHttp(cookie, "/" + id, null).body()).path("available").asInt());
        var grabbed = cardHttp(cookie, "/" + id + "/grab", MAPPER.createObjectNode().put("actorId", "target").put("quantity", 2));
        assertEquals(200, grabbed.statusCode(), grabbed.body());
        assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "target")).path("inventory").get(0).path("qty").asInt());
        assertEquals(2, party().path("inventory").get(0).path("qty").asInt());
        assertEquals(2, party().path("transferClaims").path(id).asInt());
        assertEquals(4, party().path("revision").asLong());
        assertEquals(1, MAPPER.readTree(cardHttp(cookie, "/" + id, null).body()).path("available").asInt());
        assertEquals(1, MAPPER.readTree(dmCardHttp("/" + id, null).body()).path("available").asInt());
        assertEquals(409, cardHttp(cookie, "/" + id + "/grab", MAPPER.createObjectNode().put("actorId", "target").put("quantity", 4))
                .statusCode(), "the sheet's consumable cap applies");
        var refused = cardHttp(cookie, "/" + id + "/to-party", MAPPER.createObjectNode().put("quantity", 1));
        assertEquals(409, refused.statusCode());
        assertEquals(TextCatalog.sharedText("party.error.cardSource"), MAPPER.readTree(refused.body()).path("error").asText());
        assertEquals(400, dmCardHttp("", MAPPER.createObjectNode().put("actorId", "target").put("category", "item")).statusCode(),
                "the DM page shares party entries only");
    }

    @Test
    void compendiumChatLinksResolveHostDataWithoutInventoryAndCannotTransfer() throws Exception {
        Path dir = temp.resolve("chat-compendium");
        java.nio.file.Files.createDirectories(dir);
        String image = TestCatalogs.entry("items", "test-pictured-item").path("image").asText();
        java.nio.file.Files.writeString(dir.resolve("items.json"), """
                {"category":"items","label":"Items","entries":[{"id":"potion","name":"Host potion","image":"%s","rarity":"Rare","text":"Clear **HP**."}]}
                """.formatted(image));
        compendiumDir = dir;
        server.publish(state("m1", 0), "m1/l1");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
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
            assertEquals(MAPPER.createArrayNode().add(TextCatalog.sharedText("share.badge.gear")).add("Rare"), card.path("badges"));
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
}
