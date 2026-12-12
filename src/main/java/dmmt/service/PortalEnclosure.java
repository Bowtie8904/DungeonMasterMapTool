package dmmt.service;

import dmmt.model.DmProject;
import dmmt.model.FogMask;

import java.util.BitSet;
import java.util.List;

/**
 * Which sides of each door and window lie inside an enclosed room, with all walls, doors and windows counted as
 * closed. Sight through an open portal is limited only when it enters an enclosed side.
 * <p>Side {@link #LEFT} is the side the normal {@code (y1 - y2, x2 - x1)} of the portal line points to; {@link #RIGHT} the other.
 */
public final class PortalEnclosure {
    public static final int LEFT = 1;
    public static final int RIGHT = 2;
    /** Most cells of the room grid; larger maps use coarser cells. */
    private static final long MAX_CELLS = 4_000_000;
    /** Cells searched outwards from the portal for the first one that is not wall. */
    private static final int SIDE_PROBES = 4;

    private static long cachedSignature;
    private static int[] cachedSides;

    private PortalEnclosure() {
    }

    /** Per interactable of the project, in list order: the {@link #LEFT} and {@link #RIGHT} bits of its enclosed sides. */
    public static synchronized int[] sides(DmProject project) {
        List<DmProject.WallSegment> walls = project.getWalls();
        List<DmProject.Interactable> portals = project.getInteractables();
        double pixelsPerCell = project.getMap().getGrid().getPixelsPerCell();
        long signature = signature(walls, portals, pixelsPerCell);
        if (cachedSides != null && cachedSides.length == portals.size() && signature == cachedSignature) {
            return cachedSides.clone();
        }
        int[] sides = compute(walls, portals, pixelsPerCell);
        cachedSignature = signature;
        cachedSides = sides;
        return sides.clone();
    }

    static int[] compute(List<DmProject.WallSegment> walls, List<DmProject.Interactable> portals, double pixelsPerCell) {
        int[] sides = new int[portals.size()];
        if (portals.isEmpty() || walls.isEmpty() || !(pixelsPerCell > 0)) {
            return sides;
        }
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        for (DmProject.WallSegment w : walls) {
            minX = Math.min(minX, Math.min(w.getX1(), w.getX2()));
            minY = Math.min(minY, Math.min(w.getY1(), w.getY2()));
            maxX = Math.max(maxX, Math.max(w.getX1(), w.getX2()));
            maxY = Math.max(maxY, Math.max(w.getY1(), w.getY2()));
        }
        for (DmProject.Interactable p : portals) {
            minX = Math.min(minX, Math.min(p.getX1(), p.getX2()));
            minY = Math.min(minY, Math.min(p.getY1(), p.getY2()));
            maxX = Math.max(maxX, Math.max(p.getX1(), p.getX2()));
            maxY = Math.max(maxY, Math.max(p.getY1(), p.getY2()));
        }
        // A margin around everything, so the outdoors reaches the grid border and counts as not enclosed.
        double margin = pixelsPerCell * 2;
        double width = maxX - minX + margin * 2;
        double height = maxY - minY + margin * 2;
        double cell = pixelsPerCell / 2;
        while ((width / cell + 1) * (height / cell + 1) > MAX_CELLS) {
            cell *= 2;
        }
        int cols = (int) Math.ceil(width / cell) + 1;
        int rows = (int) Math.ceil(height / cell) + 1;
        FogMask mask = new FogMask(minX - margin, minY - margin, cell, cols, rows);
        BitSet barrier = RoomFillService.buildBarrier(mask, walls, portals);
        BitSet enclosed = RoomFillService.enclosedCells(mask, barrier);
        for (int i = 0; i < portals.size(); i++) {
            DmProject.Interactable p = portals.get(i);
            double length = Math.hypot(p.getX2() - p.getX1(), p.getY2() - p.getY1());
            if (length == 0) {
                continue;
            }
            double nx = (p.getY1() - p.getY2()) / length;
            double ny = (p.getX2() - p.getX1()) / length;
            double mx = (p.getX1() + p.getX2()) / 2;
            double my = (p.getY1() + p.getY2()) / 2;
            if (enclosedSide(mask, barrier, enclosed, mx, my, nx, ny)) sides[i] |= LEFT;
            if (enclosedSide(mask, barrier, enclosed, mx, my, -nx, -ny)) sides[i] |= RIGHT;
        }
        return sides;
    }

    /** Whether the first non-wall cell outwards from the portal middle in the given direction is enclosed. */
    private static boolean enclosedSide(FogMask mask, BitSet barrier, BitSet enclosed, double x, double y, double dx, double dy) {
        double cell = mask.getCellSize();
        for (int k = 1; k <= SIDE_PROBES; k++) {
            int col = (int) Math.floor((x + dx * cell * k - mask.getOriginX()) / cell);
            int row = (int) Math.floor((y + dy * cell * k - mask.getOriginY()) / cell);
            if (col < 0 || row < 0 || col >= mask.getCols() || row >= mask.getRows()) {
                return false;
            }
            int index = row * mask.getCols() + col;
            if (!barrier.get(index)) {
                return enclosed.get(index);
            }
        }
        return false;
    }

    private static long signature(List<DmProject.WallSegment> walls, List<DmProject.Interactable> portals, double pixelsPerCell) {
        long hash = Double.hashCode(pixelsPerCell);
        for (DmProject.WallSegment w : walls) {
            hash = hash * 31 + Double.hashCode(w.getX1());
            hash = hash * 31 + Double.hashCode(w.getY1());
            hash = hash * 31 + Double.hashCode(w.getX2());
            hash = hash * 31 + Double.hashCode(w.getY2());
        }
        for (DmProject.Interactable p : portals) {
            hash = hash * 31 + Double.hashCode(p.getX1());
            hash = hash * 31 + Double.hashCode(p.getY1());
            hash = hash * 31 + Double.hashCode(p.getX2());
            hash = hash * 31 + Double.hashCode(p.getY2());
        }
        return hash;
    }
}
