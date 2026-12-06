package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SourceAutomation;
import dmmt.online.text.TextCatalog;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.IntBinaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tag Team Rolls on the host (TagTeamService): the options with the test catalog's Tag Team markers, starting and cancelling, the
 * linking of the participants' rolls and damage, picking, claiming Hope, finishing, ending, the roll reward refusal and the end of
 * every team with a new session.
 */
class OnlineServerTagTeamTest extends OnlineServerTestBase {
    private static final String RING = "Test Tag Team Ring", BELT = "Test Tag Team Belt", CARD = "Test Tag Team Card";

    private String cookie;

    /** Alice's session cookie, logged in once (a second login of a connected player is refused). */
    private String login() throws Exception {
        if (cookie == null) cookie = cookie();
        return cookie;
    }

    /** The party: lead (the ring and the belt), ally (the bonus card and the ring) and third (nothing), all Alice's. */
    private void party() throws Exception {
        for (String id : List.of("lead", "ally", "third")) {
            campaign.getActors().add(Campaign.Actor.builder().id(id).name(id).ownerId(playerId()).build());
            ObjectNode sheet = sageArcanaSheet();
            sheet.put("name", id);
            sheet.putArray("effects");
            if (!id.equals("third")) sheet.withArray("inventory").add(item(RING, id + "-ring"));
            if (id.equals("lead")) sheet.withArray("inventory").add(item(BELT, "lead-belt"));
            if (id.equals("ally")) sheet.withArray("loadout").add(((ObjectNode) TestCatalogs.entry("domain-cards", "test-tag-team-card").deepCopy())
                    .put("instanceId", "ally-card"));
            store.saveSheet(campaign.getId(), id, sheet.toString());
        }
    }

    private ObjectNode item(String name, String instanceId) throws Exception {
        for (JsonNode entry : TestCatalogs.read(compendiumDir, "items").path("entries"))
            if (name.equals(entry.path("name").asText()))
                return ((ObjectNode) entry.deepCopy()).put("instanceId", instanceId).put("qty", 1).put("type", "gear");
        throw new AssertionError("No " + name);
    }

    private JsonNode options(String actorId) throws Exception {
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/tag-team/options?actorId=" + actorId))
                .header("Cookie", login()).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return MAPPER.readTree(response.body());
    }

    private HttpResponse<String> action(ObjectNode body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/tag-team"))
                .header("Cookie", login()).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static ObjectNode body(String actorId, String action, String teamId) {
        ObjectNode body = MAPPER.createObjectNode().put("actorId", actorId).put("action", action);
        if (teamId != null) body.put("teamId", teamId);
        return body;
    }

    private void ok(ObjectNode body) throws Exception {
        HttpResponse<String> response = action(body);
        assertEquals(200, response.statusCode(), response.body());
        assertTrue(MAPPER.readTree(response.body()).path("ok").asBoolean());
    }

    private void refused(int status, String text, ObjectNode body) throws Exception {
        HttpResponse<String> response = action(body);
        assertEquals(status, response.statusCode(), response.body());
        assertEquals(text, MAPPER.readTree(response.body()).path("error").asText());
    }

    private String start(String actorId, String way, String... partners) throws Exception {
        ObjectNode body = body(actorId, "start", null).put("way", way);
        for (String partner : partners) body.withArray("partners").add(partner);
        ok(body);
        return teams().getLast().path("id").asText();
    }

    private List<ObjectNode> teams() {
        synchronized (server) {
            List<ObjectNode> teams = new ArrayList<>();
            for (ObjectNode team : server.session().campaign().getTagTeams()) teams.add(team.deepCopy());
            return teams;
        }
    }

    private JsonNode team(String id) {
        return teams().stream().filter(team -> id.equals(team.path("id").asText())).findFirst().orElse(null);
    }

    private static JsonNode effect(JsonNode sheet, String id) {
        for (JsonNode effect : sheet.path("effects")) if (id.equals(effect.path("id").asText())) return effect;
        return null;
    }

    /** Posts a Duality roll of {@code actorId} whose Hope and Fear dice satisfy {@code dice} (seeded), with the given tags. */
    private JsonNode roll(WebSocket ws, Inbox inbox, String actorId, String source, IntBinaryOperator dice) throws Exception {
        diceSeed(seedFor(random -> dice.applyAsInt(random.nextInt(12) + 1, random.nextInt(12) + 1) != 0));
        ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12+2\",\"source\":\"" + source + "\",\"actorId\":\""
                + actorId + "\",\"difficulty\":2,\"label\":\"Tag\",\"contributions\":[{\"label\":\"Hope\",\"expression\":\"1d12\"},"
                + "{\"label\":\"Fear\",\"expression\":\"1d12\"},{\"label\":\"Modifier\",\"expression\":\"2\"}]}", true).join();
        JsonNode roll = inbox.next("roll");
        assertTrue(dice.applyAsInt(roll.path("rolls").path(0).asInt(), roll.path("rolls").path(1).asInt()) != 0, roll.toString());
        return roll;
    }

