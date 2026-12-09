package dmmt.online;

import dmmt.online.text.TextCatalog;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Chat, emotes and whispers: routing, attribution, persistence and deletion. */
class OnlineServerChatTest extends OnlineServerTestBase {
    @Test
    void emotesUseHostCharacterIdentityAndPersistWithWhisperRouting() throws Exception {
        Campaign.Actor first = Campaign.Actor.builder().id("mara").name("Mara").ownerId(playerId()).build();
        Campaign.Actor second = Campaign.Actor.builder().id("rook").name("Rook").ownerId(playerId()).build();
        campaign.getActors().add(first);
        campaign.getActors().add(second);
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        inbox.next("hello");
        try {
            ws.sendText("{\"type\":\"chat\",\"text\":\"Old name waves.\",\"emoteText\":\"waves.\"}", true).join();
            JsonNode publicEmote = inbox.next("chat");
            assertEquals("Mara waves.", publicEmote.path("text").asText());
            assertTrue(publicEmote.path("emote").asBoolean());
            assertTrue(store.historyTail(campaign.getId(), 20).stream()
                    .anyMatch(entry -> entry.path("id").equals(publicEmote.path("id")) && entry.path("emote").asBoolean()));
            first.setDisabled(true);
            ws.sendText("{\"type\":\"chat\",\"text\":\"Mara bows.\",\"emoteText\":\"bows.\",\"toId\":\"dm\",\"whisper\":true}", true).join();
            JsonNode privateEmote = inbox.next("chat");
            assertEquals("Rook bows.", privateEmote.path("text").asText());
            assertEquals("dm", privateEmote.path("toId").asText());
            assertTrue(privateEmote.path("emote").asBoolean());
            ws.sendText("{\"type\":\"chat\",\"text\":\"x\",\"emoteText\":\"  \"}", true).join();
            assertEquals(TextCatalog.sharedText("chat.command.emoteUsage"),
                    inbox.next("error").path("message").asText());
            second.setDisabled(true);
            ws.sendText("{\"type\":\"chat\",\"text\":\"x\",\"emoteText\":\"waves\"}", true).join();
            assertEquals(TextCatalog.sharedText("chat.command.emoteActor"),
                    inbox.next("error").path("message").asText());
        } finally {
            ws.abort();
        }
    }

    @Test
    void adversaryReactionPromptsAreClickableAndDoNotPublishDifficultyOrOutcome() throws Exception {
        Inbox inbox = new Inbox();
        Inbox otherInbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        WebSocket otherWs = connect(allyCookie("bob"), otherInbox);
        try {
            inbox.next("hello");
            otherInbox.next("hello");
            server.dmReactionPrompt("Agility");
            JsonNode prompt = inbox.next("chat");
            JsonNode otherPrompt = otherInbox.next("chat");
            String reaction = TextCatalog.sharedText("chat.reactionPrompt", java.util.Map.of("trait", "Agility"));
            assertEquals(reaction, prompt.path("text").asText());
            assertEquals(reaction, otherPrompt.path("text").asText());
            assertEquals("Agility", prompt.path("reactionPrompt").path("trait").asText());
            assertEquals("Agility", otherPrompt.path("reactionPrompt").path("trait").asText());
            assertFalse(prompt.has("difficulty"));
            assertFalse(prompt.has("outcome"));
            assertFalse(otherPrompt.has("difficulty"));
            assertFalse(otherPrompt.has("outcome"));
            assertThrows(IllegalArgumentException.class, () -> server.dmReactionPrompt("Luck"));
        } finally {
            ws.abort();
            otherWs.abort();
        }
    }

