package dmmt.online;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.List;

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
    void capacityEffectsAdjustSlotsAndRestoreThemWhenRemoved() {
        ObjectNode definition = mapper.createObjectNode().put("name", "Vigor").put("kind", "buff");
        definition.putArray("parts").addObject().put("type", "stat").put("target", "hpSlots").put("value", 2);
        ObjectNode effect = DmCustomEffects.createV1(definition);
        ObjectNode sheet = mapper.createObjectNode();
        sheet.putObject("hp").put("total", 12).put("slots", 6).put("on", 6);
        sheet.putObject("stress").put("total", 12).put("slots", 6).put("on", 0);
        sheet.putArray("effects").add(effect);
        DmCustomEffects.reconcileCapacity(sheet);
        DmCustomEffects.reconcileCapacity(sheet);
        assertEquals(8, sheet.path("hp").path("slots").asInt());
        assertEquals(2, sheet.path("capacityApplied").path("hp").asInt());
        ((com.fasterxml.jackson.databind.node.ArrayNode) sheet.path("effects")).removeAll();
        DmCustomEffects.reconcileCapacity(sheet);
        assertEquals(6, sheet.path("hp").path("slots").asInt());
        assertEquals(6, sheet.path("hp").path("on").asInt());
        assertFalse(sheet.has("capacityApplied"));
    }

    @Test
    void createsDamageMitigationWithTheSelectedType() {
        ObjectNode definition = mapper.createObjectNode().put("name", "Ward").put("kind", "buff");
        definition.putArray("parts").addObject().put("type", "mitigation").put("target", "magic").put("mode", "halve");
        var option = DmCustomEffects.createV1(definition).path("mitigation").get(0);
        assertTrue(option.path("passive").asBoolean());
        assertTrue(option.path("halve").asBoolean());
        assertEquals("magic", option.path("when").path("type").asText());
        // Task L3: the DM dialog now creates it as the v2 effect's own damage.before rule.
        var rule = DmCustomEffects.create(definition).path("automation").path("rules").get(0);
        assertEquals("damage.before", rule.path("trigger").path("event").asText());
        assertEquals("halve", rule.path("steps").get(1).path("operation").asText());
    }

    @Test
    void createsPenaltyDiceAsSubtractedRollModifierDiceAndRejectsMalformedDice() {
        ObjectNode definition = mapper.createObjectNode().put("name", "Hex").put("kind", "debuff");
        ObjectNode part = definition.putArray("parts").addObject().put("type", "roll")
                .put("target", "attack").put("value", -1).put("dice", "-d6");
        var modifier = DmCustomEffects.createV1(definition).path("modifiers").get(0);
        assertEquals(-1, modifier.path("value").asInt());
        assertEquals("-1d6", modifier.path("dice").asText());
        // Task M3b: the penalty die is a subtracted rollModifier die of an automatic before-roll rule.
        var rule = DmCustomEffects.create(definition).path("automation").path("rules").get(0);
        assertEquals("before", rule.path("trigger").path("phase").asText());
        var step = rule.path("steps").get(0);
        assertEquals(-1, step.path("value").asInt());
        assertEquals(mapper.createObjectNode().put("count", 1).put("sides", 6).put("subtract", true), step.path("dice"));
        part.put("dice", "1d6+100");
        assertThrows(IllegalArgumentException.class, () -> DmCustomEffects.create(definition));
    }
}
