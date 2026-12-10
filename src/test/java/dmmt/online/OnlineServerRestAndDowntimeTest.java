package dmmt.online;

import java.nio.file.Files;
import dmmt.online.text.TextCatalog;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Rests, downtime moves (foraging, crafting) and the scene and session period resets. */
class OnlineServerRestAndDowntimeTest extends OnlineServerTestBase {
    /**
     * The DM's rest buttons: a short rest adds 1d4 Fear, a long rest 1d4 plus the connected players without an active testing
     * character; both announce the roll in chat and save the Fear, which is capped at the maximum.
     */
    @Test
    void restButtonsRollTheFearAndCountConnectedPlayersWithoutAnActiveTestingCharacter() throws Exception {
        Campaign.Player bob = Campaign.Player.builder().name("Bob").passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build();
        campaign.getPlayers().add(bob);
        Campaign.Actor tester = Campaign.Actor.builder().id("tester").name("Tester").ownerId(bob.getId())
                .testingCharacter(true).disabled(true).build();
        campaign.getActors().add(tester);
        Inbox inbox = new Inbox();
        Inbox bobInbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        WebSocket bobWs = connect(playerCookie(bob), bobInbox);
        try {
            inbox.next("hello");
            bobInbox.next("hello");
            // Bob's testing character is disabled: both players count.
            campaign.setFear(0);
            assertNull(server.restFear(true));
            JsonNode message = inbox.next("chat");
            assertEquals("longRestFear", message.path("system").asText());
            String text = message.path("text").asText();
            assertTrue(text.contains(TextCatalog.sharedPlural("restFear.players", 2, Map.of("count", 2))), text);
            int roll = rolled(text);
            assertEquals(roll + 2, campaign.getFear());
            assertEquals(roll + 2, store.load(campaign.getId()).getFear());
            // An active testing character: Bob no longer counts.
            tester.setDisabled(false);
            campaign.setFear(0);
            assertNull(server.restFear(true));
            text = inbox.next("chat").path("text").asText();
            assertTrue(text.contains(TextCatalog.sharedPlural("restFear.players", 1, Map.of("count", 1))), text);
            assertEquals(rolled(text) + 1, campaign.getFear());
            // A short rest is 1d4 alone; at the maximum the excess is lost and said so.
            campaign.setFear(Campaign.MAX_FEAR);
            assertNull(server.restFear(false));
            JsonNode shortRest = inbox.next("chat");
            assertEquals("shortRestFear", shortRest.path("system").asText());
            text = shortRest.path("text").asText();
            assertFalse(text.contains("restFear.players"), text);
            assertTrue(text.contains(TextCatalog.sharedText("restFear.capped",
                    Map.of("max", Campaign.MAX_FEAR, "lost", rolled(text)))), text);
            assertEquals(Campaign.MAX_FEAR, campaign.getFear());
        } finally {
            ws.abort();
            bobWs.abort();
        }
    }

