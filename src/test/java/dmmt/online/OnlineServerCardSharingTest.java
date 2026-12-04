package dmmt.online;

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
}
