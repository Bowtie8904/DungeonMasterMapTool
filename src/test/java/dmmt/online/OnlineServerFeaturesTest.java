package dmmt.online;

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
     * A converted Invisibility Potion effect ("Hidden until you deal damage", v2 ends on damage.dealt) ends when
     * its holder posts an ordinary weapon damage roll, as v1's commitRollOptions ended it once the roll was sent; its
     * own preserving option keeps one, an attack ends another on attack.made, and an action roll keeps the dealt one.
     */
    @Test
    void v2EffectEndConditionsRunWhenTheHolderPostsARoll() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("lurker").name("lurker").ownerId(playerId()).build());
        ObjectNode sheet = sageArcanaSheet();
        ArrayNode effects = sheet.putArray("effects");
        effects.add(MAPPER.readTree("{\"id\":\"inv\",\"key\":\"Invisible\",\"name\":\"Invisible\",\"kind\":\"buff\",\"until\":\"rest\","
                + "\"stacking\":\"replaceKey\",\"ends\":[{\"event\":\"damage.dealt\"}],\"source\":\"Invisibility Potion\",\"params\":{}}"));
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
            assertTrue(damage.path("featureRoll").path("consequence").asText().contains("Invisible ended."), damage.toString());
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12\",\"source\":\"action,attack\",\"actorId\":\"lurker\"}", true).join();
            inbox.next("roll");
            assertEquals(List.of("Glamour"), names.get());
            ws.sendText("{\"type\":\"roll\",\"actorId\":\"lurker\",\"source\":\"damage,magicdamage\",\"expression\":\"1d8\"}", true).join();
            inbox.next("roll");
            assertEquals(List.of(), names.get());
        } finally { ws.abort(); }
    }

    /**
     * The v2 Adaptability (Human) on a real posted roll: its batch is accepted only for a roll tagged as using an Experience, and the
     * repeat its roller posts, rebuilt from the posted breakdown (whose absent part sources the host writes as null), is rolled.
     */
    @Test
    void v2AdaptabilityRerollsARealPostedRollThatUsedAnExperience() throws Exception {
        ObjectNode sheet = splendorActor("human");
        JsonNode adaptability = null;
        for (JsonNode entry : LiveCatalogs.read(compendiumDir, "ancestries").path("entries"))
            for (JsonNode feature : entry.path("features")) if ("Adaptability".equals(feature.path("name").asText())) adaptability = feature;
        assertNotNull(adaptability);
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
                ObjectNode request = k8Batch("human", "adapt", "Adaptability", "heritage", "trigger-reroll", roll);
                ObjectNode spend = request.withArray("operations").addObject().put("type", "spend").put("amount", 1).put("before", 0).put("after", 1);
                spend.putObject("resource").putObject("resource").put("actor", "human").put("track", "stress");
                request.putArray("reports");
                return request;
            };
            // A roll without an Experience is not one Adaptability reacts to; refusing it spends nothing.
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
                    .put("ref", "adapt-repeat").put("label", "Instinct - Adaptability: reroll").put("expression", roll.path("expression").asText())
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
    void v2ChatRollConsequenceIsShownWithTheHostTotalLikeV1FeatureRolls() throws Exception {
        // Automation v2 (G2c): a chat roll's consequence is the line v1's host-rolled feature roll showed under the source's name.
        store.saveSheet(campaign.getId(), "siphon", splendorActor("siphon", "Troublemaker").toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            ObjectNode input = MAPPER.createObjectNode().put("type", "roll").put("actorId", "siphon").put("label", "Troublemaker")
                    .put("expression", "0+2d4kh1").put("source", "featureAction:card:Troublemaker:stress")
                    .put("consequence", "The target marks {result} Stress, equal to the highest d4 rolled.");
            input.putObject("rollSource").put("name", "Troublemaker").put("text", "").put("source", "Grace");
            ws.sendText(input.toString(), true).join();
            JsonNode roll = inbox.next("roll");
            assertEquals("Troublemaker", roll.path("featureRoll").path("name").asText());
            assertEquals(roll.path("total").asInt(), roll.path("featureRoll").path("result").asInt());
            assertEquals("The target marks " + roll.path("total").asInt() + " Stress, equal to the highest d4 rolled.",
                    roll.path("featureRoll").path("consequence").asText());
            input.put("consequence", "x".repeat(1001));
            ws.sendText(input.toString(), true).join();
            assertEquals("Invalid roll consequence.", inbox.next("error").path("message").asText());
        } finally { ws.abort(); }
    }

    /**
     * The live Resurrection is v2 (the v1 test above is pinned to the v1 catalog): after its successful Spellcast roll the sheet
     * rolls the d6 and, on 5 or lower, its batch moves the card to the vault for good. The card's mark keeps it vaulted against a stale
     * save, as v1's resurrectionVaulted flag did.
     */
    @Test
    void liveV2ResurrectionVaultsItsCardForGoodThroughTheBatch() throws Exception {
        splendorActor("sun", "Resurrection");
        k8Card("sun", "res-card");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            JsonNode roll = splendorRoll(ws, inbox, "sun", "Resurrection", "2d12+30");
            ObjectNode request = k8Batch("sun", "res-card", "Resurrection", "card", "trigger-resurrect", roll);
            request.withArray("operations").addObject().put("type", "report").put("source", "res-card").put("text", "Resurrection d6: 3.");
            request.withArray("operations").addObject().put("type", "moveCard").put("source", "res-card").put("operation", "vault")
                    .put("card", "Resurrection").put("at", 0).put("own", true).put("permanent", true).put("locked", true);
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
            // The rule reacts to the roll once (v1: the card is vaulted, its action unavailable).
            assertEquals(409, automationBatchHttp(cookie, request).statusCode());
        } finally { ws.abort(); }
    }

    /**
     * The live Reassurance is v2 (audience otherPlayer, v1 otherPlayerOnly): the host refuses a roll another character of the
     * same player posted, rerolls both Duality dice of another player's roll keeping its modifier and difficulty, and spends the use.
     */
    @Test
    void liveV2ReassuranceRerollsAnotherPlayersRollAndRefusesItsOwnPlayers() throws Exception {
        splendorActor("support", "Reassurance");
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
            ObjectNode refused = k8Batch("support", "reassure", "Reassurance", "card", "trigger-use", twin);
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
            ObjectNode request = k8Batch("support", "reassure", "Reassurance", "card", "trigger-use", roll);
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
     * The live Eye of the Storm (Skykin) and Wall Walk are v2 with stacking replaceSourceEverywhere (v1: a host-run
     * endOnSourceSevere or exclusiveSource effect). Casting again moves the caster's effect: the host loads and clears the saved sheet
     * of a character the sheet did not stage, as v1's host swept every actor. Wall Walk (anyActor) on an NPC token starts the token's
     * sheet with the effect, as v1's host did.
     */
    @Test
    void liveV2ExclusiveEffectsMoveBetweenCharactersAndReachNpcTokens() throws Exception {
        ObjectNode storm = splendorActor("storm");
        JsonNode eye = null;
        for (JsonNode entry : LiveCatalogs.read(compendiumDir, "ancestries").path("entries"))
            for (JsonNode feature : entry.path("features")) if ("Eye of the Storm".equals(feature.path("name").asText())) eye = feature;
        assertNotNull(eye);
        storm.withArray("heritage").add(((ObjectNode) eye.deepCopy()).put("instanceId", "eye"));
        store.saveSheet(campaign.getId(), "storm", storm.toString());
        ObjectNode other = splendorActor("storm-other");
        campaign.getPlayers().add(Campaign.Player.builder().id("away").name("Away").build());
        campaign.actor("storm-other").setOwnerId("away");
        other.withArray("effects").addObject().put("id", "old-eye").put("key", "Eye of the Storm").put("name", "Eye of the Storm")
                .put("kind", "buff").put("until", "manual").put("stacking", "replaceSourceEverywhere").put("source", "Eye of the Storm")
                .put("sourceKey", "eye").put("sourceActorId", "storm").putObject("params");
        store.saveSheet(campaign.getId(), "storm-other", other.toString());
        splendorActor("storm-ally");
        campaign.getActors().add(Campaign.Actor.builder().id("goblin").name("Goblin").build());
        splendorActor("walker", "Wall Walk");
        ObjectNode walker = k8Card("walker", "walk");
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            int hope = MAPPER.readTree(store.loadSheet(campaign.getId(), "storm")).path("hope").path("on").asInt();
            ObjectNode request = k8Batch("storm", "eye", "Eye of the Storm", "heritage", "action-use", null);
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
            ObjectNode walk = k8Batch("walker", "walk", "Wall Walk", "card", "action-use", null);
            ObjectNode pay = walk.withArray("operations").addObject().put("type", "spend").put("amount", 1).put("before", walkerHope).put("after", walkerHope - 1);
            pay.putObject("resource").putObject("resource").put("actor", "walker").put("track", "hope");
            ObjectNode onToken = walk.withArray("operations").addObject().put("type", "applyEffect").put("holder", "goblin")
                    .put("id", "walk-1").put("source", "walk");
            onToken.set("effect", k8Effect(walker.path("loadout").path(0).path("automation"), "action-use"));
            onToken.putObject("params");
            response = automationBatchHttp(cookie, walk);
            assertEquals(200, response.statusCode(), response.body());
            JsonNode token = MAPPER.readTree(store.loadSheet(campaign.getId(), "goblin"));
            assertEquals("Wall Walk", token.path("effects").path(0).path("key").asText());
            // A player's character without a sheet that receives it gets a sheet without character data: it is no linked party
            // member afterwards (no copy), so the sheets keep offering it to anyActor alone.
            campaign.getActors().add(Campaign.Actor.builder().id("newcomer").name("Newcomer").ownerId(playerId()).build());
            ObjectNode recast = walk.deepCopy();
            ((ObjectNode) recast.withArray("operations").get(0)).put("before", walkerHope - 1).put("after", walkerHope - 2);
            ((ObjectNode) recast.withArray("operations").get(1)).put("holder", "newcomer").put("id", "walk-2");
            response = automationBatchHttp(cookie, recast);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals("Wall Walk", MAPPER.readTree(store.loadSheet(campaign.getId(), "newcomer")).path("effects").path(0).path("key").asText());
            JsonNode copies = inbox.next("linkedActors");
            while (java.util.stream.StreamSupport.stream(copies.path("actors").spliterator(), false)
                    .noneMatch(copy -> "walker".equals(copy.path("id").asText()) && copy.path("hope").path("on").asInt() == walkerHope - 2))
                copies = inbox.next("linkedActors");
            assertTrue(java.util.stream.StreamSupport.stream(copies.path("actors").spliterator(), false)
                    .noneMatch(copy -> "newcomer".equals(copy.path("id").asText())));
            // A token without a sheet still has no track to change.
            ObjectNode heal = k8Batch("walker", "walk", "Wall Walk", "card", "action-use", null);
            ObjectNode change = heal.withArray("operations").addObject().put("type", "change").put("operation", "gain").put("requested", 1)
                    .put("amount", 1).put("before", 0).put("after", 1);
            change.putObject("resource").putObject("resource").put("actor", "npc-without-sheet").put("track", "hope");
            campaign.getActors().add(Campaign.Actor.builder().id("npc-without-sheet").name("Kobold").build());
            assertEquals(403, automationBatchHttp(cookie, heal).statusCode());
        } finally { ws.abort(); }
    }

    /**
     * The live Shield Aura is v2 (its endEffectIfNoHp converted); the v1 test above is pinned to the v1 catalog. Each cast
     * marks the caster's Stress and gives the chosen character the aura (stacking replaceSourceEverywhere); recasting moves only the
     * casting character's aura, as v1's exclusiveSource did.
     */
    @Test
    void liveV2ShieldAuraRecastMovesOnlyTheCastingActorsProtection() throws Exception {
        for (String id : List.of("caster-a", "caster-b")) {
            ObjectNode sheet = splendorActor(id, "Shield Aura");
            for (JsonNode card : sheet.withArray("loadout"))
                if ("Shield Aura".equals(card.path("name").asText())) ((ObjectNode) card).put("instanceId", "aura-" + id);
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
                ObjectNode request = k8Batch(caster, "aura-" + caster, "Shield Aura", "card", "action-use", null);
                ObjectNode spend = request.withArray("operations").addObject().put("type", "spend").put("amount", 1)
                        .put("before", stress).put("after", stress + 1);
                spend.putObject("resource").putObject("resource").put("actor", caster).put("track", "stress");
                ObjectNode apply = request.withArray("operations").addObject().put("type", "applyEffect").put("holder", casts[i][1])
                        .put("id", "aura-" + i).put("source", "aura-" + caster);
                JsonNode aura = null;
                for (JsonNode card : LiveCatalogs.read(LIVE, "domain-cards").path("entries"))
                    if ("shield-aura".equals(card.path("id").asText())) aura = card;
                assertNotNull(aura);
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

    /** A scenario of the shared fixture z1-witch-linked.json (the batches the v2 runtime builds, z1-witch-linked.test.ts). */
    private static JsonNode z1Scenario(String name) throws Exception {
        for (JsonNode scenario : MAPPER.readTree(Path.of("src/test/resources/daggerheart/automation-v2/z1-witch-linked.json").toFile()))
            if (name.equals(scenario.path("name").asText())) return scenario;
        throw new AssertionError("No Z1 scenario " + name);
    }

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
    void liveV2LifebloodTalismanPaysHpAndARecastReplacesItsItem() throws Exception {
        // The live Lifeblood Talisman is v2 (the v1 test below is pinned to the v1 catalog). As v1: a cast marks an HP and
        // creates the item that carries its protection, a recast marks another and replaces the item, and no marked HP ends it.
        compendiumDir = catalogs;
        campaign.getActors().add(Campaign.Actor.builder().id("pc-1").name("Blood").ownerId(playerId()).build());
        JsonNode first = z1Scenario("cast Lifeblood Talisman");
        ObjectNode start = (ObjectNode) first.path("start").path("pc-1").deepCopy();
        JsonNode card = start.path("loadout").get(0);
        assertTrue(card.path("automation").has("rules"), "the live Lifeblood Talisman ships as v2");
        store.saveSheet(campaign.getId(), "pc-1", start.toString());
        String cookie = cookie();
        var cast = automationBatchHttp(cookie, (ObjectNode) first.path("request").deepCopy());
        assertEquals(200, cast.statusCode(), cast.body());
        JsonNode once = savedSheet("pc-1");
        assertEquals(1, once.path("hp").path("on").asInt());
        assertEquals(1, linkedItems(once).size());
        assertEquals("Lifeblood Talisman", linkedItems(once).get(0).path("name").asText());
        List<String> names = new ArrayList<>();
        for (JsonNode effect : once.path("effects")) names.add(effect.path("name").asText());
        assertEquals(List.of("Lifeblood Talisman source", "Lifeblood Talisman benefits"), names);
        // The hydrated sheet saved back keeps the grant, the item and the protection (a save cannot change the item).
        ObjectNode hydrated = (ObjectNode) hydratedSheet(cookie, "pc-1");
        var resaved = saveDeathSheet(cookie, "pc-1", hydrated.deepCopy());
        assertEquals(200, resaved.statusCode(), resaved.body());
        assertEquals(linkedItems(once), linkedItems(savedSheet("pc-1")));
        hydrated.withArray("inventory").removeAll();
        assertEquals(400, saveDeathSheet(cookie, "pc-1", hydrated).statusCode());
        var recast = automationBatchHttp(cookie, (ObjectNode) z1Scenario("recast Lifeblood Talisman").path("request").deepCopy());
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
    void liveV2TalismanTokensAreSpentInAHostResolvedDamage() throws Exception {
        // A damage the host resolves (here because a Stress-clearing option is also chosen) on the talisman's holder spends the
        // creator's tokens from the committed sheet's mirror, and the same commit takes them off the creator's pool, as v1's mirror did.
        compendiumDir = catalogs;
        campaign.getActors().add(Campaign.Actor.builder().id("pc-1").name("Witch").ownerId(playerId()).build());
        JsonNode imbue = z1Scenario("imbue the Enchanted Talisman");
        store.saveSheet(campaign.getId(), "pc-1", imbue.path("start").path("pc-1").toString());
        String cookie = cookie();
        var response = automationBatchHttp(cookie, (ObjectNode) imbue.path("request").deepCopy());
        assertEquals(200, response.statusCode(), response.body());
        ObjectNode stored = (ObjectNode) savedSheet("pc-1");
        assertEquals(3, stored.path("resources").path("source:pc-1:enchanted-talisman").asInt());
        String copy = null;
        for (JsonNode effect : stored.path("effects"))
            if ("Enchanted Talisman benefits".equals(effect.path("name").asText())) copy = "effect:" + effect.path("id").asText();
        assertNotNull(copy);
        stored.withArray("effects").add(MAPPER.readTree("""
                {"id":"calm","key":"Calm","name":"Calm","kind":"buff","until":"manual","stacking":"replaceKey","source":"Calm","params":{},
                 "automation":{"rules":[{"id":"calm","label":"Calm","trigger":{"type":"event","event":"damage.before","activation":"optional"},
                   "steps":[{"type":"damageGate","gate":"marksHp"},{"type":"change","resource":{"track":"stress"},"operation":"clear","amount":1}],
                   "texts":{"name":"Calm","option":"Calm"}}]}}
                """));
        stored.withObject("/stress").put("on", 2);
        store.saveSheet(campaign.getId(), "pc-1", stored.toString());
        ObjectNode before = (ObjectNode) savedSheet("pc-1");
        ObjectNode next = before.deepCopy();
        next.withObject("/hp").put("on", before.path("hp").path("on").asInt() + 1);
        next.withObject("/resources").put("source:pc-1:enchanted-talisman", 2);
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
        assertEquals(2, after.path("resources").path("enchanted-talisman").asInt());
        assertEquals(2, after.path("resources").path("source:pc-1:enchanted-talisman").asInt());
        assertEquals(1, after.path("stress").path("on").asInt());
    }

    @Test
    void liveV2InvisibilityTokensAreSpentByTheRecipientsBatch() throws Exception {
        // The live Invisibility is v2 (the v1 test below is pinned to the v1 catalog). As v1: the cast gives the chosen character
        // the effect and the caster its Spellcast total in tokens; the recipient's action roll spends one of the caster's tokens (here in
        // the batch the roll commits alongside, from its mirror of the caster's pool), a stale mirror is refused, and the last ends it.
        compendiumDir = catalogs;
        campaign.getActors().add(Campaign.Actor.builder().id("pc-1").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("pc-2").name("Recipient").ownerId(playerId()).build());
        JsonNode castScenario = z1Scenario("cast Invisibility on an ally");
        store.saveSheet(campaign.getId(), "pc-1", castScenario.path("start").path("pc-1").toString());
        store.saveSheet(campaign.getId(), "pc-2", castScenario.path("start").path("pc-2").toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12+30\",\"source\":\"action,spellcast,card:Invisibility\",\"actorId\":\"pc-1\"}", true).join();
            JsonNode rolled = inbox.next("roll");
            ObjectNode cast = (ObjectNode) castScenario.path("request").deepCopy();
            ObjectNode reference = cast.putObject("roll").put("id", rolled.path("id").asLong()).put("ts", rolled.path("ts").asLong());
            reference.set("rolls", rolled.path("rolls").deepCopy());
            reference.set("total", rolled.path("total").deepCopy());
            var response = automationBatchHttp(cookie, cast);
            assertEquals(200, response.statusCode(), response.body());
            int tokens = castScenario.path("spellcast").asInt();
            assertEquals(tokens, savedSheet("pc-1").path("resources").path("invisibility").asInt());
            assertEquals(1, savedSheet("pc-1").path("stress").path("on").asInt());
            JsonNode recipient = savedSheet("pc-2");
            assertEquals("Invisibility", recipient.path("effects").get(0).path("name").asText());
            assertEquals("pc-1", recipient.path("effects").get(0).path("sourceActorId").asText());
            assertEquals(tokens, recipient.path("resources").path("source:pc-1:invisibility").asInt());
            // The hydrated recipient saved back keeps the effect and the mirror.
            var resaved = saveDeathSheet(cookie, "pc-2", (ObjectNode) hydratedSheet(cookie, "pc-2"));
            assertEquals(200, resaved.statusCode(), resaved.body());
            assertEquals(1, savedSheet("pc-2").path("effects").size());
            // The recipient's action roll, tagged with the v2 option as v1's was, is left to its batch by v1's roll transaction.
            String effectId = recipient.path("effects").get(0).path("id").asText();
            ws.sendText(MAPPER.createObjectNode().put("type", "roll").put("kind", "duality").put("actorId", "pc-2").put("expression", "2d12")
                    .put("source", "trait:Agility,action,option:effect:" + effectId + ":spend-token").put("ref", "invisible-action").toString(), true).join();
            inbox.next("roll");
            assertEquals(tokens, savedSheet("pc-1").path("resources").path("invisibility").asInt());
            String spend = z1Scenario("spend the last Invisibility token").path("request").toString().replace("effect:invisible", "effect:" + effectId);
            var spent = automationBatchHttp(cookie, (ObjectNode) MAPPER.readTree(spend));
            assertEquals(200, spent.statusCode(), spent.body());
            assertEquals(tokens - 1, savedSheet("pc-1").path("resources").path("invisibility").asInt());
            if (tokens == 1) {
                assertEquals(0, savedSheet("pc-2").path("effects").size());
                assertFalse(savedSheet("pc-2").path("resources").has("source:pc-1:invisibility"));
            }
            // The same staged spend again is refused: the mirror it read has changed (and here the effect has ended).
            int again = automationBatchHttp(cookie, (ObjectNode) MAPPER.readTree(spend)).statusCode();
            assertTrue(again == 409 || again == 400 || again == 403, String.valueOf(again));
        } finally { ws.abort(); }
    }

    /**
     * The live Invigoration is v2 (the v1 tests above drive v1's feature endpoint and are pinned to the v1 catalog). The host
     * lists each character's spent limited uses in its host-linked copy (a DM-managed effect's use left out); after the card's Hope dice
     * roll the trigger's batch restores one use of another character through that listing, refuses a use no longer spent as listed
     * (409), a rule that does not declare the step (403) and the same roll twice.
     */
    @Test
    void liveV2InvigorationRestoresAnAlliesSpentUseListedInItsHostLinkedCopy() throws Exception {
        splendorActor("invigorator", "Invigoration");
        ObjectNode target = splendorActor("limited", "Second Wind");
        ObjectNode inviting = k8Card("invigorator", "inv-card");
        assertTrue(inviting.path("loadout").path(0).path("automation").toString().contains("restoreUse"));
        String key = null;
        for (JsonNode row : target.withArray("loadout"))
            if ("Second Wind".equals(row.path("name").asText())) {
                ((ObjectNode) row).put("instanceId", "card-wind");
                key = "card-wind";
            }
        ObjectNode sources = target.putObject("automationState").put("version", 1).putObject("sources");
        ObjectNode record = sources.putObject(key);
        record.putObject("source").put("kind", "card").put("name", "Second Wind");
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
            assertEquals("Second Wind", listed.path(0).path("name").asText());
            assertEquals(1, listed.path(0).path("used").asInt());
            assertFalse(copies.toString().contains("Secret Curse"));
            ObjectNode input = MAPPER.createObjectNode().put("type", "roll").put("kind", "dice").put("actorId", "invigorator")
                    .put("expression", "2d6").put("source", "featureAction:card:Invigoration:restore");
            ws.sendText(input.toString(), true).join();
            JsonNode roll = inbox.next("roll");
            java.util.function.IntFunction<ObjectNode> restore = used -> {
                ObjectNode request = k8Batch("invigorator", "inv-card", "Invigoration", "card", "trigger-restore-use", roll);
                request.withArray("operations").addObject().put("type", "restoreUse").put("source", "inv-card").put("holder", "limited")
                        .put("key", restoreKey).put("used", used).put("name", "Second Wind").put("actorName", "limited");
                request.putArray("reports").addObject().put("title", "Invigoration").putArray("lines").add("limited: restored one use of Second Wind");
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

    /**
     * The live (v2) Mass Disguise. v1's special card path refuses it; its batch marks the Stress and starts the countdown
     * in one transaction, saved with the campaign as v1's special card journal saved it, and Night Terror's batch clears the Fear.
     */
    @Test
    void v2MassDisguiseAndNightTerrorCommitTheCountdownAndFearThroughTheBatch() throws Exception {
        compendiumDir = catalogs;
        var actor = Campaign.Actor.builder().id("special-v2").name("Ana").ownerId(playerId()).build();
        campaign.getActors().add(actor);
        ObjectNode sheet = witchHostSheet();
        var cards = sheet.putArray("loadout");
        for (JsonNode card : LiveCatalogs.read(compendiumDir, "domain-cards").path("entries"))
            if (List.of("Mass Disguise", "Night Terror").contains(card.path("name").asText()))
                cards.add(((ObjectNode) card.deepCopy()).put("instanceId", "Mass Disguise".equals(card.path("name").asText()) ? "c1" : "c2"));
        store.saveSheet(campaign.getId(), actor.getId(), sheet.toString());
        campaign.setFear(3);
        store.save(campaign);
        String cookie = cookie();
        ObjectNode legacy = MAPPER.createObjectNode().put("actorId", actor.getId()).put("key", "card:Mass Disguise").put("actionId", "use");
        var refused = featureHttp(cookie, legacy);
        assertEquals(400, refused.statusCode());
        assertTrue(refused.body().contains("automation v2"), refused.body());

        int stress = sheet.path("stress").path("on").asInt();
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", actor.getId()).put("rule", "action-use");
        request.putObject("source").put("key", "c1").put("name", "Mass Disguise");
        request.putObject("sources").putObject("c1").putNull("expected").put("kind", "card").put("name", "Mass Disguise");
        var operations = request.putArray("operations");
        operations.addObject().put("type", "spend").put("amount", 1).put("before", stress).put("after", stress + 1)
                .putObject("resource").putObject("resource").put("actor", actor.getId()).put("track", "stress");
        operations.addObject().put("type", "startCountdown").put("source", "c1").put("name", "Mass Disguise — Ana").put("start", 8);
        request.putArray("reports").addObject().put("title", "Mass Disguise").putArray("lines").add("spent 1 Stress");
        var committed = automationBatchHttp(cookie, request);
        assertEquals(200, committed.statusCode(), committed.body());
        assertEquals("Mass Disguise — Ana", campaign.getCountdowns().getLast().name());
        assertEquals(8, campaign.getCountdowns().getLast().value());
        Campaign reloaded = new CampaignStore(temp.resolve("campaigns")).load(campaign.getId());
        assertEquals(campaign.getCountdowns(), reloaded.getCountdowns());
        assertEquals(3, reloaded.getFear());
        assertEquals(stress + 1, MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId())).path("stress").path("on").asInt());

        // Night Terror: the dialog read 3 Fear, then another roll gave the GM 2 more before the player submitted. The one request
        // steals 2 from the live pool, pays the use and has the host post one roll that reads the Fear it left.
        ObjectNode terror = MAPPER.createObjectNode().put("version", 1).put("actorId", actor.getId()).put("rule", "action-use");
        terror.putObject("source").put("key", "c2").put("name", "Night Terror");
        terror.putObject("sources").putObject("c2").putNull("expected").put("kind", "card").put("name", "Night Terror");
        var terrorOps = terror.putArray("operations");
        terrorOps.addObject().put("type", "use").put("source", "c2").put("counter", "source").put("used", 1).put("max", 1).put("per", "longRest");
        terrorOps.addObject().put("type", "changeFear").put("operation", "clear").put("requested", 2).put("before", 3).put("after", 1);
        terrorOps.addObject().put("type", "hostRoll").put("source", "c2").put("label", "Night Terror damage").put("count", 2).put("sides", 6)
                .put("damage", "physical")
                .put("consequence", "Stole and discarded 2 GM Fear (remaining: {fear}). Damage to each Horrified target: {result}.");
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
        assertEquals("Night Terror damage", posted.path("label").asText());
        assertEquals("Stole and discarded 2 GM Fear (remaining: 3). Damage to each Horrified target: " + posted.path("total").asInt() + ".",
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

    private ObjectNode copycatTable(JsonNode copycatCard) throws Exception {
        ObjectNode own = (ObjectNode) MAPPER.readTree("""
                {"level":9,"hope":{"on":6,"slots":6},"hp":{"on":0,"slots":6},"stress":{"on":0,"slots":6},
                "traits":[{"name":"Presence","mod":2,"spellcast":true}],"effects":[],"resources":{},"usage":{},"loadout":[],"vault":[]}
                """);
        ObjectNode row = (ObjectNode) copycatCard.deepCopy();
        row.put("instanceId", "copycat-1");
        own.withArray("loadout").add(row);
        ObjectNode lender = own.deepCopy();
        lender.putArray("loadout").addObject().put("name", "Flight").put("instanceId", "flight-1");
        for (String id : List.of("copycat", "source"))
            campaign.getActors().add(Campaign.Actor.builder().id(id).name(id.equals("source") ? "Lena" : id).ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "copycat", own.toString());
        store.saveSheet(campaign.getId(), "source", lender.toString());
        return lender;
    }

    /** What playing a borrowed v2 Flight leaves on the borrower's sheet: saved state under its source key, an effect and a pool value. */
    private void playBorrowedFlight(String actorId) throws Exception {
        ObjectNode sheet = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), actorId));
        ObjectNode state = sheet.withObject("/automationState");
        state.put("version", 1);
        ObjectNode sources = state.withObject("/sources");
        sources.putObject("copycat-1/borrowed").<ObjectNode>set("source", MAPPER.createObjectNode().put("kind", "borrowed").put("name", "Flight"))
                .putObject("counters").putObject("flight").put("used", 1).put("per", "rest");
        sources.putObject("copycat-1/borrowed/spell:Lift").<ObjectNode>set("source", MAPPER.createObjectNode().put("kind", "spell").put("name", "Lift"));
        // Another character's record that merely shares the prefix characters is not the borrowed card's.
        sources.putObject("copycat-10/borrowed").<ObjectNode>set("source", MAPPER.createObjectNode().put("kind", "borrowed").put("name", "Other"));
        sheet.withArray("effects").addObject().put("id", "flying-1").put("name", "Copycat/Flight: Flying").put("kind", "buff").put("until", "rest")
                .put("source", "Flight").put("sourceActorId", actorId).put("sourceKey", "copycat-1/borrowed").putObject("params");
        sheet.withArray("effects").addObject().put("id", "own-1").put("name", "Own effect").put("kind", "buff").put("until", "rest")
                .put("source", "Copycat").put("sourceActorId", actorId).put("sourceKey", "copycat-1").putObject("params");
        sheet.withObject("/resources").put("Copycat/Flight/flight", 2);
        store.saveSheet(campaign.getId(), actorId, sheet.toString());
    }

    private void assertBorrowedFlightEnded(JsonNode sheet) {
        assertFalse(sheet.path("loadout").get(0).has("borrowedCard"));
        assertFalse(sheet.path("automationState").path("sources").has("copycat-1/borrowed"));
        assertFalse(sheet.path("automationState").path("sources").has("copycat-1/borrowed/spell:Lift"));
        assertTrue(sheet.path("automationState").path("sources").has("copycat-10/borrowed"), "another character's record stays");
        assertEquals(List.of("own-1"), java.util.stream.StreamSupport.stream(sheet.path("effects").spliterator(), false)
                .map(effect -> effect.path("id").asText()).toList());
        assertFalse(sheet.path("resources").has("Copycat/Flight/flight"));
    }

    /**
     * The live (v2) Copycat borrows through the automation batch the browser builds (the fixture the browser test pins),
     * leaving the sheet v1's host action left (Hope, the spent use, the copied card), and ends the card like v1.
     */
    @Test
    void aV2CopycatBorrowsThroughTheBatchLikeV1AndTheVaultingClearsItsV2State() throws Exception {
        compendiumDir = LIVE;
        JsonNode copycatCard = java.util.stream.StreamSupport.stream(LiveCatalogs.read(LIVE, "domain-cards")
                .path("entries").spliterator(), false).filter(entry -> "Copycat".equals(entry.path("name").asText())).findFirst().orElseThrow();
        assertTrue(copycatCard.path("automation").has("rules"), "Copycat is v2 in the live catalog");
        ObjectNode lender = copycatTable(copycatCard);
        String cookie = cookie();
        JsonNode hydrated = MAPPER.readTree(http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/copycat"))
                .header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString()).body()).path("sheet");
        String fixture = Files.readString(Path.of("src/test/resources/daggerheart/automation-v2/j3-copycat-batch.json"))
                .replace("ACTOR", "copycat").replace("LENDER", "source").replace("ROW", "copycat-1");
        ObjectNode request = (ObjectNode) MAPPER.readTree(fixture).path("request");
        JsonNode record = hydrated.path("automationState").path("sources").path("copycat-1");
        ((ObjectNode) request.path("sources").path("copycat-1")).set("expected", record.isMissingNode() ? MAPPER.nullNode() : record);

        // Refused before anything changes: a lender that vaulted the card, itself, Copycat, a disabled actor, another level.
        ObjectNode forged = request.deepCopy();
        ((ObjectNode) forged.path("operations").get(0)).put("actor", "copycat");
        assertEquals(400, automationBatchHttp(cookie, forged).statusCode());
        forged = request.deepCopy();
        ((ObjectNode) forged.path("operations").get(0)).put("card", "Copycat");
        assertEquals(400, automationBatchHttp(cookie, forged).statusCode());
        forged = request.deepCopy();
        ((ObjectNode) forged.path("operations").get(0)).put("level", 4);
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
        // The outcome v1's host action leaves (aV1Copycat... above): 6 - ceil(3 / 2) Hope, the use spent, the catalog's Flight copied.
        assertEquals(4, saved.path("hope").path("on").asInt());
        assertEquals(1, saved.path("automationState").path("sources").path("copycat-1").path("counters").path("source").path("used").asInt());
        JsonNode borrowed = saved.path("loadout").get(0).path("borrowedCard");
        assertEquals("source", borrowed.path("sourceActorId").asText());
        assertEquals("Lena", borrowed.path("sourceActorName").asText());
        assertEquals("Flight", borrowed.path("card").path("name").asText());
        assertTrue(borrowed.path("card").path("automation").has("rules"));
        assertTrue(saved.path("compendiumRevision").asLong() > hydrated.path("compendiumRevision").asLong(0));
        assertTrue(dmMessages.stream().anyMatch(message -> message.path("text").asText().contains("Copied Flight from Lena")));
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
                "the Copycat's own use stays spent");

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

    private ObjectNode guardianSheet(int level) throws Exception {
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.put("className", "Guardian").put("subclass", "Vengeance").put("level", level);
        sheet.putArray("effects");
        var features = sheet.putArray("features");
        for (JsonNode entry : LiveCatalogs.read(compendiumDir, "classes").path("entries")) {
            if ("guardian".equals(entry.path("id").asText()) || entry.path("id").asText().startsWith("guardian-vengeance-")) {
                for (JsonNode feature : entry.path("features")) {
                    ObjectNode learned = feature.deepCopy();
                    learned.put("source", "class".equals(entry.path("kind").asText()) ? "Class feature - Guardian"
                            : "Subclass " + entry.path("stage").asText() + " - Vengeance");
                    features.add(learned);
                }
            }
        }
        return sheet;
    }

    /**
     * The die effect the live v2 Prayer Dice roll applies for one kept die, as its applyEffect operation carries it: the
     * definition without bindings, its name and rule labels and descriptions filled from them (runtime.ts fillBoundTexts).
     */
    private static ObjectNode prayerDie(ObjectNode sheet, int n, int value) {
        ObjectNode effect = liveV2EffectInstance(sheet, "Prayer Dice", "Prayer Dice", "unused");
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
     * The live Seraph class entry is v2. Rolling Prayer Dice commits its session use and one die effect per kept die through the
     * batch (a second roll in the session is refused); the Seraph spends a die on an ally's roll through the die's own after-roll rule
     * (audience any), which adds its face to the roll and ends only that die (removeEffect self); another die is spent for Hope through
     * the die's own action; a new session ends the dice and resets the use, as v1. The v1 /api/feature test above stays pinned to v1.
     */
    @Test
    void liveV2PrayerDiceRollSpendOnAnAllysRollHopeAndSessionEnd() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("seraph").name("Seraph").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId(playerId()).build());
        ObjectNode sheet = seraphSheet("Divine Wielder");
        rd3SetInstance(sheet, "features", "Prayer Dice", "prayer");
        sheet.putObject("hope").put("slots", 6).put("on", 3);
        store.saveSheet(campaign.getId(), "seraph", sheet.toString());
        store.saveSheet(campaign.getId(), "ally", communitySheet("Seaborne").toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            ObjectNode roll = prayerBatch("action-roll", "prayer", "feature", "Prayer Dice");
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
                rolledDice.withArray("dice").addObject().put("face", die[1]).put("sides", 4).put("kept", true).put("source", "Prayer Dice").put("pool", "dice");
            for (int[] die : dice) {
                ObjectNode apply = roll.withArray("operations").addObject().put("type", "applyEffect").put("holder", "seraph")
                        .put("id", "die-" + die[0]).put("source", "prayer");
                apply.set("effect", prayerDie(sheet, die[0], die[1]));
                apply.putObject("params").put("n", die[0]).put("value", die[1]);
            }
            var rolled = automationBatchHttp(cookie, roll);
            assertEquals(200, rolled.statusCode(), rolled.body());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "seraph"));
            assertEquals(List.of("Prayer Dice 1 (4)", "Prayer Dice 2 (2)"),
                    java.util.stream.StreamSupport.stream(saved.path("effects").spliterator(), false).map(e -> e.path("name").asText()).toList());
            assertEquals("session", saved.path("effects").path(0).path("until").asText());
            assertEquals("Prayer Dice", saved.path("effects").path(0).path("source").asText());
            assertEquals(4, saved.path("effects").path(0).path("params").path("value").asInt());
            assertEquals(1, saved.path("automationState").path("sources").path("prayer").path("counters").path("source").path("used").asInt());
            // The pool rolls once per session (v1: uses {max: 1, per: session}).
            ObjectNode again = prayerBatch("action-roll", "prayer", "feature", "Prayer Dice");
            again.withArray("operations").addObject().put("type", "use").put("source", "prayer").put("counter", "source")
                    .put("used", 2).put("max", 1).put("per", "session");
            assertEquals(409, automationBatchHttp(cookie, again).statusCode());

            // The ally rolls; the Seraph spends die 1 on it (v1: the die's trigger adds 4 and ends that die only).
            ws.sendText("{\"type\":\"roll\",\"expression\":\"1d1\",\"actorId\":\"ally\"}", true).join();
            JsonNode allyRoll = inbox.next("roll");
            ObjectNode spend = prayerBatch("trigger-spend", "effect:die-1", "effect", "Prayer Dice 1 (4)");
            spend.withArray("operations").addObject().put("type", "removeEffect").put("holder", "seraph").put("id", "die-1")
                    .put("key", "Prayer Dice").put("reason", "removed");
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
            ObjectNode forged = prayerBatch("trigger-spend", "effect:die-2", "effect", "Prayer Dice 2 (2)");
            forged.withArray("operations").addObject().put("type", "dualityDice").put("source", "effect:die-2").put("operation", "reroll").put("die", "hope");
            forged.set("roll", reference.deepCopy());
            assertTrue(automationBatchHttp(cookie, forged).statusCode() >= 400);

            // Die 2 is spent for Hope through its own action (v1: gain the face, capped by the Hope slots, and end the die).
            ObjectNode hope = prayerBatch("action-hope", "effect:die-2", "effect", "Prayer Dice 2 (2)");
            hope.withArray("operations").addObject().put("type", "removeEffect").put("holder", "seraph").put("id", "die-2")
                    .put("key", "Prayer Dice").put("reason", "removed");
            ObjectNode change = hope.withArray("operations").addObject().put("type", "change");
            change.putObject("resource").putObject("resource").put("actor", "seraph").put("track", "hope");
            change.put("operation", "gain").put("requested", 2).put("amount", 2).put("before", 3).put("after", 5);
            var gained = automationBatchHttp(cookie, hope);
            assertEquals(200, gained.statusCode(), gained.body());
            saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "seraph"));
            assertEquals(5, saved.path("hope").path("on").asInt());
            assertEquals(0, saved.path("effects").size());

            // A new session ends held dice (duration session) and resets the session use, as v1.
            ObjectNode held = (ObjectNode) saved.deepCopy();
            ObjectNode die = prayerDie(sheet, 1, 3);
            die.set("until", die.remove("duration"));
            die.put("id", "die-3").put("source", "Prayer Dice").put("sourceKey", "prayer").put("sourceActorId", "seraph");
            die.putObject("params").put("n", 1).put("value", 3);
            held.withArray("effects").add(die);
            store.saveSheet(campaign.getId(), "seraph", held.toString());
            assertNull(server.newSession());
            saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "seraph"));
            assertEquals(0, saved.path("effects").size());
            assertFalse(saved.path("automationState").path("sources").path("prayer").path("counters").has("source"));
        } finally { ws.abort(); }
    }

    /** The live v2 Fane of the Wilds: a critical Sage spellcast gains a token (a claim, once per roll). */
    @Test
    void v2FaneGainsATokenOncePerCriticalSpellcastRoll() throws Exception {
        ObjectNode sheet = sageArcanaSheet("Fane of the Wilds");
        for (String list : List.of("loadout", "vault")) rd3SetInstance(sheet, list, "Fane of the Wilds", "fane");
        sheet.withObject("/resources").put("fane", 0);
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Sage").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "reward-actor", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            JsonNode roll = rd3Roll(ws, inbox, "reward-actor", "action,spellcast,card:Vicious Entangle", "equal");
            ObjectNode claim = rd3Batch("reward-actor", "trigger-crit", "fane", "card", "Fane of the Wilds", roll);
            rd3Pool(claim, "fane", "reward-actor", "fane", 0, 1);
            var response = automationBatchHttp(cookie, claim);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("resources").path("fane").asInt());
            assertTrue(automationBatchHttp(cookie, claim).statusCode() >= 400, "one claim per roll");
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("resources").path("fane").asInt());
        } finally { ws.abort(); }
    }

    /** The live v2 effect named {@code key} that a rule of {@code sheet}'s feature {@code featureName} applies, as a held instance. */
    private static ObjectNode liveV2EffectInstance(ObjectNode sheet, String featureName, String key, String id) {
        for (JsonNode feature : sheet.path("features")) {
            if (!featureName.equals(feature.path("name").asText())) continue;
            assertTrue(feature.path("automation").has("rules"), featureName + " ships as v2");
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
        throw new AssertionError("No live v2 effect " + key + " in " + featureName);
    }

    /**
     * The live Guardian is v2, so Unstoppable is a v2 effect instance whose after-roll rule trigger-advance
     * advances its counter state through the v2 batch, once per damage roll, and removes the effect on overflow; the scene end
     * removes it by its duration.
     */
    @Test
    void liveV2UnstoppableAdvancesOncePerDamageRollEndsOnOverflowAndSceneEnd() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("guardian").name("Guardian").ownerId(playerId()).build());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            for (int level : List.of(1, 5)) {
                ObjectNode sheet = guardianSheet(level);
                sheet.withArray("effects").add(liveV2EffectInstance(sheet, "Unstoppable", "Unstoppable", "unstoppable"));
                int max = level == 1 ? 4 : 6;
                ObjectNode record = sheet.putObject("automationState").put("version", 1).putObject("sources").putObject("effect:unstoppable");
                record.putObject("source").put("kind", "effect").put("name", "Unstoppable");
                record.putObject("state").put("counter", max - 1);
                store.saveSheet(campaign.getId(), "guardian", sheet.toString());
                for (int value = max; value <= max + 1; value++) {
                    ws.sendText("""
                            {"type":"roll","expression":"1d6","source":"damage","actorId":"guardian","label":"Damage"}
                            """, true).join();
                    JsonNode roll = inbox.next("roll");
                    JsonNode before = MAPPER.readTree(store.loadSheet(campaign.getId(), "guardian"));
                    ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "guardian").put("rule", "trigger-advance")
                            .put("label", "Unstoppable: dealt HP - increase die");
                    request.putObject("source").put("key", "effect:unstoppable").put("name", "Unstoppable");
                    ObjectNode snapshot = request.putObject("sources").putObject("effect:unstoppable").put("kind", "effect").put("name", "Unstoppable");
                    snapshot.set("expected", before.path("automationState").path("sources").path("effect:unstoppable").deepCopy());
                    ArrayNode operations = request.putArray("operations");
                    if (value <= max) operations.addObject().put("type", "setState").put("source", "effect:unstoppable").put("state", "counter").put("value", value);
                    else operations.addObject().put("type", "removeEffect").put("holder", "guardian").put("id", "unstoppable")
                            .put("key", "Unstoppable").put("reason", "removed");
                    ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
                    reference.set("rolls", roll.path("rolls").deepCopy());
                    reference.set("total", roll.path("total").deepCopy());
                    var applied = automationBatchHttp(cookie, request);
                    assertEquals(200, applied.statusCode(), applied.body());
                    JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "guardian"));
                    if (value <= max) assertEquals(value, saved.path("automationState").path("sources").path("effect:unstoppable").path("state").path("counter").asInt());
                    else assertEquals(0, saved.path("effects").size());
                    // A second advance for the same roll (v1: refused with 400) changes nothing: a claimed roll, or an ended effect.
                    var duplicate = automationBatchHttp(cookie, request);
                    assertEquals(value <= max ? 409 : 400, duplicate.statusCode(), duplicate.body());
                    assertEquals(saved, MAPPER.readTree(store.loadSheet(campaign.getId(), "guardian")));
                }
            }
            ObjectNode sheet = guardianSheet(5);
            sheet.withArray("effects").add(liveV2EffectInstance(sheet, "Unstoppable", "Unstoppable", "unstoppable"));
            store.saveSheet(campaign.getId(), "guardian", sheet.toString());
            server.endScene();
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "guardian")).path("effects").size());
        } finally { ws.abort(); }
    }

    /**
     * G2a end to end: the converted Nemesis (shared fixture, asserted against convert-v1.ts by g2a-entries-parity.test.ts) swaps a
     * posted attack through the automation batch exactly as the v1 trigger does, persists and broadcasts the roll, rejects a stale
     * or repeated change, and is never read as v1 by the feature endpoint.
     */
    @Test
    void v2NemesisSwapsAPostedAttackThroughTheAutomationBatchLikeV1() throws Exception {
        JsonNode fixture = MAPPER.readTree(Path.of("src/test/resources/daggerheart/automation-v2/posted-roll-parity.json").toFile())
                .path("nemesis");
        campaign.getActors().add(Campaign.Actor.builder().id("guardian").name("Guardian").ownerId(playerId()).build());
        ObjectNode sheet = guardianSheet(10);
        sheet.putArray("features").addObject().put("instanceId", "nemesis").put("name", "Nemesis")
                .set("automation", fixture.path("automation").deepCopy());
        sheet.putArray("effects").addObject().put("id", "prioritized").put("key", "Prioritized").put("name", "Prioritized")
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
            ObjectNode v1 = (ObjectNode) roll.deepCopy();
            PostedRollEdits.swapDuality(v1, new ArrayList<>());

            ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "guardian")
                    .put("rule", fixture.path("batch").path("rule").asText()).put("label", "Nemesis: swap Hope and Fear");
            request.putObject("source").put("key", "nemesis").put("name", "Nemesis");
            request.putObject("sources").putObject("nemesis").putNull("expected").put("kind", "feature").put("name", "Nemesis");
            request.set("operations", fixture.path("batch").path("operations").deepCopy());
            ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            reference.set("rolls", roll.path("rolls").deepCopy());
            reference.set("total", roll.path("total").deepCopy());

            compendiumDir = null;

            ObjectNode v1Request = MAPPER.createObjectNode().put("actorId", "guardian").put("key", "feat:Nemesis").put("actionId", "swap");
            v1Request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            var v1Response = featureHttp(cookie, v1Request);
            assertEquals(400, v1Response.statusCode());
            assertTrue(v1Response.body().contains("uses automation v2"), v1Response.body());

            var response = automationBatchHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            JsonNode update = inbox.next("rollUpdate");
            for (String field : List.of("rolls", "total", "outcome", "breakdown", "expression"))
                assertEquals(v1.path(field), update.path(field), field);
            JsonNode savedRoll = store.historyTail(campaign.getId(), 50).stream()
                    .filter(entry -> entry.path("id").asLong() == update.path("id").asLong()
                            && entry.path("ts").asLong() == update.path("ts").asLong()).findFirst().orElseThrow();
            assertEquals(update.path("rolls"), savedRoll.path("rolls"));
            assertTrue(dmMessages.stream().anyMatch(message -> message.path("text").asText().contains("Swapped the original Hope and Fear dice")));

            var stale = automationBatchHttp(cookie, request);
            assertEquals(409, stale.statusCode(), stale.body());
            assertEquals(update.path("rolls"), store.historyTail(campaign.getId(), 50).stream()
                    .filter(entry -> entry.path("id").asLong() == update.path("id").asLong()).findFirst().orElseThrow().path("rolls"));

            ObjectNode other = (ObjectNode) request.deepCopy();
            ((ObjectNode) other.path("roll")).set("rolls", update.path("rolls").deepCopy());
            ((ObjectNode) other.path("operations").get(0)).put("operation", "reroll").put("die", "hope");
            // G2b: the rule already claimed this roll, which the host checks before the operations (AutomationBatchPostedRollTest
            // covers the rejection of a change the rule does not make).
            var claimed = automationBatchHttp(cookie, other);
            assertEquals(409, claimed.statusCode());
            assertTrue(claimed.body().contains("already used on that roll"), claimed.body());
            // F1: a run without a report of its own (reports: []) still shows the host's lines about the roll it changed. G2b: the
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
                    .filter(message -> message.path("text").asText().contains("Swapped the original Hope and Fear dice")).count();
            long before = swaps.getAsLong();
            var quiet = automationBatchHttp(cookie, silent);
            assertEquals(200, quiet.statusCode(), quiet.body());
            assertEquals(before + 1, swaps.getAsLong());
            String lastAction = dmMessages.stream().filter(message -> message.path("text").asText().startsWith("ACTION USED"))
                    .reduce((first, second) -> second).orElseThrow().path("text").asText();
            assertTrue(lastAction.startsWith("ACTION USED\nNemesis: swap Hope and Fear\n") && lastAction.contains("Swapped"), lastAction);
        } finally { ws.abort(); }
    }

    @Test
    void liveV2RallyGivesEveryCharacterWithASheetTheBardsDie() throws Exception {
        // The live Bard class is v2 (Rally: v1 target allActors, every character with a saved sheet without a prompt; the v1
        // test below is pinned to the v1 catalog). The batch gives the bard and the offline ally the bard's d8 Rally Die until the
        // session ends; the unsaved character and the NPC token are not characters with a sheet.
        campaign.getPlayers().add(Campaign.Player.builder().id("offline").name("Offline").build());
        campaign.getActors().add(Campaign.Actor.builder().id("bard").name("Bard").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("offline").build());
        campaign.getActors().add(Campaign.Actor.builder().id("unsaved").name("Unsaved").ownerId("offline").build());
        campaign.getActors().add(Campaign.Actor.builder().id("npc").name("NPC").build());
        store.saveSheet(campaign.getId(), "ally", communitySheet("Seaborne").toString());
        ObjectNode bard = bardSheet("Troubadour");
        ObjectNode rally = null;
        for (JsonNode feature : bard.path("features")) if ("Rally".equals(feature.path("name").asText())) rally = (ObjectNode) feature;
        assertNotNull(rally);
        assertTrue(rally.path("automation").has("rules"), "the live Rally ships as v2");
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
            ObjectNode request = k8Batch("bard", "rally", "Rally", "feature", "action-use", null);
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
            // Once per session, as v1.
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
     * The live v2 path of Beastbound's "Build on companion success" (the catalog entry is v2 since J2). The batch the
     * browser runtime builds for the after-roll rule (pinned by j2-companion-parity.test.ts) commits through the batch endpoint on
     * a posted companion command roll, persists the advantage effect, and a second claim of the same roll is refused.
     */
    @Test
    void liveV2BuildOnCompanionSuccessPersistsTheAdvantageOnceForAPostedCompanionRoll() throws Exception {
        JsonNode fixture = MAPPER.readTree(Path.of("src/test/resources/daggerheart/automation-v2/j2-companion-trigger.json").toFile());
        campaign.getActors().add(Campaign.Actor.builder().id("beast-actor").name("Ranger").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "beast-actor", fixture.path("start").toString());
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
            ObjectNode request = (ObjectNode) MAPPER.readTree(fixture.path("request").toString().replace("ACTOR", "beast-actor"));
            ((ObjectNode) request.path("roll")).put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            var committed = automationBatchHttp(cookie, request);
            assertEquals(200, committed.statusCode(), committed.body());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "beast-actor"));
            assertEquals(1, saved.path("effects").size());
            assertEquals("Build on companion success", saved.path("effects").path(0).path("name").asText());
            var repeated = automationBatchHttp(cookie, request);
            assertEquals(409, repeated.statusCode(), repeated.body());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "beast-actor")).path("effects").size());
        } finally { ws.abort(); }
    }

    /**
     * Released Superior Alconite Crystal as v2: its expendOn is an automatic after-roll rule of the item (option-crystal-expend)
     * that the roll owner runs on a roll carrying its option tag and commits as a batch naming the roll; v1's host expend on the posted roll
     * no longer runs for the v2 source.
     */
    @Test
    void v2SuperiorAlconiteExpendsItsChargeThroughTheAfterRollBatch() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("caster").name("Caster").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        ObjectNode crystal = (ObjectNode) deathEntry("items.json", "Superior Alconite Crystal");
        assertTrue(crystal.path("automation").has("rules"), "the live crystal is v2");
        sheet.putArray("inventory").addObject().put("name", crystal.path("name").asText()).put("type", "gear").put("qty", 1)
                .put("instanceId", "crystal").set("automation", crystal.path("automation").deepCopy());
        sheet.putObject("resources").put("superior_alconite", 1);
        sheet.putArray("effects");
        store.saveSheet(campaign.getId(), "caster", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            ObjectNode msg = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality").put("expression", "2d12+1d4")
                    .put("source", "action,spellcast,trait:Knowledge,option:item:Superior Alconite Crystal:crystal").put("actorId", "caster");
            var parts = msg.putArray("contributions");
            parts.addObject().put("label", "Hope die").put("expression", "1d12");
            parts.addObject().put("label", "Fear die").put("expression", "1d12");
            parts.addObject().put("label", "Superior Alconite Crystal").put("expression", "1d4");
            diceSeed(seedFor(random -> { random.nextInt(12); random.nextInt(12); return random.nextInt(4) == 3; }));
            ws.sendText(msg.toString(), true).join();
            JsonNode roll = inbox.next("roll");
            // The host no longer expends a v2 source's charge on its own.
            assertFalse(roll.has("featureRoll"), roll.toString());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "caster")).path("resources").path("superior_alconite").asInt());
            ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "caster")
                    .put("rule", "option-crystal-expend").put("label", "Superior Alconite Crystal");
            request.putObject("source").put("key", "crystal").put("name", "Superior Alconite Crystal");
            request.putObject("sources").putObject("crystal").putNull("expected").put("kind", "item").put("name", "Superior Alconite Crystal");
            ObjectNode change = request.putArray("operations").addObject().put("type", "change");
            change.putObject("resource").putObject("resource").put("actor", "caster").put("pool", "superior_alconite");
            change.put("operation", "set").put("requested", 0).put("amount", 1).put("before", 1).put("after", 0);
            ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            reference.set("rolls", roll.path("rolls").deepCopy());
            reference.set("total", roll.path("total").deepCopy());
            var response = automationBatchHttp(cookie, request);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "caster")).path("resources").path("superior_alconite").asInt());
            // A stale second commit (the charge is already spent) changes nothing.
            assertEquals(409, automationBatchHttp(cookie, request).statusCode());
        } finally { ws.abort(); }
    }

    @Test
    void v2InvigoratingGainsFocusOnceThroughTheAfterRollBatch() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("martial").name("Martial Artist").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.putObject("resources").put("focus", 5);
        var features = sheet.putArray("features");
        for (JsonNode entry : LiveCatalogs.read(compendiumDir, "classes").path("entries"))
            if ("brawler-martial-artist-foundation".equals(entry.path("id").asText()))
                for (JsonNode feature : entry.path("features")) {
                    // Focus (a separate feature of the subclass) declares the pool Stance Fighter binds.
                    if ("Stance Fighter".equals(feature.path("name").asText()))
                        assertTrue(feature.path("automation").has("rules"), "the live Stance Fighter is v2");
                    String name = feature.path("name").asText();
                    ObjectNode row = features.addObject().put("name", name).put("source", "Subclass foundation")
                            .put("text", "").put("instanceId", "Stance Fighter".equals(name) ? "stance-fighter" : "f" + features.size());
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
                    .put("rule", "trigger-invigorating").put("label", "Invigorating: successful attack");
            request.putObject("source").put("key", "stance-fighter").put("name", "Stance Fighter");
            request.putObject("sources").putObject("stance-fighter").putNull("expected").put("kind", "feature").put("name", "Stance Fighter");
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
}
