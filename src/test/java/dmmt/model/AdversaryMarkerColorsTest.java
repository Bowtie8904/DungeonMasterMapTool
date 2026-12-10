package dmmt.model;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdversaryMarkerColorsTest {
    private static int next;

    private static DmProject.TokenInstance place(DmProject project, String kind) {
        String definitionId = "adversary:" + next++;
        project.getTokenDefinitions().put(definitionId, DmProject.TokenDefinition.builder().id(definitionId).name(kind)
                .adversary(DaggerheartAdversary.builder().sourceId(kind).name(kind).maxHp(3).build()).build());
        DmProject.TokenInstance token = DmProject.TokenInstance.builder().id("t" + next).definitionId(definitionId).build();
        AdversaryMarkerColors.assign(project, token);
        project.getTokens().add(token);
        return token;
    }

    @Test
    void theFirstFourteenAdversariesGetFourteenDifferentColorsInPaletteOrder() {
        DmProject project = DmProject.builder().build();
        Set<String> colors = new HashSet<>();
        for (int i = 0; i < AdversaryMarkerColors.PALETTE.size(); i++) {
            DmProject.TokenInstance token = place(project, i % 2 == 0 ? "Bandit" : "Skeleton");
            assertEquals(AdversaryMarkerColors.PALETTE.get(i).key(), token.getMarkerColor());
            assertTrue(colors.add(token.getMarkerColor()));
        }
    }

    @Test
    void pastThePaletteColorsStayUniqueWithinOneKind() {
        DmProject project = DmProject.builder().build();
        for (int i = 0; i < 14; i++) place(project, "Bandit");
        DmProject.TokenInstance skeleton = place(project, "Skeleton");
        assertEquals("red", skeleton.getMarkerColor(), "the first color no Skeleton has");
        assertEquals("blue", place(project, "Skeleton").getMarkerColor());
        // A 15th Bandit repeats a color within its kind: the one its kind uses least, first in palette order.
        assertEquals("red", place(project, "Bandit").getMarkerColor());
    }

    @Test
    void aFreedColorIsTakenAgainAndOtherTokensGetNone() {
        DmProject project = DmProject.builder().build();
        DmProject.TokenInstance first = place(project, "Bandit");
        place(project, "Bandit");
        project.getTokens().remove(first);
        assertEquals("red", place(project, "Bandit").getMarkerColor());

        project.getTokenDefinitions().put("plain", DmProject.TokenDefinition.builder().id("plain").name("Tree").build());
        DmProject.TokenInstance tree = DmProject.TokenInstance.builder().id("tree").definitionId("plain").build();
        assertFalse(AdversaryMarkerColors.assign(project, tree));
        assertNull(tree.getMarkerColor());
    }

    @Test
    void mapsSavedBeforeMarkerColorsGiveTheirAdversariesOne() {
        DmProject project = DmProject.builder().build();
        for (String kind : List.of("Bandit", "Bandit", "Skeleton")) place(project, kind).setMarkerColor(null);
        project.getTokens().getFirst().setMarkerColor("blue");
        assertTrue(AdversaryMarkerColors.assignMissing(project));
        assertEquals(List.of("blue", "red", "yellow"), project.getTokens().stream().map(DmProject.TokenInstance::getMarkerColor).toList());
        assertFalse(AdversaryMarkerColors.assignMissing(project));
    }
}
