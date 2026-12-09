package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.text.TextCatalog;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DicePresetsTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Two labelled d6 rows, a d4 row counted by argument 2 and a report text; side 6 of the first row is an item. */
    private static ObjectNode forage() throws Exception {
        return (ObjectNode) MAPPER.readTree("""
                {"command": "Forage", "name": " Forage ", "owner": "p1",
                 "arguments": [{"name": "terrain", "default": "forest"}, {"name": "portion dice", "default": 1}],
                 "dice": [
                   {"name": "Find", "count": 1, "sides": 6, "faces": ["Nothing", "{1} herbs", "Berries", "", "{ 1 } game", {"item": "Rope"}]},
                   {"name": "Quality", "count": 1, "sides": 6, "faces": ["Spoiled", "Poor", "Poor", "Fine", "Fine", "Superb"]},
                   {"name": "Portions", "count": "{2}", "sides": 4}
                 ],
                 "report": "In the {1} you find {portions} portions of {quality} {find}."}
                """);
    }

    private static String problem(String key, Map<String, ?> vars) {
        return TextCatalog.sharedText(key, vars);
    }

    private static String parseError(ObjectNode json) {
        return assertThrows(IllegalArgumentException.class, () -> DicePresets.parse(json, null)).getMessage();
    }

    @Test
    void aPresetIsReadNormalizedAndWrittenBackTheSame() throws Exception {
        DicePresets.Preset preset = DicePresets.parse(forage(), null);
        assertEquals("forage", preset.command());
        assertEquals("Forage", preset.name());
        assertEquals("p1", preset.owner());
        assertEquals(2, preset.rows().get(2).countArgument());
        assertNull(preset.rows().get(2).faces());
        assertTrue(preset.rows().get(0).item(5));
        assertFalse(preset.rows().get(0).item(4));
        assertNull(preset.rows().get(1).items());
        assertEquals(preset, DicePresets.parse(preset.toJson(), null));
        assertEquals("dm", DicePresets.parse(preset.toJson(), "dm").owner());
        assertEquals(List.of("Rope"), DicePresets.itemNames(preset));
        // Every side blank is a numbers row.
        ObjectNode blank = forage();
        ((ObjectNode) blank.withArray("dice").get(1)).putArray("faces").add("").add("").add(" ").add("").add("").add("");
        assertNull(DicePresets.parse(blank, null).rows().get(1).faces());
    }

    @Test
    void invalidPresetsNameTheirProblem() throws Exception {
        ObjectNode json = forage();
        json.put("command", "for age");
        assertEquals(problem("dicePresets.error.command", Map.of()), parseError(json));
        json.put("command", "ROLL");
        assertEquals(problem("dicePresets.error.commandBuiltIn", Map.of("command", "roll")), parseError(json));
        json = forage();
        json.put("name", "x".repeat(41));
        assertEquals(problem("dicePresets.error.name", Map.of()), parseError(json));
        json = forage();
        ((ObjectNode) json.withArray("arguments").get(1)).put("default", "a few");
        assertEquals(problem("dicePresets.error.countDefault", Map.of("argument", "{2}")), parseError(json));
        json = forage();
        ((ObjectNode) json.withArray("dice").get(0)).withArray("faces").set(4, MAPPER.getNodeFactory().textNode("{3} game"));
        assertEquals(problem("dicePresets.error.unknownArgument", Map.of("placeholder", "{3}")), parseError(json));
        json = forage();
        json.put("report", "You find {portion}.");
        assertEquals(problem("dicePresets.error.unknownReference", Map.of("placeholder", "{portion}")), parseError(json));
        json = forage();
        ((ObjectNode) json.withArray("dice").get(1)).put("name", "find");
        assertEquals(problem("dicePresets.error.rowName", Map.of()), parseError(json));
        json = forage();
        ((ObjectNode) json.withArray("dice").get(1)).put("sides", 3);
        assertEquals(problem("dicePresets.error.sides", Map.of()), parseError(json));
        json = forage();
        ((ObjectNode) json.withArray("dice").get(1)).put("count", 19);
        assertEquals(problem("dicePresets.error.tooManyDice", Map.of()), parseError(json));
        json = forage();
        ((ObjectNode) json.withArray("dice").get(0)).withArray("faces").set(5, MAPPER.readTree("{\"item\": \" \"}"));
        assertEquals(problem("dicePresets.error.itemName", Map.of()), parseError(json));
    }

    @Test
    void aTakenCommandIsRefusedUnlessItIsThePresetBeingReplaced() throws Exception {
        DicePresets.Preset preset = DicePresets.parse(forage(), "p1");
        List<DicePresets.Preset> existing = List.of(DicePresets.coin(), preset);
        DicePresets.checkCommand(preset, "forage", existing, owner -> owner);
        String error = assertThrows(IllegalArgumentException.class,
                () -> DicePresets.checkCommand(preset.ownedBy("p2"), null, existing, owner -> "Bram")).getMessage();
        assertEquals(problem("dicePresets.error.commandTaken", Map.of("command", "forage", "owner", "Bram", "name", "Forage")), error);
    }

    @Test
    void rollingFillsArgumentsCountsAndTheReport() throws Exception {
        DicePresets.Preset preset = DicePresets.parse(forage(), null);
        DicePresets.Resolved resolved = DicePresets.resolve(preset, List.of("dark swamp", "2"));
        assertEquals("1d6+1d6+2d4", resolved.expression());
        List<List<String>> faces = resolved.dieFaces();
        assertEquals(4, faces.size());
        assertEquals(List.of("Nothing", "dark swamp herbs", "Berries", "4", "dark swamp game", "Rope"), faces.get(0));
        assertNull(faces.get(2));
        JsonNode card = resolved.card(List.of(2, 4, 3, 2));
        assertEquals("forage", card.path("command").asText());
        assertEquals("[\"dark swamp\",\"2\"]", card.path("args").toString());
        assertEquals("[\"dark swamp herbs\"]", card.path("rows").get(0).path("labels").toString());
        assertEquals(5, card.path("rows").get(2).path("total").asInt());
        assertEquals("[3,2]", card.path("rows").get(2).path("values").toString());
        assertEquals("In the dark swamp you find 5 portions of Fine dark swamp herbs.", card.path("report").asText());
        assertFalse(card.has("items"));
        // Defaults; an item side becomes a link in the report and the row.
        JsonNode withItem = DicePresets.resolve(preset, List.of()).card(List.of(6, 1, 4));
        assertEquals("[{\"name\":\"Rope\"}]", withItem.path("items").toString());
        assertEquals("[0]", withItem.path("rows").get(0).path("items").toString());
        assertEquals("[\"In the forest you find 4 portions of Spoiled \",{\"item\":0},\".\"]", withItem.path("reportParts").toString());
        assertEquals("In the forest you find 4 portions of Spoiled Rope.", withItem.path("report").asText());
    }

    @Test
    void severalLabelledDiceInOneRowAreListed() throws Exception {
        ObjectNode json = forage();
        ((ObjectNode) json.withArray("dice").get(1)).put("count", 3);
        json.put("report", "{quality}");
        JsonNode card = DicePresets.resolve(DicePresets.parse(json, null), List.of()).card(List.of(1, 1, 4, 6, 2));
        String join = TextCatalog.sharedJoin("dicePresets.report.labelsJoin"), last = TextCatalog.sharedJoin("dicePresets.report.lastJoin");
        assertEquals("Spoiled" + join + "Fine" + last + "Superb", card.path("report").asText());
        assertFalse(card.path("rows").get(1).has("total"));
    }

    @Test
    void badArgumentsAreRefusedWhenRolling() throws Exception {
        DicePresets.Preset preset = DicePresets.parse(forage(), null);
        assertEquals(problem("dicePresets.roll.tooManyArguments", Map.of("command", "forage", "count", 2)),
                assertThrows(IllegalArgumentException.class, () -> DicePresets.resolve(preset, List.of("a", "1", "c"))).getMessage());
        assertEquals(problem("dicePresets.roll.count", Map.of("argument", "portion dice")),
                assertThrows(IllegalArgumentException.class, () -> DicePresets.resolve(preset, List.of("a", "lots"))).getMessage());
        assertEquals(problem("dicePresets.roll.tooManyDice", Map.of("command", "forage")),
                assertThrows(IllegalArgumentException.class, () -> DicePresets.resolve(preset, List.of("a", "19"))).getMessage());
        assertThrows(IllegalArgumentException.class, () -> DicePresets.typedArguments(MAPPER.readTree("[\"" + "x".repeat(49) + "\"]")));
        assertEquals(List.of("a b", ""), DicePresets.typedArguments(MAPPER.readTree("[\"a b\", \"\"]")));
    }

    @Test
    void longFilledSidesAreShortenedForTheDie() throws Exception {
        ObjectNode json = forage();
        ((ObjectNode) json.withArray("dice").get(0)).withArray("faces").set(1, MAPPER.getNodeFactory().textNode("{1} {1}"));
        DicePresets.Resolved resolved = DicePresets.resolve(DicePresets.parse(json, null), Arrays.asList("y".repeat(48), "1"));
        String side = resolved.dieFaces().get(0).get(1);
        assertEquals(DicePresets.MAX_PRINTED, side.length());
        assertTrue(side.endsWith("…"));
    }

    @Test
    void theCoinPresetFlipsItsTwoArgumentsAndReportsTheSide() {
        DicePresets.Resolved flip = DicePresets.resolve(DicePresets.coin(), List.of("left"));
        assertEquals("1d2", flip.expression());
        assertEquals(List.of("left", "Tails"), flip.dieFaces().getFirst());
        String row = TextCatalog.sharedText("dicePresets.coin.row");
        assertEquals(TextCatalog.sharedText("dicePresets.coin.report", Map.of("row", "left")), flip.card(List.of(1)).path("report").asText());
        assertEquals(DicePresets.coin(), DicePresets.parse(DicePresets.coin().toJson(), null), "the seeded coin is a valid preset: " + row);
    }
}
