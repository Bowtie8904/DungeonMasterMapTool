package dmmt.app.editor;

/** Small geometry helpers for editor hit tests and drags, in world coordinates. */
public final class EditorMath {
    private EditorMath() {
    }

    public static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    public static double distance(double x1, double y1, double x2, double y2) {
        double dx = x2 - x1;
        double dy = y2 - y1;
        return Math.sqrt(dx * dx + dy * dy);
    }

    /** Distance from a point to the segment between two points. */
    public static double pointToSegmentDistance(double px, double py, double x1, double y1, double x2, double y2) {
        double dx = x2 - x1;
        double dy = y2 - y1;
        if (dx == 0 && dy == 0) {
            return distance(px, py, x1, y1);
        }
        double t = ((px - x1) * dx + (py - y1) * dy) / (dx * dx + dy * dy);
        t = clamp(t, 0, 1);
        double sx = x1 + t * dx;
        double sy = y1 + t * dy;
        return distance(px, py, sx, sy);
    }

    /** True when two coordinates are equal up to rounding noise, so a drag that ends where it started is no edit. */
    public static boolean same(double a, double b) {
        return Math.abs(a - b) < 0.00001;
    }
}
