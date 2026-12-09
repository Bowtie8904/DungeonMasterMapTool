package dmmt.online;

import dmmt.online.text.TextCatalog;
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
        ObjectNode own = roll.withArray("breakdown").addObject().put("label", TextCatalog.sharedText("roll.breakdown.advantage"))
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
    void refusesAHelpDieOfAnUnsupportedSize() {
        assertThrows(IllegalArgumentException.class, () -> HelpAllyRules.die(MAPPER.getNodeFactory().numberNode(7)));
    }

    @Test
    void helperDiceAreFoundByTheirPlaceInTheRollingOrder() throws Exception {
        ObjectNode sheet = (ObjectNode) MAPPER.readTree("""
                {"effects":[{"id":"e1","name":"Help from Ana","sourceActorId":"ana"},
                            {"id":"e2","name":"Help from Bo","sourceActorId":"bo"},
                            {"id":"e3","name":"Help from Cy","sourceActorId":"cy"}]}""");
        ObjectNode request = (ObjectNode) MAPPER.readTree("""
                {"expression":"2d12+2+1d6+1d8+1d6",
                 "contributions":[{"label":"Duality","expression":"2d12"},{"label":"Agility","expression":"2"},
                                  {"label":"Advantage","expression":"1d6"},{"label":"Help from Ana","expression":"1d8"},
                                  {"label":"Help from Bo","expression":"1d6"},{"label":"Help from Cy","expression":"0"}],
                 "advantagePool":{"labels":["Help from Ana","Help from Bo"],"sourceKeys":["effect:e1","effect:e2"]}}""");
        // 2d12 are dice 0-1, the roller's own advantage die is 2; Cy's help is not in the pool and rolls no die.
        assertEquals(java.util.Map.of(3, "ana", 4, "bo"), HelpAllyRules.helperDice(request, sheet, 100));
        assertEquals(java.util.Map.of(), HelpAllyRules.helperDice(request, MAPPER.createObjectNode(), 100));
        assertEquals(java.util.Map.of(), HelpAllyRules.helperDice(request, null, 100));
    }
}
