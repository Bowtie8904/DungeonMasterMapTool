package dmmt.lighting;

import dmmt.model.Tuning;

import java.util.Arrays;

/**
 * Computes a 2D visibility polygon for a point light by ray casting against blocking segments.
 * Segments are passed as flat arrays: [x1, y1, x2, y2, x1, y1, ...].
 */
public class VisibilityService {
    private static final double ANGLE_EPSILON = 0.0001;
    /** Extra rays spread across each sight-limiting portal. */
    private static final int LIMITER_SAMPLES = 8;
    /** Numbers per sight limiter: {@code x1, y1, x2, y2, limit, sides}. */
    public static final int LIMITER_STRIDE = 6;
    /** Sight entering the side the normal {@code (y1 - y2, x2 - x1)} of a limiter points to is limited. */
    public static final int LIMIT_LEFT = 1;
    /** Sight entering the other side of a limiter is limited. */
    public static final int LIMIT_RIGHT = 2;

    public record Polygon(double[] xs, double[] ys) {
        public int size() {
            return xs.length;
        }
    }

    public Polygon compute(double lightX, double lightY, double range, double[] segments) {
        return compute(lightX, lightY, range, segments, new double[0]);
    }

    /**
     * Like {@link #compute(double, double, double, double[])}, but a ray that crosses one of the limiting segments
     * ({@code [x1, y1, x2, y2, limit, sides, ...]}) into one of its {@code sides} reaches at most {@code limit} from the
     * light, and stops at the limiter when it lies farther away; open doors and windows into enclosed rooms limit sight
     * this way. {@code sides} holds the bits of {@link #LIMIT_LEFT} and {@link #LIMIT_RIGHT}.
     */
    public Polygon compute(double lightX, double lightY, double range, double[] segments, double[] limiters) {
        if (range <= 0) {
            return new Polygon(new double[0], new double[0]);
        }
        double[] nearby = filterSegments(lightX, lightY, range, segments, 4);
        double[] nearbyLimiters = filterSegments(lightX, lightY, range, limiters, LIMITER_STRIDE);
        int segmentCount = nearby.length / 4;
        int limiterCount = nearbyLimiters.length / LIMITER_STRIDE;
        int rays = Tuning.SHADOW_RAYS.get();

        double[] angles = new double[rays + segmentCount * 6 + limiterCount * (6 + LIMITER_SAMPLES)];
        int angleCount = 0;
        for (int i = 0; i < rays; i++) {
            angles[angleCount++] = -Math.PI + (2 * Math.PI * i) / rays;
        }
        angleCount = addEndpointAngles(lightX, lightY, nearby, 4, angles, angleCount);
        angleCount = addEndpointAngles(lightX, lightY, nearbyLimiters, LIMITER_STRIDE, angles, angleCount);
        // Rays across each limiter so the cut-off arc behind a narrow window keeps its shape.
        for (int s = 0; s < limiterCount * LIMITER_STRIDE; s += LIMITER_STRIDE) {
            for (int k = 1; k <= LIMITER_SAMPLES; k++) {
                double f = k / (LIMITER_SAMPLES + 1.0);
                double px = nearbyLimiters[s] + f * (nearbyLimiters[s + 2] - nearbyLimiters[s]);
                double py = nearbyLimiters[s + 1] + f * (nearbyLimiters[s + 3] - nearbyLimiters[s + 1]);
                angles[angleCount++] = Math.atan2(py - lightY, px - lightX);
            }
        }
        Arrays.sort(angles, 0, angleCount);

        double[] xs = new double[angleCount];
        double[] ys = new double[angleCount];
        for (int i = 0; i < angleCount; i++) {
            double dx = Math.cos(angles[i]);
            double dy = Math.sin(angles[i]);
            double t = castRay(lightX, lightY, dx, dy, range, nearby);
            t = limitRay(lightX, lightY, dx, dy, t, nearbyLimiters);
            xs[i] = lightX + dx * t;
            ys[i] = lightY + dy * t;
        }
        return new Polygon(xs, ys);
    }

