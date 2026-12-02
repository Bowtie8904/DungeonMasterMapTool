package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SourceAutomation;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * I4b host parity: the converted dice triggers of the maintained catalogs (read from dmmap-daggerheart, as the host reads them)
 * change a roll in chat exactly as v1's host paths do. Each case runs v1's own code ({@link OnlineSessionServer#editDamageDice}
 * for damageDice, damageDiceBelow and rerollAnyDie, {@link WarriorAutomation#rerollOnes} for rerollResourceDice) and the v2 batch on
 * an identical roll with an identically seeded die roller, and compares the edited roll. Only the report wording differs (v2's
 * generic "die" and "Roll total"), which is documented in the inventory.
 */
class AutomationBatchI4bTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int MAX_DICE = 100;

    private static ObjectNode json(String text) {
        try { return (ObjectNode) MAPPER.readTree(text); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    /** A magic damage roll: two d8s, a keep-highest pair of d6s, a Combo Strike die and a flat bonus. */
    private static ObjectNode damageRoll() {
        return json("""
                {"id":9,"ts":90,"type":"roll","kind":"dice","actorId":"hero","fromId":"p1","expression":"2d8+2d6kh1+1d6+3",
                 "rolls":[1,7,2,5,2],"total":17,"source":"damage,magicdamage",
                 "breakdown":[{"label":"Staff","expression":"2d8+2d6kh1","rolls":[1,7,2,5],"total":13},
                              {"label":"Combo Strike (d6)","expression":"1d6","rolls":[2],"total":2},
                              {"label":"Bonus","expression":"3","rolls":[],"total":3}]}""");
    }

    /** An attack with Hope 3, Fear 9, a subtracted disadvantage die and Slayer Dice showing 1, 4 and 1. */
    private static ObjectNode attackRoll() {
        return json("""
                {"id":10,"ts":100,"type":"roll","kind":"duality","actorId":"hero","fromId":"p1","expression":"1d12+1d12-1d6+3d6+2",
                 "rolls":[3,9,-4,1,4,1],"total":16,"outcome":"fear","source":"attack,action,trait:Strength",
                 "breakdown":[{"label":"Hope die","expression":"1d12","rolls":[3],"total":3},
                              {"label":"Fear die","expression":"1d12","rolls":[9],"total":9},
                              {"label":"Disadvantage","expression":"-1d6","rolls":[-4],"total":-4},
                              {"label":"Slayer Dice","expression":"3d6","rolls":[1,4,1],"total":6,
                               "notes":[{"label":"Dice resource","impact":"slayer-dice"}]},
                              {"label":"Strength","expression":"2","rolls":[],"total":2}]}""");
    }

    /** The automation of a maintained catalog entry (or of one of its features), as the host stores and reads it. */
    private static JsonNode catalogAutomation(String file, String id, String feature) {
        try {
            JsonNode catalog = MAPPER.readTree(Path.of("dmmap-daggerheart", file).toFile());
            for (JsonNode entry : catalog.path("entries"))
                if (id.equals(entry.path("id").asText())) {
                    if (feature == null) return entry.path("automation");
                    for (JsonNode item : entry.path("features")) if (feature.equals(item.path("name").asText())) return item.path("automation");
                }
        } catch (Exception e) { throw new IllegalStateException(e); }
        throw new IllegalStateException("Missing " + file + " " + id);
    }

    private static SourceAutomation.V2 rules(JsonNode automation) {
        SourceAutomation.Validation validation = SourceAutomation.of(automation).validate("classes", "Trick");
        assertTrue(validation.valid(), String.valueOf(validation.problem()));
        return validation.automation();
    }

    /** The luck charm's own automation: the effect its consumable applies. */
    private static JsonNode charmAutomation() {
        for (JsonNode step : catalogAutomation("consumables.json", "foraged-charm", null).path("rules").get(0).path("steps"))
            if ("applyEffect".equals(step.path("type").asText())) return step.path("effect").path("automation");
        throw new IllegalStateException("The luck charm applies no effect");
    }

    private static ObjectNode request(JsonNode roll, String rule, String label, String... operations) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "hero").put("rule", rule).put("label", label);
        request.putObject("source").put("key", "f1").put("name", "Trick");
        request.putObject("sources").putObject("f1").putNull("expected").put("kind", "feature").put("name", "Trick");
        ArrayNode ops = request.putArray("operations");
        for (String op : operations) ops.add(json(op));
        ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
        reference.set("rolls", roll.path("rolls").deepCopy());
        reference.set("total", roll.path("total").deepCopy());
        return request;
    }

    private static AutomationBatch.Result apply(ObjectNode request, ObjectNode roll, SourceAutomation.V2 rules, long seed) {
        Map<String, ObjectNode> sheets = new java.util.LinkedHashMap<>();
        ObjectNode sheet = MAPPER.createObjectNode();
        sheet.putArray("features").addObject().put("instanceId", "f1").put("name", "Trick");
        sheet.putObject("hope").put("on", 5).put("slots", 6);
        sheet.putObject("stress").put("on", 0).put("slots", 6);
        sheets.put("hero", sheet);
        return AutomationBatch.apply(request, "hero", sheets, 0, new AutomationBatch.PostedRoll(roll.deepCopy(), rules, MAX_DICE, new Random(seed)), java.util.Set.of());
    }

    private static ObjectNode withoutClaims(ObjectNode roll) {
        ObjectNode copy = roll.deepCopy();
        copy.remove("featureUses");
        return copy;
    }

    /** v1's host edit of a damageDice trigger, run through its own code. */
    private static ObjectNode v1Edit(ObjectNode roll, String definition, List<Integer> dice, long seed, List<String> lines) {
        ObjectNode request = MAPPER.createObjectNode();
        request.set("expectedDice", roll.path("rolls").deepCopy());
        ArrayNode selection = request.putArray("dice");
        dice.forEach(selection::add);
        OnlineSessionServer.editDamageDice(roll, json(definition), request, lines, MAX_DICE, new Random(seed));
        return roll;
    }

    private static String editOp(String operation, List<Integer> dice, boolean anyPool) {
        return "{\"type\":\"editDice\",\"source\":\"f1\",\"from\":\"event-roll\",\"operation\":\"" + operation + "\",\"dice\":"
                + dice + (anyPool ? ",\"anyPool\":true" : "") + "}";
    }

    @Test
    void notGoodEnoughRerollsThePickedDamageDiceAsV1() {
        SourceAutomation.V2 rules = rules(catalogAutomation("domain-cards.json", "not-good-enough", null));
        String label = "Not Good Enough: reroll 1s and 2s";
        for (long seed = 1; seed <= 20; seed++) {
            List<String> v1Lines = new ArrayList<>();
            ObjectNode v1 = v1Edit(damageRoll(), "{\"label\":\"" + label + "\",\"damageDice\":\"reroll\",\"damageDiceBelow\":3}", List.of(0, 2), seed, v1Lines);
            AutomationBatch.Result v2 = apply(request(damageRoll(), "trigger-reroll", label, editOp("reroll", List.of(0, 2), false)),
                    damageRoll(), rules, seed);
            assertEquals(v1, withoutClaims(v2.postedRoll()), "seed " + seed);
            // Documented wording difference: v1 "Rerolled damage die N" and "Damage total", v2 the generic "die" and "Roll total".
            assertEquals(v1Lines.stream().map(line -> line.replace("damage die", "die").replace("Damage total", "Roll total")).toList(), v2.reports());
        }
    }

    @Test
    void manipulateMagicDoublesThePickedDieAsV1() {
        SourceAutomation.V2 rules = rules(catalogAutomation("classes.json", "sorcerer-primal-origin-foundation", "Manipulate Magic"));
        String label = "Manipulate Magic: double a die";
        ObjectNode v1 = v1Edit(damageRoll(), "{\"label\":\"" + label + "\",\"damageDice\":\"double\"}", List.of(1), 1, new ArrayList<>());
        AutomationBatch.Result v2 = apply(request(damageRoll(), "trigger-damage", label,
                "{\"type\":\"spend\",\"resource\":{\"resource\":{\"actor\":\"hero\",\"track\":\"stress\"}},\"amount\":1,\"before\":0,\"after\":1}",
                editOp("double", List.of(1), false)), damageRoll(), rules, 1);
        assertEquals(v1, withoutClaims(v2.postedRoll()));
        assertEquals(24, v2.postedRoll().path("total").asInt());
    }

    @Test
    void theLuckCharmRerollsAnyOtherDieAsV1AndRoutesTheHopeDieToADualityReroll() {
        SourceAutomation.V2 rules = rules(charmAutomation());
        String label = "Use foraged luck charm: reroll a die";
        String definition = "{\"label\":\"" + label + "\",\"damageDice\":\"reroll\",\"rerollAnyDie\":true}";
        // A subtracted die, a Combo Strike die and a damage die: v1's luck charm takes any of them.
        for (var pick : List.of(Map.entry(attackRoll(), 2), Map.entry(damageRoll(), 4), Map.entry(damageRoll(), 0)))
            for (long seed = 1; seed <= 10; seed++) {
                ObjectNode roll = pick.getKey();
                List<String> v1Lines = new ArrayList<>();
                ObjectNode v1 = v1Edit(roll.deepCopy(), definition, List.of(pick.getValue()), seed, v1Lines);
                AutomationBatch.Result v2 = apply(request(roll, "trigger-reroll", label, editOp("reroll", List.of(pick.getValue()), true)), roll, rules, seed);
                assertEquals(v1, withoutClaims(v2.postedRoll()), roll.path("source").asText() + " die " + pick.getValue() + " seed " + seed);
                assertEquals(v1Lines, v2.reports());
            }
        // The Hope die: v1 rerolls it as a die of the roll and recomputes the outcome; v2's Duality reroll ends with the same dice,
        // total and outcome (only the breakdown note and report wording differ).
        for (long seed = 1; seed <= 10; seed++) {
            ObjectNode v1 = v1Edit(attackRoll(), definition, List.of(0), seed, new ArrayList<>());
            AutomationBatch.Result v2 = apply(request(attackRoll(), "trigger-reroll", label,
                    "{\"type\":\"dualityDice\",\"source\":\"f1\",\"operation\":\"reroll\",\"die\":\"hope\"}"), attackRoll(), rules, seed);
            assertEquals(v1.path("rolls"), v2.postedRoll().path("rolls"), "seed " + seed);
            assertEquals(v1.path("total"), v2.postedRoll().path("total"));
            assertEquals(v1.path("outcome"), v2.postedRoll().path("outcome"));
        }
    }

    @Test
    void weaponSpecialistRerollsThePoolsOnesAsV1() {
        SourceAutomation.V2 rules = rules(catalogAutomation("classes.json", "warrior-call-of-the-slayer-specialization", "Weapon Specialist"));
        for (long seed = 1; seed <= 20; seed++) {
            ObjectNode v1 = attackRoll();
            WarriorAutomation.rerollOnes(v1, "slayer-dice", MAX_DICE, new Random(seed), new ArrayList<>());
            AutomationBatch.Result v2 = apply(request(attackRoll(), "trigger-reroll", "Reroll Slayer Dice showing 1",
                    "{\"type\":\"use\",\"source\":\"f1\",\"counter\":\"source\",\"used\":1,\"max\":1,\"per\":\"longRest\"}",
                    editOp("reroll", List.of(3, 5), false)), attackRoll(), rules, seed);
            ObjectNode edited = withoutClaims(v2.postedRoll());
            assertEquals(v1.path("rolls"), edited.path("rolls"), "seed " + seed);
            assertEquals(v1.path("total"), edited.path("total"));
            assertEquals(v1.path("breakdown").get(3).path("rolls"), edited.path("breakdown").get(3).path("rolls"));
            assertEquals(v1.path("breakdown").get(3).path("total"), edited.path("breakdown").get(3).path("total"));
        }
    }

    @Test
    void anyPoolIsAuthorizedOnlyByAStepThatDeclaresIt() {
        // Without anyPool the host refuses a subtracted die, as before I4b.
        SourceAutomation.V2 plain = rules(catalogAutomation("domain-cards.json", "not-good-enough", null));
        assertThrows(IllegalArgumentException.class, () -> apply(request(attackRoll(), "trigger-reroll", "x",
                editOp("reroll", List.of(2), false)), attackRoll(), rules(json("""
                {"rules":[{"id":"trigger-reroll","label":"x","trigger":{"type":"roll","phase":"after","on":"any","activation":"optional"},
                 "steps":[{"type":"editDice","roll":{"expr":"event.roll"},"operation":"reroll","where":{"expr":"true"}}]}]}""")), 1));
        // An anyPool edit needs an anyPool step, and an anyPool step authorizes no plain edit.
        assertEquals(403, assertThrows(AutomationBatch.Rejection.class, () -> apply(request(damageRoll(), "trigger-reroll", "x",
                editOp("reroll", List.of(0), true)), damageRoll(), plain, 1)).status());
        assertEquals(403, assertThrows(AutomationBatch.Rejection.class, () -> apply(request(damageRoll(), "trigger-reroll", "x",
                editOp("reroll", List.of(0), false)), damageRoll(), rules(charmAutomation()), 1)).status());
        // anyPool: false matches no anyPool step either (and the shape check would refuse it).
        assertEquals(403, assertThrows(AutomationBatch.Rejection.class, () -> apply(request(damageRoll(), "trigger-reroll", "x",
                editOp("reroll", List.of(0), false).replace("}", ",\"anyPool\":false}")), damageRoll(), rules(charmAutomation()), 1)).status());
    }
}
