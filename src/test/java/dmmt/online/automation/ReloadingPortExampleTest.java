package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The worked porting example of AUTOMATION_V2_SCHEMA.md ("Host automation accessor"), compiled and exercised so it
 * cannot drift from the accessor's API. {@link #reloading} is the read a port of {@code applyReloading} would use; the
 * host does not call it yet (R2 ports {@code reloading}).
 */
class ReloadingPortExampleTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    /** The weapon's reload check: dice text as v1 writes it ({@code 1d6}) and the failing face. */
    record Reloading(String dice, int fail) { }

    /**
     * The reloading rule of a weapon's resolved automation, or null when it has none. The v1 branch is the host's
     * existing v1 read; the v2 branch reads the first applicable passive {@code reloading} step. An invalid v2 source
     * or an expression that cannot be evaluated throws {@link IllegalArgumentException} naming the weapon and the
     * pointer inside its automation, which the server reports as the request's error.
     */
    static Reloading reloading(SourceAutomation automation, String weaponName, HostEnv env) {
        if (automation.isV1()) {
            JsonNode reloading = automation.v1().path("reloading");
            if (!reloading.isObject()) return null;
            return new Reloading(reloading.path("dice").asText("1d6"), reloading.path("fail").asInt(1));
        }
        if (!automation.isV2()) return null;
        SourceAutomation.V2 rules = automation.v2("weapons", weaponName);
        for (SourceAutomation.Rule rule : rules.rules("passive")) {
            JsonNode steps = rule.steps();
            for (int i = 0; i < steps.size(); i++) {
                JsonNode step = steps.get(i);
                if (!"reloading".equals(step.path("type").asText())) continue;
                if (!applies(rule, env, weaponName)) break;
                String path = rule.path() + "/steps/" + i;
                JsonNode dice = step.get("dice");
                String text = whole(dice.get("count"), env, weaponName, path + "/dice/count") + "d"
                        + whole(dice.get("sides"), env, weaponName, path + "/dice/sides");
                if (dice.has("bonus")) {
                    int bonus = whole(dice.get("bonus"), env, weaponName, path + "/dice/bonus");
                    if (bonus != 0) text += (bonus > 0 ? "+" : "") + bonus;
                }
                return new Reloading(text, step.get("fail").intValue()); // the schema requires an integer literal
            }
        }
        return null;
    }

    private static boolean applies(SourceAutomation.Rule rule, HostEnv env, String weaponName) {
        try {
            return SourceAutomation.applies(rule, env);
        } catch (EvaluationException e) {
            throw problem(weaponName, rule.path() + "/condition", e.getMessage());
        }
    }

    /** A step number that must be whole, evaluated in the host subset; failures name the step's pointer. */
    private static int whole(JsonNode value, HostEnv env, String weaponName, String path) {
        double number;
        try {
            number = HostEvaluator.number(SourceAutomation.evaluate(value, env), "Value");
        } catch (EvaluationException e) {
            throw problem(weaponName, path, e.getMessage());
        }
        if (number != Math.rint(number) || Math.abs(number) > Integer.MAX_VALUE)
            throw problem(weaponName, path, "expected a whole number, got " + HostValues.numberText(number));
        return (int) number;
    }

    private static IllegalArgumentException problem(String weaponName, String path, String message) {
        return new IllegalArgumentException("The reloading rule of " + weaponName + " at " + path
                + " could not be evaluated: " + message);
    }

    // ---- tests ----

    private static JsonNode json(String text) {
        try {
            return JSON.readTree(text);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static final HostActor.Stats STATS = new HostActor.Stats() {
        @Override public double proficiency() { return 1; }
        @Override public double spellcast() { return 0; }
        @Override public double trait(String name) { return 0; }
        @Override public double evasion() { throw new EvaluationException("unsupported", "not computed"); }
        @Override public double armorScore() { throw new EvaluationException("unsupported", "not computed"); }
        @Override public double majorThreshold() { throw new EvaluationException("unsupported", "not computed"); }
        @Override public double severeThreshold() { throw new EvaluationException("unsupported", "not computed"); }
    };

    private static HostEnv env(int level) {
        JsonNode sheet = json("""
                {"name":"Rook","level":%d,"traits":[],"proficiency":{"on":1},"hp":{"on":0,"slots":6},
                 "stress":{"on":0,"slots":6},"armorTrack":{"on":0,"slots":3},"hope":{"on":2,"slots":6}}""".formatted(level));
        return SourceAutomation.environment(sheet, "self", STATS, Set.of(), Map.of("gm", Map.of("fear", 1)));
    }

    private static JsonNode v2(String rule) {
        return json("{\"rules\":[" + rule + "]}");
    }

    @Test
    void v1AndConvertedV2SourcesReadTheSameRule() {
        JsonNode v1 = json("{\"reloading\":{\"dice\":\"1d6\",\"fail\":1}}");
        JsonNode v2 = v2("""
                {"id":"reloading","trigger":{"type":"passive"},"steps":[
                  {"type":"reloading","dice":{"count":1,"sides":6},"fail":1}]}""");
        Reloading expected = new Reloading("1d6", 1);
        assertEquals(expected, reloading(SourceAutomation.resolve(null, v1), "Crossbow", env(1)));
        assertEquals(expected, reloading(SourceAutomation.resolve(v2, null), "Crossbow", env(1)));
        // The catalog's v2 copy wins over a stale stored v1 copy with a different rule.
        assertEquals(expected, reloading(SourceAutomation.resolve(v2, json("{\"reloading\":{\"dice\":\"1d8\",\"fail\":2}}")),
                "Crossbow", env(1)));
        assertNull(reloading(SourceAutomation.resolve(null, json("{}")), "Crossbow", env(1)));
        assertNull(reloading(SourceAutomation.resolve(null, null), "Crossbow", env(1)));
    }

    @Test
    void v2ExpressionsAndConditionsEvaluateOnTheHost() {
        JsonNode v2 = v2("""
                {"id":"reloading","trigger":{"type":"passive"},"condition":{"expr":"actor.level < 5"},"steps":[
                  {"type":"reloading","dice":{"count":1,"sides":{"expr":"4 + 2 * gm.fear"}},"fail":1}]}""");
        assertEquals(new Reloading("1d6", 1), reloading(SourceAutomation.of(v2), "Crossbow", env(3)));
        assertNull(reloading(SourceAutomation.of(v2), "Crossbow", env(5)));
    }

    @Test
    void failuresNameTheWeaponAndThePointer() {
        JsonNode outside = v2("""
                {"id":"reloading","trigger":{"type":"passive"},"steps":[
                  {"type":"reloading","dice":{"count":1,"sides":{"expr":"actor.stats.evasion - 4"}},"fail":1}]}""");
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> reloading(SourceAutomation.of(outside), "Crossbow", env(1)));
        assertTrue(error.getMessage().startsWith("The reloading rule of Crossbow at /rules/0/steps/0/dice/sides could not be evaluated"),
                error.getMessage());

        JsonNode fraction = v2("""
                {"id":"reloading","trigger":{"type":"passive"},"steps":[
                  {"type":"reloading","dice":{"count":{"expr":"actor.level / 2"},"sides":6},"fail":1}]}""");
        error = assertThrows(IllegalArgumentException.class, () -> reloading(SourceAutomation.of(fraction), "Crossbow", env(1)));
        assertTrue(error.getMessage().endsWith("expected a whole number, got 0.5"), error.getMessage());

        JsonNode invalid = v2("{\"id\":\"reloading\",\"trigger\":{\"type\":\"passive\"},\"steps\":[{\"type\":\"reloading\",\"dice\":\"1d6\",\"fail\":1}]}");
        error = assertThrows(IllegalArgumentException.class, () -> reloading(SourceAutomation.of(invalid), "Crossbow", env(1)));
        assertTrue(error.getMessage().startsWith("The v2 automation of Crossbow is invalid: /rules/0/steps/0/dice"), error.getMessage());
    }
}