    private static String tag(JsonNode team, int index) {
        return "option:effect:" + team.path("participants").get(index).path("effectId").asText() + ":tag-team";
    }

    /** The Tag Team Roll event messages in the saved chat history, oldest first. */
    private List<JsonNode> events() throws Exception {
        return store.historyTail(campaign.getId(), 50).stream().filter(entry -> entry.has("tagTeamEvent")).toList();
    }

    /** The last saved event message of {@code kind}. */
    private JsonNode event(String kind) throws Exception {
        return events().stream().filter(entry -> kind.equals(entry.path("tagTeamEvent").path("kind").asText())).reduce((a, b) -> b)
                .orElseThrow(() -> new AssertionError("No " + kind + " event"));
    }

    private static String join(String... names) {
        return String.join(TextCatalog.sharedJoin("tagTeam.event.namesJoin"), names);
    }

    /** The participant effect is valid v2 automation with the Tag Team option, tag and texts. */
    @Test
    void theParticipantEffectIsValidV2() {
        ObjectNode effect = TagTeamRules.effect("tagteam-abc123-0", "lead", "ally");
        assertTrue(SourceAutomation.of(effect.path("automation")).validate("classes", effect.path("name").asText()).valid(), effect.toString());
        assertEquals(TextCatalog.sharedText("tagTeam.effect.name", Map.of("ally", "ally")), effect.path("name").asText());
        assertEquals("tag-team", effect.path("tags").get(0).asText());
        assertEquals("tag-team", effect.path("automation").path("rules").get(0).path("presentation").path("optionId").asText());
        assertTrue(TagTeamRules.isTagTeamRoll(MAPPER.createObjectNode().put("source", "action,option:effect:tagteam-abc123-0:tag-team")));
        assertFalse(TagTeamRules.isTagTeamRoll(MAPPER.createObjectNode().put("source", "action,option:card:x:tag-team")));
    }

    /** The options list the standard way and the markers' ways, the bonus uses and each partner's Hope cost and pairs. */
    @Test
    void optionsListWaysPartnersAndBonuses() throws Exception {
        party();
        JsonNode lead = options("lead");
        assertEquals(0, lead.path("used").asInt());
        assertEquals(1, lead.path("max").asInt());
        assertEquals(5, lead.path("hope").asInt());
        JsonNode ways = lead.path("ways");
        assertEquals(3, ways.size(), ways.toString());
        assertEquals("standard", ways.get(0).path("id").asText());
        assertEquals(3, ways.get(0).path("hope").asInt());
        assertFalse(ways.get(0).has("name"));
        JsonNode ring = null, belt = null;
        for (JsonNode way : ways) {
            if (RING.equals(way.path("name").asText())) ring = way;
            if (BELT.equals(way.path("name").asText())) belt = way;
        }
        assertNotNull(ring);
        assertNotNull(belt);
        assertTrue(ring.path("id").asText().startsWith("lead-ring:/rules/"), ring.toString());
        assertEquals(0, ring.path("hope").asInt());
        assertFalse(ring.path("sessionLimit").asBoolean());
        assertEquals("test-ring", ring.path("pair").asText());
        assertEquals(1, ring.path("usesLeft").asInt());
        assertEquals(5, belt.path("hope").asInt());
        assertEquals(2, belt.path("partners").asInt());
        assertTrue(belt.path("sessionLimit").asBoolean());
        JsonNode partners = lead.path("partners");
        assertEquals(2, partners.size());
        JsonNode ally = partners.get(0), third = partners.get(1);
        assertEquals("ally", ally.path("actorId").asText());
        assertEquals(2, ally.path("partnerHope").asInt());
        assertEquals("test-ring", ally.path("pairs").get(0).asText());
        assertFalse(ally.path("busy").asBoolean());
        assertFalse(third.has("partnerHope"));
        assertTrue(third.path("pairs").isEmpty());
        assertFalse(ally.has("hope") || ally.has("hp"), "Other characters' tracks are not sent");
        assertEquals(2, options("ally").path("max").asInt(), "The bonus card adds a use");
    }

