package dmmt.ui;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.text.TextCatalog;
import dmmt.service.JsonMappers;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The DM's Group Action Roll rows: the hidden Difficulty, each supporter's total and result, and the bonus. */
class GroupActionPanelModelTest {
    @Test
    void showsTheDifficultyTotalsResultsAndBonus() {
        ObjectNode group = JsonMappers.MAPPER.createObjectNode().put("id", "g1").put("trait", "Agility").put("judged", true).put("difficulty", 14);
        ObjectNode bex = group.withArray("supporters").addObject().put("actorId", "b").put("name", "Bex").put("success", true).put("marked", true);
        bex.putObject("roll").put("label", "Agility").put("total", 15);
        ObjectNode cor = group.withArray("supporters").addObject().put("actorId", "c").put("name", "Cor").put("success", false);
        cor.putObject("roll").put("label", "Strength").put("total", 9);
        ObjectNode dax = group.withArray("supporters").addObject().put("actorId", "d").put("name", "Dax");
        dax.putObject("roll").put("label", "Agility").put("total", 12);

        List<GroupActionPanelModel.Group> groups = GroupActionPanelModel.groups(JsonMappers.MAPPER.createArrayNode().add(group));
        assertEquals(1, groups.size());
        GroupActionPanelModel.Group shown = groups.getFirst();
        assertEquals(List.of(TextCatalog.sharedText("groupAction.dmPanel.difficulty", Map.of("difficulty", 14)),
                TextCatalog.sharedText("groupAction.panel.trait", Map.of("trait", "Agility"))), shown.facts());
        assertEquals(3, shown.supports().size());
        GroupActionPanelModel.Support first = shown.supports().getFirst();
        assertEquals("15", first.total());
        assertEquals(GroupActionPanelModel.Result.SUCCESS, first.result());
        assertTrue(first.marked() && first.judged());
        assertEquals(GroupActionPanelModel.Result.FAILURE, shown.supports().get(1).result());
        assertEquals(GroupActionPanelModel.Result.OPEN, shown.supports().get(2).result());
        assertFalse(shown.supports().get(2).marked());
        assertEquals(TextCatalog.sharedText("groupAction.panel.bonus", Map.of("modifier", "+0")), shown.bonus());
        assertTrue(GroupActionPanelModel.groups(null).isEmpty());
    }
}