    @Test
    void chatActionReportsAreNegotiatedAttributedTransientAndNeverRevealPrivateWhispers() throws Exception {
        String alice = cookie(), bob = allyCookie("bob");
        Inbox first = new Inbox(), second = new Inbox();
        WebSocket a = connect(alice, first), b = connect(bob, second);
        try {
            assertTrue(first.next("hello").path("chatActionReports").asBoolean());
            assertTrue(second.next("hello").path("chatActionReports").asBoolean());
            a.sendText("{\"type\":\"roll\",\"expression\":\"2d12\"}", true).join();
            JsonNode roll = first.next("roll");
            second.next("roll");
            ObjectNode report = MAPPER.createObjectNode().put("type", "chatActions")
                    .put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            report.putArray("actions").addObject().put("label", "Gain 1 Hope").put("disabled", false).put("detail", "");
            report.put("playerId", "forged").put("name", "Forged");
            a.sendText(report.toString(), true).join();
            a.sendText("{\"type\":\"clockSync\",\"id\":1,\"clientSent\":0}", true).join();
            first.next("clockSync");
            ((ObjectNode) report.path("actions").get(0)).put("label", "Reroll");
            b.sendText(report.toString(), true).join();
            b.sendText("{\"type\":\"clockSync\",\"id\":2,\"clientSent\":0}", true).join();
            second.next("clockSync");
            var summary = server.dmHistory(10).getLast().path("dmActions");
            assertEquals(2, summary.size());
            assertEquals(playerId(), summary.get(0).path("playerId").asText());
            assertEquals("Alice", summary.get(0).path("name").asText());
            assertEquals("Reroll", summary.get(1).path("actions").get(0).path("label").asText());
            assertFalse(store.historyEntry(campaign.getId(), roll.path("id").asLong(), roll.path("ts").asLong()).has("dmActions"));
            assertFalse(first.messages.stream().anyMatch(m -> m.path("type").asText().equals("chatActions")));
            assertFalse(second.messages.stream().anyMatch(m -> m.path("type").asText().equals("chatActions")));

            a.sendText("{\"type\":\"chat\",\"text\":\"Private\",\"toId\":\"bob\"}", true).join();
            JsonNode whisper = first.next("chat");
            second.next("chat");
            int before = dmMessages.size();
            report.put("id", whisper.path("id").asLong()).put("ts", whisper.path("ts").asLong());
            a.sendText(report.toString(), true).join();
            a.sendText("{\"type\":\"clockSync\",\"id\":3,\"clientSent\":0}", true).join();
            first.next("clockSync");
            assertEquals(before, dmMessages.size(), "Player-to-player whispers and their controls stay private");
            server.dmChat("Only Alice", playerId());
            JsonNode dmWhisper = first.next("chat");
            report.put("id", dmWhisper.path("id").asLong()).put("ts", dmWhisper.path("ts").asLong());
            b.sendText(report.toString(), true).join();
            assertTrue(second.next("error").path("message").asText().contains("not visible"));
            report.put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            ((ObjectNode) report.path("actions").get(0)).put("label", "x".repeat(201));
            a.sendText(report.toString(), true).join();
            assertTrue(first.next("error").path("message").asText().contains("Invalid"));
            assertEquals(2, server.dmHistory(10).getFirst().path("dmActions").size());
            assertNull(server.dmDeleteMessage(roll.path("id").asLong(), roll.path("ts").asLong()));
            report.putArray("actions");
            a.sendText(report.toString(), true).join();
            a.sendText("{\"type\":\"clockSync\",\"id\":4,\"clientSent\":0}", true).join();
            first.next("clockSync");
            assertTrue(server.dmHistory(10).stream().noneMatch(m -> m.path("id").equals(roll.path("id"))));
            // A new connection starts with no stale controls from the disconnected browser.
            report.put("id", dmWhisper.path("id").asLong()).put("ts", dmWhisper.path("ts").asLong());
            report.putArray("actions").addObject().put("label", "Claim").put("disabled", false).put("detail", "");
            a.sendText(report.toString(), true).join();
            a.sendText("{\"type\":\"clockSync\",\"id\":5,\"clientSent\":0}", true).join();
            first.next("clockSync");
            assertEquals(1, server.dmHistory(10).getLast().path("dmActions").size());
            a.sendClose(WebSocket.NORMAL_CLOSURE, "done").join();
            b.sendClose(WebSocket.NORMAL_CLOSURE, "done").join();
            awaitConnections(0);
            Inbox reconnected = new Inbox();
            a = connect(alice, reconnected);
            reconnected.next("hello");
            assertTrue(server.dmHistory(10).getLast().path("dmActions").isEmpty());
        } finally { a.abort(); b.abort(); }
    }

