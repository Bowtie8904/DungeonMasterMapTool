package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.testkit.Json;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The batches the browser runtime builds for a potion that rolls a d12 per Hope slot (Test Doom Roll Potion: rolls, the scars core
 * track, an HP clear held by the healing floor, Stress, the untouchable effect and the potion used up) and for a ward spell (Test
 * Life Ward: Hope and the ward effect, stacking replaceSourceEverywhere) apply on the host and leave the sheets as each scenario
 * expects (the death state synchronized after the scars change). The host's death resolution reads the applied ward as a Life Ward.
 */
class AutomationBatchDeathItemsTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final JsonNode POTION = TestCatalogs.entry("consumables", "test-doom-roll-potion");
    private static final JsonNode WARD = TestCatalogs.entry("domain-cards", "test-life-ward-card");

    /** One batch: the sheets before it (by actor ID), the request and what each sheet holds after it. */
    private record Scenario(String name, Map<String, ObjectNode> start, ObjectNode request, ObjectNode expected) {
    }

    private static ObjectNode character(String name, int hp, int stress, int hope, int permanentHp) {
        return Json.obj().put("name", name).put("level", 3).<ObjectNode>set("hp", track(hp, 6, 12)).<ObjectNode>set("stress", track(stress, 6, 12))
                .<ObjectNode>set("hope", track(hope, 6, 6)).<ObjectNode>set("armorTrack", track(0, 3, 12)).put("permanentHp", permanentHp)
                .put("scars", 0).<ObjectNode>set("effects", Json.array("[]")).<ObjectNode>set("loadout", Json.array("[]"))
                .set("inventory", Json.array("[]"));
    }

    private static ObjectNode track(int on, int slots, int total) {
        return Json.obj().put("slots", slots).put("total", total).put("on", on);
    }

    private static ObjectNode request(String key, String name, String kind, String rule) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "pc-1").put("label", name).put("rule", rule);
        request.putObject("source").put("key", key).put("name", name);
        request.putObject("sources").putObject(key).putNull("expected").put("kind", kind).put("name", name);
        request.putArray("operations");
        return request;
    }

    private static ObjectNode op(ObjectNode request, String type) {
        return request.withArray("operations").addObject().put("type", type);
    }

    private static ObjectNode trackChange(ObjectNode request, String track, String operation, int requested, int amount, int before) {
        ObjectNode change = op(request, "change").put("operation", operation).put("requested", requested).put("amount", amount)
                .put("before", before).put("after", "clear".equals(operation) ? before - amount : before + amount);
        change.putObject("resource").putObject("resource").put("actor", "pc-1").put("track", track);
        return change;
    }

    private static void report(ObjectNode request, String text) {
        op(request, "report").put("source", "item-5").put("text", text);
    }

    /** A plain roll of d12s with the given faces. */
    private static void roll(ObjectNode request, int... faces) {
        ObjectNode roll = Json.obj("""
                {'kind':'plain','tags':[],'weapon':false,'magic':false,'weaponName':'','weaponRange':'','ownWeapon':false,'damageSource':'',
                 'spellCard':'','spellDomain':'','attackOutcome':'','hasDuality':false,'hope':0,'fear':0,'critical':false,'outcome':'',
                 'successKnown':false,'success':false,'difficulty':0}""");
        ArrayNode dice = roll.putArray("dice");
        int total = 0;
        for (int face : faces) {
            dice.addObject().put("face", face).put("sides", 12).put("kept", true).put("source", POTION.path("name").asText()).put("pool", "dice");
            total += face;
        }
        roll.put("total", total);
        op(request, "roll").putObject("roll").set("roll", roll);
    }

    /** The first effect an {@code applyEffect} step of {@code steps} (searched in nested steps) applies. */
    private static JsonNode appliedEffect(JsonNode steps) {
        for (JsonNode step : steps) {
            if ("applyEffect".equals(step.path("type").asText())) return step.path("effect");
            for (String nested : List.of("then", "else", "steps")) {
                JsonNode found = appliedEffect(step.path(nested));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static JsonNode rule(JsonNode entry, String id) {
        for (JsonNode rule : entry.path("automation").path("rules")) if (id.equals(rule.path("id").asText())) return rule;
        throw new AssertionError(id);
    }

    /**
     * The potion drunk by a character with 6 Hope slots, {@code hope} of them marked: the dice rolls, the slot reports, and (when a
     * slot stops the rolling) the HP and Stress clears and the effect, then the scars and the potion used up.
     */
    private static Scenario potion(String name, int hp, int stress, int hope, int permanentHp, int[] first, int[] second, int stop,
                                   int hpCleared, String expected) {
        ObjectNode actor = character("Aria", hp, stress, hope, permanentHp);
        actor.withArray("inventory").addObject().put("name", POTION.path("name").asText()).put("note", "").put("type", "consumable").put("qty", 2)
                .put("capped", true).<ObjectNode>set("automation", POTION.path("automation").deepCopy()).put("instanceId", "item-5");
        ObjectNode request = request("item-5", POTION.path("name").asText(), "item", "action-drink");
        roll(request, first);
        roll(request, second);
        for (int slot = 0; slot < Math.min(stop + 1, 6); slot++)
            report(request, "test: slot " + (slot + 1) + " " + (slot < hope ? Math.max(first[slot], second[slot]) : first[slot]));
        if (stop < 6) {
            trackChange(request, "hp", "clear", hp, hpCleared, hp);
            trackChange(request, "stress", "clear", stress, stress, stress);
            op(request, "applyEffect").put("holder", "pc-1").put("id", "doom-effect").put("source", "item-5")
                    .<ObjectNode>set("effect", appliedEffect(rule(POTION, "action-drink").path("steps")).deepCopy()).putObject("params");
        }
        trackChange(request, "scars", "mark", stop, stop, 0);
        report(request, "test: " + stop + " scars");
        op(request, "consumeItem").put("source", "item-5").put("amount", 1).put("before", 2).put("after", 1);
        Map<String, ObjectNode> start = new LinkedHashMap<>();
        start.put("pc-1", actor);
        return new Scenario(name, start, request, Json.obj("{'pc-1':" + expected + "}"));
    }

    private static List<Scenario> scenarios() {
        String untouchable = appliedEffect(rule(POTION, "action-drink").path("steps")).path("name").asText();
        return List.of(
                // The marked first slot keeps the higher of two dice; the third slot's 12 stops the rolling.
                potion("the third slot rolls a 12 after a marked slot", 3, 2, 1, 0, new int[] {3, 7, 12, 9, 9, 9}, new int[] {5, 1, 1, 1, 1, 1}, 2, 3,
                        "{'hp':0,'stress':0,'scars':2,'hope':1,'hopeSlots':4,'effects':['" + untouchable + "'],'qty':1}"),
                potion("no slot rolls a 12", 2, 0, 0, 0, new int[] {1, 2, 3, 4, 5, 6}, new int[] {1, 1, 1, 1, 1, 1}, 6, 0,
                        "{'hp':2,'stress':0,'scars':6,'hope':0,'hopeSlots':0,'effects':[],'qty':1}"),
                // 2 permanently marked HP stay marked: 5 requested, 3 cleared.
                potion("the healing floor keeps permanently marked HP", 5, 0, 0, 2, new int[] {11, 12, 1, 1, 1, 1}, new int[] {1, 1, 1, 1, 1, 1}, 1, 3,
                        "{'hp':2,'stress':0,'scars':1,'hope':0,'hopeSlots':5,'effects':['" + untouchable + "'],'qty':1}"),
                ward());
    }

    /** The ward cast on an offline ally moves the caster's ward off another friend. */
    private static Scenario ward() {
        String name = WARD.path("name").asText();
        JsonNode effect = appliedEffect(rule(WARD, "action-use").path("steps"));
        ObjectNode caster = character("Caster", 0, 0, 6, 0);
        caster.withArray("loadout").addObject().put("level", WARD.path("level").asInt()).put("domain", WARD.path("domain").asText())
                .put("type", WARD.path("cardType").asText()).put("name", name).put("text", WARD.path("text").asText())
                .put("recall", WARD.path("recall").asInt()).<ObjectNode>set("automation", WARD.path("automation").deepCopy()).put("instanceId", "card-1");
        ObjectNode friend = character("Friend", 0, 0, 2, 0);
        friend.withArray("effects").addObject().put("id", "old-ward").put("name", effect.path("name").asText()).put("key", effect.path("key").asText())
                .put("kind", "buff").put("until", "manual").put("stacking", "replaceSourceEverywhere").put("source", name).put("sourceKey", "card-1")
                .put("sourceActorId", "pc-1").<ObjectNode>set("params", Json.obj()).set("automation", effect.path("automation").deepCopy());
        Map<String, ObjectNode> start = new LinkedHashMap<>();
        start.put("pc-1", caster);
        start.put("pc-2", character("Ally", 0, 0, 2, 0));
        start.put("pc-3", friend);
        int cost = rule(WARD, "action-use").path("steps").path(0).path("amount").asInt();
        ObjectNode request = request("card-1", name, "card", "action-use");
        ObjectNode spend = op(request, "spend").put("amount", cost).put("before", 6).put("after", 6 - cost);
        spend.putObject("resource").putObject("resource").put("actor", "pc-1").put("track", "hope");
        op(request, "applyEffect").put("holder", "pc-2").put("id", "ward-1").put("source", "card-1")
                .<ObjectNode>set("effect", effect.deepCopy()).putObject("params");
        ObjectNode expected = Json.obj();
        expected.putObject("pc-1").put("hope", 6 - cost);
        expected.putObject("pc-2").putArray("effects").add(effect.path("name").asText());
        expected.putObject("pc-3").putArray("effects");
        return new Scenario("ward on an offline ally moves the caster's ward", start, request, expected);
    }

    private static Map<String, ObjectNode> sheets(Scenario scenario) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        scenario.start().forEach((id, sheet) -> out.put(id, sheet.deepCopy()));
        return out;
    }

    private static List<String> effectNames(JsonNode sheet) {
        List<String> names = new ArrayList<>();
        for (JsonNode effect : sheet.path("effects")) names.add(effect.path("name").asText());
        return names;
    }

    @Test
    void batchesLeaveTheSheetsAsExpected() throws Exception {
        List<Scenario> scenarios = scenarios();
        assertEquals(4, scenarios.size());
        for (Scenario scenario : scenarios) {
            String name = scenario.name();
            Map<String, ObjectNode> sheets = sheets(scenario);
            AutomationBatch.apply(scenario.request(), "pc-1", sheets, 0);
            scenario.expected().properties().forEach(entry -> {
                ObjectNode sheet = sheets.get(entry.getKey());
                JsonNode expected = entry.getValue();
                String at = name + ": " + entry.getKey();
                if (expected.has("hp")) assertEquals(expected.path("hp").asInt(), sheet.path("hp").path("on").asInt(), at + " HP");
                if (expected.has("stress")) assertEquals(expected.path("stress").asInt(), sheet.path("stress").path("on").asInt(), at + " Stress");
                if (expected.has("scars")) assertEquals(expected.path("scars").asInt(), sheet.path("scars").asInt(), at + " scars");
                if (expected.has("hope")) assertEquals(expected.path("hope").asInt(), sheet.path("hope").path("on").asInt(), at + " Hope");
                // The host's death-state follow-up after the scars change crosses out the Hope slots.
                if (expected.has("hopeSlots"))
                    assertEquals(expected.path("hopeSlots").asInt(), sheet.path("hope").path("slots").asInt(), at + " Hope slots");
                if (expected.has("qty")) assertEquals(expected.path("qty").asInt(), sheet.path("inventory").path(0).path("qty").asInt(), at + " potions");
                if (expected.has("effects")) {
                    List<String> names = new ArrayList<>();
                    expected.path("effects").forEach(effect -> names.add(effect.asText()));
                    assertEquals(names, effectNames(sheet), at + " effects");
                }
            });
        }
    }

    @Test
    void theAppliedWardIsALifeWardOwnedByItsCaster() throws Exception {
        Scenario scenario = ward();
        Map<String, ObjectNode> sheets = sheets(scenario);
        assertTrue(DeathMoves.isLifeWard(sheets.get("pc-3").path("effects").path(0)), "the friend's old ward is a ward");
        AutomationBatch.Result result = AutomationBatch.apply(scenario.request(), "pc-1", sheets, 0);
        JsonNode ward = sheets.get("pc-2").path("effects").path(0);
        assertTrue(DeathMoves.isLifeWard(ward));
        assertEquals("pc-1", ward.path("sourceActorId").asText());
        assertEquals("manual", ward.path("until").asText());
        assertTrue(result.changedActors().contains("pc-3"), "the swept sheet is saved with the batch");
    }
}
