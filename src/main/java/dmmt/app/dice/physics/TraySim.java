package dmmt.app.dice.physics;

import dmmt.app.dice.DieGeometry;
import dmmt.app.dice.physics.RapierModule.Handle;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * The shared dice world in the JVM: a line-by-line port of the browsers' {@code web/src/dice3d/sim-engine.ts} (with
 * {@code sim-world.ts}, {@code sim-state.ts} and {@code sim-impacts.ts}) on the same Rapier WebAssembly module, so given
 * the same throws it computes the same dice to the last bit. Change both together.
 *
 * <p>Every float handed to Rapier is made exactly as the TS makes it (doubles, rounded to float32 where the TS calls
 * {@code Math.fround}); reads come back as float32 values widened to double, as in JS.
 *
 * <p>Not thread-safe; use from one thread.
 */
public final class TraySim implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(TraySim.class.getName());

    // constants.ts
    public static final int TICK_HZ = 120;
    static final double HALF_WIDTH = 13, HALF_DEPTH = 7.5, CEILING = 14;
    static final double GRAVITY = -9.82 * 6;
    static final double FLOOR_FRICTION = 0.45, FLOOR_RESTITUTION = 0.32;
    static final double DICE_FRICTION = 0.25, DICE_RESTITUTION = 0.45;
    static final double WALL_FRICTION = 0.1, WALL_RESTITUTION = 0.6;
    static final double LINEAR_DAMPING = 0.1, ANGULAR_DAMPING = 0.12;
    static final double STILL_LINEAR = 0.15, STILL_ANGULAR = 0.3;
    static final int SETTLE_TICKS = 18;
    static final double REST_DRIFT = 0.1, REST_TURN_DOT = 0.996195;
    static final int REST_TICKS = (int) Math.round(0.6 * TICK_HZ);
    static final double COCKED_UP = 0.93;
    static final int MAX_NUDGES = 4;
    static final int THROW_TIMEOUT_TICKS = 9 * TICK_HZ;
    public static final int HOLD_TICKS = (int) Math.round(2.5 * TICK_HZ);
    public static final int FADE_TICKS = (int) Math.round(0.6 * TICK_HZ);
    static final int REWIND_TICKS = 2 * TICK_HZ;
    static final int SNAPSHOT_EVERY_TICKS = 12;
    // sim-world.ts
    private static final double CONTACT_EVENT_THRESHOLD = 20;
    private static final double SLAB = 1;
    // sim-impacts.ts
    static final double IMPACT_MIN = 3, RESTING = 1.6, JUMP = 2.5, STRENGTH_OCTAVES = 6;

    private static final double STILL_LINEAR_SQ = STILL_LINEAR * STILL_LINEAR;
    private static final double STILL_ANGULAR_SQ = STILL_ANGULAR * STILL_ANGULAR;
    private static final double REST_DRIFT_SQ = REST_DRIFT * REST_DRIFT;
    private static final long NONE = Long.MAX_VALUE;

    /** One die of a throw: size, role ({@code hope}, {@code fear}, {@code other}), finish, and its start state. */
    public record Die(int sides, String role, String finish, boolean hidden, double[] p, double[] q, double[] v, double[] w) {
    }

    /** A throw as the host stamps it ({@code DiceThrow} in types.ts, the parts the physics uses). */
    public record Throw(String throwId, long seq, long startTick, List<Die> dice) {
    }

    /** The read faces of a stopped throw. */
    public record Result(String throwId, int[] values, long settledTick) {
    }

    /** A die to draw: position, rotation {@code [x, y, z, w]}, opacity and the duality glow (or null). */
    public record FrameDie(String key, Die die, double[] position, double[] rotation, double opacity, Glow glow) {
    }

    /** A duality glow: {@code gold} or {@code purple}, whether it is a critical, and its age in ticks. */
    public record Glow(String color, boolean crit, long age) {
    }

    /** A die hitting something ({@code floor}, {@code wall} or {@code die}), for the sounds. */
    public record Impact(long tick, String kind, int sides, String finish, double strength, double x) {
    }

    private static final class DieMeta {
        Handle handle;
        int still;
        int nudges;
        double[] rest = {0, 0, 0, 0, 0, 0, 1};
        long restTick = -1;
        int value;

        DieMeta copy() {
            DieMeta d = new DieMeta();
            d.handle = handle;
            d.still = still;
            d.nudges = nudges;
            d.rest = rest.clone();
            d.restTick = restTick;
            d.value = value;
            return d;
        }
    }

    private static final class ThrowMeta {
        final Throw def;
        final List<DieMeta> dice;
        long settledTick = -1;

        ThrowMeta(Throw def, List<DieMeta> dice) {
            this.def = def;
            this.dice = dice;
        }

        ThrowMeta copy() {
            ThrowMeta t = new ThrowMeta(def, new ArrayList<>(dice.stream().map(DieMeta::copy).toList()));
            t.settledTick = settledTick;
            return t;
        }
    }

    private record Snapshot(long tick, byte[] world, List<ThrowMeta> meta) {
    }

    private record ImpactDie(int sides, String finish, double mass, double x) {
    }

    private final RapierModule rapier;
    private Consumer<Result> onSettled = r -> { };
    private RapierWorld world;
    private long tick;
    private List<ThrowMeta> active = new ArrayList<>();
    private List<Throw> schedule = new ArrayList<>();
    private final Set<String> seen = new HashSet<>();
    private final Map<String, Long> removedAt = new HashMap<>();
    private final Map<String, Result> reported = new HashMap<>();
    private List<Snapshot> snapshots = new ArrayList<>();
    private double lastSnapshot = Double.NEGATIVE_INFINITY;
    private long rewindFrom = NONE;
    private final Impacts impacts;

    /** Caches the compiled physics under {@code dir} between app starts; call before the first tray. */
    public static void cacheCompiledCodeIn(java.nio.file.Path dir) {
        ChicoryEngine.cacheIn(dir);
    }

    /** A new, empty tray. Loads and compiles the physics module on first use (seconds; do it off the UI thread). */
    public TraySim() {
        this(new RapierModule());
    }

    /** A tray on the engine {@code engine} ({@code auto}, {@code chicory} or {@code wasmtime}); for tests. */
    TraySim(String engine) {
        this(new RapierModule(engine));
    }

    private TraySim(RapierModule module) {
        rapier = module;
        world = createWorld();
        impacts = new Impacts();
    }

    public void onSettled(Consumer<Result> listener) {
        onSettled = listener == null ? r -> { } : listener;
    }

    public List<Impact> takeImpacts() {
        return impacts.take();
    }

    /** True while dice are in the world, a rewind is pending or a known throw is still to start. */
    public boolean busy() {
        return !active.isEmpty() || rewindFrom != NONE || nextStart() != NONE;
    }

    /** The next tick to simulate. */
    public long tick() {
        return tick;
    }

    /** True while dice are in the world (rolling, or stopped and fading). */
    public boolean hasDice() {
        return !active.isEmpty();
    }

    /** The start tick of the next known throw still to enter, or {@link Long#MAX_VALUE} when none is waiting. */
    public long nextStartTick() {
        return nextStart();
    }

    public void addThrow(Throw t) {
        if (!seen.add(t.throwId())) return;
        boolean late = t.startTick() < tick;
        if (late && !canRewindTo(t.startTick())) {
            LOG.warning("dice throw " + t.throwId() + " started " + (tick - t.startTick()) + " ticks ago; too late to fit in, skipped");
            return;
        }
        int i = schedule.size();
        while (i > 0 && compare(schedule.get(i - 1), t) > 0) i--;
        schedule.add(i, t);
        if (late) rewindFrom = Math.min(rewindFrom, t.startTick());
    }

    public void removeThrow(String throwId) {
        if (removedAt.containsKey(throwId)) return;
        removedAt.put(throwId, tick);
        applyRemovals();
    }

    /** Simulates up to (not including) tick {@code target}; false when {@code maxSteps} ran out first. */
    public boolean advanceTo(long target, long maxSteps) {
        if (rewindFrom != NONE) rewind();
        long steps = 0;
        while (tick < target) {
            if (steps >= maxSteps) return false;
            maybeSnapshot();
            if (active.isEmpty()) {
                long next = nextStart();
                if (next > tick) {
                    tick = Math.min(next, target);
                    continue;
                }
            }
            stepTick();
            steps++;
        }
        return true;
    }

    public boolean advanceTo(long target) {
        return advanceTo(target, 240);
    }

    /** The dice in the world now, in entry order. */
    public List<FrameDie> frame() {
        List<FrameDie> dice = new ArrayList<>();
        for (ThrowMeta th : active) {
            double opacity = th.settledTick < 0 ? 1
                : Math.min(1, Math.max(0, 1 - (double) (tick - th.settledTick - HOLD_TICKS) / FADE_TICKS));
            Glow[] glows = th.settledTick < 0 ? null
                : dualityGlow(th.def, th.dice.stream().mapToInt(d -> d.value).toArray(), tick - th.settledTick);
            for (int i = 0; i < th.dice.size(); i++) {
                Handle body = th.dice.get(i).handle;
                Die die = th.def.dice().get(i);
                dice.add(new FrameDie(th.def.throwId() + ":" + i, die, world.translation(body), world.rotation(body), opacity,
                    glows == null ? null : glows[i]));
            }
        }
        return dice;
    }

    @Override
    public void close() {
        world.free();
        impacts.free();
        active = new ArrayList<>();
        schedule = new ArrayList<>();
        snapshots = new ArrayList<>();
        rewindFrom = NONE;
        onSettled = r -> { };
        rapier.close();
    }

    /** The engine running the physics: {@code wasmtime} (native) or {@code chicory} (pure Java). */
    public String engine() {
        return rapier.engineName();
    }

    // ---- sim-world.ts ----

    private static void configureWorld(RapierWorld world) {
        world.setGravity(0, (float) GRAVITY, 0);
        world.setParameter("dt", (float) (1.0 / TICK_HZ));
        world.setParameter("lengthUnit", 1);
        world.setParameter("numSolverIterations", 4);
        world.setParameter("numInternalPgsIterations", 1);
        world.setParameter("normalizedAllowedLinearError", (float) 0.005);
        world.setParameter("normalizedPredictionDistance", (float) 0.02);
        world.setParameter("maxCcdSubsteps", 1);
        world.setParameter("contact_natural_frequency", 30);
    }

    private RapierWorld createWorld() {
        RapierWorld w = new RapierWorld(rapier, 0, (float) GRAVITY, 0);
        configureWorld(w);
        double hw = HALF_WIDTH, hd = HALF_DEPTH, ceiling = CEILING;
        double half = ceiling / 2 + SLAB;
        slab(w, hw + 2 * SLAB, SLAB, hd + 2 * SLAB, 0, -SLAB, 0, true);
        slab(w, hw + 2 * SLAB, SLAB, hd + 2 * SLAB, 0, ceiling + SLAB, 0, false);
        slab(w, SLAB, half, hd + 2 * SLAB, -(hw + SLAB), ceiling / 2, 0, false);
        slab(w, SLAB, half, hd + 2 * SLAB, hw + SLAB, ceiling / 2, 0, false);
        slab(w, hw + 2 * SLAB, half, SLAB, 0, ceiling / 2, -(hd + SLAB), false);
        slab(w, hw + 2 * SLAB, half, SLAB, 0, ceiling / 2, hd + SLAB, false);
        return w;
    }

    private static void slab(RapierWorld w, double hx, double hy, double hz, double x, double y, double z, boolean floor) {
        w.createCuboid((float) hx, (float) hy, (float) hz, new RapierWorld.ColliderSpec((float) x, (float) y, (float) z, 1,
            (float) (floor ? FLOOR_FRICTION : WALL_FRICTION), (float) (floor ? FLOOR_RESTITUTION : WALL_RESTITUTION),
            floor ? RapierWorld.MAX : RapierWorld.MIN, floor ? RapierWorld.MIN : RapierWorld.MAX, 0, 0));
    }

    private static final Map<Integer, float[]> HULL_POINTS = new HashMap<>();

    private static synchronized float[] points(int sides) {
        return HULL_POINTS.computeIfAbsent(sides, s -> {
            double[][] vs = DieGeometry.shape(s).vertices();
            float[] pts = new float[vs.length * 3];
            for (int i = 0; i < vs.length; i++) for (int k = 0; k < 3; k++) pts[3 * i + k] = (float) vs[i][k];
            return pts;
        });
    }

    private Handle spawnDie(Die die) {
        double[] p = die.p(), q = die.q(), v = die.v(), w = die.w();
        Handle body = world.createDynamicBody(
            new double[] {(float) p[0], (float) p[1], (float) p[2]},
            new double[] {(float) q[0], (float) q[1], (float) q[2], (float) q[3]},
            new double[] {(float) v[0], (float) v[1], (float) v[2]},
            new double[] {(float) w[0], (float) w[1], (float) w[2]},
            (float) LINEAR_DAMPING, (float) ANGULAR_DAMPING);
        world.createConvexHull(points(die.sides()), new RapierWorld.ColliderSpec(0, 0, 0, 1, (float) DICE_FRICTION,
            (float) DICE_RESTITUTION, RapierWorld.AVERAGE, RapierWorld.AVERAGE, RapierWorld.CONTACT_FORCE_EVENTS,
            (float) CONTACT_EVENT_THRESHOLD), body);
        return body;
    }

    // ---- sim-engine.ts ----

    private long nextStart() {
        for (Throw t : schedule) if (t.startTick() >= tick && !removedBefore(t)) return t.startTick();
        return NONE;
    }

    private boolean removedBefore(Throw t) {
        Long at = removedAt.get(t.throwId());
        return at != null && at <= t.startTick();
    }

    private boolean canRewindTo(long startTick) {
        return startTick >= tick - REWIND_TICKS && !snapshots.isEmpty() && snapshots.get(0).tick() <= startTick;
    }

    private void rewind() {
        long from = rewindFrom, target = tick;
        rewindFrom = NONE;
        int i = snapshots.size() - 1;
        while (i >= 0 && snapshots.get(i).tick() > from) i--;
        if (i < 0) return;
        Snapshot snap = snapshots.get(i);
        snapshots = new ArrayList<>(snapshots.subList(0, i + 1));
        world.free();
        world = RapierWorld.restore(rapier, snap.world());
        configureWorld(world);
        active = cloneMeta(snap.meta());
        tick = snap.tick();
        lastSnapshot = snap.tick();
        advanceTo(target, Long.MAX_VALUE);
    }

    private void maybeSnapshot() {
        if (tick - lastSnapshot < SNAPSHOT_EVERY_TICKS) return;
        snapshots.add(new Snapshot(tick, world.takeSnapshot(), cloneMeta(active)));
        lastSnapshot = tick;
        long edge = tick - REWIND_TICKS;
        int drop = 0;
        while (drop + 1 < snapshots.size() && snapshots.get(drop + 1).tick() <= edge) drop++;
        if (drop > 0) {
            snapshots = new ArrayList<>(snapshots.subList(drop, snapshots.size()));
            forgetBefore(snapshots.get(0).tick());
        }
    }

    private void forgetBefore(long oldest) {
        for (Throw t : schedule) {
            if (t.startTick() < oldest && removedAt.getOrDefault(t.throwId(), NONE) < oldest) removedAt.remove(t.throwId());
        }
        schedule = new ArrayList<>(schedule.stream().filter(t -> t.startTick() >= oldest).toList());
        reported.values().removeIf(r -> r.settledTick() < oldest);
    }

    private void stepTick() {
        long t = tick;
        applyRemovals();
        for (Throw th : schedule) {
            if (th.startTick() > t) break;
            if (th.startTick() == t && !removedBefore(th)) enter(th);
        }
        world.step(impacts.queue);
        impacts.collect(t, impactDice());
        for (int i = 0; i < active.size(); i++) {
            if (updateThrow(active.get(i), t)) removeAt(i--);
        }
        tick = t + 1;
    }

    private Map<Long, ImpactDie> impactDice() {
        Map<Long, ImpactDie> dice = new HashMap<>();
        for (ThrowMeta th : active) {
            for (int i = 0; i < th.dice.size(); i++) {
                Handle body = th.dice.get(i).handle;
                Die die = th.def.dice().get(i);
                dice.put(world.collider(body, 0).bits(),
                    new ImpactDie(die.sides(), die.finish(), world.mass(body), world.translation(body)[0]));
            }
        }
        return dice;
    }

    private void enter(Throw t) {
        List<DieMeta> dice = new ArrayList<>();
        for (Die d : t.dice()) {
            DieMeta m = new DieMeta();
            m.handle = spawnDie(d);
            dice.add(m);
        }
        active.add(new ThrowMeta(t, dice));
    }

    private void applyRemovals() {
        if (removedAt.isEmpty()) return;
        for (int i = 0; i < active.size(); i++) {
            Long at = removedAt.get(active.get(i).def.throwId());
            if (at != null && at <= tick) removeAt(i--);
        }
    }

    private void removeAt(int index) {
        for (DieMeta d : active.get(index).dice) world.removeBody(d.handle);
        active.remove(index);
        // Rapier is deterministic only for identical histories: an empty tray starts over with a fresh world.
        if (active.isEmpty()) {
            world.free();
            world = createWorld();
            impacts.reset();
        }
    }

    private boolean updateThrow(ThrowMeta th, long t) {
        if (th.settledTick >= 0) return t >= th.settledTick + HOLD_TICKS + FADE_TICKS;
        boolean allStill = true;
        for (int i = 0; i < th.dice.size(); i++) {
            DieMeta d = th.dice.get(i);
            Handle body = d.handle;
            double[] lin = world.linvel(body);
            double linSq = lin[0] * lin[0] + lin[1] * lin[1] + lin[2] * lin[2];
            double[] ang = world.angvel(body);
            double angSq = ang[0] * ang[0] + ang[1] * ang[1] + ang[2] * ang[2];
            boolean slow = world.isSleeping(body) || (linSq < STILL_LINEAR_SQ && angSq < STILL_ANGULAR_SQ);
            d.still = slow || restsInPlace(th, i, body, t) ? d.still + 1 : 0;
            if (d.still < SETTLE_TICKS) allStill = false;
        }
        boolean timedOut = t - th.def.startTick() >= THROW_TIMEOUT_TICKS;
        if (!allStill && !timedOut) return false;
        if (!timedOut && nudgeCocked(th)) return false;
        freeze(th, t);
        return false;
    }

    private boolean restsInPlace(ThrowMeta th, int i, Handle body, long t) {
        DieMeta d = th.dice.get(i);
        double[] p = world.translation(body), q = world.rotation(body), r = d.rest;
        double dx = p[0] - r[0], dy = p[1] - r[1], dz = p[2] - r[2];
        double dot = Math.abs(q[0] * r[3] + q[1] * r[4] + q[2] * r[5] + q[3] * r[6]);
        if (d.restTick < 0 || dx * dx + dy * dy + dz * dz > REST_DRIFT_SQ || dot < REST_TURN_DOT) {
            d.rest = new double[] {p[0], p[1], p[2], q[0], q[1], q[2], q[3]};
            d.restTick = t;
            return false;
        }
        return t - d.restTick >= REST_TICKS && readDie(th.def.dice().get(i).sides(), q).up >= COCKED_UP;
    }

    private boolean nudgeCocked(ThrowMeta th) {
        boolean nudged = false;
        for (int i = 0; i < th.dice.size(); i++) {
            DieMeta d = th.dice.get(i);
            if (d.nudges >= MAX_NUDGES) continue;
            Handle body = d.handle;
            double[] q = world.rotation(body);
            if (readDie(th.def.dice().get(i).sides(), q).up >= COCKED_UP) continue;
            Mulberry rand = nudgeRandom(th.def.startTick(), th.def.seq(), i, d.nudges);
            double[] v = world.linvel(body);
            double x = (float) (v[0] + rand.range(-2, 2));
            double y = (float) (v[1] + 4);
            double z = (float) (v[2] + rand.range(-2, 2));
            world.setLinvel(body, x, y, z, true);
            double ax = rand.range(-8, 8), ay = rand.range(-8, 8), az = rand.range(-8, 8);
            world.setAngvel(body, ax, ay, az, true);
            d.nudges++;
            d.still = 0;
            d.restTick = -1;
            nudged = true;
        }
        return nudged;
    }

    private void freeze(ThrowMeta th, long t) {
        th.settledTick = t;
        for (int i = 0; i < th.dice.size(); i++) {
            DieMeta d = th.dice.get(i);
            d.value = readDie(th.def.dice().get(i).sides(), world.rotation(d.handle)).value;
            world.setBodyType(d.handle, RapierWorld.FIXED, false);
        }
        report(new Result(th.def.throwId(), th.dice.stream().mapToInt(d -> d.value).toArray(), t));
    }

    private void report(Result result) {
        Result before = reported.get(result.throwId());
        if (before != null) {
            if (before.settledTick() != result.settledTick() || !Arrays.equals(before.values(), result.values())) {
                LOG.warning("dice throw " + result.throwId() + " settled differently after a rewind");
            }
            return;
        }
        reported.put(result.throwId(), result);
        onSettled.accept(result);
    }

    private static int compare(Throw a, Throw b) {
        int c = Long.compare(a.startTick(), b.startTick());
        return c != 0 ? c : Long.compare(a.seq(), b.seq());
    }

    private static List<ThrowMeta> cloneMeta(List<ThrowMeta> list) {
        return new ArrayList<>(list.stream().map(ThrowMeta::copy).toList());
    }

    /** {@code dualityGlow} of sim-engine.ts. */
    static Glow[] dualityGlow(Throw t, int[] values, long age) {
        int hope = -1, fear = -1;
        for (int i = 0; i < t.dice().size(); i++) {
            if (hope < 0 && "hope".equals(t.dice().get(i).role())) hope = i;
            if (fear < 0 && "fear".equals(t.dice().get(i).role())) fear = i;
        }
        if (hope < 0 || fear < 0 || t.dice().get(hope).hidden() || t.dice().get(fear).hidden()) return null;
        Glow[] glows = new Glow[t.dice().size()];
        if (values[hope] == values[fear]) {
            glows[hope] = new Glow("gold", true, age);
            glows[fear] = new Glow("gold", true, age);
        } else if (values[hope] > values[fear]) {
            glows[hope] = new Glow("gold", false, age);
        } else {
            glows[fear] = new Glow("purple", false, age);
        }
        return glows;
    }

    // ---- geometry.ts readDie ----

    record Reading(int value, double up) {
    }

    static Reading readDie(int sides, double[] q) {
        DieGeometry.Shape shape = DieGeometry.shape(sides);
        if (sides == 4) {
            int best = 0;
            double by = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < shape.vertices().length; i++) {
                double y = DieGeometry.rotate(shape.vertices()[i], q)[1];
                if (y > by) {
                    by = y;
                    best = i;
                }
            }
            final int top = best;
            DieGeometry.Face bottom = shape.faces().stream().filter(f -> Arrays.stream(f.idx()).noneMatch(m -> m == top))
                .findFirst().orElseThrow();
            return new Reading(shape.vertexValues()[best], -DieGeometry.rotate(bottom.normal(), q)[1]);
        }
        DieGeometry.Face best = shape.faces().get(0);
        double by = Double.NEGATIVE_INFINITY;
        for (DieGeometry.Face f : shape.faces()) {
            if (f.value() == 0) continue;
            double y = DieGeometry.rotate(f.normal(), q)[1];
            if (y > by) {
                by = y;
                best = f;
            }
        }
        return new Reading(best.value(), by);
    }

    // ---- sim-state.ts nudgeRandom (mulberry32) ----

    static final class Mulberry {
        private int a;

        Mulberry(int seed) {
            a = seed;
        }

        double next() {
            a = a + 0x6d2b79f5;
            int t = (a ^ (a >>> 15)) * (1 | a);
            t = (t + (t ^ (t >>> 7)) * (61 | t)) ^ t;
            return Integer.toUnsignedLong(t ^ (t >>> 14)) / 4294967296.0;
        }

        /** {@code f(lo + (hi - lo) * rand())}. */
        double range(double lo, double hi) {
            return (float) (lo + (hi - lo) * next());
        }
    }

    static Mulberry nudgeRandom(long startTick, long seq, int die, int nudge) {
        int a = (int) (startTick % 0x100000000L) * 0x9e3779b1 ^ (int) seq * 0x85ebca6b
            ^ (die + 1) * 0xc2b2ae35 ^ (nudge + 1) * 0x27d4eb2f;
        return new Mulberry(a);
    }

    // ---- sim-impacts.ts ----

    static double impactStrength(double ratio) {
        if (!(ratio >= IMPACT_MIN)) return 0;
        return Math.min(1, Math.log(ratio / IMPACT_MIN) / Math.log(2) / STRENGTH_OCTAVES + 0.08);
    }

    static boolean isHit(double ratio, double before) {
        return ratio >= IMPACT_MIN && (before <= RESTING || ratio >= before * JUMP);
    }

    private final class Impacts {
        final RapierWorld.EventQueue queue = new RapierWorld.EventQueue(rapier);
        private Map<String, Double> before = new HashMap<>();
        private Map<String, Double> now = new HashMap<>();
        private double heard = Double.NEGATIVE_INFINITY;
        private List<Impact> list = new ArrayList<>();

        void collect(long t, Map<Long, ImpactDie> dice) {
            now.clear();
            boolean fresh = t > heard;
            queue.drainContactForceEvents((c1, c2, force) -> {
                double h1 = c1.value(), h2 = c2.value();
                ImpactDie a = dice.get(c1.bits()), b = dice.get(c2.bits());
                ImpactDie die = a != null && a.mass() > 0 ? a : b != null && b.mass() > 0 ? b : null;
                if (die == null) return;
                double ratio = force / (die.mass() * -GRAVITY);
                String key = h1 < h2 ? c1.bits() + ":" + c2.bits() : c2.bits() + ":" + c1.bits();
                now.put(key, ratio);
                if (!fresh || !isHit(ratio, before.getOrDefault(key, 0.0))) return;
                Handle other = die == a ? c2 : c1;
                String kind = a != null && b != null ? "die" : world.colliderTranslation(other)[1] < 0 ? "floor" : "wall";
                double x = Math.max(-1, Math.min(1, die.x() / HALF_WIDTH));
                list.add(new Impact(t, kind, die.sides(), die.finish(), impactStrength(ratio), x));
            });
            Map<String, Double> swap = before;
            before = now;
            now = swap;
            if (fresh) heard = t;
        }

        List<Impact> take() {
            List<Impact> out = list;
            list = new ArrayList<>();
            return out;
        }

        void reset() {
            before.clear();
        }

        void free() {
            queue.free();
        }
    }

}
