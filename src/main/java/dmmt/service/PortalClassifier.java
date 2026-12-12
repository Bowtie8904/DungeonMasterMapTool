package dmmt.service;

import dmmt.model.DmProject;
import dmmt.model.FogMask;
import dmmt.model.RoomFillService;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Decides door or window for imported portals whose file gives no type.
 * <p>When the file's {@code closed} flags differ between portals, the flag decides: Dungeon Alchemist exports doors
 * closed and windows, fences and low walls open. An open portal that is the only way into an enclosed room is still a
 * door (one left open in the scene).
 * <p>A portal the file names as door or window keeps that type and the file's state. Files without a usable flag fall back to the room layout: a portal between two
 * rooms is a door, the only portal of a room is a door, a portal between a room and the outside is a window, and a
 * portal with no room on either side is a door.
 * <p>Imported doors keep the file's open/closed state; imported windows start open.
 */
final class PortalClassifier {
    /** Steps away from the portal line, in fog cells, tried on each side until one lands off the barrier. */
    private static final double[] SIDE_OFFSETS = {0.75, 1.25, 2, 3};

    /** A parsed portal; its type is {@code null} until classified, {@code closed} is {@code null} when the file has no flag. */
    record Imported(DmProject.Interactable portal, Boolean closed) {
    }

    private PortalClassifier() {
    }

    static void classify(DmProject project, List<Imported> portals) {
        if (portals.stream().allMatch(imported -> imported.portal().getType() != null)) {
            return;
        }
        Layout layout = new Layout(project);
        boolean flagsDiffer = portals.stream().map(Imported::closed).filter(Objects::nonNull).distinct().count() > 1;
        for (Imported imported : portals) {
            DmProject.Interactable portal = imported.portal();
            if (portal.getType() != null) {
                continue;
            }
            boolean closed = imported.closed() == null || imported.closed();
            boolean door = flagsDiffer ? closed || layout.onlyWayIntoRoom(portal) : layout.doorByLayout(portal);
            portal.setType(door ? "door" : "window");
            portal.setState(door && closed ? "closed" : "open");
        }
    }

    /** Which areas each portal separates, and how many portals lead into each enclosed room. */
    private static final class Layout {
        private final FogMask mask;
        private final RoomFillService.Components areas;
        private final Map<DmProject.Interactable, int[]> sides = new IdentityHashMap<>();
        private final Map<Integer, Integer> portalsPerRoom = new HashMap<>();

        Layout(DmProject project) {
            mask = project.getFog() == null ? null : project.getFog().getMask();
            if (mask == null) {
                areas = null;
                return;
            }
            areas = RoomFillService.components(mask,
                    RoomFillService.buildBarrier(mask, project.getWalls(), project.getInteractables()),
                    project.getMap().getGrid().getPixelsPerCell());
            for (DmProject.Interactable portal : project.getInteractables()) {
                int[] pair = {side(portal, 1), side(portal, -1)};
                sides.put(portal, pair);
                if (isRoom(pair[0])) {
                    portalsPerRoom.merge(pair[0], 1, Integer::sum);
                }
                if (isRoom(pair[1]) && pair[1] != pair[0]) {
                    portalsPerRoom.merge(pair[1], 1, Integer::sum);
                }
            }
        }

        boolean onlyWayIntoRoom(DmProject.Interactable portal) {
            int[] pair = sides.get(portal);
            return pair != null && (onlyPortal(pair[0]) || onlyPortal(pair[1]));
        }

        boolean doorByLayout(DmProject.Interactable portal) {
            int[] pair = sides.get(portal);
            if (pair == null || onlyWayIntoRoom(portal)) {
                return true;
            }
            boolean roomA = isRoom(pair[0]);
            boolean roomB = isRoom(pair[1]);
            return roomA == roomB;
        }

        private boolean onlyPortal(int area) {
            return isRoom(area) && portalsPerRoom.getOrDefault(area, 0) == 1;
        }

        private boolean isRoom(int area) {
            return area >= 0 && areas.rooms()[area];
        }

        /** Area id just beside the portal's midpoint, {@code -1} when off the map or only barrier was found. */
        private int side(DmProject.Interactable portal, double sign) {
            double dx = portal.getX2() - portal.getX1();
            double dy = portal.getY2() - portal.getY1();
            double length = Math.hypot(dx, dy);
            if (length == 0) {
                return -1;
            }
            double nx = -dy / length * sign;
            double ny = dx / length * sign;
            double mx = (portal.getX1() + portal.getX2()) / 2;
            double my = (portal.getY1() + portal.getY2()) / 2;
            double cell = mask.getCellSize();
            for (double offset : SIDE_OFFSETS) {
                int col = (int) Math.floor((mx + nx * offset * cell - mask.getOriginX()) / cell);
                int row = (int) Math.floor((my + ny * offset * cell - mask.getOriginY()) / cell);
                if (col < 0 || row < 0 || col >= mask.getCols() || row >= mask.getRows()) {
                    return -1;
                }
                int area = areas.ids()[row * mask.getCols() + col];
                if (area >= 0) {
                    return area;
                }
            }
            return -1;
        }
    }
}
