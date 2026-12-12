package dmmt.service;

import dmmt.lighting.VisibilityService;
import dmmt.model.DmProject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class PortalEnclosureTest {
    private static DmProject.WallSegment wall(double x1, double y1, double x2, double y2) {
        return DmProject.WallSegment.builder().x1(x1).y1(y1).x2(x2).y2(y2).build();
    }

    private static DmProject.Interactable portal(String type, double x1, double y1, double x2, double y2) {
        return DmProject.Interactable.builder().type(type).x1(x1).y1(y1).x2(x2).y2(y2).state("open").build();
    }

    @Test
    void findsTheEnclosedSidesOfWindowsDoorsAndOutdoorPortals() {
        // A house from (0,0) to (400,400) split at x=200, 50 px per tile. A window in the west wall at y 150..250,
        // a door in the partition at y 150..250, and a garden fence portal far outside.
        List<DmProject.WallSegment> walls = List.of(
                wall(0, 0, 400, 0), wall(400, 0, 400, 400), wall(400, 400, 0, 400),
                wall(0, 400, 0, 250), wall(0, 150, 0, 0),
                wall(200, 0, 200, 150), wall(200, 250, 200, 400));
        List<DmProject.Interactable> portals = List.of(
                portal("window", 0, 150, 0, 250),
                portal("door", 200, 150, 200, 250),
                portal("window", 800, 100, 800, 300));
        int[] sides = PortalEnclosure.compute(walls, portals, 50);
        // Normal (y1 - y2, x2 - x1) of a downward line points to -x, so the house (+x) is the right side.
        assertEquals(PortalEnclosure.RIGHT, sides[0]);
        assertEquals(PortalEnclosure.LEFT | PortalEnclosure.RIGHT, sides[1]);
        assertEquals(0, sides[2]);
    }

    @Test
    void sideBitsMatchTheVisibilityServiceLimiterBits() {
        assertArrayEquals(new int[]{VisibilityService.LIMIT_LEFT, VisibilityService.LIMIT_RIGHT},
                new int[]{PortalEnclosure.LEFT, PortalEnclosure.RIGHT});
    }
}
