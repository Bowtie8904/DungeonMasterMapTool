package dmmt.online;

import dmmt.testkit.Sheets;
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
 * The death-move sources the maintained catalogs ship (a passive {@code deathMove} declaration, the source's use as its
 * {@code counter}): the uses they spend (the counter in the saved automation state, or the {@code usage} map for a row without an
 * instance ID), a source the host cannot validate, and the ward a Life Ward gives, which is a Life Ward to the death resolution
 * ({@link DeathMoves#isLifeWard}).
 */
class DeathMoveSourcesTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static JsonNode entry(Path directory, String file, String id) throws Exception {
        for (JsonNode entry : LiveCatalogs.read(directory, file).path("entries"))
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
        ObjectNode sheet = Sheets.blank().level(3).track("hp", 6, 6).track("stress", 4, 6).track("hope", 4, 6, 6).emptyList("effects")
                .with(s -> s.putObject("resources").put("death-mask", 2)).build();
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
        return DeathMoveService.deathSources(sheet, (java.util.function.Function<String, JsonNode>) null);
    }

    /** The sheet without the use records, kept in {@code usage} or in the saved automation state. */
    private static JsonNode withoutUses(ObjectNode sheet) {
        ObjectNode copy = sheet.deepCopy();
        copy.remove("usage");
        copy.remove("automationState");
        for (String field : List.of("features", "heritage", "loadout", "vault", "inventory"))
            for (JsonNode row : copy.path(field)) ((ObjectNode) row).remove("automation");
        ((ObjectNode) copy.path("activeArmor")).remove("automation");
        return copy;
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

    /**
     * Hydrate, then save: a character whose spent Battle-Hardened use is in the {@code usage} map (and the browser's legacy
     * mirror) keeps it: the host reads that use until the browser's next sync seeds the source's record, and a use the host spends
     * seeds the record as the browser would, so the next save keeps it.
     */
    @Test
    void aUseRecordedInTheUsageMapStillCountsForTheAutomatedRow() throws Exception {
        ObjectNode hero = sheet(Path.of("dmmap-daggerheart"));
        hero.putObject("usage").putObject("card:Battle-Hardened").put("used", 1).put("per", "longRest");
        ObjectNode legacy = hero.putObject("automationState").put("version", 1).putObject("sources").putObject("card-1");
        legacy.putObject("source").put("kind", "card").put("name", "Battle-Hardened");
        legacy.put("legacy", true).putObject("counters").putObject("source").put("used", 1).put("per", "longRest");
        assertEquals("No uses left until a long rest", take(hero, request("battleHardened"), 1).error());
        hero.remove("usage");
        assertEquals(null, take(hero, request("battleHardened"), 1).error());
        JsonNode record = hero.path("automationState").path("sources").path("card-1");
        assertFalse(record.has("legacy"));
        assertEquals(1, record.path("counters").path("source").path("used").asInt());
        // The saved sheet (as the browser saves it back) still blocks a second use.
        ObjectNode saved = (ObjectNode) JSON.readTree(hero.toString());
        ((ObjectNode) saved.path("hp")).put("on", 6);
        assertEquals("No uses left until a long rest", take(saved, request("battleHardened"), 2).error());
    }

    /** A source copy the host cannot validate leaves out only that source, with a note; every other move stays available. */
    @Test
    void aCopyTheHostCannotValidateIsLeftOutWithANoteAndNeverBlocksDeath() throws Exception {
        ObjectNode hero = sheet(Path.of("dmmap-daggerheart"));
        for (JsonNode rule : hero.path("loadout").path(0).path("automation").path("rules"))
            for (JsonNode step : rule.path("steps"))
                if ("deathMove".equals(step.path("type").asText()) && step.has("kind")) ((ObjectNode) step).put("kind", "lifeWard");
        List<String> problems = new java.util.ArrayList<>();
        List<DeathMoves.Source> sources = DeathMoveService.deathSources(hero, null, problems);
        assertEquals(8, sources.size());
        assertTrue(sources.stream().noneMatch(source -> source.name().equals("Battle-Hardened")));
        assertEquals(1, problems.size());
        assertTrue(problems.get(0).contains("Battle-Hardened"), problems.get(0));
        assertTrue(problems.get(0).contains("lifeWard death move is declared by an effect"), problems.get(0));
        JsonNode options = DeathMoves.options(hero, sources, problems);
        assertEquals(problems.get(0), options.path("problems").path(0).asText());
        assertEquals("This death move is not available on the character.", take(hero.deepCopy(), request("battleHardened"), 1).error());
        assertEquals(null, take(hero, request("avoid"), 1).error());
    }

    /**
     * A row saved before it had an instance ID (an old sheet whose row the host reads as the catalog copy) keeps its use in
     * the {@code usage} map: Battle-Hardened and Blessed still work, once, and never block the other moves.
     */
    @Test
    void aRowWithoutAnInstanceIdKeepsItsUseInTheUsageMap() throws Exception {
        ObjectNode hero = sheet(Path.of("dmmap-daggerheart"));
        for (JsonNode row : hero.path("loadout")) ((ObjectNode) row).remove("instanceId");
        ((ObjectNode) hero.path("activeArmor")).remove("instanceId");
        assertEquals(9, sources(hero).size());
        assertEquals(null, take(hero, request("battleHardened"), 1).error());
        assertEquals(1, hero.path("usage").path("card:Battle-Hardened").path("used").asInt());
        assertFalse(hero.has("automationState"));
        ((ObjectNode) hero.path("hp")).put("on", 6);
        assertEquals("No uses left until a long rest", take(hero, request("battleHardened"), 2).error());
        assertEquals(null, take(hero, request("risk").put("blessedHope", 1), 3).error());
        assertEquals(1, hero.path("usage").path("armor:Hallowed Heroplate").path("used").asInt());
    }

    @Test
    void anEffectDeclaringALifeWardIsALifeWard() throws Exception {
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