    /** A start spends the Hope (the partner's lower cost), the session use and the way's counter and gives effects; cancel refunds. */
    @Test
    void startSpendsAndCancelRefunds() throws Exception {
        party();
        String id = start("lead", "standard", "ally");
        JsonNode team = team(id);
        assertEquals(2, team.path("hopeSpent").asInt(), "The ally's card lowers the cost to 2");
        assertTrue(team.path("countsLimit").asBoolean());
        JsonNode lead = savedSheet("lead");
        assertEquals(3, lead.path("hope").path("on").asInt());
        assertEquals(1, lead.path("usage").path("tagTeam").path("used").asInt());
        assertNotNull(effect(lead, TagTeamRules.effectId(id, 0)));
        assertNotNull(effect(savedSheet("ally"), TagTeamRules.effectId(id, 1)));
        assertEquals(1, MAPPER.readTree(java.nio.file.Files.readString(temp.resolve("campaigns").resolve(campaign.getId()).resolve("campaign.json")))
                .path("tagTeams").size(), "The team is saved with the campaign");
        String busy = TextCatalog.sharedText("tagTeam.error.busy", Map.of("name", "ally"));
        refused(409, busy, body("ally", "start", null).put("way", "standard").set("partners", MAPPER.createArrayNode().add("third")));
        refused(403, TextCatalog.sharedText("tagTeam.error.participant"), body("third", "cancel", id));
        JsonNode started = event("start");
        assertEquals(TextCatalog.sharedText("tagTeam.event.start", Map.of("name", "lead", "partners", "ally")), started.path("text").asText());
        assertEquals("lead", started.path("actorId").asText());
        assertEquals(playerId(), started.path("fromId").asText());
        assertEquals(2, started.path("tagTeamEvent").path("hopeSpent").asInt());
        assertEquals(id, started.path("tagTeamEvent").path("team").path("id").asText());
        ok(body("ally", "cancel", id));
        JsonNode cancelled = event("cancel");
        assertEquals(TextCatalog.sharedText("tagTeam.event.cancel", Map.of("name", "ally", "partners", "lead")), cancelled.path("text").asText());
        assertEquals("ally", cancelled.path("actorId").asText());
        assertEquals(2, cancelled.path("tagTeamEvent").path("hopeSpent").asInt(), "The refunded Hope");
        lead = savedSheet("lead");
        assertEquals(5, lead.path("hope").path("on").asInt());
        assertFalse(lead.path("usage").has("tagTeam"));
        assertTrue(lead.path("effects").isEmpty());
        assertTrue(savedSheet("ally").path("effects").isEmpty());
        assertTrue(teams().isEmpty());

        String ringWay = options("lead").path("ways").get(1).path("id").asText();
        for (JsonNode way : options("lead").path("ways")) if (RING.equals(way.path("name").asText())) ringWay = way.path("id").asText();
        refused(409, TextCatalog.sharedText("tagTeam.error.pair", Map.of("name", "third")),
                body("lead", "start", null).put("way", ringWay).set("partners", MAPPER.createArrayNode().add("third")));
        id = start("lead", ringWay, "ally");
        lead = savedSheet("lead");
        assertEquals(5, lead.path("hope").path("on").asInt(), "The ring costs no Hope");
        assertFalse(lead.path("usage").has("tagTeam"), "The ring does not count against the session limit");
        assertEquals(1, lead.path("automationState").path("sources").path("lead-ring").path("counters").path("source").path("used").asInt());
        ok(body("lead", "cancel", id));
        assertFalse(savedSheet("lead").path("automationState").path("sources").path("lead-ring").path("counters").has("source"));

        String beltWay = null;
        for (JsonNode way : options("lead").path("ways")) if (BELT.equals(way.path("name").asText())) beltWay = way.path("id").asText();
        refused(400, TextCatalog.sharedPlural("tagTeam.error.partners", 2, Map.of("count", 2)),
                body("lead", "start", null).put("way", beltWay).set("partners", MAPPER.createArrayNode().add("ally")));
        id = start("lead", beltWay, "ally", "third");
        assertEquals(0, savedSheet("lead").path("hope").path("on").asInt(), "The belt costs 5 Hope");
        assertEquals(3, team(id).path("participants").size());
        assertEquals(TextCatalog.sharedText("tagTeam.event.start", Map.of("name", "lead", "partners", join("ally", "third"))),
                event("start").path("text").asText());
        assertEquals(BELT, event("start").path("tagTeamEvent").path("team").path("way").path("name").asText());
        ok(body("third", "cancel", id));
        assertEquals(5, savedSheet("lead").path("hope").path("on").asInt());
    }

