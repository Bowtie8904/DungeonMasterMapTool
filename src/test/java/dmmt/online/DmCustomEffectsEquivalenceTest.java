package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/** Temporary proof: building a DM effect directly as v2 gives the same JSON as converting its v1 shape. */
class DmCustomEffectsEquivalenceTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String ID = "dm-fixed";
    private static final String PAIR = "Damage modifiers that differ only in their damage tag";

    private static final String[] STATS = {"trait.Agility", "trait.Strength", "trait.Finesse", "trait.Instinct", "trait.Presence",
            "trait.Knowledge", "traits", "proficiency", "evasion", "armorScore", "majorThreshold", "severeThreshold", "thresholds",
            "hpSlots", "stressSlots", "hp"};
    private static final String[] ROLLS = {"action", "reaction", "attack", "spellcast", "damage", "magicdamage", "spelldamage",
            "physicaldamage", "trait:Agility", "trait:Strength", "trait:Finesse", "trait:Instinct", "trait:Presence", "trait:Knowledge", "bogus"};
    private static final String[] DICE = {"", "", "d6", "1d4", "2d8", "-d6", "-1d6", "-2d10", "1d999", "d20", "3d100", " 1d12 "};
    private static final String[] RESOURCES = {"hp", "stress", "hope", "armor", "gold"};
    private static final String[] OPERATIONS = {"clear", "mark", "gain", "burn"};
    private static final String[] MODES = {"halve", "double", "negate", "reduce", "severity", "triple"};
    private static final String[] DAMAGE_TYPES = {"physical", "magic", "any", "fire"};
    private static final String[] DURATIONS = {"manual", "scene", "rest", "shortRest", "longRest", "session", "forever"};
    private static final String[] CONSUME = {"selected", "selected", "action", "attack", "damage", "magicdamage", "spelldamage",
            "trait:Agility", "reaction", "bogus"};

    private record Outcome(String json, String error) { }

    private static Outcome run(java.util.function.Supplier<ObjectNode> build) {
        try {
            ObjectNode effect = build.get();
            String random = effect.path("id").asText();
            return new Outcome(effect.toString().replace(random, ID), null);
        } catch (IllegalArgumentException e) {
            return new Outcome(null, e.getMessage());
        }
    }

    private static void assertSame(JsonNode definition) {
        Outcome old = run(() -> DmCustomEffects.toV2(DmCustomEffects.v1Shape(definition)));
        Outcome now = run(() -> DmCustomEffects.createWithId(definition, ID));
        String label = definition.toString();
        if (old.error() == null) {
            assertNull(now.error(), label);
            assertEquals(old.json(), now.json(), label);
        } else if (old.error().contains("damage modifiers that differ only in their damage tag")) {
            assertNotNull(now.error(), label);
            assertTrue(now.error().startsWith(PAIR), label + ": " + now.error());
        } else {
            assertEquals(old.error(), now.error(), label);
        }
    }

    private static <T> T pick(Random random, T[] values) {
        return values[random.nextInt(values.length)];
    }

    private static ObjectNode randomPart(Random random) {
        ObjectNode part = MAPPER.createObjectNode();
        int value = random.nextInt(10) == 0 ? 150 : random.nextInt(9) - 4;
        switch (random.nextInt(random.nextInt(25) == 0 ? 7 : 6)) {
            case 0 -> part.put("type", "stat").put("target", pick(random, STATS)).put("value", value);
            case 1 -> {
                part.put("type", "roll").put("target", pick(random, ROLLS)).put("value", value);
                String dice = pick(random, DICE);
                if (!dice.isEmpty()) part.put("dice", dice);
            }
            case 2 -> {
                part.put("type", "option").put("target", pick(random, ROLLS)).put("value", value);
                String dice = pick(random, DICE);
                if (!dice.isEmpty()) part.put("dice", dice);
                if (random.nextBoolean()) part.put("advantage", random.nextInt(8) == 0 ? "sometimes"
                        : random.nextBoolean() ? "advantage" : random.nextInt(3) == 0 ? "" : "disadvantage");
                if (random.nextBoolean()) part.put("hopeCost", random.nextInt(4));
                if (random.nextBoolean()) part.put("stressCost", random.nextInt(12) == 0 ? -1 : random.nextInt(3));
                if (random.nextBoolean()) part.put("defaultOn", random.nextBoolean());
            }
            case 3 -> {
                part.put("type", "action").put("target", pick(random, RESOURCES)).put("operation", pick(random, OPERATIONS))
                        .put("value", random.nextInt(12) == 0 ? 0 : 1 + random.nextInt(3));
                part.put("label", random.nextInt(10) == 0 ? "  " : "Act " + random.nextInt(3));
                if (random.nextBoolean()) part.put("hopeCost", random.nextInt(3));
                if (random.nextBoolean()) part.put("stressCost", random.nextInt(3));
            }
            case 4 -> {
                part.put("type", "mitigation").put("target", pick(random, DAMAGE_TYPES)).put("mode", pick(random, MODES));
                if (random.nextInt(4) != 0) part.put("value", random.nextInt(12) == 0 ? 0 : 1 + random.nextInt(5));
            }
            case 5 -> part.put("type", "narrative").put("text", random.nextInt(10) == 0 ? " " : " Note " + random.nextInt(5) + " ");
            default -> part.put("type", "aura");
        }
        return part;
    }

    private static ObjectNode randomDefinition(Random random) {
        ObjectNode definition = MAPPER.createObjectNode().put("name", random.nextInt(30) == 0 ? "" : " Effect " + random.nextInt(4))
                .put("kind", random.nextInt(20) == 0 ? "neutral" : random.nextBoolean() ? "buff" : "debuff");
        if (random.nextInt(4) != 0) definition.put("until", pick(random, DURATIONS));
        if (random.nextBoolean()) definition.put("text", random.nextBoolean() ? "" : " Some text. ");
        if (random.nextBoolean()) definition.put("uses", random.nextInt(15) == 0 ? 101 : random.nextInt(4));
        if (random.nextBoolean()) definition.put("consumeOn", pick(random, CONSUME));
        int count = random.nextInt(30) == 0 ? 0 : 1 + random.nextInt(5);
        var parts = definition.putArray("parts");
        for (int i = 0; i < count; i++) parts.add(randomPart(random));
        return definition;
    }

    @Test
    void sharedFixtureDefinitionsBuildTheSameInstance() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/daggerheart/automation-v2/dm-custom-effects.json")) {
            for (JsonNode entry : MAPPER.readTree(in).path("cases")) assertSame(entry.path("definition"));
        }
    }

    @Test
    void randomDefinitionsBuildTheSameInstanceOrTheSameError() {
        Random random = new Random(20261204);
        int built = 0;
        List<String> errors = new ArrayList<>();
        for (int i = 0; i < 200_000; i++) {
            ObjectNode definition = randomDefinition(random);
            assertSame(definition);
            Outcome now = run(() -> DmCustomEffects.createWithId(definition, ID));
            if (now.error() == null) built++;
            else if (!errors.contains(now.error())) errors.add(now.error());
        }
        System.out.println("DM effect equivalence: " + built + " built, distinct errors " + errors);
        assertTrue(built > 20_000, "enough valid definitions: " + built);
        assertTrue(errors.stream().anyMatch(e -> e.startsWith(PAIR)), "the damage-tag pair is exercised");
    }
}
