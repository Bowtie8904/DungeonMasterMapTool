package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Physical (3D tray) dice over the socket: the table switch, thrown rolls, their reports, fallbacks and hidden dice. */
class OnlineServerPhysicalDiceTest extends OnlineServerTestBase {
    private final AtomicLong now = new AtomicLong(1_000_000);

    private DiceThrowService throwsService() {
        return server.session().diceThrows;
    }

    private void ready(WebSocket ws) {
        ws.sendText("{\"type\":\"diceReady\",\"ready\":true}", true).join();
    }

    private void send(WebSocket ws, ObjectNode message) {
        ws.sendText(message.toString(), true).join();
    }

    private static ObjectNode roll(String expression) {
        return MAPPER.createObjectNode().put("type", "roll").put("expression", expression);
    }

    private static ObjectNode result(JsonNode diceThrow, Integer... values) {
        ObjectNode result = MAPPER.createObjectNode().put("type", "diceResult").put("throwId", diceThrow.path("throwId").asText())
                .put("settledTick", diceThrow.path("startTick").asLong() + 300);
        for (Integer value : values) result.withArray("values").add(value);
        return result;
    }

    /** Waits until the host handled the socket's earlier messages (it answers a clock sync after them). */
    private void settle(WebSocket ws, Inbox inbox) throws Exception {
        ws.sendText("{\"type\":\"clockSync\",\"id\":42,\"clientSent\":1}", true).join();
        inbox.next("clockSync", node -> node.path("id").asInt() == 42, "No clock sync");
    }

    private boolean received(Inbox inbox, String type) {
        return inbox.all.stream().anyMatch(node -> type.equals(node.path("type").asText()));
    }