    /**
     * The participants' rolls carrying their Tag Team option link to the team; a pick with Fear gives the GM 1 Fear per participant
     * and is posted, saved with the Fear; the roll's reward is refused, and finishing without damage posts nothing more and removes
     * the leftover effects.
     */
    @Test
    void rollsLinkAndAPickWithFearAddsFear() throws Exception {
        party();
        String id = start("lead", "standard", "third");
        JsonNode team = team(id);
        Inbox inbox = new Inbox();
        WebSocket ws = connect(login(), inbox);
        try {
            refused(409, TextCatalog.sharedText("tagTeam.error.notRolled"), body("lead", "pick", id).put("pick", "lead"));
            JsonNode fearRoll = roll(ws, inbox, "lead", "action," + tag(team, 0), (hope, fear) -> fear > hope ? 1 : 0);
            roll(ws, inbox, "third", "action," + tag(team, 1), (hope, fear) -> hope > fear ? 1 : 0);
            team = team(id);
            JsonNode slot = team.path("participants").get(0).path("roll");
            assertEquals(fearRoll.path("id").asLong(), slot.path("id").asLong());
            assertEquals("fear", slot.path("outcome").asText());
            assertEquals(fearRoll.path("total").asInt(), slot.path("total").asInt());
            assertTrue(slot.path("success").asBoolean());
            assertFalse(slot.path("damaging").asBoolean());
            assertEquals("hope", team.path("participants").get(1).path("roll").path("outcome").asText());
            refused(409, TextCatalog.sharedText("tagTeam.error.rolled"), body("lead", "cancel", id));
            HttpResponse<String> reward = rewardHttp(login(), "lead", fearRoll);
            assertEquals(400, reward.statusCode());
            assertEquals(TextCatalog.sharedText("tagTeam.error.reward"), MAPPER.readTree(reward.body()).path("error").asText());

            ok(body("third", "pick", id).put("pick", "lead"));
            team = team(id);
            assertEquals("lead", team.path("chosen").asText());
            assertEquals("third", team.path("chosenBy").asText());
            assertEquals("fear", team.path("outcome").asText());
            assertEquals(2, team.path("fearAdded").asInt());
            synchronized (server) {
                assertEquals(2, server.session().campaign().getFear());
            }
            JsonNode picked = event("pick");
            assertEquals(TextCatalog.sharedText("tagTeam.event.pick", Map.of("name", "third", "chosen", "lead")), picked.path("text").asText());
            assertEquals("third", picked.path("actorId").asText());
            assertEquals(2, picked.path("tagTeamEvent").path("fearAdded").asInt());
            assertEquals("lead", picked.path("tagTeamEvent").path("team").path("chosen").asText());
            assertEquals(fearRoll.path("total").asInt(), picked.path("tagTeamEvent").path("team").path("participants").get(0).path("roll").path("total").asInt());
            assertEquals(2, MAPPER.readTree(java.nio.file.Files.readString(temp.resolve("campaigns").resolve(campaign.getId()).resolve("campaign.json")))
                    .path("fear").asInt(), "The Fear is saved with the pick");
            refused(409, TextCatalog.sharedText("tagTeam.error.noHope"), body("lead", "hope", id));
            int before = events().size();
            ok(body("lead", "finish", id));
            assertTrue(teams().isEmpty());
            assertEquals(before, events().size(), "A finish without damage posts nothing");
            assertNull(effect(savedSheet("lead"), TagTeamRules.effectId(id, 0)), "Finishing removes the leftover effects");
        } finally {
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").join();
        }
    }

