package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Map state over the socket: token moves, pause, pings, rotation, portals, drawings, fog, countdowns and measurements. */
class OnlineServerMapTest extends OnlineServerTestBase {
    @Test
    void countdownsReplicateAndRejectAllPlayerEdits() throws Exception {
        var countdown = new Campaign.Countdown("clock", "Reinforcements", 6, 4);
        campaign.getCountdowns().add(countdown);
        store.save(campaign);
        ObjectNode first = state("m1", 0);
        first.set("countdowns", MAPPER.valueToTree(campaign.getCountdowns()));
        server.publish(first, "m1/l1");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            assertEquals(4, inbox.next("snapshot").path("state").path("countdowns").get(0).path("value").asInt());
            for (String action : List.of("create", "delete", "step")) {
                ws.sendText("{\"type\":\"command\",\"cmdId\":\"forged\",\"kind\":\"countdown\",\"action\":\""
                        + action + "\",\"id\":\"clock\",\"value\":0,\"name\":\"Forged\",\"initialValue\":1}", true).join();
                assertEquals("unknown command", inbox.next("reject").path("reason").asText());
                assertEquals(List.of(countdown), store.load(campaign.getId()).getCountdowns());
            }
            ObjectNode stepped = first.deepCopy();
            ((ObjectNode) stepped.path("countdowns").get(0)).put("value", 3);
            server.publish(stepped, "m1/l1");
            JsonNode op = inbox.next("delta").path("ops").get(0);
            assertEquals("countdowns", op.path("path").asText());
            assertEquals(3, op.path("value").get(0).path("value").asInt());
            ObjectNode deleted = stepped.deepCopy();
            deleted.putArray("countdowns");
            server.publish(deleted, "m1/l1");
            assertTrue(inbox.next("delta").path("ops").get(0).path("value").isEmpty());
            ws.sendText("{\"type\":\"resync\",\"lastSeq\":0}", true).join();
            assertTrue(inbox.next("snapshot").path("state").path("countdowns").isEmpty());
        } finally {
            ws.abort();
        }
    }

    @Test
    void drawingsUseAuthenticatedIdentityAndReturnHostResultsWhileRespectingPause() throws Exception {
        drawingSupported = true;
        server.publish(state("m1", 0), "m1/l1");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        assertTrue(inbox.next("hello").path("drawingTools").asBoolean());
        inbox.next("snapshot");
        String command = "{\"type\":\"command\",\"cmdId\":\"draw\",\"kind\":\"drawing\",\"id\":\"effect\","
                + "\"action\":\"create\",\"playerId\":\"spoofed\",\"mapId\":\"m1\",\"levelId\":\"l1\"}";
        ws.sendText(command, true).join();
        JsonNode ack = inbox.next("ack");
        assertEquals("draw", ack.path("cmdId").asText());
        assertEquals(server.seq(), ack.path("seq").asLong());
        assertEquals(List.of(playerId() + ":effect"), drawings);
        drawingResult = OnlineSessionServer.MoveResult.rejected("Only the owner or DM may edit this drawing");
        ws.sendText(command, true).join();
        assertEquals(drawingResult.reason(), inbox.next("reject").path("reason").asText());
        server.setPaused(true);
        ws.sendText(command, true).join();
        assertEquals("paused", inbox.next("reject").path("reason").asText());
        assertEquals(2, drawings.size());
        ws.abort();
    }

    @Test
    void pauseRejectsMovesAndResumeAllowsThem() throws Exception {
        server.publish(state("m1", 5), "m1/l1");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        inbox.next("snapshot");
        server.setPaused(true);
        assertTrue(inbox.next("pause").path("paused").asBoolean());
        ws.sendText("{\"type\":\"command\",\"cmdId\":\"c1\",\"kind\":\"moveToken\",\"tokenId\":\"t1\",\"x\":1,\"y\":1}", true)
                .join();
        JsonNode rejected = inbox.next("reject");
        assertEquals("paused", rejected.path("reason").asText());
        assertEquals(5, rejected.path("token").path("x").asInt());
        assertTrue(moves.isEmpty());

        server.setPaused(false);
        inbox.next("pause");
        ws.sendText("{\"type\":\"command\",\"cmdId\":\"c2\",\"kind\":\"moveToken\",\"tokenId\":\"t1\",\"x\":1,\"y\":1}", true)
                .join();
        assertEquals("c2", inbox.next("ack").path("cmdId").asText());
        assertEquals(1, moves.size());
        ws.abort();
    }

    @Test
    void acceptedMovesAreRelayedToOtherConnectionsOnlyForPublishedTokens() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        String cookie = cookie();
        Inbox mover = new Inbox();
        Inbox watcher = new Inbox();
        WebSocket moverWs = connect(cookie, mover);
        WebSocket watcherWs = connect(cookie, watcher);
        try {
            mover.next("snapshot");
            watcher.next("snapshot");
            long seq = server.seq();
            moverWs.sendText("{\"type\":\"command\",\"cmdId\":\"c1\",\"kind\":\"moveToken\",\"tokenId\":\"t1\",\"x\":1.5,\"y\":2}", true).join();
            assertEquals("c1", mover.next("ack").path("cmdId").asText());
            JsonNode relayed = watcher.next("tokenMoved");
            assertEquals("m1/l1", relayed.path("mapKey").asText());
            assertEquals("t1", relayed.path("id").asText());
            assertEquals(1.5, relayed.path("x").asDouble());
            assertEquals(2, relayed.path("y").asDouble());
            assertEquals(seq, server.seq());
            Thread.sleep(150);
            assertTrue(mover.messages.stream().noneMatch(m -> "tokenMoved".equals(m.path("type").asText())));

            moverWs.sendText("{\"type\":\"command\",\"cmdId\":\"c2\",\"kind\":\"moveToken\",\"tokenId\":\"hidden\",\"x\":3,\"y\":3}", true).join();
            assertEquals("c2", mover.next("ack").path("cmdId").asText());
            Thread.sleep(150);
            assertTrue(watcher.messages.stream().noneMatch(m -> "tokenMoved".equals(m.path("type").asText())));
            server.setPaused(true);
            moverWs.sendText("{\"type\":\"command\",\"cmdId\":\"c3\",\"kind\":\"moveToken\",\"tokenId\":\"t1\",\"x\":4,\"y\":4}", true).join();
            assertEquals("c3", mover.next("reject").path("cmdId").asText());
            Thread.sleep(150);
            assertTrue(watcher.messages.stream().noneMatch(m -> "tokenMoved".equals(m.path("type").asText())));
        } finally {
            moverWs.abort();
            watcherWs.abort();
        }
    }

    @Test
    void acceptedMoveFromPreviousMapIsNotRelayedAfterMapSwitch() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        pendingMove = new CompletableFuture<>();
        String cookie = cookie();
        Inbox mover = new Inbox();
        Inbox watcher = new Inbox();
        WebSocket moverWs = connect(cookie, mover);
        WebSocket watcherWs = connect(cookie, watcher);
        try {
            mover.next("snapshot");
            watcher.next("snapshot");
            moverWs.sendText("{\"type\":\"command\",\"cmdId\":\"c1\",\"kind\":\"moveToken\",\"tokenId\":\"t1\",\"x\":1,\"y\":2}", true).join();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (moves.isEmpty() && System.nanoTime() < deadline) Thread.sleep(10);
            assertFalse(moves.isEmpty());
            server.publish(state("m2", 0), "m2/l1");
            watcher.next("snapshot");
            pendingMove.complete(OnlineSessionServer.MoveResult.accepted());
            mover.next("ack");
            Thread.sleep(150);
            assertTrue(watcher.messages.stream().noneMatch(m -> "tokenMoved".equals(m.path("type").asText())));
        } finally {
            moverWs.abort();
            watcherWs.abort();
        }
    }

    @Test
    void moveMapKeyRejectsStaleAndInvalidKeysWithoutBreakingLegacyClients() throws Exception {
        server.publish(state("m2", 0), "m2/l1");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            inbox.next("snapshot");
            ws.sendText("{\"type\":\"command\",\"cmdId\":\"stale\",\"kind\":\"moveToken\",\"tokenId\":\"t1\","
                    + "\"x\":1,\"y\":2,\"mapKey\":\"m1/l1\"}", true).join();
            assertEquals("Map changed", inbox.next("reject").path("reason").asText());
            assertTrue(moves.isEmpty());
            ws.sendText("{\"type\":\"command\",\"cmdId\":\"invalid\",\"kind\":\"moveToken\",\"tokenId\":\"t1\","
                    + "\"x\":1,\"y\":2,\"mapKey\":42}", true).join();
            assertEquals("Map changed", inbox.next("reject").path("reason").asText());
            assertTrue(moves.isEmpty());
            ws.sendText("{\"type\":\"command\",\"cmdId\":\"current\",\"kind\":\"moveToken\",\"tokenId\":\"t1\","
                    + "\"x\":1,\"y\":2,\"mapKey\":\"m2/l1\"}", true).join();
            assertEquals("current", inbox.next("ack").path("cmdId").asText());
            ws.sendText("{\"type\":\"command\",\"cmdId\":\"legacy\",\"kind\":\"moveToken\",\"tokenId\":\"t1\","
                    + "\"x\":1,\"y\":2}", true).join();
            assertEquals("legacy", inbox.next("ack").path("cmdId").asText());
            assertEquals(2, moves.size());
        } finally {
            ws.abort();
        }
    }

    @Test
    void rotationCapabilityAndCommandsAreAdditiveAndValidated() throws Exception {
        rotationSupported = true;
        server.publish(state("m1", 5), "m1/l1");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            JsonNode hello = inbox.next("hello");
            assertEquals(OnlineProtocol.VERSION, hello.path("protocol").asInt());
            assertTrue(hello.path("tokenRotation").asBoolean());
            ObjectNode command = MAPPER.createObjectNode().put("type", "command").put("cmdId", "rotate")
                    .put("kind", "rotateToken").put("tokenId", "t1").put("mapId", "m1").put("levelId", "l1").put("rotationDeg", 90);
            for (String invalidField : List.of("tokenId", "mapId", "levelId", "rotationDeg")) {
                ObjectNode invalid = command.deepCopy();
                invalid.remove(invalidField);
                ws.sendText(invalid.toString(), true).join();
                assertEquals("rotate", inbox.next("reject").path("cmdId").asText());
            }
            ws.sendText(command.deepCopy().put("rotationDeg", "NaN").toString(), true).join();
            inbox.next("reject");
            assertTrue(rotations.isEmpty());
            server.setPaused(true);
            ws.sendText(command.toString(), true).join();
            assertEquals("paused", inbox.next("reject").path("reason").asText());
            assertTrue(rotations.isEmpty());
            server.setPaused(false);
            ws.sendText(command.toString(), true).join();
            assertEquals("rotate", inbox.next("ack").path("cmdId").asText());
            assertEquals(List.of(90.0), rotations);
        } finally { ws.abort(); }
    }

    @Test
    void mapPingCapabilityValidatesCommandsAndBroadcastsToEveryConnection() throws Exception {
        mapPingsSupported = true;
        server.publish(state("m1", 5), "m1/l1");
        String cookie = cookie();
        Inbox first = new Inbox(), second = new Inbox();
        WebSocket sender = connect(cookie, first), watcher = connect(cookie, second);
        try {
            assertTrue(first.next("hello").path("mapPings").asBoolean());
            assertEquals(OnlineProtocol.VERSION, second.next("hello").path("protocol").asInt());
            first.next("snapshot"); second.next("snapshot");
            ObjectNode command = MAPPER.createObjectNode().put("type", "command").put("cmdId", "ping")
                    .put("kind", "mapPing").put("mapId", "m1").put("levelId", "l1").put("x", 123).put("y", 456);
            for (String field : List.of("mapId", "levelId", "x", "y")) {
                ObjectNode invalid = command.deepCopy();
                invalid.remove(field);
                sender.sendText(invalid.toString(), true).join();
                assertEquals("ping", first.next("reject").path("cmdId").asText());
            }
            sender.sendText(command.deepCopy().put("x", "NaN").toString(), true).join();
            first.next("reject");
            server.setPaused(true);
            sender.sendText(command.toString(), true).join();
            assertEquals("paused", first.next("reject").path("reason").asText());
            assertTrue(mapPings.isEmpty());
            server.setPaused(false);
            sender.sendText(command.toString(), true).join();
            for (Inbox inbox : List.of(first, second)) {
                JsonNode op = inbox.next("delta").path("ops").get(0);
                assertEquals("set", op.path("op").asText());
                assertEquals("pings", op.path("path").asText());
                assertEquals(123, op.path("value").get(0).path("x").asDouble());
                assertEquals(456, op.path("value").get(0).path("y").asDouble());
            }
            assertEquals("ping", first.next("ack").path("cmdId").asText());
            assertEquals(List.of(playerId()), mapPings);
        } finally { sender.abort(); watcher.abort(); }
    }

    @Test
    void hostsWithoutMapPingsRejectOnlyTheAdditiveCommand() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            assertFalse(inbox.next("hello").path("mapPings").asBoolean());
            ws.sendText("{\"type\":\"command\",\"cmdId\":\"p\",\"kind\":\"mapPing\",\"mapId\":\"m1\","
                    + "\"levelId\":\"l1\",\"x\":1,\"y\":2}", true).join();
            assertEquals("p", inbox.next("reject").path("cmdId").asText());
            assertTrue(mapPings.isEmpty());
        } finally { ws.abort(); }
    }

    @Test
    void portalCapabilityCommandsAndPauseAreValidated() throws Exception {
        portalSupported = true;
        server.publish(state("m1", 5), "m1/l1");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            JsonNode hello = inbox.next("hello");
            assertEquals(OnlineProtocol.VERSION, hello.path("protocol").asInt());
            assertTrue(hello.path("portalControls").asBoolean());
            ObjectNode command = MAPPER.createObjectNode().put("type", "command").put("cmdId", "portal")
                    .put("kind", "togglePortal").put("id", "door").put("mapId", "m1").put("levelId", "l1");
            for (String field : List.of("id", "mapId", "levelId")) {
                for (var invalid : List.of(command.deepCopy().putNull(field), command.deepCopy().put(field, ""),
                        command.deepCopy().put(field, 42))) {
                    ws.sendText(invalid.toString(), true).join();
                    assertEquals("portal", inbox.next("reject").path("cmdId").asText());
                }
            }
            assertTrue(portals.isEmpty());
            server.setPaused(true);
            ws.sendText(command.toString(), true).join();
            assertEquals("paused", inbox.next("reject").path("reason").asText());
            assertTrue(portals.isEmpty());
            server.setPaused(false);
            portalResult = OnlineSessionServer.MoveResult.rejected("locked");
            ws.sendText(command.toString(), true).join();
            assertEquals("locked", inbox.next("reject").path("reason").asText());
            portalResult = OnlineSessionServer.MoveResult.accepted();
            ws.sendText(command.toString(), true).join();
            assertEquals("portal", inbox.next("ack").path("cmdId").asText());
            assertEquals(List.of("door", "door"), portals);
        } finally { ws.abort(); }
    }

    @Test
    void hostsWithoutPortalControlsRejectNewCommands() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            assertFalse(inbox.next("hello").path("portalControls").asBoolean());
            ws.sendText("{\"type\":\"command\",\"cmdId\":\"p\",\"kind\":\"togglePortal\",\"id\":\"door\","
                    + "\"mapId\":\"m1\",\"levelId\":\"l1\"}", true).join();
            assertEquals("p", inbox.next("reject").path("cmdId").asText());
            assertTrue(portals.isEmpty());
        } finally { ws.abort(); }
    }

    @Test
    void hostsWithoutRotationKeepLegacyMovementAndRejectUnsupportedRotation() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            assertFalse(inbox.next("hello").path("tokenRotation").asBoolean());
            ws.sendText("{\"type\":\"command\",\"cmdId\":\"r\",\"kind\":\"rotateToken\",\"tokenId\":\"t1\","
                    + "\"mapId\":\"m1\",\"levelId\":\"l1\",\"rotationDeg\":90}", true).join();
            assertEquals("r", inbox.next("reject").path("cmdId").asText());
            assertTrue(rotations.isEmpty());
            ws.sendText("{\"type\":\"command\",\"cmdId\":\"m\",\"kind\":\"moveToken\",\"tokenId\":\"t1\",\"x\":1,\"y\":1}", true).join();
            assertEquals("m", inbox.next("ack").path("cmdId").asText());
            assertEquals(1, moves.size());
        } finally { ws.abort(); }
    }

    @Test
    void exploredFogSurvivesReconnectAndMapSwitches() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        String cookie = cookie();
        Inbox first = new Inbox();
        WebSocket ws = connect(cookie, first);
        first.next("snapshot");
        BitSet cells = new BitSet();
        cells.set(3);
        cells.set(9);
        ws.sendText("{\"type\":\"fogExplored\",\"mapId\":\"m1\",\"levelId\":\"l1\",\"cells\":\""
                + OnlineSessionServer.encodeBits(cells) + "\"}", true).join();
        long end = System.currentTimeMillis() + 3000;
        while (store.loadFog(campaign.getId(), playerId(), "m1", "l1").isEmpty() && System.currentTimeMillis() < end) {
            Thread.sleep(50);
        }
        assertEquals(cells, store.loadFog(campaign.getId(), playerId(), "m1", "l1"));
        ws.abort();

        server.publish(state("m2", 0), "m2/l1");
        server.publish(state("m1", 0), "m1/l1");
        Inbox second = new Inbox();
        WebSocket again = connect(cookie, second);
        JsonNode snapshot = second.next("snapshot");
        BitSet restored = OnlineSessionServer.decodeBits(snapshot.path("state").path("fogMemory").path("cells").asText());
        assertEquals(cells, restored);
        assertFalse(store.loadFog(campaign.getId(), playerId(), "m2", "l1").intersects(cells));
        again.abort();
    }

    @Test
    void sharedMeasurementsAreOwnedTemporaryAndAvailableToLateJoiners() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        String cookie = cookie();
        Inbox first = new Inbox();
        WebSocket ws = connect(cookie, first);
        JsonNode hello = first.next("hello");
        assertEquals(campaign.player(playerId()).getColor(), hello.path("accountColor").asText());
        assertTrue(hello.path("measurementColors").asBoolean());
        assertEquals(OnlineProtocol.VERSION, hello.path("protocol").asInt());
        first.next("snapshot");
        first.next("measurements");
        JsonNode roster = first.next("roster");
        assertEquals(Campaign.DEFAULT_DM_COLOR, roster.path("dmColor").asText());
        assertEquals(campaign.player(playerId()).getColor(), roster.path("players").get(0).path("color").asText());
        ws.sendText("""
                {"type":"measurement","cmdId":"m1","action":"upsert","mapKey":"m1/l1",
                 "id":"ruler","kind":"distance","x1":0,"y1":0,"x2":30,"y2":40,"ownerId":"forged"}
                """, true).join();
        JsonNode created = first.next("measurements").path("items").get(0);
        assertEquals(playerId(), created.path("ownerId").asText());
        assertEquals(campaign.player(playerId()).getColor(), created.path("color").asText());
        ws.sendText("""
                {"type":"measurement","cmdId":"colored","action":"upsert","mapKey":"m1/l1",
                 "id":"ruler","kind":"distance","x1":0,"y1":0,"x2":30,"y2":40,"color":"#ff9100"}
                """, true).join();
        assertEquals("#ff9100", first.next("measurements").path("items").get(0).path("color").asText());
        ws.sendText("""
                {"type":"measurement","cmdId":"bad-color","action":"upsert","mapKey":"m1/l1",
                 "id":"ruler","kind":"distance","x1":0,"y1":0,"x2":30,"y2":40,"color":"red"}
                """, true).join();
        assertEquals("bad-color", first.next("reject").path("cmdId").asText());
        assertEquals("#ff9100", first.next("measurements").path("items").get(0).path("color").asText());
        Inbox late = new Inbox();
        WebSocket second = connect(cookie, late);
        assertEquals(1, late.next("measurements").path("items").size());
        server.dmMeasurement(server.measurements().getFirst().translate(10, 20), false);
        JsonNode moved = first.next("measurements").path("items").get(0);
        assertEquals(10, moved.path("x1").asInt());
        assertEquals("#ff9100", moved.path("color").asText());
        server.publish(state("m2", 0), "m2/l1");
        assertTrue(first.next("measurements").path("items").isEmpty());
        assertTrue(server.measurements().isEmpty());
        ws.sendText("""
                {"type":"measurement","cmdId":"stale","action":"upsert","mapKey":"m1/l1",
                 "id":"ruler","kind":"distance","x1":0,"y1":0,"x2":30,"y2":40}
                """, true).join();
        assertEquals("stale", first.next("reject").path("cmdId").asText());
        assertTrue(server.measurements().isEmpty());
        ws.abort(); second.abort();
    }

    @Test
    void measurementsRejectNonOwnerEditsAndPauseButAllowDmDeletion() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        Campaign.Player bob = Campaign.Player.builder().name("Bob")
                .passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build();
        campaign.getPlayers().add(bob);
        Inbox aliceInbox = new Inbox();
        WebSocket alice = connect(cookie(), aliceInbox);
        aliceInbox.next("measurements");
        alice.sendText("""
                {"type":"measurement","action":"upsert","mapKey":"m1/l1","id":"r",
                 "kind":"rect","x1":0,"y1":0,"x2":30,"y2":40}
                """, true).join();
        aliceInbox.next("measurements");
        var login = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/login"))
                .POST(HttpRequest.BodyPublishers.ofString("{\"playerId\":\"" + bob.getId() + "\",\"password\":\"secret\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
        String bobCookie = login.headers().firstValue("Set-Cookie").orElseThrow().split(";")[0];
        Inbox bobInbox = new Inbox();
        WebSocket other = connect(bobCookie, bobInbox);
        bobInbox.next("measurements");
        other.sendText("""
                {"type":"measurement","cmdId":"forbidden","action":"delete","mapKey":"m1/l1","id":"r"}
                """, true).join();
        assertTrue(bobInbox.next("reject").path("reason").asText().contains("owner"));
        server.setPaused(true);
        alice.sendText("""
                {"type":"measurement","cmdId":"paused","action":"delete","mapKey":"m1/l1","id":"r"}
                """, true).join();
        assertEquals("paused", aliceInbox.next("reject").path("reason").asText());
        assertEquals(1, server.measurements().size());
        server.dmMeasurement(server.measurements().getFirst(), true);
        assertTrue(server.measurements().isEmpty());
        alice.abort(); other.abort();
    }
}
