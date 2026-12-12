package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.text.TextCatalog;
import org.junit.jupiter.api.Test;

import java.net.http.WebSocket;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reaction Rolls on the host (ReactionRollService): the DM's prompt, the tagged reaction rolls recorded once per character and
 * judged against the hidden Difficulty or set by the DM, a new prompt replacing the open one, the DM's end and the end with a new
 * session.
 */
class OnlineServerReactionRollTest extends OnlineServerTestBase {
    private String cookie;

    private String login() throws Exception {
        if (cookie == null) cookie = cookie();
        return cookie;
    }

    /** The party: ari and bex, both Alice's. */
    private void party() throws Exception {
        for (String id : List.of("ari", "bex")) {
            campaign.getActors().add(Campaign.Actor.builder().id(id).name(id).ownerId(playerId()).build());
            ObjectNode sheet = sageArcanaSheet();
            sheet.put("name", id);
            store.saveSheet(campaign.getId(), id, sheet.toString());
        }
    }

    private JsonNode reaction() {
        synchronized (server) {
            List<ObjectNode> reactions = server.session().campaign().getReactionRolls();
            return reactions.isEmpty() ? null : reactions.getFirst().deepCopy();
        }
    }

    private String start(String trait, Integer difficulty) {
        assertNull(server.dmReactionStart(trait, difficulty));
        return reaction().path("id").asText();
    }

    /** Posts a Duality roll of {@code actorId} without matching dice (seeded), with the given tags. */
    private void roll(WebSocket ws, Inbox inbox, String actorId, String source) throws Exception {
        diceSeed(seedFor(random -> random.nextInt(12) != random.nextInt(12)));
        ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12+2\",\"source\":\"" + source + "\",\"actorId\":\""
                + actorId + "\",\"label\":\"Agility\",\"contributions\":[{\"label\":\"Hope\",\"expression\":\"1d12\"},"
                + "{\"label\":\"Fear\",\"expression\":\"1d12\"},{\"label\":\"Modifier\",\"expression\":\"2\"}]}", true).join();
        inbox.next("roll");
    }

    @Test
    void onlyTaggedReactionRollsNameThePrompt() {
        assertEquals("abc123", ReactionRollService.promptId(MAPPER.createObjectNode().put("source", "reaction,reactionPrompt:abc123").put("kind", "duality")));
        assertNull(ReactionRollService.promptId(MAPPER.createObjectNode().put("source", "action,reactionPrompt:abc123").put("kind", "duality")));
        assertNull(ReactionRollService.promptId(MAPPER.createObjectNode().put("source", "reaction,reactionPrompt:abc123").put("kind", "damage")));
        assertFalse(GroupActionRules.publicCopy(ReactionRollService.newReaction("Agility", 12)).has("difficulty"));
    }

    /**
     * The prompt is posted with its reaction roll's id and saved; tagged reaction rolls are recorded once per character and judged
     * against the hidden Difficulty; the DM's marks overrule them; untagged rolls and other prompts are not recorded.
     */
    @Test
    void reactionRollsAreRecordedOncePerCharacter() throws Exception {
        party();
        String id = start("agility", 3);
        JsonNode prompt = store.historyTail(campaign.getId(), 10).stream().filter(entry -> entry.has("reactionPrompt")).findFirst().orElseThrow();
        assertEquals(id, prompt.path("reactionPrompt").path("id").asText());
        assertEquals("Agility", prompt.path("reactionPrompt").path("trait").asText());
        assertFalse(prompt.path("reactionPrompt").has("difficulty"));
        assertEquals(TextCatalog.sharedText("chat.reactionPrompt", Map.of("trait", "Agility")), prompt.path("text").asText());

        Inbox inbox = new Inbox();
        WebSocket ws = connect(login(), inbox);
        try {
            roll(ws, inbox, "ari", "reaction,reactionPrompt:" + id);
            roll(ws, inbox, "ari", "reaction,reactionPrompt:" + id);
            roll(ws, inbox, "bex", "reaction");
            roll(ws, inbox, "bex", "reaction,reactionPrompt:other1");
            JsonNode reaction = reaction();
            assertEquals(1, reaction.path("rolls").size(), "A second roll and untagged rolls are not recorded");
            JsonNode ari = ReactionRollService.entry(reaction, "ari");
            assertEquals("Agility", ari.path("roll").path("label").asText());
            assertTrue(ari.path("success").asBoolean(), "Every 2d12+2 meets Difficulty 3");

            assertNull(server.dmReactionMark(id, "ari", false));
            assertFalse(ReactionRollService.entry(reaction(), "ari").path("success").asBoolean());
            assertNull(server.dmReactionMark(id, "ari", null));
            assertTrue(ReactionRollService.entry(reaction(), "ari").path("success").asBoolean(), "Back to the Difficulty's judgement");
            assertEquals(TextCatalog.sharedText("reactionRoll.error.roller"), server.dmReactionMark(id, "bex", true));

            roll(ws, inbox, "bex", "reaction,reactionPrompt:" + id);
            assertEquals(2, reaction().path("rolls").size());
        } finally {
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").join();
        }
        assertTrue(MAPPER.readTree(java.nio.file.Files.readString(temp.resolve("campaigns").resolve(campaign.getId()).resolve("campaign.json")))
                .path("reactionRolls").path(0).path("rolls").size() == 2, "The rolls are saved with the campaign");
    }

    /** Without a Difficulty the results stay open; a new prompt replaces the open one; the DM's end and a new session end it. */
    @Test
    void unjudgedReplacedEndedAndNewSession() throws Exception {
        party();
        assertEquals(TextCatalog.sharedText("reactionRoll.error.trait"), server.dmReactionStart("luck", null));
        assertEquals(TextCatalog.sharedText("reactionRoll.error.difficulty"), server.dmReactionStart("Agility", 0));
        String id = start("Instinct", null);
        assertFalse(reaction().path("judged").asBoolean());
        Inbox inbox = new Inbox();
        WebSocket ws = connect(login(), inbox);
        try {
            roll(ws, inbox, "ari", "reaction,reactionPrompt:" + id);
        } finally {
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").join();
        }
        assertFalse(ReactionRollService.entry(reaction(), "ari").has("success"));

        server.dmReactionPrompt("Strength");
        String next = reaction().path("id").asText();
        assertNotEquals(id, next, "A new prompt replaces the open reaction roll");
        assertEquals("Strength", reaction().path("trait").asText());
        assertEquals(List.of(next), prompts(), "The replaced reaction roll's prompt is deleted");
        assertEquals(TextCatalog.sharedText("reactionRoll.error.gone"), server.dmReactionEnd(id));
        assertNull(server.dmReactionEnd(next));
        assertNull(reaction());
        assertEquals(List.of(), prompts(), "The ended reaction roll's prompt is deleted");

        start("Strength", 12);
        assertNull(server.newSession());
        assertNull(reaction(), "A new session ends the reaction roll");
        assertEquals(List.of(), prompts(), "A new session deletes the prompt");
    }

    /** The reaction roll ids of the prompts in the chat history. */
    private List<String> prompts() throws Exception {
        return store.historyTail(campaign.getId(), 100).stream().filter(entry -> entry.has("reactionPrompt"))
                .map(entry -> entry.path("reactionPrompt").path("id").asText()).toList();
    }
}