    /**
     * A critical attack: a participant claims Hope and clears Stress; finishing waits for the attacker's damage, which links with
     * its type; then the unclaimed Hope is gained and the damage is posted with the total, the type and the Hope the finish granted.
     */
    @Test
    void aCriticalAttackClaimsHopeAndSumsTheDamage() throws Exception {
        party();
        String id = start("lead", "standard", "ally");
        JsonNode team = team(id);
        Inbox inbox = new Inbox();
        WebSocket ws = connect(login(), inbox);
        try {
            roll(ws, inbox, "lead", "action,attack," + tag(team, 0), (hope, fear) -> hope == fear ? 1 : 0);
            roll(ws, inbox, "ally", "action," + tag(team, 1), (hope, fear) -> 1);
            assertTrue(team(id).path("participants").get(0).path("roll").path("damaging").asBoolean(), "An attack deals damage");
            assertFalse(team(id).path("participants").get(1).path("roll").path("damaging").asBoolean());
            assertEquals("crit", team(id).path("participants").get(0).path("roll").path("outcome").asText());
            ok(body("ally", "pick", id).put("pick", "lead"));
            assertFalse(team(id).has("fearAdded"));
            refused(409, TextCatalog.sharedText("tagTeam.error.damage"), body("lead", "finish", id));
            int allyHope = savedSheet("ally").path("hope").path("on").asInt(), allyStress = savedSheet("ally").path("stress").path("on").asInt();
            ok(body("ally", "hope", id));
            assertEquals(allyHope + 1, savedSheet("ally").path("hope").path("on").asInt());
            assertEquals(allyStress - 1, savedSheet("ally").path("stress").path("on").asInt(), "A critical clears 1 Stress");
            refused(409, TextCatalog.sharedText("tagTeam.error.claimed"), body("ally", "hope", id));

            ws.sendText("{\"type\":\"roll\",\"expression\":\"1d8+2\",\"source\":\"damage,magicdamage\",\"actorId\":\"lead\"}", true).join();
            JsonNode damage = inbox.next("roll");
            team = team(id);
            assertEquals(damage.path("total").asInt(), team.path("participants").get(0).path("damage").path("total").asInt());
            assertEquals("magic", team.path("damageType").asText());
            ok(body("ally", "damageType", id).put("damageType", "physical"));
            assertEquals("physical", team(id).path("damageType").asText());
            int leadHope = savedSheet("lead").path("hope").path("on").asInt();
            ok(body("ally", "finish", id));
            assertEquals(leadHope + 1, savedSheet("lead").path("hope").path("on").asInt(), "Finishing gains the unclaimed Hope");
            JsonNode posted = event("damage");
            JsonNode record = posted.path("tagTeamEvent");
            assertEquals("ally", posted.path("actorId").asText());
            assertEquals(TextCatalog.sharedText("tagTeam.event.damage", Map.of("names", "lead", "total", damage.path("total").asInt(),
                    "type", TextCatalog.sharedText("tagTeam.event.type.physical"))), posted.path("text").asText());
            assertEquals(1, record.path("hopeGained").size(), "Only the Hope the finish granted");
            assertEquals("lead", record.path("hopeGained").get(0).asText());
            assertEquals(damage.path("total").asInt(), record.path("damageTotal").asInt());
            assertEquals("physical", record.path("damageType").asText());
            assertEquals(damage.path("total").asInt(), record.path("team").path("participants").get(0).path("damage").path("total").asInt());
        } finally {
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").join();
        }
    }

