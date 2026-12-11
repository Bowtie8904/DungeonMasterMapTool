package dmmt.app.dice;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.app.dice.physics.TraySim;
import dmmt.online.dice.DiceTable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The DM app's own dice tray: the browsers' physics ({@link TraySim}, the same Rapier module and engine logic) run on a
 * background thread, fed the throws the host relays ({@code diceThrow}), so the DM view shows the dice without a player
 * streaming them. Given the same throws it computes the same dice as every browser (see {@code TraySimParityTest}).
 *
 * <p>The thread steps the world up to host time, one tick at a time while dice are in it, and hands every tick's dice and
 * impacts to the {@link FrameSink} ({@link DiceFeed} draws them {@link DiceFeed#DELAY_TICKS} behind host time). It waits
 * while the tray is empty. The physics loads in the background (seconds); {@link #ready()} says when it runs.
 *
 * <p>Throws of the last {@link #KEEP_TICKS} are kept, so a tray (re)started mid-roll, e.g. when the DM turns the dice
 * view on, re-simulates them from their start like a browser that saw them, and later throws land the same.
 *
 * <p>{@link #accept} and {@link #setRunning} may be called on any thread. Each start runs a {@link Runner} with its own
 * world; only the newest one takes throws or reports its state, so a stopped thread finishing its last step is harmless.
 */
public final class LocalDiceTray {
    private static final Logger LOG = Logger.getLogger(LocalDiceTray.class.getName());
    /** Throws kept for a restart: a throw rolls at most 9 s, then holds and fades (13 s); 40 s covers it with room. */
    static final long KEEP_TICKS = 40L * DiceTable.TICK_HZ;
    /** Ticks one {@link Runner#step} simulates at most (a tray far behind catches up over several steps). */
    static final int MAX_STEPS_PER_CALL = 240;
    /** How long an idle tray waits for a throw before looking again. */
    private static final long IDLE_WAIT_MS = 1000;

    /** Receives every simulated tick: the dice at that tick and the impacts heard since the previous one. */
    public interface FrameSink {
        void frame(long tick, List<TraySim.FrameDie> dice, List<TraySim.Impact> impacts);
    }

    public enum State { OFF, LOADING, READY, FAILED }

    private final LongSupplier clockMs;
    private final Supplier<TraySim> simFactory;
    private final FrameSink sink;
    private final Object lock = new Object();
    /** Known throws by id, in arrival order. Guarded by {@link #lock}. */
    private final Map<String, TraySim.Throw> known = new LinkedHashMap<>();
    /** Throws that arrived since the current runner last took them. Guarded by {@link #lock}. */
    private final List<TraySim.Throw> pending = new ArrayList<>();
    /** The table was turned off: the current runner drops its world. Guarded by {@link #lock}. */
    private boolean reset;
    /** The current runner's generation; 0 while stopped. Guarded by {@link #lock}. */
    private long generation;
    private long generations;
    private volatile State state = State.OFF;
    private volatile java.util.function.Consumer<TraySim.Result> settled = r -> { };

    public LocalDiceTray(LongSupplier clockMs, FrameSink sink) {
        this(clockMs, sink, TraySim::new);
    }

    LocalDiceTray(LongSupplier clockMs, FrameSink sink, Supplier<TraySim> simFactory) {
        this.clockMs = clockMs;
        this.sink = sink;
        this.simFactory = simFactory;
    }

    /**
     * Hears the faces of every throw that stops in this tray (on the tray thread), as a browser reports them
     * ({@code diceResult}); a throw re-simulated after a restart may be heard again.
     */
    public void onSettled(java.util.function.Consumer<TraySim.Result> listener) {
        settled = listener == null ? r -> { } : listener;
    }

    public State state() {
        return state;
    }

    /** True while the physics runs here, so no player needs to stream the dice. */
    public boolean ready() {
        return state == State.READY;
    }

    /** Takes a message the host relays: {@code diceThrow} enters the tray, {@code diceTable} off empties it. Any thread. */
    public void accept(JsonNode message) {
        if (message == null) return;
        switch (message.path("type").asText("")) {
            case "diceThrow" -> {
                TraySim.Throw t = parseThrow(message);
                if (t == null) return;
                synchronized (lock) {
                    if (known.putIfAbsent(t.throwId(), t) != null) return;
                    pending.add(t);
                    known.values().removeIf(old -> t.startTick() - old.startTick() > KEEP_TICKS);
                    lock.notifyAll();
                }
            }
            case "diceTable" -> {
                if (message.path("enabled").asBoolean(true)) return;
                synchronized (lock) {
                    known.clear();
                    pending.clear();
                    reset = true;
                    lock.notifyAll();
                }
            }
            default -> {
            }
        }
    }

    /** Starts a tray thread (loading the physics first) or stops it, dropping its world. Any thread. */
    public void setRunning(boolean on) {
        synchronized (lock) {
            if (on == (generation != 0)) return;
            if (!on) {
                generation = 0;
                state = State.OFF;
                lock.notifyAll();
                return;
            }
            Runner runner = new Runner(++generations);
            generation = runner.generation;
            Thread t = new Thread(runner::run, "dmmt-dice-physics");
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY - 1);
            t.start();
        }
    }

    /** For tests: a runner made current without a thread, stepped by the caller. */
    Runner newRunner() {
        synchronized (lock) {
            Runner runner = new Runner(++generations);
            generation = runner.generation;
            return runner;
        }
    }

    /** One start of the tray: its own world, stepped on its own thread until a newer start or a stop replaces it. */
    final class Runner {
        final long generation;
        private TraySim sim;

        private Runner(long generation) {
            this.generation = generation;
        }

        private boolean current() {
            synchronized (lock) {
                return LocalDiceTray.this.generation == generation;
            }
        }

        private void setState(State next) {
            synchronized (lock) {
                if (current()) state = next;
            }
        }

        private void run() {
            try {
                if (!load()) return;
                while (current()) {
                    long waitMs = step(DiceTable.tickAt(clockMs.getAsLong()));
                    if (waitMs <= 0) continue;
                    synchronized (lock) {
                        if (current() && pending.isEmpty() && !reset) lock.wait(waitMs);
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException | LinkageError e) {
                LOG.log(Level.WARNING, "The dice physics stopped; a player's tray streams the dice instead", e);
                setState(State.FAILED);
            } finally {
                close();
            }
        }

        /** Loads the physics and enters every kept throw; false when loading failed or a newer start replaced this one. */
        boolean load() {
            setState(State.LOADING);
            long t0 = System.nanoTime();
            TraySim loaded;
            try {
                loaded = simFactory.get();
            } catch (RuntimeException | LinkageError e) {
                LOG.log(Level.WARNING, "The dice physics could not be loaded; a player's tray streams the dice instead", e);
                setState(State.FAILED);
                return false;
            }
            LOG.info(() -> "Dice physics loaded in " + (System.nanoTime() - t0) / 1_000_000 + " ms");
            loaded.onSettled(r -> settled.accept(r));
            synchronized (lock) {
                sim = loaded;
                if (!current()) return false;
                pending.clear();
                reset = false;
                known.values().stream().sorted(Comparator.comparingLong(TraySim.Throw::startTick)
                        .thenComparingLong(TraySim.Throw::seq)).forEach(sim::addThrow);
                state = State.READY;
            }
            return true;
        }

        /**
         * One round of work at host tick {@code nowTick}: takes new throws, then simulates up to {@code nowTick} (at most
         * {@link #MAX_STEPS_PER_CALL} ticks), handing each tick to the sink. Returns how long to wait before the next
         * round (0: more to do now).
         */
        long step(long nowTick) {
            boolean cleared = false;
            synchronized (lock) {
                if (!current()) return IDLE_WAIT_MS;
                if (reset) {
                    reset = false;
                    cleared = true;
                    sim.close();
                    sim = simFactory.get();
                    sim.onSettled(r -> settled.accept(r));
                }
                for (TraySim.Throw t : pending) sim.addThrow(t);
                pending.clear();
            }
            if (cleared) sink.frame(nowTick, List.of(), List.of());
            if (!sim.busy()) return IDLE_WAIT_MS;
            if (!sim.hasDice()) {
                long next = sim.nextStartTick();
                if (next > nowTick) return Math.max(1, (next - nowTick) * 1000 / DiceTable.TICK_HZ);
                // The world is empty until the throw starts: jump there (nothing to draw before it).
                if (next > sim.tick()) sim.advanceTo(next, Long.MAX_VALUE);
            }
            int steps = 0;
            while (sim.tick() < nowTick && steps < MAX_STEPS_PER_CALL) {
                long t = sim.tick() + 1;
                sim.advanceTo(t, Long.MAX_VALUE);
                sink.frame(t, sim.frame(), sim.takeImpacts());
                steps++;
                if (!sim.busy()) return IDLE_WAIT_MS;
                if (!sim.hasDice() && sim.nextStartTick() > t) break;
            }
            return sim.tick() < nowTick ? 0 : Math.max(1, 1000 / DiceTable.TICK_HZ);
        }

        void close() {
            synchronized (lock) {
                if (sim != null) {
                    sim.close();
                    sim = null;
                }
            }
        }
    }

    /** A {@code diceThrow} message as the physics takes it, or null when it is malformed. */
    static TraySim.Throw parseThrow(JsonNode m) {
        String id = m.path("throwId").asText("");
        JsonNode dice = m.path("dice");
        if (id.isEmpty() || !dice.isArray() || dice.isEmpty() || dice.size() > DiceTable.MAX_THROW_DICE
                || !m.path("startTick").canConvertToLong() || !m.path("seq").canConvertToLong()) return null;
        List<TraySim.Die> list = new ArrayList<>();
        for (JsonNode d : dice) {
            int sides = d.path("sides").asInt();
            JsonNode start = d.path("start");
            double[] p = vector(start.path("p"), 3), q = vector(start.path("q"), 4), v = vector(start.path("v"), 3),
                    w = vector(start.path("w"), 3);
            if (!DieGeometry.supported(sides) || p == null || q == null || v == null || w == null) return null;
            list.add(new TraySim.Die(sides, d.path("role").asText("other"), d.path("design").path("finish").asText("matte"),
                    d.path("hidden").asBoolean(false), p, q, v, w));
        }
        return new TraySim.Throw(id, m.path("seq").asLong(), m.path("startTick").asLong(), List.copyOf(list));
    }

    private static double[] vector(JsonNode a, int size) {
        if (!a.isArray() || a.size() != size) return null;
        double[] out = new double[size];
        for (int i = 0; i < size; i++) {
            if (!a.get(i).isNumber() || !Double.isFinite(a.get(i).asDouble())) return null;
            out[i] = a.get(i).asDouble();
        }
        return out;
    }
}
