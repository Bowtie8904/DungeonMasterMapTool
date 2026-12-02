package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SourceAutomation;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task K1 (Help an Ally), the host half of k1-help-ally.test.ts: the v2 help effect the host builds (the shared fixture, beside v1's),
 * the pool of a roll sent with v2 help against v1's transactional help roll, and the batch's {@code helpAlly} operation.
 */
class K1HelpAllyTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path FIXTURE = Path.of("src/test/resources/daggerheart/automation-v2/k1-help-ally.json");

    @Test
    void theHostBuildsTheSharedV1AndV2HelpEffects() throws Exception {
        JsonNode cases = MAPPER.readTree(Files.readString(FIXTURE)).path("cases");
        assertEquals(3, cases.size());
        for (JsonNode item : cases) {
            JsonNode grant = item.path("grant");
            ArrayNode experiences = MAPPER.createArrayNode();
            for (JsonNode experience : grant.path("experiences"))
                experiences.addObject().put("name", experience.path("name").asText()).put("mod", experience.path("mod").asInt());
            ObjectNode rule = MAPPER.createObjectNode().put("die", grant.path("die").asInt());
            if (grant.path("spellcastOnly").asBoolean()) rule.put("spellcastOnly", true);
            ObjectNode v1 = HelpAllyRules.effect(grant.path("helper").path("id").asText(), grant.path("helper").path("name").asText(), rule, experiences);
            v1.put("id", grant.path("id").asText());
            assertEquals(item.path("v1"), v1, item.path("name").asText());
            ObjectNode v2 = HelpAllyRules.v2Effect(grant.path("id").asText(), grant.path("helper").path("id").asText(),
                    grant.path("helper").path("name").asText(), grant.path("die").asInt(), grant.path("spellcastOnly").asBoolean(),
                    HelpAllyRules.experiences(experiences));
            assertEquals(item.path("v2"), v2, item.path("name").asText());
            // The built effect is valid v2 automation.
            assertTrue(SourceAutomation.of(v2.path("automation")).validate("classes", v2.path("name").asText()).valid());
        }
    }

    /** A breakdown entry rolled as one die. */
    private static ObjectNode die(ArrayNode breakdown, String label, int sides, int face) {
        ObjectNode part = breakdown.addObject().put("label", label).put("expression", "1d" + sides).put("total", face);
        part.putArray("rolls").add(face);
        return part;
    }

    /** A Duality action roll of Hope 9, Fear 4 and +3, with the roller's own advantage die when {@code own} is set. */
    private static ObjectNode roll(Integer own) {
        ObjectNode roll = MAPPER.createObjectNode().put("kind", "duality").put("source", "action,trait:Agility");
        ArrayNode rolls = roll.putArray("rolls").add(9).add(4);
        ArrayNode breakdown = roll.putArray("breakdown");
        die(breakdown, "Hope die", 12, 9);
        die(breakdown, "Fear die", 12, 4);
        int total = 16;
        if (own != null) {
            die(breakdown, "Advantage", 6, own);
            rolls.add(own);
            total += own;
        }
        breakdown.addObject().put("label", "Agility").put("expression", "3").put("total", 3).putArray("rolls");
        roll.put("total", total);
        return roll;
    }

    @Test
    void aRollSentWithV2HelpPoolsLikeV1sTransactionalHelpRoll() {
        for (Integer own : new Integer[]{null, 2, 6}) {
            for (int face : new int[]{1, 5, 8}) {
                // v1: the host rolls the helper die of the help effect in its transactional roll.
                ObjectNode sheet = MAPPER.createObjectNode();
                ObjectNode effect = HelpAllyRules.effect("helper", "Helper", MAPPER.createObjectNode().put("die", 8), MAPPER.createArrayNode());
                sheet.withArray("effects").add(effect);
                ObjectNode input = MAPPER.createObjectNode().put("kind", "duality").put("source", "action,trait:Agility").put("helpAdvantage", true);
                input.putArray("hostOptions").addObject().put("key", "effect:" + effect.path("id").asText()).put("id", "help").put("helpAllyDie", 8);
                ObjectNode legacy = roll(own);
                Random fixed = new Random() { @Override public int nextInt(int bound) { return face - 1; } };
                assertTrue(HelpAllyRules.applyRoll(sheet, input, legacy, 50, fixed));

                // v2: the roll already carries the helper die (the ordinary roll path rolled it), which the host pools.
                ObjectNode modern = roll(own);
                ObjectNode part = die((ArrayNode) modern.path("breakdown"), "Help from Helper", 8, face);
                part.putArray("notes").addObject().put("label", "Help an Ally").put("impact", "Only the highest advantage die counts");
                ((ArrayNode) modern.path("rolls")).add(face);
                modern.put("total", modern.path("total").asInt() + face);
                ObjectNode request = MAPPER.createObjectNode().put("kind", "duality").put("source", "action,trait:Agility");
                request.putArray("contributions").addObject().put("label", "Help from Helper").put("expression", "1d8");
                request.putObject("advantagePool").putArray("labels").add("Help from Helper");
                ((ObjectNode) request.path("advantagePool")).putArray("sourceKeys").add("effect:help-1");
                modern.set("helpAlly", HelpAllyRules.pool(request));
                HelpAllyRules.refreshPool(modern);

                String scenario = "own " + own + ", helper " + face;
                assertEquals(legacy.path("total").asInt(), modern.path("total").asInt(), scenario);
                assertEquals(legacy.path("helpAlly").path("highest").asInt(), modern.path("helpAlly").path("highest").asInt(), scenario);
                for (String label : List.of("Advantage", "Help from Helper")) {
                    JsonNode a = find(legacy, label), b = find(modern, label);
                    assertEquals(a == null ? null : a.path("total"), b == null ? null : b.path("total"), scenario + " " + label);
                    // v1 leaves the winner without a dropped list where the pool refresh writes an empty one: the same "kept".
                    assertEquals(a == null ? null : dropped(a), b == null ? null : dropped(b), scenario + " " + label);
                }
                // A later edit of a pooled die recomputes the pool the same way (HelpAllyRules.refreshPool after a reroll).
                HelpAllyRules.refreshPool(modern);
                assertEquals(legacy.path("total").asInt(), modern.path("total").asInt(), scenario);
            }
        }
    }

    private static JsonNode dropped(JsonNode part) {
        return part.has("dropped") ? part.path("dropped") : MAPPER.createArrayNode();
    }

    private static JsonNode find(JsonNode roll, String label) {
        for (JsonNode part : roll.path("breakdown")) if (label.equals(part.path("label").asText())) return part;
        return null;
    }

    @Test
    void thePoolIsOnlyForADualityActionRollThatNamesItsHelperDice() {
        ObjectNode request = MAPPER.createObjectNode().put("kind", "duality").put("source", "action");
        request.putArray("contributions").addObject().put("label", "Help from Helper").put("expression", "1d8");
        request.putObject("advantagePool").putArray("labels").add("Help from Helper");
        ((ObjectNode) request.path("advantagePool")).putArray("sourceKeys").add("effect:help-1");
        HelpAllyRules.pool(request);
        for (String source : List.of("reaction", "action,damage", "")) {
            ObjectNode wrong = request.deepCopy().put("source", source);
            assertThrows(IllegalArgumentException.class, () -> HelpAllyRules.pool(wrong), source);
        }
        ObjectNode unnamed = request.deepCopy();
        ((ArrayNode) unnamed.path("advantagePool").path("labels")).add("Hope die?");
        assertThrows(IllegalArgumentException.class, () -> HelpAllyRules.pool(unnamed));
        ObjectNode foreign = request.deepCopy();
        ((ArrayNode) foreign.path("advantagePool").path("sourceKeys")).set(0, "card:Other");
        assertThrows(IllegalArgumentException.class, () -> HelpAllyRules.pool(foreign));
    }

    private static final String HELP_RULES = """
            {"rules":[{"id":"limits","trigger":{"type":"passive"},"steps":[{"type":"counter","id":"source","max":1,"per":"scene"}]},
              {"id":"action-help","label":"Help","trigger":{"type":"action"},"steps":[
                {"type":"spend","resource":{"track":"hope"},"amount":1},{"type":"use","counter":"source","deferred":true},
                {"type":"helpAlly","die":10}]}]}""";

    private static ObjectNode batch(int die, String ally) throws Exception {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "helper").put("rule", "action-help");
        request.putObject("source").put("key", "f1").put("name", "Epic Poetry");
        request.putObject("sources").putObject("f1").putNull("expected").put("kind", "feature").put("name", "Epic Poetry");
        ArrayNode operations = request.putArray("operations");
        operations.add(MAPPER.readTree("{\"type\":\"spend\",\"resource\":{\"resource\":{\"actor\":\"helper\",\"track\":\"hope\"}},\"amount\":1,\"before\":3,\"after\":2}"));
        operations.addObject().put("type", "helpAlly").put("source", "f1").put("die", die).put("ally", ally);
        request.putArray("reports");
        return request;
    }

    private static Map<String, ObjectNode> sheets() {
        Map<String, ObjectNode> sheets = new LinkedHashMap<>();
        for (String id : List.of("helper", "ally")) {
            ObjectNode sheet = MAPPER.createObjectNode();
            sheet.putArray("features").addObject().put("instanceId", "f1").put("name", "Epic Poetry");
            sheet.putObject("hope").put("on", 3).put("slots", 6);
            sheets.put(id, sheet);
        }
        return sheets;
    }

    private static AutomationBatch.Result apply(ObjectNode request, Map<String, ObjectNode> sheets) throws Exception {
        SourceAutomation.V2 rules = SourceAutomation.of(MAPPER.readTree(HELP_RULES)).v2("classes", "Epic Poetry");
        return AutomationBatch.apply(request, "helper", sheets, 0, null, Set.of(), (card, spell) -> false, key -> "f1".equals(key) ? rules : null);
    }

    private static int status(org.junit.jupiter.api.function.Executable call) {
        return assertThrows(AutomationBatch.Rejection.class, call).status();
    }

    @Test
    void aBatchHelpsOnlyAsItsHelpRuleSaysAndPaysItsHope() throws Exception {
        Map<String, ObjectNode> sheets = sheets();
        AutomationBatch.Result result = apply(batch(10, "ally"), sheets);
        assertEquals(List.of(new AutomationBatch.Help("f1", "ally", 10, false, 1)), result.helps());
        assertEquals(2, sheets.get("helper").path("hope").path("on").asInt());

        assertEquals(403, status(() -> apply(batch(12, "ally"), sheets())), "Another die than the rule's");
        ObjectNode spellcast = batch(10, "ally");
        ((ObjectNode) spellcast.path("operations").get(1)).put("spellcastOnly", true);
        assertEquals(403, status(() -> apply(spellcast, sheets())), "Another restriction than the rule's");
        assertEquals(400, status(() -> apply(batch(10, "helper"), sheets())), "The helper cannot help themselves");
        assertEquals(403, status(() -> apply(batch(10, "stranger"), sheets())), "The ally must be loaded into the batch");
        ObjectNode twice = batch(10, "ally");
        ((ArrayNode) twice.path("operations")).add(twice.path("operations").get(1).deepCopy());
        assertEquals(400, status(() -> apply(twice, sheets())), "One help per batch");
        ObjectNode other = batch(10, "ally").put("rule", "limits");
        assertEquals(403, status(() -> apply(other, sheets())), "Only a help rule helps");
        assertFalse(result.helps().isEmpty());
        List<String> types = new ArrayList<>();
        for (JsonNode op : batch(10, "ally").path("operations")) types.add(op.path("type").asText());
        assertEquals(List.of("spend", "helpAlly"), types);
    }
}