    /** The open teams are the map state key tagTeams: a start and a cancel publish them as a delta. */
    @Test
    void theTeamsArePublishedAsMapState() throws Exception {
        party();
        server.publish(state("m1", 0), "m1/l1");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(login(), inbox);
        try {
            inbox.next("snapshot");
            String id = start("lead", "standard", "ally");
            JsonNode op = inbox.next("delta", delta -> delta.path("ops").get(0).path("path").asText().equals("tagTeams"), "No tagTeams delta").path("ops").get(0);
            assertEquals(id, op.path("value").get(0).path("id").asText());
            assertEquals("ally", op.path("value").get(0).path("participants").get(1).path("actorId").asText());
            ok(body("lead", "cancel", id));
            op = inbox.next("delta", delta -> delta.path("ops").get(0).path("path").asText().equals("tagTeams"), "No tagTeams delta").path("ops").get(0);
            assertTrue(op.path("value").isEmpty());
        } finally {
            ws.abort();
        }
    }

    /** End closes a team after a roll without a refund; a new session clears the open teams. */
    @Test
    void endAndANewSessionCloseTeams() throws Exception {
        party();
        String id = start("lead", "standard", "third");
        refused(409, TextCatalog.sharedText("tagTeam.error.noRoll"), body("lead", "end", id));
        Inbox inbox = new Inbox();
        WebSocket ws = connect(login(), inbox);
        try {
            roll(ws, inbox, "third", "action," + tag(team(id), 1), (hope, fear) -> 1);
        } finally {
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").join();
        }
        ok(body("third", "end", id));
        assertTrue(teams().isEmpty());
        assertEquals(2, savedSheet("lead").path("hope").path("on").asInt(), "End refunds nothing");
        JsonNode ended = event("end");
        assertEquals(TextCatalog.sharedText("tagTeam.event.end", Map.of("name", "third")), ended.path("text").asText());
        assertEquals("third", ended.path("actorId").asText());
        assertEquals(id, ended.path("tagTeamEvent").path("team").path("id").asText());
        assertTrue(savedSheet("lead").path("effects").isEmpty());

        id = start("ally", "standard", "lead");
        assertEquals(1, teams().size());
        assertEquals(null, server.newSession());
        assertTrue(teams().isEmpty(), "A new session clears the teams");
        assertNull(effect(savedSheet("ally"), TagTeamRules.effectId(id, 0)), "Its effects end with the scene");
        assertFalse(savedSheet("ally").path("usage").has("tagTeam"), "A new session refreshes the session use");
    }

    /** Puts the test spell (an after-roll rule with requestDamage) on lead's loadout. */
    private void leadSpell() throws Exception {
        ObjectNode lead = (ObjectNode) savedSheet("lead");
        lead.withArray("loadout").add(((ObjectNode) TestCatalogs.entry("domain-cards", "test-tag-team-spell").deepCopy()).put("instanceId", "lead-spell"));
        store.saveSheet(campaign.getId(), "lead", lead.toString());
    }

