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
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Group Action Rolls on the host (GroupActionService): the DM's prompt, taking and giving up the lead, the support rolls joining and
 * being judged against the hidden Difficulty or set by the DM, the leader's lead roll ending the group action, the DM's end and the end of every group action with a new
 * session.
 */
class OnlineServerGroupActionTest extends OnlineServerTestBase {
    private String cookie;

    private String login() throws Exception {
        if (cookie == null) cookie = cookie();
        return cookie;
    }

    /** The party: lead, ally and third, all Alice's. */
    private void party() throws Exception {
        for (String id : List.of("lead", "ally", "third")) {
            campaign.getActors().add(Campaign.Actor.builder().id(id).name(id).ownerId(playerId()).build());
            ObjectNode sheet = sageArcanaSheet();
            sheet.put("name", id);
            store.saveSheet(campaign.getId(), id, sheet.toString());
        }
    }

    /** A player's lead request for {@code actorId}: its status, and the error text when refused. */
    private void lead(String actorId, String action, String groupId, int status, String error) throws Exception {
        ObjectNode body = MAPPER.createObjectNode().put("actorId", actorId).put("action", action).put("groupId", groupId);
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/group-action"))
                .header("Cookie", login()).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(status, response.statusCode(), response.body());
        if (error != null) assertEquals(error, MAPPER.readTree(response.body()).path("error").asText());
    }

    private JsonNode group() {
        synchronized (server) {
            List<ObjectNode> groups = server.session().campaign().getGroupActions();
            return groups.isEmpty() ? null : groups.getFirst().deepCopy();
        }
    }

    private String start(String trait, Integer difficulty) {
        assertNull(server.dmGroupActionStart(trait, difficulty));
        return group().path("id").asText();
    }

