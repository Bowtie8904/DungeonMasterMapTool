package dmmt.online;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;


import static org.junit.jupiter.api.Assertions.*;

class DmCustomEffectsTest {
    private final ObjectMapper mapper = new ObjectMapper();

    private ObjectNode definition() {
        ObjectNode definition = mapper.createObjectNode().put("name", "Rally Die").put("kind", "buff")
                .put("until", "scene").put("uses", 2);
        definition.putArray("parts").addObject().put("type", "option").put("target", "action")
                .put("value", 0).put("dice", "1d6");
        return definition;
    }

    @Test
    void rejectsUnsupportedOrInvalidDefinitions() {
        ObjectNode badDice = definition();
        ((ObjectNode) badDice.path("parts").get(0)).put("dice", "1d999");
        assertThrows(IllegalArgumentException.class, () -> DmCustomEffects.create(badDice));
        ObjectNode invalidStat = definition();
        ((ObjectNode) invalidStat.path("parts").get(0)).put("type", "stat").put("target", "hp");
        assertThrows(IllegalArgumentException.class, () -> DmCustomEffects.create(invalidStat));
    }

    @Test
    void capacityGrantsAdjustSlotsAndRestoreThemWhenRemoved() {
        ObjectNode sheet = mapper.createObjectNode();
        sheet.putObject("hp").put("total", 12).put("slots", 6).put("on", 6);
        sheet.putObject("stress").put("total", 12).put("slots", 6).put("on", 0);
        int[] grant = {2};
        DmCustomEffects.reconcileCapacity(sheet, kind -> kind.equals("hp") ? grant[0] : 0);
        DmCustomEffects.reconcileCapacity(sheet, kind -> kind.equals("hp") ? grant[0] : 0);
        assertEquals(8, sheet.path("hp").path("slots").asInt());
        assertEquals(2, sheet.path("capacityApplied").path("hp").asInt());
        grant[0] = 0;
        DmCustomEffects.reconcileCapacity(sheet, kind -> kind.equals("hp") ? grant[0] : 0);
        assertEquals(6, sheet.path("hp").path("slots").asInt());
        assertEquals(6, sheet.path("hp").path("on").asInt());
        assertFalse(sheet.has("capacityApplied"));
    }

    @Test
    void aTokenIconLinksTheEffectToACustomTokenCondition() {
        ObjectNode definition = mapper.createObjectNode().put("name", "Ward").put("kind", "buff").put("iconId", "cond_blessed");
        definition.putArray("parts").addObject().put("type", "mitigation").put("target", "magic").put("mode", "halve");
        ObjectNode effect = DmCustomEffects.create(definition);
        assertEquals(effect.path("id").asText(), effect.path("onlineCondition").path("id").asText());
        assertEquals("cond_blessed", effect.path("onlineCondition").path("iconId").asText());
        // The sheet's effects become the token's conditions: the icon shows on the token, with the effect's name.
        var conditions = OnlineTokenConditions.actorConditions(mapper.createObjectNode().set("effects", mapper.createArrayNode().add(effect)));
        assertEquals(1, conditions.size());
        assertEquals("custom", conditions.get(0).getType());
        assertEquals("Ward", conditions.get(0).getName());
        assertEquals("cond_blessed", conditions.get(0).getIconId());

        definition.remove("iconId");
        assertTrue(DmCustomEffects.create(definition).path("onlineCondition").isMissingNode());
        definition.put("iconId", "cond_invisible");
        assertThrows(IllegalArgumentException.class, () -> DmCustomEffects.create(definition));
        definition.put("iconId", "cond_blessed").put("name", "x".repeat(81));
        assertThrows(IllegalArgumentException.class, () -> DmCustomEffects.create(definition));
    }

    @Test
    void createsDamageMitigationWithTheSelectedType() {
        ObjectNode definition = mapper.createObjectNode().put("name", "Ward").put("kind", "buff");
        definition.putArray("parts").addObject().put("type", "mitigation").put("target", "magic").put("mode", "halve");
        var rule = DmCustomEffects.create(definition).path("automation").path("rules").get(0);
        assertEquals("damage.before", rule.path("trigger").path("event").asText());
        assertEquals("event.damage.type == \"magic\"", rule.path("steps").get(0).path("when").path("expr").asText());
        assertEquals("halve", rule.path("steps").get(1).path("operation").asText());
    }

    @Test
    void createsPenaltyDiceAsSubtractedRollModifierDiceAndRejectsMalformedDice() {
        ObjectNode definition = mapper.createObjectNode().put("name", "Hex").put("kind", "debuff");
        ObjectNode part = definition.putArray("parts").addObject().put("type", "roll")
                .put("target", "attack").put("value", -1).put("dice", "-d6");
        // The penalty die (-d6, read as -1d6) is a subtracted rollModifier die of an automatic before-roll rule.
        var rule = DmCustomEffects.create(definition).path("automation").path("rules").get(0);
        assertEquals("before", rule.path("trigger").path("phase").asText());
        var step = rule.path("steps").get(0);
        assertEquals(-1, step.path("value").asInt());
        assertEquals(mapper.createObjectNode().put("count", 1).put("sides", 6).put("subtract", true), step.path("dice"));
        part.put("dice", "1d6+100");
        assertThrows(IllegalArgumentException.class, () -> DmCustomEffects.create(definition));
    }

    @Test
    void optionsChangeDualityAndAdvantageDiceButNotOnDamageRolls() {
        ObjectNode definition = mapper.createObjectNode().put("name", "Dread").put("kind", "debuff");
        ObjectNode part = definition.putArray("parts").addObject().put("type", "option").put("target", "action")
                .put("value", 0).put("dice", "").put("defaultOn", true).put("fearDie", 20).put("disadvantageDie", 8);
        var rule = DmCustomEffects.create(definition).path("automation").path("rules").get(0);
        assertTrue(rule.path("trigger").path("defaultOn").asBoolean());
        var steps = rule.path("steps");
        assertEquals(mapper.createObjectNode().put("type", "dualityDice").put("operation", "replaceDie").put("die", "fear")
                .put("size", 20), steps.get(1));
        assertEquals(mapper.createObjectNode().put("type", "dualityDice").put("operation", "disadvantageDie").put("size", 8),
                steps.get(2));
        part.put("fearDie", 10);
        assertThrows(IllegalArgumentException.class, () -> DmCustomEffects.create(definition));
        part.put("fearDie", 20).put("target", "damage");
        assertThrows(IllegalArgumentException.class, () -> DmCustomEffects.create(definition));
    }
}