    /**
     * A Spellcast roll of a card whose after-roll rule requests damage deals damage: after the pick only that participant's damage
     * is awaited, its spell damage roll (tags damage, magicdamage, spelldamage) links as magic damage, and the finish posts it.
     */
    @Test
    void aSpellWithAnAfterRollDamageRuleIsDamaging() throws Exception {
        party();
        leadSpell();
        String id = start("lead", "standard", "ally");
        JsonNode team = team(id);
        Inbox inbox = new Inbox();
        WebSocket ws = connect(login(), inbox);
        try {
            roll(ws, inbox, "lead", "action,spellcast,trait:Knowledge,card:Test Tag Team Spell," + tag(team, 0), (hope, fear) -> hope > fear ? 1 : 0);
            roll(ws, inbox, "ally", "action,spellcast,card:Test Tag Team Card," + tag(team, 1), (hope, fear) -> fear > hope ? 1 : 0);
            team = team(id);
            assertTrue(team.path("participants").get(0).path("roll").path("damaging").asBoolean(), "The spell's after-roll rule requests damage");
            assertFalse(team.path("participants").get(1).path("roll").path("damaging").asBoolean(), "A card without a damage rule");
            ws.sendText("{\"type\":\"roll\",\"expression\":\"1d8+2\",\"source\":\"damage,magicdamage,spelldamage\",\"actorId\":\"lead\"}", true).join();
            inbox.next("roll");
            assertFalse(team(id).path("participants").get(0).has("damage"), "Damage before the pick is not linked");
            refused(409, TextCatalog.sharedText("tagTeam.error.notPicked"), body("lead", "skipDamage", id));
            ok(body("lead", "pick", id).put("pick", "lead"));
            refused(409, TextCatalog.sharedText("tagTeam.error.skipDamage"), body("ally", "skipDamage", id));
            refused(409, TextCatalog.sharedText("tagTeam.error.damage"), body("lead", "finish", id));
            ws.sendText("{\"type\":\"roll\",\"expression\":\"1d8+2\",\"source\":\"damage,spelldamage\",\"actorId\":\"ally\"}", true).join();
            inbox.next("roll");
            assertFalse(team(id).path("participants").get(1).has("damage"), "A participant whose roll deals no damage links none");
            ws.sendText("{\"type\":\"roll\",\"expression\":\"1d8+2\",\"source\":\"damage,magicdamage,spelldamage\",\"actorId\":\"lead\"}", true).join();
            JsonNode damage = inbox.next("roll");
            team = team(id);
            assertEquals(damage.path("total").asInt(), team.path("participants").get(0).path("damage").path("total").asInt());
            assertEquals("magic", team.path("participants").get(0).path("damage").path("type").asText());
            assertEquals("magic", team.path("damageType").asText());
            refused(409, TextCatalog.sharedText("tagTeam.error.skipDamage"), body("lead", "skipDamage", id));
            ok(body("lead", "finish", id));
            JsonNode record = event("damage").path("tagTeamEvent");
            assertEquals(damage.path("total").asInt(), record.path("damageTotal").asInt());
            assertEquals("magic", record.path("damageType").asText());
            assertEquals(2, record.path("hopeGained").size());
        } finally {
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").join();
        }
    }

    /** A damaging participant may skip their damage: the team is then ready, a later damage roll does not link, and nothing is posted. */
    @Test
    void skippingTheDamageFinishesWithoutADamageMessage() throws Exception {
        party();
        String id = start("lead", "standard", "third");
        JsonNode team = team(id);
        Inbox inbox = new Inbox();
        WebSocket ws = connect(login(), inbox);
        try {
            roll(ws, inbox, "lead", "action,attack," + tag(team, 0), (hope, fear) -> hope > fear ? 1 : 0);
            roll(ws, inbox, "third", "action," + tag(team, 1), (hope, fear) -> 1);
            ok(body("third", "pick", id).put("pick", "lead"));
            refused(409, TextCatalog.sharedText("tagTeam.error.damage"), body("lead", "finish", id));
            ok(body("lead", "skipDamage", id));
            assertTrue(team(id).path("participants").get(0).path("damageSkipped").asBoolean());
            ws.sendText("{\"type\":\"roll\",\"expression\":\"1d8\",\"source\":\"damage\",\"actorId\":\"lead\"}", true).join();
            inbox.next("roll");
            assertFalse(team(id).path("participants").get(0).has("damage"), "A skipped damage does not link a later damage roll");
            int before = events().size();
            ok(body("lead", "finish", id));
            assertTrue(teams().isEmpty());
            assertEquals(before, events().size(), "No damage was linked, so the finish posts nothing");
        } finally {
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").join();
        }
    }

    private static void assertNull(Object value, String message) {
        org.junit.jupiter.api.Assertions.assertNull(value, message);
    }
}