    private static int addEndpointAngles(double lightX, double lightY, double[] segments, int stride, double[] angles, int angleCount) {
        for (int s = 0; s + stride <= segments.length; s += stride) {
            for (int p = 0; p < 2; p++) {
                double angle = Math.atan2(segments[s + p * 2 + 1] - lightY, segments[s + p * 2] - lightX);
                angles[angleCount++] = angle - ANGLE_EPSILON;
                angles[angleCount++] = angle;
                angles[angleCount++] = angle + ANGLE_EPSILON;
            }
        }
        return angleCount;
    }

    /**
     * Shortens a ray of length {@code best} that crosses a limiter into a limited side: past it, the ray reaches at most
     * the limiter's distance from the origin, and not past the limiter at all when the origin is farther away than that.
     */
    private static double limitRay(double ox, double oy, double dx, double dy, double best, double[] limiters) {
        for (int i = 0; i + LIMITER_STRIDE <= limiters.length; i += LIMITER_STRIDE) {
            double x1 = limiters[i];
            double y1 = limiters[i + 1];
            double x2 = limiters[i + 2];
            double y2 = limiters[i + 3];
            // The ray enters the left side when it runs along the normal (y1 - y2, x2 - x1).
            int entered = dx * (y1 - y2) + dy * (x2 - x1) > 0 ? LIMIT_LEFT : LIMIT_RIGHT;
            if (((int) limiters[i + 5] & entered) == 0) {
                continue;
            }
            double t = crossing(ox, oy, dx, dy, x1, y1, x2, y2);
            if (t >= 0 && t < best) {
                best = Math.min(best, Math.max(t, limiters[i + 4]));
            }
        }
        return best;
    }

    /** Distance along the ray to the segment, or -1 when the ray misses it. */
    private static double crossing(double ox, double oy, double dx, double dy, double x1, double y1, double x2, double y2) {
        double ex = x2 - x1;
        double ey = y2 - y1;
        double denom = dx * ey - dy * ex;
        if (Math.abs(denom) < 1e-12) {
            return -1;
        }
        double wx = x1 - ox;
        double wy = y1 - oy;
        double t = (wx * ey - wy * ex) / denom;
        double u = (wx * dy - wy * dx) / denom;
        return t >= 0 && u >= 0 && u <= 1 ? t : -1;
    }

    public Polygon circle(double lightX, double lightY, double range) {
        int rays = Tuning.SHADOW_RAYS.get();
        double[] xs = new double[rays];
        double[] ys = new double[rays];
        for (int i = 0; i < rays; i++) {
            double angle = (2 * Math.PI * i) / rays;
            xs[i] = lightX + Math.cos(angle) * range;
            ys[i] = lightY + Math.sin(angle) * range;
        }
        return new Polygon(xs, ys);
    }

    /** Distance along the ray to the nearest blocking segment, capped at maxDistance. */
    private double castRay(double ox, double oy, double dx, double dy, double maxDistance, double[] segments) {
        double best = maxDistance;
        for (int i = 0; i < segments.length; i += 4) {
            double t = crossing(ox, oy, dx, dy, segments[i], segments[i + 1], segments[i + 2], segments[i + 3]);
            if (t >= 0 && t < best) {
                best = t;
            }
        }
        return best;
    }

    private double[] filterSegments(double lx, double ly, double range, double[] segments, int stride) {
        double[] result = new double[segments.length];
        int count = 0;
        double rangeSq = range * range;
        for (int i = 0; i + stride <= segments.length; i += stride) {
            if (distanceToSegmentSq(lx, ly, segments[i], segments[i + 1], segments[i + 2], segments[i + 3]) <= rangeSq) {
                System.arraycopy(segments, i, result, count, stride);
                count += stride;
            }
        }
        return Arrays.copyOf(result, count);
    }

    private double distanceToSegmentSq(double px, double py, double x1, double y1, double x2, double y2) {
        double dx = x2 - x1;
        double dy = y2 - y1;
        double lenSq = dx * dx + dy * dy;
        double t = lenSq == 0 ? 0 : ((px - x1) * dx + (py - y1) * dy) / lenSq;
        t = Math.max(0, Math.min(1, t));
        double sx = x1 + t * dx - px;
        double sy = y1 + t * dy - py;
        return sx * sx + sy * sy;
    }
}
