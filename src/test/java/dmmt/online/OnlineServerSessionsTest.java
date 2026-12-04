package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Logins, account reservations, logout and kicks, the socket handshake, the roster and snapshot delivery. */
class OnlineServerSessionsTest extends OnlineServerTestBase {
    @Test
    void rosterPingUpdatesOnlyWhenMateriallyDifferent() {
        assertFalse(OnlineSessionServer.rosterPingChanged(40, 59));
        assertTrue(OnlineSessionServer.rosterPingChanged(40, 60));
        assertTrue(OnlineSessionServer.rosterPingChanged(-1, 0));
        assertTrue(OnlineSessionServer.rosterPingChanged(0, -1));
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
