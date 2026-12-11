package dmmt.app.dice;

import dmmt.model.Tuning;
import dmmt.testkit.Fx;
import javafx.scene.SnapshotParameters;
import javafx.scene.canvas.Canvas;
import javafx.scene.image.PixelReader;
import javafx.scene.image.WritableImage;
import javafx.scene.paint.Color;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static dmmt.app.dice.DiceFeedTest.diceThrow;
import static dmmt.app.dice.DiceFeedTest.die;
import static dmmt.app.dice.DiceFeedTest.frame;
import static dmmt.app.dice.DiceFeedTest.frames;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DmDiceTest {
    /** Host time in ms at which the render tick is 1000. */
    private static final long AT_TICK_1000 = (1000 + DiceFeed.DELAY_TICKS) * 1000L / 120;

    @BeforeAll
    static void startFx() throws Exception {
        Fx.start();
    }

    @AfterEach
    void resetSettings() {
        Tuning.reset();
    }

    private static DmDice dice(AtomicLong clock) {
        // Silent: no sound clips are prepared in tests.
        Tuning.apply(key -> key.equals("online.dice.volume") ? "0" : null);
        DmDice dice = new DmDice(clock::get);
        dice.accept(diceThrow("a", 1000));
        dice.accept(frames(frame(1000, die("a:0", 0, 1, 0, 1) + "," + die("a:1", 4, 0.72, 2, 1), "")));
        return dice;
    }

    @Test
    void replaysDelayedBehindHostTimeAndReportsWhetherAStreamIsWanted() {
        AtomicLong clock = new AtomicLong(AT_TICK_1000 - 100);
        DmDice dice = dice(clock);
        List<Boolean> wanted = new ArrayList<>();
        dice.onWantsStreamChanged(wanted::add);
        dice.frame();
        assertTrue(dice.current().isEmpty(), "the frame lies ahead of the render tick");
        assertTrue(dice.active(), "a throw just arrived");
        clock.set(AT_TICK_1000 + 1);
        dice.frame();
        assertEquals(2, dice.current().size());
        assertEquals(List.of(true), wanted);

        Tuning.apply(key -> key.startsWith("online.dice.show") ? "false" : key.equals("online.dice.volume") ? "0" : null);
        dice.frame();
        assertEquals(List.of(true, false), wanted);
        assertTrue(dice.current().isEmpty(), "nobody shows the dice");
        assertFalse(dice.wantsFrames());
    }

    @Test
    void drawsTheDiceOnTheLayersAndClearsThemOnceTheyLeave() throws Exception {
        AtomicLong clock = new AtomicLong(AT_TICK_1000 + 1);
        DmDice dice = dice(clock);
        Fx.run(() -> {
            Canvas dm = new Canvas(260, 150), players = new Canvas(260, 150);
            dice.frame();
            dice.draw(dm, true);
            dice.draw(players, false);
            // The secret die a:1 at (4, 2): body on both, the gold ring only on the DM view.
            assertTrue(opaque(snapshot(dm), 130, 75), "the d20 in the middle is drawn");
            assertTrue(opaque(snapshot(dm), 170, 95), "the secret d6");
            assertTrue(goldRing(snapshot(dm)), "the DM sees the secret die's ring");
            assertFalse(goldRing(snapshot(players)), "the player screen shows no ring");

            dice.accept(frames(frame(1004, "", "")));
            clock.set(AT_TICK_1000 + 10 * 1000 / 120);
            dice.frame();
            dice.draw(dm, true);
            assertFalse(opaque(snapshot(dm), 130, 75), "cleared after the dice left");
        });
    }

    @Test
    void keepsTheTableLeftOfARightInset() throws Exception {
        AtomicLong clock = new AtomicLong(AT_TICK_1000 + 1);
        DmDice dice = dice(clock);
        Fx.run(() -> {
            Canvas dm = new Canvas(260, 150);
            dice.frame();
            // The controls panel covers the right 100 px: the table fits the 160 px left of it, centred at x 80.
            dice.draw(dm, true, 100);
            assertTrue(opaque(snapshot(dm), 80, 75), "the middle die moved to the centre of the free part");
            assertFalse(opaque(snapshot(dm), 130, 75), "nothing where the full-width table had its centre");
            for (int x = 161; x < 260; x += 3)
                for (int y = 0; y < 150; y += 3) assertFalse(opaque(snapshot(dm), x, y), "nothing under the panel at " + x + "," + y);
        });
    }

    private static WritableImage snapshot(Canvas canvas) {
        SnapshotParameters parameters = new SnapshotParameters();
        parameters.setFill(Color.TRANSPARENT);
        return canvas.snapshot(parameters, null);
    }

    private static boolean opaque(WritableImage image, int x, int y) {
        return image.getPixelReader().getColor(x, y).getOpacity() > 0.9;
    }

    /** Gold pixels on the ring around the secret die (centre 170, 95, radius 15.5). */
    private static boolean goldRing(WritableImage image) {
        PixelReader pixels = image.getPixelReader();
        for (int angle = 0; angle < 360; angle += 5) {
            int x = (int) Math.round(170 + 15.5 * Math.cos(Math.toRadians(angle)));
            int y = (int) Math.round(95 + 15.5 * Math.sin(Math.toRadians(angle)));
            Color c = pixels.getColor(x, y);
            if (c.getOpacity() > 0.3 && c.getRed() > 0.7 && c.getGreen() > 0.5 && c.getBlue() < 0.45) return true;
        }
        return false;
    }
}
