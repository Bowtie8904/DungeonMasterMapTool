package dmmt.app.dice;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiceProjectionTest {
    private static final double EPS = 1e-6;
    private static final double[] FLAT = {0, 0, 0, 1};

    static DiceFeed.ShownDie die(int sides, String finish, boolean hidden, double[] pos, double[] q) {
        return new DiceFeed.ShownDie("t:0", new DiceFeed.ThrowDie(sides, "other", "#808080", "#ffffff", finish, null, hidden),
                pos, q, 1);
    }

    @Test
    void fitsTheTableIntoTheViewAndCentresIt() {
        DiceProjection.Fit wide = DiceProjection.Fit.of(2600, 1000);
        assertEquals(1000 / 15.0, wide.scale(), EPS);
        assertEquals(1300, wide.cx(), EPS);
        assertEquals(500, wide.cy(), EPS);
        assertEquals(1300 + 13 * 1000 / 15.0, wide.x(13), EPS);
        assertEquals(10, DiceProjection.Fit.of(260, 1000).scale(), EPS);
    }

    @Test
    void aFlatD6ShowsOnlyItsTopFaceWithItsNumberUpright() {
        DiceProjection.Fit fit = DiceProjection.Fit.of(260, 150);
        DiceProjection.DieDraw draw = DiceProjection.projectDie(die(6, "matte", false, new double[]{1, 0.72, 2}, FLAT), fit, true);
        assertEquals(1, draw.faces().size());
        DiceProjection.FaceDraw top = draw.faces().getFirst();
        assertTrue(top.up());
        // The top square spans x 1 +- 0.72 and z 2 +- 0.72, at 10 pixels per unit from the centre (130, 75).
        assertEquals(130 + 2.8, min(top.xs()), EPS);
        assertEquals(130 + 17.2, max(top.xs()), EPS);
        assertEquals(75 + 12.8, min(top.ys()), EPS);
        assertEquals(1, top.alpha(), EPS);
        assertEquals(1, top.labels().size());
        DiceProjection.Label label = top.labels().getFirst();
        assertEquals("5", label.text());
        assertFalse(label.underline());
        assertEquals(1, label.dim(), EPS);
        assertEquals(0.48 * 2 * 1.0793 * 10, label.size(), 1e-3);
        // Text x runs along the face's x axis (die -z, screen up) and text y down the face's y axis (die -x, screen right).
        assertArrayEquals(new double[]{0, -1, 1, 0, 140, 95}, label.transform(), EPS);
        assertNull(draw.ring());
        assertEquals(1, draw.edgeWidth(), EPS, "without an edge colour: a thin dark line");
    }

    @Test
    void aCoinShowsItsCapWithAnInnerRimAndItsWordsWhenItHasThem() {
        DiceProjection.Fit fit = DiceProjection.Fit.of(260, 150);
        double[] pos = {0, 0.11, 0};
        DiceProjection.DieDraw d2 = DiceProjection.projectDie(die(2, "metal", false, pos, FLAT), fit, true);
        assertEquals(1, d2.faces().size(), "lying flat, only the heads cap faces up");
        DiceProjection.FaceDraw cap = d2.faces().getFirst();
        assertTrue(cap.innerRim());
        assertFalse(cap.smooth());
        assertEquals("1", cap.labels().getFirst().text());
        assertEquals(DiceProjection.COIN_TEXT_WIDTH * fit.scale(), cap.labels().getFirst().maxWidth(), EPS);
        DiceFeed.ShownDie flipped = new DiceFeed.ShownDie("t:0", new DiceFeed.ThrowDie(2, "other", "#808080", "#ffffff", "metal",
                null, null, false, List.of("left", "right")), pos, new double[]{1, 0, 0, 0}, 1);
        DiceProjection.FaceDraw second = DiceProjection.projectDie(flipped, fit, true).faces().getFirst();
        assertEquals("right", second.labels().getFirst().text());
        DiceFeed.ShownDie hidden = new DiceFeed.ShownDie("t:0", new DiceFeed.ThrowDie(2, "other", "#808080", "#ffffff", "metal",
                null, null, true, List.of("left", "right")), pos, FLAT, 1);
        assertEquals("?", DiceProjection.projectDie(hidden, fit, false).faces().getFirst().labels().getFirst().text());
        // Tilted, the rim shows: smooth faces without numbers.
        double s = Math.sin(Math.PI / 8), c = Math.cos(Math.PI / 8);
        List<DiceProjection.FaceDraw> tilted = DiceProjection.projectDie(die(2, "matte", false, pos, new double[]{s, 0, 0, c}), fit, true).faces();
        assertTrue(tilted.stream().anyMatch(f -> f.smooth() && f.labels().isEmpty()));
    }

    @Test
    void secretDiceShowNumbersAndARingOnTheDmViewAndAQuestionMarkOnThePlayerScreen() {
        DiceProjection.Fit fit = DiceProjection.Fit.of(260, 150);
        DiceFeed.ShownDie secret = die(6, "matte", true, new double[]{0, 0.72, 0}, FLAT);
        DiceProjection.DieDraw dm = DiceProjection.projectDie(secret, fit, true);
        assertEquals("5", dm.faces().getFirst().labels().getFirst().text());
        assertNotNull(dm.ring());
        assertEquals(15.5, dm.ring().radius(), EPS);
        DiceProjection.DieDraw players = DiceProjection.projectDie(secret, fit, false);
        assertEquals("?", players.faces().getFirst().labels().getFirst().text());
        assertNull(players.ring());
    }

    @Test
    void theD4PrintsThreeNumbersPerFacePointingAtItsCorners() {
        DiceProjection.DieDraw draw = DiceProjection.projectDie(die(4, "matte", false, new double[]{0, 1, 0}, FLAT),
                DiceProjection.Fit.of(260, 150), true);
        assertFalse(draw.faces().isEmpty());
        for (DiceProjection.FaceDraw face : draw.faces()) {
            assertEquals(3, face.labels().size());
            assertTrue(face.labels().stream().allMatch(l -> l.text().matches("[1-4]")));
        }
    }

    @Test
    void sixAndNineAreUnderlinedOnLargerDice() {
        DieGeometry.Shape d8 = DieGeometry.shape(8);
        int six = 0;
        for (DieGeometry.Face f : d8.faces()) if (f.value() == 6) six = d8.faces().indexOf(f);
        DieGeometry.Face face = d8.faces().get(six);
        // Turn the die so the face of 6 points straight up.
        double[] axis = DieGeometry.cross(face.normal(), new double[]{0, 1, 0});
        double angle = Math.acos(face.normal()[1]);
        double len = DieGeometry.length(axis);
        double sin = Math.sin(angle / 2) / len;
        double[] q = {axis[0] * sin, axis[1] * sin, axis[2] * sin, Math.cos(angle / 2)};
        DiceProjection.DieDraw draw = DiceProjection.projectDie(die(8, "matte", false, new double[]{0, 1, 0}, q),
                DiceProjection.Fit.of(260, 150), true);
        DiceProjection.Label label = draw.faces().stream().flatMap(f -> f.labels().stream())
                .filter(l -> l.text().equals("6")).findFirst().orElseThrow();
        assertTrue(label.underline());
    }

    @Test
    void glassShowsItsFarSideFirstAndDiceAreSortedByHeight() {
        DiceProjection.DieDraw glass = DiceProjection.projectDie(die(6, "glass", false, new double[]{0, 0.72, 0}, FLAT),
                DiceProjection.Fit.of(260, 150), true);
        assertFalse(glass.faces().getFirst().up(), "the far side is drawn first");
        assertTrue(glass.faces().getLast().up());
        assertEquals(0.34, glass.faces().getLast().alpha(), EPS);

        List<DiceProjection.DieDraw> sorted = DiceProjection.project(List.of(
                new DiceFeed.ShownDie("high", die(6, "matte", false, null, null).die(), new double[]{0, 3, 0}, FLAT, 1),
                new DiceFeed.ShownDie("low", die(6, "matte", false, null, null).die(), new double[]{0, 1, 0}, FLAT, 1)),
                DiceProjection.Fit.of(260, 150), true);
        assertEquals("low", sorted.getFirst().key());
        assertTrue(sorted.getLast().shadow().alpha() < sorted.getFirst().shadow().alpha(), "a high die casts a fainter shadow");
    }

    private static double min(double[] values) {
        return java.util.Arrays.stream(values).min().orElseThrow();
    }

    private static double max(double[] values) {
        return java.util.Arrays.stream(values).max().orElseThrow();
    }

    @Test
    void lightsTheDualityGlowLikeTheBrowsers() {
        DiceProjection.Fit fit = DiceProjection.Fit.of(260, 150);
        assertNull(DiceProjection.glow(0, 120, 1, 130, 75, fit.scale()));
        DiceProjection.Glow fear = DiceProjection.glow(DiceFeed.GLOW_PURPLE, 120, 1, 130, 75, fit.scale());
        assertArrayEquals(new double[]{168, 104, 255}, fear.rgb());
        assertEquals(0.55, fear.alpha(), 1e-9);
        assertEquals(0, fear.burstAlpha(), "no burst without a critical");
        assertEquals(0, DiceProjection.glow(DiceFeed.GLOW_GOLD, 0, 1, 0, 0, 10).alpha(), 1e-9, "fades in from nothing");
        DiceProjection.Glow crit = DiceProjection.glow(DiceFeed.GLOW_CRIT, 60, 1, 130, 75, fit.scale());
        assertArrayEquals(new double[]{255, 196, 70}, crit.rgb(), "a critical is gold");
        assertTrue(crit.burstAlpha() > 0 && crit.burstOuter() > crit.burstInner());
        assertEquals(0, DiceProjection.glow(DiceFeed.GLOW_CRIT, 120, 1, 130, 75, fit.scale()).burstAlpha(), "the burst lasts a second");
        DiceFeed.ShownDie shown = new DiceFeed.ShownDie("a:0", die(12, "matte", false, new double[]{0, 0.7, 0}, FLAT).die(),
                new double[]{0, 0.7, 0}, FLAT, 1, DiceFeed.GLOW_GOLD, 120);
        assertNotNull(DiceProjection.projectDie(shown, fit, false).glow());
    }
}