    /** Posts a Duality roll of {@code actorId} without matching dice (seeded), with the given tags. */
    private JsonNode roll(WebSocket ws, Inbox inbox, String actorId, String source) throws Exception {
        diceSeed(seedFor(random -> random.nextInt(12) != random.nextInt(12)));
        ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12+2\",\"source\":\"" + source + "\",\"actorId\":\""
                + actorId + "\",\"label\":\"Agility\",\"contributions\":[{\"label\":\"Hope\",\"expression\":\"1d12\"},"
                + "{\"label\":\"Fear\",\"expression\":\"1d12\"},{\"label\":\"Modifier\",\"expression\":\"2\"}]}", true).join();
        return inbox.next("roll");
    }

    /** The tags and the public copy: only a reaction roll supports, only an action roll leads, and the Difficulty stays on the host. */
    @Test
    void rollTagsAndThePublicCopy() {
        ObjectNode group = GroupActionRules.newGroup("Agility", 12);
        assertFalse(GroupActionRules.publicCopy(group).has("difficulty"));
        assertTrue(GroupActionRules.publicCopy(group).path("judged").asBoolean());
        assertEquals("abc123", GroupActionRules.supportGroupId(MAPPER.createObjectNode().put("source", "reaction,groupSupport:abc123").put("kind", "duality")));
        assertNull(GroupActionRules.supportGroupId(MAPPER.createObjectNode().put("source", "action,groupSupport:abc123").put("kind", "duality")));
        assertEquals("abc123", GroupActionRules.leadGroupId(MAPPER.createObjectNode().put("source", "trait:Agility,action,groupLead:abc123").put("kind", "duality")));
        assertNull(GroupActionRules.leadGroupId(MAPPER.createObjectNode().put("source", "reaction,groupLead:abc123").put("kind", "duality")));
        assertNull(GroupActionRules.leadGroupId(MAPPER.createObjectNode().put("source", "damage,groupLead:abc123")));
    }

    /**
     * The prompt is posted and saved; one character takes the lead and can step down; support rolls join once each and are judged
     * against the hidden Difficulty; the DM's marks overrule them; a supporter cannot lead; only the leader's lead roll ends it.
     */
    @Test
    void supportRollsJoinAndTheLeadRollEndsTheGroupAction() throws Exception {
        party();
        String id = start("agility", 3);
        assertEquals(TextCatalog.sharedText("groupAction.error.running"), server.dmGroupActionStart("Strength", null));
        JsonNode prompt = store.historyTail(campaign.getId(), 10).stream().filter(entry -> entry.has("groupActionPrompt")).findFirst().orElseThrow();
        assertEquals(id, prompt.path("groupActionPrompt").path("id").asText());
        assertEquals("Agility", prompt.path("groupActionPrompt").path("trait").asText());
        assertEquals(TextCatalog.sharedText("chat.groupActionPrompt", Map.of("trait", "Agility")), prompt.path("text").asText());
        assertEquals(3, group().path("difficulty").asInt());

        lead("lead", "lead", id, 200, null);
        assertEquals("lead", group().path("leader").path("actorId").asText());
        lead("third", "lead", id, 409, TextCatalog.sharedText("groupAction.error.leaderTaken"));
        lead("third", "stepDown", id, 409, TextCatalog.sharedText("groupAction.error.notLeader"));
        lead("lead", "stepDown", id, 200, null);
        assertFalse(group().has("leader"));
        lead("lead", "lead", id, 200, null);
        lead("lead", "lead", "missing", 409, TextCatalog.sharedText("groupAction.error.gone"));

        Inbox inbox = new Inbox();
        WebSocket ws = connect(login(), inbox);
        try {
            JsonNode allyRoll = roll(ws, inbox, "ally", "reaction,groupSupport:" + id);
            roll(ws, inbox, "third", "reaction,groupSupport:" + id);
            roll(ws, inbox, "lead", "reaction,groupSupport:" + id);
            JsonNode group = group();
            assertEquals(2, group.path("supporters").size(), "A second support roll and the leader's are not linked");
            JsonNode ally = GroupActionRules.supporter(group, "ally");
            assertEquals(allyRoll.path("total").asInt(), ally.path("roll").path("total").asInt());
            assertEquals("Agility", ally.path("roll").path("label").asText());
            assertTrue(ally.path("success").asBoolean(), "Every 2d12+2 meets Difficulty 3");
            assertEquals(2, GroupActionRules.modifier(group));

            assertNull(server.dmGroupActionMark(id, "third", false));
            assertEquals(0, GroupActionRules.modifier(group()));
            assertTrue(GroupActionRules.supporter(group(), "third").path("marked").asBoolean());
            assertNull(server.dmGroupActionMark(id, "third", null));
            assertEquals(2, GroupActionRules.modifier(group()), "Back to the Difficulty's judgement");
            assertEquals(TextCatalog.sharedText("groupAction.error.supporter"), server.dmGroupActionMark(id, "lead", true));

            lead("lead", "stepDown", id, 200, null);
            lead("ally", "lead", id, 409, TextCatalog.sharedText("groupAction.error.supported", Map.of("name", "ally")));
            lead("lead", "lead", id, 200, null);
            roll(ws, inbox, "ally", "trait:Agility,action,groupLead:" + id);
            assertNotNull(group(), "Only the leader's roll leads");
            roll(ws, inbox, "lead", "trait:Agility,action,groupLead:" + id);
            assertNull(group());
            assertEquals(List.of(), prompts(), "The lead roll deletes the prompt");
            assertTrue(MAPPER.readTree(java.nio.file.Files.readString(temp.resolve("campaigns").resolve(campaign.getId()).resolve("campaign.json")))
                    .path("groupActions").isEmpty(), "The end is saved with the campaign");
        } finally {
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").join();
        }
    }

    /** Without a Difficulty the DM sets each result; the DM's end and a new session end the group action. */
    @Test
    void unjudgedResultsEndAndNewSession() throws Exception {
        party();
        assertEquals(TextCatalog.sharedText("groupAction.error.trait"), server.dmGroupActionStart("luck", null));
        assertEquals(TextCatalog.sharedText("groupAction.error.trait"), server.dmGroupActionStart(null, null));
        assertEquals(TextCatalog.sharedText("groupAction.error.difficulty"), server.dmGroupActionStart("Agility", 0));
        String id = start("Instinct", null);
        assertEquals("Instinct", group().path("trait").asText());
        assertFalse(group().path("judged").asBoolean());
        Inbox inbox = new Inbox();
        WebSocket ws = connect(login(), inbox);
        try {
            roll(ws, inbox, "ally", "reaction,groupSupport:" + id);
        } finally {
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").join();
        }
        assertFalse(GroupActionRules.supporter(group(), "ally").has("success"));
        assertEquals(0, GroupActionRules.modifier(group()));
        assertNull(server.dmGroupActionMark(id, "ally", true));
        assertEquals(1, GroupActionRules.modifier(group()));

        assertEquals(List.of(id), prompts());
        assertNull(server.dmGroupActionEnd(id));
        assertNull(group());
        assertEquals(List.of(), prompts(), "The DM's end deletes the prompt");
        assertEquals(TextCatalog.sharedText("groupAction.error.gone"), server.dmGroupActionEnd(id));

        start("Strength", 12);
        assertEquals(null, server.newSession());
        assertNull(group(), "A new session ends the group action");
        assertEquals(List.of(), prompts(), "A new session deletes the prompt");
    }

    /** The group action ids of the prompts in the chat history. */
    private List<String> prompts() throws Exception {
        return store.historyTail(campaign.getId(), 100).stream().filter(entry -> entry.has("groupActionPrompt"))
                .map(entry -> entry.path("groupActionPrompt").path("id").asText()).toList();
    }
}
