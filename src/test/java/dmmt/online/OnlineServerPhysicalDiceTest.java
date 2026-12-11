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
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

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

    @Test
    void aPresetIsThrownPrintingItsSideTextsAndAD2AsANumberedCoin() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            inbox.next("hello");
            ready(ws);
            ObjectNode flip = MAPPER.createObjectNode().put("type", "roll").put("preset", "coin");
            flip.putArray("args").add("left").add("right");
            send(ws, flip);
            JsonNode coin = inbox.next("diceThrow");
            assertEquals(2, coin.path("dice").get(0).path("sides").asInt());
            assertEquals("other", coin.path("dice").get(0).path("role").asText());
            assertEquals("[\"left\",\"right\"]", coin.path("dice").get(0).path("faces").toString());
            assertTrue(coin.path("dice").get(0).path("start").path("v").get(1).asDouble() >= 15, "flicked high");
            send(ws, result(coin, 2));
            JsonNode flipped = inbox.next("roll");
            assertEquals("[\"right\"]", flipped.path("preset").path("rows").get(0).path("labels").toString());
            assertEquals(2, flipped.path("total").asInt());
            send(ws, roll("1d2"));
            JsonNode d2 = inbox.next("diceThrow");
            assertFalse(d2.path("dice").get(0).has("faces"));
            send(ws, result(d2, 1));
            assertFalse(inbox.next("roll").has("preset"));
            // A preset card cannot be sent by the player: only the host's resolution makes one.
            ObjectNode forged = roll("1d6");
            forged.putObject(DiceService.PRESET_ROLL).set("preset", dmmt.online.DicePresets.coin().toJson());
            send(ws, forged);
            JsonNode plain = inbox.next("diceThrow");
            send(ws, result(plain, 3));
            assertFalse(inbox.next("roll").has("preset"));
            ObjectNode unknown = MAPPER.createObjectNode().put("type", "roll").put("preset", "nope");
            send(ws, unknown);
            assertEquals(TextCatalog.sharedText("dicePresets.roll.unknown", java.util.Map.of("command", "nope")),
                    inbox.next("error").path("message").asText());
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
                {"diceDesigns":{"hope":{"body":"#112233","ink":"#FFFFFF","finish":"metal","texture":"marble","pattern":"#aabbcc","strength":0.5,"seed":7,"font":"roadrage"},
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
            // The whole design reaches the dice: texture, pattern, strength, variation and number font.
            JsonNode hope = thrown.path("dice").get(0).path("design");
            assertEquals("marble", hope.path("texture").asText());
            assertEquals("#aabbcc", hope.path("pattern").asText());
            assertEquals(0.5, hope.path("strength").asDouble());
            assertEquals(7, hope.path("seed").asInt());
            assertEquals("roadrage", hope.path("font").asText());
        } finally { ws.abort(); }
    }

    @Test
    void browserSettingsAreKeptOnThePlayerAccount() throws Exception {
        String cookie = cookie();
        assertEquals(0, MAPPER.readTree(preferences(cookie, null, null).body()).path("browserSettings").size());
        HttpResponse<String> saved = preferences(cookie, null,
                "{\"browserSettings\":{\"dmmt.diceAboveWindows\":\"1\",\"dmmt.volume\":\"0.3\"}}");
        assertEquals(200, saved.statusCode(), saved.body());
        assertEquals("1", MAPPER.readTree(saved.body()).path("browserSettings").path("dmmt.diceAboveWindows").asText());
        HttpResponse<String> merged = preferences(cookie, null, "{\"browserSettings\":{\"dmmt.volume\":null,\"dmmt.muted\":\"1\"}}");
        assertEquals(200, merged.statusCode(), merged.body());
        assertEquals(java.util.Map.of("dmmt.diceAboveWindows", "1", "dmmt.muted", "1"),
                store.load(campaign.getId()).player(playerId()).getBrowserSettings());
        assertEquals(400, preferences(cookie, null, "{\"browserSettings\":{\"volume\":\"1\"}}").statusCode());
        assertEquals(400, preferences(cookie, null, "{\"browserSettings\":{\"dmmt.volume\":1}}").statusCode());
        assertEquals(400, preferences(cookie, null, "{\"browserSettings\":[]}").statusCode());
        assertEquals(400, preferences(cookie, null,
                "{\"browserSettings\":{\"dmmt.big\":\"" + "x".repeat(BrowserSettings.MAX_VALUE_LENGTH + 1) + "\"}}").statusCode());

        campaign.getActors().add(Campaign.Actor.builder().id("settings-sheet").name("Sheet").ownerId(playerId()).build());
        String token = URI.create(server.dmSheetUrl("settings-sheet")).getFragment();
        assertEquals(400, preferences(null, token, "{\"browserSettings\":{\"dmmt.muted\":\"0\"}}").statusCode());
        assertEquals(0, MAPPER.readTree(preferences(null, token, null).body()).path("browserSettings").size());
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

    /** A {@code diceFrames} message with one frame at tick {@code t} holding one die. */
    private static ObjectNode frames(long t, String key) {
        ObjectNode msg = MAPPER.createObjectNode().put("type", "diceFrames");
        ObjectNode frame = msg.putArray("frames").addObject().put("t", t);
        frame.putArray("d").addArray().add(key).add(1.5).add(2).add(-3).add(0).add(0).add(0.1).add(0.995).add(1);
        frame.putArray("i").addArray().add("floor").add(0.5).add(6).add("matte").add(-0.2);
        return msg;
    }

    /** Waits for the message handed to the DM app's dice tray that matches. */
    private JsonNode tray(Predicate<JsonNode> match) throws InterruptedException {
        long until = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < until) {
            for (JsonNode message : diceTray) if (match.test(message)) return message;
            Thread.sleep(10);
        }
        return fail("The DM app's dice tray got no matching message: " + diceTray);
    }

    private static Predicate<JsonNode> framesAt(long t) {
        return node -> "diceFrames".equals(node.path("type").asText()) && node.path("frames").get(0).path("t").asLong() == t;
    }

    @Test
    void oneReadyPageStreamsItsTrayToTheDmAppWhileItWantsTheDice() throws Exception {
        Campaign.Player bob = Campaign.Player.builder().name("Bob").passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build();
        campaign.getPlayers().add(bob);
        Inbox aliceInbox = new Inbox(), bobInbox = new Inbox();
        WebSocket alice = connect(cookie(), aliceInbox);
        WebSocket bobSocket = connect(harness.cookie(bob.getId()), bobInbox);
        try {
            aliceInbox.next("hello");
            bobInbox.next("hello");
            ready(alice);
            send(alice, frames(4, "a:0"));
            settle(alice, aliceInbox);
            assertFalse(received(aliceInbox, "diceStream"), "nothing streams while the DM app does not want the dice");

            server.setDmDiceWanted(true);
            assertTrue(aliceInbox.next("diceStream").path("on").asBoolean(), "the ready page streams");
            ready(bobSocket);
            send(bobSocket, frames(8, "b:0"));
            settle(bobSocket, bobInbox);
            assertFalse(received(bobInbox, "diceStream"), "one page streams at a time");
            ObjectNode tooMany = frames(12, "a:0");
            for (int i = 0; i < 15; i++) tooMany.withArray("frames").add(tooMany.path("frames").get(0).deepCopy());
            send(alice, tooMany);
            alice.sendText(frames(12, "a:0").toString().replace("1.5", "1e400"), true).join();
            send(alice, frames(16, "a:0"));
            assertEquals(frames(16, "a:0").toString(), tray(framesAt(16)).toString(), "the streamer's frames reach the DM app as they came");
            assertTrue(diceTray.stream().noneMatch(framesAt(4)), "frames from before the DM app wanted them are ignored");
            assertTrue(diceTray.stream().noneMatch(framesAt(8)), "frames from another page are ignored");
            assertTrue(diceTray.stream().noneMatch(framesAt(12)), "malformed frames are ignored");

            alice.abort();
            assertTrue(bobInbox.next("diceStream").path("on").asBoolean(), "another ready page takes over");
            send(bobSocket, frames(20, "b:0"));
            tray(framesAt(20));

            server.setDmDiceWanted(false);
            assertFalse(bobInbox.next("diceStream").path("on").asBoolean(), "streaming stops when the DM app no longer wants it");
            send(bobSocket, frames(24, "b:0"));
            settle(bobSocket, bobInbox);
            server.setDmDiceWanted(true);
            assertTrue(bobInbox.next("diceStream").path("on").asBoolean());
            server.setPhysicalDice(false);
            assertFalse(bobInbox.next("diceStream").path("on").asBoolean(), "streaming stops when the table is turned off");
            tray(node -> "diceTable".equals(node.path("type").asText()) && !node.path("enabled").asBoolean(true));
            assertTrue(diceTray.stream().noneMatch(framesAt(24)), "frames while the DM app did not want them are ignored");
        } finally {
            alice.abort();
            bobSocket.abort();
        }
    }

    @Test
    void aVisiblePageStreamsRatherThanAHiddenOne() throws Exception {
        Campaign.Player bob = Campaign.Player.builder().name("Bob").passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build();
        campaign.getPlayers().add(bob);
        Inbox aliceInbox = new Inbox(), bobInbox = new Inbox();
        WebSocket alice = connect(cookie(), aliceInbox);
        WebSocket bobSocket = connect(harness.cookie(bob.getId()), bobInbox);
        try {
            aliceInbox.next("hello");
            bobInbox.next("hello");
            alice.sendText("{\"type\":\"diceReady\",\"ready\":true,\"visible\":false}", true).join();
            settle(alice, aliceInbox);
            server.setDmDiceWanted(true);
            assertTrue(aliceInbox.next("diceStream").path("on").asBoolean(), "a hidden page streams while no other page is ready");

            bobSocket.sendText("{\"type\":\"diceReady\",\"ready\":true,\"visible\":true}", true).join();
            assertTrue(bobInbox.next("diceStream").path("on").asBoolean(), "a visible page takes over from a hidden one");
            assertFalse(aliceInbox.next("diceStream").path("on").asBoolean(), "the hidden page stops");

            alice.sendText("{\"type\":\"diceReady\",\"ready\":true,\"visible\":true}", true).join();
            settle(alice, aliceInbox);
            assertEquals(2, aliceInbox.all.stream().filter(node -> "diceStream".equals(node.path("type").asText())).count(),
                    "a visible streamer keeps streaming when another page is shown");

            bobSocket.sendText("{\"type\":\"diceReady\",\"ready\":true,\"visible\":false}", true).join();
            assertTrue(aliceInbox.next("diceStream").path("on").asBoolean(), "the stream moves when the streamer is hidden");
            assertFalse(bobInbox.next("diceStream").path("on").asBoolean());

            alice.sendText("{\"type\":\"diceReady\",\"ready\":true,\"visible\":false}", true).join();
            settle(alice, aliceInbox);
            settle(bobSocket, bobInbox);
            assertEquals(3, aliceInbox.all.stream().filter(node -> "diceStream".equals(node.path("type").asText())).count(),
                    "with every page hidden the streamer stays");
        } finally {
            alice.abort();
            bobSocket.abort();
        }
    }

    @Test
    void withoutPlayersTheDmAppsOwnTrayThrowsAndSettlesDmRolls() throws Exception {
        // Nobody is connected: a DM roll is instant until the DM app simulates the dice itself.
        assertNull(server.dmRoll("1d20+3", null, true));
        assertTrue(diceTray.isEmpty(), "nothing simulates the dice: no throw");
        dmDiceReady = true;
        assertNull(server.dmRoll("1d20+3", null, true));
        JsonNode thrown = tray(node -> "diceThrow".equals(node.path("type").asText()));
        assertEquals("dm", thrown.path("rollerId").asText());
        String throwId = thrown.path("throwId").asText();
        assertTrue(dmMessages.stream().noneMatch(node -> throwId.equals(node.path("throwId").asText())),
                "the roll waits for the dice");
        // Invalid faces are ignored; the DM app's faces settle the roll.
        server.dmDiceResult(throwId, List.of(21));
        server.dmDiceResult(throwId, List.of(17));
        JsonNode dm = dmMessages.stream().filter(node -> throwId.equals(node.path("throwId").asText())).findFirst().orElseThrow();
        assertEquals(20, dm.path("secretReal").path("total").asInt());
        assertEquals(17, dm.path("secretReal").path("rolls").get(0).asInt());
    }

    @Test
    void aDmSheetViewsRollIsThrownByTheDmAppsTrayWhileTheOwnerIsAway() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("away-sheet").name("Away").ownerId(playerId()).build());
        String grant = URI.create(server.dmSheetUrl("away-sheet")).getFragment();
        Inbox inbox = new Inbox();
        WebSocket dm = http.newWebSocketBuilder()
                .buildAsync(URI.create("ws://127.0.0.1:" + port + "/ws?dm-sheet=" + grant), inbox).join();
        try {
            inbox.next("hello");
            send(dm, roll("1d12").put("actorId", "away-sheet"));
            assertFalse(inbox.next("roll").has("throwId"), "the owner is away and the DM app does not simulate: instant");
            dmDiceReady = true;
            send(dm, roll("1d12").put("actorId", "away-sheet"));
            JsonNode thrown = inbox.next("diceThrow");
            server.dmDiceResult(thrown.path("throwId").asText(), List.of(9));
            JsonNode rolled = inbox.next("roll", node -> thrown.path("throwId").asText().equals(node.path("throwId").asText()),
                    "The DM app's faces settle the sheet view's roll");
            assertEquals(9, rolled.path("total").asInt());
        } finally { dm.abort(); }
    }

    @Test
    void theDmAppsFacesSettleAPlayersThrowOnlyOnceTheRollerLeft() throws Exception {
        dmDiceReady = true;
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        inbox.next("hello");
        ready(ws);
        settle(ws, inbox);
        send(ws, roll("1d8"));
        JsonNode thrown = inbox.next("diceThrow");
        server.dmDiceResult(thrown.path("throwId").asText(), List.of(5));
        settle(ws, inbox);
        assertFalse(received(inbox, "roll"), "the roller's own dice decide their roll");
        ws.abort();
        String throwId = thrown.path("throwId").asText();
        JsonNode rolled = null;
        long until = System.currentTimeMillis() + 10_000;
        while (rolled == null && System.currentTimeMillis() < until) {
            rolled = dmMessages.stream().filter(node -> "roll".equals(node.path("type").asText())
                    && throwId.equals(node.path("throwId").asText())).findFirst().orElse(null);
            Thread.sleep(10);
        }
        if (rolled == null) fail("the roller left: the DM app's stored faces should settle the throw; DM got " + dmMessages);
        assertEquals(5, rolled.path("total").asInt());
    }

    @Test
    void everyThrowReachesTheDmAppWithTheDiceSomePlayerDoesNotSeeHidden() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            inbox.next("hello");
            ready(ws);
            settle(ws, inbox);
            assertNull(server.dmRoll("1d20+3", null, true));
            String secret = inbox.next("diceThrow").path("throwId").asText();
            JsonNode secretThrow = tray(node -> secret.equals(node.path("throwId").asText()));
            assertEquals("diceThrow", secretThrow.path("type").asText());
            assertTrue(secretThrow.path("dice").get(0).path("hidden").asBoolean());
            assertEquals(20, secretThrow.path("dice").get(0).path("sides").asInt());
            send(ws, roll("1d8").put("whisper", true));
            JsonNode whisper = inbox.next("diceThrow", node -> !secret.equals(node.path("throwId").asText()), "No throw");
            assertFalse(whisper.path("dice").get(0).has("hidden"), "the roller sees their own whisper");
            String whisperId = whisper.path("throwId").asText();
            assertTrue(tray(node -> whisperId.equals(node.path("throwId").asText())).path("dice").get(0).path("hidden").asBoolean());
            send(ws, roll("1d6"));
            String open = inbox.next("diceThrow", node -> !List.of(secret, whisperId).contains(node.path("throwId").asText()),
                    "No throw").path("throwId").asText();
            assertFalse(tray(node -> open.equals(node.path("throwId").asText())).path("dice").get(0).has("hidden"));
        } finally { ws.abort(); }
    }
}
