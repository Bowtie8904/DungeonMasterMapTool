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

/** The DM's Reaction Roll rows: the hidden Difficulty, each recorded roll's total and result. */
class ReactionRollPanelModelTest {
    @Test
    void showsTheDifficultyTotalsAndResults() {
        ObjectNode reaction = JsonMappers.MAPPER.createObjectNode().put("id", "r1").put("trait", "Agility").put("judged", true).put("difficulty", 14);
        ObjectNode ari = reaction.withArray("rolls").addObject().put("actorId", "a").put("name", "Ari").put("success", true).put("marked", true);
        ari.putObject("roll").put("label", "Agility").put("total", 15);
        ObjectNode bex = reaction.withArray("rolls").addObject().put("actorId", "b").put("name", "Bex");
        bex.putObject("roll").put("label", "Agility").put("total", 9);

        List<ReactionRollPanelModel.Reaction> reactions = ReactionRollPanelModel.reactions(JsonMappers.MAPPER.createArrayNode().add(reaction));
        ReactionRollPanelModel.Reaction shown = reactions.getFirst();
        assertEquals(List.of(TextCatalog.sharedText("reactionRoll.dmPanel.difficulty", Map.of("difficulty", 14)),
                TextCatalog.sharedText("reactionRoll.panel.trait", Map.of("trait", "Agility"))), shown.facts());
        assertEquals(2, shown.rows().size());
        ReactionRollPanelModel.Row first = shown.rows().getFirst();
        assertEquals(TextCatalog.sharedText("reactionRoll.panel.roll", Map.of("name", "Ari", "label", "Agility")), first.title());
        assertEquals("15", first.total());
        assertEquals(GroupActionPanelModel.Result.SUCCESS, first.result());
        assertTrue(first.marked() && first.judged());
        assertEquals(GroupActionPanelModel.Result.OPEN, shown.rows().get(1).result());
        assertFalse(shown.rows().get(1).marked());
        assertTrue(ReactionRollPanelModel.reactions(null).isEmpty());
    }
}
