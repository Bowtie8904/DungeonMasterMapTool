package dmmt.ui;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The Effects editor's amount field and the plain-language wording of stored rules. */
class EffectRulesTest {
    private final ObjectMapper mapper = new ObjectMapper();

    private ObjectNode amount(String text) {
        ObjectNode part = mapper.createObjectNode();
        EffectRules.readAmount(text, part, false);
        return part;
    }

    @Test
    void amountsAreReadAsAModifierAndADie() {
        assertEquals("{\"value\":2,\"dice\":\"\"}", amount("+2").toString());
        assertEquals("{\"value\":-1,\"dice\":\"\"}", amount("-1").toString());
        assertEquals("{\"value\":0,\"dice\":\"1d4\"}", amount("+1d4").toString());
        assertEquals("{\"value\":0,\"dice\":\"1d6\"}", amount("d6").toString());
        assertEquals("{\"value\":0,\"dice\":\"-2d6\"}", amount("-2d6").toString());
        assertEquals("{\"value\":1,\"dice\":\"1d4\"}", amount("+1 + 1d4").toString());
        assertEquals("{\"value\":2,\"dice\":\"-1d6\"}", amount("2-d6").toString());
        assertThrows(IllegalArgumentException.class, () -> amount("lots"));
        assertThrows(IllegalArgumentException.class, () -> amount(""));
    }

    @Test
    void amountsShowAsTheyAreTyped() {
        for (String text : new String[]{"+2", "-1", "+1d4", "-2d6", "+1+1d4"})
            assertEquals(text, EffectRules.amount(amount(text)));
    }

    @Test
    void storedRulesReadAsSentences() {
        ObjectNode roll = mapper.createObjectNode().put("type", "roll").put("target", "attack").put("value", 0).put("dice", "1d4");
        assertEquals("Add +1d4 to all attack rolls", EffectRules.sentence(roll));
        ObjectNode stat = mapper.createObjectNode().put("type", "stat").put("target", "trait.Agility").put("value", -1);
        assertEquals("Change Agility by -1", EffectRules.sentence(stat));
        ObjectNode option = mapper.createObjectNode().put("type", "option").put("target", "action").put("value", 0)
                .put("dice", "1d6").put("advantage", "").put("hopeCost", 1).put("stressCost", 0);
        assertEquals("May add +1d6 on action rolls for 1 Hope", EffectRules.sentence(option));
        ObjectNode dread = mapper.createObjectNode().put("type", "option").put("target", "action").put("value", 0)
                .put("dice", "").put("advantage", "").put("fearDie", 20).put("hopeCost", 0).put("stressCost", 0);
        assertEquals("May roll a d20 Fear die on action rolls", EffectRules.sentence(dread));
        option.put("advantageDie", 8);
        assertEquals("May add +1d6, rolling a d8 advantage die on action rolls for 1 Hope", EffectRules.sentence(option));
        ObjectNode ward = mapper.createObjectNode().put("type", "mitigation").put("target", "physical").put("mode", "halve");
        assertEquals("Physical damage they take is halved", EffectRules.sentence(ward));
        ObjectNode button = mapper.createObjectNode().put("type", "action").put("operation", "clear").put("target", "stress")
                .put("label", "Catch breath").put("value", 1).put("hopeCost", 0).put("stressCost", 0);
        assertEquals("Button “Catch breath”: clears 1 Stress", EffectRules.sentence(button));
    }

    @Test
    void badgesReadLikeTheSheets() {
        ObjectNode stat = mapper.createObjectNode().put("type", "stat").put("target", "trait.Agility").put("value", -1);
        assertEquals("Agility -1", EffectRules.badge(stat));
        ObjectNode roll = mapper.createObjectNode().put("type", "roll").put("target", "attack").put("value", 1).put("dice", "1d4");
        assertEquals("next attack roll +1+1d4", EffectRules.badge(roll));
        assertEquals(null, EffectRules.badge(mapper.createObjectNode().put("type", "narrative").put("text", "x")));
    }

    @Test
    void aPresetSummaryNamesItsRulesUsesAndDuration() {
        ObjectNode definition = mapper.createObjectNode().put("name", "Bless").put("until", "scene").put("uses", 1);
        definition.putArray("parts").addObject().put("type", "roll").put("target", "attack").put("value", 0).put("dice", "1d4");
        assertEquals("Add +1d4 to all attack rolls · 1 use · end of scene", EffectRules.summary(definition));
        definition.put("text", "Add a d4 to your next attack.");
        assertEquals("Add a d4 to your next attack.", EffectRules.summary(definition));
    }
}
