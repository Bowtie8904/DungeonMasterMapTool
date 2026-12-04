package dmmt.online;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SourceAutomation;
import dmmt.online.text.TextTemplates;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Machine markers are separate from shown text, and display data never changes a rule's classification. */
class TextMarkersTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void actionReportsCarryTheMarkerAndDeathMovesTheirFlag() throws Exception {
        assertEquals("ACTION USED\nRally\nMira\n• spent 1 Hope\n• used", ChatReportMarkers.actionReport("Rally", "Mira", List.of("spent 1 Hope", "used")));
        ObjectNode flagged = MAPPER.createObjectNode().put("text", ChatReportMarkers.actionReport("Any wording", "Mira", List.of()))
                .put(ChatReportMarkers.DEATH_MOVE_REPORT, true);
        assertTrue(ChatReportMarkers.isDeathMoveReport(flagged));
        // Messages of older hosts: no flag, the title form.
        assertTrue(ChatReportMarkers.isDeathMoveReport(MAPPER.createObjectNode().put("text", "ACTION USED\nDeath move - Blaze of Glory\nMira")));
        assertFalse(ChatReportMarkers.isDeathMoveReport(MAPPER.createObjectNode().put("text", "ACTION USED\nRally\nMira")));
        assertTrue(ChatReportMarkers.isShortRestReport("SHORT REST\nMira\n• line"));
        assertFalse(ChatReportMarkers.isShortRestReport("LONG REST\nMira"));
    }

    @Test
    void rebuiltReportLinesMatchTheBrowserWording() {
        assertEquals("Mira: gained 2 Hope", TextTemplates.trackGainLine("Mira", "hope", 2));
        assertEquals("Mira: gained 1 gold coin", TextTemplates.trackGainLine("Mira", "gold", 1));
        assertEquals("1 Armor Slot", TextTemplates.armorUsed(1, 1));
        assertEquals("2 Armor Slots (1 marked)", TextTemplates.armorUsed(2, 1));
        assertEquals("Unyielding Armor [6, 2]", TextTemplates.mitigationUsed("Unyielding Armor", null, List.of(6, 2)));
        assertEquals("Ward x2", TextTemplates.mitigationUsed("Ward", 2, List.of()));
    }

    @Test
    void doublingEntriesAreFoundByTheirFlagOrTheLabelOfOlderRolls() throws Exception {
        assertTrue(PostedRollEdits.isDoublingEntry(MAPPER.readTree("{\"label\":\"Any label\",\"rolls\":[],\"doubling\":true}")));
        assertTrue(PostedRollEdits.isDoublingEntry(MAPPER.readTree("{\"label\":\"Smite\",\"rolls\":[]}")));
        assertFalse(PostedRollEdits.isDoublingEntry(MAPPER.readTree("{\"label\":\"Any label\",\"rolls\":[]}")));
        assertFalse(PostedRollEdits.isDoublingEntry(MAPPER.readTree("{\"label\":\"Smite\",\"rolls\":[3],\"doubling\":true}")));
        ObjectNode roll = (ObjectNode) MAPPER.readTree("{\"breakdown\":[{\"label\":\"Sword\",\"rolls\":[3]},{\"label\":\"Renamed\",\"rolls\":[],\"total\":3,\"doubling\":true}]}");
        assertEquals(4, PostedRollEdits.doubleIntoDoublingEntry(roll, 2));
        assertEquals(5, roll.path("breakdown").path(1).path("total").asInt());
    }

    @Test
    void aRollRewardRuleStaysOneWithALabelDescriptionAndTexts() throws Exception {
        String rule = "{\"id\":\"reward\",\"trigger\":{\"type\":\"roll\",\"phase\":\"after\",\"on\":\"attack\",\"activation\":\"automatic\"}%s,"
                + "\"steps\":[{\"type\":\"rollReward\",\"hope\":1}]}";
        assertTrue(SourceAutomation.isRollRewardRule(MAPPER.readTree(rule.formatted(""))));
        assertTrue(SourceAutomation.isRollRewardRule(MAPPER.readTree(rule.formatted(
                ",\"label\":\"Bonus\",\"description\":\"A bonus.\",\"texts\":{\"applied\":\"Bonus\"}"))));
        assertFalse(SourceAutomation.isRollRewardRule(MAPPER.readTree(rule.formatted(",\"presentation\":{\"hidden\":true}"))));
    }
}
