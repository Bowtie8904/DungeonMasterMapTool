package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task RD4 on the host: the death-move sources the maintained catalogs now ship as v2 (a passive {@code deathMove} declaration, the
 * source's use as its {@code counter}) resolve exactly as their archived v1 originals do ({@link V1Catalogs}): the death-move dialog's
 * options, every move with the same dice, the uses they spend (v1 {@code usage}, the v2 counter in the saved automation state) and the
 * sheet they leave. The ward a v2 Life Ward gives is a Life Ward to the death resolution ({@link DeathMoves#isLifeWard}).
 */
class DeathMovesRD4Test {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static JsonNode entry(Path directory, String file, String id) throws Exception {
        for (JsonNode entry : JSON.readTree(directory.resolve(file).toFile()).path("entries"))
            if (id.equals(entry.path("id").asText())) return entry.deepCopy();
        throw new AssertionError("Missing " + id);
    }

    private static JsonNode feature(JsonNode entry, String name) {
        for (JsonNode feature : entry.path("features")) if (name.equals(feature.path("name").asText())) return feature.deepCopy();
        throw new AssertionError("Missing feature " + name);
    }

    private static ObjectNode row(JsonNode source, String instance) {
        ObjectNode row = JSON.createObjectNode().put("name", source.path("name").asText()).put("instanceId", instance);
        row.set("automation", source.path("automation").deepCopy());
        return row;
    }

    /** A dying character holding every death-move source of the catalogs in {@code directory}, rows as the browser saves them. */
    private static ObjectNode sheet(Path directory) throws Exception {
        ObjectNode sheet = JSON.createObjectNode().put("level", 3);
        sheet.putObject("hp").put("slots", 6).put("on", 6);
        sheet.putObject("stress").put("slots", 6).put("on", 4);
        sheet.putObject("hope").put("total", 6).put("slots", 6).put("on", 4);
        sheet.putArray("effects");
        sheet.putObject("resources").put("death-mask", 2);
        sheet.putArray("features").add(row(feature(entry(directory, "classes.json", "blood-hunter-order-of-the-ghost-slayer-mastery"), "Spectral Form"), "feat-1"));
        sheet.putArray("heritage").add(row(feature(entry(directory, "transformations.json", "reanimated"), "Won’t Stay Dead"), "heritage-1"));
        sheet.putArray("loadout").add(row(entry(directory, "domain-cards.json", "battle-hardened"), "card-1"))
                .add(row(entry(directory, "domain-cards.json", "unbreakable"), "card-2"));
        sheet.set("activeArmor", row(entry(directory, "armor.json", "hallowed-heroplate"), "armor-1"));
        var inventory = sheet.putArray("inventory");
        inventory.add(row(entry(directory, "items.json", "reliquary-of-the-sightless-saint"), "item-1").put("qty", 1));
        inventory.add(row(entry(directory, "items.json", "phoenix-feather"), "item-2").put("qty", 1));
        inventory.add(row(entry(directory, "items.json", "mask-of-the-dance-master"), "item-3").put("qty", 1));
        inventory.add(row(entry(directory, "consumables.json", "cathartoid-egg"), "item-4").put("qty", 1).put("type", "consumable"));
        return sheet;
    }

    private static List<DeathMoves.Source> sources(ObjectNode sheet) {
        return OnlineSessionServer.deathSources(sheet, null);
    }

    /** The sheet without the use records, which v1 keeps in {@code usage} and v2 in its saved automation state. */
    private static JsonNode withoutUses(ObjectNode sheet) {
        ObjectNode copy = sheet.deepCopy();
        copy.remove("usage");
        copy.remove("automationState");
        for (String field : List.of("features", "heritage", "loadout", "vault", "inventory"))
            for (JsonNode row : copy.path(field)) ((ObjectNode) row).remove("automation");
        ((ObjectNode) copy.path("activeArmor")).remove("automation");
        return copy;
    }

    /** The uses spent by key: v1's usage, or the v2 counter of the source whose row holds that instance. */
    private static int uses(ObjectNode sheet, String key, String instance) {
        return sheet.path("usage").path(key).path("used").asInt(0)
                + sheet.path("automationState").path("sources").path(instance).path("counters").path("source").path("used").asInt(0);
    }

    private static ObjectNode request(String move) {
        return JSON.createObjectNode().put("move", move);
    }

    private record Outcome(JsonNode sheet, String title, String consequence, String dice, JsonNode deathResult, String error) { }

    private static Outcome take(ObjectNode sheet, ObjectNode request, long seed) {
        try {
            DeathMoves.Result result = DeathMoves.take(sheet, request, sources(sheet), new Random(seed));
            return new Outcome(withoutUses(sheet), result.title(), result.consequence(),
                    result.dice() == null ? null : result.dice().expression() + "=" + result.dice().rolls() + "=" + result.dice().total(),
                    result.deathResult(), null);
        } catch (IllegalArgumentException e) {
            return new Outcome(withoutUses(sheet), null, null, null, null, e.getMessage());
        }
    }

    @Test
    void theLiveSourcesAreV2AndOfferTheSameDeathMoveOptionsAsV1() throws Exception {
        ObjectNode v1 = sheet(V1Catalogs.directory());
        ObjectNode v2 = sheet(Path.of("dmmap-daggerheart"));
        assertTrue(v2.path("loadout").path(0).path("automation").has("rules"), "Battle-Hardened ships as v2");
        assertFalse(v1.path("loadout").path(0).path("automation").has("rules"));
        assertEquals(9, sources(v1).size());
        assertEquals(sources(v1).stream().map(DeathMoves.Source::key).toList(), sources(v2).stream().map(DeathMoves.Source::key).toList());
        assertEquals(DeathMoves.options(v1, sources(v1)), DeathMoves.options(v2, sources(v2)));
        assertTrue(DeathMoves.options(v2, sources(v2)).path("undying").asBoolean());
    }

    @Test
    void everyMoveResolvesAsV1WithTheSameDiceAndSpendsTheSameUses() throws Exception {
        List<ObjectNode> requests = List.of(request("avoid"), request("avoid").put("mask", true).put("wearingMask", true),
                request("risk"), request("risk").put("blessedHope", 2), request("risk").put("blessedHope", 1).put("mask", true).put("wearingMask", true),
                request("risk").put("mask", true), request("spectral"), request("egg"), request("battleHardened"), request("unbreakable"),
                request("blaze"));
        for (ObjectNode request : requests)
            for (long seed = 0; seed < 4; seed++) {
                ObjectNode v1 = sheet(V1Catalogs.directory());
                ObjectNode v2 = sheet(Path.of("dmmap-daggerheart"));
                Outcome expected = take(v1, request, seed);
                Outcome actual = take(v2, request, seed);
                assertEquals(expected, actual, request + " seed " + seed);
                assertEquals(uses(v1, "armor:Hallowed Heroplate", "armor-1"), uses(v2, "armor:Hallowed Heroplate", "armor-1"), request.toString());
                assertEquals(uses(v1, "card:Battle-Hardened", "card-1"), uses(v2, "card:Battle-Hardened", "card-1"), request.toString());
                // v2 keeps them in the source's counter, never in v1's usage.
                assertFalse(v2.has("usage") && v2.path("usage").size() > 0, request.toString());
            }
    }

    @Test
    void aSpentUseBlocksTheMoveAgainAsV1sUsageDoes() throws Exception {
        for (String move : List.of("battleHardened")) {
            ObjectNode v1 = sheet(V1Catalogs.directory());
            ObjectNode v2 = sheet(Path.of("dmmap-daggerheart"));
            assertEquals(take(v1, request(move), 1), take(v2, request(move), 1));
            for (ObjectNode sheet : List.of(v1, v2)) ((ObjectNode) sheet.path("hp")).put("on", 6);
            Outcome again = take(v2, request(move), 2);
            assertEquals(take(v1, request(move), 2), again);
            assertEquals("No uses remaining until your next long rest.", again.error());
            assertEquals(1, v2.path("automationState").path("sources").path("card-1").path("counters").path("source").path("used").asInt());
            assertEquals("longRest", v2.path("automationState").path("sources").path("card-1").path("counters").path("source").path("per").asText());
            assertEquals(DeathMoves.options(v1, sources(v1)), DeathMoves.options(v2, sources(v2)));
        }
        ObjectNode v1 = sheet(V1Catalogs.directory());
        ObjectNode v2 = sheet(Path.of("dmmap-daggerheart"));
        assertEquals(take(v1, request("risk").put("blessedHope", 1), 3), take(v2, request("risk").put("blessedHope", 1), 3));
        assertEquals(1, uses(v2, "armor:Hallowed Heroplate", "armor-1"));
        assertEquals(DeathMoves.options(v1, sources(v1)), DeathMoves.options(v2, sources(v2)));
        assertEquals(take(v1, request("risk").put("blessedHope", 1), 4), take(v2, request("risk").put("blessedHope", 1), 4));
    }

    /**
     * Hydrate, then save: a character saved while Battle-Hardened was v1 keeps its spent use in v1's usage (and the browser's legacy
     * mirror). Once its row holds the v2 copy the host reads that use until the browser's next sync seeds the v2 record, and a use the
     * host spends seeds the record as the browser would, so the next save keeps it.
     */
    @Test
    void aUseSpentWhileTheSourceWasV1StillCountsAfterItsRowBecomesV2() throws Exception {
        ObjectNode v2 = sheet(Path.of("dmmap-daggerheart"));
        v2.putObject("usage").putObject("card:Battle-Hardened").put("used", 1).put("per", "longRest");
        ObjectNode legacy = v2.putObject("automationState").put("version", 1).putObject("sources").putObject("card-1");
        legacy.putObject("source").put("kind", "card").put("name", "Battle-Hardened");
        legacy.put("legacy", true).putObject("counters").putObject("source").put("used", 1).put("per", "longRest");
        assertEquals("No uses remaining until your next long rest.", take(v2, request("battleHardened"), 1).error());
        v2.remove("usage");
        assertEquals(null, take(v2, request("battleHardened"), 1).error());
        JsonNode record = v2.path("automationState").path("sources").path("card-1");
        assertFalse(record.has("legacy"));
        assertEquals(1, record.path("counters").path("source").path("used").asInt());
        // The saved sheet (as the browser saves it back) still blocks a second use.
        ObjectNode saved = (ObjectNode) JSON.readTree(v2.toString());
        ((ObjectNode) saved.path("hp")).put("on", 6);
        assertEquals("No uses remaining until your next long rest.", take(saved, request("battleHardened"), 2).error());
    }

    /** A v2 copy the host cannot validate leaves out only that source, with a note; every other move stays available. */
    @Test
    void aV2CopyTheHostCannotValidateIsLeftOutWithANoteAndNeverBlocksDeath() throws Exception {
        ObjectNode v2 = sheet(Path.of("dmmap-daggerheart"));
        for (JsonNode rule : v2.path("loadout").path(0).path("automation").path("rules"))
            for (JsonNode step : rule.path("steps"))
                if ("deathMove".equals(step.path("type").asText()) && step.has("kind")) ((ObjectNode) step).put("kind", "lifeWard");
        List<String> problems = new java.util.ArrayList<>();
        List<DeathMoves.Source> sources = OnlineSessionServer.deathSources(v2, null, problems);
        assertEquals(8, sources.size());
        assertTrue(sources.stream().noneMatch(source -> source.name().equals("Battle-Hardened")));
        assertEquals(1, problems.size());
        assertTrue(problems.get(0).contains("Battle-Hardened"), problems.get(0));
        assertTrue(problems.get(0).contains("lifeWard death move is declared by an effect"), problems.get(0));
        JsonNode options = DeathMoves.options(v2, sources, problems);
        assertEquals(problems.get(0), options.path("problems").path(0).asText());
        assertEquals("This death move is not available on the character.", take(v2.deepCopy(), request("battleHardened"), 1).error());
        assertEquals(null, take(v2, request("avoid"), 1).error());
    }

    /**
     * A row saved before it had an instance ID (a pre-RD4 sheet whose row the host now reads as the v2 catalog copy) keeps its use in
     * v1's usage: Battle-Hardened and Blessed still work, once, and never block the other moves.
     */
    @Test
    void aRowWithoutAnInstanceIdKeepsItsUseInV1Usage() throws Exception {
        ObjectNode v2 = sheet(Path.of("dmmap-daggerheart"));
        for (JsonNode row : v2.path("loadout")) ((ObjectNode) row).remove("instanceId");
        ((ObjectNode) v2.path("activeArmor")).remove("instanceId");
        assertEquals(9, sources(v2).size());
        assertEquals(null, take(v2, request("battleHardened"), 1).error());
        assertEquals(1, v2.path("usage").path("card:Battle-Hardened").path("used").asInt());
        assertFalse(v2.has("automationState"));
        ((ObjectNode) v2.path("hp")).put("on", 6);
        assertEquals("No uses remaining until your next long rest.", take(v2, request("battleHardened"), 2).error());
        assertEquals(null, take(v2, request("risk").put("blessedHope", 1), 3).error());
        assertEquals(1, v2.path("usage").path("armor:Hallowed Heroplate").path("used").asInt());
    }

    @Test
    void aV2EffectDeclaringALifeWardIsALifeWard() throws Exception {
        JsonNode card = entry(Path.of("dmmap-daggerheart"), "domain-cards.json", "life-ward");
        JsonNode ward = null;
        for (JsonNode rule : card.path("automation").path("rules"))
            for (JsonNode step : rule.path("steps"))
                for (JsonNode inner : step.path("steps"))
                    if ("applyEffect".equals(inner.path("type").asText())) ward = inner.path("effect");
        assertNotNull(ward);
        assertEquals("replaceSourceEverywhere", ward.path("stacking").asText());
        assertTrue(DeathMoves.isLifeWard(ward));
        assertTrue(DeathMoves.isLifeWard(JSON.createObjectNode().put("lifeWard", true)));
        assertFalse(DeathMoves.isLifeWard(JSON.createObjectNode().put("name", "Life Ward")));
        ObjectNode conditional = ward.deepCopy();
        ((ObjectNode) conditional.path("automation").path("rules").path(0)).put("condition", true);
        assertFalse(DeathMoves.isLifeWard(conditional));
    }
}