    @Test
    void dreadOrdinaryDamageChatRetainsOwnedActorMarkerAndRejectsOtherActors() throws Exception {
        splendorActor("damaged");
        splendorActor("other");
        allyCookie("other-player");
        campaign.actor("other").setOwnerId("other-player");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            ObjectNode report = MAPPER.createObjectNode().put("type", "chat").put("actorId", "damaged")
                    .put("text", "Took physical damage.").put("incomingDamage", true);
            ws.sendText(report.toString(), true).join();
            JsonNode delivered = inbox.next("chat");
            assertEquals("damaged", delivered.path("actorId").asText());
            assertTrue(delivered.path("incomingDamage").asBoolean());
            report.put("actorId", "other");
            ws.sendText(report.toString(), true).join();
            assertFalse(inbox.next("error").path("message").asText().isBlank());
            report.put("actorId", "damaged").remove("incomingDamage");
            ws.sendText(report.toString(), true).join();
            assertFalse(inbox.next("chat").has("incomingDamage"));
        } finally { ws.abort(); }
    }

    @Test
    void onlyHostCanDeleteMessagesAndDeletionPersistsInSnapshots() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        inbox.next("snapshot");
        try {
            ws.sendText("{\"type\":\"chat\",\"text\":\"remove me\"}", true).join();
            JsonNode message = inbox.next("chat");
            long id = message.path("id").asLong();
            long ts = message.path("ts").asLong();
            ws.sendText("{\"type\":\"chatDeleted\",\"id\":" + id + ",\"ts\":" + ts + "}", true).join();
            assertEquals("Unknown message", inbox.next("error").path("message").asText());
            assertEquals(1, server.dmHistory(100).size(), "A forged player deletion does not change history");
            assertEquals(null, server.dmDeleteMessage(id, ts));
            JsonNode deleted = inbox.next("chatDeleted");
            assertEquals(id, deleted.path("id").asLong());
            assertEquals(ts, deleted.path("ts").asLong());
            assertEquals(deleted, dmMessages.getLast());
            assertTrue(server.dmHistory(100).isEmpty());
            assertTrue(new CampaignStore(store.root()).historyTail(campaign.getId(), 100).isEmpty());
            assertNotNull(server.dmDeleteMessage(id, ts), "Deleting a missing message reports an error");
            Inbox late = new Inbox();
            WebSocket later = connect(cookie, late);
            try {
                assertTrue(late.next("snapshot").path("state").path("chatTail").isEmpty());
            } finally { later.abort(); }
            assertEquals(null, server.dmRoll("1d6", null, true));
            JsonNode roll = inbox.next("roll");
            assertEquals(null, server.dmDeleteMessage(roll.path("id").asLong(), roll.path("ts").asLong()));
            inbox.next("chatDeleted");
            assertTrue(server.dmHistory(100).isEmpty(), "Rolls can also be deleted");
        } finally { ws.abort(); }
    }

    @Test
    void hostClearsTheWholeHistoryForEveryone() throws Exception {
        Campaign.Player bob = Campaign.Player.builder().name("Bob")
                .passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build();
        campaign.getPlayers().add(bob);
        server.publish(state("m1", 0), "m1/l1");
        String cookie = cookie();
        Inbox aliceInbox = new Inbox();
        Inbox bobInbox = new Inbox();
        WebSocket alice = connect(cookie, aliceInbox);
        WebSocket bobSocket = connect(playerCookie(bob), bobInbox);
        aliceInbox.next("snapshot");
        bobInbox.next("snapshot");
        try {
            alice.sendText("{\"type\":\"chat\",\"text\":\"public\"}", true).join();
            aliceInbox.next("chat");
            alice.sendText("{\"type\":\"chat\",\"text\":\"psst\",\"toId\":\"" + bob.getId() + "\"}", true).join();
            bobInbox.next("chat");
            server.dmChat("from the DM", null);
            aliceInbox.next("chat");
            assertEquals(3, store.historyTail(campaign.getId(), 100).size());

            alice.sendText("{\"type\":\"dmClear\"}", true).join();
            assertEquals("Unknown message", aliceInbox.next("error").path("message").asText());
            assertEquals(3, store.historyTail(campaign.getId(), 100).size(), "Players cannot clear");

            assertNull(server.dmClearHistory());
            aliceInbox.next("chatCleared");
            bobInbox.next("chatCleared");
            assertEquals("chatCleared", dmMessages.getLast().path("type").asText());
            assertTrue(server.dmHistory(100).isEmpty());
            assertTrue(store.historyTail(campaign.getId(), 100).isEmpty(),
                    "Player-to-player whispers are cleared too");
            Inbox late = new Inbox();
            WebSocket later = connect(cookie, late);
            try {
                assertTrue(late.next("snapshot").path("state").path("chatTail").isEmpty());
            } finally { later.abort(); }

            alice.sendText("{\"type\":\"chat\",\"text\":\"after\"}", true).join();
            aliceInbox.next("chat");
            assertEquals(List.of("after"), server.dmHistory(100).stream().map(m -> m.path("text").asText()).toList());
        } finally {
            alice.abort();
            bobSocket.abort();
        }
    }

    @Test
    void whisperDeletionOnlyReachesItsAudienceAndCannotTargetPlayerPrivateChat() throws Exception {
        Campaign.Player bob = Campaign.Player.builder().name("Bob")
                .passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build();
        campaign.getPlayers().add(bob);
        server.publish(state("m1", 0), "m1/l1");
        Inbox aliceInbox = new Inbox();
        Inbox bobInbox = new Inbox();
        WebSocket alice = connect(cookie(), aliceInbox);
        WebSocket bobSocket = connect(playerCookie(bob), bobInbox);
        aliceInbox.next("snapshot");
        bobInbox.next("snapshot");
        try {
            server.dmChat("private DM message", playerId());
            JsonNode whisper = aliceInbox.next("chat");
            assertEquals(null, server.dmDeleteMessage(whisper.path("id").asLong(), whisper.path("ts").asLong()));
            aliceInbox.next("chatDeleted");
            server.dmChat("barrier", null);
            while (true) {
                JsonNode seen = bobInbox.messages.poll(5, TimeUnit.SECONDS);
                assertNotNull(seen, "Public barrier arrives after the private deletion");
                assertFalse("chatDeleted".equals(seen.path("type").asText()));
                assertTrue(seen.path("id").asLong() != whisper.path("id").asLong());
                if ("barrier".equals(seen.path("text").asText())) break;
            }
            alice.sendText("{\"type\":\"chat\",\"text\":\"private player message\",\"toId\":\"" + bob.getId() + "\"}", true).join();
            JsonNode privateChat = bobInbox.next("chat");
            assertNotNull(server.dmDeleteMessage(privateChat.path("id").asLong(), privateChat.path("ts").asLong()));
            assertTrue(store.historyTail(campaign.getId(), 100).contains(privateChat));
        } finally { alice.abort(); bobSocket.abort(); }
    }

    @Test
    void chatAndRollsAreBroadcastAndPersisted() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        inbox.next("snapshot");
        ws.sendText("{\"type\":\"roll\",\"expression\":\"2d6+1\"}", true).join();
        JsonNode roll = inbox.next("roll");
        assertEquals(2, roll.path("rolls").size());
        ws.sendText("{\"type\":\"roll\",\"expression\":\"2d12+1d6+2\",\"label\":\"Agility\",\"kind\":\"duality\",\"difficulty\":12}", true).join();
        JsonNode duality = inbox.next("roll");
        assertEquals("Agility", duality.path("label").asText());
        assertEquals("duality", duality.path("kind").asText());
        assertEquals(12, duality.path("difficulty").asInt());
        ws.sendText("""
                {"type":"roll","expression":"2d12-1d6+3+1d4","kind":"duality","contributions":[
                  {"label":"Hope die","expression":"1d12"},{"label":"Fear die","expression":"1d12"},
                  {"label":"Disadvantage","expression":"-1d6"},{"label":"Agility","expression":"2"},
                  {"label":"Potion","expression":"1+1d4","notes":[{"label":"Potion bonus die","impact":"+1d4"}]}]}
                """, true).join();
        JsonNode detailed = inbox.next("roll");
        assertEquals("duality", detailed.path("kind").asText());
        assertEquals(5, detailed.path("breakdown").size());
        assertEquals("Potion", detailed.path("breakdown").get(4).path("label").asText());
        assertEquals("+1d4", detailed.path("breakdown").get(4).path("notes").get(0).path("impact").asText());
        int sum = 0;
        for (JsonNode part : detailed.path("breakdown")) sum += part.path("total").asInt();
        assertEquals(detailed.path("total").asInt(), sum);
        assertEquals(detailed, store.historyTail(campaign.getId(), 1).getFirst());
        ws.sendText("""
                {"type":"roll","expression":"2d12+2","contributions":[{"label":"False bonus","expression":"2d12+99"}]}
                """, true).join();
        assertTrue(inbox.next("error").path("message").asText().contains("breakdown"));
        ws.sendText("{\"type\":\"roll\",\"expression\":\"3d6\",\"kind\":\"duality\"}", true).join();
        assertFalse(inbox.next("roll").has("kind"));
        ws.sendText("{\"type\":\"chat\",\"text\":\"hi\"}", true).join();
        assertEquals("hi", inbox.next("chat").path("text").asText());
        assertEquals(5, store.historyTail(campaign.getId(), 10).size());
        ws.abort();
    }

    @Test
    void playerWhispersAndRollsReachOnlySenderAndRecipientIncludingTheirOtherTabs() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        Campaign.Player bob = Campaign.Player.builder().name("Bob")
                .passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build();
        Campaign.Player cara = Campaign.Player.builder().name("Cara")
                .passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build();
        campaign.getPlayers().addAll(List.of(bob, cara));
        Inbox sender = new Inbox();
        Inbox senderTab = new Inbox();
        Inbox recipient = new Inbox();
        Inbox outsider = new Inbox();
        String aliceCookie = cookie();
        WebSocket alice = connect(aliceCookie, sender);
        WebSocket aliceTab = connect(aliceCookie, senderTab);
        WebSocket bobSocket = connect(playerCookie(bob), recipient);
        WebSocket caraSocket = connect(playerCookie(cara), outsider);
        sender.next("hello");
        sender.next("snapshot");
        senderTab.next("snapshot");
        recipient.next("snapshot");
        outsider.next("snapshot");
        try {
            alice.sendText(MAPPER.createObjectNode().put("type", "chat").put("text", "Secret")
                    .put("toId", bob.getId()).put("fromId", cara.getId()).put("to", "Forged").toString(), true).join();
            JsonNode chat = sender.next("chat");
            assertEquals(playerId(), chat.path("fromId").asText());
            assertEquals(bob.getId(), chat.path("toId").asText());
            assertEquals("Bob", chat.path("to").asText());
            assertEquals(chat, senderTab.next("chat"));
            assertEquals(chat, recipient.next("chat"));
            ObjectNode source = MAPPER.createObjectNode().put("name", "Private feature")
                    .put("text", "Private rules").put("source", "Class");
            alice.sendText(MAPPER.createObjectNode().put("type", "roll").put("expression", "1d20")
                    .put("toId", bob.getId()).set("rollSource", source).toString(), true).join();
            JsonNode roll = sender.next("roll");
            assertEquals(source, roll.path("rollSource"));
            assertEquals(bob.getId(), roll.path("toId").asText());
            assertEquals("Bob", roll.path("to").asText());
            assertEquals(roll, recipient.next("roll"));
            assertEquals(roll, senderTab.next("roll"));
            assertEquals(List.of(chat, roll), store.historyTail(campaign.getId(), 10));

            caraSocket.sendText("{\"type\":\"chat\",\"text\":\"Public barrier\"}", true).join();
            JsonNode publicMessage;
            do {
                publicMessage = outsider.messages.poll(5, TimeUnit.SECONDS);
                assertNotNull(publicMessage);
                assertFalse(publicMessage.has("toId"), "Other players must not receive private chat or rolls");
            } while (!"chat".equals(publicMessage.path("type").asText()));
            assertEquals("Public barrier", publicMessage.path("text").asText());
            assertFalse(dmMessages.stream().anyMatch(m -> m.has("toId")));
        } finally {
            alice.abort(); aliceTab.abort(); bobSocket.abort(); caraSocket.abort();
        }
    }

    @Test
    void whispersValidateRecipientsAndKeepLegacyDmRouting() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        Campaign.Player offline = Campaign.Player.builder().name("Offline").build();
        campaign.getPlayers().add(offline);
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        inbox.next("snapshot");
        try {
            for (String type : List.of("chat", "roll")) {
                for (String to : List.of("unknown-player", offline.getId())) {
                    ws.sendText(MAPPER.createObjectNode().put("type", type).put("text", "Secret")
                            .put("expression", "1d20").put("toId", to).toString(), true).join();
                    assertTrue(inbox.next("error").path("message").asText().contains("recipient"));
                }
            }
            assertTrue(store.historyTail(campaign.getId(), 10).isEmpty());
            assertTrue(dmMessages.isEmpty());
            ws.sendText("{\"type\":\"chat\",\"text\":\"Legacy DM\",\"whisper\":true}", true).join();
            JsonNode chat = inbox.next("chat");
            assertEquals("dm", chat.path("toId").asText());
            assertEquals("Gamemaster", chat.path("to").asText());
            ws.sendText("{\"type\":\"roll\",\"expression\":\"1d20\",\"whisper\":true}", true).join();
            assertEquals("dm", inbox.next("roll").path("toId").asText());
            ws.sendText("{\"type\":\"chat\",\"text\":\"New DM\",\"toId\":\"dm\"}", true).join();
            assertEquals("dm", inbox.next("chat").path("toId").asText());
            server.dmChat("Reply", playerId());
            assertEquals(playerId(), inbox.next("chat").path("toId").asText());
            ws.sendText("{\"type\":\"chat\",\"text\":\"Public\"}", true).join();
            assertFalse(inbox.next("chat").has("toId"));
            assertEquals(5, store.historyTail(campaign.getId(), 10).size());
        } finally {
            ws.abort();
        }
    }

    @Test
    void chatNamesFollowFirstEnabledActorAndFallbackToAccount() throws Exception {
        campaign.player(playerId()).setChatIdentity("Legacy name");
        Campaign.Actor firstActor = Campaign.Actor.builder().id("first").name("Mara").ownerId(playerId()).build();
        Campaign.Actor secondActor = Campaign.Actor.builder().id("second").name("Rook").ownerId(playerId()).build();
        firstActor.setArtwork("portrait-one");
        secondActor.setArtwork("portrait-two");
        for (String hash : List.of("portrait-one", "portrait-two")) {
            Path file = store.artworkPath(campaign.getId(), hash);
            java.nio.file.Files.createDirectories(file.getParent());
            java.nio.file.Files.write(file, new byte[]{1, 2, 3});
        }
        campaign.getActors().add(Campaign.Actor.builder().id("unowned").name("Other").ownerId("other").build());
        campaign.getActors().add(firstActor);
        campaign.getActors().add(secondActor);
        String cookie = cookie();
        Inbox first = new Inbox();
        WebSocket ws = connect(cookie, first);
        JsonNode hello = first.next("hello");
        assertFalse(hello.path("chatIdentity").asBoolean());
        assertEquals(OnlineProtocol.VERSION, hello.path("protocol").asInt());
        String accountName = hello.path("playerName").asText();
        assertEquals("Mara", first.next("roster").path("players").get(0).path("chatIdentity").asText());
        Inbox second = new Inbox();
        WebSocket other = connect(cookie, second);
        second.next("hello");
        second.next("roster");
        first.next("roster");
        try {
            other.sendText("{\"type\":\"chat\",\"text\":\"hello\"}", true).join();
            JsonNode original = first.next("chat");
            assertEquals("Mara", original.path("from").asText());
            assertEquals("/a/portrait-one.img", original.path("fromArtwork").asText());
            other.sendText("{\"type\":\"roll\",\"expression\":\"1d6\"}", true).join();
            JsonNode roll = first.next("roll");
            assertEquals("Mara", roll.path("from").asText());
            assertEquals("/a/portrait-one.img", roll.path("fromArtwork").asText());
            server.dmChat("private", playerId());
            assertEquals("Mara", first.next("chat").path("to").asText());
            ws.sendText("{\"type\":\"chatIdentity\",\"identity\":\"Override\"}", true).join();
            assertTrue(first.next("error").path("message").asText().contains("automatically"));
            firstActor.setDisabled(true);
            server.setCampaign(campaign);
            assertEquals("Rook", first.next("roster").path("players").get(0).path("chatIdentity").asText());
            other.sendText("{\"type\":\"chat\",\"text\":\"second actor\"}", true).join();
            JsonNode next = first.next("chat");
            assertEquals("Rook", next.path("from").asText());
            assertEquals("/a/portrait-two.img", next.path("fromArtwork").asText());
            assertEquals("/a/portrait-one.img", store.historyTail(campaign.getId(), 50).stream()
                    .filter(item -> item.path("id").equals(original.path("id"))).findFirst().orElseThrow().path("fromArtwork").asText());
            secondActor.setDisabled(true);
            server.setCampaign(campaign);
            assertEquals("", first.next("roster").path("players").get(0).path("chatIdentity").asText());
            other.sendText("{\"type\":\"chat\",\"text\":\"account fallback\"}", true).join();
            JsonNode fallback = first.next("chat");
            assertEquals(accountName, fallback.path("from").asText());
            assertFalse(fallback.has("fromArtwork"));
            firstActor.setDisabled(false);
            server.setCampaign(campaign);
            assertEquals("Mara", first.next("roster").path("players").get(0).path("chatIdentity").asText());
            firstActor.setName("Mara Renamed");
            server.setCampaign(campaign);
            assertEquals("Mara Renamed", first.next("roster").path("players").get(0).path("chatIdentity").asText());
            firstActor.setOwnerId("other");
            secondActor.setDisabled(false);
            server.setCampaign(campaign);
            assertEquals("Rook", first.next("roster").path("players").get(0).path("chatIdentity").asText());
            campaign.getActors().remove(secondActor);
            server.setCampaign(campaign);
            assertEquals("", first.next("roster").path("players").get(0).path("chatIdentity").asText());
            other.sendText("{\"type\":\"chat\",\"text\":\"no actors\"}", true).join();
            assertEquals(accountName, first.next("chat").path("from").asText());
        } finally {
            ws.abort();
            other.abort();
        }
    }
}
