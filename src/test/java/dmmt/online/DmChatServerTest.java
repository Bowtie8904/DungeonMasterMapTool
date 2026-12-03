package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Task DC2: the DM chat page's grant, message stream, history, commands and card stock (docs/dm-chat/protocol.md). */
class DmChatServerTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path temp;
    private CampaignStore store;
    private Campaign campaign;
    private int port;
    private OnlineSessionServer server;
    private final HttpClient http = HttpClient.newHttpClient();
    private final List<JsonNode> dmMessages = new CopyOnWriteArrayList<>();
    private final List<String> stockChanges = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        store = new CampaignStore(temp.resolve("campaigns"));
        campaign = store.create("Test");
        for (String id : List.of("alice", "bob"))
            campaign.getPlayers().add(Campaign.Player.builder().id(id).name(id.substring(0, 1).toUpperCase() + id.substring(1))
                    .passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build());
        store.save(campaign);
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        // Two player slots: the DM chat page must not take one.
        OnlineSessionServer.Config config = new OnlineSessionServer.Config(port, "Game", 2, 65536, 50, 100, 3, 60);
        server = new OnlineSessionServer(config, campaign, store, new AssetRegistry(temp.resolve("cache"), 2048, store),
                new OnlineSessionServer.Host() {
                    @Override
                    public CompletableFuture<OnlineSessionServer.MoveResult> moveToken(String playerId, String tokenId, double x, double y) {
                        return CompletableFuture.completedFuture(OnlineSessionServer.MoveResult.accepted());
                    }

                    @Override
                    public void rosterChanged() { }

                    @Override
                    public void campaignChanged(Campaign c) { }

                    @Override
                    public void dmMessage(JsonNode message) {
                        dmMessages.add(message.deepCopy());
                    }

                    @Override
                    public void cardStockChanged(String actorId) {
                        stockChanges.add(actorId);
                    }
                });
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop();
    }

    // ---- helpers ----

    private static final class Inbox implements WebSocket.Listener {
        final BlockingQueue<JsonNode> messages = new LinkedBlockingQueue<>();
        final List<JsonNode> all = new CopyOnWriteArrayList<>();
        final CompletableFuture<Integer> closed = new CompletableFuture<>();
        private final StringBuilder buffer = new StringBuilder();

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            buffer.append(data);
            if (last) {
                try {
                    JsonNode node = MAPPER.readTree(buffer.toString());
                    messages.add(node);
                    all.add(node);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                buffer.setLength(0);
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            closed.complete(statusCode);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            closed.complete(-1);
        }

        JsonNode next(String type) throws Exception {
            long end = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < end) {
                JsonNode node = messages.poll(200, TimeUnit.MILLISECONDS);
                if (node != null && type.equals(node.path("type").asText())) return node;
            }
            throw new AssertionError("No " + type + " message");
        }

        /** A message received at any time (also one {@link #next} skipped), waiting for it up to five seconds. */
        JsonNode find(String type, java.util.function.Predicate<JsonNode> match) throws Exception {
            long end = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < end) {
                for (JsonNode node : all) if (type.equals(node.path("type").asText()) && match.test(node)) return node;
                Thread.sleep(10);
            }
            throw new AssertionError("No matching " + type + " message");
        }

        /** The chat events of the stream: everything but pings, roster updates, command results and connection setup. */
        List<JsonNode> events() {
            return all.stream().filter(m -> !List.of("ping", "roster", "dmResult", "dmChatHello", "dmHistory", "clockSync")
                    .contains(m.path("type").asText())).toList();
        }
    }

    private String token() {
        return URI.create(server.dmChatUrl()).getFragment();
    }

    private WebSocket connectDmChat(String token, Inbox inbox) {
        return http.newWebSocketBuilder()
                .buildAsync(URI.create("ws://127.0.0.1:" + port + "/ws?dm-chat=" + token), inbox)
                .orTimeout(5, TimeUnit.SECONDS).join();
    }

    private WebSocket connectPlayer(String cookie, Inbox inbox) {
        return http.newWebSocketBuilder().header("Cookie", cookie)
                .buildAsync(URI.create("ws://127.0.0.1:" + port + "/ws"), inbox).orTimeout(5, TimeUnit.SECONDS).join();
    }

    private String cookie(String playerId) throws Exception {
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/login"))
                .POST(HttpRequest.BodyPublishers.ofString("{\"playerId\":\"" + playerId + "\",\"password\":\"secret\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return response.headers().firstValue("Set-Cookie").orElseThrow().split(";")[0];
    }

    private HttpResponse<String> get(String path, String... headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if (headers.length > 0) builder.headers(headers);
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode command(WebSocket ws, Inbox inbox, ObjectNode command) throws Exception {
        ws.sendText(command.toString(), true).join();
        return inbox.next("dmResult");
    }

    /** Re-parsed JSON, so numbers compare by value rather than by node type (int vs long). */
    private static JsonNode normalized(Object value) throws Exception {
        return MAPPER.readTree(MAPPER.writeValueAsString(value));
    }

    private static ObjectNode cmd(String type) {
        return MAPPER.createObjectNode().put("type", type);
    }

    private static void awaitSize(java.util.function.Supplier<Integer> size, int expected) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (size.get() < expected && System.nanoTime() < end) Thread.sleep(10);
        assertEquals(expected, size.get());
    }

    private static boolean refused(Inbox inbox, WebSocket ws) {
        try {
            return inbox.closed.get(5, TimeUnit.SECONDS) != null;
        } catch (Exception e) {
            ws.abort();
            return false;
        }
    }

    // ---- grant and security ----

    @Test
    void grantIsLocalHashOnlyPerSessionAndNeverAPlayer() throws Exception {
        String url = server.dmChatUrl();
        assertTrue(url.startsWith("http://127.0.0.1:" + port + "/?dm-chat=1#"), url);
        String token = token();
        assertTrue(token.length() >= 40);
        assertFalse(url.substring(0, url.indexOf('#')).contains(token), "The token travels only in the URL hash");
        assertFalse(get("/api/session").body().contains(token), "Not part of the player login page or invites");

        // Loopback only, constant-time token match, nothing for a missing token.
        assertTrue(server.dmChatAuthorized("127.0.0.1", token));
        assertTrue(server.dmChatAuthorized("0:0:0:0:0:0:0:1", token));
        assertFalse(server.dmChatAuthorized("192.168.1.20", token));
        assertFalse(server.dmChatAuthorized("10.0.0.5", token));
        assertFalse(server.dmChatAuthorized("127.0.0.1", token + "x"));
        assertFalse(server.dmChatAuthorized("127.0.0.1", ""));
        assertFalse(server.dmChatAuthorized("127.0.0.1", null));

        // The socket refuses a wrong or missing token, also next to a valid player login.
        for (String wrong : List.of("", "wrong", token.substring(1))) {
            Inbox inbox = new Inbox();
            assertThrows(Exception.class, () -> connectDmChat(wrong, inbox), "Refused before the upgrade: " + wrong);
        }
        String alice = cookie("alice");
        Inbox forged = new Inbox();
        WebSocket forgedWs = http.newWebSocketBuilder().header("Cookie", alice)
                .buildAsync(URI.create("ws://127.0.0.1:" + port + "/ws?dm-chat=wrong"), forged).orTimeout(5, TimeUnit.SECONDS).join();
        assertEquals(1008, forged.closed.get(5, TimeUnit.SECONDS), "A player cookie does not unlock a wrong DM chat token");
        assertTrue(forged.all.isEmpty());
        forgedWs.abort();

        // A non-loopback connection with the right token is refused (when this machine has a non-loopback address).
        java.net.InetAddress external = nonLoopbackAddress();
        if (external != null) {
            String host = external instanceof java.net.Inet6Address ? "[" + external.getHostAddress().replaceAll("%.*", "") + "]"
                    : external.getHostAddress();
            Inbox remote = new Inbox();
            assertThrows(Exception.class, () -> http.newWebSocketBuilder()
                    .buildAsync(URI.create("ws://" + host + ":" + port + "/ws?dm-chat=" + token), remote)
                    .orTimeout(5, TimeUnit.SECONDS).join());
            assertNotEquals(200, http.send(HttpRequest.newBuilder(URI.create("http://" + host + ":" + port + "/api/chat-cards/none"))
                    .header("Authorization", "Bearer " + token).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        }

        // Not a player: no roster entry, no player slot, no login claim, no player HTTP route.
        Inbox dm = new Inbox();
        WebSocket dmWs = connectDmChat(token, dm);
        JsonNode hello = dm.next("dmChatHello");
        assertEquals(OnlineProtocol.VERSION, hello.path("protocol").asInt());
        assertEquals(campaign.getId(), hello.path("campaignId").asText());
        assertEquals(200, hello.path("historyLimit").asInt());
        assertFalse(hello.has("playerId"));
        assertEquals(0, server.roster().stream().mapToInt(OnlineSessionServer.RosterEntry::connections).sum());
        Inbox aliceInbox = new Inbox(), bobInbox = new Inbox();
        WebSocket aliceWs = connectPlayer(alice, aliceInbox);
        WebSocket bobWs = connectPlayer(cookie("bob"), bobInbox);
        try {
            aliceInbox.next("hello");
            bobInbox.next("hello");
            assertFalse(bobInbox.closed.isDone(), "Both player slots stay free for players");
            assertEquals(2, server.roster().stream().mapToInt(OnlineSessionServer.RosterEntry::connections).sum());
            JsonNode roster = dm.next("roster");
            while (roster.path("players").findValues("connections").stream().mapToInt(JsonNode::asInt).sum() < 2) roster = dm.next("roster");
            assertEquals(2, roster.path("players").size(), "The page gets the players' roster for its recipient list");
            String bearer = "Bearer " + token;
            campaign.getActors().add(Campaign.Actor.builder().id("hero").name("Hero").ownerId("alice").build());
            store.saveSheet(campaign.getId(), "hero", "{\"name\":\"Hero\"}");
            assertNotEquals(200, get("/api/sheet/hero", "Authorization", bearer).statusCode());
            assertNotEquals(200, get("/api/preferences", "Authorization", bearer).statusCode());
            assertNotEquals(200, get("/api/death-move/hero", "Authorization", bearer).statusCode());
            assertNotEquals(200, http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/chat-cards"))
                    .header("Authorization", bearer).POST(HttpRequest.BodyPublishers.ofString(
                            "{\"actorId\":\"hero\",\"category\":\"gold\",\"quantity\":1}")).build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
        } finally {
            aliceWs.abort();
            bobWs.abort();
            dmWs.abort();
        }
    }

    private static java.net.InetAddress nonLoopbackAddress() throws Exception {
        for (var nic : java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
            if (!nic.isUp() || nic.isLoopback()) continue;
            for (var address : java.util.Collections.list(nic.getInetAddresses()))
                if (address instanceof java.net.Inet4Address && !address.isLoopbackAddress() && !address.isLinkLocalAddress())
                    return address;
        }
        return null;
    }

    @Test
    void grantIsRevokedWhenHostingStopsAndRenewedOnTheNextStart() throws Exception {
        String token = token();
        Inbox dm = new Inbox();
        WebSocket ws = connectDmChat(token, dm);
        dm.next("dmHistory");
        server.stop();
        assertEquals("Session ended", dm.next("kicked").path("reason").asText());
        assertTrue(refused(dm, ws), "The open page is closed when hosting stops");
        assertFalse(server.dmChatAuthorized("127.0.0.1", token));
        assertThrows(IllegalStateException.class, server::dmChatUrl);
        server.start();
        String renewed = token();
        assertNotEquals(token, renewed);
        assertFalse(server.dmChatAuthorized("127.0.0.1", token));
        assertThrows(Exception.class, () -> connectDmChat(token, new Inbox()));
        Inbox again = new Inbox();
        WebSocket next = connectDmChat(renewed, again);
        again.next("dmChatHello");
        next.abort();
    }

    @Test
    void thePageCannotActAsAPlayerAndPlayersCannotReachDmCommands() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("hero").name("Hero").ownerId("alice").build());
        Inbox dm = new Inbox(), alice = new Inbox();
        WebSocket dmWs = connectDmChat(token(), dm);
        WebSocket aliceWs = connectPlayer(cookie("alice"), alice);
        try {
            dm.next("dmHistory");
            alice.next("hello");
            // Player message types from the DM page are refused and deliver nothing.
            for (String forged : List.of(
                    "{\"type\":\"chat\",\"text\":\"I am Alice\",\"actorId\":\"hero\"}",
                    "{\"type\":\"roll\",\"expression\":\"1d6\",\"actorId\":\"hero\"}",
                    "{\"type\":\"chatActions\",\"id\":1,\"ts\":1,\"actions\":[]}",
                    "{\"type\":\"command\",\"kind\":\"move\",\"cmdId\":\"x\",\"tokenId\":\"t\",\"x\":1,\"y\":1}")) {
                dmWs.sendText(forged, true).join();
                assertTrue(dm.next("error").path("message").asText().contains("cannot send"), forged);
            }
            // Player fields on a DM command are ignored: the message is the DM's.
            ObjectNode chat = cmd("dmChat").put("text", "From the DM").put("fromId", "alice").put("actorId", "hero").put("from", "Alice");
            assertTrue(command(dmWs, dm, chat).path("ok").asBoolean());
            JsonNode seen = alice.next("chat");
            assertEquals("dm", seen.path("fromId").asText());
            assertEquals("DM", seen.path("from").asText());
            assertFalse(seen.has("actorId"));
            assertTrue(dmMessages.stream().noneMatch(m -> "alice".equals(m.path("fromId").asText())));

            // Players cannot use DM commands.
            server.dmChat("keep me", null);
            JsonNode kept = alice.next("chat");
            for (ObjectNode forged : List.of(cmd("dmChat").put("text", "as DM"), cmd("dmEmote").put("text", "waves"),
                    cmd("dmRoll").put("expression", "1d6").put("secret", true), cmd("dmReaction").put("trait", "Agility"),
                    cmd("dmGold").put("amount", 5), cmd("dmDelete").put("id", kept.path("id").asLong()).put("ts", kept.path("ts").asLong()))) {
                aliceWs.sendText(forged.toString(), true).join();
                assertEquals("Unknown message", alice.next("error").path("message").asText(), forged.toString());
            }
            assertTrue(store.historyTail(campaign.getId(), 50).stream().anyMatch(m -> m.path("id").equals(kept.path("id"))));
            assertTrue(store.historyTail(campaign.getId(), 50).stream().noneMatch(m -> "as DM".equals(m.path("text").asText())));
        } finally {
            dmWs.abort();
            aliceWs.abort();
        }
    }

    // ---- stream and history ----

    @Test
    void streamMatchesTheNativeDmStreamForEveryMessageKind() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("hero").name("Hero").ownerId("alice").build());
        store.saveSheet(campaign.getId(), "hero", "{\"name\":\"Hero\",\"gold\":0}");
        Inbox dm = new Inbox(), alice = new Inbox(), bob = new Inbox();
        WebSocket dmWs = connectDmChat(token(), dm);
        String aliceCookie = cookie("alice");
        WebSocket aliceWs = connectPlayer(aliceCookie, alice);
        WebSocket bobWs = connectPlayer(cookie("bob"), bob);
        try {
            dm.next("dmHistory");
            alice.next("hello");
            bob.next("hello");
            dmMessages.clear();

            aliceWs.sendText("{\"type\":\"chat\",\"text\":\"Public\"}", true).join();
            JsonNode publicChat = alice.next("chat");
            aliceWs.sendText("{\"type\":\"chat\",\"text\":\"To the DM\",\"toId\":\"dm\"}", true).join();
            alice.next("chat");
            aliceWs.sendText("{\"type\":\"chat\",\"text\":\"Private to Bob\",\"toId\":\"bob\"}", true).join();
            JsonNode privateChat = bob.find("chat", m -> "Private to Bob".equals(m.path("text").asText()));
            aliceWs.sendText("{\"type\":\"roll\",\"expression\":\"2d12\"}", true).join();
            JsonNode playerRoll = alice.next("roll");
            assertNull(server.dmRoll("2d6+3", null, true));
            JsonNode masked = alice.next("roll");
            assertFalse(masked.has("secretReal"));
            // A player's action report becomes a chatActions summary.
            ObjectNode report = MAPPER.createObjectNode().put("type", "chatActions")
                    .put("id", playerRoll.path("id").asLong()).put("ts", playerRoll.path("ts").asLong());
            report.putArray("actions").addObject().put("label", "Gain 1 Hope").put("disabled", false).put("detail", "");
            aliceWs.sendText(report.toString(), true).join();
            awaitSize(() -> (int) dmMessages.stream().filter(m -> "chatActions".equals(m.path("type").asText())).count(), 1);
            // Updates of a public roll and a public message; a player-to-player whisper's update stays off the page.
            ObjectNode rollEntry = ((ObjectNode) store.historyEntry(campaign.getId(), playerRoll.path("id").asLong(), playerRoll.path("ts").asLong())).deepCopy();
            rollEntry.put("total", 99);
            server.broadcastRollUpdate(rollEntry);
            ObjectNode chatEntry = ((ObjectNode) store.historyEntry(campaign.getId(), publicChat.path("id").asLong(), publicChat.path("ts").asLong())).deepCopy();
            chatEntry.put("text", "Public (edited)");
            server.broadcastChatUpdate(chatEntry);
            ObjectNode whisperEntry = ((ObjectNode) store.historyEntry(campaign.getId(), privateChat.path("id").asLong(), privateChat.path("ts").asLong())).deepCopy();
            server.broadcastChatUpdate(whisperEntry);
            // A DM gold offer and a grab change the stock.
            assertNull(server.dmOfferGold(30, null));
            JsonNode offer = alice.next("chat");
            var grab = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/chat-cards/"
                            + offer.path("sharedCard").path("cardId").asText() + "/grab"))
                    .header("Cookie", aliceCookie).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"actorId\":\"hero\",\"quantity\":10}")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, grab.statusCode(), grab.body());
            // Each changed stock reaches the page as the native listener sees it (the grabbing actor, then the DM's offers "").
            awaitSize(() -> (int) dm.all.stream().filter(m -> "cardStock".equals(m.path("type").asText())).count(), stockChanges.size());
            assertEquals(stockChanges, dm.all.stream().filter(m -> "cardStock".equals(m.path("type").asText()))
                    .map(m -> m.path("actorId").asText()).toList());
            assertTrue(stockChanges.contains(""));
            assertNull(server.dmDeleteMessage(publicChat.path("id").asLong(), publicChat.path("ts").asLong()));
            awaitSize(() -> (int) dmMessages.stream().filter(m -> "chatDeleted".equals(m.path("type").asText())).count(), 1);

            List<JsonNode> expected = dmMessages.stream().filter(m -> !("chatUpdate".equals(m.path("type").asText())
                    && "bob".equals(m.path("message").path("toId").asText()))).toList();
            assertEquals(dmMessages.size() - 1, expected.size(), "The native panel still gets the whisper update (unchanged): " + dmMessages);
            List<String> kinds = expected.stream().map(m -> m.path("type").asText()).distinct().toList();
            for (String kind : List.of("chat", "roll", "chatActions", "rollUpdate", "chatUpdate", "chatDeleted"))
                assertTrue(kinds.contains(kind), "Covers " + kind + ": " + kinds);
            awaitSize(() -> (int) dm.events().stream().filter(m -> !"cardStock".equals(m.path("type").asText())).count(), expected.size());
            List<JsonNode> received = dm.events().stream().filter(m -> !"cardStock".equals(m.path("type").asText())).toList();
            assertEquals(normalized(expected), normalized(received), "Same events, order and fields as the native DM stream");
            assertTrue(received.stream().noneMatch(m -> m.toString().contains("Private to Bob")), "Never player-to-player whispers");
            JsonNode secret = received.stream().filter(m -> m.path("secret").asBoolean()).findFirst().orElseThrow();
            assertEquals(3, secret.path("secretReal").path("total").asInt() - secret.path("secretReal").path("rolls").get(0).asInt()
                    - secret.path("secretReal").path("rolls").get(1).asInt(), "secretReal stays unmasked for the DM");
            assertTrue(received.stream().anyMatch(m -> "To the DM".equals(m.path("text").asText())));
        } finally {
            dmWs.abort();
            aliceWs.abort();
            bobWs.abort();
        }
    }

    @Test
    void historyIsTheDmHistoryOf200WithActionsSecretValuesAndPortraits() throws Exception {
        Campaign.Actor hero = Campaign.Actor.builder().id("hero").name("Hero").ownerId("alice").build();
        hero.setArtwork("portrait-one");
        campaign.getActors().add(hero);
        Path art = store.artworkPath(campaign.getId(), "portrait-one");
        Files.createDirectories(art.getParent());
        Files.write(art, new byte[]{1, 2, 3});
        for (int i = 0; i < 230; i++) {
            ObjectNode entry = MAPPER.createObjectNode().put("id", 10_000 + i).put("type", "chat").put("ts", 1_000_000L + i)
                    .put("fromId", "alice").put("from", "Hero").put("text", "Line " + i);
            if (i == 229) entry.put("fromArtwork", "/a/portrait-one.img");
            if (i == 228) entry.put("toId", "bob").put("to", "Bob");
            if (i == 227) entry.put("toId", "dm").put("to", "Gamemaster");
            store.appendHistory(campaign.getId(), entry);
        }
        assertEquals(404, get("/a/portrait-one.img").statusCode(), "Not yet registered");
        assertNull(server.dmRoll("1d20+5", null, true));
        Inbox alice = new Inbox();
        WebSocket aliceWs = connectPlayer(cookie("alice"), alice);
        try {
            alice.next("hello");
            JsonNode last = store.historyTail(campaign.getId(), 1).getFirst();
            ObjectNode report = MAPPER.createObjectNode().put("type", "chatActions")
                    .put("id", last.path("id").asLong()).put("ts", last.path("ts").asLong());
            report.putArray("actions").addObject().put("label", "Reroll").put("disabled", false).put("detail", "");
            aliceWs.sendText(report.toString(), true).join();
            awaitSize(() -> dmMessages.size(), 2);

            Inbox dm = new Inbox();
            WebSocket dmWs = connectDmChat(token(), dm);
            JsonNode history = dm.next("dmHistory").path("messages");
            assertEquals(normalized(server.dmHistory(200)), normalized(history));
            assertEquals(199, history.size(), "The last 200 entries, without the player-to-player whisper");
            for (JsonNode entry : history) assertNotEquals("bob", entry.path("toId").asText());
            JsonNode secret = history.get(history.size() - 1);
            assertTrue(secret.path("secret").asBoolean());
            assertEquals(5, secret.path("secretReal").path("total").asInt() - secret.path("secretReal").path("rolls").get(0).asInt());
            assertEquals("Reroll", secret.path("dmActions").get(0).path("actions").get(0).path("label").asText());
            assertEquals("Alice", secret.path("dmActions").get(0).path("name").asText());
            assertTrue(history.get(0).path("dmActions").isArray());
            assertEquals(200, get("/a/portrait-one.img").statusCode(), "History portraits are served to the page");
            dmWs.abort();
        } finally {
            aliceWs.abort();
        }
    }

    // ---- commands ----

    @Test
    void commandsRunTheDmMethodsWithTheirChecks() throws Exception {
        Inbox dm = new Inbox(), alice = new Inbox();
        WebSocket dmWs = connectDmChat(token(), dm);
        WebSocket aliceWs = connectPlayer(cookie("alice"), alice);
        try {
            dm.next("dmHistory");
            alice.next("hello");
            dm.next("roster");

            // Chat to Everyone and to one connected player; refuse unknown and offline recipients.
            JsonNode ok = command(dmWs, dm, cmd("dmChat").put("text", "Hello table").put("reqId", "r1"));
            assertEquals("r1", ok.path("reqId").asText());
            assertEquals("dmChat", ok.path("command").asText());
            assertTrue(ok.path("ok").asBoolean());
            JsonNode said = alice.next("chat");
            assertEquals("Hello table", said.path("text").asText());
            assertFalse(said.has("toId"));
            assertEquals(said, dm.find("chat", m -> m.path("id").equals(said.path("id"))));
            assertTrue(command(dmWs, dm, cmd("dmChat").put("text", "Psst").put("toId", "alice")).path("ok").asBoolean());
            JsonNode whisper = alice.next("chat");
            assertEquals("alice", whisper.path("toId").asText());
            assertEquals("Alice", whisper.path("to").asText());
            JsonNode offline = command(dmWs, dm, cmd("dmChat").put("text", "Psst").put("toId", "bob").put("reqId", 7));
            assertFalse(offline.path("ok").asBoolean());
            assertEquals(7, offline.path("reqId").asInt());
            assertEquals("Whisper recipient is offline. Choose another recipient.", offline.path("error").asText());
            assertTrue(command(dmWs, dm, cmd("dmChat").put("text", "x").put("toId", "nobody")).path("error").asText().contains("not found"));
            assertTrue(command(dmWs, dm, cmd("dmChat").put("text", "x").put("toId", "dm")).path("error").asText().contains("not found"));
            assertEquals("Enter a message first.", command(dmWs, dm, cmd("dmChat").put("text", "  ")).path("error").asText());
            assertTrue(command(dmWs, dm, cmd("dmChat").put("text", 5)).path("error").asText().contains("Invalid"));

            // Emote in the DM's name, public and whispered, in the emote style.
            assertTrue(command(dmWs, dm, cmd("dmEmote").put("text", " waves at the party ")).path("ok").asBoolean());
            JsonNode emote = alice.next("chat");
            assertTrue(emote.path("emote").asBoolean());
            assertEquals("dm", emote.path("fromId").asText());
            assertEquals("Gamemaster waves at the party", emote.path("text").asText());
            assertTrue(store.historyTail(campaign.getId(), 1).getFirst().path("emote").asBoolean(), "Persisted like a player emote");
            assertTrue(command(dmWs, dm, cmd("dmEmote").put("text", "nods").put("toId", "alice")).path("ok").asBoolean());
            assertEquals("alice", alice.next("chat").path("toId").asText());
            assertEquals("Use /em followed by an action.", command(dmWs, dm, cmd("dmEmote").put("text", "")).path("error").asText());
            assertFalse(command(dmWs, dm, cmd("dmEmote").put("text", "x").put("toId", "bob")).path("ok").asBoolean());

            // Rolls, public and secret.
            assertTrue(command(dmWs, dm, cmd("dmRoll").put("expression", "2d6+1")).path("ok").asBoolean());
            JsonNode roll = alice.next("roll");
            assertEquals("2d6+1", roll.path("expression").asText());
            assertTrue(command(dmWs, dm, cmd("dmRoll").put("expression", "1d20+4").put("secret", true).put("toId", "alice")).path("ok").asBoolean());
            JsonNode masked = alice.next("roll");
            assertTrue(masked.path("secret").asBoolean());
            assertEquals(0, masked.path("total").asInt());
            assertFalse(masked.has("secretReal"));
            JsonNode real = dm.find("roll", m -> m.path("id").equals(masked.path("id")));
            assertEquals("1d20+4", real.path("secretReal").path("expression").asText());
            assertEquals("Enter dice such as 2d6+3 first.", command(dmWs, dm, cmd("dmRoll").put("expression", " ")).path("error").asText());
            assertFalse(command(dmWs, dm, cmd("dmRoll").put("expression", "banana")).path("ok").asBoolean());
            assertFalse(command(dmWs, dm, cmd("dmRoll").put("expression", "1d6").put("secret", "yes")).path("ok").asBoolean());
            assertEquals("Whisper recipient is offline. Choose another recipient.",
                    command(dmWs, dm, cmd("dmRoll").put("expression", "1d6").put("toId", "bob")).path("error").asText());

            // Reaction prompt (trait names in any case) and gold offers.
            assertTrue(command(dmWs, dm, cmd("dmReaction").put("trait", "agility")).path("ok").asBoolean());
            JsonNode prompt = alice.next("chat");
            assertEquals("Agility", prompt.path("reactionPrompt").path("trait").asText());
            assertEquals("Agility Reaction Roll", prompt.path("text").asText());
            assertTrue(command(dmWs, dm, cmd("dmReaction").put("trait", "Luck")).path("error").asText().startsWith("Use /reaction"));
            assertTrue(command(dmWs, dm, cmd("dmGold").put("amount", 500)).path("ok").asBoolean());
            JsonNode gold = alice.next("chat").path("sharedCard");
            assertEquals("gold", gold.path("category").asText());
            assertEquals(500, gold.path("available").asInt());
            assertTrue(gold.path("fromDm").asBoolean());
            assertTrue(command(dmWs, dm, cmd("dmGold").put("amount", 5).put("toId", "alice")).path("ok").asBoolean());
            assertEquals("alice", alice.next("chat").path("toId").asText());
            for (ObjectNode bad : List.of(cmd("dmGold").put("amount", 0), cmd("dmGold").put("amount", "5"), cmd("dmGold").put("amount", 1.5),
                    cmd("dmGold").put("amount", 1_000_000_000)))
                assertEquals("Enter a whole amount of gold, such as /gold 500.", command(dmWs, dm, bad).path("error").asText());

            // Delete for everyone.
            assertTrue(command(dmWs, dm, cmd("dmDelete").put("id", said.path("id").asLong()).put("ts", said.path("ts").asLong())).path("ok").asBoolean());
            JsonNode deleted = alice.next("chatDeleted");
            assertEquals(said.path("id").asLong(), deleted.path("id").asLong());
            assertEquals(deleted, dm.find("chatDeleted", m -> true));
            assertTrue(command(dmWs, dm, cmd("dmDelete").put("id", said.path("id").asLong()).put("ts", said.path("ts").asLong()))
                    .path("error").asText().contains("no longer exists"));
            assertEquals("Invalid chat message reference.", command(dmWs, dm, cmd("dmDelete").put("id", "x")).path("error").asText());

            // Every accepted command also reached the native DM stream, unchanged.
            assertTrue(dmMessages.stream().anyMatch(m -> m.path("emote").asBoolean() && "dm".equals(m.path("fromId").asText())));
            assertTrue(dmMessages.stream().anyMatch(m -> "chatDeleted".equals(m.path("type").asText())));

            dmWs.sendText("{\"type\":\"clockSync\",\"id\":3,\"clientSent\":1}", true).join();
            assertEquals(3, dm.next("clockSync").path("id").asInt());
            dmWs.sendText("{\"type\":\"pong\",\"id\":0}", true).join();
            dmWs.sendText("{\"type\":\"nonsense\"}", true).join();
            assertTrue(dm.next("error").path("message").asText().contains("cannot send"));
        } finally {
            dmWs.abort();
            aliceWs.abort();
        }
    }

    @Test
    void cardStockIsReadableForCardsTheDmCanSee() throws Exception {
        Inbox dm = new Inbox(), alice = new Inbox();
        WebSocket dmWs = connectDmChat(token(), dm);
        WebSocket aliceWs = connectPlayer(cookie("alice"), alice);
        try {
            dm.next("dmHistory");
            alice.next("hello");
            assertTrue(command(dmWs, dm, cmd("dmGold").put("amount", 40)).path("ok").asBoolean());
            String publicCard = alice.next("chat").path("sharedCard").path("cardId").asText();
            assertTrue(command(dmWs, dm, cmd("dmGold").put("amount", 7).put("toId", "alice")).path("ok").asBoolean());
            String whisperedCard = alice.next("chat").path("sharedCard").path("cardId").asText();
            String bearer = "Bearer " + token();
            var stock = get("/api/chat-cards/" + publicCard, "Authorization", bearer);
            assertEquals(200, stock.statusCode(), stock.body());
            assertEquals(40, MAPPER.readTree(stock.body()).path("available").asInt());
            assertEquals(7, MAPPER.readTree(get("/api/chat-cards/" + whisperedCard, "Authorization", bearer).body()).path("available").asInt());
            assertEquals(404, get("/api/chat-cards/missing", "Authorization", bearer).statusCode());
            assertEquals(401, get("/api/chat-cards/" + publicCard).statusCode());
            assertEquals(403, get("/api/chat-cards/" + publicCard, "Authorization", "Bearer wrong").statusCode());
            server.stop();
            server.start();
            assertEquals(403, get("/api/chat-cards/" + publicCard, "Authorization", bearer).statusCode(), "Revoked with the session");
        } finally {
            dmWs.abort();
            aliceWs.abort();
        }
    }
}