    /** Physical dice: the rest Fear's d4 is thrown from the DM's seat, and the Fear is gained once it stopped. */
    @Test
    void theRestFearDieIsThrownForTheDm() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            inbox.next("hello");
            diceReady(ws, inbox);
            campaign.setFear(1);
            assertNull(server.restFear(false));
            JsonNode thrown = inbox.next("diceThrow");
            assertEquals("dm", thrown.path("rollerId").asText());
            assertEquals(4, thrown.path("dice").get(0).path("sides").asInt());
            assertEquals(1, campaign.getFear(), "no Fear before the die stopped");
            assertTrue(inbox.all.stream().noneMatch(node -> "chat".equals(node.path("type").asText())));
            ws.sendText(diceResult(thrown, 3), true).join();
            JsonNode message = inbox.next("chat");
            assertEquals("shortRestFear", message.path("system").asText());
            assertEquals(3, rolled(message.path("text").asText()));
            assertEquals(4, campaign.getFear());
            assertEquals(4, store.load(campaign.getId()).getFear());
        } finally { ws.abort(); }
    }

    private static int rolled(String text) {
        var matcher = java.util.regex.Pattern.compile("restFear\\.roll (\\d)").matcher(text);
        assertTrue(matcher.find(), text);
        int roll = Integer.parseInt(matcher.group(1));
        assertTrue(roll >= 1 && roll <= 4, text);
        return roll;
    }

    /**
     * A card whose token pool refills to the Spellcast trait at a new session (the cast records the spent tokens on the cast roll,
     * `requestRoll.record`). Its session refill runs on the host; the cast's token spend and the recorded roll commit through the
     * batch (AutomationBatchArmorClearAndTokensTest), and the damage reads the cast's own record in the browser
     * (armor-clear-reaction-and-attachment-rules.test.ts).
     */
    @Test
    void aSessionTokenCardRefillsItsTokensOnANewSession() throws Exception {
        ObjectNode sheet = sageArcanaSheet(SESSION_TOKENS);
        JsonNode card = null;
        for (JsonNode row : sheet.path("loadout")) if (SESSION_TOKENS.equals(row.path("name").asText())) card = row;
        assertNotNull(card);
        assertTrue(card.path("automation").has("rules"), card.toString());
        assertTrue(card.path("automation").toString().contains("\"record\""));
        // A v2 row carries its instance ID (the browser's syncAutomationState assigns it before the first save).
        rd3SetInstance(sheet, "loadout", SESSION_TOKENS, "chaos-card");
        sheet.put("name", "Caster");
        sheet.putObject("proficiency").put("on", 1).put("total", 1).put("slots", 6);
        sheet.remove("resources");
        campaign.getActors().add(Campaign.Actor.builder().id("chaos-v2").name("Caster").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "chaos-v2", sheet.toString());
        assertNull(server.newSession());
        assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "chaos-v2")).path("resources").path(SESSION_POOL).asInt(),
                dmMessages.toString() + MAPPER.readTree(store.loadSheet(campaign.getId(), "chaos-v2")).path("resources"));
        // The cast's spend is recorded on the roll the sheet posts (v2record:tokens:2) and kept by the host as it is; the damage
        // roll the sheet posts from that record (2d10) is accepted whatever the pool holds now (3): the host never evaluates
        // rollRecord or reads the pool for it: the damage reads the cast's saved spend, not the current pool.
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            ws.sendText(MAPPER.createObjectNode().put("type", "roll").put("kind", "duality").put("actorId", "chaos-v2")
                    .put("expression", "2d12+30").put("source", "action,featureAction:card:" + SESSION_TOKENS + ":cast,trait:Instinct,spellcast,"
                            + "card:" + SESSION_TOKENS + ",v2record:tokens:2").toString(), true).join();
            JsonNode cast = inbox.next("roll");
            assertTrue(List.of(cast.path("source").asText().split(",")).contains("v2record:tokens:2"), cast.toString());
            ws.sendText(MAPPER.createObjectNode().put("type", "roll").put("kind", "dice").put("actorId", "chaos-v2")
                    .put("expression", "2d10").put("source", "damage,magicdamage,featureAction:card:" + SESSION_TOKENS + ":damage").toString(), true).join();
            JsonNode damage = inbox.next("roll");
            assertEquals("2d10", damage.path("expression").asText());
            assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "chaos-v2")).path("resources").path(SESSION_POOL).asInt());
        } finally { ws.abort(); }
    }

    private static final String SESSION_TOKENS = "Test Session Token Card";
    private static final String SESSION_POOL = "test-session-tokens";

    /**
     * The five consumables a forage roll finds. The host names them by catalog id (RestService.FORAGED_ITEMS), so the hosted
     * test catalogs get fictional entries under those ids.
     */
    private static final List<String> FORAGED = List.of("foraged-food", "foraged-relic", "foraged-rune", "foraged-vial", "foraged-charm");

    private void hostForagedItems() throws Exception {
        for (String id : FORAGED) {
            ObjectNode entry = MAPPER.createObjectNode().put("id", id).put("name", "Test Found " + id.substring("foraged-".length())).put("rarity", "Common")
                    .put("text", "A fictional consumable a forage roll finds.");
            ObjectNode rule = entry.putObject("automation").putArray("rules").addObject().put("id", "action-use").put("label", "Test Use");
            rule.putObject("trigger").put("type", "action");
            rule.putArray("steps").addObject().put("type", "consumeItem").put("amount", 1);
            rule.putObject("texts").put("button", "Test Use").put("chatButton", "Test Use").put("roll", "Test Use").put("reportTitle", "{source} - Test Use");
            Files.writeString(catalogs.resolve("consumables").resolve(id + ".json"), MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(entry));
        }
    }

    @Test
    void foragedVialsStackForRolledAndChosenRewardsWithoutMergingDifferentItems() throws Exception {
        hostForagedItems();
        ObjectNode before = sageArcanaSheet("Test Forage Card");
        campaign.getActors().add(Campaign.Actor.builder().id("gatherer").name("Gatherer").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "gatherer", before.toString());
        String cookie = cookie();
        long vialSeed = 0, choiceSeed = 0;
        while (new java.util.Random(vialSeed).nextInt(6) != 3) vialSeed++;
        while (new java.util.Random(choiceSeed).nextInt(6) != 5) choiceSeed++;
        for (int attempt = 0; attempt < 3; attempt++) {
            ObjectNode saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "gatherer"));
            if (attempt == 1) {
                ObjectNode customized = saved.path("inventory").get(0).deepCopy();
                customized.put("note", "Personalized vial");
                saved.withArray("inventory").add(customized);
                store.saveSheet(campaign.getId(), "gatherer", saved.toString());
            }
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "gatherer");
            ObjectNode rest = request.putObject("rest").put("kind", "long");
            rest.set("sheet", saved.deepCopy().put("shortRestsInRow", 0));
            rest.putArray("picks").addObject().put("move", "act:card:Test Forage Card|action-forage");
            diceSeed(attempt == 2 ? choiceSeed : vialSeed);
            var response = featureHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            if (attempt == 2) {
                JsonNode reward = dmMessages.stream().filter(m -> m.path("actionBenefits").path("options").size() == 5)
                        .reduce((first, last) -> last).orElseThrow();
                response = featureHttp(cookie, benefitRequest("gatherer", reward, "foraged-vial"));
                assertEquals(200, response.statusCode(), response.body());
            }
            JsonNode inventory = MAPPER.readTree(store.loadSheet(campaign.getId(), "gatherer")).path("inventory");
            assertEquals(attempt == 0 ? 1 : 2, inventory.size(), inventory.toString());
            assertEquals(attempt + 1, inventory.get(0).path("qty").asInt());
            assertEquals("Test Found vial", inventory.get(0).path("name").asText());
            assertTrue(inventory.get(0).path("automation").isObject());
            if (attempt > 0) {
                assertEquals(1, inventory.get(1).path("qty").asInt());
                assertEquals("Personalized vial", inventory.get(1).path("note").asText());
            }
        }
    }

    /** Physical dice: a forage die is thrown before the rest commits, and the rest forages with its face. */
    @Test
    void aForageDieIsThrownBeforeTheRestCommits() throws Exception {
        hostForagedItems();
        ObjectNode before = sageArcanaSheet("Test Forage Card");
        campaign.getActors().add(Campaign.Actor.builder().id("gatherer").name("Gatherer").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "gatherer", before.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            diceReady(ws, inbox);
            ObjectNode saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "gatherer"));
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "gatherer");
            ObjectNode rest = request.putObject("rest").put("kind", "long");
            rest.set("sheet", saved.deepCopy().put("shortRestsInRow", 0));
            rest.putArray("picks").addObject().put("move", "act:card:Test Forage Card|action-forage");
            var response = postAsync(cookie, "/api/feature", request);
            JsonNode thrown = inbox.next("diceThrow");
            assertEquals(1, thrown.path("dice").size());
            assertEquals(6, thrown.path("dice").get(0).path("sides").asInt());
            assertFalse(response.isDone(), "the response waits for the die");
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "gatherer")).path("inventory").size());
            ws.sendText(diceResult(thrown, 4), true).join();
            var answered = response.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(200, answered.statusCode(), answered.body());
            JsonNode inventory = MAPPER.readTree(store.loadSheet(campaign.getId(), "gatherer")).path("inventory");
            assertEquals("Test Found vial", inventory.get(0).path("name").asText(), inventory.toString());
        } finally { ws.abort(); }
    }

    /**
     * A recipe (a downtime action rule whose restConfig names the crafted consumable) crafts through the host rest,
     * keyed by the move ID the rest dialog sends; a legacy move ID of the source crafts nothing.
     */
    @Test
    void recipeDowntimeMovesCraftTheirCatalogConsumableWithinTheCarryCap() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("v2-brewer").name("Brewer").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet(COMMUNITY);
        ObjectNode recipe = (ObjectNode) deathEntry("items.json", "Test Craft Recipe");
        JsonNode crafted = TestCatalogs.entry("consumables", recipe.path("automation").path("rules").get(0).path("steps").get(0).path("craft").asText());
        sheet.putArray("inventory").addObject().put("name", recipe.path("name").asText()).put("type", "gear").put("qty", 1)
                .set("automation", recipe.path("automation").deepCopy());
        sheet.putArray("effects");
        store.saveSheet(campaign.getId(), "v2-brewer", sheet.toString());
        String cookie = cookie();
        java.util.function.BiFunction<ObjectNode, String, ObjectNode> restRequest = (saved, move) -> {
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "v2-brewer");
            ObjectNode rest = request.putObject("rest").put("kind", "long").put("report", "Long rest.");
            rest.set("sheet", saved.deepCopy().put("shortRestsInRow", 0));
            rest.putArray("picks").addObject().put("move", move);
            return request;
        };
        String v2Move = "act:item:Test Craft Recipe|action-use";
        ObjectNode saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "v2-brewer"));
        assertEquals(200, featureHttp(cookie, restRequest.apply(saved, "act:item:Test Craft Recipe|use")).statusCode());
        assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "v2-brewer")).path("inventory").size());
        for (int attempt = 0; attempt < 2; attempt++) {
            saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "v2-brewer"));
            var response = featureHttp(cookie, restRequest.apply(saved, v2Move));
            assertEquals(200, response.statusCode(), response.body());
        }
        JsonNode inventory = MAPPER.readTree(store.loadSheet(campaign.getId(), "v2-brewer")).path("inventory");
        assertEquals(2, inventory.size(), inventory.toString());
        JsonNode potion = inventory.get(1);
        assertEquals(crafted.path("name").asText(), potion.path("name").asText());
        assertEquals("consumable", potion.path("type").asText());
        assertEquals(2, potion.path("qty").asInt());
        assertEquals(crafted.path("automation"), potion.path("automation"));
        String craftedLine = TextCatalog.sharedText("rest.crafted", java.util.Map.of("source", "Test Craft Recipe", "item", crafted.path("name").asText()));
        assertTrue(dmMessages.stream().anyMatch(m -> m.path("text").asText().contains(craftedLine)));
        saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "v2-brewer"));
        ((ObjectNode) saved.path("inventory").get(1)).put("qty", 5);
        store.saveSheet(campaign.getId(), "v2-brewer", saved.toString());
        var response = featureHttp(cookie, restRequest.apply(saved, v2Move));
        assertEquals(400, response.statusCode());
        assertTrue(response.body().contains("already carry 5 " + crafted.path("name").asText()), response.body());
    }

    /**
     * The items a rest report's lines name (a downtime table's item outcomes) become the message's item links: only compendium
     * items its line shows, spelled as the compendium does. The resting player claims each once; another player cannot.
     */
    @Test
    void aRestReportLinksTheItemsItsLinesNameForTheRestingPlayerToClaim() throws Exception {
        compendiumDir = catalogs;
        campaign.getActors().add(Campaign.Actor.builder().id("forager").name("Forager").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet(COMMUNITY);
        sheet.putArray("inventory");
        sheet.putArray("effects");
        if (sheet.path("className").asText().isBlank()) sheet.put("className", "Test Class");
        if (!sheet.path("traits").isArray()) sheet.putArray("traits");
        sheet.remove("mancer");
        store.saveSheet(campaign.getId(), "forager", sheet.toString());
        String cookie = cookie();
        ObjectNode saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "forager"));
        ObjectNode request = MAPPER.createObjectNode().put("actorId", "forager");
        ObjectNode rest = request.putObject("rest").put("kind", "long")
                .put("report", "LONG REST\nForager took 1 downtime move\n• Kit: 1d6 = 4: Test Plain Item\n• Kit: 1d6 = 2: No Such Item");
        rest.set("sheet", saved.deepCopy().put("shortRestsInRow", 0));
        rest.putArray("picks");
        ArrayNode items = rest.putObject("result").putArray("items");
        items.addObject().put("line", 0).put("name", "test plain item");
        items.addObject().put("line", 1).put("name", "No Such Item");
        items.addObject().put("line", 1).put("name", "Test Plain Item");
        items.addObject().put("line", 7).put("name", "Test Plain Item");
        var response = featureHttp(cookie, request);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode message = dmMessages.stream().filter(m -> m.has("itemLinks")).reduce((a, b) -> b).orElseThrow();
        assertEquals("[{\"line\":2,\"name\":\"Test Plain Item\"}]", message.path("itemLinks").toString());

        ObjectNode claim = MAPPER.createObjectNode().put("id", message.path("id").asLong()).put("ts", message.path("ts").asLong())
                .put("item", 0).put("actorId", "forager");
        java.util.function.BiFunction<String, JsonNode, HttpResponse<String>> claimHttp = (who, body) -> {
            try {
                return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/item-links/claim"))
                        .header("Content-Type", "application/json").header("Cookie", who)
                        .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofString());
            } catch (Exception e) { throw new AssertionError(e); }
        };
        var foreign = claimHttp.apply(allyCookie("ally"), claim);
        assertEquals(409, foreign.statusCode());
        assertEquals(TextCatalog.sharedText("itemLinks.notYours", Map.of("name", message.path("from").asText())),
                MAPPER.readTree(foreign.body()).path("error").asText());
        var claimed = claimHttp.apply(cookie, claim);
        assertEquals(200, claimed.statusCode(), claimed.body());
        assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "forager")).path("inventory").toString().contains("Test Plain Item"));
        JsonNode stored = store.historyEntry(campaign.getId(), message.path("id").asLong(), message.path("ts").asLong());
        assertEquals("Forager", stored.path("itemLinks").get(0).path("claimedBy").path("name").asText());
        var again = claimHttp.apply(cookie, claim);
        assertEquals(TextCatalog.sharedText("itemLinks.claimed", Map.of("item", "Test Plain Item", "name", "Forager")),
                MAPPER.readTree(again.body()).path("error").asText());
    }

    /**
     * A rest the sheet commits itself posts its report as a chat message: the items its lines name ({@code reportItems}) become
     * the message's item links on a public short or long rest report only.
     */
    @Test
    void aRestReportPostedAsChatLinksTheItemsItsLinesName() throws Exception {
        compendiumDir = catalogs;
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            String text = "LONG REST\nForager took 1 downtime move\n• Kit: 1d6 = 4: Test Plain Item";
            ObjectNode chat = MAPPER.createObjectNode().put("type", "chat").put("text", text).put("whisper", false);
            chat.putArray("reportItems").addObject().put("line", 0).put("name", "test plain item");
            ws.sendText(chat.toString(), true).join();
            JsonNode posted = inbox.next("chat");
            assertEquals("[{\"line\":2,\"name\":\"Test Plain Item\"}]", posted.path("itemLinks").toString());
            // Not a rest report: no links.
            ws.sendText(chat.deepCopy().put("text", "Kit: Test Plain Item").toString(), true).join();
            assertFalse(inbox.next("chat").has("itemLinks"));
        } finally { ws.abort(); }
    }

    private JsonNode rd2Automation(String file, String id) throws Exception {
        JsonNode catalog = TestCatalogs.read(catalogs, file);
        for (JsonNode entry : catalog.path("entries"))
            if (id.equals(entry.path("id").asText())) return entry.path("automation").deepCopy();
        throw new AssertionError("Missing catalog entry " + id);
    }

    /**
     * The host takes the rest a sheet commits with a rest benefit (an item the rest uses up, the Hope a benefit needs as the rest
     * starts, a move modifier). The benefit runs on the rest's sheet, which the host validates (identity, tracks, Hope gained only
     * by Prepare, one commit per rest); nothing of the v2 form reaches the host's own rest steps (its ally and craft/forage steps
     * read other fields), so the committed sheet is accepted and a Hope gain no move grants is refused.
     */
    @Test
    void restsWithRestBenefitsAreCommittedAsTheSheetSendsThem() throws Exception {
        // file, id, row kind (loadout card, consumable, item), rest kind, picks
        String[][] cases = {
                {"consumables.json", "test-extra-move-potion", "consumable", "short", "tend,stress,prepare"},
                {"consumables.json", "test-long-rest-sap", "consumable", "long", ""},
                {"consumables.json", "test-rest-roll-moss", "consumable", "short", ""},
                {"consumables.json", "test-stress-bonus-weed", "consumable", "short", "stress"},
                {"items.json", "test-hope-locket", "gear", "long", ""},
                {"domain-cards.json", "test-ally-tend-bonus-card", "card", "short", "tend"},
        };
        String cookie = cookie();
        for (String[] item : cases) {
            String file = item[0], id = item[1], row = item[2], kind = item[3];
            {
                String actorId = "rest-" + id;
                campaign.getActors().add(Campaign.Actor.builder().id(actorId).name("Rester " + actorId).ownerId(playerId()).build());
                ObjectNode sheet = bloodSheet();
                sheet.putObject("hope").put("on", 5).put("slots", 6);
                sheet.putObject("hp").put("on", 4).put("slots", 6);
                sheet.putObject("stress").put("on", 3).put("slots", 6);
                sheet.putObject("armorTrack").put("on", 0).put("slots", 4);
                sheet.putArray("effects");
                sheet.put("shortRestsInRow", 0);
                JsonNode automation = rd2Automation(file, id);
                if (row.equals("card")) {
                    for (JsonNode card : TestCatalogs.read(catalogs, file).path("entries"))
                        if (id.equals(card.path("id").asText())) sheet.withArray("loadout").add(((ObjectNode) card.deepCopy()).set("automation", automation));
                } else {
                    String name = null;
                    for (JsonNode entry : TestCatalogs.read(catalogs, file).path("entries"))
                        if (id.equals(entry.path("id").asText())) name = entry.path("name").asText();
                    sheet.putArray("inventory").addObject().put("name", name).put("type", row).put("qty", 2).set("automation", automation);
                }
                store.saveSheet(campaign.getId(), actorId, sheet.toString());
                ObjectNode next = sheet.deepCopy().put("shortRestsInRow", kind.equals("short") ? 1 : 0);
                switch (id) {
                    case "test-extra-move-potion" -> { next.withObject("/hope").put("on", 6); next.withObject("/stress").put("on", 1); next.withObject("/hp").put("on", 2); }
                    case "test-long-rest-sap" -> next.withObject("/stress").put("on", 0);
                    case "test-rest-roll-moss" -> next.withObject("/hp").put("on", 1);
                    case "test-stress-bonus-weed" -> next.withObject("/stress").put("on", 0);
                    case "test-hope-locket" -> next.withObject("/hope").put("on", 4);
                    default -> next.withObject("/hp").put("on", 2);
                }
                if (row.equals("consumable") || row.equals("gear")) ((ObjectNode) next.path("inventory").get(0)).put("qty", 1);
                ObjectNode body = MAPPER.createObjectNode().put("actorId", actorId);
                ObjectNode rest = body.putObject("rest").put("kind", kind).put("report", "Rested with " + id + ".");
                rest.set("sheet", next);
                var picks = rest.putArray("picks");
                if (!item[4].isEmpty()) for (String move : item[4].split(",")) {
                    var pick = picks.addObject().put("move", move);
                    if (move.equals("tend") && id.equals("test-ally-tend-bonus-card")) pick.put("ally", true);
                }
                var response = featureHttp(cookie, body);
                assertEquals(200, response.statusCode(), id + ": " + response.body());
                JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), actorId));
                for (String track : List.of("hope", "hp", "stress"))
                    assertEquals(next.path(track).path("on").asInt(), saved.path(track).path("on").asInt(), id + " " + track);
                assertEquals(next.path("shortRestsInRow").asInt(), saved.path("shortRestsInRow").asInt(), id);
                for (int i = 0; i < next.path("inventory").size(); i++)
                    assertEquals(next.path("inventory").get(i).path("qty").asInt(), saved.path("inventory").get(i).path("qty").asInt(), id);
                // A Hope gain no picked move grants is refused (the rest was committed, so reset the actor first).
                store.saveSheet(campaign.getId(), actorId, sheet.toString());
                ObjectNode greedy = next.deepCopy();
                greedy.withObject("/hope").put("on", 6);
                greedy.withObject("/stress").put("on", 3);
                if (!id.equals("test-extra-move-potion")) {
                    ObjectNode forged = MAPPER.createObjectNode().put("actorId", actorId);
                    forged.putObject("rest").put("kind", kind).put("report", "Forged.").set("sheet", greedy);
                    forged.path("rest").withArray("picks");
                    assertEquals(400, featureHttp(cookie, forged).statusCode(), id + " forged Hope");
                }
            }
        }
    }

    /**
     * The rest request of a card letting an ally take a long-rest move and a card repairing the allies' armor: the rest's own
     * changes (the long-move card's Hope) are on its sheet, and its operations on the other characters (the browser's
     * `result.allies`: the repair, the long-move effect) as the rest run recorded them from the host-linked copies.
     */
    private ObjectNode z2RestRequest(ObjectNode before, int allyArmorRead) {
        ObjectNode body = MAPPER.createObjectNode().put("actorId", "resting");
        ObjectNode rest = body.putObject("rest").put("kind", "short").put("report", "Repair Armor.");
        ObjectNode next = before.deepCopy().put("shortRestsInRow", 1);
        next.withObject("/armorTrack").put("on", 0);
        next.withObject("/hope").put("on", before.path("hope").path("on").asInt() - 1);
        rest.set("sheet", next);
        rest.putArray("picks").addObject().put("move", "repair");
        ObjectNode options = rest.putObject("options");
        options.putObject("passives").put("recovery|rest-ally", true);
        options.putObject("targets").putArray("recovery|rest-ally").add("rest-ally");
        var allies = rest.putObject("result").putArray("allies");
        ObjectNode armorer = allies.addObject().put("source", "armorer").put("kind", "card").put("name", "Test Ally Armor Repair Card")
                .put("rule", "rest-modifier-0").put("label", "Test Ally Repair");
        ObjectNode repair = armorer.putArray("operations").addObject().put("type", "change");
        repair.putObject("resource").putObject("resource").put("actor", "rest-ally").put("track", "armor");
        repair.put("operation", "clear").put("requested", 1).put("amount", Math.min(1, allyArmorRead))
                .put("before", allyArmorRead).put("after", allyArmorRead - Math.min(1, allyArmorRead));
        ObjectNode recovery = allies.addObject().put("source", "recovery").put("kind", "card").put("name", "Test Ally Long Move Card")
                .put("rule", "rest-ally").put("label", "Test Ally Long Move");
        ObjectNode grant = recovery.putArray("operations").addObject().put("type", "applyEffect").put("holder", "rest-ally")
                .put("id", "recovery-effect").put("source", "recovery");
        ObjectNode effect = grant.putObject("effect").put("key", "Test Ally Long Move").put("name", "Test Ally Long Move").put("kind", "buff")
                .put("duration", "rest").put("stacking", "replaceSource");
        ObjectNode rule = effect.putObject("automation").putArray("rules").addObject().put("id", "rest-config");
        rule.putObject("trigger").put("type", "passive");
        rule.putArray("steps").addObject().put("type", "restConfig").put("longMovesInShort", true);
        grant.putObject("params");
        return body;
    }

    @Test
    void allyRestCardsPayTheLongMoveOnceRepairNamedAlliesAndRejectDuplicateCommit() throws Exception {
        // The rest request of the long-move and armor repair cards carries the operations on the ally.
        campaign.getActors().add(Campaign.Actor.builder().id("resting").name("Resting").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("rest-ally").name("Repaired Ally").ownerId(playerId()).build());
        ObjectNode before = bloodSheet("test-ally-long-move-card", "test-ally-armor-repair-card");
        assertEquals(2, before.path("loadout").size());
        for (JsonNode card : before.path("loadout"))
            ((ObjectNode) card).put("instanceId", "test-ally-long-move-card".equals(card.path("id").asText()) ? "recovery" : "armorer");
        before.putObject("description").put("Notes", "r".repeat(70_000));
        before.putObject("armorTrack").put("on", 3).put("slots", 6);
        store.saveSheet(campaign.getId(), "resting", before.toString());
        ObjectNode ally = bloodSheet();
        ally.putObject("armorTrack").put("on", 2).put("slots", 6);
        store.saveSheet(campaign.getId(), "rest-ally", ally.toString());
        String cookie = cookie();
        // A change staged from a stale copy of the ally (it read 3 marked Armor Slots) is refused, and nothing changes.
        var stale = featureHttp(cookie, z2RestRequest(before, 3));
        assertEquals(409, stale.statusCode(), stale.body());
        assertEquals(before, MAPPER.readTree(store.loadSheet(campaign.getId(), "resting")));
        assertEquals(ally, MAPPER.readTree(store.loadSheet(campaign.getId(), "rest-ally")));
        // An operation a rule does not declare (a non-rest rule, the resting character itself) is refused.
        ObjectNode undeclared = z2RestRequest(before, 2);
        ((ObjectNode) undeclared.path("rest").path("result").path("allies").get(1)).put("rule", "rest-config");
        assertEquals(403, featureHttp(cookie, undeclared).statusCode());
        ObjectNode self = z2RestRequest(before, 2);
        ((ObjectNode) self.path("rest").path("result").path("allies").get(1).path("operations").get(0)).put("holder", "resting");
        assertEquals(400, featureHttp(cookie, self).statusCode());
        ObjectNode body = z2RestRequest(before, 2);
        var response = featureHttp(cookie, body);
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(5, MAPPER.readTree(store.loadSheet(campaign.getId(), "resting")).path("hope").path("on").asInt());
        JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "rest-ally"));
        assertEquals(1, saved.path("armorTrack").path("on").asInt());
        JsonNode granted = saved.path("effects").path(0);
        assertEquals("Test Ally Long Move", granted.path("name").asText());
        assertEquals("rest", granted.path("until").asText());
        assertEquals("resting", granted.path("sourceActorId").asText());
        // The ally's next short rest may take one long-rest move (the host's rest check reads the held effect's declaration).
        assertTrue(BoneValorRules.longMovesInShort(granted.path("automation")));
        assertEquals(400, featureHttp(cookie, body).statusCode());
    }

    @Test
    void versionedRestAndDamageActionsReturnLatestSheetWithoutApplyingStaleSnapshots() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("versioned-rest").name("Resting").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("versioned-damage").name("Damaged").ownerId(playerId()).build());
        ObjectNode beforeRest = bloodSheet();
        beforeRest.putObject("armorTrack").put("on", 0).put("slots", 6);
        store.saveSheet(campaign.getId(), "versioned-rest", beforeRest.toString());
        String cookie = cookie();
        String staleRestVersion = MAPPER.readTree(sheetRead(cookie, "versioned-rest").body()).path("version").asText();
        ObjectNode latestRest = beforeRest.deepCopy().put("notes", "DM note").put("gold", 25);
        store.saveSheet(campaign.getId(), "versioned-rest", latestRest.toString());

        ObjectNode restBody = MAPPER.createObjectNode().put("actorId", "versioned-rest").put("expectedSheetVersion", staleRestVersion);
        ObjectNode staleRest = restBody.putObject("rest").put("kind", "short").put("report", "Short rest.");
        staleRest.set("sheet", beforeRest.deepCopy().put("shortRestsInRow", 1));
        staleRest.putArray("picks");
        staleRest.putObject("options");
        var restConflict = featureHttp(cookie, restBody);
        assertEquals(409, restConflict.statusCode(), restConflict.body());
        JsonNode restConflictBody = MAPPER.readTree(restConflict.body());
        assertEquals("DM note", restConflictBody.path("sheet").path("notes").asText());
        assertEquals(25, restConflictBody.path("sheet").path("gold").asInt());
        assertEquals(latestRest, MAPPER.readTree(store.loadSheet(campaign.getId(), "versioned-rest")));

        restBody.put("expectedSheetVersion", restConflictBody.path("version").asText());
        ((ObjectNode) restBody.path("rest")).set("sheet", latestRest.deepCopy().put("shortRestsInRow", 1));
        var restRetry = featureHttp(cookie, restBody);
        assertEquals(200, restRetry.statusCode(), restRetry.body());
        JsonNode savedRest = MAPPER.readTree(store.loadSheet(campaign.getId(), "versioned-rest"));
        assertEquals("DM note", savedRest.path("notes").asText());
        assertEquals(25, savedRest.path("gold").asInt());
        assertEquals(1, savedRest.path("shortRestsInRow").asInt());

        ObjectNode beforeDamage = bloodSheet("test-fear-brace-card");
        store.saveSheet(campaign.getId(), "versioned-damage", beforeDamage.toString());
        String staleDamageVersion = MAPPER.readTree(sheetRead(cookie, "versioned-damage").body()).path("version").asText();
        ObjectNode latestDamage = beforeDamage.deepCopy().put("notes", "Updated by DM").put("gold", 17);
        store.saveSheet(campaign.getId(), "versioned-damage", latestDamage.toString());
        ObjectNode damageBody = MAPPER.createObjectNode().put("actorId", "versioned-damage").put("expectedSheetVersion", staleDamageVersion);
        damageBody.putObject("incomingDamage").set("sheet", beforeDamage);
        var damageConflict = featureHttp(cookie, damageBody);
        assertEquals(409, damageConflict.statusCode(), damageConflict.body());
        JsonNode damageConflictBody = MAPPER.readTree(damageConflict.body());
        assertEquals("Updated by DM", damageConflictBody.path("sheet").path("notes").asText());
        assertEquals(17, damageConflictBody.path("sheet").path("gold").asInt());
        assertEquals(latestDamage, MAPPER.readTree(store.loadSheet(campaign.getId(), "versioned-damage")));
    }

    /**
     * The resting character's own Repair move that asks for more Armor Slots than are marked gains an overflow armor's Hope once
     * (the browser's rest applies the armor's rule), and the host's rest check accepts that Hope from the armor's armor.cleared
     * rule; it adds nothing of its own.
     */
    @Test
    void restRepairGainsTheOverflowArmorsHopeOnce() throws Exception {
        {
            String actorId = "reservoir-rest-v2";
            campaign.getActors().add(Campaign.Actor.builder().id(actorId).name("Plated").ownerId(playerId()).build());
            ObjectNode before = witchHostSheet();
            JsonNode entry = TestCatalogs.entry("armor", "test-overflow-armor");
            ObjectNode armor = before.putObject("activeArmor").put("name", entry.path("name").asText()).put("score", 3).put("instanceId", "armor-reservoir");
            armor.set("feature", entry.path("feature").deepCopy());
            armor.set("automation", entry.path("automation").deepCopy());
            before.putObject("armorTrack").put("on", 1).put("slots", 3);
            before.withObject("/hope").put("on", 2).put("slots", 6);
            store.saveSheet(campaign.getId(), actorId, before.toString());
            // Repair asked for 4 slots with 1 marked: the browser cleared it and gained the armor's 1 Hope (no Prepare).
            ObjectNode next = before.deepCopy().put("shortRestsInRow", before.path("shortRestsInRow").asInt() + 1);
            next.withObject("/armorTrack").put("on", 0);
            next.withObject("/hope").put("on", 3);
            ObjectNode body = MAPPER.createObjectNode().put("actorId", actorId);
            ObjectNode rest = body.putObject("rest").put("kind", "short").put("report", "Short rest.");
            rest.set("sheet", next);
            rest.putArray("picks").addObject().put("move", "repair");
            rest.putObject("options");
            if (guardedCookie == null) guardedCookie = cookie();
            var response = featureHttp(guardedCookie, body);
            assertEquals(200, response.statusCode(), response.body());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), actorId));
            assertEquals(3, saved.path("hope").path("on").asInt());
            assertEquals(0, saved.path("armorTrack").path("on").asInt());
        }
        // A sheet without the overflow armor keeps Prepare's bound.
        campaign.getActors().add(Campaign.Actor.builder().id("plain-rest").name("Plain").ownerId(playerId()).build());
        ObjectNode plain = witchHostSheet();
        plain.withObject("/hope").put("on", 2).put("slots", 6);
        store.saveSheet(campaign.getId(), "plain-rest", plain.toString());
        ObjectNode next = plain.deepCopy().put("shortRestsInRow", plain.path("shortRestsInRow").asInt() + 1);
        next.withObject("/hope").put("on", 3);
        ObjectNode body = MAPPER.createObjectNode().put("actorId", "plain-rest");
        ObjectNode rest = body.putObject("rest").put("kind", "short").put("report", "Short rest.");
        rest.set("sheet", next);
        rest.putArray("picks").addObject().put("move", "repair");
        rest.putObject("options");
        assertEquals(400, featureHttp(guardedCookie, body).statusCode());
    }

    private ObjectNode rd3UseBatch(String actorId, String key, String kind, String name, JsonNode roll, String per) {
        ObjectNode request = rd3Batch(actorId, "rest-use", key, kind, name, roll);
        request.withArray("operations").addObject().put("type", "use").put("source", key).put("counter", "source")
                .put("used", 1).put("max", 1).put("per", per);
        return request;
    }

    private static final String REWARD_POOL = "test-reward-dice";

    private ObjectNode rewardPoolClaim(JsonNode roll, int before) {
        ObjectNode claim = rd3Batch("reward-actor", "hope-reward-pool", "slayer", "feature", "Test Reward Pool", roll);
        claim.withArray("operations").addObject().put("type", "rollReward").put("source", "slayer").put("instead", true);
        rd3Pool(claim, "slayer", "reward-actor", REWARD_POOL, before, 1);
        return claim;
    }

    /**
     * A subclass dice pool that replaces the Hope reward: the roll's reward is the alternative claim (rule hope-reward-pool) that
     * adds a die instead of Hope and closes the claim; unspent dice become Hope (capped) only at a new session, never at a scene end,
     * and are cleared once.
     */
    @Test
    void aRewardPoolIsExclusiveAndUnspentDiceBecomeHopeOnNewSessionOnly() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Warrior").ownerId(playerId()).build());
        ObjectNode sheet = classFeatureSheet("test-session-class-pool-path-foundation");
        sheet.put("name", "Warrior");
        sheet.putObject("proficiency").put("on", 3).put("total", 3).put("slots", 6);
        rd3SetInstance(sheet, "features", "Test Reward Pool", "slayer");
        sheet.withObject("/resources").put(REWARD_POOL, 1);
        sheet.withObject("/hope").put("on", 6);
        store.saveSheet(campaign.getId(), "reward-actor", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            JsonNode roll = rd3Roll(ws, inbox, "reward-actor", "action,attack", "hope");
            var response = automationBatchHttp(cookie, rewardPoolClaim(roll, 1));
            assertEquals(200, response.statusCode(), response.body());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
            assertEquals(2, saved.path("resources").path(REWARD_POOL).asInt());
            assertEquals(6, saved.path("hope").path("on").asInt());
            // One claim per roll: neither the Hope claim nor a second pool die.
            assertEquals(400, rewardHttp(cookie, "reward-actor", roll).statusCode());
            assertTrue(List.of(400, 409).contains(automationBatchHttp(cookie, rewardPoolClaim(roll, 2)).statusCode()));
            // A reaction roll, a critical and a roll with Fear are refused by the claim's own host checks.
            for (String[] other : new String[][] {{"reaction,action", "hope"}, {"action", "equal"}, {"action", "fear"}}) {
                JsonNode refusedRoll = rd3Roll(ws, inbox, "reward-actor", other[0], other[1]);
                assertTrue(List.of(400, 403).contains(automationBatchHttp(cookie, rewardPoolClaim(refusedRoll, 2)).statusCode()), other[0] + " " + other[1]);
            }
        } finally { ws.abort(); }
        ObjectNode stored = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        assertEquals(2, stored.path("resources").path(REWARD_POOL).asInt());
        stored.withObject("/hope").put("on", 3);
        store.saveSheet(campaign.getId(), "reward-actor", stored.toString());
        assertNull(server.endScene());
        assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("resources").path(REWARD_POOL).asInt());
        assertNull(server.newSession());
        JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        assertEquals(0, saved.path("resources").path(REWARD_POOL).asInt());
        assertEquals(5, saved.path("hope").path("on").asInt());
        assertNull(server.newSession());
        assertEquals(5, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("hope").path("on").asInt());
    }

    /** A community's session pool: a token is gained on a Fear roll up to the level, and cleared at a new session only. */
    @Test
    void aCommunityPoolIsGainedUpToTheLevelAndClearedAtANewSessionOnly() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Sailor").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Test Tide Community");
        sheet.put("name", "Sailor");
        sheet.putObject("proficiency").put("on", 3).put("total", 3).put("slots", 6);
        rd3SetInstance(sheet, "heritage", "Test Tide", "tide");
        sheet.withObject("/resources").put(TIDE, 2);
        store.saveSheet(campaign.getId(), "reward-actor", sheet.toString());
        String cookie = cookie();
        assertNull(server.endScene());
        assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("resources").path(TIDE).asInt());
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            JsonNode roll = rd3Roll(ws, inbox, "reward-actor", "action", "fear");
            ObjectNode gain = rd3Batch("reward-actor", "trigger-gain", "tide", "heritage", "Test Tide", roll);
            rd3Pool(gain, "tide", "reward-actor", TIDE, 2, 1);
            var response = automationBatchHttp(cookie, gain);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("resources").path(TIDE).asInt());
            // The pool holds at most the level (3): a further gain is refused.
            JsonNode more = rd3Roll(ws, inbox, "reward-actor", "action", "fear");
            ObjectNode over = rd3Batch("reward-actor", "trigger-gain", "tide", "heritage", "Test Tide", more);
            rd3Pool(over, "tide", "reward-actor", TIDE, 3, 1);
            assertTrue(automationBatchHttp(cookie, over).statusCode() >= 400);
            assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("resources").path(TIDE).asInt());
        } finally { ws.abort(); }
        assertNull(server.newSession());
        assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("resources").path(TIDE).asInt());
    }

    private static final String TIDE = "test-tide";

    /**
     * A spell card and two grimoire spells with a rest use: the automatic rest-use rule's `use` of the source's counter commits with
     * its roll, is stored with its period, and cannot be spent twice (a stale or exhausted use is refused). Which rolls spend it is
     * the rule's condition, which the roll card checks (rd3-resets.test.ts).
     */
    @Test
    void spellcastRestUsesCommitThroughTheBatchAndCannotBeSpentTwice() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Caster").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet(COMMUNITY);
        sheet.putArray("loadout");
        sheet.putArray("vault");
        for (String id : List.of("test-rest-use-spell", "test-rest-use-grimoire", "test-attempt-rest-use-spell")) {
            JsonNode card = java.util.stream.StreamSupport.stream(
                    TestCatalogs.read(compendiumDir, "domain-cards").path("entries").spliterator(), false)
                    .filter(item -> id.equals(item.path("id").asText())).findFirst().orElseThrow();
            ((ObjectNode) card).put("instanceId", id);
            sheet.withArray("loadout").add(card.deepCopy());
        }
        store.saveSheet(campaign.getId(), "reward-actor", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        record Case(String key, String kind, String name, String per) { }
        try {
            inbox.next("hello");
            for (Case spend : List.of(new Case("test-rest-use-spell", "card", "Test Rest Use Spell", "longRest"),
                    new Case("test-rest-use-grimoire/spell:Test Grimoire Pass", "spell", "Test Grimoire Pass", "rest"),
                    new Case("test-rest-use-grimoire/spell:Test Grimoire Gate", "spell", "Test Grimoire Gate", "longRest"),
                    new Case("test-attempt-rest-use-spell", "card", "Test Attempt Rest Use Spell", "rest"))) {
                JsonNode roll = rd3Roll(ws, inbox, "reward-actor", "action,spellcast,card:" + spend.name(), "any");
                ObjectNode use = rd3UseBatch("reward-actor", spend.key(), spend.kind(), spend.name(), roll, spend.per());
                var response = automationBatchHttp(cookie, use);
                assertEquals(200, response.statusCode(), spend.name() + ": " + response.body());
                JsonNode record = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("automationState").path("sources").path(spend.key());
                assertEquals(1, record.path("counters").path("source").path("used").asInt(), spend.name());
                assertEquals(spend.per(), record.path("counters").path("source").path("per").asText(), spend.name());
                // The same use again (now stale, and exhausted) is refused.
                ((ObjectNode) use.path("sources").path(spend.key())).set("expected", record);
                assertEquals(409, automationBatchHttp(cookie, use).statusCode(), spend.name());
                assertNull(server.endScene());
                assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("automationState").path("sources")
                        .path(spend.key()).path("counters").path("source").path("used").asInt(), spend.name() + " survives a scene end");
            }
        } finally { ws.abort(); }
    }

    @Test
    void aLockedHpEffectBlocksHealingAndManualRemovalButReleasesOnEitherRest() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("mutant").name("Mutant").ownerId(playerId()).build());
        String cookie = cookie();
        for (boolean longRest : List.of(false, true)) {
            ObjectNode sheet = communitySheet(COMMUNITY);
            sheet.put("permanentHp", 1);
            sheet.putArray("effects").addObject().put("id", "locked").put("name", "Test Locked Toxin")
                    .put("kind", "debuff").put("until", "rest").put("lockedHp", 1);
            store.saveSheet(campaign.getId(), "mutant", sheet.toString());
            assertEquals(2, DeathMoves.recoverableHp(sheet));
            assertEquals(2, DeathMoves.clearHp(sheet, 99));
            assertEquals(2, sheet.path("hp").path("on").asInt());
            sheet.withObject("/hp").put("on", 0);
            var save = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/mutant"))
                    .header("Cookie", cookie);
            var healed = http.send(save.PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, healed.statusCode(), healed.body());
            ObjectNode saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "mutant"));
            assertEquals(2, saved.path("hp").path("on").asInt());
            saved.putArray("effects");
            var removed = http.send(save.PUT(HttpRequest.BodyPublishers.ofString(saved.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(400, removed.statusCode(), removed.body());
            assertEquals(TextCatalog.sharedText("sheet.blocked.lockedHp", java.util.Map.of("effect", "Test Locked Toxin")),
                    MAPPER.readTree(removed.body()).path("error").asText());
            if (longRest) saved.put("longRestRevision", 1);
            else saved.put("shortRestsInRow", 1);
            saved.withObject("/hp").put("on", 1);
            var rested = http.send(save.PUT(HttpRequest.BodyPublishers.ofString(saved.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, rested.statusCode(), rested.body());
            JsonNode afterRest = MAPPER.readTree(store.loadSheet(campaign.getId(), "mutant"));
            assertEquals(1, afterRest.path("hp").path("on").asInt());
            assertEquals(1, afterRest.path("permanentHp").asInt());
            assertEquals(0, afterRest.path("effects").size());
        }
    }

    /**
     * The effects of a brew (a downtime action of the rest dialog) hold the same lock: the instance the browser's rest
     * stores carries {@code lockedHp}, so healing and manual removal are refused and either rest
     * releases it, with the trait effect's saved params validated for the host's folds. The effects are Test Brew's, stored as
     * the rest stores them after a brew of +2 Agility, -2 Strength and two benefits (which add the lock).
     */
    @Test
    void aBrewedEffectKeepsItsLockedHpUntilEitherRest() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("mutant").name("Mutant").ownerId(playerId()).build());
        String cookie = cookie();
        JsonNode brewed = brewedSheet();
        for (boolean longRest : List.of(false, true)) {
            ObjectNode sheet = communitySheet(COMMUNITY);
            sheet.put("permanentHp", 1);
            sheet.set("effects", brewed.path("effects").deepCopy());
            assertEquals(1, sheet.path("effects").findValues("lockedHp").size());
            store.saveSheet(campaign.getId(), "mutant", sheet.toString());
            assertEquals(2, DeathMoves.hpHealingFloor(sheet));
            sheet.withObject("/hp").put("on", 0);
            var save = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/mutant"))
                    .header("Cookie", cookie);
            var healed = http.send(save.PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, healed.statusCode(), healed.body());
            ObjectNode saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "mutant"));
            assertEquals(2, saved.path("hp").path("on").asInt());
            ObjectNode withoutLock = saved.deepCopy();
            withoutLock.set("effects", MAPPER.createArrayNode());
            var removed = http.send(save.PUT(HttpRequest.BodyPublishers.ofString(withoutLock.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(400, removed.statusCode(), removed.body());
            String locked = null;
            for (JsonNode effect : brewed.path("effects")) if (effect.has("lockedHp")) locked = effect.path("name").asText();
            assertEquals(TextCatalog.sharedText("sheet.blocked.lockedHp", java.util.Map.of("effect", locked)),
                    MAPPER.readTree(removed.body()).path("error").asText());
            if (longRest) saved.put("longRestRevision", 1);
            else saved.put("shortRestsInRow", 1);
            saved.withObject("/hp").put("on", 1);
            saved.set("effects", MAPPER.createArrayNode());
            var rested = http.send(save.PUT(HttpRequest.BodyPublishers.ofString(saved.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, rested.statusCode(), rested.body());
            JsonNode afterRest = MAPPER.readTree(store.loadSheet(campaign.getId(), "mutant"));
            assertEquals(1, afterRest.path("hp").path("on").asInt());
            assertEquals(0, afterRest.path("effects").size());
        }
    }

    /** The effects a brew of Test Brew stores: the trait effect with its saved params, two benefits and the HP lock. */
    private static JsonNode brewedSheet() {
        JsonNode feature = TestCatalogs.entry("classes", "test-brew-class-brew-path-foundation").path("features").path(0);
        List<JsonNode> effects = new java.util.ArrayList<>();
        for (JsonNode step : feature.path("automation").path("rules").path(0).path("steps")) {
            if ("applyEffect".equals(step.path("type").asText())) effects.add(step.path("effect"));
            for (JsonNode nested : step.path("then")) if ("applyEffect".equals(nested.path("type").asText())) effects.add(nested.path("effect"));
        }
        ObjectNode sheet = MAPPER.createObjectNode();
        ArrayNode stored = sheet.putArray("effects");
        for (JsonNode effect : effects) {
            String key = effect.path("key").asText();
            boolean trait = effect.has("bindings");
            if (!trait && !key.endsWith("Severe Brew") && !key.endsWith("Major Brew") && !effect.has("lockedHp")) continue;
            ObjectNode instance = ((ObjectNode) effect.deepCopy()).put("id", "effect-" + stored.size()).put("until", effect.path("duration").asText())
                    .put("source", feature.path("name").asText()).put("sourceKey", "feat-3");
            instance.remove(List.of("duration", "bindings"));
            ObjectNode params = instance.putObject("params");
            if (trait) params.put("increase", "Agility").put("decrease", "Strength").put("bonus", 2);
            stored.add(instance);
        }
        assertEquals(4, stored.size());
        return sheet;
    }

    private ObjectNode benefitRequest(String actorId, JsonNode message, String benefit) {
        ObjectNode request = MAPPER.createObjectNode().put("actorId", actorId).put("benefitId", benefit);
        request.putObject("roll").put("id", message.path("id").asLong()).put("ts", message.path("ts").asLong());
        return request;
    }

    /**
     * A shelter card's cast (the action its rest choice's restConfig cast names, which the rest dialog runs before the rest)
     * commits through the batch: 2 Hope and the shelter effect, whose automation declares the extra move, with the invitation to
     * enter it on the report; the rest then commits as any rest.
     */
    @Test
    void aShelterCastCommitsThroughTheBatchAndItsEffectGivesTheRestAnExtraMove() throws Exception {
        ObjectNode caster = communitySheet(COMMUNITY);
        JsonNode card = TestCatalogs.entry("domain-cards", "test-invited-shelter-card");
        String name = card.path("name").asText();
        caster.withArray("loadout").add(((ObjectNode) card.deepCopy()).put("instanceId", "haven"));
        campaign.getActors().add(Campaign.Actor.builder().id("haven-caster").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("haven-target").name("Ally").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "haven-caster", caster.toString());
        store.saveSheet(campaign.getId(), "haven-target", communitySheet(COMMUNITY).toString());
        JsonNode effect = null;
        for (JsonNode rule : card.path("automation").path("rules"))
            if ("action-use".equals(rule.path("id").asText()))
                for (JsonNode step : rule.path("steps")) if ("applyEffect".equals(step.path("type").asText())) effect = step.path("effect");
        assertNotNull(effect);
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "haven-caster").put("rule", "action-use").put("label", name);
        request.putObject("source").put("key", "haven").put("name", name);
        request.putObject("sources").putObject("haven").putNull("expected").put("kind", "card").put("name", name);
        var operations = request.putArray("operations");
        ObjectNode spend = operations.addObject().put("type", "spend");
        spend.putObject("resource").putObject("resource").put("actor", "haven-caster").put("track", "hope");
        spend.put("amount", 2).put("before", 5).put("after", 3);
        ObjectNode apply = operations.addObject().put("type", "applyEffect").put("holder", "haven-caster").put("id", "haven-effect").put("source", "haven");
        apply.set("effect", effect.deepCopy());
        apply.putObject("params");
        operations.addObject().put("type", "report").put("source", "haven").put("text", "Test shelter raised.");
        ObjectNode report = request.putArray("reports").addObject().put("title", name);
        report.putArray("lines").add("spent 2 Hope").add("Test shelter raised.");
        report.putObject("invite").put("rule", "action-use").put("source", "haven");
        String cookie = cookie();
        var result = automationBatchHttp(cookie, request);
        assertEquals(200, result.statusCode(), result.body());
        JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "haven-caster"));
        assertEquals(3, saved.path("hope").path("on").asInt());
        JsonNode held = saved.path("effects").path(0);
        assertEquals(name, held.path("name").asText());
        assertEquals("rest", held.path("until").asText());
        assertEquals(1, held.path("automation").path("rules").path(0).path("steps").path(0).path("extraMoves").asInt());
        ObjectNode invitation = (ObjectNode) dmMessages.stream().filter(m -> m.has("actionBenefits")).reduce((a, b) -> b).orElseThrow();
        String enter = null;
        for (JsonNode rule : card.path("automation").path("rules"))
            if ("action-use-claim-enter".equals(rule.path("id").asText())) enter = rule.path("label").asText();
        assertEquals("action-use-claim-enter", invitation.path("actionBenefits").path("options").path(0).path("rule").asText(), invitation.toString());
        assertEquals(enter, invitation.path("actionBenefits").path("options").path(0).path("label").asText(), invitation.toString());
        // The rest with the effect's extra move (three picks) commits; it is the rest that ends the effect.
        ObjectNode body = MAPPER.createObjectNode().put("actorId", "haven-caster");
        ObjectNode rest = body.putObject("rest").put("kind", "long").put("report", "Rested in the shelter.");
        ObjectNode next = ((ObjectNode) saved.deepCopy()).put("shortRestsInRow", 0);
        next.putArray("effects");
        next.withObject("/hp").put("on", 0);
        next.withObject("/stress").put("on", 0);
        next.withObject("/armorTrack").put("on", 0);
        rest.set("sheet", next);
        var picks = rest.putArray("picks");
        for (String move : List.of("tend-all", "stress-all", "repair-all")) picks.addObject().put("move", move);
        var rested = featureHttp(cookie, body);
        assertEquals(200, rested.statusCode(), rested.body());
        assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "haven-caster")).path("effects").size());
    }

    /**
     * A refreshing tea's refreshUses through the batch: the usage map's entries and the saved counters (legacy mirrors included) of
     * a short, any or long rest are cleared on every other source, other periods and the tea's own counters are kept; a rule
     * without the step, or that declares another period, is refused (403).
     */
    @Test
    void aRefreshingTeaRefreshesTheOtherSourcesRestUsesThroughTheBatch() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("tea-drinker").name("Drinker").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet(COMMUNITY);
        JsonNode tea = TestCatalogs.entry("consumables", "test-refresh-tea");
        String teaName = tea.path("name").asText();
        sheet.putArray("inventory").addObject().put("name", tea.path("name").asText()).put("type", "consumable").put("qty", 2)
                .put("instanceId", "tea").set("automation", tea.path("automation").deepCopy());
        ObjectNode usage = sheet.putObject("usage");
        usage.putObject("feat:A").put("used", 1).put("per", "shortRest");
        usage.putObject("feat:B").put("used", 1).put("per", "longRest");
        usage.putObject("feat:C").put("used", 1).put("per", "session");
        // The tea's own spent use (its legacy usage key) is not refreshed by its own action: the acting key is skipped.
        usage.putObject("item:" + teaName).put("used", 1).put("per", "shortRest");
        ObjectNode sources = sheet.putObject("automationState").put("version", 1).putObject("sources");
        ObjectNode own = sources.putObject("tea");
        own.putObject("source").put("kind", "item").put("name", tea.path("name").asText());
        own.putObject("counters").putObject("own").put("used", 1).put("per", "rest");
        store.saveSheet(campaign.getId(), "tea-drinker", sheet.toString());
        JsonNode stored = MAPPER.readTree(store.loadSheet(campaign.getId(), "tea-drinker"));
        java.util.function.Function<String, ObjectNode> batch = through -> {
            ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "tea-drinker").put("rule", "action-drink")
                    .put("label", "Drink: refresh features");
            request.putObject("source").put("key", "tea").put("name", teaName);
            ObjectNode declaration = request.putObject("sources").putObject("tea");
            declaration.set("expected", stored.path("automationState").path("sources").path("tea").deepCopy());
            declaration.put("kind", "item").put("name", teaName);
            var operations = request.putArray("operations");
            operations.addObject().put("type", "refreshUses").put("source", "tea").put("through", through).put("refreshed", 2);
            operations.addObject().put("type", "consumeItem").put("source", "tea").put("amount", 1).put("before", 2).put("after", 1);
            request.putArray("reports").addObject().put("title", teaName).putArray("lines")
                    .add("refreshed 2 limited feature uses as if after a " + through + " rest");
            return request;
        };
        String cookie = cookie();
        assertEquals(403, automationBatchHttp(cookie, batch.apply("short")).statusCode());
        var result = automationBatchHttp(cookie, batch.apply("long"));
        assertEquals(200, result.statusCode(), result.body());
        JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "tea-drinker"));
        assertEquals(List.of("feat:C", "item:" + teaName), dmmt.online.automation.Js.keys(saved.path("usage")));
        assertEquals(1, saved.path("automationState").path("sources").path("tea").path("counters").path("own").path("used").asInt());
        assertEquals(1, saved.path("inventory").path(0).path("qty").asInt());
    }

    /** The batch of the reroll community's rest.reported rule for die 0 of a rest report, rolled by the sheet to {@code rolled}. */
    private ObjectNode oasisRerollBatch(String actorId, JsonNode report, JsonNode expected, int previous, int rolled) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", actorId).put("rule", "rest-reroll")
                .put("label", "Reroll downtime die");
        request.putObject("source").put("key", "oasis").put("name", "Test Reroll");
        ObjectNode declaration = request.putObject("sources").putObject("oasis");
        declaration.set("expected", expected == null ? MAPPER.nullNode() : expected);
        declaration.put("kind", "heritage").put("name", "Test Reroll");
        var operations = request.putArray("operations");
        operations.addObject().put("type", "use").put("source", "oasis").put("counter", "source").put("used", 1).put("max", 1).put("per", "rest");
        ObjectNode reroll = operations.addObject().put("type", "rerollRestDie").put("source", "oasis");
        reroll.putObject("message").put("id", report.path("id").asLong()).put("ts", report.path("ts").asLong());
        reroll.put("die", 0).put("expression", "1d4+1").put("previous", previous).put("rolled", rolled).put("kept", Math.max(previous, rolled));
        request.putArray("reports").addObject().put("title", "Test Reroll Community - Test Reroll Die").putArray("lines");
        return request;
    }

    /**
     * A community's rest.reported rule rerolls a die of an ally's posted short-rest report through the batch. The sheet rolls
     * the die; the host keeps the higher value on the stored report and clears the ally's track by the improvement within the die's
     * recovery, spends the use, and refuses a die already rerolled (409), a stale value (409) and a rule without the step (403).
     */
    @Test
    void aRestDieRerollChangesAnAlliesRestDieThroughTheBatchAndRefusesARerolledOrStaleDie() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("source").name("Dune").ownerId(playerId()).build());
        Campaign.Player bob = Campaign.Player.builder().name("Bob").passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build();
        campaign.getPlayers().add(bob);
        campaign.getActors().add(Campaign.Actor.builder().id("target").name("Ally").ownerId(bob.getId()).build());
        ObjectNode dune = communitySheet("Test Reroll Community");
        ((ObjectNode) dune.path("heritage").get(0)).put("instanceId", "oasis");
        store.saveSheet(campaign.getId(), "source", dune.toString());
        store.saveSheet(campaign.getId(), "target", communitySheet(COMMUNITY).toString());
        String cookie = cookie();
        Inbox sourceInbox = new Inbox();
        Inbox targetInbox = new Inbox();
        WebSocket ws = connect(cookie, sourceInbox);
        WebSocket targetWs = connect(playerCookie(bob), targetInbox);
        try {
            ObjectNode chat = MAPPER.createObjectNode().put("type", "chat").put("actorId", "target")
                    .put("text", "SHORT REST\nAlly\n• Tend to Wounds on self: clears 2 HP (1d4+1 = 2)");
            ArrayNode restDice = chat.putArray("restDice");
            ObjectNode restDie = restDice.addObject().put("line", 0).put("expression", "1d4+1").put("value", 2)
                    .put("resource", "hp").put("recovery", 4).put("cleared", 2);
            // The die's line as data; a die without it (or whose line it does not fill to) is not kept.
            restDie.putObject("text").put("template", "Tend to Wounds on self: clears {cleared} HP (1d4+1 = {roll})")
                    .putObject("values").put("roll", "2").put("cleared", "2");
            restDice.addObject().put("line", 0).put("expression", "1d4+1").put("value", 2);
            restDice.addObject().put("line", 0).put("expression", "1d4+1").put("value", 2).putObject("text")
                    .put("template", "Clear Stress: {roll}").putObject("values").put("roll", "2");
            targetWs.sendText(chat.toString(), true).join();
            JsonNode report = sourceInbox.next("chat");
            assertEquals(1, report.path("restDice").size(), report.toString());
            // A stale value (the report shows 2) and a rule without the step are refused, changing nothing.
            assertEquals(409, automationBatchHttp(cookie, oasisRerollBatch("source", report, null, 3, 4)).statusCode());
            ObjectNode foreign = oasisRerollBatch("source", report, null, 2, 4).put("rule", "limits");
            assertEquals(403, automationBatchHttp(cookie, foreign).statusCode());
            assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), "target")).path("hp").path("on").asInt());
            var result = automationBatchHttp(cookie, oasisRerollBatch("source", report, null, 2, 4));
            assertEquals(200, result.statusCode(), result.body());
            JsonNode updated = sourceInbox.next("chatUpdate").path("message");
            // The edit of the report line, the ally's HP and the action report lines.
            assertTrue(updated.path("text").asText().contains("2/4, kept 4"), updated.path("text").asText());
            assertTrue(updated.path("text").asText().contains("clears 4 HP"));
            assertTrue(updated.path("restDice").get(0).path("used").asBoolean());
            assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "target")).path("hp").path("on").asInt());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "source")).path("automationState").path("sources")
                    .path("oasis").path("counters").path("source").path("used").asInt());
            JsonNode action = sourceInbox.next("chat");
            assertTrue(action.path("text").asText().contains(TextCatalog.sharedText("rest.reroll.report", java.util.Map.of("actor", "Ally",
                    "dice", "1d4+1", "before", 2, "rolled", 4, "kept", 4))), action.path("text").asText());
            assertTrue(action.path("text").asText().contains(TextCatalog.sharedText("rest.reroll.cleared", java.util.Map.of("actor", "Ally",
                    "amount", 2, "resource", TextCatalog.sharedText("rest.reroll.resource.hp")))), action.path("text").asText());
            assertTrue(new CampaignStore(store.root()).historyTail(campaign.getId(), 3).contains(updated));
            // The rerolled die again (with the use refreshed) is refused.
            JsonNode record = MAPPER.readTree(store.loadSheet(campaign.getId(), "source")).path("automationState").path("sources").path("oasis");
            ObjectNode again = oasisRerollBatch("source", report, record, 4, 4);
            ((ObjectNode) again.path("operations").get(0)).put("used", 2).put("max", 2);
            assertEquals(409, automationBatchHttp(cookie, again).statusCode());
        } finally { ws.abort(); targetWs.abort(); }
    }

    @Test
    void restartingHostingKeepsUsesUntilTheDmEndsTheSceneOrStartsANewSession() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("actor").name("Alice").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "actor", """
                {"featureRevision":0,"usage":{"session":{"used":1,"per":"session"},
                "scene":{"used":1,"per":"scene"},"rest":{"used":1,"per":"longRest"}},
                "effects":[{"id":"e1","name":"Fury","until":"scene"},{"id":"e2","name":"Rally","until":"session"},
                {"id":"e3","name":"Ward","until":"manual"}]}
                """);
        Inbox initialInbox = new Inbox();
        WebSocket initial = connect(cookie(), initialInbox);
        String oldSession = initialInbox.next("hello").path("sessionId").asText();
        initial.abort();
        server.stop();
        server.start();

        Inbox nextInbox = new Inbox();
        WebSocket next = connect(cookie(), nextInbox);
        try {
            String nextSession = nextInbox.next("hello").path("sessionId").asText();
            assertFalse(oldSession.equals(nextSession));
            JsonNode afterRestart = MAPPER.readTree(store.loadSheet(campaign.getId(), "actor"));
            assertTrue(afterRestart.path("usage").has("session"));
            assertTrue(afterRestart.path("usage").has("scene"));
            assertEquals(3, afterRestart.path("effects").size());

            assertNull(server.endScene());
            JsonNode state = MAPPER.readTree(store.loadSheet(campaign.getId(), "actor"));
            assertFalse(state.path("usage").has("scene"));
            assertTrue(state.path("usage").has("session"));
            assertEquals(1, state.path("featureRevision").asInt());
            JsonNode sceneMessage = nextInbox.next("chat");
            assertEquals("sceneEnd", sceneMessage.path("system").asText());
            assertTrue(sceneMessage.path("text").asText().startsWith("SCENE ENDED\n"));
            assertTrue(sceneMessage.path("text").asText().contains("Alice"));
            JsonNode afterScene = MAPPER.readTree(store.loadSheet(campaign.getId(), "actor"));
            assertFalse(afterScene.path("usage").has("scene"));
            assertTrue(afterScene.path("usage").has("session"));
            assertEquals(List.of("Rally", "Ward"), java.util.stream.StreamSupport.stream(afterScene.path("effects").spliterator(), false)
                    .map(e -> e.path("name").asText()).toList());

            assertNull(server.newSession());
            assertEquals("newSession", nextInbox.next("chat").path("system").asText());
            JsonNode afterSession = MAPPER.readTree(store.loadSheet(campaign.getId(), "actor"));
            assertFalse(afterSession.path("usage").has("session"));
            assertEquals(1, afterSession.path("usage").path("rest").path("used").asInt());
            assertEquals(List.of("Ward"), java.util.stream.StreamSupport.stream(afterSession.path("effects").spliterator(), false)
                    .map(e -> e.path("name").asText()).toList());
            assertTrue(store.historyTail(campaign.getId(), 20).stream().anyMatch(m -> "newSession".equals(m.path("system").asText())));
        } finally {
            next.abort();
        }
    }

    @Test
    void sceneEndAndNewSessionRefreshUseCountersByTheirRecordedPeriodLikeUsage() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("actor").name("Alice").ownerId(playerId()).build());
        // A source's counters of every period, beside usage map entries of the same periods; both must refresh alike.
        store.saveSheet(campaign.getId(), "actor", """
                {"featureRevision":0,"usage":{"feat:A":{"used":1,"per":"scene"},"feat:B":{"used":1,"per":"session"},
                "feat:C":{"used":1,"per":"rest"}},
                "automationState":{"version":1,"sources":{
                "feat-1":{"source":{"kind":"feature","name":"Test Luck Feature"},"counters":{
                  "source":{"used":1,"per":"session"},"action-a":{"used":1,"per":"scene"},"action-b":{"used":2,"per":"rest"},
                  "action-c":{"used":1,"per":"shortRest"},"action-d":{"used":1,"per":"longRest"}}},
                "feat-2":{"source":{"kind":"feature","name":"Test Scene Feature"},"counters":{"source":{"used":1,"per":"scene"}}}}}}
                """);
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            inbox.next("hello");
            assertNull(server.endScene());
            JsonNode state = MAPPER.readTree(store.loadSheet(campaign.getId(), "actor"));
            JsonNode counters = state.path("automationState").path("sources").path("feat-1").path("counters");
            assertFalse(counters.has("action-a"));
            assertTrue(counters.has("source"));
            assertFalse(state.path("automationState").path("sources").path("feat-2").has("counters"));
            assertTrue(inbox.next("chat").path("text").asText().contains(TextCatalog.sharedPlural("period.usesRefreshed", 3, java.util.Map.of("count", 3))));
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "actor"));
            counters = saved.path("automationState").path("sources").path("feat-1").path("counters");
            assertEquals(List.of("action-b", "action-c", "action-d", "source"), dmmt.online.automation.Js.keys(counters).stream().sorted().toList());
            assertFalse(saved.path("usage").has("feat:A"));
            assertTrue(saved.path("usage").has("feat:B"));

            assertNull(server.newSession());
            saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "actor"));
            counters = saved.path("automationState").path("sources").path("feat-1").path("counters");
            assertEquals(List.of("action-b", "action-c", "action-d"), dmmt.online.automation.Js.keys(counters).stream().sorted().toList());
            assertEquals(2, counters.path("action-b").path("used").asInt());
            assertFalse(saved.path("usage").has("feat:B"));
            assertTrue(saved.path("usage").has("feat:C"));
            assertTrue(dmmt.online.automation.SavedAutomationState.valid(saved.path("automationState")));
        } finally {
            ws.abort();
        }
    }

    /**
     * A sheet of v2 test catalog sources with every limit spent ({@link PeriodResetSheets}), and what a scene end and a new session
     * must leave on it: the counters and legacy uses of the reset periods cleared, the session pools emptied after the session.started
     * rule turned the reward dice into Hope, and the rest kept.
     */
    @Test
    void sceneEndAndNewSessionResetTheLimitsAndPoolsOfTheirPeriods() throws Exception {
        ObjectNode start = PeriodResetSheets.sheet();
        campaign.getActors().add(Campaign.Actor.builder().id("v2").name("New").ownerId(playerId()).build());
        for (String event : List.of("scene", "session")) {
            store.saveSheet(campaign.getId(), "v2", start.toString());
            assertNull("scene".equals(event) ? server.endScene() : server.newSession());
            java.util.Set<String> reset = "scene".equals(event) ? java.util.Set.of("scene") : java.util.Set.of("scene", "session");
            ObjectNode usage = PeriodResetSheets.usage(java.util.Set.of("longRest", "rest", "shortRest", "scene", "session").stream()
                    .filter(per -> !reset.contains(per)).collect(java.util.stream.Collectors.toSet()));
            boolean session = "session".equals(event);
            ObjectNode pools = MAPPER.createObjectNode().put(PeriodResetSheets.REWARD_DICE, session ? 0 : 4).put(PeriodResetSheets.TIDE_TOKENS, session ? 0 : 3)
                    .put(PeriodResetSheets.FLOOR, 0).put(PeriodResetSheets.PRESENCE, 0).put(PeriodResetSheets.KEPT, 2);
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "v2"));
            assertEquals(usage, saved.path("usage"), event + " usage");
            assertTrue(dmmt.online.automation.SavedAutomationState.valid(saved.path("automationState")), event);
            // Session resources (`reset {per: "session"}`) are cleared at a new session, and the reward dice first become Hope (a
            // `session.started` rule), capped by the Hope slots.
            pools.properties().forEach(pool ->
                    assertEquals(pool.getValue().asInt(), saved.path("resources").path(pool.getKey()).asInt(), event + " pool " + pool.getKey()));
            assertEquals(session ? 6 : 3, saved.path("hope").path("on").asInt(), event + " Hope");
            ObjectNode counters = MAPPER.createObjectNode();
            saved.path("automationState").path("sources").properties().forEach(entry -> {
                if (!entry.getValue().path("legacy").asBoolean() && entry.getValue().has("counters"))
                    counters.set(entry.getKey(), entry.getValue().get("counters"));
            });
            assertEquals(PeriodResetSheets.counters(reset), counters, event + " v2 counters");
            // Something was refreshed and something kept.
            assertTrue(start.path("usage").size() > usage.size(), event);
            assertTrue(counters.size() > 0, event);
        }
    }

    @Test
    void sceneEndLeavesInvalidSavedAutomationStateUnchanged() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("actor").name("Alice").ownerId(playerId()).build());
        String invalid = "{\"version\":2,\"sources\":{\"feat-1\":{\"source\":{\"kind\":\"feature\",\"name\":\"X\"},"
                + "\"counters\":{\"source\":{\"used\":1,\"per\":\"scene\"}}}}}";
        store.saveSheet(campaign.getId(), "actor", "{\"featureRevision\":0,\"usage\":{\"feat:A\":{\"used\":1,\"per\":\"scene\"}},"
                + "\"automationState\":" + invalid + "}");
        assertNull(server.endScene());
        JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "actor"));
        assertEquals(MAPPER.readTree(invalid), saved.path("automationState"));
        assertFalse(saved.path("usage").has("feat:A"));
    }
}
