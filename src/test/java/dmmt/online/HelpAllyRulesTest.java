package dmmt.online;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class HelpAllyRulesTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void individualDieRerollsRecomputeTheHighestPoolAndDiscardedDice() {
        ObjectNode roll = MAPPER.createObjectNode().put("total", 22);
        roll.putObject("helpAlly").put("highest", 8).putArray("labels").add("Help from Helper");
        ObjectNode own = roll.withArray("breakdown").addObject().put("label", "Advantage")
                .put("expression", "1d6").put("total", 0);
        own.putArray("rolls").add(6);
        own.putArray("dropped").add(0);
        ObjectNode helper = roll.withArray("breakdown").addObject().put("label", "Help from Helper")
                .put("expression", "1d8").put("total", 8);
        helper.putArray("rolls").add(8);
        // The generic reroll path first adds the die's change (6 - 2), even for a discarded die.
        own.put("total", 4);
        HelpAllyRules.refreshPool(roll);
        assertEquals(18, roll.path("total").asInt(), "10 + highest(6, 8), not the discarded die's change.");
        assertEquals(0, own.path("total").asInt());
        assertEquals(8, helper.path("total").asInt());
        assertEquals(8, roll.path("helpAlly").path("highest").asInt());

        // The former winner falls from 8 to 1: the previously discarded own die must now win.
        roll.put("total", 11);
        helper.put("total", 1);
        helper.putArray("rolls").add(1);
        HelpAllyRules.refreshPool(roll);
        assertEquals(16, roll.path("total").asInt());
        assertEquals(6, own.path("total").asInt());
        assertTrue(own.path("dropped").isEmpty());
        assertEquals(0, helper.path("total").asInt());
        assertEquals(0, helper.path("dropped").get(0).asInt());
        assertEquals(6, roll.path("helpAlly").path("highest").asInt());
    }

    @Test
    void helpBuffsAllowManualRemovalButRejectForgeryAndEdits() {
        ObjectNode before = MAPPER.createObjectNode();
        before.withArray("effects").add(HelpAllyRules.effect("helper", "Helper", MAPPER.createObjectNode().put("die", 6),
                MAPPER.createArrayNode()));
        assertDoesNotThrow(() -> HelpAllyRules.validateEffects(before, MAPPER.createObjectNode()));
        ObjectNode edited = before.deepCopy();
        ((ObjectNode) edited.path("effects").get(0).path("helpAlly")).put("die", 10);
        assertThrows(IllegalArgumentException.class, () -> HelpAllyRules.validateEffects(before, edited));
        assertThrows(IllegalArgumentException.class, () -> HelpAllyRules.validateEffects(MAPPER.createObjectNode(), before));
        assertThrows(IllegalArgumentException.class, () -> HelpAllyRules.die(MAPPER.getNodeFactory().numberNode(7)));
    }
}
