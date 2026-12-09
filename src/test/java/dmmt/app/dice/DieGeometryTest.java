package dmmt.app.dice;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pins values of {@link DieGeometry} that must match {@code web/src/dice3d/geometry.ts} (taken from the browsers' shapes). */
class DieGeometryTest {
    private static final double EPS = 1e-4;

    @Test
    void facesAndNumbersMatchTheBrowsers() {
        DieGeometry.Face d6 = DieGeometry.shape(6).faces().getFirst();
        assertArrayEquals(new int[]{0, 1, 3, 2}, d6.idx());
        assertArrayEquals(new double[]{-1, 0, 0}, d6.normal(), EPS);
        assertArrayEquals(new double[]{0, 0, -1}, d6.x(), EPS);
        assertArrayEquals(new double[]{0, -1, 0}, d6.y(), EPS);
        assertEquals(1, d6.value());
        assertEquals(1.0793, d6.halfSize(), EPS);
        assertEquals(5, DieGeometry.shape(6).faces().get(4).value(), "the d6 face pointing up (+y) shows 5");

        DieGeometry.Face d4 = DieGeometry.shape(4).faces().getFirst();
        assertArrayEquals(new int[]{0, 1, 2}, d4.idx());
        assertArrayEquals(new double[]{0.57735, 0.57735, -0.57735}, d4.normal(), EPS);
        assertArrayEquals(new double[]{-0.70711, 0.70711, 0}, d4.x(), EPS);
        assertEquals(1.3848, d4.halfSize(), EPS);
        assertArrayEquals(new int[]{1, 2, 3, 4}, DieGeometry.shape(4).vertexValues());

        DieGeometry.Face d10 = DieGeometry.shape(10).faces().get(3);
        assertArrayEquals(new int[]{1, 11, 3, 2}, d10.idx());
        assertEquals(4, d10.value());
        assertArrayEquals(new double[]{0.24289, 0.74754, -0.61822}, d10.normal(), EPS);

        DieGeometry.Face d20 = DieGeometry.shape(20).faces().getFirst();
        assertArrayEquals(new int[]{0, 1, 2}, d20.idx());
        assertArrayEquals(new double[]{-0.30902, 0.80902, -0.5}, d20.x(), EPS);
        assertEquals(0.83231, d20.halfSize(), EPS);
    }

    @Test
    void everyDieHasItsFacesNumberedOnceWithOppositesAddingUp() {
        for (int sides : new int[]{6, 8, 10, 12, 20}) {
            DieGeometry.Shape shape = DieGeometry.shape(sides);
            assertEquals(sides, shape.faces().size());
            assertNull(shape.vertexValues());
            Set<Integer> values = new HashSet<>();
            for (DieGeometry.Face f : shape.faces()) {
                values.add(f.value());
                DieGeometry.Face opposite = shape.faces().stream()
                        .min((a, b) -> Double.compare(DieGeometry.dot(a.normal(), f.normal()), DieGeometry.dot(b.normal(), f.normal())))
                        .orElseThrow();
                assertEquals(sides + 1, f.value() + opposite.value(), "d" + sides);
                assertEquals(1, DieGeometry.length(f.normal()), EPS);
                assertEquals(0, DieGeometry.dot(f.x(), f.y()), EPS);
            }
            assertEquals(sides, values.size());
            assertTrue(values.stream().allMatch(v -> v >= 1 && v <= sides));
        }
        assertEquals(4, DieGeometry.shape(4).faces().size());
    }

    @Test
    void theCoinMatchesTheBrowsers() {
        DieGeometry.Shape coin = DieGeometry.shape(2);
        assertEquals(26, coin.faces().size());
        DieGeometry.Face heads = coin.faces().getFirst();
        assertEquals(1, heads.value());
        assertArrayEquals(new double[]{0, 1, 0}, heads.normal(), EPS);
        assertArrayEquals(new double[]{0, 0, 1}, heads.x(), EPS);
        assertArrayEquals(new double[]{1, 0, 0}, heads.y(), EPS);
        assertEquals(1.007, heads.halfSize(), EPS);
        assertEquals(0, heads.idx()[0]);
        assertEquals(23, heads.idx()[1]);
        DieGeometry.Face rim = coin.faces().get(1);
        assertArrayEquals(new int[]{0, 1, 25, 24}, rim.idx());
        assertEquals(0, rim.value());
        assertArrayEquals(new double[]{0.99144, 0, 0.13053}, rim.normal(), EPS);
        DieGeometry.Face tails = coin.faces().get(25);
        assertEquals(2, tails.value());
        assertArrayEquals(new double[]{0, -1, 0}, tails.normal(), EPS);
        assertEquals(24, coin.faces().stream().filter(f -> f.value() == 0).count());
    }

    @Test
    void rotatesByAQuaternion() {
        double s = Math.sqrt(0.5);
        // A quarter turn about y takes +x to -z.
        assertArrayEquals(new double[]{0, 0, -1}, DieGeometry.rotate(new double[]{1, 0, 0}, new double[]{0, s, 0, s}), EPS);
    }
}
