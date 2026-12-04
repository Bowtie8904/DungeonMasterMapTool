package dmmt.online;

import dmmt.online.automation.TestTexts;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Claims of the benefits that features offer other characters in chat. */
class OnlineServerFeatureClaimsTest extends OnlineServerTestBase {
    /** The caster's Vital Ward batch of rule {@code kind} (the circle, replacing the previous one) inviting allies into it. */
    private ObjectNode wardCast(JsonNode card, String kind, String id, String previous) {
        ObjectNode request = inviting(v2ClaimBatch("ward", "ward-card", "Vital Ward", "card", "action-" + kind), "Vital Ward", "ward-card", "action-" + kind);
        if (previous != null)
            request.withArray("operations").addObject().put("type", "removeEffect").put("holder", "ward").put("id", previous)
                    .put("key", "Vital Ward").put("reason", "replaced");
        request.withArray("operations").addObject().put("type", "applyEffect").put("holder", "ward").put("id", id).put("source", "ward-card")
                .<ObjectNode>set("effect", appliedEffect(card, "action-" + kind).deepCopy()).putObject("params");
        return request;
    }

    private static ObjectNode wardClaim(JsonNode card, JsonNode message, String kind, String id) {
        String source = "claim:ward:ward-card", rule = "action-" + kind + "-claim-enter";
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "ward-ally").put("rule", rule).put("label", "Enter Vital Ward");
        request.putObject("source").put("key", source).put("name", "Vital Ward");
        request.putObject("sources").putObject(source).putNull("expected").put("kind", "card").put("name", "Vital Ward");
        request.putArray("operations").addObject().put("type", "applyEffect").put("holder", "ward-ally").put("id", id).put("source", source)
                .<ObjectNode>set("effect", appliedEffect(card, rule).deepCopy()).putObject("params");
        request.putArray("reports").addObject().put("title", "Enter Vital Ward").putArray("lines").add("gained Vital Ward benefits");
        request.putObject("claim").put("benefit", rule).putObject("message").put("id", message.path("id").asLong()).put("ts", message.path("ts").asLong());
        return request;
    }

    @Test
    void liveV2VitalWardClaimsAreBoundToOneCircleAndExpireOnRecastOrSourceRemoval() throws Exception {
        // The live Vital Ward is v2 (the v1 test above is pinned to the v1 catalog): the same circle-bound claims.
        String ally = allyCookie("ward-player");
        campaign.getActors().add(Campaign.Actor.builder().id("ward").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ward-ally").name("Ally").ownerId("ward-player").build());
        ObjectNode caster = bloodSheet("vital-ward");
        ObjectNode card = null;
        for (JsonNode row : caster.path("loadout")) if ("Vital Ward".equals(row.path("name").asText())) card = (ObjectNode) row;
        assertNotNull(card);
        assertTrue(card.path("automation").has("rules"), "the live Vital Ward ships as v2");
        card.put("instanceId", "ward-card");
        store.saveSheet(campaign.getId(), "ward", caster.toString());
        store.saveSheet(campaign.getId(), "ward-ally", bloodSheet().toString());
        String cookie = cookie();
        var cast = automationBatchHttp(cookie, wardCast(card, "physical", "ward-1", null));
        assertEquals(200, cast.statusCode(), cast.body());
        JsonNode first = lastInvitation();
        assertEquals("ward-1", first.path("actionBenefits").path("sourceEffects").path("Vital Ward").asText());
        var entered = automationBatchHttp(ally, wardClaim(card, first, "physical", "benefit-1"));
        assertEquals(200, entered.statusCode(), entered.body());
        JsonNode buff = savedSheet("ward-ally").path("effects").get(0);
        assertNotNull(buff, "the claimed ward");
        assertEquals("ward-1", buff.path("sourceEffectId").asText());
        assertTrue(buff.path("automation").toString().contains("event.damage.type == \\\"physical\\\""), buff.toString());
        // Casting again (magic) ends the allies' wards of the first circle, and its invitation is refused.
        var recast = automationBatchHttp(cookie, wardCast(card, "magic", "ward-2", "ward-1"));
        assertEquals(200, recast.statusCode(), recast.body());
        assertTrue(savedSheet("ward-ally").path("effects").isEmpty());
        assertEquals(409, automationBatchHttp(ally, wardClaim(card, first, "physical", "benefit-2")).statusCode());
        JsonNode current = lastInvitation();
        var again = automationBatchHttp(ally, wardClaim(card, current, "magic", "benefit-3"));
        assertEquals(200, again.statusCode(), again.body());
        assertEquals("ward-2", savedSheet("ward-ally").path("effects").get(0).path("sourceEffectId").asText());
        // The caster's circle removed by a sheet save ends the ally's ward too.
        ObjectNode source = (ObjectNode) savedSheet("ward");
        source.putArray("effects");
        var saved = saveDeathSheet(cookie, "ward", source);
        assertEquals(200, saved.statusCode(), saved.body());
        assertTrue(savedSheet("ward-ally").path("effects").isEmpty());
    }

    /** A claim batch of the live Zone of Protection's join rule by {@code actor}, for the cast the invitation recorded. */
    private static ObjectNode zoneClaim(JsonNode card, JsonNode message, String actor, String id) {
        String source = "claim:zoner:zone-card", rule = "trigger-activate-claim-join";
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", actor).put("rule", rule).put("label", "Join Zone of Protection");
        request.putObject("source").put("key", source).put("name", "Zone of Protection");
        request.putObject("sources").putObject(source).putNull("expected").put("kind", "card").put("name", "Zone of Protection");
        request.putArray("operations").addObject().put("type", "applyEffect").put("holder", actor).put("id", id).put("source", source)
                .<ObjectNode>set("effect", appliedEffect(card, rule).deepCopy()).putObject("params");
        request.putArray("reports").addObject().put("title", "Join Zone of Protection").putArray("lines").add("gained Zone of Protection");
        request.putObject("claim").put("benefit", rule).putObject("message").put("id", message.path("id").asLong()).put("ts", message.path("ts").asLong());
        return request;
    }

    /**
     * The live Zone of Protection is v2 (the v1 test above is pinned to the v1 catalog). After its Spellcast success the cast's
     * batch spends the long-rest use, sets the caster's six remaining steps and applies the marker of the cast; an ally (and the
     * caster, as v1's allowSourceOwner) joins from the invitation, and the claimed zone binds the caster's steps through its mirror.
     * Each damage the ally's dialog reduced with it (by 7 minus the steps, v1's shared value 1 to 6) saves one step fewer, which the
     * host takes off the caster's pool; the sixth use ends the zone on every sheet and the caster's marker, as v1's did above 6.
     */
    @Test
    void liveV2ZoneOfProtectionClaimsSpendTheCastersStepsAndEndAfterSixUses() throws Exception {
        String ally = allyCookie("zone-player");
        campaign.getActors().add(Campaign.Actor.builder().id("zoner").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("protected").name("Ally").ownerId("zone-player").build());
        ObjectNode caster = bloodSheet("zone-of-protection");
        ObjectNode card = (ObjectNode) caster.path("loadout").path(0);
        assertTrue(card.path("automation").has("rules"), "the live Zone of Protection ships as v2");
        card.put("instanceId", "zone-card");
        store.saveSheet(campaign.getId(), "zoner", caster.toString());
        store.saveSheet(campaign.getId(), "protected", bloodSheet().toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            JsonNode roll = splendorRoll(ws, inbox, "zoner", "Zone of Protection", "2d12+30");
            ObjectNode cast = k8Batch("zoner", "zone-card", "Zone of Protection", "card", "trigger-activate", roll);
            inviting(cast, "Zone of Protection", "zone-card", "trigger-activate");
            sourceUse(cast, "zone-card", "longRest");
            ObjectNode steps = cast.withArray("operations").addObject().put("type", "change");
            steps.putObject("resource").putObject("resource").put("actor", "zoner").put("pool", "protection");
            steps.put("operation", "set").put("requested", 6).put("amount", 6).put("before", 0).put("after", 6);
            cast.withArray("operations").addObject().put("type", "applyEffect").put("holder", "zoner").put("id", "zone-marker")
                    .put("source", "zone-card").<ObjectNode>set("effect", appliedEffect(card, "trigger-activate").deepCopy()).putObject("params");
            cast.withArray("operations").addObject().put("type", "report").put("source", "zone-card")
                    .put("text", "Zone of Protection activated with Protection 1. Allies in the zone can join below.");
            var response = automationBatchHttp(cookie, cast);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(6, savedSheet("zoner").path("resources").path("protection").asInt());
            JsonNode invitation = lastInvitation();
            assertEquals("zone-marker", invitation.path("actionBenefits").path("sourceEffects").path("Zone of Protection source").asText());
            response = automationBatchHttp(ally, zoneClaim(card, invitation, "protected", "zone-1"));
            assertEquals(200, response.statusCode(), response.body());
            // The caster joins its own zone too (v1 allowSourceOwner).
            response = automationBatchHttp(cookie, zoneClaim(card, invitation, "zoner", "zone-2"));
            assertEquals(200, response.statusCode(), response.body());
            String mirror = dmmt.online.automation.PassiveStatFold.sourcePoolKey("zoner", "protection");
            for (int value = 1; value <= 6; value++) {
                ObjectNode before = (ObjectNode) savedSheet("protected");
                assertEquals(7 - value, before.path("resources").path(mirror).asInt(), "the shared value " + value);
                assertEquals("zone-marker", before.path("effects").path(0).path("sourceEffectId").asText());
                ObjectNode next = before.deepCopy();
                next.withObject("/resources").put(mirror, 6 - value);
                response = saveDeathSheet(ally, "protected", next);
                assertEquals(200, response.statusCode(), response.body());
                assertEquals(6 - value, savedSheet("zoner").path("resources").path("protection").asInt());
                // The caster's own zone reads the same steps.
                if (value < 6) assertEquals(6 - value, savedSheet("zoner").path("resources").path(mirror).asInt());
            }
            assertTrue(savedSheet("protected").path("effects").isEmpty());
            assertTrue(savedSheet("zoner").path("effects").isEmpty());
            // The spent use refuses a second cast until the long rest (v1's one use per long rest).
            assertEquals(409, automationBatchHttp(cookie, cast).statusCode());
        } finally { ws.abort(); }
    }

    /** The effect of the first applyEffect step of the live v2 rule {@code rule} of {@code card}. */
    private static JsonNode appliedEffect(JsonNode card, String rule) {
        for (JsonNode item : card.path("automation").path("rules"))
            if (rule.equals(item.path("id").asText()))
                for (JsonNode step : item.path("steps")) if ("applyEffect".equals(step.path("type").asText())) return step.path("effect");
        throw new AssertionError(rule);
    }

    /** The caster's Conjured Steeds batch: the Hope spent, the caster's own steed (the marker) and the report's claim limit. */
    private ObjectNode conjure(JsonNode card, String marker, int amount, int hopeBefore) {
        ObjectNode request = inviting(v2ClaimBatch("summoner", "steeds", "Conjured Steeds", "card", "action-conjure"), "Conjured Steeds",
                "steeds", "action-conjure");
        ((ObjectNode) request.path("reports").get(0).path("invite")).put("maxClaims", Math.max(0, amount - 1));
        ObjectNode spend = request.withArray("operations").addObject().put("type", "spend");
        spend.putObject("resource").putObject("resource").put("actor", "summoner").put("track", "hope");
        spend.put("amount", amount).put("before", hopeBefore).put("after", hopeBefore - amount);
        // The runtime replaces the caster's earlier steed (stacking replaceSource) with a removal of it.
        if (!marker.equals("steed-1"))
            request.withArray("operations").addObject().put("type", "removeEffect").put("holder", "summoner").put("id", "steed-1")
                    .put("key", "Conjured Steed").put("reason", "replaced");
        request.withArray("operations").addObject().put("type", "applyEffect").put("holder", "summoner").put("id", marker)
                .put("source", "steeds").<ObjectNode>set("effect", appliedEffect(card, "action-conjure").deepCopy()).putObject("params");
        return request;
    }

    /** A rider's claim batch of the live claim rule (the steed tied to the cast the invitation recorded). */
    private static ObjectNode ride(JsonNode card, JsonNode message, String rider, String id) {
        String source = "claim:summoner:steeds";
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", rider).put("rule", "action-conjure-claim-ride")
                .put("label", "Ride a conjured steed");
        request.putObject("source").put("key", source).put("name", "Conjured Steeds");
        request.putObject("sources").putObject(source).putNull("expected").put("kind", "card").put("name", "Conjured Steeds");
        request.putArray("operations").addObject().put("type", "applyEffect").put("holder", rider).put("id", id).put("source", source)
                .<ObjectNode>set("effect", appliedEffect(card, "action-conjure-claim-ride").deepCopy()).putObject("params");
        request.putArray("reports").addObject().put("title", "Ride a conjured steed").putArray("lines").add("gained Conjured Steed");
        request.putObject("claim").put("benefit", "action-conjure-claim-ride").putObject("message")
                .put("id", message.path("id").asLong()).put("ts", message.path("ts").asLong());
        return request;
    }

    @Test
    void liveV2ConjuredSteedsLimitsClaimsAndEndsThemWithTheCast() throws Exception {
        // The live Conjured Steeds is v2 (the v1 test above is pinned to the v1 catalog). As v1: 2 Hope conjure one steed for
        // an ally (the caster has its own), a second rider is refused, the caster cannot claim, and a claimed steed lasts with its cast.
        String first = allyCookie("first-rider"), second = allyCookie("second-rider");
        campaign.getActors().add(Campaign.Actor.builder().id("summoner").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("rider-one").name("First Rider").ownerId("first-rider").build());
        campaign.getActors().add(Campaign.Actor.builder().id("rider-two").name("Second Rider").ownerId("second-rider").build());
        ObjectNode caster = sageArcanaSheet("Conjured Steeds");
        ObjectNode card = (ObjectNode) caster.path("loadout").get(0);
        assertTrue(card.path("automation").has("rules"), "the live Conjured Steeds ships as v2");
        card.put("instanceId", "steeds");
        int hope = caster.path("hope").path("on").asInt();
        store.saveSheet(campaign.getId(), "summoner", caster.toString());
        store.saveSheet(campaign.getId(), "rider-one", sageArcanaSheet().toString());
        store.saveSheet(campaign.getId(), "rider-two", sageArcanaSheet().toString());
        String cookie = cookie();
        var cast = automationBatchHttp(cookie, conjure(card, "steed-1", 2, hope));
        assertEquals(200, cast.statusCode(), cast.body());
        JsonNode invitation = lastInvitation();
        JsonNode claims = invitation.path("actionBenefits");
        assertEquals(1, claims.path("maxClaims").asInt());
        assertTrue(claims.path("excludeSourceActor").asBoolean());
        assertEquals("steed-1", claims.path("sourceEffects").path("Conjured Steed").asText());
        assertEquals(hope - 2, savedSheet("summoner").path("hope").path("on").asInt());
        // The caster already has its steed (excludeSourceActor), as v1 refuses it.
        assertEquals(409, automationBatchHttp(cookie, ride(card, invitation, "summoner", "own")).statusCode());
        var claimed = automationBatchHttp(first, ride(card, invitation, "rider-one", "ride-1"));
        assertEquals(200, claimed.statusCode(), claimed.body());
        JsonNode steed = savedSheet("rider-one").path("effects").get(0);
        assertNotNull(steed, "the claimed steed");
        assertEquals("longRest", steed.path("until").asText());
        assertEquals("steed-1", steed.path("sourceEffectId").asText());
        assertEquals("summoner", steed.path("sourceActorId").asText());
        // One steed per Hope beyond the first: the second rider is refused, as v1's maxClaims.
        var refused = automationBatchHttp(second, ride(card, invitation, "rider-two", "ride-2"));
        assertEquals(409, refused.statusCode(), refused.body());
        assertEquals(0, savedSheet("rider-two").path("effects").size());
        // A new cast replaces the caster's steed: the first cast's claimed steed ends with it, and that invitation is spent.
        var recast = automationBatchHttp(cookie, conjure(card, "steed-2", 1, hope - 2));
        assertEquals(200, recast.statusCode(), recast.body());
        assertEquals(0, lastInvitation().path("actionBenefits").path("maxClaims").asInt());
        assertEquals(0, savedSheet("rider-one").path("effects").size());
        List<String> held = new ArrayList<>();
        for (JsonNode effect : savedSheet("summoner").path("effects")) held.add(effect.path("id").asText());
        assertEquals(List.of("steed-2"), held);
    }

    /**
     * The Juggernaut mastery is v2 in the live catalog. The host reads Pummeljoy's reward rule from it (the catalog row, not
     * a stored copy) and gives the same single claim as the v1 /api/roll-reward test, the client naming the applicable rule.
     */
    @Test
    void liveV2PummeljoyJoinsTheSingleClaimLikeV1() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Brawler").ownerId(playerId()).build());
        rewardSheet(2, 3);
        ObjectNode sheet = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        // The live catalog's Pummeljoy (v2), as the browser stores it on the row.
        ObjectNode feature = sheet.putArray("features").addObject().put("name", "Pummeljoy").put("instanceId", "feat-7");
        for (JsonNode entry : LiveCatalogs.read(LIVE, "classes").path("entries"))
            if ("brawler-juggernaut-mastery".equals(entry.path("id").asText()))
                for (JsonNode candidate : entry.path("features"))
                    if ("Pummeljoy".equals(candidate.path("name").asText())) feature.set("automation", candidate.path("automation").deepCopy());
        assertTrue(feature.path("automation").has("rules"), "the live Pummeljoy is v2");
        sheet.putArray("activeWeapons").addObject().put("name", "Brawler's Strike").put("range", "Melee");
        store.saveSheet(campaign.getId(), "reward-actor", sheet.toString());
        String cookie = cookie();
        ObjectNode roll = rewardRoll(5520, 7, 7);
        roll.put("source", "attack,action").put("weapon", "Brawler's Strike");
        store.replaceHistoryEntry(campaign.getId(), 5520, 1234, roll);
        assertEquals(400, rewardHttp(cookie, "reward-actor", roll, "feat-9", "critical-melee-reward").statusCode());
        var claimed = rewardHttp(cookie, "reward-actor", roll, "feat-7", "critical-melee-reward");
        assertEquals(200, claimed.statusCode(), claimed.body());
        JsonNode updated = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        assertEquals(4, updated.path("hope").path("on").asInt());
        assertEquals(1, updated.path("stress").path("on").asInt());
        assertEquals(400, rewardHttp(cookie, "reward-actor", roll, "feat-7", "critical-melee-reward").statusCode());
    }

    private ObjectNode warlockSheet(int level) throws Exception {
        ObjectNode sheet = communitySheet("Seaborne");
        sheet.put("className", "Warlock").put("subclass", "Pact Of The Wrathful").put("level", level);
        sheet.putArray("effects");
        sheet.withObject("/resources").put("favor", 12);
        var features = sheet.putArray("features");
        for (JsonNode entry : LiveCatalogs.read(compendiumDir, "classes").path("entries")) {
            if (!"warlock".equals(entry.path("id").asText()) && !entry.path("id").asText().startsWith("warlock-pact-")) continue;
            for (JsonNode feature : entry.path("features")) {
                ObjectNode learned = feature.deepCopy();
                learned.put("source", "class".equals(entry.path("kind").asText()) ? "Class feature - Warlock"
                        : "Subclass " + entry.path("stage").asText() + " - " + entry.path("name").asText());
                features.add(learned);
            }
        }
        sheet.putArray("activeWeapons").addObject().put("name", "Blade").put("slot", "Primary").put("range", "Melee");
        sheet.withArray("activeWeapons").addObject().put("name", "Dagger").put("slot", "Secondary").put("range", "Melee");
        return sheet;
    }

    /** The live (v2) Ethereal Visage as a batch of its alternative reward rule on a roll in chat. */
    private ObjectNode visageBatch(String actorId, JsonNode roll, int fearBefore) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", actorId)
                .put("rule", "hope-reward-fear").put("label", "Remove 1 Fear instead");
        request.putObject("source").put("key", "visage").put("name", "Ethereal Visage");
        request.putObject("sources").putObject("visage").putNull("expected").put("kind", "feature").put("name", "Ethereal Visage");
        var operations = request.putArray("operations");
        operations.addObject().put("type", "rollReward").put("source", "visage").put("instead", true);
        operations.addObject().put("type", "changeFear").put("operation", "clear").put("requested", 1)
                .put("before", fearBefore).put("after", fearBefore - 1);
        ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
        reference.set("rolls", roll.path("rolls").deepCopy());
        reference.set("total", roll.path("total").deepCopy());
        return request;
    }

    /** A Presence action roll of {@code actorId} that came out with Hope and is not critical, posted through the session. */
    private JsonNode presenceHopeRoll(WebSocket ws, Inbox inbox, String actorId) throws Exception {
        for (int i = 0; i < 60; i++) {
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12+2\",\"source\":\"trait:Presence,action\",\"actorId\":\""
                    + actorId + "\",\"contributions\":[{\"label\":\"Hope\",\"expression\":\"1d12\"},{\"label\":\"Fear\",\"expression\":\"1d12\"},"
                    + "{\"label\":\"Modifier\",\"expression\":\"2\"}]}", true).join();
            JsonNode candidate = inbox.next("roll");
            if (candidate.path("rolls").path(0).asInt() > candidate.path("rolls").path(1).asInt()) return candidate;
        }
        throw new AssertionError("No roll with Hope in 60 tries.");
    }

    /**
     * Released the Warlock class entry as v2: its Favor reward is the I8 alternative claim (rule hope-reward-favor), which gains
     * Favor at full Hope and closes the roll's one claim in the same host transaction (v1's /api/roll-reward "favor" finds no v1 source).
     */
    @Test
    void v2WarlockFavorRewardIsExclusiveAndClosesTheClaimInOneTransaction() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Warlock").ownerId(playerId()).build());
        ObjectNode sheet = warlockSheet(3);
        for (JsonNode feature : sheet.path("features"))
            if ("Favor".equals(feature.path("name").asText())) {
                assertTrue(feature.path("automation").has("rules"), "the live Favor feature is v2");
                ((ObjectNode) feature).put("instanceId", "favor");
            }
        sheet.withObject("/hope").put("on", 6);
        store.saveSheet(campaign.getId(), "reward-actor", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            JsonNode roll = presenceHopeRoll(ws, inbox, "reward-actor");
            ObjectNode v1Request = MAPPER.createObjectNode().put("actorId", "reward-actor").put("reward", "favor");
            v1Request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            var v1 = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/roll-reward"))
                    .header("Cookie", cookie).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(v1Request.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(400, v1.statusCode(), v1.body());
            var response = automationBatchHttp(cookie, favorBatch("reward-actor", roll, 12));
            assertEquals(200, response.statusCode(), response.body());
            JsonNode saved = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
            assertEquals(13, saved.path("resources").path("favor").asInt());
            assertEquals(6, saved.path("hope").path("on").asInt());
            JsonNode update = inbox.next("rollUpdate");
            assertTrue(update.path("rewardClaimed").asBoolean(), update.toString());
            // The roll pays once: neither the Hope claim nor the Favor again.
            assertEquals(400, rewardHttp(cookie, "reward-actor", roll).statusCode());
            assertTrue(List.of(400, 409).contains(automationBatchHttp(cookie, favorBatch("reward-actor", roll, 13)).statusCode()));
            assertEquals(13, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("resources").path("favor").asInt());
            // The v1 test's other outcomes: the host refuses the alternative on a roll with Fear, a critical and a reaction (the claim's
            // own checks). A missed difficulty is the rule's condition, which the roll card checks (the host does not re-check rule
            // conditions, user decision): i8-parity.test.ts offers no Favor button there, as v1.
            for (int i = 0; i < 3; i++) {
                ObjectNode other = rewardRoll(5601 + i, i == 0 ? 2 : 10, i == 1 ? 10 : 3);
                other.put("source", i == 2 ? "reaction" : "action");
                store.replaceHistoryEntry(campaign.getId(), 5601 + i, 1234, other);
                var refused = automationBatchHttp(cookie, favorBatch("reward-actor", other, 13));
                assertEquals(400, refused.statusCode(), refused.body());
                assertEquals(13, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("resources").path("favor").asInt());
            }
        } finally { ws.abort(); }
    }

    private ObjectNode favorBatch(String actorId, JsonNode roll, int favorBefore) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", actorId)
                .put("rule", "hope-reward-favor").put("label", "Gain 1 Favor instead of Hope");
        request.putObject("source").put("key", "favor").put("name", "Favor");
        request.putObject("sources").putObject("favor").putNull("expected").put("kind", "feature").put("name", "Favor");
        var operations = request.putArray("operations");
        operations.addObject().put("type", "rollReward").put("source", "favor").put("instead", true);
        ObjectNode change = operations.addObject().put("type", "change");
        change.putObject("resource").putObject("resource").put("actor", actorId).put("pool", "favor");
        change.put("operation", "gain").put("requested", 1).put("amount", 1).put("before", favorBefore).put("after", favorBefore + 1);
        ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
        reference.set("rolls", roll.path("rolls").deepCopy());
        if (roll.has("total")) reference.set("total", roll.path("total").deepCopy());
        return request;
    }

    @Test
    void v2EtherealVisageRemovesFearInsteadOfHopeInTheClaimTransactionAndCannotClaimBoth() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Seraph").ownerId(playerId()).build());
        ObjectNode sheet = seraphSheet("Winged Sentinel");
        for (JsonNode feature : sheet.path("features"))
            if ("Ethereal Visage".equals(feature.path("name").asText())) ((ObjectNode) feature).put("instanceId", "visage");
        sheet.putObject("hope").put("on", 2).put("slots", 6);
        store.saveSheet(campaign.getId(), "reward-actor", sheet.toString());
        campaign.setFear(3);
        store.save(campaign);
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            // The live entry is v2: the v1 reward request finds no v1 source to pay it.
            JsonNode roll = presenceHopeRoll(ws, inbox, "reward-actor");
            ObjectNode v1Request = MAPPER.createObjectNode().put("actorId", "reward-actor").put("reward", "removeFear");
            v1Request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            var v1 = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/roll-reward"))
                    .header("Cookie", cookie).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(v1Request.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(400, v1.statusCode(), v1.body());
            assertEquals(3, campaign.getFear());

            // The alternative reward: Fear removed and the claim closed in one transaction, Hope untouched.
            var response = automationBatchHttp(cookie, visageBatch("reward-actor", roll, 3));
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(2, campaign.getFear());
            assertEquals(2, new CampaignStore(store.root()).load(campaign.getId()).getFear());
            assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("hope").path("on").asInt());
            JsonNode update = inbox.next("rollUpdate");
            assertTrue(update.path("rewardClaimed").asBoolean(), update.toString());
            assertTrue(update.path("featureUses").toString().contains("hope-reward-fear"), update.toString());
            JsonNode saved = store.historyTail(campaign.getId(), 50).stream().filter(entry -> entry.path("id").asLong() == roll.path("id").asLong())
                    .findFirst().orElseThrow();
            assertTrue(saved.path("rewardClaimed").asBoolean());
            // The roll pays once: neither the Hope claim nor the alternative again.
            assertEquals(400, rewardHttp(cookie, "reward-actor", roll).statusCode());
            assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("hope").path("on").asInt());
            assertTrue(List.of(400, 409).contains(automationBatchHttp(cookie, visageBatch("reward-actor", roll, 2)).statusCode()));
            assertEquals(2, campaign.getFear());

            // The standard claim first: the alternative is refused and changes neither the Fear nor the sheet.
            JsonNode second = presenceHopeRoll(ws, inbox, "reward-actor");
            assertEquals(200, rewardHttp(cookie, "reward-actor", second).statusCode());
            assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("hope").path("on").asInt());
            var refused = automationBatchHttp(cookie, visageBatch("reward-actor", second, 2));
            assertEquals(400, refused.statusCode(), refused.body());
            assertTrue(refused.body().contains("already claimed"), refused.body());
            assertEquals(2, campaign.getFear());
            assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("hope").path("on").asInt());
        } finally { ws.abort(); }
    }

    // ---- K4: the converted (v2) Troubadour songs over the real host path, against v1's song tests above ----

    /** A v2 song claim batch the claimant's sheet sends for the claim rule {@code benefit} of the song source {@code key}. */
    private ObjectNode songClaim(JsonNode message, String caster, String key, String song, String benefit, String label,
            String claimant, String track, String operation, int before, int after) {
        String source = "claim:" + caster + ":" + key;
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", claimant).put("rule", benefit).put("label", label);
        request.putObject("source").put("key", source).put("name", song);
        request.putObject("sources").putObject(source).putNull("expected").put("kind", "feature").put("name", song);
        trackChange(request, claimant, track, operation, 1, before, after);
        request.withArray("reports").addObject().put("title", label).putArray("lines").add((operation.equals("clear") ? "cleared 1 " : "gained 1 ")
                + (track.equals("hp") ? "HP" : "Hope"));
        request.putObject("claim").put("benefit", benefit).putObject("message").put("id", message.path("id").asLong()).put("ts", message.path("ts").asLong());
        return request;
    }

    /** The bard's v2 song invitation: the song's own benefit for the bard (a cleared HP or a gained Hope) and the use of its counter. */
    private ObjectNode songInvite(String key, String song, String track, String operation, int before, int after, int used, int max) throws Exception {
        ObjectNode request = inviting(v2ClaimBatch("bard", key, song, "feature", "action-use"), song, key, "action-use");
        request.withArray("operations").addObject().put("type", "use").put("source", key).put("counter", "source")
                .put("used", used).put("max", max).put("per", "longRest");
        trackChange(request, "bard", track, operation, 1, before, after);
        // The batch names the source's saved state (the first use leaves a counter), as the sheet's own batch does.
        JsonNode saved = savedSheet("bard").path("automationState").path("sources").path(key);
        if (!saved.isMissingNode()) ((ObjectNode) request.path("sources").path(key)).set("expected", saved.deepCopy());
        return request;
    }

    /** The Troubadour's songs as v2 stored copies (the live catalog), keyed by instance. */
    private ObjectNode v2Troubadour() throws Exception {
        ObjectNode bard = bardSheet("Troubadour");
        for (JsonNode feature : bard.path("features"))
            switch (feature.path("name").asText()) {
                case "Relaxing Song" -> ((ObjectNode) feature).put("instanceId", "song-relaxing");
                case "Heartbreaking Song" -> ((ObjectNode) feature).put("instanceId", "song-heartbreaking");
                case "Epic Song" -> ((ObjectNode) feature).put("instanceId", "song-epic");
                default -> { }
            }
        for (JsonNode feature : bard.path("features"))
            if (feature.path("name").asText().endsWith("Song"))
                assertTrue(feature.path("automation").has("rules"), "the live " + feature.path("name").asText() + " is v2");
        return bard;
    }

    @Test
    void v2SongsApplyOwnerBenefitsAndPersistOneClaimPerPlayerLikeV1() throws Exception {
        String allyCookie = allyCookie("ally-player");
        campaign.getActors().add(Campaign.Actor.builder().id("bard").name("Bard").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("ally-player").build());
        campaign.getActors().add(Campaign.Actor.builder().id("second").name("Second").ownerId("ally-player").build());
        store.saveSheet(campaign.getId(), "bard", v2Troubadour().toString());
        store.saveSheet(campaign.getId(), "ally", communitySheet("Seaborne").toString());
        store.saveSheet(campaign.getId(), "second", communitySheet("Seaborne").toString());
        String cookie = cookie();
        // Virtuoso (the v2 Troubadour specialization) allows a second use of each song, as the v1 song test does.
        for (int use = 0; use < 2; use++) {
            var invited = automationBatchHttp(cookie, songInvite("song-relaxing", "Relaxing Song", "hp", "clear", 4 - use, 3 - use, use + 1, 2));
            assertEquals(200, invited.statusCode(), invited.body());
            JsonNode report = lastInvitation();
            JsonNode option = report.path("actionBenefits").path("options").path(0);
            assertEquals("action-use-claim-heal", option.path("rule").asText());
            assertEquals("Within Close range: clear 1 HP", option.path("label").asText());
            assertEquals("claim:bard:song-relaxing", option.path("source").asText());
            assertEquals(3 - use, savedSheet("bard").path("hp").path("on").asInt());
            ObjectNode claim = songClaim(report, "bard", "song-relaxing", "Relaxing Song", "action-use-claim-heal",
                    "Within Close range: clear 1 HP", "ally", "hp", "clear", 4 - use, 3 - use);
            var claimed = automationBatchHttp(allyCookie, claim);
            assertEquals(200, claimed.statusCode(), claimed.body());
            assertEquals(3 - use, savedSheet("ally").path("hp").path("on").asInt());
            // One claim per player: the player's other character is refused, and so is the song's owner.
            assertEquals(409, automationBatchHttp(allyCookie, songClaim(report, "bard", "song-relaxing", "Relaxing Song", "action-use-claim-heal",
                    "Within Close range: clear 1 HP", "second", "hp", "clear", 4, 3)).statusCode());
            assertNotEquals(200, automationBatchHttp(cookie, songClaim(report, "bard", "song-relaxing", "Relaxing Song", "action-use-claim-heal",
                    "Within Close range: clear 1 HP", "bard", "hp", "clear", 3 - use, 2 - use)).statusCode());
            assertEquals(4, savedSheet("second").path("hp").path("on").asInt());
            long id = report.path("id").asLong();
            assertTrue(store.historyTail(campaign.getId(), Integer.MAX_VALUE).stream().anyMatch(entry -> entry.path("id").asLong() == id
                    && "ally-player".equals(entry.path("actionBenefits").path("claimedBy").path(0).asText())));
        }
        var heartbreaking = automationBatchHttp(cookie, songInvite("song-heartbreaking", "Heartbreaking Song", "hope", "gain", 5, 6, 1, 2));
        assertEquals(200, heartbreaking.statusCode(), heartbreaking.body());
        JsonNode song = lastInvitation();
        assertEquals("action-use-claim-hope", song.path("actionBenefits").path("options").path(0).path("rule").asText());
        assertEquals(6, savedSheet("bard").path("hope").path("on").asInt());
        var hope = automationBatchHttp(allyCookie, songClaim(song, "bard", "song-heartbreaking", "Heartbreaking Song", "action-use-claim-hope",
                "Within Close range: gain 1 Hope", "ally", "hope", "gain", 5, 6));
        assertEquals(200, hope.statusCode(), hope.body());
        assertEquals(6, savedSheet("ally").path("hope").path("on").asInt());
    }

    @Test
    void interruptedV2SongClaimRecoversTheSheetAndMarkerBeforeRetrying() throws Exception {
        String allyCookie = allyCookie("ally-player");
        campaign.getActors().add(Campaign.Actor.builder().id("bard").name("Bard").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("ally-player").build());
        store.saveSheet(campaign.getId(), "bard", v2Troubadour().toString());
        store.saveSheet(campaign.getId(), "ally", communitySheet("Seaborne").toString());
        assertEquals(200, automationBatchHttp(cookie(), songInvite("song-relaxing", "Relaxing Song", "hp", "clear", 4, 3, 1, 2)).statusCode());
        ObjectNode message = (ObjectNode) lastInvitation().deepCopy();
        ObjectNode recovered = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "ally"));
        ((ObjectNode) recovered.path("hp")).put("on", 3);
        recovered.put("featureRevision", recovered.path("featureRevision").asLong() + 1);
        ((ObjectNode) message.path("actionBenefits")).withArray("claimedBy").add("ally-player");
        ObjectNode journal = MAPPER.createObjectNode();
        journal.set("ally", recovered);
        journal.set("$roll", message);
        Path journalFile = temp.resolve("campaigns").resolve(campaign.getId()).resolve("sheet-transfer.json");
        java.nio.file.Files.writeString(journalFile, journal.toString());
        assertEquals(409, automationBatchHttp(allyCookie, songClaim(message, "bard", "song-relaxing", "Relaxing Song", "action-use-claim-heal",
                "Within Close range: clear 1 HP", "ally", "hp", "clear", 4, 3)).statusCode());
        assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "ally")).path("hp").path("on").asInt());
        assertTrue(java.nio.file.Files.notExists(journalFile));
        assertTrue(store.historyTail(campaign.getId(), Integer.MAX_VALUE).stream().anyMatch(m -> m.equals(message)));
    }

    private JsonNode catalogEntry(String file, String id) throws Exception {
        for (JsonNode entry : LiveCatalogs.read(catalogs, file).path("entries"))
            if (id.equals(entry.path("id").asText())) return entry;
        throw new AssertionError(id);
    }

    /** A v2 batch of the inviting source {@code key} (no saved state); the inviting run's operations are filled in by the test. */
    private static ObjectNode v2ClaimBatch(String actorId, String key, String name, String kind, String rule) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", actorId).put("rule", rule).put("label", name);
        request.putObject("source").put("key", key).put("name", name);
        request.putObject("sources").putObject(key).putNull("expected").put("kind", kind).put("name", name);
        request.putArray("operations");
        request.putArray("reports");
        return request;
    }

    private static void trackChange(ObjectNode request, String actor, String track, String operation, int amount, int before, int after) {
        ObjectNode change = request.withArray("operations").addObject().put("type", "change");
        change.putObject("resource").putObject("resource").put("actor", actor).put("track", track);
        change.put("operation", operation).put("requested", amount).put("amount", amount).put("before", before).put("after", after);
    }

    private static void sourceUse(ObjectNode request, String key, String per) {
        request.withArray("operations").addObject().put("type", "use").put("source", key).put("counter", "source")
                .put("used", 1).put("max", 1).put("per", per);
    }

    private JsonNode lastInvitation() {
        return dmMessages.stream().filter(m -> m.path("actionBenefits").isObject()).toList().getLast();
    }

    // ---- G3c: Share the Burden. v1's claimActionBenefit moves the claimant's Stress to the caster and gains the caster's Hope; the
    // v2 claim rule does the same through a claim batch that also changes the inviting character (g3c-transfer.json, produced and
    // checked by web/src/daggerheart/g3c-transfer.test.ts).

    private JsonNode g3cFixture() throws Exception {
        return MAPPER.readTree(getClass().getResourceAsStream("/daggerheart/automation-v2/g3c-transfer.json"));
    }

    /** A caster sheet holding Share the Burden (v1's catalog card, or the converted v2 automation) with the case's tracks. */
    private ObjectNode burdenCaster(JsonNode item, boolean v2) throws Exception {
        ObjectNode caster = claimSheet(item.path("caster").path("hope").path("current").asInt(), item.path("caster").path("stress").path("marked").asInt(), 0);
        if (v2) caster.withArray("loadout").addObject().put("instanceId", "burden-v2").put("name", "Share the Burden")
                .set("automation", g3cFixture().path("converted").path("automation").deepCopy());
        else caster.withArray("loadout").add(catalogEntry("domain-cards.json", "share-the-burden").deepCopy());
        return caster;
    }

    private ObjectNode burdenClaim(JsonNode item, JsonNode report, String claimant) {
        ObjectNode batch = (ObjectNode) item.path("batch").deepCopy();
        batch.remove("requestId");
        ((ObjectNode) batch.path("claim").path("message")).put("id", report.path("id").asLong()).put("ts", report.path("ts").asLong());
        return "ally".equals(claimant) ? batch : (ObjectNode) uncheckedTree(batch.toString().replace("\"ally\"", "\"" + claimant + "\""));
    }

    private static JsonNode uncheckedTree(String text) {
        try { return MAPPER.readTree(text); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    private ObjectNode burdenInvitation() {
        ObjectNode batch = inviting(v2ClaimBatch("caster", "burden-v2", "Share the Burden", "card", "action-use"), "Share the Burden", "burden-v2", "action-use");
        sourceUse(batch, "burden-v2", "rest");
        return batch;
    }

    @Test
    void v2ShareTheBurdenAppliesToTheCastersLiveSheetAndRefusesWhatNoLongerFits() throws Exception {
        String allyCookie = allyCookie("ally-player");
        String cookie = cookie();
        campaign.getActors().add(Campaign.Actor.builder().id("caster").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("ally-player").build());
        compendiumDir = null;
        JsonNode item = g3cFixture().path("cases").path(0);
        store.saveSheet(campaign.getId(), "caster", burdenCaster(item, true).toString());
        store.saveSheet(campaign.getId(), "ally", claimSheet(2, 3, 0).toString());
        assertEquals(200, automationBatchHttp(cookie, burdenInvitation()).statusCode());
        JsonNode report = lastInvitation();

        // The caster marked more Stress since the report (4 -> 5 of 6): 2 no longer fit, so the claim is refused before it changes
        // anything, as v1's host refuses an amount above the caster's free slots, and the claim stays open.
        ObjectNode caster = (ObjectNode) savedSheet("caster");
        caster.withObject("/stress").put("on", 5);
        store.saveSheet(campaign.getId(), "caster", caster.toString());
        var tooMuch = automationBatchHttp(allyCookie, burdenClaim(item, report, "ally"));
        assertEquals(409, tooMuch.statusCode(), tooMuch.body());
        assertEquals(3, savedSheet("ally").path("stress").path("on").asInt());
        assertEquals(5, savedSheet("caster").path("stress").path("on").asInt());
        assertEquals(0, store.historyTail(campaign.getId(), Integer.MAX_VALUE).stream().filter(entry -> entry.path("id").asLong() == report.path("id").asLong())
                .findFirst().orElseThrow().path("actionBenefits").path("claimedBy").size());

        // The caster spent its Hope and cleared 2 Stress: the claim, staged from the report's tracks, applies to the live ones.
        caster.withObject("/stress").put("on", 2);
        caster.withObject("/hope").put("on", 0);
        store.saveSheet(campaign.getId(), "caster", caster.toString());
        var applied = automationBatchHttp(allyCookie, burdenClaim(item, report, "ally"));
        assertEquals(200, applied.statusCode(), applied.body());
        assertEquals(1, savedSheet("ally").path("stress").path("on").asInt());
        assertEquals(4, savedSheet("caster").path("stress").path("on").asInt());
        assertEquals(2, savedSheet("caster").path("hope").path("on").asInt());
    }

    @Test
    void v2ShareTheBurdenReportsTheHopeTheCasterReallyGainedAndRefusesWhatV1Refuses() throws Exception {
        String allyCookie = allyCookie("ally-player");
        String cookie = cookie();
        campaign.getActors().add(Campaign.Actor.builder().id("caster").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("ally-player").build());
        compendiumDir = null;
        // The report is posted at Hope 5/6 (the claim is staged to gain 1); the caster then spends it all, so 2 are gained.
        JsonNode item = g3cFixture().path("cases").path(1);
        store.saveSheet(campaign.getId(), "caster", burdenCaster(item, true).toString());
        store.saveSheet(campaign.getId(), "ally", claimSheet(2, 3, 0).toString());
        assertEquals(200, automationBatchHttp(cookie, burdenInvitation()).statusCode());
        JsonNode report = lastInvitation();
        ObjectNode caster = (ObjectNode) savedSheet("caster");
        caster.withObject("/hope").put("on", 0);
        store.saveSheet(campaign.getId(), "caster", caster.toString());
        var applied = automationBatchHttp(allyCookie, burdenClaim(item, report, "ally"));
        assertEquals(200, applied.statusCode(), applied.body());
        assertEquals(2, savedSheet("caster").path("hope").path("on").asInt());
        JsonNode said = dmMessages.stream().filter(m -> m.path("text").asText().contains("Transferred 2 Stress")).reduce((a, b) -> b).orElseThrow();
        assertTrue(said.path("text").asText().contains("Caster gained 2 Hope."), said.path("text").asText());
        assertTrue(said.path("text").asText().contains("Caster: gained 2 Hope"), said.path("text").asText());
        assertFalse(said.path("text").asText().contains("gained 1 Hope"), said.path("text").asText());
    }

    /**
     * The claim rule's own report line is restated from the report operation's template and values, so a reworded report
     * step still shows the Hope the caster really gained (the host no longer looks for "gained N Hope" in the text), and a report
     * whose text does not fill from its template is refused.
     */
    @Test
    void v2ShareTheBurdenRestatesARewordedClaimReportFromItsTemplate() throws Exception {
        String allyCookie = allyCookie("ally-player");
        String cookie = cookie();
        campaign.getActors().add(Campaign.Actor.builder().id("caster").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("ally-player").build());
        compendiumDir = null;
        JsonNode item = g3cFixture().path("cases").path(1);
        store.saveSheet(campaign.getId(), "caster", burdenCaster(item, true).toString());
        store.saveSheet(campaign.getId(), "ally", claimSheet(2, 3, 0).toString());
        assertEquals(200, automationBatchHttp(cookie, burdenInvitation()).statusCode());
        JsonNode report = lastInvitation();
        ObjectNode caster = (ObjectNode) savedSheet("caster");
        caster.withObject("/hope").put("on", 0);
        store.saveSheet(campaign.getId(), "caster", caster.toString());
        String reworded = "Ally passes 2 Stress over; Caster takes +1 Hoffnung in return.";
        java.util.function.UnaryOperator<ObjectNode> reword = batch -> {
            for (JsonNode op : batch.path("operations"))
                if ("report".equals(op.path("type").asText()))
                    ((ObjectNode) op).put("text", reworded).put("template", "{from} passes {amount} Stress over; {to} takes +{hope} Hoffnung in return.");
            ArrayNode lines = (ArrayNode) batch.path("reports").path(0).path("lines");
            for (int i = 0; i < lines.size(); i++) if (lines.get(i).asText().startsWith("Transferred")) lines.set(i, MAPPER.getNodeFactory().textNode(reworded));
            return batch;
        };
        ObjectNode mismatched = reword.apply(burdenClaim(item, report, "ally"));
        for (JsonNode op : mismatched.path("operations"))
            if ("report".equals(op.path("type").asText())) ((ObjectNode) op).put("text", "Something else entirely.");
        assertEquals(400, automationBatchHttp(allyCookie, mismatched).statusCode());
        var applied = automationBatchHttp(allyCookie, reword.apply(burdenClaim(item, report, "ally")));
        assertEquals(200, applied.statusCode(), applied.body());
        assertEquals(2, savedSheet("caster").path("hope").path("on").asInt());
        JsonNode said = dmMessages.stream().filter(m -> m.path("text").asText().contains("passes 2 Stress")).reduce((a, b) -> b).orElseThrow();
        assertTrue(said.path("text").asText().contains("Caster takes +2 Hoffnung in return."), said.path("text").asText());
        assertFalse(said.path("text").asText().contains("+1 Hoffnung"), said.path("text").asText());
    }

    @Test
    void v2ShareTheBurdenCannotBeClaimedByTheCasterItselfOrOfADisabledCaster() throws Exception {
        String allyCookie = allyCookie("ally-player");
        String cookie = cookie();
        campaign.getActors().add(Campaign.Actor.builder().id("caster").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("ally-player").build());
        compendiumDir = null;
        JsonNode item = g3cFixture().path("cases").path(0);
        ObjectNode casterSheet = burdenCaster(item, true);
        // The caster's own player may claim (allowSourceOwner), so v1's refusal of a transfer to oneself is what stops it.
        ((ObjectNode) casterSheet.path("loadout").path(0).path("automation").path("rules").path(1).path("invite")).put("allowSourceOwner", true);
        casterSheet.withObject("/stress").put("on", 4);
        store.saveSheet(campaign.getId(), "caster", casterSheet.toString());
        store.saveSheet(campaign.getId(), "ally", claimSheet(2, 3, 0).toString());
        assertEquals(200, automationBatchHttp(cookie, burdenInvitation()).statusCode());
        JsonNode report = lastInvitation();
        var self = automationBatchHttp(cookie, burdenClaim(item, report, "caster"));
        assertEquals(409, self.statusCode(), self.body());
        assertTrue(self.body().contains("Choose another willing creature to transfer Stress."), self.body());
        assertEquals(4, savedSheet("caster").path("stress").path("on").asInt());
        assertEquals(1, savedSheet("caster").path("hope").path("on").asInt());
        // A disabled caster is v1's "source actor is disabled" refusal, not a missing workflow target.
        campaign.actor("caster").setDisabled(true);
        var disabled = automationBatchHttp(allyCookie, burdenClaim(item, report, "ally"));
        assertEquals(409, disabled.statusCode(), disabled.body());
        assertTrue(disabled.body().contains("The source actor is disabled or no longer available."), disabled.body());
        assertEquals(3, savedSheet("ally").path("stress").path("on").asInt());
    }

    @Test
    void v2ShareTheBurdenClaimsChangeOnlyTheClaimantAndTheCaster() throws Exception {
        String allyCookie = allyCookie("ally-player");
        String cookie = cookie();
        campaign.getActors().add(Campaign.Actor.builder().id("caster").name("Caster").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("ally").name("Ally").ownerId("ally-player").build());
        campaign.getActors().add(Campaign.Actor.builder().id("third").name("Third").ownerId(playerId()).build());
        compendiumDir = null;
        JsonNode item = g3cFixture().path("cases").path(0);
        store.saveSheet(campaign.getId(), "caster", burdenCaster(item, true).toString());
        store.saveSheet(campaign.getId(), "ally", claimSheet(2, 3, 0).toString());
        store.saveSheet(campaign.getId(), "third", claimSheet(2, 3, 0).toString());
        assertEquals(200, automationBatchHttp(cookie, burdenInvitation()).statusCode());
        JsonNode report = lastInvitation();
        // Another character's Stress is not the inviting character's: pointing the caster's changes elsewhere is refused.
        ObjectNode elsewhere = burdenClaim(item, report, "ally");
        ((ObjectNode) elsewhere.path("operations").path(1).path("resource").path("resource")).put("actor", "third");
        assertEquals(403, automationBatchHttp(allyCookie, elsewhere).statusCode());
        // The inviting character's Stress is only marked and its Hope only gained: a clear is not a claim's.
        ObjectNode cleared = burdenClaim(item, report, "ally");
        cleared.withArray("operations").insert(0, MAPPER.readTree(cleared.path("operations").path(1).toString()));
        ((ObjectNode) cleared.path("operations").path(0)).put("operation", "clear");
        assertEquals(403, automationBatchHttp(allyCookie, cleared).statusCode());
        assertEquals(3, savedSheet("ally").path("stress").path("on").asInt());
        assertEquals(4, savedSheet("caster").path("stress").path("on").asInt());
        assertEquals(3, savedSheet("third").path("stress").path("on").asInt());
    }

    /**
     * The live Werewolf is v2, so Wolf Form's "mark Stress" roll trigger is its after-roll rule trigger-hope-stress, claimed
     * through the v2 batch. The host pays the Stress once per roll and rejects a duplicate, as v1. Its condition (Wolf Form held, a
     * Hope result or a critical) is checked by the browser that offers the chat button; by the user's decision the host does not
     * re-check v2 after-roll conditions (see the R3 note), so the v1 test above keeps pinning the v1 host path.
     */
    @Test
    void liveV2WolfFormClaimsItsStressTriggerOncePerRoll() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("wolf").name("Wolf").ownerId(playerId()).build());
        ObjectNode sheet = transformationSheet("Werewolf");
        ObjectNode form = null;
        for (JsonNode feature : sheet.path("heritage")) if ("Wolf Form".equals(feature.path("name").asText())) form = (ObjectNode) feature;
        assertNotNull(form);
        assertTrue(form.path("automation").has("rules"), "the live Werewolf ships as v2");
        form.put("instanceId", "wolf-form");
        sheet.withArray("effects").addObject().put("id", "form").put("name", "Wolf Form").put("kind", "buff").put("until", "rest");
        store.saveSheet(campaign.getId(), "wolf", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12\",\"source\":\"action\",\"actorId\":\"wolf\"}", true).join();
            JsonNode roll = inbox.next("roll");
            int before = MAPPER.readTree(store.loadSheet(campaign.getId(), "wolf")).path("stress").path("on").asInt();
            ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "wolf").put("rule", "trigger-hope-stress")
                    .put("label", "Wolf Form");
            request.putObject("source").put("key", "wolf-form").put("name", "Wolf Form");
            request.putObject("sources").putObject("wolf-form").putNull("expected").put("kind", "heritage").put("name", "Wolf Form");
            ObjectNode spend = request.putArray("operations").addObject().put("type", "spend");
            spend.putObject("resource").putObject("resource").put("actor", "wolf").put("track", "stress");
            spend.put("amount", 1).put("before", before).put("after", before + 1);
            ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            reference.set("rolls", roll.path("rolls").deepCopy());
            reference.set("total", roll.path("total").deepCopy());
            var applied = automationBatchHttp(cookie, request);
            assertEquals(200, applied.statusCode(), applied.body());
            assertEquals(before + 1, MAPPER.readTree(store.loadSheet(campaign.getId(), "wolf")).path("stress").path("on").asInt());
            assertEquals("[\"wolf:v2:wolf-form:trigger-hope-stress\"]", savedRoll(roll).path("featureUses").toString());
            // A second claim of the same roll (v1: "This feature was already used on that roll.") changes nothing.
            ((ObjectNode) request.path("operations").path(0)).put("before", before + 1).put("after", before + 2);
            var duplicate = automationBatchHttp(cookie, request);
            assertEquals(409, duplicate.statusCode(), duplicate.body());
            assertEquals(before + 1, MAPPER.readTree(store.loadSheet(campaign.getId(), "wolf")).path("stress").path("on").asInt());
        } finally { ws.abort(); }
    }

    /**
     * The converted Pummeljoy (a v2 roll reward bonus rule) gives the same single claim as the v1 test above. The client
     * names the applicable rule; the host reads its amounts through the P4 accessor and rejects a name that is no reward rule.
     */
    @Test
    void convertedCriticalMeleeRewardJoinsTheSingleClaimLikeV1() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Brawler").ownerId(playerId()).build());
        rewardSheet(2, 3);
        ObjectNode sheet = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        // The converter output of the real Pummeljoy (written by the browser into the shared fixture), under another name so the
        // catalog's v1 copy is not read, plus an action rule that is no reward rule.
        ObjectNode feature = sheet.putArray("features").addObject().put("name", "Crushing Joy").put("instanceId", "feat-7");
        ObjectNode automation = GeneratedWeaponHostTest.fixture().get("pummeljoy").deepCopy();
        automation.withArray("rules").add(MAPPER.readTree("{\"id\":\"use\",\"label\":\"Use\",\"trigger\":{\"type\":\"action\"},\"steps\":[]}"));
        TestTexts.fill(automation, "Crushing Joy");
        feature.set("automation", automation);
        sheet.putArray("activeWeapons").addObject().put("name", "Brawler's Strike").put("range", "Melee");
        store.saveSheet(campaign.getId(), "reward-actor", sheet.toString());
        String cookie = cookie();
        ObjectNode roll = rewardRoll(5510, 7, 7);
        roll.put("source", "attack,action").put("weapon", "Brawler's Strike");
        store.replaceHistoryEntry(campaign.getId(), 5510, 1234, roll);
        assertEquals(400, rewardHttp(cookie, "reward-actor", roll, "feat-7", "use").statusCode());
        assertEquals(400, rewardHttp(cookie, "reward-actor", roll, "feat-9", "critical-melee-reward").statusCode());
        assertEquals(200, rewardHttp(cookie, "reward-actor", roll, "feat-7", "critical-melee-reward").statusCode());
        JsonNode updated = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        assertEquals(4, updated.path("hope").path("on").asInt());
        assertEquals(1, updated.path("stress").path("on").asInt());
        assertEquals(400, rewardHttp(cookie, "reward-actor", roll, "feat-7", "critical-melee-reward").statusCode());
        // A ranged critical: the client names no bonus, so the claim is the standard one, as v1's.
        ObjectNode ranged = rewardRoll(5511, 7, 7);
        ranged.put("source", "attack,action").put("weapon", "Bow");
        store.replaceHistoryEntry(campaign.getId(), 5511, 1234, ranged);
        assertEquals(200, rewardHttp(cookie, "reward-actor", ranged).statusCode());
        updated = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        assertEquals(5, updated.path("hope").path("on").asInt());
        assertEquals(0, updated.path("stress").path("on").asInt());
    }

    /** The v2 automation of the live Druid class entry's Beastform category {@code name}: its {@code form} step. */
    private JsonNode liveDruidForm(String name) throws Exception {
        for (JsonNode entry : LiveCatalogs.read(catalogs, "classes.json").path("entries"))
            if ("druid".equals(entry.path("id").asText()))
                for (JsonNode feature : entry.path("features"))
                    for (JsonNode rule : feature.path("automation").path("rules"))
                        for (JsonNode step : rule.path("steps"))
                            if ("form".equals(step.path("type").asText()) && name.equals(step.path("name").asText())) return step;
        throw new AssertionError(name);
    }

    private static JsonNode namedFeature(JsonNode form, String name) {
        for (JsonNode feature : form.path("features")) if (name.equals(feature.path("name").asText())) return feature;
        throw new AssertionError(name);
    }

    /**
     * The live Druid class entry is v2 (the v1 test below keeps pinning /api/feature). Cannonball's invitation and its
     * claim batches go through the real host: the first throw claim closes the report for every other claim (exclusive), and the
     * claimant's effect carries the chosen trait's attack and the d12+2 damage with its end, as v1's claimed benefit does.
     */
    @Test
    void liveV2CannonballInvitationCanBeClaimedByExactlyOneAllyUsingTheChosenTrait() throws Exception {
        JsonNode cannonball = namedFeature(liveDruidForm("Armored Sentry"), "Cannonball").path("automation");
        JsonNode claimRule = null;
        for (JsonNode rule : cannonball.path("rules")) if ("action-launch-claim-strength".equals(rule.path("id").asText())) claimRule = rule;
        assertNotNull(claimRule);
        assertEquals("action-attack", claimRule.path("trigger").path("opens").path("rule").asText());
        campaign.getActors().add(Campaign.Actor.builder().id("druid").name("Druid").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("thrower").name("Thrower").ownerId(playerId()).build());
        ObjectNode source = claimSheet(2, 3, 3);
        source.withArray("features").addObject().put("instanceId", "cannon-1").put("name", "Cannonball").set("automation", cannonball.deepCopy());
        compendiumDir = null;
        store.saveSheet(campaign.getId(), "druid", source.toString());
        store.saveSheet(campaign.getId(), "thrower", claimSheet(2, 3, 3).toString());
        String cookie = cookie();
        ObjectNode launch = inviting(v2ClaimBatch("druid", "cannon-1", "Cannonball", "feature", "action-launch"), "Cannonball", "cannon-1", "action-launch");
        assertEquals(200, automationBatchHttp(cookie, launch).statusCode());
        JsonNode invitation = lastInvitation();
        assertTrue(invitation.path("actionBenefits").path("allowSourceOwner").asBoolean());
        assertEquals(2, invitation.path("actionBenefits").path("options").size());
        String key = "claim:druid:cannon-1";
        ObjectNode claim = v2ClaimBatch("thrower", key, "Cannonball", "feature", "action-launch-claim-strength");
        claim.remove("reports");
        ObjectNode apply = claim.withArray("operations").addObject().put("type", "applyEffect").put("holder", "thrower").put("id", "throw-1")
                .put("source", key);
        apply.putObject("params");
        apply.set("effect", claimRule.path("steps").path(0).path("effect").deepCopy());
        claim.putObject("claim").put("benefit", "action-launch-claim-strength").putObject("message")
                .put("id", invitation.path("id").asLong()).put("ts", invitation.path("ts").asLong());
        var claimed = automationBatchHttp(cookie, claim);
        assertEquals(200, claimed.statusCode(), claimed.body());
        JsonNode grant = savedSheet("thrower").path("effects").get(0);
        assertEquals("druid", grant.path("sourceActorId").asText());
        JsonNode feature = grant.path("features").get(0);
        assertEquals("Strength", feature.path("automation").path("rules").path(0).path("steps").path(0).path("trait").asText());
        // v1's claim closed the exclusive report for the other benefit and for a second claim of the same one.
        claim.put("requestId", "second-claim");
        assertEquals(409, automationBatchHttp(cookie, claim).statusCode());
        ObjectNode other = (ObjectNode) claim.deepCopy();
        other.put("rule", "action-launch-claim-agility").put("requestId", "agility-claim");
        ((ObjectNode) other.path("claim")).put("benefit", "action-launch-claim-agility");
        assertEquals(409, automationBatchHttp(cookie, other).statusCode());
    }

    /**
     * The live Druid class entry is v2, so the Pack Predator form's Hobbling Strike is the after-roll rule trigger-hobble of
     * the effect's nested feature source, claimed through the v2 batch for a roll made with the form weapon. The host pays the Stress
     * once per roll; its attack-only condition is checked by the browser that offers the chat button (the host does not re-check
     * v2 after-roll conditions), so the v1 test below keeps pinning the v1 host path.
     */
    @Test
    void liveV2BeastformMeleeTriggersUseTheFormWeaponAndClaimOncePerRoll() throws Exception {
        ObjectNode sheet = weaponSheet("scepter-of-elias");
        ObjectNode form = sheet.withArray("effects").addObject().put("id", "form").put("name", "Beastform: Pack Predator").put("kind", "buff")
                .put("until", "manual").put("beastform", true);
        form.putObject("weapon").put("name", "Beastform: Pack Predator").put("range", "Melee").put("trait", "Strength").put("damage", "d8+2");
        JsonNode pack = liveDruidForm("Pack Predator");
        form.putArray("features").addAll((com.fasterxml.jackson.databind.node.ArrayNode) pack.path("features").deepCopy());
        store.saveSheet(campaign.getId(), "gunner", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            ws.sendText("""
                    {"type":"roll","kind":"duality","expression":"2d12","source":"attack,trait:Strength,action","actorId":"gunner","weapon":"Beastform: Pack Predator"}
                    """, true).join();
            JsonNode roll = inbox.next("roll");
            int before = savedSheet("gunner").path("stress").path("on").asInt();
            String key = "effect:form/feature:0";
            ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "gunner").put("rule", "trigger-hobble").put("label", "Hobbling Strike");
            request.putObject("source").put("key", key).put("name", "Hobbling Strike");
            request.putObject("sources").putObject(key).putNull("expected").put("kind", "effectFeature").put("name", "Hobbling Strike");
            ObjectNode spend = request.putArray("operations").addObject().put("type", "spend");
            spend.putObject("resource").putObject("resource").put("actor", "gunner").put("track", "stress");
            spend.put("amount", 1).put("before", before).put("after", before + 1);
            ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            reference.set("rolls", roll.path("rolls").deepCopy());
            reference.set("total", roll.path("total").deepCopy());
            var applied = automationBatchHttp(cookie, request);
            assertEquals(200, applied.statusCode(), applied.body());
            assertEquals(before + 1, savedSheet("gunner").path("stress").path("on").asInt());
            ((ObjectNode) request.path("operations").path(0)).put("before", before + 1).put("after", before + 2);
            assertEquals(409, automationBatchHttp(cookie, request).statusCode());
            assertEquals(before + 1, savedSheet("gunner").path("stress").path("on").asInt());
        } finally { ws.abort(); }
    }
}
