package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.text.TextCatalog;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Dice presets: the campaign's file, saving and deleting by owner or DM, hand edits, rolling them and claiming their items. */
class OnlineServerDicePresetsTest extends OnlineServerTestBase {
    private String dmToken() {
        return URI.create(server.dmChatUrl()).getFragment();
    }

    private HttpResponse<String> presetsHttp(String method, String path, String cookie, String bearer, JsonNode body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/dice-presets" + path))
                .header("Content-Type", "application/json");
        if (cookie != null) builder.header("Cookie", cookie);
        if (bearer != null) builder.header("Authorization", "Bearer " + bearer);
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body.toString()));
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> claimHttp(String cookie, JsonNode body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/item-links/claim"))
                .header("Content-Type", "application/json").header("Cookie", cookie)
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static ObjectNode save(String command, String previous, String faces) throws Exception {
        ObjectNode body = MAPPER.createObjectNode();
        if (previous != null) body.put("previous", previous);
        body.set("preset", MAPPER.readTree("""
                {"command": "%s", "name": "Loot", "arguments": [{"name": "where", "default": "cave"}],
                 "dice": [{"name": "Find", "count": 1, "sides": 2, "faces": %s}],
                 "report": "In the {1}: {find}."}
                """.formatted(command, faces)));
        return body;
    }

    private Path file() {
        return store.root().resolve(campaign.getId()).resolve(DicePresetService.FILE);
    }

    @Test
    void theFileStartsWithCoinAndPlayersChangeOnlyTheirOwnWhileTheDmChangesAll() throws Exception {
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            JsonNode first = inbox.next("dicePresets");
            assertEquals("coin", first.path("presets").get(0).path("command").asText());
            assertEquals("coins", first.path("presets").get(1).path("command").asText());
            assertEquals(TextCatalog.sharedText("chat.gmName"), first.path("presets").get(0).path("ownerName").asText());
            assertTrue(Files.readString(file()).contains("\"coin\""), "a new campaign's file is written with /coin");
            assertEquals(401, presetsHttp("GET", "", null, null, null).statusCode());

            var created = presetsHttp("POST", "", cookie, null, save("Loot", null, "[\"Nothing\", \"{1} coins\"]"));
            assertEquals(200, created.statusCode(), created.body());
            JsonNode announced = inbox.next("dicePresets");
            assertEquals(3, announced.path("presets").size());
            JsonNode loot = announced.path("presets").get(2);
            assertEquals(playerId(), loot.path("owner").asText());
            assertTrue(Files.readString(file()).contains("\"loot\""));

            var clash = presetsHttp("POST", "", cookie, null, save("coin", null, "[\"a\", \"b\"]"));
            assertEquals(400, clash.statusCode());
            assertEquals(TextCatalog.sharedText("dicePresets.error.commandTaken", Map.of("command", "coin",
                    "owner", TextCatalog.sharedText("chat.gmName"), "name", TextCatalog.sharedText("dicePresets.coin.name"))), MAPPER.readTree(clash.body()).path("error").asText());
            assertEquals(TextCatalog.sharedText("dicePresets.error.notOwner"),
                    MAPPER.readTree(presetsHttp("DELETE", "/coin", cookie, null, null).body()).path("error").asText());
            String other = allyCookie("ally");
            assertEquals(400, presetsHttp("POST", "", other, null, save("loot2", "loot", "[\"a\", \"b\"]")).statusCode());

            // The DM edits a player's preset (it stays theirs) and deletes it.
            var dmEdit = presetsHttp("POST", "", null, dmToken(), save("loot2", "loot", "[\"a\", \"b\"]"));
            assertEquals(200, dmEdit.statusCode(), dmEdit.body());
            JsonNode edited = inbox.next("dicePresets").path("presets").get(2);
            assertEquals("loot2", edited.path("command").asText());
            assertEquals(playerId(), edited.path("owner").asText());
            assertEquals(200, presetsHttp("DELETE", "/loot2", null, dmToken(), null).statusCode());
            assertEquals(2, inbox.next("dicePresets").path("presets").size());
            assertEquals(403, presetsHttp("GET", "", null, "forged", null).statusCode());
        } finally { ws.abort(); }
    }

    @Test
    void handEditsReachEveryoneAndABrokenFileBlocksSaves() throws Exception {
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("dicePresets");
            Files.writeString(file(), """
                    {"presets": [{"command": "weather", "name": "Weather", "owner": "dm",
                      "dice": [{"name": "Sky", "sides": 4, "faces": ["Sun", "Rain", "Fog", "Snow"]}]}]}
                    """);
            Files.setLastModifiedTime(file(), FileTime.fromMillis(System.currentTimeMillis() + 5000));
            JsonNode reloaded = inbox.next("dicePresets");
            assertEquals("weather", reloaded.path("presets").get(0).path("command").asText());
            assertFalse(reloaded.has("problem"));

            Files.writeString(file(), "{\"presets\": [{\"command\": \"roll\"}]}");
            Files.setLastModifiedTime(file(), FileTime.fromMillis(System.currentTimeMillis() + 10000));
            JsonNode broken = inbox.next("dicePresets");
            assertTrue(broken.path("problem").asText().startsWith("/roll: "), broken.toString());
            assertEquals("weather", broken.path("presets").get(0).path("command").asText(), "the last good presets stay");
            var blocked = presetsHttp("POST", "", cookie, null, save("loot", null, "[\"a\", \"b\"]"));
            assertEquals(400, blocked.statusCode());
            assertTrue(MAPPER.readTree(blocked.body()).path("error").asText().startsWith(
                    TextCatalog.sharedText("dicePresets.error.fileInvalid", Map.of("problem", "")).strip()), blocked.body());
        } finally { ws.abort(); }
    }

    @Test
    void aRolledItemIsClaimedOnceByItsRollerIntoACharacterAndTheCardShowsWho() throws Exception {
        compendiumDir = catalogs;
        String potion = "Test Starting Health Potion";
        campaign.getActors().add(Campaign.Actor.builder().id("hero").name("Hero").ownerId(playerId()).build());
        ObjectNode sheet = sageArcanaSheet();
        if (sheet.path("className").asText().isBlank()) sheet.put("className", "Test Class");
        if (!sheet.path("inventory").isArray()) sheet.putArray("inventory");
        if (!sheet.path("traits").isArray()) sheet.putArray("traits");
        sheet.remove("mancer");
        store.saveSheet(campaign.getId(), "hero", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("dicePresets");
            String unknown = "[{\"item\": \"No Such Thing\"}, {\"item\": \"No Such Thing\"}]";
            assertEquals(TextCatalog.sharedText("dicePresets.error.unknownItem", Map.of("item", "No Such Thing")),
                    MAPPER.readTree(presetsHttp("POST", "", cookie, null, save("loot", null, unknown)).body()).path("error").asText());
            String items = "[{\"item\": \"test starting health potion\"}, {\"item\": \"" + potion + "\"}]";
            var saved = presetsHttp("POST", "", cookie, null, save("loot", null, items));
            assertEquals(200, saved.statusCode(), saved.body());
            assertTrue(inbox.next("dicePresets").toString().contains("{\"item\":\"" + potion + "\"}"), "spelled as the compendium does");
            assertTrue(presetsHttp("GET", "/items", cookie, null, null).body().contains(potion));

            ws.sendText(MAPPER.createObjectNode().put("type", "roll").put("preset", "loot").toString(), true).join();
            JsonNode roll = inbox.next("roll");
            JsonNode card = roll.path("preset");
            assertEquals(potion, card.path("items").get(0).path("name").asText());
            assertEquals("[\"In the cave: \",{\"item\":0},\".\"]", card.path("reportParts").toString());

            ObjectNode claim = MAPPER.createObjectNode().put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong())
                    .put("item", 0).put("actorId", "hero");
            // Only the player who rolled claims its items.
            var foreign = claimHttp(allyCookie("ally"), claim);
            assertEquals(409, foreign.statusCode());
            assertEquals(TextCatalog.sharedText("itemLinks.notYours", Map.of("name", roll.path("from").asText())),
                    MAPPER.readTree(foreign.body()).path("error").asText());
            var claimed = claimHttp(cookie, claim);
            assertEquals(200, claimed.statusCode(), claimed.body());
            JsonNode update = inbox.next("rollUpdate");
            assertEquals("Hero", update.path("preset").path("items").get(0).path("claimedBy").path("name").asText());
            assertTrue(savedSheet("hero").toString().contains(potion), "the potion is on the sheet");
            var again = claimHttp(cookie, claim);
            assertEquals(409, again.statusCode());
            assertEquals(TextCatalog.sharedText("itemLinks.claimed", Map.of("item", potion, "name", "Hero")),
                    MAPPER.readTree(again.body()).path("error").asText());
            assertEquals(409, claimHttp(cookie, claim.put("item", 3)).statusCode());
        } finally { ws.abort(); }
    }
}
