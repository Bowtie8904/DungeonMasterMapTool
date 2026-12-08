package dmmt.online.dice;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * The host's side of the physical dice tray's shared numbers: the tick clock, the table, the dice it can throw and where a
 * throw's dice start. These mirror {@code web/src/dice3d/constants.ts} ({@code TICK_HZ}, {@code TABLE},
 * {@code TRAY_SIDES}, {@code MAX_THROW_DICE}); change both together.
 *
 * <p>Every browser simulates a throw from the start state the host generates here, so all start values are rounded to
 * 32-bit floats ({@link #f}), which the browsers' physics uses as they are.
 */
public final class DiceTable {
    /** Fixed physics steps per second; tick {@code n} covers host time {@code [n, n + 1) * 1000 / TICK_HZ} ms. */
    public static final int TICK_HZ = 120;
    public static final double HALF_WIDTH = 13;
    public static final double HALF_DEPTH = 7.5;
    public static final Set<Integer> TRAY_SIDES = Set.of(4, 6, 8, 10, 12, 20);
    public static final int MAX_THROW_DICE = 12;

    /** How far inside the roller's edge, how high and how far apart the dice start. */
    static final double EDGE_INSET = 1.6;
    static final double START_HEIGHT = 4;
    static final double SPACING = 1.7;
    /** The dice of a row keep this far from the side walls (a die is about two units across). */
    static final double SIDE_MARGIN = 1.2;
    /** How far a row's centre may wander along the edge (top and bottom edges; side edges half of it). */
    static final double ROW_JITTER = 3;

    /** The throw lead: the slowest ready client's one-way latency plus this margin, clamped to the bounds below. */
    static final long LEAD_MARGIN_MS = 60;
    public static final long MIN_LEAD_MS = 80;
    public static final long MAX_LEAD_MS = 300;

    /** Where a roller throws from: the DM from the top edge, players from the bottom, left and right edges. */
    public enum Seat { TOP, BOTTOM, LEFT, RIGHT }

    /** A die's state at its start tick: position, rotation quaternion {@code [x, y, z, w]}, linear and angular velocity. */
    public record DieStart(double[] p, double[] q, double[] v, double[] w) {
    }

    private DiceTable() {
    }

    /** The host tick at a host time in milliseconds ({@code tickAt} in constants.ts). */
    public static long tickAt(long hostMs) {
        return Math.floorDiv(hostMs * TICK_HZ, 1000);
    }

    /**
     * How far ahead of now a throw starts: the slowest ready client's one-way latency (half its round trip) plus a margin,
     * clamped to {@link #MIN_LEAD_MS}..{@link #MAX_LEAD_MS}. A client without a measured round trip (negative) gets the
     * maximum lead; with no client at all the lead is the minimum.
     */
    public static long leadMs(Collection<Long> roundTripsMs) {
        long slowest = 0;
        for (long rtt : roundTripsMs) {
            if (rtt < 0) return MAX_LEAD_MS;
            slowest = Math.max(slowest, rtt);
        }
        return Math.max(MIN_LEAD_MS, Math.min(MAX_LEAD_MS, slowest / 2 + LEAD_MARGIN_MS));
    }

    /** The seat of a player by their place in the roster (bottom, left, right, then again). */
    public static Seat playerSeat(int rosterIndex) {
        return switch (Math.floorMod(rosterIndex, 3)) {
            case 0 -> Seat.BOTTOM;
            case 1 -> Seat.LEFT;
            default -> Seat.RIGHT;
        };
    }

    /**
     * The start states of {@code count} dice thrown from {@code seat}: rows along the roller's edge, {@link #EDGE_INSET}
     * inside it at {@link #START_HEIGHT}, {@link #SPACING} apart (a row that would not fit between the side walls continues in
     * a row further in), flying towards the table centre at 22..30 units per second with up to 5 sideways and 1..5 upwards,
     * in a uniformly random rotation, tumbling forward (see {@link #spin}).
     */
    public static List<DieStart> spawn(Seat seat, int count, Random random) {
        boolean horizontal = seat == Seat.TOP || seat == Seat.BOTTOM;
        double along = horizontal ? HALF_WIDTH : HALF_DEPTH;
        double across = horizontal ? HALF_DEPTH : HALF_WIDTH;
        int perRow = (int) Math.floor(2 * (along - SIDE_MARGIN) / SPACING) + 1;
        int inward = seat == Seat.BOTTOM || seat == Seat.RIGHT ? -1 : 1;
        List<DieStart> starts = new ArrayList<>(count);
        for (int row = 0; row * perRow < count; row++) {
            int inRow = Math.min(perRow, count - row * perRow);
            double rowLength = (inRow - 1) * SPACING;
            double jitterLimit = Math.min(horizontal ? ROW_JITTER : ROW_JITTER / 2, along - SIDE_MARGIN - rowLength / 2);
            double centre = range(random, -jitterLimit, jitterLimit);
            double edge = -inward * (across - EDGE_INSET) + inward * row * SPACING;
            for (int i = 0; i < inRow; i++) {
                double offset = centre + (i - (inRow - 1) / 2.0) * SPACING;
                double speed = range(random, 22, 30), side = range(random, -5, 5), up = range(random, 1, 5);
                double[] p = horizontal ? new double[]{offset, START_HEIGHT, edge} : new double[]{edge, START_HEIGHT, offset};
                double[] v = horizontal ? new double[]{side, up, inward * speed} : new double[]{inward * speed, up, side};
                double[] w = spin(v, random);
                starts.add(new DieStart(f(p), f(randomRotation(random)), f(v), f(w)));
            }
        }
        return starts;
    }

    /** Strongest forward tumble and random wobble per axis of a thrown die, in radians per second. */
    static final double MIN_TUMBLE = 30, MAX_TUMBLE = 45, WOBBLE = 10;

    /**
     * The start spin of a die flying with velocity {@code v}: {@link #MIN_TUMBLE}..{@link #MAX_TUMBLE} radians per second rolling
     * forward (about up × the flight direction), so flat-faced dice tumble instead of sliding, plus up to {@link #WOBBLE} about
     * each axis.
     */
    static double[] spin(double[] v, Random random) {
        double length = Math.hypot(v[0], v[2]), tumble = range(random, MIN_TUMBLE, MAX_TUMBLE);
        double ax = v[2] / length, az = -v[0] / length;
        return new double[]{ax * tumble + range(random, -WOBBLE, WOBBLE), range(random, -WOBBLE, WOBBLE),
                az * tumble + range(random, -WOBBLE, WOBBLE)};
    }

    /** A uniformly random unit quaternion {@code [x, y, z, w]} (Shoemake). */
    static double[] randomRotation(Random random) {
        double u1 = random.nextDouble(), u2 = random.nextDouble() * 2 * Math.PI, u3 = random.nextDouble() * 2 * Math.PI;
        double a = Math.sqrt(1 - u1), b = Math.sqrt(u1);
        return new double[]{a * Math.sin(u2), a * Math.cos(u2), b * Math.sin(u3), b * Math.cos(u3)};
    }

    /** The values rounded to 32-bit floats, as every browser's physics holds them. */
    static double[] f(double[] values) {
        double[] out = new double[values.length];
        for (int i = 0; i < values.length; i++) out[i] = (double) (float) values[i];
        return out;
    }

    private static double range(Random random, double from, double to) {
        return from + random.nextDouble() * (to - from);
    }
}
