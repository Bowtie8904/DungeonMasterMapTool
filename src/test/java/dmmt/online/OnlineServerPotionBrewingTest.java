package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Brewing potions with the test catalog's ingredient kit: a long rest starts the brew (the host takes the ingredients and
 * starts the countdown), a tagged action roll advances it by the SRD progress countdown, and the finished potion is handed
 * out (to the party inventory once the brewer carries 5). Deleting the countdown abandons the project.
 */
class OnlineServerPotionBrewingTest extends OnlineServerTestBase {
    private static final String KIT = "Test Ingredient Kit";
    private static final String MOVE = "act:item:" + KIT + "|action-brew";

    private ObjectNode brewer(int heal, int bolster, int tonics) throws Exception {
        compendiumDir = catalogs;
        if (campaign.actor("brewer") == null)
            campaign.getActors().add(Campaign.Actor.builder().id("brewer").name("Brewer").ownerId(playerId()).build());
        ObjectNode sheet = sageArcanaSheet();
        sheet.putObject("proficiency").put("slots", 6).put("total", 6).put("on", 3);
        sheet.remove("mancer");
        if (sheet.path("className").asText().isBlank()) sheet.put("className", "Test Class");
        ArrayNode inventory = sheet.putArray("inventory");
        JsonNode kit = TestCatalogs.entry("items", "test-ingredient-kit");
        inventory.addObject().put("name", KIT).put("type", "gear").put("qty", 1).set("automation", kit.path("automation").deepCopy());
        if (heal > 0) inventory.addObject().put("name", "Test Heal Ingredient").put("type", "gear").put("qty", heal);
        if (bolster > 0) inventory.addObject().put("name", "Test Bolster Ingredient").put("type", "gear").put("qty", bolster);
        if (tonics > 0) {
            PotionRecipe recipe = new PotionRecipe(2, 0, 0, 0, 1, 0, "ingest");
            inventory.add(recipe.inventoryRow("Test Tonic").put("qty", tonics));
        }
        sheet.putArray("effects");
        store.saveSheet(campaign.getId(), "brewer", sheet.toString());
        return sheet;
    }

