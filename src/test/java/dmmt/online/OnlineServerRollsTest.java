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
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Posted rolls and damage: dice, sources and breakdowns, roll rewards and their claims. */
class OnlineServerRollsTest extends OnlineServerTestBase {
    @Test
    void dreadInvokeTormentAttributesTheAddedTotalWithoutRerollingDice() throws Exception {
        splendorActor("torment", "Test Charged Strike");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            ObjectNode input = MAPPER.createObjectNode().put("type", "roll").put("actorId", "torment")
                    .put("source", "damage").put("expression", "(2d6+3+0)*2");
            var parts = input.putArray("contributions");
            parts.addObject().put("label", "Weapon").put("expression", "(2d6+3)*2");
            parts.addObject().put("label", "Test Charge: double weapon damage").put("expression", "(0)*2");
            for (JsonNode part : parts) {
                ((ObjectNode) part).putArray("notes").addObject()
                        .put("label", "Test Charge: double weapon damage").put("impact", "Double the rolled damage total");
                // The doubling marker (the rule's texts.doubled and the doubling option's applied label).
                ((ObjectNode) part).putObject("doublingOption").put("label", "Test Charge").putArray("options").add("Test Charge: double weapon damage");
            }
            ws.sendText(input.toString(), true).join();
            JsonNode roll = inbox.next("roll");
            assertEquals(2, roll.path("rolls").size());
            assertEquals(2, roll.path("breakdown").size());
            int base = roll.path("breakdown").path(0).path("total").asInt();
            assertEquals("Test Charge", roll.path("breakdown").path(1).path("label").asText());
            assertEquals(base, roll.path("breakdown").path(1).path("total").asInt());
            assertEquals(base * 2, roll.path("total").asInt());
        } finally { ws.abort(); }
    }

    @Test
    void splendorSmiteDoublesAllDamageIncludingHostBonusesAndAttributesExtraSeparately() throws Exception {
        splendorActor("smiter", "Test Charged Strike");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            ObjectNode input = MAPPER.createObjectNode().put("type", "roll").put("actorId", "smiter")
                    .put("expression", "(2d6+3+8+1d4+2+0+0)*2").put("source", "damage");
            var parts = input.putArray("contributions");
            parts.addObject().put("label", "Weapon").put("expression", "(2d6+3)*2")
                    .putArray("notes").addObject().put("label", "Test Charge").put("impact", "Double the rolled damage total");
            parts.addObject().put("label", "Critical").put("expression", "(8)*2");
            parts.addObject().put("label", "Other bonus").put("expression", "(1d4+2)*2");
            // The combo and matching-dice options' own contributions, marked (not named), take their extra dice.
            parts.addObject().put("label", "Brawler - Combo Strike").put("expression", "(0)*2").put("combo", "Combo Strike rolls");
            parts.addObject().put("label", "Divine Wielder - Sacred Resonance").put("expression", "(0)*2").put("matchingDice", true);
            for (JsonNode part : parts)
                ((ObjectNode) part).putObject("doublingOption").put("label", "Test Charge").putArray("options").add("Test Charge");
            input.putObject("damageRules").put("comboDie", 4).put("matchingDice", true);
            ws.sendText(input.toString(), true).join();
            JsonNode roll = inbox.next("roll");
            int base = 0;
            JsonNode smite = null;
            for (JsonNode part : roll.path("breakdown"))
                if ("Test Charge".equals(part.path("label").asText())) smite = part;
                else base += part.path("total").asInt();
            assertNotNull(smite);
            assertEquals(base, smite.path("total").asInt());
            assertEquals(base * 2, roll.path("total").asInt());
            assertEquals(8, roll.path("breakdown").path(1).path("total").asInt());
            assertEquals(roll.path("rolls").path(0).asInt() + roll.path("rolls").path(1).asInt() + 3,
                    roll.path("breakdown").path(0).path("total").asInt());
        } finally { ws.abort(); }
    }

    @Test
    void splendorSmiteRecognizesBrowserLabelAndKeepsEachBonusUndoubled() throws Exception {
        splendorActor("smiter", "Test Charged Strike");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            long seed = 0;
            while (true) {
                var random = new java.util.Random(seed);
                if (random.nextInt(6) == random.nextInt(6)) break;
                seed++;
            }
            diceSeed(seed);
            ObjectNode input = MAPPER.createObjectNode().put("type", "roll").put("actorId", "smiter")
                    .put("expression", "(2d6+3+8+1d4+2+0+0)*2").put("source", "damage,magicdamage");
            var parts = input.putArray("contributions");
            parts.addObject().put("label", "Cutlass damage (Proficiency 2)").put("expression", "(2d6)*2");
            parts.addObject().put("label", "Cutlass damage bonus").put("expression", "(+3)*2");
            parts.addObject().put("label", "Critical hit (maximum dice)").put("expression", "(8)*2");
            parts.addObject().put("label", "Other bonus").put("expression", "(1d4+2)*2");
            parts.addObject().put("label", "Sacred Resonance").put("expression", "(0)*2").put("matchingDice", true);
            parts.addObject().put("label", "Test Charge: double weapon damage").put("expression", "(0)*2");
            for (JsonNode part : parts) {
                ((ObjectNode) part).putArray("notes").addObject().put("label", "Test Charge: double weapon damage")
                        .put("impact", "Double the rolled damage total");
                ((ObjectNode) part).putObject("doublingOption").put("label", "Test Charge").putArray("options").add("Test Charge: double weapon damage");
            }
            input.putObject("damageRules").put("matchingDice", true);
            ws.sendText(input.toString(), true).join();
            JsonNode roll = inbox.next("roll");
            JsonNode breakdown = roll.path("breakdown");
            assertEquals(6, breakdown.size(), breakdown.toString());
            assertEquals(roll.path("rolls").path(0).asInt() + roll.path("rolls").path(1).asInt(),
                    breakdown.path(0).path("total").asInt());
            assertEquals(3, breakdown.path(1).path("total").asInt());
            assertEquals(8, breakdown.path(2).path("total").asInt());
            assertEquals(roll.path("rolls").path(2).asInt() + 2, breakdown.path(3).path("total").asInt());
            assertEquals("Sacred Resonance", breakdown.path(4).path("label").asText());
            assertTrue(breakdown.path(4).path("total").asInt() > 0);
            int base = 0;
            for (int i = 0; i < breakdown.size() - 1; i++) {
                JsonNode part = breakdown.path(i);
                base += part.path("total").asInt();
                assertFalse(part.path("expression").asText().contains("*2"));
                assertTrue(part.path("notes").isMissingNode() || part.path("notes").findValuesAsText("label").stream()
                        .noneMatch(label -> label.startsWith("Test Charge")));
            }
            assertEquals("Test Charge", breakdown.path(5).path("label").asText());
            assertEquals(base, breakdown.path(5).path("total").asInt());
            assertEquals(base * 2, roll.path("total").asInt());
        } finally { ws.abort(); }
    }

    @Test
    void boneValorIncomingDamageGrantsFearAndClearsRiseUpStressOnlyOnce() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("braced").name("Braced").ownerId(playerId()).build());
        ObjectNode before = bloodSheet("test-fear-brace-card", "test-rise-card");
        before.putObject("description").put("Notes", "d".repeat(70_000));
        before.putObject("armorTrack").put("on", 0).put("slots", 6);
        before.withObject("/stress").put("on", 3);
        store.saveSheet(campaign.getId(), "braced", before.toString());
        ObjectNode body = MAPPER.createObjectNode().put("actorId", "braced");
        ObjectNode damage = body.putObject("incomingDamage").put("report", "Damage taken.");
        ObjectNode next = before.deepCopy();
        next.withObject("/armorTrack").put("on", 1);
        next.withObject("/hp").put("on", 1);
        next.withObject("/stress").put("on", 2);
        damage.set("sheet", next);
        ObjectNode input = damage.putObject("input").put("damage", 12).put("type", "physical").put("armor", true);
        // Both cards are v2 in the live catalog; a rule's ID is mitigation-<option id>.
        input.putArray("selected").add("card:Test Fear Brace/mitigation-octarine");
        ObjectNode result = damage.putObject("result").put("armorUsed", 1).put("armorMarked", 1).put("hp", 1).put("final", 1);
        var applied = result.putArray("applied");
        applied.addObject().put("key", "card:Test Fear Brace").put("id", "mitigation-octarine");
        applied.addObject().put("key", "card:Test Rise Card").put("id", "mitigation-rise");
        int fear = campaign.getFear();
        String cookie = cookie();
        assertTrue(MAPPER.writeValueAsBytes(body).length > 65536);
        ObjectNode oversizedSheet = body.deepCopy();
        ((ObjectNode) oversizedSheet.path("incomingDamage").path("sheet").path("description")).put("Notes", "s".repeat(SheetStore.MAX_SHEET_BYTES));
        var rejectedSheet = featureHttp(cookie, oversizedSheet);
        assertEquals(413, rejectedSheet.statusCode());
        assertEquals("Sheet is too large", MAPPER.readTree(rejectedSheet.body()).path("error").asText());
        ObjectNode oversizedMetadata = body.deepCopy();
        ((ObjectNode) oversizedMetadata.path("incomingDamage")).put("report", "m".repeat(65536));
        assertEquals(413, featureHttp(cookie, oversizedMetadata).statusCode());
        assertEquals(fear, campaign.getFear());
        assertEquals(before, MAPPER.readTree(store.loadSheet(campaign.getId(), "braced")));
        var response = featureHttp(cookie, body);
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(fear + 1, campaign.getFear());
        assertTrue(dmMessages.stream().anyMatch(m -> m.path("actorId").asText().equals("braced") && m.path("incomingDamage").asBoolean()));
        assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "braced")).path("stress").path("on").asInt());
        assertEquals(400, featureHttp(cookie, body).statusCode());
        assertEquals(fear + 1, campaign.getFear());
    }

    /**
     * End to end: an after-roll rule's repostRoll (v2 multi-target dice, Deathrun's continuation) makes the batch post
     * the roll in chat again without the chosen dice. The new roll is the batch's own result (no host round trip before it),
     * persisted with the claim on the original in one transaction, delivered to the roll's recipients, and a repeat on the same
     * roll is rejected by the claim. The reused card is a differently named feature with other parameters (two dice, a label).
     */
    @Test
    void repostRollPostsTheRollAgainWithoutTheChosenDiceInTheBatchTransaction() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("hero").name("Hero").ownerId(playerId()).build());
        ObjectNode hero = communitySheet(COMMUNITY);
        hero.putArray("loadout").add(claimsCard("Chain Lightning", "chain", MAPPER.readTree("""
                {"rules":[{"id":"arc","label":"Arc to the next target","trigger":{"type":"roll","phase":"after","on":"damage","activation":"optional"},
                  "presentation":{"noReport":true},
                  "steps":[{"type":"repostRoll","where":{"expr":"die.kept"},"count":2,"prompt":"Remove two dice","label":"Chain Lightning arc",
                    "consequence":"Arcs on with {result} damage.","as":"left","unavailable":"Chain Lightning: no dice are left to remove"}]}]}""")));
        store.saveSheet(campaign.getId(), "hero", hero.toString());
        compendiumDir = null;
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            ws.sendText("""
                    {"type":"roll","expression":"4d10+3","source":"damage","actorId":"hero","label":"Lightning damage",
                    "contributions":[{"label":"Lightning","expression":"4d10"},{"label":"Bonus","expression":"3"}]}
                    """, true).join();
            JsonNode roll = inbox.next("roll");
            java.util.function.Supplier<ObjectNode> batch = () -> {
                ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "hero").put("rule", "arc")
                        .put("label", "Arc to the next target");
                request.putObject("source").put("key", "chain").put("name", "Chain Lightning");
                request.putObject("sources").putObject("chain").putNull("expected").put("kind", "card").put("name", "Chain Lightning");
                ObjectNode op = request.putArray("operations").addObject().put("type", "repostRoll").put("source", "chain")
                        .put("from", "event-roll").put("label", "Chain Lightning arc").put("consequence", "Arcs on with {result} damage.");
                op.putArray("dice").add(0).add(2);
                request.putArray("reports");
                ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
                reference.set("rolls", roll.path("rolls").deepCopy());
                reference.set("total", roll.path("total").deepCopy());
                return request;
            };
            var applied = automationBatchHttp(cookie, batch.get());
            assertEquals(200, applied.statusCode(), applied.body());
            JsonNode arc = inbox.next("roll");
            int removed = roll.path("rolls").get(0).asInt() + roll.path("rolls").get(2).asInt();
            assertEquals(roll.path("total").asInt() - removed, arc.path("total").asInt());
            assertEquals("2d10+3", arc.path("expression").asText());
            assertEquals(List.of(roll.path("rolls").get(1).asInt(), roll.path("rolls").get(3).asInt()),
                    List.of(arc.path("rolls").get(0).asInt(), arc.path("rolls").get(1).asInt()));
            assertEquals("Chain Lightning arc", arc.path("label").asText());
            assertEquals("Arcs on with " + arc.path("total").asInt() + " damage.", arc.path("featureRoll").path("consequence").asText());
            assertEquals("Chain Lightning", arc.path("featureRoll").path("name").asText());
            assertEquals("damage", arc.path("source").asText());
            assertEquals("hero", arc.path("actorId").asText());
            assertTrue(arc.path("id").asLong() > roll.path("id").asLong());
            assertEquals(arc.path("total"), savedRoll(arc).path("total"));
            assertEquals("[\"hero:v2:chain:arc\"]", savedRoll(roll).path("featureUses").toString());
            assertEquals(roll.path("total"), savedRoll(roll).path("total"));
            // The claim keeps the same roll from being continued twice.
            assertEquals(409, automationBatchHttp(cookie, batch.get()).statusCode());
            // The reposted roll can be continued in turn, from its own faces.
            ObjectNode next = batch.get();
            ((ObjectNode) next.path("roll")).put("id", arc.path("id").asLong()).put("ts", arc.path("ts").asLong())
                    .set("rolls", arc.path("rolls").deepCopy());
            ((ObjectNode) next.path("roll")).set("total", arc.path("total").deepCopy());
            ((com.fasterxml.jackson.databind.node.ArrayNode) next.path("operations").get(0).path("dice")).set(1, 1);
            var last = automationBatchHttp(cookie, next);
            assertEquals(400, last.statusCode(), "removing both remaining dice leaves the entry without dice: " + last.body());
        } finally {
            ws.abort();
        }
    }

    @Test
    void sacredResonanceDoublesMatchingBonusDiceAndKeepsBreakdownConsistent() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            inbox.next("hello");
            ObjectNode msg = MAPPER.createObjectNode().put("type", "roll").put("expression", "2d1+1d1+9+0").put("source", "damage");
            msg.putObject("damageRules").put("matchingDice", true);
            var contributions = msg.putArray("contributions");
            contributions.addObject().put("label", "Weapon").put("expression", "2d1");
            contributions.addObject().put("label", "Bonus dice").put("expression", "1d1");
            contributions.addObject().put("label", "Flat modifier").put("expression", "9");
            // The matching-dice option's own contribution is marked; the bonus shows under its label.
            ObjectNode anchor = contributions.addObject().put("label", "Sacred Resonance").put("expression", "0").put("matchingDice", true);
            ws.sendText(msg.toString(), true).join();
            JsonNode result = inbox.next("roll");
            assertEquals(15, result.path("total").asInt());
            assertEquals(2, result.path("breakdown").path(0).path("total").asInt());
            assertEquals(1, result.path("breakdown").path(1).path("total").asInt());
            assertEquals(9, result.path("breakdown").path(2).path("total").asInt());
            assertEquals("Sacred Resonance", result.path("breakdown").path(3).path("label").asText());
            assertEquals(3, result.path("breakdown").path(3).path("total").asInt());
            assertEquals(1, result.path("rolls").path(0).asInt());
            assertFalse(result.path("breakdown").path(1).has("notes"));
            anchor.put("label", "Divine Wielder - Sacred Resonance");
            ws.sendText(msg.toString(), true).join();
            result = inbox.next("roll");
            assertEquals(4, result.path("breakdown").size());
            assertEquals("Divine Wielder - Sacred Resonance", result.path("breakdown").path(3).path("label").asText());
            assertEquals(3, result.path("breakdown").path(3).path("total").asInt());
            int sum = 0;
            for (JsonNode detail : result.path("breakdown")) sum += detail.path("total").asInt();
            assertEquals(result.path("total").asInt(), sum);
            msg.remove("damageRules");
            ws.sendText(msg.toString(), true).join();
            assertEquals(12, inbox.next("roll").path("total").asInt());
            msg.put("expression", "4d8");
            msg.putObject("damageRules").put("matchingDice", true);
            contributions.removeAll();
            contributions.addObject().put("label", "Weapon").put("expression", "4d8");
            contributions.addObject().put("label", "Divine Wielder - Sacred Resonance").put("expression", "0").put("matchingDice", true);
            diceSeed(25332);
            ws.sendText(msg.toString(), true).join();
            result = inbox.next("roll");
            assertEquals(MAPPER.readTree("[4,4,3,2]"), result.path("rolls"));
            assertEquals(13, result.path("breakdown").path(0).path("total").asInt());
            assertEquals(8, result.path("breakdown").path(1).path("total").asInt());
            assertEquals(21, result.path("total").asInt());
            assertEquals(result, store.historyTail(campaign.getId(), 1).getLast());

            msg.put("expression", "(4d8)*2");
            ((ObjectNode) contributions.get(0)).put("expression", "(4d8)*2");
            ((ObjectNode) contributions.get(1)).put("expression", "(0)*2");
            diceSeed(25332);
            ws.sendText(msg.toString(), true).join();
            result = inbox.next("roll");
            assertEquals(26, result.path("breakdown").path(0).path("total").asInt());
            assertEquals(16, result.path("breakdown").path(1).path("total").asInt());
            assertEquals(42, result.path("total").asInt());
        } finally { ws.abort(); }
    }

    /** A transformation whose roll option makes the Fear Die a d20. */
    private static final String FEAR_D20 = "Test Fear D20 Transformation";

    @Test
    void fearD20RollsKeepDualityAndRewardClaimsWithEitherHopeDie() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("vampire").name("Vampire").ownerId(playerId()).build());
        ObjectNode sheet = transformationSheet(FEAR_D20);
        store.saveSheet(campaign.getId(), "vampire", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            for (int hopeSides : List.of(12, 20)) {
                sheet = transformationSheet(FEAR_D20);
                store.saveSheet(campaign.getId(), "vampire", sheet.toString());
                long seed = 0;
                while (true) {
                    java.util.Random random = new java.util.Random(seed);
                    if (random.nextInt(hopeSides) >= random.nextInt(20)) break;
                    seed++;
                }
                diceSeed(seed);
                String expression = "1d" + hopeSides + "+1d20+2";
                ws.sendText(MAPPER.createObjectNode().put("type", "roll").put("kind", "duality")
                        .put("expression", expression).put("source", "action").put("actorId", "vampire").toString(), true).join();
                JsonNode roll = inbox.next("roll");
                assertEquals("duality", roll.path("kind").asText());
                assertTrue(roll.path("rewardClaimed").isBoolean());
                var response = rewardHttp(cookie, "vampire", roll);
                assertEquals(200, response.statusCode(), response.body());
                assertEquals(400, rewardHttp(cookie, "vampire", roll).statusCode());
            }
        } finally { ws.abort(); }
    }

    @Test
    void comboAndFirstStrikeEachHaveOneDamageRowWithTheirOwnSource() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            for (String name : List.of("Combo Strike", "Combo Strike - Flow State: Combo Strike", "First Strike (double damage)")) {
                boolean doubled = name.startsWith("First Strike");
                ObjectNode msg = MAPPER.createObjectNode().put("type", "roll").put("source", "damage")
                        .put("expression", doubled ? "(1d8+3+0)*2" : "1d8+3+0");
                ArrayNode parts = msg.putArray("contributions");
                parts.addObject().put("label", "Sword damage").put("expression", doubled ? "(1d8)*2" : "1d8");
                parts.addObject().put("label", "Sword damage bonus").put("expression", doubled ? "(3)*2" : "3");
                ObjectNode selected = parts.addObject().put("label", name).put("expression", doubled ? "(0)*2" : "0");
                selected.putObject("rollSource").put("name", doubled ? "First Strike" : "Combo Strike")
                        .put("text", "Original feature rules").put("source", "Class");
                if (doubled) {
                    for (JsonNode part : parts) {
                        ((ObjectNode) part).putArray("notes").addObject()
                                .put("label", name).put("impact", "Double the rolled damage total");
                        ((ObjectNode) part).putObject("doublingOption").put("label", "First Strike").putArray("options").add(name);
                    }
                } else {
                    msg.putObject("damageRules").put("comboDie", 4);
                    selected.put("combo", "Combo Strike rolls");
                }
                ws.sendText(msg.toString(), true).join();
                JsonNode result = inbox.next("roll");
                assertEquals(3, result.path("breakdown").size(), result.toString());
                JsonNode feature = result.path("breakdown").path(2);
                assertEquals(doubled ? "First Strike" : "Combo Strike rolls", feature.path("label").asText());
                assertEquals(doubled ? "First Strike" : "Combo Strike", feature.path("rollSource").path("name").asText());
                assertEquals("Original feature rules", feature.path("rollSource").path("text").asText());
                assertTrue(feature.path("total").asInt() > 0);
                assertEquals(3, result.path("breakdown").path(1).path("total").asInt());
                int total = 0;
                for (JsonNode part : result.path("breakdown")) total += part.path("total").asInt();
                assertEquals(result.path("total").asInt(), total);
                if (doubled) assertEquals(result.path("breakdown").path(0).path("total").asInt() + 3, feature.path("total").asInt());
            }
        } finally { ws.abort(); }
    }

    @Test
    void extraWeaponRuleDiceRetainTheFeatureSourceRatherThanTheWeapon() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            ObjectNode msg = MAPPER.createObjectNode().put("type", "roll").put("source", "damage").put("expression", "1d1");
            msg.putArray("contributions").addObject().put("label", "Weapon").put("expression", "1d1");
            ObjectNode rule = msg.putObject("damageRules").putObject("weaponRules").put("onesBonus", 10).put("label", "Rampage");
            rule.putObject("rollSource").put("name", "Rampage").put("text", "Rampage rules").put("source", "Beastform");
            ws.sendText(msg.toString(), true).join();
            JsonNode result = inbox.next("roll");
            JsonNode extra = result.path("breakdown").path(1);
            assertEquals(TextCatalog.sharedText("roll.breakdown.extraDice", java.util.Map.of("label", "Rampage")), extra.path("label").asText());
            assertEquals("Rampage", extra.path("rollSource").path("name").asText());
            assertTrue(extra.path("total").asInt() > 0);
            assertEquals(1 + extra.path("total").asInt(), result.path("total").asInt());
        } finally { ws.abort(); }
    }

    @Test
    void markedComboAndMatchingContributionsMayCarryTheirOwnValue() throws Exception {
        // The browser marks a combo or matching-dice option's own contribution, which may add a modifier too.
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            ObjectNode msg = MAPPER.createObjectNode().put("type", "roll").put("source", "damage").put("expression", "1d8+2");
            msg.putObject("damageRules").put("comboDie", 4);
            ArrayNode parts = msg.putArray("contributions");
            parts.addObject().put("label", "Sword").put("expression", "1d8");
            parts.addObject().put("label", "Ward - Option").put("expression", "2").put("combo", "Combo Strike rolls");
            ws.sendText(msg.toString(), true).join();
            JsonNode result = inbox.next("roll");
            JsonNode breakdown = result.path("breakdown");
            assertEquals(3, breakdown.size(), result.toString());
            assertEquals("Ward - Option", breakdown.path(1).path("label").asText());
            assertEquals(2, breakdown.path(1).path("total").asInt());
            assertFalse(breakdown.path(1).has("comboDice"));
            assertEquals("Combo Strike rolls", breakdown.path(2).path("label").asText());
            assertTrue(breakdown.path(2).path("comboDice").asBoolean());
            assertTrue(result.path("markedEntries").asBoolean());
            int sum = 0;
            for (JsonNode detail : breakdown) sum += detail.path("total").asInt();
            assertEquals(result.path("total").asInt(), sum);

            msg = MAPPER.createObjectNode().put("type", "roll").put("source", "damage").put("expression", "2d1+2");
            msg.putObject("damageRules").put("matchingDice", true);
            parts = msg.putArray("contributions");
            parts.addObject().put("label", "Weapon").put("expression", "2d1");
            parts.addObject().put("label", "Divine Wielder - Sacred Resonance").put("expression", "2").put("matchingDice", true);
            ws.sendText(msg.toString(), true).join();
            result = inbox.next("roll");
            breakdown = result.path("breakdown");
            assertEquals(2, breakdown.size(), result.toString());
            assertEquals("Divine Wielder - Sacred Resonance", breakdown.path(1).path("label").asText());
            assertTrue(breakdown.path(1).path("total").asInt() > 2);
            assertEquals(result.path("total").asInt(), breakdown.path(0).path("total").asInt() + breakdown.path(1).path("total").asInt());

            // A request without a marked contribution is refused (the current browser always sends one).
            ((ObjectNode) parts.get(1)).remove("matchingDice");
            ws.sendText(msg.toString(), true).join();
            assertTrue(inbox.next("error").toString().contains("Invalid roll contribution"));
        } finally { ws.abort(); }
        // In a roll with marked entries an unmarked entry is never Combo Dice, whatever its label; older rolls keep the label read.
        JsonNode entry = MAPPER.readTree("{\"label\":\"Combo Strike - Flow State\",\"rolls\":[]}");
        assertFalse(PostedRollEdits.isComboEntry(MAPPER.readTree("{\"markedEntries\":true}"), entry));
        assertTrue(PostedRollEdits.isComboEntry(MAPPER.createObjectNode(), entry));
        assertTrue(PostedRollEdits.isComboEntry(MAPPER.readTree("{\"markedEntries\":true}"),
                MAPPER.readTree("{\"label\":\"Anything\",\"comboDice\":true}")));
    }

    @Test
    void comboSourceKeepsHostDiceOrderWhenAnotherBonusFollowsItsSelection() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            ObjectNode msg = MAPPER.createObjectNode().put("type", "roll").put("source", "damage").put("expression", "1d8+0+1d6");
            msg.putObject("damageRules").put("comboDie", 4);
            ArrayNode parts = msg.putArray("contributions");
            parts.addObject().put("label", "Sword").put("expression", "1d8");
            parts.addObject().put("label", "Combo Strike").put("expression", "0").put("combo", "Combo Strike rolls")
                    .putObject("rollSource").put("name", "Combo Strike").put("text", "Combo rules").put("source", "Brawler");
            parts.addObject().put("label", "Sneak Attack").put("expression", "1d6");
            ws.sendText(msg.toString(), true).join();
            JsonNode result = inbox.next("roll");
            assertEquals("Sneak Attack", result.path("breakdown").path(1).path("label").asText());
            assertEquals("Combo Strike rolls", result.path("breakdown").path(2).path("label").asText());
            ArrayNode faces = MAPPER.createArrayNode();
            for (JsonNode detail : result.path("breakdown")) for (JsonNode face : detail.path("rolls")) faces.add(face);
            assertEquals(result.path("rolls"), faces);
        } finally { ws.abort(); }
    }

    @Test
    void damageRowsMergeRepeatedSourcesAndRejectInvalidSourceDescriptions() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            ObjectNode msg = MAPPER.createObjectNode().put("type", "roll").put("source", "damage").put("expression", "1d8+1d6+2");
            ArrayNode parts = msg.putArray("contributions");
            parts.addObject().put("label", "Sword").put("expression", "1d8");
            for (String expression : List.of("1d6", "2")) {
                parts.addObject().put("label", "Feature").put("expression", expression)
                        .putObject("rollSource").put("name", "Feature").put("text", "Rules").put("source", "Class");
            }
            ws.sendText(msg.toString(), true).join();
            JsonNode result = inbox.next("roll");
            assertEquals(2, result.path("breakdown").size());
            JsonNode feature = result.path("breakdown").path(1);
            assertEquals("1d6+2", feature.path("expression").asText());
            assertEquals(feature.path("rolls").path(0).asInt() + 2, feature.path("total").asInt());
            assertEquals("Rules", feature.path("rollSource").path("text").asText());
            ((ObjectNode) parts.get(1).path("rollSource")).put("name", "");
            ws.sendText(msg.toString(), true).join();
            assertTrue(inbox.next("error").path("message").asText().contains("roll source"));
        } finally { ws.abort(); }
    }

    @Test
    void brawlerDamageResolvesExactingThenUnmodifiedComboOnHostWithAccurateBreakdown() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            inbox.next("hello");
            diceSeed(42);
            ObjectNode msg = MAPPER.createObjectNode().put("type", "roll").put("expression", "2d8+2d6+3+0").put("source", "damage");
            // The browser names the maximum-ones note by the damage rules that set it.
            msg.putObject("damageRules").put("maximumOnes", true).put("maximumOnesLabel", "Exacting").put("comboDie", 4);
            msg.putArray("contributions").addObject().put("label", "Strike").put("expression", "2d8+2d6+3");
            ((ArrayNode) msg.path("contributions")).addObject().put("label", "Combo Strike").put("expression", "0").put("combo", "Combo Strike rolls");
            ws.sendText(msg.toString(), true).join();
            JsonNode result = inbox.next("roll");
            assertTrue(result.toString().contains("{\"label\":\"Exacting\",\"impact\":\"" + TextCatalog.sharedText("damage.note.maximumOnes") + "\"}"),
                    result.toString());
            int total = 0;
            for (JsonNode part : result.path("breakdown")) total += part.path("total").asInt();
            assertEquals(result.path("total").asInt(), total);
            assertEquals(2, result.path("breakdown").size());
            JsonNode combo = result.path("breakdown").path(1);
            int count = combo.path("rolls").size();
            assertTrue(count >= 2);
            assertTrue(combo.path("rolls").path(count - 1).asInt() < combo.path("rolls").path(count - 2).asInt());
            int sum = 0;
            for (JsonNode face : combo.path("rolls")) sum += face.asInt();
            assertEquals(sum, combo.path("total").asInt());
            msg.put("source", "attack").put("kind", "duality");
            ws.sendText(msg.toString(), true).join();
            assertTrue(inbox.next("error").toString().contains("only to damage"));
        } finally { ws.abort(); }
    }

    @Test
    void reloadingRollsAfterNewAttacksUnloadsOnOneAndBlocksUntilReloaded() throws Exception {
        weaponSheet("test-reloading-weapon");
        String weapon = TestCatalogs.entry("weapons", "test-reloading-weapon").path("name").asText();
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            String attack = """
                    {"type":"roll","kind":"duality","expression":"2d12","source":"attack,trait:Finesse,action","actorId":"gunner","weapon":"%s"}
                    """.formatted(weapon);
            diceSeed(seedFor(random -> { random.nextInt(12); random.nextInt(12); return random.nextInt(6) != 0; }));
            ws.sendText(attack, true).join();
            JsonNode loaded = inbox.next("roll");
            assertEquals(TextCatalog.sharedText("roll.reloading.loaded", java.util.Map.of("dice", "d6", "result", loaded.path("featureRoll").path("result").asInt(), "weapon", weapon)),
                    loaded.path("featureRoll").path("consequence").asText(), loaded.toString());
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "gunner")).path("effects").size());

            diceSeed(seedFor(random -> { random.nextInt(12); random.nextInt(12); return random.nextInt(6) == 0; }));
            ws.sendText(attack, true).join();
            JsonNode unloaded = inbox.next("roll");
            assertEquals(TextCatalog.sharedText("roll.reloading.unloaded", java.util.Map.of("dice", "d6", "result", 1, "weapon", weapon)),
                    unloaded.path("featureRoll").path("consequence").asText(), unloaded.toString());
            JsonNode effect = MAPPER.readTree(store.loadSheet(campaign.getId(), "gunner")).path("effects").path(0);
            assertEquals(weapon, effect.path("unloadedWeapon").asText());
            // A v2 instance whose Reload action rule spends 1 Stress and ends it (ReloadingUnloadedEffectTest).
            assertEquals(TextCatalog.sharedText("effect.unloaded.name", java.util.Map.of("weapon", weapon)), effect.path("key").asText());
            assertEquals("action-reload", effect.path("automation").path("rules").path(0).path("id").asText());
            assertTrue(effect.path("actions").isMissingNode());

            ws.sendText(attack, true).join();
            assertTrue(inbox.next("error").toString().contains(TextCatalog.sharedText("blocked.unloaded", java.util.Map.of("weapon", weapon))));
            ws.sendText(attack.replace("attack,trait", "attack,reroll,trait"), true).join();
            JsonNode reroll = inbox.next("roll");
            assertFalse(reroll.has("featureRoll"), "Rerolls of the same attack do not roll Reloading again");
        } finally { ws.abort(); }
    }

    /** Incoming damage with a hidden-roll mitigation (Unyielding Armor's Proficiency d6, a 6 saves an Armor Slot). */
    private ObjectNode hiddenRollDamage(ObjectNode before) throws Exception {
        ObjectNode body = MAPPER.createObjectNode().put("actorId", "steadfast");
        ObjectNode damage = body.putObject("incomingDamage");
        damage.put("report", "Damage taken.\n• " + dmmt.online.text.TextTemplates.damageUsed(dmmt.online.text.TextTemplates.armorUsed(1, 1))
                + "\n• " + dmmt.online.text.TextTemplates.damageUsed(dmmt.online.text.TextTemplates.mitigationUsed("Test Unyielding", null, List.of(1))));
        ObjectNode next = before.deepCopy();
        next.withObject("/armorTrack").put("on", 4);
        next.withObject("/hp").put("on", 5);
        damage.set("sheet", next);
        ObjectNode input = damage.putObject("input").put("damage", 8).put("type", "physical").put("armor", true);
        input.putArray("selected").add("effect:unyield/unyield");
        damage.putObject("result").put("armorUsed", 1).put("armorMarked", 1).put("hp", 1).put("final", 1)
                .putArray("applied").addObject().put("key", "effect:unyield").put("id", "unyield");
        return body;
    }

    /** Physical dice: a hidden-roll mitigation's dice are thrown and the damage is committed with their faces. */
    @Test
    void aHiddenRollMitigationsDiceAreThrownBeforeTheDamageCommits() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("steadfast").name("Steadfast").ownerId(playerId()).build());
        ObjectNode before = communitySheet(COMMUNITY);
        before.putObject("proficiency").put("on", 2);
        before.putArray("effects").add(MAPPER.readTree("""
                {"id":"unyield","key":"Test Unyielding","name":"Test Unyielding","kind":"buff","until":"manual","stacking":"replaceKey",
                 "source":"Test","params":{},"automation":{"rules":[{"id":"unyield","label":"Test Unyielding",
                   "trigger":{"type":"event","event":"damage.before","activation":"optional"},
                   "steps":[{"type":"damageGate","gate":"armorMarked"},
                            {"type":"damageDice","dice":{"count":{"expr":"actor.base.proficiency"},"sides":6},"success":6,"hidden":true},
                            {"type":"adjustDamage","operation":"saveArmor","amount":1}],
                   "texts":{"name":"Test Unyielding","option":"Test Unyielding"}}]}}
                """));
        store.saveSheet(campaign.getId(), "steadfast", before.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            var instant = featureHttp(cookie, hiddenRollDamage(before));
            assertEquals(200, instant.statusCode(), instant.body());
            assertTrue(inbox.all.stream().noneMatch(node -> "diceThrow".equals(node.path("type").asText())), "not ready: rolled at once");
            store.saveSheet(campaign.getId(), "steadfast", before.toString());

            diceReady(ws, inbox);
            var response = postAsync(cookie, "/api/feature", hiddenRollDamage(before));
            JsonNode thrown = inbox.next("diceThrow");
            int count = thrown.path("dice").size();
            assertTrue(count >= 1);
            assertTrue(thrown.path("dice").findValuesAsText("sides").stream().allMatch("6"::equals));
            assertFalse(response.isDone(), "the response waits for the dice");
            int[] faces = new int[count];
            java.util.Arrays.fill(faces, 2);
            faces[0] = 6;
            ws.sendText(diceResult(thrown, faces), true).join();
            var answered = response.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(200, answered.statusCode(), answered.body());
            // The 6 saved the Armor Slot the browser marked.
            assertEquals(3, MAPPER.readTree(store.loadSheet(campaign.getId(), "steadfast")).path("armorTrack").path("on").asInt());
            List<Integer> shown = new java.util.ArrayList<>();
            for (int face : faces) shown.add(face);
            String line = dmmt.online.text.TextTemplates.damageUsed(dmmt.online.text.TextTemplates.mitigationUsed("Test Unyielding", null, shown));
            assertTrue(inbox.all.stream().anyMatch(node -> node.path("text").asText().contains(line)), line);
        } finally { ws.abort(); }
    }

    /** Physical dice: a thrown attack with a Reloading weapon throws its reloading die with the attack's dice, after them. */
    @Test
    void aThrownReloadingAttackThrowsItsReloadingDieWithTheAttack() throws Exception {
        weaponSheet("test-reloading-weapon");
        String weapon = TestCatalogs.entry("weapons", "test-reloading-weapon").path("name").asText();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            inbox.next("hello");
            diceReady(ws, inbox);
            ws.sendText("""
                    {"type":"roll","kind":"duality","expression":"2d12","source":"attack,trait:Finesse,action","actorId":"gunner","weapon":"%s"}
                    """.formatted(weapon), true).join();
            JsonNode thrown = inbox.next("diceThrow");
            assertEquals(List.of("hope", "fear", "other"), thrown.path("dice").findValuesAsText("role"));
            assertEquals(6, thrown.path("dice").get(2).path("sides").asInt());
            ws.sendText(diceResult(thrown, 7, 3, 1), true).join();
            JsonNode roll = inbox.next("roll");
            assertEquals(2, roll.path("rolls").size());
            assertEquals(10, roll.path("total").asInt());
            assertEquals(TextCatalog.sharedText("roll.reloading.unloaded", java.util.Map.of("dice", "d6", "result", 1, "weapon", weapon)),
                    roll.path("featureRoll").path("consequence").asText(), roll.toString());
            assertEquals(weapon, MAPPER.readTree(store.loadSheet(campaign.getId(), "gunner")).path("effects").path(0).path("unloadedWeapon").asText());
        } finally { ws.abort(); }
    }

    @Test
    void weaponDamageRulesReplaceOnesAndAddExplodedDiceWithAccurateBreakdown() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            inbox.next("hello");
            diceSeed(seedFor(random -> random.nextInt(8) == 0 && random.nextInt(8) == 7));
            ObjectNode msg = MAPPER.createObjectNode().put("type", "roll").put("expression", "2d8+9").put("source", "damage");
            msg.putObject("damageRules").putObject("weaponRules").put("onesAs", 8).put("label", "Serrated");
            msg.putArray("contributions").addObject().put("label", "Curved Dagger damage").put("expression", "2d8+9");
            ws.sendText(msg.toString(), true).join();
            JsonNode serrated = inbox.next("roll");
            assertEquals(List.of(8, 8), List.of(serrated.path("rolls").path(0).asInt(), serrated.path("rolls").path(1).asInt()));
            assertEquals(25, serrated.path("total").asInt());
            assertTrue(serrated.path("breakdown").path(0).path("notes").toString().contains("Serrated"));

            diceSeed(seedFor(random -> random.nextInt(10) == 9 && random.nextInt(10) != 9));
            msg = MAPPER.createObjectNode().put("type", "roll").put("expression", "2d10+6").put("source", "damage");
            msg.putObject("damageRules").putObject("weaponRules").put("explode", "once").put("label", "Brutal");
            msg.putArray("contributions").addObject().put("label", "Knuckle Blades damage").put("expression", "2d10+6");
            ws.sendText(msg.toString(), true).join();
            JsonNode brutal = inbox.next("roll");
            assertEquals(3, brutal.path("rolls").size());
            assertEquals(TextCatalog.sharedText("roll.breakdown.extraDice", java.util.Map.of("label", "Brutal")), brutal.path("breakdown").path(1).path("label").asText());
            int total = 0;
            for (JsonNode part : brutal.path("breakdown")) total += part.path("total").asInt();
            assertEquals(brutal.path("total").asInt(), total);

            msg.withObject("/damageRules/weaponRules").put("explode", "sometimes");
            ws.sendText(msg.toString(), true).join();
            assertTrue(inbox.next("error").toString().contains("weapon damage rules"));

            diceSeed(seedFor(random -> random.nextInt(10) == 0 && random.nextInt(10) != 0));
            msg = MAPPER.createObjectNode().put("type", "roll").put("expression", "2d10+4").put("source", "damage");
            msg.putObject("damageRules").putObject("weaponRules").put("onesBonus", 10).put("label", "Rampage");
            msg.putArray("contributions").addObject().put("label", "Beastform: Powerful Beast damage").put("expression", "2d10+4");
            ws.sendText(msg.toString(), true).join();
            JsonNode rampage = inbox.next("roll");
            assertEquals(3, rampage.path("rolls").size());
            assertEquals(1, rampage.path("rolls").path(0).asInt());
            assertEquals(TextCatalog.sharedText("roll.breakdown.extraDice", java.util.Map.of("label", "Rampage")), rampage.path("breakdown").path(1).path("label").asText());
            total = 0;
            for (JsonNode part : rampage.path("breakdown")) total += part.path("total").asInt();
            assertEquals(rampage.path("total").asInt(), total);

            msg.withObject("/damageRules/weaponRules").put("onesBonus", 1);
            ws.sendText(msg.toString(), true).join();
            assertTrue(inbox.next("error").toString().contains("weapon damage rules"));
        } finally { ws.abort(); }
    }

    @Test
    void reactionRollsCannotClaimHopeOrCriticalStressRecoveryEvenWithLegacyRewardMarker() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Hero").ownerId(playerId()).build());
        rewardSheet(3, 2);
        String cookie = cookie();
        for (int fear : new int[]{3, 10}) {
            ObjectNode roll = rewardRoll(5100 + fear, 10, fear);
            roll.put("source", "trait:Agility,reaction");
            store.replaceHistoryEntry(campaign.getId(), roll.path("id").asLong(), 1234, roll);
            var response = rewardHttp(cookie, "reward-actor", roll);
            assertEquals(400, response.statusCode());
            assertTrue(response.body().contains("Reaction rolls"), response.body());
        }
        JsonNode sheet = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        assertEquals(3, sheet.path("hope").path("on").asInt());
        assertEquals(2, sheet.path("stress").path("on").asInt());
    }

    @Test
    void rollRewardsValidateOutcomeOwnershipCapsAndPersistOneClaimAcrossReloads() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Hero").ownerId(playerId()).build());
        rewardSheet(3, 2);
        String cookie = cookie();
        ObjectNode hope = rewardRoll(5001, 10, 3);
        ObjectNode stale = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        assertEquals(200, rewardHttp(cookie, "reward-actor", hope).statusCode());
        assertEquals(4, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("hope").path("on").asInt());
        assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("stress").path("on").asInt());
        assertEquals(400, rewardHttp(cookie, "reward-actor", hope).statusCode());
        assertTrue(new CampaignStore(store.root()).historyTail(campaign.getId(), 20).getFirst().path("rewardClaimed").asBoolean());
        var staleSave = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/reward-actor"))
                .header("Cookie", cookie).PUT(HttpRequest.BodyPublishers.ofString(stale.toString())).build();
        assertEquals(409, http.send(staleSave, HttpResponse.BodyHandlers.ofString()).statusCode());

        assertEquals(400, rewardHttp(cookie, "reward-actor", rewardRoll(5002, 2, 11)).statusCode());
        ObjectNode converted = rewardRoll(5003, 2, 11);
        converted.put("outcome", "hope");
        store.replaceHistoryEntry(campaign.getId(), 5003, 1234, converted);
        assertEquals(200, rewardHttp(cookie, "reward-actor", converted).statusCode());
        assertEquals(5, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("hope").path("on").asInt());

        ObjectNode nonDuality = rewardRoll(5004, 10, 3);
        nonDuality.put("kind", "dice");
        store.replaceHistoryEntry(campaign.getId(), 5004, 1234, nonDuality);
        assertEquals(400, rewardHttp(cookie, "reward-actor", nonDuality).statusCode());
        ObjectNode legacy = rewardRoll(5005, 10, 3);
        legacy.remove("rewardClaimed");
        store.replaceHistoryEntry(campaign.getId(), 5005, 1234, legacy);
        assertEquals(400, rewardHttp(cookie, "reward-actor", legacy).statusCode());
        ObjectNode otherRoller = rewardRoll(5006, 10, 3);
        otherRoller.put("fromId", "someone-else");
        store.replaceHistoryEntry(campaign.getId(), 5006, 1234, otherRoller);
        assertEquals(400, rewardHttp(cookie, "reward-actor", otherRoller).statusCode());
        assertEquals(400, rewardHttp(cookie, "not-owned", hope).statusCode());

        rewardSheet(6, 2);
        ObjectNode capped = rewardRoll(5007, 10, 3);
        assertEquals(400, rewardHttp(cookie, "reward-actor", capped).statusCode());
        assertFalse(store.historyTail(campaign.getId(), 20).getLast().path("rewardClaimed").asBoolean());
        ObjectNode critical = rewardRoll(5008, 8, 8);
        assertEquals(200, rewardHttp(cookie, "reward-actor", critical).statusCode());
        JsonNode sheet = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        assertEquals(6, sheet.path("hope").path("on").asInt());
        assertEquals(1, sheet.path("stress").path("on").asInt());
        assertEquals(400, rewardHttp(cookie, "reward-actor", critical).statusCode());
        rewardSheet(6, 0);
        assertEquals(400, rewardHttp(cookie, "reward-actor", rewardRoll(5009, 8, 8)).statusCode());
        rewardSheet(5, 1);
        assertEquals(200, rewardHttp(cookie, "reward-actor", rewardRoll(5010, 8, 8)).statusCode());
        sheet = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        assertEquals(6, sheet.path("hope").path("on").asInt());
        assertEquals(0, sheet.path("stress").path("on").asInt());
    }

    @Test
    void newDualityRollAdvertisesRewardAndClaimSynchronizesChatAndSheet() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Hero").ownerId(playerId()).build());
        rewardSheet(0, 2);
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            ws.sendText("""
                    {"type":"roll","kind":"duality","expression":"2d12","source":"trait:Agility,reaction","actorId":"reward-actor"}
                    """, true).join();
            JsonNode reaction = inbox.next("roll");
            assertEquals("trait:Agility,reaction", reaction.path("source").asText());
            assertEquals("duality", reaction.path("kind").asText());
            assertFalse(reaction.has("rewardClaimed"));
            assertEquals(400, rewardHttp(cookie, "reward-actor", reaction).statusCode());
            JsonNode roll = null;
            for (int attempt = 0; attempt < 50; attempt++) {
                ws.sendText("""
                        {"type":"roll","kind":"duality","expression":"2d12","source":"action","actorId":"reward-actor"}
                        """, true).join();
                JsonNode message = inbox.next("roll");
                assertTrue(message.path("rewardClaimed").isBoolean());
                if (message.path("rolls").path(0).asInt() >= message.path("rolls").path(1).asInt()) {
                    roll = message;
                    break;
                }
            }
            assertNotNull(roll);
            assertEquals(0, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("hope").path("on").asInt());
            assertEquals(200, rewardHttp(cookie, "reward-actor", roll).statusCode());
            assertEquals(1, MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor")).path("hope").path("on").asInt());
            JsonNode update = inbox.next("rollUpdate");
            assertTrue(update.path("rewardClaimed").asBoolean());
            assertEquals(roll.path("id"), update.path("id"));
            assertTrue(dmMessages.stream().anyMatch(m -> "rollUpdate".equals(m.path("type").asText())
                    && m.path("rewardClaimed").asBoolean()));
        } finally { ws.abort(); }
    }

    @Test
    void simultaneousRewardClaimsGrantOnlyOnce() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("reward-actor").name("Hero").ownerId(playerId()).build());
        rewardSheet(0, 2);
        JsonNode roll = rewardRoll(6001, 7, 7);
        String cookie = cookie();
        ObjectNode body = MAPPER.createObjectNode().put("actorId", "reward-actor");
        body.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/roll-reward"))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
        var first = http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        var second = http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(List.of(200, 400), java.util.stream.Stream.of(first.join().statusCode(), second.join().statusCode()).sorted().toList());
        JsonNode sheet = MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        assertEquals(1, sheet.path("hope").path("on").asInt());
        assertEquals(1, sheet.path("stress").path("on").asInt());
        assertEquals(1, sheet.path("featureRevision").asInt());
    }

    @Test
    void hpRecoveryReportsKeepOnlyMeaningfulBreakdowns() {
        assertEquals("Cleared 1 HP.", FeatureSteps.hpRecoveryReport(1, MAPPER.valueToTree(1), 1));
        assertEquals("Cleared 0 HP.", FeatureSteps.hpRecoveryReport(0, MAPPER.valueToTree(" 1 "), 1));
        assertEquals("Cleared 1 HP (1d4 = 3).", FeatureSteps.hpRecoveryReport(1, MAPPER.valueToTree("1d4"), 3));
        assertEquals("Cleared 1 HP (@level = 2).", FeatureSteps.hpRecoveryReport(1, MAPPER.valueToTree("@level"), 2));
    }

    @Test
    void secretDmRollsAreMaskedForPlayersButKeptForTheDm() throws Exception {
        String cookie = cookie();
        Inbox inbox = new Inbox();
        connect(cookie, inbox);
        inbox.next("hello");
        assertEquals(null, server.dmRoll("2d6+3", null, true));
        JsonNode seen = inbox.next("roll");
        assertTrue(seen.path("secret").asBoolean());
        assertFalse(seen.has("secretReal"));
        assertEquals("2d6", seen.path("expression").asText());
        assertEquals(0, seen.path("total").asInt());
        assertEquals(2, seen.path("rolls").size());
        seen.path("rolls").forEach(r -> assertEquals(0, r.asInt()));

        JsonNode own = server.dmHistory(10).get(server.dmHistory(10).size() - 1);
        assertEquals("2d6+3", own.path("secretReal").path("expression").asText());
        assertTrue(own.path("secretReal").path("total").asInt() >= 5);

        assertEquals(null, server.dmRoll("1d20", null, false));
        JsonNode open = inbox.next("roll");
        assertFalse(open.path("secret").asBoolean());
        assertTrue(open.path("total").asInt() >= 1);
    }

    @Test
    void adversaryDamageRollsCarryTheirCardUnlessSecret() throws Exception {
        String cookie = cookie();
        Inbox inbox = new Inbox();
        connect(cookie, inbox);
        inbox.next("hello");
        AdversaryDamageRoll club = new AdversaryDamageRoll("Ogre", "Club", "physical", "Club: 2d10+4 phy");
        assertNull(server.dmRoll("2d10+4", null, false, club));
        JsonNode open = inbox.next("roll");
        assertEquals("damage", open.path("source").asText());
        assertEquals("physical", open.path("damageType").asText());
        assertTrue(open.path("label").asText().contains("Ogre") && open.path("label").asText().contains("Club"));
        assertEquals("Ogre", open.path("rollSource").path("name").asText());
        assertEquals("Club: 2d10+4 phy", open.path("rollSource").path("text").asText());

        assertNull(server.dmRoll("2d10+4", null, true, club));
        JsonNode secret = inbox.next("roll");
        assertTrue(secret.path("secret").asBoolean());
        assertFalse(secret.has("source") || secret.has("label") || secret.has("damageType") || secret.has("rollSource"));
        // Only the "Take damage" button's values reach players: the real total and the damage type, never the dice.
        assertFalse(secret.has("secretReal"));
        assertEquals(0, secret.path("total").asInt());
        assertTrue(secret.path("takeDamage").path("damage").asInt() >= 6);
        assertEquals("physical", secret.path("takeDamage").path("damageType").asText());
        assertEquals(2, secret.path("takeDamage").size());
    }

    @Test
    void adversaryDamageTypeComesFromTheStatblockText() {
        assertEquals("physical", AdversaryDamageRoll.damageTypeOf("2d10+4 phy"));
        assertEquals("magic", AdversaryDamageRoll.damageTypeOf("2d6+3 magic damage"));
        assertEquals("physical", AdversaryDamageRoll.damageTypeOf("1d8 direct Physical damage"));
        assertNull(AdversaryDamageRoll.damageTypeOf("1d10+2"));
        assertNull(AdversaryDamageRoll.damageTypeOf("1d6 physique"));
    }

    @Test
    void maskExpressionKeepsOnlyDiceTerms() {
        assertEquals("2d6+1d8kh1", DiceService.maskExpression("2d6+4+1d8kh1"));
        assertEquals("?", DiceService.maskExpression("5"));
    }

    @Test
    void keptDiceCapabilityAllowsDamageAndPreservesStrictDualityShape() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        inbox.next("hello");
        inbox.next("snapshot");
        try {
            ws.sendText("""
                    {"type":"roll","expression":"4d6kh3+6","label":"Powerful damage","contributions":[
                      {"label":"Powerful weapon","expression":"4d6kh3"},
                      {"label":"Weapon modifier","expression":"6"}]}
                    """, true).join();
            JsonNode result = inbox.next("roll");
            assertEquals(4, result.path("rolls").size());
            List<Integer> values = new ArrayList<>();
            result.path("rolls").forEach(value -> values.add(value.asInt()));
            int keptSum = values.stream().mapToInt(Integer::intValue).sum()
                    - values.stream().mapToInt(Integer::intValue).min().orElseThrow();
            assertEquals(keptSum + 6, result.path("total").asInt());
            assertEquals(result.path("rolls"), result.path("breakdown").get(0).path("rolls"));
            assertEquals(keptSum, result.path("breakdown").get(0).path("total").asInt());
            assertEquals(6, result.path("breakdown").get(1).path("total").asInt());
            assertEquals(result, store.historyTail(campaign.getId(), 1).getFirst());
            for (String expression : List.of("3d12kh2", "2d12+2d6kh1", "2d12kh2")) {
                ws.sendText(MAPPER.createObjectNode().put("type", "roll").put("expression", expression)
                        .put("kind", "duality").put("difficulty", 12).toString(), true).join();
                JsonNode notDuality = inbox.next("roll");
                assertFalse(notDuality.has("kind"));
                assertFalse(notDuality.has("difficulty"));
            }
            ws.sendText("{\"type\":\"roll\",\"expression\":\"4d6kh5\"}", true).join();
            assertTrue(inbox.next("error").path("message").asText().contains("Invalid dice"));
        } finally {
            ws.abort();
        }
    }

    @Test
    void rollSourceDescriptionsPersistReplayAndRejectInvalidFields() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        Inbox inbox = new Inbox();
        String cookie = cookie();
        WebSocket ws = connect(cookie, inbox);
        inbox.next("snapshot");
        try {
            ObjectNode source = MAPPER.createObjectNode().put("name", "Arcane Bolt")
                    .put("text", "Make a **Spellcast Roll**.").put("source", "Codex - Level 1 Spell");
            source.putObject("automation").put("untrusted", true);
            ObjectNode request = MAPPER.createObjectNode().put("type", "roll").put("expression", "2d12+2")
                    .put("kind", "duality").put("label", "Spellcast (Knowledge) - Arcane Bolt");
            request.set("rollSource", source);
            ws.sendText(request.toString(), true).join();
            JsonNode roll = inbox.next("roll");
            source.remove("automation");
            assertEquals(source, roll.path("rollSource"));
            assertEquals(2, roll.path("rolls").size());
            assertEquals(roll, store.historyTail(campaign.getId(), 1).getFirst());

            request.put("type", "chat").put("text", "Feature: rolled 1d4 [3]");
            ws.sendText(request.toString(), true).join();
            assertEquals(source, inbox.next("chat").path("rollSource"));
            Inbox late = new Inbox();
            WebSocket second = connect(cookie, late);
            try {
                JsonNode tail = late.next("snapshot").path("state").path("chatTail");
                assertEquals(2, tail.size());
                for (JsonNode entry : tail) assertEquals(source, entry.path("rollSource"));
            } finally { second.abort(); }

            for (String type : List.of("roll", "chat")) {
                request.put("type", type);
                for (JsonNode invalid : List.of(MAPPER.readTree("[]"),
                        source.deepCopy().put("name", ""),
                        source.deepCopy().put("name", "n".repeat(241)),
                        source.deepCopy().put("text", "x".repeat(16_001)),
                        source.deepCopy().put("source", 1))) {
                    request.set("rollSource", invalid);
                    ws.sendText(request.toString(), true).join();
                    assertTrue(inbox.next("error").path("message").asText().contains("roll source"));
                }
            }
            assertEquals(2, store.historyTail(campaign.getId(), 20).size());
        } finally { ws.abort(); }
    }

    @Test
    void rollsEchoRollButtonHints() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        inbox.next("snapshot");
        ws.sendText("{\"type\":\"roll\",\"expression\":\"2d6\",\"ref\":\"r1\",\"actorId\":\"a1\",\"source\":\"attack,trait:Agility\",\"weapon\":\"Sword\"}", true).join();
        JsonNode roll = inbox.next("roll");
        assertEquals("r1", roll.path("ref").asText());
        assertEquals("a1", roll.path("actorId").asText());
        assertEquals("attack,trait:Agility", roll.path("source").asText());
        assertEquals("Sword", roll.path("weapon").asText());
        ws.sendText("{\"type\":\"roll\",\"expression\":\"2d6\"}", true).join();
        assertFalse(inbox.next("roll").has("ref"));
        ws.abort();
    }
}
