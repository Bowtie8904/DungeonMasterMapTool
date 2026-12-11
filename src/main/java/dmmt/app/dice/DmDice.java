package dmmt.app.dice;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.model.Tuning;
import dmmt.online.dice.DiceTable;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * The physical dice in the DM app: the players' 3D dice drawn flat on the DM view and the player screen, with their
 * sounds (see docs/ONLINE_PLAY.md, "Physical dice"). The Online Play host forwards every throw to {@link #accept}; while
 * hosting ({@link #prepare}) the DM app simulates them itself ({@link LocalDiceTray}, the browsers' physics in the JVM),
 * unless the DM turned that off ({@link Tuning#ONLINE_DICE_SIMULATE}). Then, and until the physics has loaded or if it
 * fails, one player's browser streams the motion of its tray instead ({@code diceFrames}).
 *
 * <p>Settings: {@link Tuning#ONLINE_DICE_DM_VIEW}, {@link Tuning#ONLINE_DICE_PLAYER_SCREEN},
 * {@link Tuning#ONLINE_DICE_SIMULATE} and {@link Tuning#ONLINE_DICE_VOLUME}. The host should have a player stream only while {@link #wantsStream()}; the listener
 * set with {@link #onWantsStreamChanged} hears when that changes.
 *
 * <p>{@link #accept} may be called on any thread. Everything else runs on the JavaFX application thread: the frame loop
 * calls {@link #frame} once per rendered frame, then the views call {@link #draw} with their dice layer.
 */
public final class DmDice {
    private static final String DRAWN = "dmmt.dice.drawn";

    private final DiceFeed feed = new DiceFeed();
    private final LocalDiceTray local;
    private final LongSupplier clockMs;
    private DiceSounds sounds;
    private Consumer<Boolean> wantsStreamListener = wanted -> { };
    private Boolean lastWanted;
    private Boolean lastStream;
    private volatile boolean hosting;
    private List<DiceFeed.ShownDie> current = List.of();

    public DmDice() {
        this(System::currentTimeMillis);
        // The compiled physics is cached in the temp folder: the next start loads it in about a second.
        dmmt.app.dice.physics.TraySim.cacheCompiledCodeIn(
                java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "dmmt-dice-physics"));
    }

    DmDice(LongSupplier clockMs) {
        this(clockMs, null);
    }

    /** {@code local} null: the real physics; tests pass their own tray. */
    DmDice(LongSupplier clockMs, LocalDiceTray local) {
        this.clockMs = clockMs;
        this.local = local != null ? local : new LocalDiceTray(clockMs, feed::acceptLocalFrame);
    }

    /** Takes a message the host forwards: {@code diceThrow}, {@code diceFrames} or {@code diceTable}. Any thread. */
    public void accept(JsonNode message) {
        if (message == null) return;
        // Streamed frames are only a stand-in while the DM app's own physics is not running.
        if ("diceFrames".equals(message.path("type").asText()) && local.ready()) return;
        feed.accept(message);
        local.accept(message);
    }

    /**
     * Hosting started: the DM app simulates the dice itself from now on, unless the DM chose a player's stream
     * ({@link Tuning#ONLINE_DICE_SIMULATE}); the physics loads in the background, so it is ready when the first throws
     * come. Any thread.
     */
    public void prepare() {
        hosting = true;
        local.setRunning(simulates());
    }

    /** True while either view shows the dice. */
    public boolean wantsFrames() {
        return Tuning.ONLINE_DICE_DM_VIEW.get() || Tuning.ONLINE_DICE_PLAYER_SCREEN.get();
    }

    /**
     * True while the DM app's own tray should run: hosting, a view shows dice, and the DM chose to simulate in the DM app
     * (off: a player's browser streams the dice instead, at no CPU cost here).
     */
    private boolean simulates() {
        return hosting && wantsFrames() && Tuning.ONLINE_DICE_SIMULATE.get();
    }

    /**
     * True while the DM app simulates the dice itself (hosting, a view shows dice, the physics loaded): then it reports the
     * faces of the throws it settles ({@link #onThrowSettled}), so DM rolls are thrown even without a player. Any thread.
     */
    public boolean trayReady() {
        return local.ready();
    }

    /**
     * Hears the faces of every throw that stops in the DM app's own tray ({@code throwId}, faces in die order), on the tray
     * thread; the host settles DM rolls with them.
     */
    public void onThrowSettled(java.util.function.BiConsumer<String, List<Integer>> listener) {
        local.onSettled(listener == null ? null
                : r -> listener.accept(r.throwId(), java.util.Arrays.stream(r.values()).boxed().toList()));
    }

    /** True while a view shows the dice and the DM app cannot simulate them itself, so a player should stream them. */
    public boolean wantsStream() {
        return wantsFrames() && !local.ready();
    }

    /**
     * Calls {@code listener} on the JavaFX application thread with {@link #wantsStream()} now and whenever it changes
     * (checked once per frame).
     */
    public void onWantsStreamChanged(Consumer<Boolean> listener) {
        wantsStreamListener = listener == null ? wanted -> { } : listener;
        lastStream = null;
    }

    /** True while dice are shown or about to be (the frame loop keeps the animation rate). */
    public boolean active() {
        return !current.isEmpty() || feed.active(tickNow());
    }

    /** Advances to now: the dice to draw this frame and the sounds of the impacts just passed. */
    public void frame() {
        boolean wanted = wantsFrames();
        if (lastWanted == null || lastWanted != wanted) {
            lastWanted = wanted;
            if (!wanted) feed.clear();
        }
        // Checked every frame, so the settings apply live. A tray started later re-simulates the throws of the last
        // seconds, so turning a view or the simulation on mid-roll shows them; turned off, a player's stream takes over.
        local.setRunning(simulates());
        boolean stream = wantsStream();
        if (lastStream == null || lastStream != stream) {
            lastStream = stream;
            wantsStreamListener.accept(stream);
        }
        double renderTick = tickNow();
        List<DiceFeed.Impact> impacts = feed.takeImpacts(renderTick);
        current = wanted ? feed.frameAt(renderTick) : List.of();
        double volume = Tuning.ONLINE_DICE_VOLUME.get();
        if (wanted && volume > 0 && (!impacts.isEmpty() || !current.isEmpty())) {
            if (sounds == null) sounds = new DiceSounds();
            sounds.prepare();
            sounds.play(impacts, volume);
        }
    }

    /**
     * Draws this frame's dice on {@code layer} (the DM view when {@code dmView}, else the player screen), fitted to its
     * size; clears it once after the last dice went and leaves it alone while there are none.
     */
    public void draw(Canvas layer, boolean dmView) {
        draw(layer, dmView, 0);
    }

    /**
     * Like {@link #draw(Canvas, boolean)}, with the table fitted to the part of the layer left of {@code rightInset} pixels
     * (the DM view keeps the dice clear of the controls panel floating on its right).
     */
    public void draw(Canvas layer, boolean dmView, double rightInset) {
        if (layer == null) return;
        boolean enabled = dmView ? Tuning.ONLINE_DICE_DM_VIEW.get() : Tuning.ONLINE_DICE_PLAYER_SCREEN.get();
        List<DiceFeed.ShownDie> dice = enabled ? current : List.of();
        boolean drawn = Boolean.TRUE.equals(layer.getProperties().get(DRAWN));
        if (dice.isEmpty() && !drawn) return;
        GraphicsContext gc = layer.getGraphicsContext2D();
        gc.clearRect(0, 0, layer.getWidth(), layer.getHeight());
        layer.getProperties().put(DRAWN, !dice.isEmpty());
        if (dice.isEmpty()) return;
        double width = Math.max(0, layer.getWidth() - Math.max(0, rightInset));
        DiceRenderer.draw(gc, DiceProjection.project(dice, DiceProjection.Fit.of(width, layer.getHeight()), dmView));
    }

    /** A dice layer for a view: as large as the view, never taking the mouse. */
    public static Canvas newLayer() {
        Canvas layer = new Canvas(1280, 720);
        layer.setMouseTransparent(true);
        return layer;
    }

    /** The host tick the dice are drawn at: {@link DiceFeed#DELAY_TICKS} behind host time, fractional for smooth motion. */
    private double tickNow() {
        return clockMs.getAsLong() * (double) DiceTable.TICK_HZ / 1000.0 - DiceFeed.DELAY_TICKS;
    }

    /** For tests: the dice of the last frame. */
    List<DiceFeed.ShownDie> current() {
        return current;
    }
}
