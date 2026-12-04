package dmmt.online;

import dmmt.online.automation.TestTexts;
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
            JsonNode catalog = LiveCatalogs.read(file);
            for (JsonNode entry : catalog.path("entries"))
                if (id.equals(entry.path("id").asText())) {
                    if (feature == null) return entry.path("automation");
                    for (JsonNode item : entry.path("features")) if (feature.equals(item.path("name").asText())) return item.path("automation");
                }
        } catch (Exception e) { throw new IllegalStateException(e); }
        throw new IllegalStateException("Missing " + file + " " + id);
    }

    private static SourceAutomation.V2 rules(JsonNode automation) {
        SourceAutomation.Validation validation = SourceAutomation.of(TestTexts.filled(automation, "Trick")).validate("classes", "Trick");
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

    private static String editOp(String operation, List<Integer> dice, boolean anyPool) {
        return "{\"type\":\"editDice\",\"source\":\"f1\",\"from\":\"event-roll\",\"operation\":\"" + operation + "\",\"dice\":"
                + dice + (anyPool ? ",\"anyPool\":true" : "") + "}";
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
