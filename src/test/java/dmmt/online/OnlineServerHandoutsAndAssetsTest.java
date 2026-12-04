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
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Handouts, campaign notes and artwork: who may read or upload them. */
class OnlineServerHandoutsAndAssetsTest extends OnlineServerTestBase {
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
}
