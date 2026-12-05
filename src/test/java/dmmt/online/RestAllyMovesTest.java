package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.text.TextCatalog;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Core downtime moves aimed at another character ({@code picks[].ally}, an actor ID): the host clears the target's saved HP or
 * Armor Slots in the rest's transaction, down to its healing floor, restates the report line with what it cleared, and refuses a
 * target that is not another active character with a saved sheet.
 */
class RestAllyMovesTest extends OnlineServerTestBase {
    private ObjectNode resting;

    private void party() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("resting").name("Resting").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("tended").name("Tended").ownerId(playerId()).build());
        resting = bloodSheet();
        resting.put("level", 1).put("shortRestsInRow", 0);
        resting.putObject("hp").put("on", 2).put("slots", 6);
        resting.putObject("hope").put("on", 2).put("slots", 6);
        resting.putObject("stress").put("on", 1).put("slots", 6);
        resting.putObject("armorTrack").put("on", 1).put("slots", 4);
        resting.putArray("effects");
        store.saveSheet(campaign.getId(), "resting", resting.toString());
        ObjectNode ally = bloodSheet();
        // Three marked HP, one of them permanent: the healing floor is 1.
        ally.putObject("hp").put("on", 3).put("slots", 6);
        ally.put("permanentHp", 1);
        ally.putObject("armorTrack").put("on", 3).put("slots", 4);
        store.saveSheet(campaign.getId(), "tended", ally.toString());
    }

    /** A rest request aiming {@code move} at {@code target}; a rolled move's die is 1d4+1 = 4 and it asks to clear 5. */
    private ObjectNode request(String kind, String move, String target, int line) {
        ObjectNode body = MAPPER.createObjectNode().put("actorId", "resting");
        ObjectNode rest = body.putObject("rest").put("kind", kind);
        rest.set("sheet", resting.deepCopy().put("shortRestsInRow", "short".equals(kind) ? 1 : 0));
        rest.putArray("picks").addObject().put("move", move).put("ally", target);
        boolean rolled = move.equals("tend") || move.equals("repair");
        String template = "Aimed " + move + ": clears {cleared}";
        rest.put("report", "Rest\nResting rests\n• Aimed " + move + ": clears " + (rolled ? 5 : 0));
        ObjectNode result = rest.putObject("result");
        var dice = result.putArray("dice");
        ObjectNode entry = result.putArray("allyMoves").addObject().put("move", move).put("target", target).put("line", line);
        entry.putObject("text").put("template", template).putObject("values").put("cleared", String.valueOf(rolled ? 5 : 0));
        if (rolled) {
            dice.addObject().put("line", 0).put("expression", "1d4+1").put("value", 4);
            entry.put("die", 0).put("amount", 5);
        }
        return body;
    }

    private JsonNode saved(String actorId) throws Exception {
        return MAPPER.readTree(store.loadSheet(campaign.getId(), actorId));
    }

    @Test
    void tendClearsTheChosenAllysHpDownToItsHealingFloorAndReportsWhatItCleared() throws Exception {
        party();
        var response = featureHttp(cookie(), request("short", "tend", "tended", 0));
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(1, saved("tended").path("hp").path("on").asInt());
        assertEquals(2, saved("resting").path("hp").path("on").asInt());
        JsonNode report = dmMessages.stream().filter(m -> m.path("text").asText().contains("Aimed tend")).reduce((a, b) -> b).orElseThrow();
        assertTrue(report.path("text").asText().endsWith("• Aimed tend: clears 2"), report.toString());
        // The die was applied by the host and is not offered for a reroll.
        assertEquals(0, report.path("restDice").size(), report.toString());
    }

    @Test
    void repairAndRepairAllClearTheChosenAllysArmorSlots() throws Exception {
        party();
        String cookie = cookie();
        assertEquals(200, featureHttp(cookie, request("short", "repair", "tended", 0)).statusCode());
        assertEquals(0, saved("tended").path("armorTrack").path("on").asInt());
        // The "all" move clears every marked one; a line the report does not show is added after it.
        ObjectNode ally = (ObjectNode) saved("tended");
        ally.withObject("/armorTrack").put("on", 2);
        store.saveSheet(campaign.getId(), "tended", ally.toString());
        resting = (ObjectNode) saved("resting");
        var response = featureHttp(cookie, request("long", "repair-all", "tended", 7));
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(0, saved("tended").path("armorTrack").path("on").asInt());
        String text = dmMessages.stream().filter(m -> m.path("text").asText().contains("Aimed repair-all")).reduce((a, b) -> b).orElseThrow().path("text").asText();
        assertTrue(text.endsWith("Aimed repair-all: clears 0\nAimed repair-all: clears 2"), text);
    }

    @Test
    void refusesATargetThatIsNotAnotherActiveCharacterWithASavedSheetAndAMoveThatCannotBeAimed() throws Exception {
        party();
        campaign.getActors().add(Campaign.Actor.builder().id("sheetless").name("Sheetless").ownerId(playerId()).build());
        String cookie = cookie();
        String refusal = TextCatalog.sharedText("rest.ally.unavailable");
        for (String target : new String[] {"resting", "nobody", "sheetless"}) {
            var response = featureHttp(cookie, request("short", "tend", target, 0));
            assertEquals(400, response.statusCode(), target);
            assertTrue(response.body().contains(refusal), response.body());
        }
        ObjectNode stress = request("short", "tend", "tended", 0);
        ((ObjectNode) stress.path("rest").path("picks").get(0)).put("move", "stress");
        assertEquals(400, featureHttp(cookie, stress).statusCode());
        ObjectNode unrecorded = request("short", "tend", "tended", 0);
        ((ObjectNode) unrecorded.path("rest").path("result")).putArray("allyMoves");
        assertEquals(400, featureHttp(cookie, unrecorded).statusCode());
        ObjectNode wrongDie = request("short", "tend", "tended", 0);
        ((ObjectNode) wrongDie.path("rest").path("result").path("dice").get(0)).put("expression", "1d6");
        assertEquals(400, featureHttp(cookie, wrongDie).statusCode());
        assertEquals(3, saved("tended").path("hp").path("on").asInt());
        assertEquals(resting, saved("resting"));
        assertFalse(dmMessages.stream().anyMatch(m -> m.path("text").asText().contains("Aimed")));
    }
}