    @Test
    void theTableSwitchIsInTheHelloPersistedAndBroadcast() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            assertTrue(inbox.next("hello").path("physicalDice").asBoolean());
            server.setPhysicalDice(false);
            assertFalse(inbox.next("diceTable").path("enabled").asBoolean());
            assertFalse(store.load(campaign.getId()).isPhysicalDice());
            assertTrue(MAPPER.readValue("{\"name\":\"Legacy\"}", Campaign.class).isPhysicalDice());
            // With the table off, a ready player's roll is rolled at once.
            ready(ws);
            send(ws, roll("2d12+2").put("kind", "duality"));
            assertFalse(inbox.next("roll").has("throwId"));
            assertFalse(received(inbox, "diceThrow"));
        } finally { ws.abort(); }
    }

    @Test
    void aReadyRollersRollWaitsForTheirOwnDice() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            inbox.next("hello");
            send(ws, roll("1d6"));
            assertFalse(inbox.next("roll").has("throwId"), "a browser that is not ready rolls instantly");
            ready(ws);
            send(ws, roll("2d12+1d6+2").put("kind", "duality"));
            JsonNode thrown = inbox.next("diceThrow");
            assertEquals(playerId(), thrown.path("rollerId").asText());
            assertEquals(3, thrown.path("dice").size());
            assertEquals(List.of("hope", "fear", "other"), thrown.path("dice").findValuesAsText("role"));
            assertEquals("#d9a93a", thrown.path("dice").get(0).path("design").path("body").asText());
            assertFalse(thrown.path("dice").get(0).has("hidden"));
            assertEquals(4.0, thrown.path("dice").get(0).path("start").path("p").get(1).asDouble());
            send(ws, result(thrown, 7, 3));
            settle(ws, inbox);
            assertEquals(1, inbox.all.stream().filter(node -> "roll".equals(node.path("type").asText())).count(),
                    "a report with the wrong number of dice is ignored");
            send(ws, result(thrown, 7, 3, 6));
            JsonNode rolled = inbox.next("roll");
            assertEquals(thrown.path("throwId").asText(), rolled.path("throwId").asText());
            assertEquals(List.of(7, 3, 6), List.of(rolled.path("rolls").get(0).asInt(), rolled.path("rolls").get(1).asInt(),
                    rolled.path("rolls").get(2).asInt()));
            assertEquals(18, rolled.path("total").asInt());
            assertEquals("duality", rolled.path("kind").asText());
            // A second report of the same throw posts nothing more.
            send(ws, result(thrown, 1, 1, 1));
            settle(ws, inbox);
            assertEquals(1, inbox.all.stream().filter(node -> node.path("throwId").asText().equals(thrown.path("throwId").asText())
                    && "roll".equals(node.path("type").asText())).count());
        } finally { ws.abort(); }
    }

    private static ObjectNode comboRoll() {
        ObjectNode combo = roll("2d6").put("source", "damage");
        combo.putObject("damageRules").put("comboDie", 6);
        var parts = combo.putArray("contributions");
        parts.addObject().put("label", "Weapon").put("expression", "2d6");
        parts.addObject().put("label", "Combo Strike").put("expression", "0").put("combo", "Combo Dice");
        return combo;
    }

    @Test
    void comboDiceAreThrownInFollowUpThrowsBeforeTheCardIsPosted() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            inbox.next("hello");
            ready(ws);
            send(ws, comboRoll());
            JsonNode first = inbox.next("diceThrow");
            assertEquals(4, first.path("dice").size(), "the damage dice and the first two Combo Dice");
            send(ws, result(first, 3, 4, 2, 5));
            JsonNode second = inbox.next("diceThrow", node -> !first.path("throwId").asText().equals(node.path("throwId").asText()),
                    "No follow-up throw");
            assertEquals(playerId(), second.path("rollerId").asText());
            assertEquals(1, second.path("dice").size());
            settle(ws, inbox);
            assertFalse(received(inbox, "roll"), "the card waits for the last throw");
            send(ws, result(second, 1));
            JsonNode rolled = inbox.next("roll");
            assertEquals(second.path("throwId").asText(), rolled.path("throwId").asText());
            assertEquals(15, rolled.path("total").asInt());
            assertEquals(5, rolled.path("rolls").size());

            // The table turned off while a follow-up rolls: the host rolls the rest, keeping the thrown faces.
            send(ws, comboRoll());
            JsonNode again = inbox.next("diceThrow", node -> !List.of(first.path("throwId").asText(), second.path("throwId").asText())
                    .contains(node.path("throwId").asText()), "No throw");
            send(ws, result(again, 6, 6, 1, 1));
            inbox.next("diceThrow", node -> !List.of(first.path("throwId").asText(), second.path("throwId").asText(),
                    again.path("throwId").asText()).contains(node.path("throwId").asText()), "No follow-up throw");
            server.setPhysicalDice(false);
            JsonNode hosted = inbox.next("roll", node -> !second.path("throwId").asText().equals(node.path("throwId").asText()), "No roll");
            assertEquals(List.of(6, 6, 1, 1), List.of(hosted.path("rolls").get(0).asInt(), hosted.path("rolls").get(1).asInt(),
                    hosted.path("rolls").get(2).asInt(), hosted.path("rolls").get(3).asInt()));
        } finally { ws.abort(); }
    }

    @Test
    void anotherPlayersReportSettlesTheThrowWhenTheRollerLeaves() throws Exception {
        Campaign.Player bob = Campaign.Player.builder().name("Bob").passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build();
        campaign.getPlayers().add(bob);
        Inbox rollerInbox = new Inbox(), otherInbox = new Inbox();
        WebSocket roller = connect(cookie(), rollerInbox);
        WebSocket other = connect(playerCookie(bob), otherInbox);
        try {
            rollerInbox.next("hello");
            otherInbox.next("hello");
            ready(roller);
            ready(other);
            settle(roller, rollerInbox);
            send(roller, roll("2d8"));
            JsonNode thrown = otherInbox.next("diceThrow");
            send(other, result(thrown, 5, 2));
            settle(other, otherInbox);
            assertFalse(received(otherInbox, "roll"), "only the roller's report settles the throw");
            roller.abort();
            JsonNode rolled = otherInbox.next("roll");
            assertEquals(thrown.path("throwId").asText(), rolled.path("throwId").asText());
            assertEquals(7, rolled.path("total").asInt());
        } finally {
            roller.abort();
            other.abort();
        }
    }

    @Test
    void withoutReportTheHostRollsAfterTheTimeoutAndLateClientsGetPendingThrows() throws Exception {
        throwsService().clock = now::get;
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        WebSocket late = null;
        try {
            inbox.next("hello");
            ready(ws);
            send(ws, roll("3d10"));
            JsonNode thrown = inbox.next("diceThrow");
            Inbox lateInbox = new Inbox();
            late = connect(cookie, lateInbox);
            lateInbox.next("hello");
            assertEquals(thrown.path("throwId").asText(), lateInbox.next("diceThrow").path("throwId").asText());
            now.addAndGet(10_000);
            throwsService().expire();
            settle(ws, inbox);
            assertFalse(received(inbox, "roll"));
            now.addAndGet(6_000);
            throwsService().expire();
            JsonNode rolled = inbox.next("roll");
            assertEquals(thrown.path("throwId").asText(), rolled.path("throwId").asText());
            assertEquals(3, rolled.path("rolls").size());
        } finally {
            ws.abort();
            if (late != null) late.abort();
        }
    }

    @Test
    void dmSecretRollsHideTheirDiceFromPlayersAndTakeTheFirstReport() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            inbox.next("hello");
            assertNull(server.dmRoll("1d20+3", null, true));
            assertFalse(inbox.next("roll").has("throwId"), "no browser is ready: the DM's roll is instant");
            assertFalse(received(inbox, "diceThrow"));
            ready(ws);
            settle(ws, inbox);
            assertNull(server.dmRoll("1d20+3", null, true));
            JsonNode thrown = inbox.next("diceThrow");
            assertEquals("dm", thrown.path("rollerId").asText());
            assertTrue(thrown.path("dice").get(0).path("hidden").asBoolean());
            assertEquals("#e8e0cc", thrown.path("dice").get(0).path("design").path("body").asText());
            send(ws, result(thrown, 17));
            JsonNode rolled = inbox.next("roll");
            assertTrue(rolled.path("secret").asBoolean());
            assertEquals(0, rolled.path("total").asInt());
            assertFalse(rolled.has("secretReal"));
            JsonNode dm = dmMessages.stream().filter(node -> thrown.path("throwId").asText().equals(node.path("throwId").asText()))
                    .findFirst().orElseThrow();
            assertEquals(20, dm.path("secretReal").path("total").asInt());
            assertEquals(17, dm.path("secretReal").path("rolls").get(0).asInt());
        } finally { ws.abort(); }
    }

    @Test
    void whisperedThrowsAreHiddenFromPlayersOutsideTheWhisper() throws Exception {
        Campaign.Player bob = Campaign.Player.builder().name("Bob").passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build();
        campaign.getPlayers().add(bob);
        Inbox aliceInbox = new Inbox(), bobInbox = new Inbox();
        WebSocket alice = connect(cookie(), aliceInbox);
        WebSocket bobSocket = connect(harness.cookie(bob.getId()), bobInbox);
        try {
            aliceInbox.next("hello");
            bobInbox.next("hello");
            ready(alice);
            send(alice, roll("1d8").put("whisper", true));
            JsonNode own = aliceInbox.next("diceThrow");
            assertFalse(own.path("dice").get(0).has("hidden"));
            assertTrue(bobInbox.next("diceThrow").path("dice").get(0).path("hidden").asBoolean());
            send(alice, roll("1d8").put("toId", bob.getId()));
            assertFalse(bobInbox.next("diceThrow").path("dice").get(0).has("hidden"), "the addressee sees the numbers");
        } finally {
            alice.abort();
            bobSocket.abort();
        }
    }

    private HttpResponse<String> preferences(String cookie, String token, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/preferences"));
        if (cookie != null) request.header("Cookie", cookie);
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (body == null) request.GET();
        else request.header("Content-Type", "application/json").PUT(HttpRequest.BodyPublishers.ofString(body));
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void diceDesignsArePlayerPreferencesCopiedOntoTheirDice() throws Exception {
        String cookie = cookie();
        JsonNode initial = MAPPER.readTree(preferences(cookie, null, null).body());
        assertEquals("#4b3279", initial.path("diceDesigns").path("fear").path("body").asText());
        assertEquals("card", initial.path("domainCardView").asText());
        String designs = """
                {"diceDesigns":{"hope":{"body":"#112233","ink":"#FFFFFF","finish":"metal"},
                 "fear":{"body":"#445566","ink":"#000000","finish":"glass"},"other":{"body":"#778899","ink":"#000000","finish":"matte"}}}""";
        assertEquals(400, preferences(cookie, null, designs.replace("metal", "chrome")).statusCode());
        assertEquals(400, preferences(cookie, null, "{\"diceDesigns\":{}}").statusCode());
        HttpResponse<String> saved = preferences(cookie, null, designs);
        assertEquals(200, saved.statusCode(), saved.body());
        assertEquals("#ffffff", MAPPER.readTree(saved.body()).path("diceDesigns").path("hope").path("ink").asText());
        assertEquals("metal", store.load(campaign.getId()).player(playerId()).getDiceDesigns().hope().finish());
        assertEquals("card", campaign.player(playerId()).getDomainCardView());
        campaign.getActors().add(Campaign.Actor.builder().id("dice-sheet").name("Sheet").ownerId(playerId()).build());
        String token = URI.create(server.dmSheetUrl("dice-sheet")).getFragment();
        assertEquals(400, preferences(null, token, designs).statusCode());
        assertEquals("#e8e0cc", MAPPER.readTree(preferences(null, token, null).body()).path("diceDesigns").path("hope").path("body").asText());

        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            ready(ws);
            send(ws, roll("2d12").put("kind", "duality"));
            JsonNode thrown = inbox.next("diceThrow");
            assertEquals("#112233", thrown.path("dice").get(0).path("design").path("body").asText());
            assertEquals("glass", thrown.path("dice").get(1).path("design").path("finish").asText());
        } finally { ws.abort(); }
    }

    @Test
    void aDetachedSheetsRollIsThrownAndSettledByThePlayersMapPage() throws Exception {
        String cookie = cookie();
        Inbox mapInbox = new Inbox(), sheetInbox = new Inbox();
        WebSocket map = connect(cookie, mapInbox);
        WebSocket sheet = connect(cookie, sheetInbox);
        try {
            mapInbox.next("hello");
            sheetInbox.next("hello");
            ready(map);
            settle(map, mapInbox);
            // The sheet window has no dice tray (never ready); its player's map page simulates the dice.
            send(sheet, roll("1d20+3"));
            JsonNode thrown = mapInbox.next("diceThrow");
            assertEquals(playerId(), thrown.path("rollerId").asText());
            send(map, result(thrown, 17));
            JsonNode rolled = sheetInbox.next("roll");
            assertEquals(thrown.path("throwId").asText(), rolled.path("throwId").asText());
            assertEquals(20, rolled.path("total").asInt());
        } finally {
            map.abort();
            sheet.abort();
        }
    }

    @Test
    void aPagesOwnDiceAreThrownAndAnsweredWithTheRollersFacesOrRolledAtOnce() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            inbox.next("hello");
            ObjectNode request = MAPPER.createObjectNode().put("type", "throwRequest").put("requestId", "r1");
            request.putArray("sides").add(6).add(6);
            send(ws, request);
            JsonNode instant = inbox.next("throwResult");
            assertEquals("r1", instant.path("requestId").asText());
            assertEquals(2, instant.path("values").size(), "a page that cannot simulate gets the host's dice at once");
            assertFalse(received(inbox, "diceThrow"));
            ready(ws);
            request.put("requestId", "r2");
            send(ws, request);
            JsonNode thrown = inbox.next("diceThrow");
            assertEquals(playerId(), thrown.path("rollerId").asText());
            send(ws, result(thrown, 5, 1));
            JsonNode answer = inbox.next("throwResult", node -> "r2".equals(node.path("requestId").asText()), "No answer");
            assertEquals(List.of(5, 1), List.of(answer.path("values").get(0).asInt(), answer.path("values").get(1).asInt()));
            assertFalse(received(inbox, "roll"), "a page's own dice post no roll card");
        } finally { ws.abort(); }
    }
}
