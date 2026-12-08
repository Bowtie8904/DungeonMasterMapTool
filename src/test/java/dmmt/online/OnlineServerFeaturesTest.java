package dmmt.online;

import dmmt.online.text.TextCatalog;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Feature, card and item automation that the host commits for the sheet. */
class OnlineServerFeaturesTest extends OnlineServerTestBase {
    /**
     * A draught's effect ("hidden until you deal damage", ends on damage.dealt) ends when
     * its holder posts an ordinary weapon damage roll, once the roll is sent; its
     * own preserving option keeps one, an attack ends another on attack.made, and an action roll keeps the dealt one.
     */
    @Test
    void effectEndConditionsRunWhenTheHolderPostsARoll() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("lurker").name("lurker").ownerId(playerId()).build());
        ObjectNode sheet = sageArcanaSheet();
        ArrayNode effects = sheet.putArray("effects");
        effects.add(MAPPER.readTree("{\"id\":\"inv\",\"key\":\"Invisible\",\"name\":\"Invisible\",\"kind\":\"buff\",\"until\":\"rest\","
                + "\"stacking\":\"replaceKey\",\"ends\":[{\"event\":\"damage.dealt\"}],\"source\":\"Test Hidden Draught\",\"params\":{}}"));
        effects.add(MAPPER.readTree("{\"id\":\"glam\",\"key\":\"Glamour\",\"name\":\"Glamour\",\"kind\":\"buff\",\"until\":\"manual\","
                + "\"stacking\":\"replaceKey\",\"ends\":[{\"event\":\"damage.dealt\",\"unlessOption\":\"maintain\"}],\"params\":{}}"));
        effects.add(MAPPER.readTree("{\"id\":\"cloak\",\"key\":\"Cloaked\",\"name\":\"Cloaked\",\"kind\":\"buff\",\"until\":\"manual\","
                + "\"stacking\":\"replaceKey\",\"ends\":[{\"event\":\"attack.made\"}],\"params\":{}}"));
        store.saveSheet(campaign.getId(), "lurker", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        java.util.function.Supplier<List<String>> names = () -> {
            try {
                List<String> out = new ArrayList<>();
                for (JsonNode effect : MAPPER.readTree(store.loadSheet(campaign.getId(), "lurker")).path("effects")) out.add(effect.path("name").asText());
                return out;
            } catch (java.io.IOException e) { throw new IllegalStateException(e); }
        };
        try {
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12\",\"source\":\"action,trait:Presence\",\"actorId\":\"lurker\"}", true).join();
            inbox.next("roll");
            assertEquals(List.of("Invisible", "Glamour", "Cloaked"), names.get());
            ws.sendText("{\"type\":\"roll\",\"actorId\":\"lurker\",\"source\":\"damage,option:effect:glam:maintain\",\"expression\":\"1d8+2\",\"weapon\":\"Sword\"}", true).join();
            JsonNode damage = inbox.next("roll");
            assertEquals(List.of("Glamour", "Cloaked"), names.get());
            assertTrue(damage.path("featureRoll").path("consequence").asText().contains(TextCatalog.sharedText("effect.ended", java.util.Map.of("effect", "Invisible"))),
                    damage.toString());
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12\",\"source\":\"action,attack\",\"actorId\":\"lurker\"}", true).join();
            inbox.next("roll");
            assertEquals(List.of("Glamour"), names.get());
            ws.sendText("{\"type\":\"roll\",\"actorId\":\"lurker\",\"source\":\"damage,magicdamage\",\"expression\":\"1d8\"}", true).join();
            inbox.next("roll");
            assertEquals(List.of(), names.get());
        } finally { ws.abort(); }
    }

    /** The feature {@code name} of the test ancestry {@code id}. */
    private static JsonNode ancestryFeature(String id, String name) {
        for (JsonNode feature : TestCatalogs.entry("ancestries", id).path("features")) if (name.equals(feature.path("name").asText())) return feature;
        throw new AssertionError(name);
    }

    /**
     * An ancestry's reroll after an Experience roll on a real posted roll: its batch is accepted only for a roll tagged as using an
     * Experience, and the repeat its roller posts, rebuilt from the posted breakdown (whose absent part sources the host writes as
     * null), is rolled.
     */
    @Test
    void anExperienceRerollRepeatsARealPostedRollThatUsedAnExperience() throws Exception {
        ObjectNode sheet = splendorActor("human");
        JsonNode adaptability = ancestryFeature("test-party-ancestry", "Test Adapt");
        assertEquals("source:experience", adaptability.path("automation").path("rules").path(0).path("trigger").path("on").asText());
        sheet.withArray("heritage").add(((ObjectNode) adaptability.deepCopy()).put("instanceId", "adapt"));
        store.saveSheet(campaign.getId(), "human", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            java.util.function.Function<String, JsonNode> post = source -> {
                ObjectNode input = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality").put("actorId", "human")
                        .put("label", "Instinct").put("expression", "2d12+3+2").put("source", source);
                ArrayNode parts = input.putArray("contributions");
                parts.addObject().put("label", "Hope die").put("expression", "1d12");
                parts.addObject().put("label", "Fear die").put("expression", "1d12");
                parts.addObject().put("label", "Instinct trait").put("expression", "3");
                parts.addObject().put("label", "Experience - Trail").put("expression", "2");
                try {
                    ws.sendText(input.toString(), true).join();
                    return inbox.next("roll");
                } catch (Exception e) { throw new IllegalStateException(e); }
            };
            java.util.function.Function<JsonNode, ObjectNode> adapt = roll -> {
                ObjectNode request = k8Batch("human", "adapt", "Test Adapt", "heritage", "trigger-reroll", roll);
                ObjectNode spend = request.withArray("operations").addObject().put("type", "spend").put("amount", 1).put("before", 0).put("after", 1);
                spend.putObject("resource").putObject("resource").put("actor", "human").put("track", "stress");
                request.putArray("reports");
                return request;
            };
            // A roll without an Experience is not one the reroll reacts to; refusing it spends nothing.
            var refused = automationBatchHttp(cookie, adapt.apply(post.apply("action,trait:Instinct")));
            assertEquals(403, refused.statusCode(), refused.body());
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "human")).path("stress").path("on").asInt());
            JsonNode roll = post.apply("action,trait:Instinct,experience");
            assertTrue(roll.path("breakdown").path(0).path("rollSource").isNull(), roll.toString());
            var response = automationBatchHttp(cookie, adapt.apply(roll));
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "human")).path("stress").path("on").asInt());
            // The repeat as the roller's client posts it: the posted roll's parts, null sources included.
            ObjectNode repeat = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality").put("actorId", "human")
                    .put("ref", "adapt-repeat").put("label", "Instinct - Test Adapt").put("expression", roll.path("expression").asText())
                    .put("source", "action,trait:Instinct,experience,reroll");
            ArrayNode parts = repeat.putArray("contributions");
            for (JsonNode part : roll.path("breakdown"))
                parts.addObject().put("label", part.path("label").asText()).put("expression", part.path("expression").asText())
                        .set("rollSource", part.path("rollSource"));
            inbox.messages.clear();
            ws.sendText(repeat.toString(), true).join();
            JsonNode reply = null;
            long end = System.currentTimeMillis() + 5000;
            while (reply == null && System.currentTimeMillis() < end) {
                JsonNode next = inbox.messages.poll(200, TimeUnit.MILLISECONDS);
                if (next != null && List.of("roll", "error").contains(next.path("type").asText())) reply = next;
            }
            assertNotNull(reply);
            assertEquals("roll", reply.path("type").asText(), reply.toString());
            assertEquals("adapt-repeat", reply.path("ref").asText());
            assertEquals(4, reply.path("breakdown").size());
        } finally { ws.abort(); }
    }

    @Test
    void chatRollConsequenceIsShownWithTheHostTotal() throws Exception {
        // A chat roll's consequence is shown with the host's total under the source's name.
        store.saveSheet(campaign.getId(), "siphon", splendorActor("siphon", "Test Stress Roll Card").toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            ObjectNode input = MAPPER.createObjectNode().put("type", "roll").put("actorId", "siphon").put("label", "Test Stress Roll Card")
                    .put("expression", "0+2d4kh1").put("source", "featureAction:card:Test Stress Roll Card:stress")
                    .put("consequence", "Test: the target marks {result} Stress.");
            input.putObject("rollSource").put("name", "Test Stress Roll Card").put("text", "").put("source", "Grace");
            ws.sendText(input.toString(), true).join();
            JsonNode roll = inbox.next("roll");
            assertEquals("Test Stress Roll Card", roll.path("featureRoll").path("name").asText());
            assertEquals(roll.path("total").asInt(), roll.path("featureRoll").path("result").asInt());
            assertEquals("Test: the target marks " + roll.path("total").asInt() + " Stress.",
                    roll.path("featureRoll").path("consequence").asText());
            input.put("consequence", "x".repeat(1001));
            ws.sendText(input.toString(), true).join();
            assertEquals("Invalid roll consequence.", inbox.next("error").path("message").asText());
        } finally { ws.abort(); }
    }

    /**
     * A card that vaults itself for good: after its successful Spellcast roll the sheet rolls the d6 and, on 5 or lower, its batch
     * moves the card to the vault for good. The card's mark keeps it vaulted against a stale save.
     */
    @Test
    void aSelfVaultingCardVaultsForGoodThroughTheBatch() throws Exception {
        splendorActor("sun", "Test Vaulting Card");
        k8Card("sun", "res-card");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            JsonNode roll = splendorRoll(ws, inbox, "sun", "Test Vaulting Card", "2d12+30");
            ObjectNode request = k8Batch("sun", "res-card", "Test Vaulting Card", "card", "trigger-resurrect", roll);
            request.withArray("operations").addObject().put("type", "report").put("source", "res-card").put("text", "Test text 3");
            request.withArray("operations").addObject().put("type", "moveCard").put("source", "res-card").put("operation", "vault")
                    .put("card", "Test Vaulting Card").put("at", 0).put("own", true).put("permanent", true).put("locked", true);
            var response = automationBatchHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            ObjectNode saved = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "sun"));
            assertEquals(0, saved.path("loadout").size());
            assertTrue(saved.path("vault").path(0).path("permanentlyVaulted").asBoolean());
            ObjectNode attempted = saved.deepCopy();
            attempted.withArray("loadout").add(attempted.withArray("vault").remove(0));
            SplendorActions.preserveSave(attempted, saved);
            assertEquals(0, attempted.path("loadout").size());
            assertTrue(attempted.path("vault").path(0).path("permanentlyVaulted").asBoolean());
            // The rule reacts to the roll once (the card is vaulted, its action unavailable).
            assertEquals(409, automationBatchHttp(cookie, request).statusCode());
        } finally { ws.abort(); }
    }

    /**
     * An after-roll reroll with audience otherPlayer: the host refuses a roll another character of the
     * same player posted, rerolls both Duality dice of another player's roll keeping its modifier and difficulty, and spends the use.
     */
    @Test
    void anOtherPlayerRerollChangesAnotherPlayersRollAndRefusesItsOwnPlayers() throws Exception {
        splendorActor("support", "Test Other Player Reroll");
        k8Card("support", "reassure");
        splendorActor("support-twin");
        splendorActor("support-ally");
        String ally = allyCookie("reassured-player");
        campaign.actor("support-ally").setOwnerId("reassured-player");
        String cookie = cookie();
        Inbox own = new Inbox();
        WebSocket ownWs = connect(cookie, own);
        Inbox inbox = new Inbox();
        WebSocket ws = connect(ally, inbox);
        try {
            ownWs.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12+7\",\"difficulty\":16,\"source\":\"action\",\"actorId\":\"support-twin\"}", true).join();
            JsonNode twin = own.next("roll");
            ObjectNode refused = k8Batch("support", "reassure", "Test Other Player Reroll", "card", "trigger-use", twin);
            refused.withArray("operations").addObject().put("type", "use").put("source", "reassure").put("counter", "source")
                    .put("used", 1).put("max", 1).put("per", "rest");
            refused.withArray("operations").addObject().put("type", "dualityDice").put("source", "reassure").put("operation", "reroll").put("die", "duality");
            var response = automationBatchHttp(cookie, refused);
            assertEquals(403, response.statusCode(), response.body());
            assertTrue(response.body().contains("another player's roll"), response.body());

            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12+7\",\"difficulty\":16,\"source\":\"action,attack\",\"actorId\":\"support-ally\"}", true).join();
            JsonNode roll = inbox.next("roll");
            // The ally's client also saw the twin's roll in chat.
            while (!"support-ally".equals(roll.path("actorId").asText())) roll = inbox.next("roll");
            ObjectNode request = k8Batch("support", "reassure", "Test Other Player Reroll", "card", "trigger-use", roll);
            request.set("operations", refused.path("operations").deepCopy());
            dmMessages.clear();
            response = automationBatchHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            JsonNode updated = dmMessages.stream().filter(m -> m.path("type").asText().equals("rollUpdate")).findFirst().orElseThrow();
            assertEquals(7, updated.path("total").asInt() - updated.path("rolls").path(0).asInt() - updated.path("rolls").path(1).asInt());
            JsonNode persisted = store.historyEntry(campaign.getId(), roll.path("id").asLong(), roll.path("ts").asLong());
            assertEquals(16, persisted.path("difficulty").asInt());
            assertEquals("support-ally", persisted.path("actorId").asText());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "support")).path("automationState").path("sources")
                    .path("reassure").path("counters").path("source").path("used").asInt());
            assertEquals(409, automationBatchHttp(cookie, request).statusCode());
        } finally { ws.abort(); ownWs.abort(); }
    }

    /**
     * An ancestry's party effect and a card's effect for any character, with stacking replaceSourceEverywhere. Casting again moves
     * the caster's effect: the host loads and clears the saved sheet of a character the sheet did not stage. The card's effect
     * (anyActor) on an NPC token starts the token's sheet with the effect.
     */
    @Test
    void exclusiveEffectsMoveBetweenCharactersAndReachNpcTokens() throws Exception {
        ObjectNode storm = splendorActor("storm");
        JsonNode eye = ancestryFeature("test-party-ancestry", "Test Storm Eye");
        storm.withArray("heritage").add(((ObjectNode) eye.deepCopy()).put("instanceId", "eye"));
        store.saveSheet(campaign.getId(), "storm", storm.toString());
        ObjectNode other = splendorActor("storm-other");
        campaign.getPlayers().add(Campaign.Player.builder().id("away").name("Away").build());
        campaign.actor("storm-other").setOwnerId("away");
        other.withArray("effects").addObject().put("id", "old-eye").put("key", "Test Storm Eye").put("name", "Test Storm Eye")
                .put("kind", "buff").put("until", "manual").put("stacking", "replaceSourceEverywhere").put("source", "Test Storm Eye")
                .put("sourceKey", "eye").put("sourceActorId", "storm").putObject("params");
        store.saveSheet(campaign.getId(), "storm-other", other.toString());
        splendorActor("storm-ally");
        campaign.getActors().add(Campaign.Actor.builder().id("goblin").name("Goblin").build());
        splendorActor("walker", WALK);
        ObjectNode walker = k8Card("walker", "walk");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            int hope = MAPPER.readTree(store.loadSheet(campaign.getId(), "storm")).path("hope").path("on").asInt();
            ObjectNode request = k8Batch("storm", "eye", "Test Storm Eye", "heritage", "action-use", null);
            ObjectNode spend = request.withArray("operations").addObject().put("type", "spend").put("amount", 2).put("before", hope).put("after", hope - 2);
            spend.putObject("resource").putObject("resource").put("actor", "storm").put("track", "hope");
            ObjectNode apply = request.withArray("operations").addObject().put("type", "applyEffect").put("holder", "storm-ally")
                    .put("id", "new-eye").put("source", "eye");
            apply.set("effect", k8Effect(eye.path("automation"), "action-use"));
            apply.putObject("params");
            var response = automationBatchHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "storm-other")).path("effects").size());
            JsonNode held = MAPPER.readTree(store.loadSheet(campaign.getId(), "storm-ally")).path("effects");
            assertEquals(1, held.size());
            assertEquals("storm", held.path(0).path("sourceActorId").asText());

            assertNull(store.loadSheet(campaign.getId(), "goblin"));
            int walkerHope = walker.path("hope").path("on").asInt();
            ObjectNode walk = k8Batch("walker", "walk", WALK, "card", "action-use", null);
            ObjectNode pay = walk.withArray("operations").addObject().put("type", "spend").put("amount", 1).put("before", walkerHope).put("after", walkerHope - 1);
            pay.putObject("resource").putObject("resource").put("actor", "walker").put("track", "hope");
            ObjectNode onToken = walk.withArray("operations").addObject().put("type", "applyEffect").put("holder", "goblin")
                    .put("id", "walk-1").put("source", "walk");
            onToken.set("effect", k8Effect(walker.path("loadout").path(0).path("automation"), "action-use"));
            onToken.putObject("params");
            response = automationBatchHttp(cookie, walk);
            assertEquals(200, response.statusCode(), response.body());
            JsonNode token = MAPPER.readTree(store.loadSheet(campaign.getId(), "goblin"));
            assertEquals(WALK, token.path("effects").path(0).path("key").asText());
            // A player's character without a sheet that receives it gets a sheet without character data: it is no linked party
            // member afterwards (no copy), so the sheets keep offering it to anyActor alone.
            campaign.getActors().add(Campaign.Actor.builder().id("newcomer").name("Newcomer").ownerId(playerId()).build());
            ObjectNode recast = walk.deepCopy();
            ((ObjectNode) recast.withArray("operations").get(0)).put("before", walkerHope - 1).put("after", walkerHope - 2);
            ((ObjectNode) recast.withArray("operations").get(1)).put("holder", "newcomer").put("id", "walk-2");
            response = automationBatchHttp(cookie, recast);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(WALK, MAPPER.readTree(store.loadSheet(campaign.getId(), "newcomer")).path("effects").path(0).path("key").asText());
            JsonNode copies = inbox.next("linkedActors");
            while (java.util.stream.StreamSupport.stream(copies.path("actors").spliterator(), false)
                    .noneMatch(copy -> "walker".equals(copy.path("id").asText()) && copy.path("hope").path("on").asInt() == walkerHope - 2))
                copies = inbox.next("linkedActors");
            assertTrue(java.util.stream.StreamSupport.stream(copies.path("actors").spliterator(), false)
                    .noneMatch(copy -> "newcomer".equals(copy.path("id").asText())));
            // A token without a sheet still has no track to change.
            ObjectNode heal = k8Batch("walker", "walk", WALK, "card", "action-use", null);
            ObjectNode change = heal.withArray("operations").addObject().put("type", "change").put("operation", "gain").put("requested", 1)
                    .put("amount", 1).put("before", 0).put("after", 1);
            change.putObject("resource").putObject("resource").put("actor", "npc-without-sheet").put("track", "hope");
            campaign.getActors().add(Campaign.Actor.builder().id("npc-without-sheet").name("Kobold").build());
            assertEquals(403, automationBatchHttp(cookie, heal).statusCode());
        } finally { ws.abort(); }
    }

    private static final String WALK = "Test Any Actor Effect";

    /**
     * A party armor aura. Each cast marks the caster's Stress and gives the chosen character the aura (stacking
     * replaceSourceEverywhere); recasting moves only the casting character's aura.
     */
    @Test
    void anAuraRecastMovesOnlyTheCastingActorsProtection() throws Exception {
        for (String id : List.of("caster-a", "caster-b")) {
            ObjectNode sheet = splendorActor(id, AURA);
            for (JsonNode card : sheet.withArray("loadout"))
                if (AURA.equals(card.path("name").asText())) ((ObjectNode) card).put("instanceId", "aura-" + id);
            store.saveSheet(campaign.getId(), id, sheet.toString());
        }
        for (String id : List.of("recipient-a", "recipient-b", "recipient-c")) splendorActor(id);
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            String[][] casts = {{"caster-a", "recipient-a"}, {"caster-b", "recipient-b"}, {"caster-a", "recipient-c"}};
            for (int i = 0; i < casts.length; i++) {
                String caster = casts[i][0];
                ObjectNode sheet = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), caster));
                int stress = sheet.path("stress").path("on").asInt();
                ObjectNode request = k8Batch(caster, "aura-" + caster, AURA, "card", "action-use", null);
                ObjectNode spend = request.withArray("operations").addObject().put("type", "spend").put("amount", 1)
                        .put("before", stress).put("after", stress + 1);
                spend.putObject("resource").putObject("resource").put("actor", caster).put("track", "stress");
                ObjectNode apply = request.withArray("operations").addObject().put("type", "applyEffect").put("holder", casts[i][1])
                        .put("id", "aura-" + i).put("source", "aura-" + caster);
                JsonNode aura = TestCatalogs.entry("domain-cards", "test-party-armor-aura-card");
                apply.set("effect", k8Effect(aura.path("automation"), "action-use"));
                apply.putObject("params");
                var response = automationBatchHttp(cookie, request);
                assertEquals(200, response.statusCode(), response.body());
            }
            assertTrue(MAPPER.readTree(store.loadSheet(campaign.getId(), "recipient-a")).path("effects").isEmpty());
            JsonNode b = MAPPER.readTree(store.loadSheet(campaign.getId(), "recipient-b")).path("effects");
            assertEquals("caster-b", b.path(0).path("sourceActorId").asText());
            JsonNode c = MAPPER.readTree(store.loadSheet(campaign.getId(), "recipient-c")).path("effects");
            assertEquals("caster-a", c.path(0).path("sourceActorId").asText());
            // The held aura carries its damage.before option (and the counterfactual end) as the effect's own rule.
            assertTrue(c.path(0).path("automation").toString().contains("markedHpWithout"));
            assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "caster-a")).path("stress").path("on").asInt());
        } finally { ws.abort(); }
    }

    private static final String AURA = "Test Party Armor Aura";

    private static final String LIFE_TALISMAN = LinkedPoolScenarios.LIFE.path("name").asText();
    private static final String TOKEN_TALISMAN = LinkedPoolScenarios.TALISMAN.path("name").asText();
    private static final String TALISMAN_MIRROR = "source:pc-1:" + LinkedPoolScenarios.TALISMAN_POOL;
    private static final String VANISHING = LinkedPoolScenarios.VANISHING.path("name").asText();
    private static final String VANISHING_MIRROR = "source:pc-1:" + LinkedPoolScenarios.VANISHING_POOL;

    private JsonNode hydratedSheet(String cookie, String actor) throws Exception {
        var read = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/" + actor))
                .header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, read.statusCode(), read.body());
        return MAPPER.readTree(read.body()).path("sheet");
    }

    private static List<JsonNode> linkedItems(JsonNode sheet) {
        List<JsonNode> items = new ArrayList<>();
        for (JsonNode item : sheet.path("inventory")) if (item.has(LinkedGrants.ITEM)) items.add(item);
        return items;
    }

    @Test
    void aLifeTalismanPaysHpAndARecastReplacesItsItem() throws Exception {
        // A life talisman (Test Life Talisman): a cast marks an HP and
        // creates the item that carries its protection, a recast marks another and replaces the item, and no marked HP ends it.
        compendiumDir = catalogs;
        campaign.getActors().add(Campaign.Actor.builder().id("pc-1").name("Blood").ownerId(playerId()).build());
        LinkedPoolScenarios.Scenario first = LinkedPoolScenarios.lifeTalisman(1);
        ObjectNode start = first.start().get("pc-1").deepCopy();
        JsonNode card = start.path("loadout").get(0);
        assertTrue(card.path("automation").has("rules"), "the test card is v2");
        store.saveSheet(campaign.getId(), "pc-1", start.toString());
        String cookie = cookie();
        var cast = automationBatchHttp(cookie, first.request().deepCopy());
        assertEquals(200, cast.statusCode(), cast.body());
        JsonNode once = savedSheet("pc-1");
        assertEquals(1, once.path("hp").path("on").asInt());
        assertEquals(1, linkedItems(once).size());
        assertEquals(LIFE_TALISMAN, linkedItems(once).get(0).path("name").asText());
        List<String> names = new ArrayList<>();
        for (JsonNode effect : once.path("effects")) names.add(effect.path("name").asText());
        assertEquals(List.of(LIFE_TALISMAN + " source", LIFE_TALISMAN + " benefits"), names);
        // The hydrated sheet saved back keeps the grant, the item and the protection (a save cannot change the item).
        ObjectNode hydrated = (ObjectNode) hydratedSheet(cookie, "pc-1");
        var resaved = saveDeathSheet(cookie, "pc-1", hydrated.deepCopy());
        assertEquals(200, resaved.statusCode(), resaved.body());
        assertEquals(linkedItems(once), linkedItems(savedSheet("pc-1")));
        hydrated.withArray("inventory").removeAll();
        assertEquals(400, saveDeathSheet(cookie, "pc-1", hydrated).statusCode());
        var recast = automationBatchHttp(cookie, LinkedPoolScenarios.lifeTalisman(2).request().deepCopy());
        assertEquals(200, recast.statusCode(), recast.body());
        ObjectNode twice = (ObjectNode) savedSheet("pc-1");
        assertEquals(2, twice.path("hp").path("on").asInt());
        assertEquals(1, linkedItems(twice).size());
        assertFalse(linkedItems(once).get(0).path(LinkedGrants.ITEM).equals(linkedItems(twice).get(0).path(LinkedGrants.ITEM)));
        ObjectNode healed = (ObjectNode) hydratedSheet(cookie, "pc-1");
        healed.withObject("/hp").put("on", 0);
        var save = saveDeathSheet(cookie, "pc-1", healed);
        assertEquals(200, save.statusCode(), save.body());
        assertTrue(linkedItems(savedSheet("pc-1")).isEmpty());
        assertEquals(0, savedSheet("pc-1").path("effects").size());
    }

    @Test
    void talismanTokensAreSpentInAHostResolvedDamage() throws Exception {
        // A damage the host resolves (here because a Stress-clearing option is also chosen) on the talisman's holder spends the
        // creator's tokens from the committed sheet's mirror, and the same commit takes them off the creator's pool.
        compendiumDir = catalogs;
        campaign.getActors().add(Campaign.Actor.builder().id("pc-1").name("Caster").ownerId(playerId()).build());
        LinkedPoolScenarios.Scenario imbue = LinkedPoolScenarios.imbue();
        store.saveSheet(campaign.getId(), "pc-1", imbue.start().get("pc-1").toString());
        String cookie = cookie();
        var response = automationBatchHttp(cookie, imbue.request().deepCopy());
        assertEquals(200, response.statusCode(), response.body());
        ObjectNode stored = (ObjectNode) savedSheet("pc-1");
        assertEquals(3, stored.path("resources").path(TALISMAN_MIRROR).asInt());
        String copy = null;
        for (JsonNode effect : stored.path("effects"))
            if ((TOKEN_TALISMAN + " benefits").equals(effect.path("name").asText())) copy = "effect:" + effect.path("id").asText();
        assertNotNull(copy);
        stored.withArray("effects").add(MAPPER.readTree("""
                {"id":"calm","key":"Calm","name":"Calm","kind":"buff","until":"manual","stacking":"replaceKey","source":"Calm","params":{},
                 "automation":{"rules":[{"id":"calm","label":"Calm","trigger":{"type":"event","event":"damage.before","activation":"optional"},
                   "steps":[{"type":"damageGate","gate":"marksHp"},{"type":"change","resource":{"track":"stress"},"operation":"clear","amount":1}],
                   "texts":{"name":"Calm","option":"Calm"}}]}}
                """));
        stored.withObject("/stress").put("on", 2);
        store.saveSheet(campaign.getId(), "pc-1", stored.toString());
        // The browser sends the hydrated sheet (the store keeps the catalog card as a reference without its automation).
        ObjectNode before = (ObjectNode) hydratedSheet(cookie, "pc-1");
        ObjectNode next = before.deepCopy();
        next.withObject("/hp").put("on", before.path("hp").path("on").asInt() + 1);
        next.withObject("/resources").put(TALISMAN_MIRROR, 2);
        ObjectNode body = MAPPER.createObjectNode().put("actorId", "pc-1");
        ObjectNode damage = body.putObject("incomingDamage").put("report", "Talisman damage");
        damage.set("sheet", next);
        ObjectNode input = damage.putObject("input").put("damage", 10).put("type", "physical").put("armor", false);
        input.putArray("selected").add(copy + "/mitigation-protect").add("effect:calm/calm");
        input.putObject("quantities").put(copy + "/mitigation-protect", 1);
        ArrayNode applied = damage.putObject("result").put("armorUsed", 0).put("armorMarked", 0).put("hp", 1).put("hpBeforeReplace", 2)
                .put("final", 2).putArray("applied");
        applied.addObject().put("key", copy).put("id", "mitigation-protect");
        applied.addObject().put("key", "effect:calm").put("id", "calm");
        response = featureHttp(cookie, body);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode after = savedSheet("pc-1");
        assertEquals(2, after.path("resources").path(LinkedPoolScenarios.TALISMAN_POOL).asInt());
        assertEquals(2, after.path("resources").path(TALISMAN_MIRROR).asInt());
        assertEquals(1, after.path("stress").path("on").asInt());
    }

    @Test
    void vanishingTokensAreSpentByTheRecipientsBatch() throws Exception {
        // A vanishing spell (Test Vanishing): the cast gives the chosen character
        // the effect and the caster its Spellcast total in tokens; the recipient's action roll spends one of the caster's tokens (here in
        // the batch the roll commits alongside, from its mirror of the caster's pool), a stale mirror is refused, and the last ends it.
        compendiumDir = catalogs;
        campaign.getActors().add(Campaign.Actor.builder().id("pc-1").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("pc-2").name("Recipient").ownerId(playerId()).build());
        LinkedPoolScenarios.Scenario castScenario = LinkedPoolScenarios.castVanishing();
        store.saveSheet(campaign.getId(), "pc-1", castScenario.start().get("pc-1").toString());
        store.saveSheet(campaign.getId(), "pc-2", castScenario.start().get("pc-2").toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12+30\",\"source\":\"action,spellcast,card:" + VANISHING + "\",\"actorId\":\"pc-1\"}", true).join();
            JsonNode rolled = inbox.next("roll");
            ObjectNode cast = castScenario.request().deepCopy();
            ObjectNode reference = cast.putObject("roll").put("id", rolled.path("id").asLong()).put("ts", rolled.path("ts").asLong());
            reference.set("rolls", rolled.path("rolls").deepCopy());
            reference.set("total", rolled.path("total").deepCopy());
            var response = automationBatchHttp(cookie, cast);
            assertEquals(200, response.statusCode(), response.body());
            int tokens = LinkedPoolScenarios.SPELLCAST;
            assertEquals(tokens, savedSheet("pc-1").path("resources").path(LinkedPoolScenarios.VANISHING_POOL).asInt());
            assertEquals(1, savedSheet("pc-1").path("stress").path("on").asInt());
            JsonNode recipient = savedSheet("pc-2");
            assertEquals(VANISHING, recipient.path("effects").get(0).path("name").asText());
            assertEquals("pc-1", recipient.path("effects").get(0).path("sourceActorId").asText());
            assertEquals(tokens, recipient.path("resources").path(VANISHING_MIRROR).asInt());
            // The hydrated recipient saved back keeps the effect and the mirror.
            var resaved = saveDeathSheet(cookie, "pc-2", (ObjectNode) hydratedSheet(cookie, "pc-2"));
            assertEquals(200, resaved.statusCode(), resaved.body());
            assertEquals(1, savedSheet("pc-2").path("effects").size());
            // The recipient's action roll, tagged with the effect's option, is left to its batch by the roll transaction.
            String effectId = recipient.path("effects").get(0).path("id").asText();
            ws.sendText(MAPPER.createObjectNode().put("type", "roll").put("kind", "duality").put("actorId", "pc-2").put("expression", "2d12")
                    .put("source", "trait:Agility,action,option:effect:" + effectId + ":spend-token").put("ref", "invisible-action").toString(), true).join();
            inbox.next("roll");
            assertEquals(tokens, savedSheet("pc-1").path("resources").path(LinkedPoolScenarios.VANISHING_POOL).asInt());
            String spend = LinkedPoolScenarios.spendLastVanishingToken().request().toString().replace("effect:invisible", "effect:" + effectId);
            var spent = automationBatchHttp(cookie, (ObjectNode) MAPPER.readTree(spend));
            assertEquals(200, spent.statusCode(), spent.body());
            assertEquals(tokens - 1, savedSheet("pc-1").path("resources").path(LinkedPoolScenarios.VANISHING_POOL).asInt());
            if (tokens == 1) {
                assertEquals(0, savedSheet("pc-2").path("effects").size());
                assertFalse(savedSheet("pc-2").path("resources").has(VANISHING_MIRROR));
            }
            // The same staged spend again is refused: the mirror it read has changed (and here the effect has ended).
            int again = automationBatchHttp(cookie, (ObjectNode) MAPPER.readTree(spend)).statusCode();
            assertTrue(again == 409 || again == 400 || again == 403, String.valueOf(again));
        } finally { ws.abort(); }
    }

    /**
     * A card restoring another character's spent use. The host
     * lists each character's spent limited uses in its host-linked copy (a DM-managed effect's use left out); after the card's Hope dice
     * roll the trigger's batch restores one use of another character through that listing, refuses a use no longer spent as listed
     * (409), a rule that does not declare the step (403) and the same roll twice.
     */
    @Test
    void aRestoreUseCardRestoresAnAlliesSpentUseListedInItsHostLinkedCopy() throws Exception {
        splendorActor("invigorator", RESTORER);
        ObjectNode target = splendorActor("limited", LIMITED);
        ObjectNode inviting = k8Card("invigorator", "inv-card");
        assertTrue(inviting.path("loadout").path(0).path("automation").toString().contains("restoreUse"));
        String key = null;
        for (JsonNode row : target.withArray("loadout"))
            if (LIMITED.equals(row.path("name").asText())) {
                ((ObjectNode) row).put("instanceId", "card-wind");
                key = "card-wind";
            }
        ObjectNode sources = target.putObject("automationState").put("version", 1).putObject("sources");
        ObjectNode record = sources.putObject(key);
        record.putObject("source").put("kind", "card").put("name", LIMITED);
        record.putObject("counters").putObject("source").put("used", 1).put("per", "rest");
        // A DM-managed effect's spent use is never listed (its name stays private).
        target.withArray("effects").addObject().put("id", "curse").put("name", "Secret Curse").put("kind", "debuff").put("until", "manual")
                .put("dmManaged", true);
        ObjectNode curse = sources.putObject("effect:curse");
        curse.putObject("source").put("kind", "effect").put("name", "Secret Curse");
        curse.putObject("counters").putObject("dm").put("used", 1).put("per", "session");
        store.saveSheet(campaign.getId(), "limited", target.toString());
        String restoreKey = "v2:" + key + "/source";
        // The limited character belongs to another player; a third player has no character that can restore a use.
        allyCookie("limited-player");
        campaign.actor("limited").setOwnerId("limited-player");
        String bystander = allyCookie("bystander");
        Inbox seen = new Inbox();
        WebSocket watcher = connect(bystander, seen);
        try {
            for (JsonNode copy : seen.next("linkedActors").path("actors"))
                assertFalse(copy.has("spentUses"), "a player without a restoring character sees no spent uses: " + copy);
        } finally { watcher.abort(); }
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            JsonNode copies = inbox.next("linkedActors");
            JsonNode listed = null;
            for (JsonNode copy : copies.path("actors")) if ("limited".equals(copy.path("id").asText())) listed = copy.path("spentUses");
            assertNotNull(listed, copies.toString());
            assertEquals(1, listed.size(), listed.toString());
            assertEquals(restoreKey, listed.path(0).path("key").asText());
            assertEquals(LIMITED, listed.path(0).path("name").asText());
            assertEquals(1, listed.path(0).path("used").asInt());
            assertFalse(copies.toString().contains("Secret Curse"));
            ObjectNode input = MAPPER.createObjectNode().put("type", "roll").put("kind", "dice").put("actorId", "invigorator")
                    .put("expression", "2d6").put("source", "featureAction:card:" + RESTORER + ":restore");
            ws.sendText(input.toString(), true).join();
            JsonNode roll = inbox.next("roll");
            java.util.function.IntFunction<ObjectNode> restore = used -> {
                ObjectNode request = k8Batch("invigorator", "inv-card", RESTORER, "card", "trigger-restore-use", roll);
                request.withArray("operations").addObject().put("type", "restoreUse").put("source", "inv-card").put("holder", "limited")
                        .put("key", restoreKey).put("used", used).put("name", LIMITED).put("actorName", "limited");
                request.putArray("reports").addObject().put("title", RESTORER).putArray("lines").add("limited: restored one use of " + LIMITED);
                return request;
            };
            assertEquals(409, automationBatchHttp(cookie, restore.apply(2)).statusCode());
            ObjectNode secret = restore.apply(1);
            ((ObjectNode) secret.withArray("operations").get(0)).put("key", "v2:effect:curse/dm");
            assertEquals(403, automationBatchHttp(cookie, secret).statusCode());
            ObjectNode undeclared = restore.apply(1);
            undeclared.put("rule", "action-restore").remove("roll");
            assertEquals(403, automationBatchHttp(cookie, undeclared).statusCode());
            var response = automationBatchHttp(cookie, restore.apply(1));
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(0, savedSheet("limited").path("automationState").path("sources").path(key).path("counters").path("source").path("used").asInt());
            assertEquals(1, savedSheet("limited").path("automationState").path("sources").path("effect:curse").path("counters").path("dm").path("used").asInt());
            assertEquals(409, automationBatchHttp(cookie, restore.apply(1)).statusCode());
        } finally { ws.abort(); }
    }

    private static final String RESTORER = "Test Restore Use Card";
    private static final String LIMITED = "Test Rest Use Card";

    /**
     * A countdown card. The legacy feature request for it is refused; its batch marks the Stress and starts the countdown in one
     * transaction, saved with the campaign, and a Fear theft card's batch clears the Fear and has the host roll its damage.
     */
    @Test
    void aCountdownAndAFearTheftCommitTheCountdownAndFearThroughTheBatch() throws Exception {
        compendiumDir = catalogs;
        var actor = Campaign.Actor.builder().id("special-v2").name("Ana").ownerId(playerId()).build();
        campaign.getActors().add(actor);
        ObjectNode sheet = witchHostSheet();
        var cards = sheet.putArray("loadout");
        for (JsonNode card : TestCatalogs.read(compendiumDir, "domain-cards").path("entries"))
            if (List.of(COUNTDOWN, THEFT).contains(card.path("name").asText()))
                cards.add(((ObjectNode) card.deepCopy()).put("instanceId", COUNTDOWN.equals(card.path("name").asText()) ? "c1" : "c2"));
        store.saveSheet(campaign.getId(), actor.getId(), sheet.toString());
        campaign.setFear(3);
        store.save(campaign);
        String cookie = cookie();
        ObjectNode legacy = MAPPER.createObjectNode().put("actorId", actor.getId()).put("key", "card:" + COUNTDOWN).put("actionId", "use");
        var refused = featureHttp(cookie, legacy);
        assertEquals(400, refused.statusCode());
        assertTrue(refused.body().contains("automation v2"), refused.body());

        int stress = sheet.path("stress").path("on").asInt();
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", actor.getId()).put("rule", "action-use");
        request.putObject("source").put("key", "c1").put("name", COUNTDOWN);
        request.putObject("sources").putObject("c1").putNull("expected").put("kind", "card").put("name", COUNTDOWN);
        var operations = request.putArray("operations");
        operations.addObject().put("type", "spend").put("amount", 1).put("before", stress).put("after", stress + 1)
                .putObject("resource").putObject("resource").put("actor", actor.getId()).put("track", "stress");
        operations.addObject().put("type", "startCountdown").put("source", "c1").put("name", "Test Countdown of Ana").put("start", 5);
        request.putArray("reports").addObject().put("title", COUNTDOWN).putArray("lines").add("spent 1 Stress");
        var committed = automationBatchHttp(cookie, request);
        assertEquals(200, committed.statusCode(), committed.body());
        assertEquals("Test Countdown of Ana", campaign.getCountdowns().getLast().name());
        assertEquals(5, campaign.getCountdowns().getLast().value());
        Campaign reloaded = new CampaignStore(temp.resolve("campaigns")).load(campaign.getId());
        assertEquals(campaign.getCountdowns(), reloaded.getCountdowns());
        assertEquals(3, reloaded.getFear());
        assertEquals(stress + 1, MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId())).path("stress").path("on").asInt());

        // The Fear theft: the dialog read 3 Fear, then another roll gave the GM 2 more before the player submitted. The one request
        // steals 2 from the live pool, pays the use and has the host post one roll that reads the Fear it left.
        ObjectNode terror = MAPPER.createObjectNode().put("version", 1).put("actorId", actor.getId()).put("rule", "action-use");
        terror.putObject("source").put("key", "c2").put("name", THEFT);
        terror.putObject("sources").putObject("c2").putNull("expected").put("kind", "card").put("name", THEFT);
        var terrorOps = terror.putArray("operations");
        terrorOps.addObject().put("type", "use").put("source", "c2").put("counter", "source").put("used", 1).put("max", 1).put("per", "longRest");
        terrorOps.addObject().put("type", "changeFear").put("operation", "clear").put("requested", 2).put("before", 3).put("after", 1);
        terrorOps.addObject().put("type", "hostRoll").put("source", "c2").put("label", "Test theft damage").put("count", 2).put("sides", 6)
                .put("damage", "physical")
                .put("consequence", "Test theft: 2 stolen, {fear} left, damage {result}.");
        terror.putArray("reports");
        campaign.setFear(5);
        long rollsBefore = dmMessages.stream().filter(message -> "roll".equals(message.path("type").asText())).count();
        committed = automationBatchHttp(cookie, terror);
        assertEquals(200, committed.statusCode(), committed.body());
        assertEquals(3, campaign.getFear());
        assertEquals(3, new CampaignStore(temp.resolve("campaigns")).load(campaign.getId()).getFear());
        List<JsonNode> rolls = dmMessages.stream().filter(message -> "roll".equals(message.path("type").asText())).skip(rollsBefore).toList();
        assertEquals(1, rolls.size());
        JsonNode posted = rolls.getFirst();
        assertEquals(2, posted.path("rolls").size());
        assertEquals("damage", posted.path("source").asText());
        assertEquals("Test theft damage", posted.path("label").asText());
        assertEquals("Test theft: 2 stolen, 3 left, damage " + posted.path("total").asInt() + ".",
                posted.path("featureRoll").path("consequence").asText());
        assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId()))
                .path("automationState").path("sources").path("c2").path("counters").path("source").path("used").asInt());
        // With the pool now below what is asked, the request is refused and nothing is posted or paid.
        campaign.setFear(1);
        terrorOps.remove(0);
        ((ObjectNode) terror.path("sources").path("c2")).set("expected", MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId()))
                .path("automationState").path("sources").path("c2").deepCopy());
        var refused2 = automationBatchHttp(cookie, terror);
        assertEquals(409, refused2.statusCode(), refused2.body());
        assertEquals(rollsBefore + 1, dmMessages.stream().filter(message -> "roll".equals(message.path("type").asText())).count());
        assertEquals(1, campaign.getFear());
    }

    /**
     * Physical dice: a batch whose host rolls a chat roll throws its dice first; the batch (its Fear, use and roll card) is
     * applied with their faces once they stopped, and the response waits for it.
     */
    @Test
    void aBatchsHostRollIsThrownAndTheBatchAppliedOnceTheDiceStopped() throws Exception {
        compendiumDir = catalogs;
        var actor = Campaign.Actor.builder().id("special-v2").name("Ana").ownerId(playerId()).build();
        campaign.getActors().add(actor);
        ObjectNode sheet = witchHostSheet();
        var cards = sheet.putArray("loadout");
        for (JsonNode card : TestCatalogs.read(compendiumDir, "domain-cards").path("entries"))
            if (THEFT.equals(card.path("name").asText())) cards.add(((ObjectNode) card.deepCopy()).put("instanceId", "c2"));
        store.saveSheet(campaign.getId(), actor.getId(), sheet.toString());
        campaign.setFear(5);
        store.save(campaign);
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            diceReady(ws, inbox);
            ObjectNode terror = MAPPER.createObjectNode().put("version", 1).put("actorId", actor.getId()).put("rule", "action-use");
            terror.putObject("source").put("key", "c2").put("name", THEFT);
            terror.putObject("sources").putObject("c2").putNull("expected").put("kind", "card").put("name", THEFT);
            var terrorOps = terror.putArray("operations");
            terrorOps.addObject().put("type", "use").put("source", "c2").put("counter", "source").put("used", 1).put("max", 1).put("per", "longRest");
            terrorOps.addObject().put("type", "changeFear").put("operation", "clear").put("requested", 2).put("before", 5).put("after", 3);
            terrorOps.addObject().put("type", "hostRoll").put("source", "c2").put("label", "Test theft damage").put("count", 2).put("sides", 6)
                    .put("damage", "physical").put("consequence", "Test theft: {fear} left, damage {result}.");
            terror.putArray("reports");
            var response = postAsync(cookie, "/api/automation/batch", (ObjectNode) TestBatches.labeled(terror));
            JsonNode thrown = inbox.next("diceThrow");
            assertEquals(List.of(6, 6), List.of(thrown.path("dice").get(0).path("sides").asInt(), thrown.path("dice").get(1).path("sides").asInt()));
            assertFalse(response.isDone(), "the response waits for the dice");
            assertEquals(5, campaign.getFear(), "nothing is applied before the dice stopped");
            ws.sendText(diceResult(thrown, 6, 5), true).join();
            var answered = response.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(200, answered.statusCode(), answered.body());
            assertEquals(3, campaign.getFear());
            JsonNode posted = inbox.next("roll");
            assertEquals(List.of(6, 5), List.of(posted.path("rolls").get(0).asInt(), posted.path("rolls").get(1).asInt()));
            assertEquals("Test theft: 3 left, damage 11.", posted.path("featureRoll").path("consequence").asText());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId()))
                    .path("automationState").path("sources").path("c2").path("counters").path("source").path("used").asInt());
        } finally { ws.abort(); }
    }

    /**
     * Physical dice: an after-roll rule's dice added to a roll in chat are thrown first; the card is updated with their faces
     * once they stopped.
     */
    @Test
    void diceAddedToAPostedRollAreThrownBeforeTheCardChanges() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("booster").name("Booster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet(COMMUNITY);
        sheet.putArray("effects").add(MAPPER.readTree("""
                {"id":"boost","key":"Test Boost","name":"Test Boost","kind":"buff","until":"manual","stacking":"replaceKey",
                 "source":"Test","params":{},"automation":{"rules":[{"id":"trigger-boost","label":"Test boost",
                   "trigger":{"type":"roll","phase":"after","on":"any","activation":"optional","audience":"any"},
                   "steps":[{"type":"rollModifier","dice":{"count":1,"sides":6}}],
                   "texts":{"chatButton":"{label}","reportTitle":"{source} - {label}"}}]}}
                """));
        store.saveSheet(campaign.getId(), "booster", sheet.toString());
        store.saveSheet(campaign.getId(), "ally", communitySheet(COMMUNITY).toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            ws.sendText("{\"type\":\"roll\",\"expression\":\"1d1\",\"actorId\":\"ally\"}", true).join();
            JsonNode allyRoll = inbox.next("roll");
            diceReady(ws, inbox);
            ObjectNode boost = MAPPER.createObjectNode().put("version", 1).put("actorId", "booster").put("rule", "trigger-boost")
                    .put("label", "Test boost");
            boost.putObject("source").put("key", "effect:boost").put("name", "Test Boost");
            boost.putObject("sources").putObject("effect:boost").putNull("expected").put("kind", "effect").put("name", "Test Boost");
            boost.putArray("operations").addObject().put("type", "rollModifier").put("source", "effect:boost")
                    .putObject("dice").put("count", 1).put("sides", 6);
            ObjectNode reference = boost.putObject("roll").put("id", allyRoll.path("id").asLong()).put("ts", allyRoll.path("ts").asLong());
            reference.set("rolls", allyRoll.path("rolls").deepCopy());
            reference.set("total", allyRoll.path("total").deepCopy());
            var response = postAsync(cookie, "/api/automation/batch", boost);
            JsonNode thrown = inbox.next("diceThrow");
            assertEquals(1, thrown.path("dice").size());
            assertEquals(6, thrown.path("dice").get(0).path("sides").asInt());
            assertFalse(response.isDone(), "the response waits for the die");
            assertTrue(inbox.all.stream().noneMatch(node -> "rollUpdate".equals(node.path("type").asText())));
            ws.sendText(diceResult(thrown, 5), true).join();
            var answered = response.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(200, answered.statusCode(), answered.body());
            JsonNode update = inbox.next("rollUpdate");
            assertEquals(6, update.path("total").asInt());
            assertEquals(5, update.path("rolls").get(1).asInt());
        } finally { ws.abort(); }
    }

    private static final String COUNTDOWN = "Test Countdown Card";
    private static final String THEFT = "Test Fear Theft Card";

    /** The borrowing card and the card it borrows (level 4, so it costs 2 Hope). */
    private static final String BORROWER = "Test Borrowing Card";
    private static final String LENT = "Test Countdown Card";
    /** The prefix the host gives a borrowed card's effects and pools: a fixed "Copycat/" and the card's name (CopycatCards.clear). */
    private static final String BORROWED_PREFIX = "Copycat/" + LENT;

    /** The batch the browser builds for the borrowing card borrowing {@link #LENT} from Lena (actor "source"). */
    private static ObjectNode borrowRequest() {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "copycat").put("rule", "action-use");
        request.putObject("source").put("key", "copycat-1").put("name", BORROWER);
        request.putObject("sources").putObject("copycat-1").putNull("expected").put("kind", "card").put("name", BORROWER);
        var operations = request.putArray("operations");
        operations.addObject().put("type", "borrowCard").put("source", "copycat-1").put("actor", "source").put("card", LENT)
                .put("level", TestCatalogs.entry("domain-cards", "test-countdown-card").path("level").asInt()).put("maxLevel", 8);
        ObjectNode spend = operations.addObject().put("type", "spend");
        spend.putObject("resource").putObject("resource").put("actor", "copycat").put("track", "hope");
        spend.put("amount", 2).put("before", 6).put("after", 4);
        operations.addObject().put("type", "use").put("source", "copycat-1").put("counter", "source").put("used", 1).put("max", 1).put("per", "longRest");
        operations.addObject().put("type", "report").put("source", "copycat-1").put("text", borrowReport());
        return request;
    }

    /** The borrowing card's report line, filled for {@link #LENT} and Lena. */
    private static String borrowReport() {
        for (JsonNode step : TestCatalogs.entry("domain-cards", "test-borrowing-card").path("automation").path("rules").path(1).path("steps"))
            if ("report".equals(step.path("type").asText())) return step.path("text").asText().replace("{card}", LENT).replace("{from}", "Lena");
        throw new AssertionError("no report step");
    }

    private ObjectNode copycatTable(JsonNode copycatCard) throws Exception {
        ObjectNode own = (ObjectNode) MAPPER.readTree("""
                {"level":9,"hope":{"on":6,"slots":6},"hp":{"on":0,"slots":6},"stress":{"on":0,"slots":6},
                "traits":[{"name":"Presence","mod":2,"spellcast":true}],"effects":[],"resources":{},"usage":{},"loadout":[],"vault":[]}
                """);
        ObjectNode row = (ObjectNode) copycatCard.deepCopy();
        row.put("instanceId", "copycat-1");
        own.withArray("loadout").add(row);
        ObjectNode lender = own.deepCopy();
        lender.putArray("loadout").addObject().put("name", LENT).put("instanceId", "flight-1");
        for (String id : List.of("copycat", "source"))
            campaign.getActors().add(Campaign.Actor.builder().id(id).name(id.equals("source") ? "Lena" : id).ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "copycat", own.toString());
        store.saveSheet(campaign.getId(), "source", lender.toString());
        return lender;
    }

    /** What playing the borrowed card leaves on the borrower's sheet: saved state under its source key, an effect and a pool value. */
    private void playBorrowedFlight(String actorId) throws Exception {
        ObjectNode sheet = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), actorId));
        ObjectNode state = sheet.withObject("/automationState");
        state.put("version", 1);
        ObjectNode sources = state.withObject("/sources");
        sources.putObject("copycat-1/borrowed").<ObjectNode>set("source", MAPPER.createObjectNode().put("kind", "borrowed").put("name", LENT))
                .putObject("counters").putObject("flight").put("used", 1).put("per", "rest");
        sources.putObject("copycat-1/borrowed/spell:Test Lift").<ObjectNode>set("source", MAPPER.createObjectNode().put("kind", "spell").put("name", "Test Lift"));
        // Another character's record that merely shares the prefix characters is not the borrowed card's.
        sources.putObject("copycat-10/borrowed").<ObjectNode>set("source", MAPPER.createObjectNode().put("kind", "borrowed").put("name", "Other"));
        sheet.withArray("effects").addObject().put("id", "flying-1").put("name", BORROWED_PREFIX + ": Test Flying").put("kind", "buff").put("until", "rest")
                .put("source", LENT).put("sourceActorId", actorId).put("sourceKey", "copycat-1/borrowed").putObject("params");
        sheet.withArray("effects").addObject().put("id", "own-1").put("name", "Own effect").put("kind", "buff").put("until", "rest")
                .put("source", BORROWER).put("sourceActorId", actorId).put("sourceKey", "copycat-1").putObject("params");
        sheet.withObject("/resources").put(BORROWED_PREFIX + "/flight", 2);
        store.saveSheet(campaign.getId(), actorId, sheet.toString());
    }

    private void assertBorrowedFlightEnded(JsonNode sheet) {
        assertFalse(sheet.path("loadout").get(0).has("borrowedCard"));
        assertFalse(sheet.path("automationState").path("sources").has("copycat-1/borrowed"));
        assertFalse(sheet.path("automationState").path("sources").has("copycat-1/borrowed/spell:Test Lift"));
        assertTrue(sheet.path("automationState").path("sources").has("copycat-10/borrowed"), "another character's record stays");
        assertEquals(List.of("own-1"), java.util.stream.StreamSupport.stream(sheet.path("effects").spliterator(), false)
                .map(effect -> effect.path("id").asText()).toList());
        assertFalse(sheet.path("resources").has(BORROWED_PREFIX + "/flight"));
    }

    /**
     * A borrowing card borrows through the automation batch the browser builds, leaving the sheet with the Hope paid, the use
     * spent and the card copied, and vaulting the card clears the borrowed card's state.
     */
    @Test
    void aBorrowingCardBorrowsThroughTheBatchAndTheVaultingClearsItsState() throws Exception {
        compendiumDir = catalogs;
        ObjectNode lender = copycatTable(TestCatalogs.entry("domain-cards", "test-borrowing-card"));
        String cookie = cookie();
        JsonNode hydrated = MAPPER.readTree(http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/copycat"))
                .header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString()).body()).path("sheet");
        ObjectNode request = borrowRequest();
        JsonNode record = hydrated.path("automationState").path("sources").path("copycat-1");
        ((ObjectNode) request.path("sources").path("copycat-1")).set("expected", record.isMissingNode() ? MAPPER.nullNode() : record);

        // Refused before anything changes: the borrower itself, the borrowing card, another level, one above the maximum, a
        // disabled actor.
        ObjectNode forged = request.deepCopy();
        ((ObjectNode) forged.path("operations").get(0)).put("actor", "copycat");
        assertEquals(400, automationBatchHttp(cookie, forged).statusCode());
        forged = request.deepCopy();
        ((ObjectNode) forged.path("operations").get(0)).put("card", BORROWER);
        assertEquals(400, automationBatchHttp(cookie, forged).statusCode());
        forged = request.deepCopy();
        ((ObjectNode) forged.path("operations").get(0)).put("level", 5);
        assertEquals(409, automationBatchHttp(cookie, forged).statusCode());
        forged = request.deepCopy();
        ((ObjectNode) forged.path("operations").get(0)).put("level", 9).put("maxLevel", 8);
        assertEquals(400, automationBatchHttp(cookie, forged).statusCode());
        campaign.actor("source").setDisabled(true);
        assertEquals(400, automationBatchHttp(cookie, request).statusCode());
        campaign.actor("source").setDisabled(false);
        assertFalse(MAPPER.readTree(store.loadSheet(campaign.getId(), "copycat")).path("loadout").get(0).has("borrowedCard"));
        assertEquals(6, MAPPER.readTree(store.loadSheet(campaign.getId(), "copycat")).path("hope").path("on").asInt());

        HttpResponse<String> committed = automationBatchHttp(cookie, request);
        assertEquals(200, committed.statusCode(), committed.body());
        JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "copycat"));
        // 6 - ceil(4 / 2) Hope, the use spent, the catalog's card copied.
        assertEquals(4, saved.path("hope").path("on").asInt());
        assertEquals(1, saved.path("automationState").path("sources").path("copycat-1").path("counters").path("source").path("used").asInt());
        JsonNode borrowed = saved.path("loadout").get(0).path("borrowedCard");
        assertEquals("source", borrowed.path("sourceActorId").asText());
        assertEquals("Lena", borrowed.path("sourceActorName").asText());
        assertEquals(LENT, borrowed.path("card").path("name").asText());
        assertTrue(borrowed.path("card").path("automation").has("rules"));
        assertTrue(saved.path("compendiumRevision").asLong() > hydrated.path("compendiumRevision").asLong(0));
        assertTrue(dmMessages.stream().anyMatch(message -> message.path("text").asText().contains(borrowReport())));
        // The same request again is a stale use of the spent counter.
        ObjectNode again = request.deepCopy();
        assertEquals(409, automationBatchHttp(cookie, again).statusCode());

        playBorrowedFlight("copycat");
        ObjectNode vaultedSheet = lender.deepCopy();
        JsonNode vaulted = vaultedSheet.withArray("loadout").remove(0);
        vaultedSheet.withArray("vault").add(vaulted);
        HttpResponse<String> sourceSave = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/source"))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(vaultedSheet.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, sourceSave.statusCode(), sourceSave.body());
        JsonNode expired = MAPPER.readTree(store.loadSheet(campaign.getId(), "copycat"));
        assertBorrowedFlightEnded(expired);
        assertEquals(1, expired.path("automationState").path("sources").path("copycat-1").path("counters").path("source").path("used").asInt(),
                "the borrowing card's own use stays spent");

        // A lender that no longer holds the card is refused.
        ObjectNode late = request.deepCopy();
        ((ObjectNode) late.path("sources").path("copycat-1")).set("expected",
                expired.path("automationState").path("sources").path("copycat-1"));
        ((ObjectNode) late.path("operations").get(1)).put("before", 4).put("after", 2);
        ((ObjectNode) late.path("operations").get(2)).put("used", 2).put("max", 2);
        assertEquals(409, automationBatchHttp(cookie, late).statusCode());
        assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), "copycat")).path("hope").path("on").asInt());
    }

    @Test
    void ordinaryFeatureRequestsKeepTheMessageSizeLimit() throws Exception {
        ObjectNode body = MAPPER.createObjectNode().put("actorId", "ordinary")
                .put("key", "card:Hold the Line").put("actionId", "use").put("padding", "x".repeat(65536));
        var response = featureHttp(cookie(), body);
        assertEquals(413, response.statusCode(), response.body());
        assertEquals("Feature request is too large.", MAPPER.readTree(response.body()).path("error").asText());
    }

    /** A sheet with the features of the test session class (its party die and its rising die) at {@code level}. */
    private ObjectNode sessionClassSheet(int level) throws Exception {
        return classFeatureSheet("test-session-class").put("level", level);
    }

    private static final String AID_DICE = "Test Aid Dice";

    /**
     * The die effect a dice-pool feature's roll applies for one kept die, as its applyEffect operation carries it: the
     * definition without bindings, its name and rule labels and descriptions filled from them (runtime.ts fillBoundTexts).
     */
    private static ObjectNode prayerDie(ObjectNode sheet, int n, int value) {
        ObjectNode effect = appliedEffectInstance(sheet, AID_DICE, AID_DICE, "unused");
        assertTrue(effect.path("bindings").isObject(), "the die effect binds its position and face");
        effect.remove(List.of("bindings", "id", "source"));
        effect.set("duration", effect.remove("until"));
        java.util.function.UnaryOperator<String> fill = text -> text.replace("{n}", String.valueOf(n)).replace("{value}", String.valueOf(value));
        effect.put("name", fill.apply(effect.path("name").asText()));
        for (JsonNode rule : effect.path("automation").path("rules"))
            for (String field : List.of("label", "description"))
                if (rule.has(field)) ((ObjectNode) rule).put(field, fill.apply(rule.path(field).asText()));
        return effect;
    }

    private ObjectNode prayerBatch(String rule, String key, String kind, String name) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "seraph").put("rule", rule).put("label", name);
        request.putObject("source").put("key", key).put("name", name);
        request.putObject("sources").putObject(key).putNull("expected").put("kind", kind).put("name", name);
        request.putArray("operations");
        return request;
    }

    /**
     * A session dice pool. Rolling the pool commits its session use and one die effect per kept die through the batch (a second
     * roll in the session is refused); its owner spends a die on an ally's roll through the die's own after-roll rule (audience
     * any), which adds its face to the roll and ends only that die (removeEffect self); another die is spent for Hope through the
     * die's own action; a new session ends the dice and resets the use.
     */
    @Test
    void aDicePoolRollSpendOnAnAllysRollHopeAndSessionEnd() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("seraph").name("Seraph").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId(playerId()).build());
        ObjectNode sheet = classFeatureSheet("test-dice-pool-class");
        rd3SetInstance(sheet, "features", AID_DICE, "prayer");
        sheet.putObject("hope").put("slots", 6).put("on", 3);
        store.saveSheet(campaign.getId(), "seraph", sheet.toString());
        store.saveSheet(campaign.getId(), "ally", communitySheet(COMMUNITY).toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            ObjectNode roll = prayerBatch("action-roll", "prayer", "feature", AID_DICE);
            roll.withArray("operations").addObject().put("type", "use").put("source", "prayer").put("counter", "source")
                    .put("used", 1).put("max", 1).put("per", "session");
            int[][] dice = {{1, 4}, {2, 2}};
            // The run's plain roll of the pool (the roll step's operation, as the browser sends it).
            ObjectNode rolledDice = roll.withArray("operations").addObject().put("type", "roll").putObject("roll").putObject("roll");
            rolledDice.put("kind", "plain").putArray("tags");
            for (String field : List.of("weapon", "magic", "ownWeapon", "hasDuality", "critical", "successKnown", "success")) rolledDice.put(field, false);
            for (String field : List.of("weaponName", "weaponRange", "damageSource", "spellCard", "spellDomain", "outcome")) rolledDice.put(field, "");
            rolledDice.put("total", 6).put("hope", 0).put("fear", 0).put("difficulty", 0);
            for (int[] die : dice)
                rolledDice.withArray("dice").addObject().put("face", die[1]).put("sides", 4).put("kept", true).put("source", AID_DICE).put("pool", "dice");
            for (int[] die : dice) {
                ObjectNode apply = roll.withArray("operations").addObject().put("type", "applyEffect").put("holder", "seraph")
                        .put("id", "die-" + die[0]).put("source", "prayer");
                apply.set("effect", prayerDie(sheet, die[0], die[1]));
                apply.putObject("params").put("n", die[0]).put("value", die[1]);
            }
            var rolled = automationBatchHttp(cookie, roll);
            assertEquals(200, rolled.statusCode(), rolled.body());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "seraph"));
            assertEquals(List.of(AID_DICE + " 1 (4)", AID_DICE + " 2 (2)"),
                    java.util.stream.StreamSupport.stream(saved.path("effects").spliterator(), false).map(e -> e.path("name").asText()).toList());
            assertEquals("session", saved.path("effects").path(0).path("until").asText());
            assertEquals(AID_DICE, saved.path("effects").path(0).path("source").asText());
            assertEquals(4, saved.path("effects").path(0).path("params").path("value").asInt());
            assertEquals(1, saved.path("automationState").path("sources").path("prayer").path("counters").path("source").path("used").asInt());
            // The pool rolls once per session.
            ObjectNode again = prayerBatch("action-roll", "prayer", "feature", AID_DICE);
            again.withArray("operations").addObject().put("type", "use").put("source", "prayer").put("counter", "source")
                    .put("used", 2).put("max", 1).put("per", "session");
            assertEquals(409, automationBatchHttp(cookie, again).statusCode());

            // The ally rolls; the pool's owner spends die 1 on it (the die's rule adds 4 and ends that die only).
            ws.sendText("{\"type\":\"roll\",\"expression\":\"1d1\",\"actorId\":\"ally\"}", true).join();
            JsonNode allyRoll = inbox.next("roll");
            ObjectNode spend = prayerBatch("trigger-spend", "effect:die-1", "effect", AID_DICE + " 1 (4)");
            spend.withArray("operations").addObject().put("type", "removeEffect").put("holder", "seraph").put("id", "die-1")
                    .put("key", AID_DICE).put("reason", "removed");
            spend.withArray("operations").addObject().put("type", "rollModifier").put("source", "effect:die-1").put("value", 4);
            ObjectNode reference = spend.putObject("roll").put("id", allyRoll.path("id").asLong()).put("ts", allyRoll.path("ts").asLong());
            reference.set("rolls", allyRoll.path("rolls").deepCopy());
            reference.set("total", allyRoll.path("total").deepCopy());
            var spent = automationBatchHttp(cookie, spend);
            assertEquals(200, spent.statusCode(), spent.body());
            assertEquals(5, inbox.next("rollUpdate").path("total").asInt());
            saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "seraph"));
            assertEquals(1, saved.path("effects").size());
            assertEquals("die-2", saved.path("effects").path(0).path("id").asText());
            // The die is gone: spending it again changes nothing.
            var twice = automationBatchHttp(cookie, spend);
            assertTrue(twice.statusCode() >= 400, twice.body());
            assertEquals(saved, MAPPER.readTree(store.loadSheet(campaign.getId(), "seraph")));
            // A die's rule cannot make a change of the roll it does not declare.
            ObjectNode forged = prayerBatch("trigger-spend", "effect:die-2", "effect", AID_DICE + " 2 (2)");
            forged.withArray("operations").addObject().put("type", "dualityDice").put("source", "effect:die-2").put("operation", "reroll").put("die", "hope");
            forged.set("roll", reference.deepCopy());
            assertTrue(automationBatchHttp(cookie, forged).statusCode() >= 400);

            // Die 2 is spent for Hope through its own action (gain the face, capped by the Hope slots, and end the die).
            ObjectNode hope = prayerBatch("action-hope", "effect:die-2", "effect", AID_DICE + " 2 (2)");
            hope.withArray("operations").addObject().put("type", "removeEffect").put("holder", "seraph").put("id", "die-2")
                    .put("key", AID_DICE).put("reason", "removed");
            ObjectNode change = hope.withArray("operations").addObject().put("type", "change");
            change.putObject("resource").putObject("resource").put("actor", "seraph").put("track", "hope");
            change.put("operation", "gain").put("requested", 2).put("amount", 2).put("before", 3).put("after", 5);
            var gained = automationBatchHttp(cookie, hope);
            assertEquals(200, gained.statusCode(), gained.body());
            saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "seraph"));
            assertEquals(5, saved.path("hope").path("on").asInt());
            assertEquals(0, saved.path("effects").size());

            // A new session ends held dice (duration session) and resets the session use.
            ObjectNode held = (ObjectNode) saved.deepCopy();
            ObjectNode die = prayerDie(sheet, 1, 3);
            die.set("until", die.remove("duration"));
            die.put("id", "die-3").put("source", AID_DICE).put("sourceKey", "prayer").put("sourceActorId", "seraph");
            die.putObject("params").put("n", 1).put("value", 3);
            held.withArray("effects").add(die);
            store.saveSheet(campaign.getId(), "seraph", held.toString());
            assertNull(server.newSession());
            saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "seraph"));
            assertEquals(0, saved.path("effects").size());
            assertFalse(saved.path("automationState").path("sources").path("prayer").path("counters").has("source"));
        } finally { ws.abort(); }
    }

    /** A card gaining a token on a critical spellcast (a claim, once per roll). */
    @Test
    void aCriticalTokenCardGainsATokenOncePerCriticalSpellcastRoll() throws Exception {
        String card = "Test Critical Token Card", pool = "test-critical-tokens";
        ObjectNode sheet = sageArcanaSheet(card);
        for (String list : List.of("loadout", "vault")) rd3SetInstance(sheet, list, card, "fane");
        sheet.withObject("/resources").put(pool, 0);
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Sage").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "reward-actor", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            JsonNode roll = rd3Roll(ws, inbox, "reward-actor", "action,spellcast,card:" + card, "equal");
            ObjectNode claim = rd3Batch("reward-actor", "trigger-crit", "fane", "card", card, roll);
            rd3Pool(claim, "fane", "reward-actor", pool, 0, 1);
            var response = automationBatchHttp(cookie, claim);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("resources").path(pool).asInt());
            assertTrue(automationBatchHttp(cookie, claim).statusCode() >= 400, "one claim per roll");
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("resources").path(pool).asInt());
        } finally { ws.abort(); }
    }

    /** The effect named {@code key} that a rule of {@code sheet}'s feature {@code featureName} applies, as a held instance. */
    private static ObjectNode appliedEffectInstance(ObjectNode sheet, String featureName, String key, String id) {
        for (JsonNode feature : sheet.path("features")) {
            if (!featureName.equals(feature.path("name").asText())) continue;
            java.util.ArrayDeque<JsonNode> queue = new java.util.ArrayDeque<>(List.of(feature.path("automation")));
            while (!queue.isEmpty()) {
                JsonNode node = queue.poll();
                if (node.isObject() && key.equals(node.path("key").asText()) && node.has("stacking")) {
                    ObjectNode instance = node.deepCopy();
                    instance.set("until", instance.remove("duration"));
                    instance.put("id", id).put("source", featureName);
                    return instance;
                }
                node.forEach(queue::add);
            }
        }
        throw new AssertionError("No effect " + key + " in " + featureName);
    }

    /**
     * A rising die: an effect instance whose after-roll rule trigger-advance advances its counter state through the v2 batch, once
     * per damage roll, and removes the effect on overflow; the scene end removes it by its duration.
     */
    @Test
    void aRisingDieAdvancesOncePerDamageRollEndsOnOverflowAndSceneEnd() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("guardian").name("Guardian").ownerId(playerId()).build());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            for (int level : List.of(1, 5)) {
                ObjectNode sheet = sessionClassSheet(level);
                sheet.withArray("effects").add(appliedEffectInstance(sheet, RISING, RISING, "unstoppable"));
                int max = level == 1 ? 4 : 6;
                ObjectNode record = sheet.putObject("automationState").put("version", 1).putObject("sources").putObject("effect:unstoppable");
                record.putObject("source").put("kind", "effect").put("name", RISING);
                record.putObject("state").put("counter", max - 1);
                store.saveSheet(campaign.getId(), "guardian", sheet.toString());
                for (int value = max; value <= max + 1; value++) {
                    ws.sendText("""
                            {"type":"roll","expression":"1d6","source":"damage","actorId":"guardian","label":"Damage"}
                            """, true).join();
                    JsonNode roll = inbox.next("roll");
                    JsonNode before = MAPPER.readTree(store.loadSheet(campaign.getId(), "guardian"));
                    ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "guardian").put("rule", "trigger-advance")
                            .put("label", RISING);
                    request.putObject("source").put("key", "effect:unstoppable").put("name", RISING);
                    ObjectNode snapshot = request.putObject("sources").putObject("effect:unstoppable").put("kind", "effect").put("name", RISING);
                    snapshot.set("expected", before.path("automationState").path("sources").path("effect:unstoppable").deepCopy());
                    ArrayNode operations = request.putArray("operations");
                    if (value <= max) operations.addObject().put("type", "setState").put("source", "effect:unstoppable").put("state", "counter").put("value", value);
                    else operations.addObject().put("type", "removeEffect").put("holder", "guardian").put("id", "unstoppable")
                            .put("key", RISING).put("reason", "removed");
                    ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
                    reference.set("rolls", roll.path("rolls").deepCopy());
                    reference.set("total", roll.path("total").deepCopy());
                    var applied = automationBatchHttp(cookie, request);
                    assertEquals(200, applied.statusCode(), applied.body());
                    JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "guardian"));
                    if (value <= max) assertEquals(value, saved.path("automationState").path("sources").path("effect:unstoppable").path("state").path("counter").asInt());
                    else assertEquals(0, saved.path("effects").size());
                    // A second advance for the same roll changes nothing: a claimed roll, or an ended effect.
                    var duplicate = automationBatchHttp(cookie, request);
                    assertEquals(value <= max ? 409 : 400, duplicate.statusCode(), duplicate.body());
                    assertEquals(saved, MAPPER.readTree(store.loadSheet(campaign.getId(), "guardian")));
                }
            }
            ObjectNode sheet = sessionClassSheet(5);
            sheet.withArray("effects").add(appliedEffectInstance(sheet, RISING, RISING, "unstoppable"));
            store.saveSheet(campaign.getId(), "guardian", sheet.toString());
            server.endScene();
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "guardian")).path("effects").size());
        } finally { ws.abort(); }
    }

    private static final String RISING = "Test Rising Die";

    /**
     * End to end: a self swap of the Duality Dice swaps a posted attack through the automation batch exactly as the swap edit
     * does, persists and broadcasts the roll, rejects a stale or repeated change, and is refused by the legacy feature endpoint.
     */
    @Test
    void aSelfSwapSwapsAPostedAttackThroughTheAutomationBatch() throws Exception {
        JsonNode swapCard = TestCatalogs.entry("domain-cards", "test-self-swap-card");
        String swap = swapCard.path("name").asText();
        campaign.getActors().add(Campaign.Actor.builder().id("guardian").name("Guardian").ownerId(playerId()).build());
        ObjectNode sheet = sessionClassSheet(10);
        sheet.putArray("features").addObject().put("instanceId", "nemesis").put("name", swap)
                .set("automation", swapCard.path("automation").deepCopy());
        sheet.putArray("effects").addObject().put("id", "prioritized").put("key", "Test Prioritized").put("name", "Test Prioritized")
                .put("kind", "buff").put("until", "rest");
        store.saveSheet(campaign.getId(), "guardian", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            JsonNode roll = null;
            for (int i = 0; i < 20; i++) {
                ws.sendText("""
                        {"type":"roll","kind":"duality","expression":"2d12+2","source":"attack,action","actorId":"guardian",
                        "contributions":[{"label":"Hope","expression":"1d12"},{"label":"Fear","expression":"1d12"},
                        {"label":"Modifier","expression":"2"}]}
                        """, true).join();
                JsonNode candidate = inbox.next("roll");
                if (candidate.path("rolls").path(0).asInt() != candidate.path("rolls").path(1).asInt()) { roll = candidate; break; }
            }
            assertNotNull(roll);
            ObjectNode swapped = (ObjectNode) roll.deepCopy();
            PostedRollEdits.swapDuality(swapped, new ArrayList<>());

            ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "guardian")
                    .put("rule", "trigger-swap").put("label", "Test swap Hope and Fear");
            request.putObject("source").put("key", "nemesis").put("name", swap);
            request.putObject("sources").putObject("nemesis").putNull("expected").put("kind", "feature").put("name", swap);
            request.putArray("operations").addObject().put("type", "dualityDice").put("source", "nemesis").put("operation", "swap");
            ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            reference.set("rolls", roll.path("rolls").deepCopy());
            reference.set("total", roll.path("total").deepCopy());

            compendiumDir = null;

            ObjectNode legacyRequest = MAPPER.createObjectNode().put("actorId", "guardian").put("key", "feat:" + swap).put("actionId", "swap");
            legacyRequest.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            var legacyResponse = featureHttp(cookie, legacyRequest);
            assertEquals(400, legacyResponse.statusCode());
            assertTrue(legacyResponse.body().contains("uses automation v2"), legacyResponse.body());

            var response = automationBatchHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            JsonNode update = inbox.next("rollUpdate");
            for (String field : List.of("rolls", "total", "outcome", "breakdown", "expression"))
                assertEquals(swapped.path(field), update.path(field), field);
            JsonNode savedRoll = store.historyTail(campaign.getId(), 50).stream()
                    .filter(entry -> entry.path("id").asLong() == update.path("id").asLong()
                            && entry.path("ts").asLong() == update.path("ts").asLong()).findFirst().orElseThrow();
            assertEquals(update.path("rolls"), savedRoll.path("rolls"));
            String swapText = TextCatalog.sharedText("roll.edit.swapped");
            assertTrue(dmMessages.stream().anyMatch(message -> message.path("text").asText().contains(swapText)));

            var stale = automationBatchHttp(cookie, request);
            assertEquals(409, stale.statusCode(), stale.body());
            assertEquals(update.path("rolls"), store.historyTail(campaign.getId(), 50).stream()
                    .filter(entry -> entry.path("id").asLong() == update.path("id").asLong()).findFirst().orElseThrow().path("rolls"));

            ObjectNode other = (ObjectNode) request.deepCopy();
            ((ObjectNode) other.path("roll")).set("rolls", update.path("rolls").deepCopy());
            ((ObjectNode) other.path("operations").get(0)).put("operation", "reroll").put("die", "hope");
            // The rule already claimed this roll, which the host checks before the operations (AutomationBatchPostedRollTest
            // covers the rejection of a change the rule does not make).
            var claimed = automationBatchHttp(cookie, other);
            assertEquals(409, claimed.statusCode());
            assertTrue(claimed.body().contains("already used on that roll"), claimed.body());
            // A run without a report of its own (reports: []) still shows the host's lines about the roll it changed. The
            // rule already claimed the first roll, so this runs on a fresh one.
            JsonNode fresh = null;
            for (int i = 0; i < 20 && fresh == null; i++) {
                ws.sendText("""
                        {"type":"roll","kind":"duality","expression":"2d12+2","source":"attack,action","actorId":"guardian",
                        "contributions":[{"label":"Hope","expression":"1d12"},{"label":"Fear","expression":"1d12"},
                        {"label":"Modifier","expression":"2"}]}
                        """, true).join();
                JsonNode candidate = inbox.next("roll");
                if (candidate.path("rolls").path(0).asInt() != candidate.path("rolls").path(1).asInt()) fresh = candidate;
            }
            assertNotNull(fresh);
            ObjectNode silent = (ObjectNode) request.deepCopy();
            ObjectNode freshReference = silent.putObject("roll").put("id", fresh.path("id").asLong()).put("ts", fresh.path("ts").asLong());
            freshReference.set("rolls", fresh.path("rolls").deepCopy());
            freshReference.set("total", fresh.path("total").deepCopy());
            silent.putArray("reports");
            java.util.function.LongSupplier swaps = () -> dmMessages.stream()
                    .filter(message -> message.path("text").asText().contains(swapText)).count();
            long before = swaps.getAsLong();
            var quiet = automationBatchHttp(cookie, silent);
            assertEquals(200, quiet.statusCode(), quiet.body());
            assertEquals(before + 1, swaps.getAsLong());
            String lastAction = dmMessages.stream().filter(message -> message.path("text").asText().startsWith(ChatReportMarkers.ACTION))
                    .reduce((first, second) -> second).orElseThrow().path("text").asText();
            assertTrue(lastAction.startsWith(ChatReportMarkers.ACTION + "\nTest swap Hope and Fear\n") && lastAction.contains(swapText), lastAction);
        } finally { ws.abort(); }
    }

    @Test
    void aPartyDieGoesToEveryCharacterWithASheet() throws Exception {
        // A party die (every character with a saved sheet, without a prompt). The batch gives the bard and the
        // offline ally the bard's d8 die until the
        // session ends; the unsaved character and the NPC token are not characters with a sheet.
        campaign.getPlayers().add(Campaign.Player.builder().id("offline").name("Offline").build());
        campaign.getActors().add(Campaign.Actor.builder().id("bard").name("Bard").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("offline").build());
        campaign.getActors().add(Campaign.Actor.builder().id("unsaved").name("Unsaved").ownerId("offline").build());
        campaign.getActors().add(Campaign.Actor.builder().id("npc").name("NPC").build());
        store.saveSheet(campaign.getId(), "ally", communitySheet(COMMUNITY).toString());
        ObjectNode bard = sessionClassSheet(5);
        ObjectNode rally = null;
        for (JsonNode feature : bard.path("features")) if ("Test Rally".equals(feature.path("name").asText())) rally = (ObjectNode) feature;
        assertNotNull(rally);
        rally.put("instanceId", "rally");
        store.saveSheet(campaign.getId(), "bard", bard.toString());
        ObjectNode effect = null;
        for (JsonNode rule : rally.path("automation").path("rules"))
            for (JsonNode step : rule.path("steps"))
                if ("forEach".equals(step.path("type").asText())) effect = (ObjectNode) step.path("steps").path(0).path("effect").deepCopy();
        assertNotNull(effect);
        effect.remove("bindings");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            ObjectNode request = k8Batch("bard", "rally", "Test Rally", "feature", "action-use", null);
            request.withArray("operations").addObject().put("type", "use").put("source", "rally").put("counter", "source")
                    .put("used", 1).put("max", 1).put("per", "session");
            for (String holder : List.of("bard", "ally")) {
                ObjectNode apply = request.withArray("operations").addObject().put("type", "applyEffect").put("holder", holder)
                        .put("id", "rally-" + holder).put("source", "rally");
                apply.set("effect", effect.deepCopy());
                apply.putObject("params").put("dieCount", 1).put("dieSides", 8).put("dieBonus", 0);
            }
            var response = automationBatchHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            for (String actor : List.of("bard", "ally")) {
                JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), actor));
                assertEquals(1, saved.path("effects").size(), actor);
                assertEquals("session", saved.path("effects").path(0).path("until").asText());
                assertEquals(8, saved.path("effects").path(0).path("params").path("dieSides").asInt());
                assertEquals("bard", saved.path("effects").path(0).path("sourceActorId").asText());
            }
            assertNull(store.loadSheet(campaign.getId(), "unsaved"));
            // Once per session.
            assertEquals(409, automationBatchHttp(cookie, request).statusCode());
            ws.abort();
            awaitConnections(0);
            server.stop();
            server.start();
            assertNull(server.newSession());
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "ally")).path("effects").size());
        } finally { ws.abort(); }
    }

    /**
     * An after-roll rule on a companion roll: its batch commits through the batch endpoint on a posted companion command roll,
     * persists the advantage effect, and a second claim of the same roll is refused.
     */
    @Test
    void aCompanionFollowUpPersistsTheAdvantageOnceForAPostedCompanionRoll() throws Exception {
        JsonNode card = TestCatalogs.entry("domain-cards", "test-companion-success-card");
        String name = card.path("name").asText();
        JsonNode effect = card.path("automation").path("rules").path(0).path("steps").path(0).path("effect");
        campaign.getActors().add(Campaign.Actor.builder().id("beast-actor").name("Ranger").ownerId(playerId()).build());
        ObjectNode start = communitySheet(COMMUNITY);
        start.putArray("effects");
        start.putArray("features").addObject().put("name", name).put("instanceId", "feat-3").set("automation", card.path("automation").deepCopy());
        store.saveSheet(campaign.getId(), "beast-actor", start.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            ws.sendText("""
                    {"type":"roll","kind":"duality","expression":"2d12","source":"companion,spellcast,action","actorId":"beast-actor"}
                    """, true).join();
            ObjectNode roll = (ObjectNode) inbox.next("roll");
            roll.putArray("rolls").add(9).add(3);
            roll.put("total", 12);
            store.replaceHistoryEntry(campaign.getId(), roll.path("id").asLong(), roll.path("ts").asLong(), roll);
            ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "beast-actor").put("rule", "trigger-build-on-companion")
                    .put("label", name);
            request.putObject("source").put("key", "feat-3").put("name", name);
            request.putObject("sources").putObject("feat-3").putNull("expected").put("kind", "feature").put("name", name);
            request.putArray("operations").addObject().put("type", "applyEffect").put("holder", "beast-actor").put("id", "follow-up")
                    .put("source", "feat-3").<ObjectNode>set("effect", effect.deepCopy()).putObject("params");
            ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong()).put("total", 12);
            reference.putArray("rolls").add(9).add(3);
            var committed = automationBatchHttp(cookie, request);
            assertEquals(200, committed.statusCode(), committed.body());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "beast-actor"));
            assertEquals(1, saved.path("effects").size());
            assertEquals(effect.path("name").asText(), saved.path("effects").path(0).path("name").asText());
            var repeated = automationBatchHttp(cookie, request);
            assertEquals(409, repeated.statusCode(), repeated.body());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "beast-actor")).path("effects").size());
        } finally { ws.abort(); }
    }

    /**
     * An expending crystal: its expend is an automatic after-roll rule of the item (option-crystal-expend) that the roll owner runs
     * on a roll carrying its option tag and commits as a batch naming the roll; the host does not expend it on the posted roll itself.
     */
    @Test
    void anExpendingCrystalExpendsItsChargeThroughTheAfterRollBatch() throws Exception {
        String name = "Test Expending Crystal", pool = "test_crystal_charge";
        campaign.getActors().add(Campaign.Actor.builder().id("caster").name("Caster").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet(COMMUNITY);
        ObjectNode crystal = (ObjectNode) deathEntry("items.json", name);
        sheet.putArray("inventory").addObject().put("name", crystal.path("name").asText()).put("type", "gear").put("qty", 1)
                .put("instanceId", "crystal").set("automation", crystal.path("automation").deepCopy());
        sheet.putObject("resources").put(pool, 1);
        sheet.putArray("effects");
        store.saveSheet(campaign.getId(), "caster", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            ObjectNode msg = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality").put("expression", "2d12+1d4")
                    .put("source", "action,spellcast,trait:Knowledge,option:item:" + name + ":crystal").put("actorId", "caster");
            var parts = msg.putArray("contributions");
            parts.addObject().put("label", "Hope die").put("expression", "1d12");
            parts.addObject().put("label", "Fear die").put("expression", "1d12");
            parts.addObject().put("label", name).put("expression", "1d4");
            diceSeed(seedFor(random -> { random.nextInt(12); random.nextInt(12); return random.nextInt(4) == 3; }));
            ws.sendText(msg.toString(), true).join();
            JsonNode roll = inbox.next("roll");
            // The host does not expend a v2 source's charge on its own.
            assertFalse(roll.has("featureRoll"), roll.toString());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "caster")).path("resources").path(pool).asInt());
            ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "caster")
                    .put("rule", "option-crystal-expend").put("label", name);
            request.putObject("source").put("key", "crystal").put("name", name);
            request.putObject("sources").putObject("crystal").putNull("expected").put("kind", "item").put("name", name);
            ObjectNode change = request.putArray("operations").addObject().put("type", "change");
            change.putObject("resource").putObject("resource").put("actor", "caster").put("pool", pool);
            change.put("operation", "set").put("requested", 0).put("amount", 1).put("before", 1).put("after", 0);
            ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            reference.set("rolls", roll.path("rolls").deepCopy());
            reference.set("total", roll.path("total").deepCopy());
            var response = automationBatchHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "caster")).path("resources").path(pool).asInt());
            // A stale second commit (the charge is already spent) changes nothing.
            assertEquals(409, automationBatchHttp(cookie, request).statusCode());
        } finally { ws.abort(); }
    }

    /** A stance's after-roll Focus gain commits once per roll through the batch (a subclass feature binding another's pool). */
    @Test
    void aStanceGainsFocusOnceThroughTheAfterRollBatch() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("martial").name("Martial Artist").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet(COMMUNITY);
        sheet.putObject("resources").put("focus", 5);
        var features = sheet.putArray("features");
        // The focus feature (a separate feature of the subclass) declares the pool the stance feature binds.
        for (JsonNode feature : TestCatalogs.entry("classes", "test-stance-class-stance-path-foundation").path("features")) {
            String name = feature.path("name").asText();
            ObjectNode row = features.addObject().put("name", name).put("source", "Subclass foundation")
                    .put("text", "").put("instanceId", STANCE.equals(name) ? "stance-fighter" : "f" + features.size());
            row.set("automation", feature.path("automation").deepCopy());
        }
        sheet.putArray("effects");
        store.saveSheet(campaign.getId(), "martial", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            ws.sendText("""
                    {"type":"roll","kind":"duality","expression":"2d12","source":"attack,action","actorId":"martial"}
                    """, true).join();
            JsonNode roll = inbox.next("roll");
            ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "martial")
                    .put("rule", "trigger-lucky").put("label", "Test stance: successful attack");
            request.putObject("source").put("key", "stance-fighter").put("name", STANCE);
            request.putObject("sources").putObject("stance-fighter").putNull("expected").put("kind", "feature").put("name", STANCE);
            ObjectNode change = request.putArray("operations").addObject().put("type", "change");
            change.putObject("resource").putObject("resource").put("actor", "martial").put("pool", "focus");
            change.put("operation", "gain").put("requested", 1).put("amount", 1).put("before", 5).put("after", 6);
            ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            reference.set("rolls", roll.path("rolls").deepCopy());
            reference.set("total", roll.path("total").deepCopy());
            var response = automationBatchHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(6, MAPPER.readTree(store.loadSheet(campaign.getId(), "martial")).path("resources").path("focus").asInt());
            // The same attack never pays twice: a second commit of the trigger for the roll is refused.
            assertEquals(409, automationBatchHttp(cookie, request).statusCode());
            assertEquals(6, MAPPER.readTree(store.loadSheet(campaign.getId(), "martial")).path("resources").path("focus").asInt());
        } finally { ws.abort(); }
    }

    private static final String STANCE = "Test Stance Fighter";
}