    private HttpResponse<String> longRest(String cookie, ObjectNode brew) throws Exception {
        ObjectNode saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "brewer"));
        ObjectNode request = MAPPER.createObjectNode().put("actorId", "brewer");
        ObjectNode rest = request.putObject("rest").put("kind", "long").put("report", "LONG REST\nBrewer took 1 downtime move\n• Brew");
        rest.set("sheet", saved.deepCopy().put("shortRestsInRow", 0));
        ObjectNode pick = rest.putArray("picks").addObject().put("move", MOVE);
        if (brew != null) pick.set("brew", brew);
        return featureHttp(cookie, request);
    }

    private static ObjectNode tonic(String name, int heal, int bolster) {
        ObjectNode brew = MAPPER.createObjectNode().put("name", name);
        ObjectNode recipe = brew.putObject("recipe").put("delivery", "ingest");
        recipe.putObject("counts").put("heal", heal).put("bolster", bolster);
        return brew;
    }

    private JsonNode inventoryRow(String name) throws Exception {
        for (JsonNode row : MAPPER.readTree(store.loadSheet(campaign.getId(), "brewer")).path("inventory"))
            if (name.equals(row.path("name").asText())) return row;
        return null;
    }

    private List<ObjectNode> projects() {
        synchronized (server) {
            return server.session().campaign().getPotionProjects().stream().map(ObjectNode::deepCopy).toList();
        }
    }

    private Campaign.Countdown countdown(String id) {
        synchronized (server) {
            return server.session().campaign().getCountdowns().stream().filter(c -> c.id().equals(id)).findFirst().orElse(null);
        }
    }

    private JsonNode check(String cookie, String name, int heal, int soothe) throws Exception {
        ObjectNode body = MAPPER.createObjectNode().put("name", name);
        ObjectNode recipe = body.putObject("recipe").put("delivery", "ingest");
        recipe.putObject("counts").put("heal", heal).put("soothe", soothe);
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/potions/check"))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return MAPPER.readTree(response.body());
    }

    @Test
    void aLongRestStartsTheBrewAndATaggedRollFinishesIt() throws Exception {
        brewer(2, 1, 0);
        String cookie = cookie();
        // A short rest never brews.
        ObjectNode saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "brewer"));
        ObjectNode shortRest = MAPPER.createObjectNode().put("actorId", "brewer");
        ObjectNode rest = shortRest.putObject("rest").put("kind", "short").put("report", "SHORT REST\nBrewer\n• Brew");
        rest.set("sheet", saved.deepCopy());
        rest.putArray("picks").addObject().put("move", MOVE).set("brew", tonic("Test Tonic", 2, 1));
        assertEquals(400, featureHttp(cookie, shortRest).statusCode());

        var response = longRest(cookie, tonic("Test Tonic", 2, 1));
        assertEquals(200, response.statusCode(), response.body());
        assertNull(inventoryRow("Test Heal Ingredient"), "the host took the ingredients");
        assertNull(inventoryRow("Test Bolster Ingredient"));
        List<ObjectNode> projects = projects();
        assertEquals(1, projects.size());
        String countdownId = projects.getFirst().path("countdownId").asText();
        assertEquals(13, projects.getFirst().path("difficulty").asInt());
        assertEquals(2, countdown(countdownId).value(), "3 ingredients ingested: half, rounded up");

        // The name now stands for its effects: other effects are refused, the same effects (another recipe) match.
        assertEquals(TextCatalog.sharedText("potion.error.nameTaken", Map.of("potion", "Test Tonic")),
                check(cookie, "test tonic", 0, 1).path("problem").asText());
        assertEquals("Test Tonic", check(cookie, "Test Tonic", 4, 0).path("match").asText());
        assertEquals(TextCatalog.sharedText("potion.error.catalogName", Map.of("potion", "Test Plain Item")),
                check(cookie, "Test Plain Item", 1, 0).path("problem").asText());
        // A second brew while one is in progress is refused.
        brewerIngredients(2, 1);
        assertEquals(400, longRest(cookie, tonic("Other Tonic", 1, 0)).statusCode());

        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            // Success with Hope against Difficulty 13 (Instinct +3): the countdown advances 2, finishing the potion.
            diceSeed(seedFor(random -> {
                int hope = random.nextInt(12) + 1, fear = random.nextInt(12) + 1;
                return hope > fear && hope + fear + 3 >= 13;
            }));
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12+3\",\"source\":\"trait:Instinct,action,potionProject\","
                    + "\"actorId\":\"brewer\",\"label\":\"Work on Test Tonic\",\"difficulty\":13,\"contributions\":[{\"label\":\"Hope\",\"expression\":\"1d12\"},"
                    + "{\"label\":\"Fear\",\"expression\":\"1d12\"},{\"label\":\"Instinct\",\"expression\":\"3\"}]}", true).join();
            JsonNode roll = inbox.next("roll");
            assertEquals(2, roll.path("projectProgress").path("before").asInt(), roll.toString());
            assertEquals(0, roll.path("projectProgress").path("after").asInt());
        } finally { ws.abort(); }
        assertTrue(projects().isEmpty());
        assertNull(countdown(countdownId), "the finished countdown is removed");
        JsonNode potion = inventoryRow("Test Tonic");
        assertEquals("potion", potion.path("generated").asText());
        assertEquals(1, potion.path("qty").asInt());
        assertEquals(new PotionRecipe(2, 0, 0, 0, 1, 0, "ingest").description(), potion.path("note").asText());
        assertTrue(dmMessages.stream().anyMatch(m -> m.path("potionBrewed").asBoolean()));
    }

    /** Puts ingredients back on the stored sheet. */
    private void brewerIngredients(int heal, int bolster) throws Exception {
        ObjectNode sheet = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "brewer"));
        ArrayNode inventory = sheet.withArray("inventory");
        inventory.addObject().put("name", "Test Heal Ingredient").put("type", "gear").put("qty", heal);
        inventory.addObject().put("name", "Test Bolster Ingredient").put("type", "gear").put("qty", bolster);
        store.saveSheet(campaign.getId(), "brewer", sheet.toString());
    }

    @Test
    void theGmFinishesABrewByStepsAndASixthPotionGoesToThePartyInventory() throws Exception {
        brewer(2, 1, 5);
        String cookie = cookie();
        assertEquals(200, longRest(cookie, tonic("Test Tonic", 2, 1)).statusCode());
        String countdownId = projects().getFirst().path("countdownId").asText();
        server.stepCountdown(countdownId, -1);
        assertEquals(1, countdown(countdownId).value());
        assertEquals(1, projects().size());
        server.stepCountdown(countdownId, -1);
        assertTrue(projects().isEmpty());
        assertEquals(5, inventoryRow("Test Tonic").path("qty").asInt(), "the brewer still carries 5");
        JsonNode party = MAPPER.readTree(store.loadSheet(campaign.getId(), PartyInventory.ID));
        JsonNode stored = null;
        for (JsonNode row : party.path("inventory")) if ("Test Tonic".equals(row.path("name").asText())) stored = row;
        assertEquals(1, stored.path("qty").asInt(), party.toString());
        assertEquals("potion", stored.path("generated").asText());
    }

    @Test
    void deletingTheCountdownAbandonsTheBrewAndItsIngredients() throws Exception {
        brewer(2, 1, 0);
        String cookie = cookie();
        server.publish(state("m1", 5), "m1/l1");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("snapshot");
            assertEquals(200, longRest(cookie, tonic("Test Tonic", 2, 1)).statusCode());
            // A connected page learns of the brew (its next rest works on it instead of starting another).
            JsonNode delta = inbox.next("delta", message -> message.toString().contains("\"potionProjects\""), "no potionProjects delta");
            assertTrue(delta.toString().contains("Test Tonic"));
        } finally { ws.abort(); }
        String countdownId = projects().getFirst().path("countdownId").asText();
        server.deleteCountdown(countdownId);
        assertTrue(projects().isEmpty());
        assertNull(inventoryRow("Test Tonic"));
        assertNull(inventoryRow("Test Heal Ingredient"), "the ingredients are lost");
        // The name is free again once no potion of it exists.
        assertFalse(check(cookie, "Test Tonic", 0, 1).has("problem"));
    }
}
