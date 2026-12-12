package dmmt.lighting;

import dmmt.model.DmProject;
import dmmt.model.PortalSight;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VisibilityServiceTest {
    // A 1000 px room split by a wall at x=600 with a window from y=400 to 600.
    private static final double[] WALLS = {
            0, 0, 1000, 0, 1000, 0, 1000, 1000, 1000, 1000, 0, 1000, 0, 1000, 0, 0,
            600, 0, 600, 400, 600, 600, 600, 1000};
    // The room x > 600 lies on the right of the window line; 400 px of sight from the token.
    private static final double[] WINDOW_FOUR_HUNDRED = {600, 400, 600, 600, 400, VisibilityService.LIMIT_RIGHT};

    @Test
    void sightThroughAnOpenPortalIntoItsEnclosedSideReachesOnlyItsLimitFromTheToken() {
        VisibilityService service = new VisibilityService();
        VisibilityService.Polygon outside = service.compute(300, 500, 2000, WALLS, WINDOW_FOUR_HUNDRED);
        assertTrue(inside(outside, 100, 500));
        assertTrue(inside(outside, 650, 500));
        assertFalse(inside(outside, 750, 500));
        VisibilityService.Polygon fromRoom = service.compute(900, 500, 2000, WALLS, WINDOW_FOUR_HUNDRED);
        assertTrue(inside(fromRoom, 350, 500), "looking out of the room is not limited");
        double[] bothSides = WINDOW_FOUR_HUNDRED.clone();
        bothSides[5] = VisibilityService.LIMIT_LEFT | VisibilityService.LIMIT_RIGHT;
        VisibilityService.Polygon fromRoomBoth = service.compute(900, 500, 2000, WALLS, bothSides);
        assertTrue(inside(fromRoomBoth, 550, 500));
        assertFalse(inside(fromRoomBoth, 450, 500));
        VisibilityService.Polygon far = service.compute(100, 500, 2000, WALLS, WINDOW_FOUR_HUNDRED);
        assertTrue(inside(far, 550, 500));
        assertFalse(inside(far, 620, 500));
        assertTrue(inside(service.compute(300, 500, 2000, WALLS), 850, 500));
    }

    @Test
    void portalSightUsesItsOwnDistanceBeforeTheDefaultOfItsType() {
        DmProject.Interactable window = DmProject.Interactable.builder().type("window").build();
        DmProject.Interactable door = DmProject.Interactable.builder().type("door").build();
        assertEquals(3, PortalSight.tiles(window));
        assertTrue(PortalSight.limits(window));
        assertFalse(PortalSight.limits(door));
        door.setSightTiles(4.5);
        assertEquals(4.5, PortalSight.tiles(door));
        window.setSightTiles(PortalSight.UNLIMITED_TILES);
        assertFalse(PortalSight.limits(window));
    }

    private static boolean inside(VisibilityService.Polygon p, double x, double y) {
        boolean in = false;
        for (int i = 0, j = p.size() - 1; i < p.size(); j = i++) {
            if ((p.ys()[i] > y) != (p.ys()[j] > y)
                    && x < (p.xs()[j] - p.xs()[i]) * (y - p.ys()[i]) / (p.ys()[j] - p.ys()[i]) + p.xs()[i]) {
                in = !in;
            }
        }
        return in;
    }
}
