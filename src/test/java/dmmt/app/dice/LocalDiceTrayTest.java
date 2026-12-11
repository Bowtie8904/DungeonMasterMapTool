package dmmt.app.dice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.app.dice.physics.TraySim;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The DM app's own tray: throws arrive as {@code diceThrow} messages (here the throws of the parity fixture, which have
 * that shape) and come out as one frame per tick, identical to the browsers' sim. Runners are stepped directly with
 * chosen host ticks; no thread or clock is involved.
 */
class LocalDiceTrayTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static JsonNode scenario;

    @BeforeAll
    static void loadFixture() throws Exception {
        try (InputStream in = LocalDiceTrayTest.class.getResourceAsStream("/dice/tray-reference.json")) {
            for (JsonNode s : JSON.readTree(in).get("scenarios")) {
                if (s.get("name").asText().equals("late-throw-rewind")) scenario = s;
            }
        }
        assertNotNull(scenario);
    }

    /** The scenario's throws as the host relays them. */
    private static List<JsonNode> throwMessages() {
        List<JsonNode> out = new ArrayList<>();
        for (JsonNode e : scenario.get("events")) {
            ObjectNode m = ((ObjectNode) e.get("add")).deepCopy();
            m.put("type", "diceThrow");
            out.add(m);
        }
        return out;
    }

    /** Frames by tick: dice keys with their position and rotation float bits. */
    private static final class Recorder implements LocalDiceTray.FrameSink {
        final TreeMap<Long, String> frames = new TreeMap<>();
        final List<Long> order = new ArrayList<>();

        @Override
        public void frame(long tick, List<TraySim.FrameDie> dice, List<TraySim.Impact> impacts) {
            order.add(tick);
            frames.put(tick, text(dice));
        }
    }

    private static String text(List<TraySim.FrameDie> dice) {
        StringBuilder sb = new StringBuilder();
        for (TraySim.FrameDie d : dice) {
            sb.append(d.key()).append(Arrays.toString(d.position())).append(Arrays.toString(d.rotation())).append(';');
        }
        return sb.toString();
    }

    /** Steps a runner like the tray thread does, at host ticks {@code from}..{@code to} in steps of {@code every}. */
    private static void run(LocalDiceTray.Runner runner, long from, long to, long every) {
        for (long now = from; now <= to; now += every) {
            while (runner.step(now) == 0) {
                // a step that could not catch up in one call goes on at once, as on the thread
            }
        }
    }

    @Test
    void simulatesEveryTickLikeTheBrowsersSim() {
        Recorder rec = new Recorder();
        LocalDiceTray tray = new LocalDiceTray(() -> 0, rec);
        List<String> settled = new ArrayList<>();
        tray.onSettled(r -> settled.add(r.throwId() + "=" + Arrays.toString(r.values())));
        // The first two throws arrive before their start; the third (start 1030) arrives at tick 1060, late.
        List<JsonNode> messages = throwMessages();
        tray.accept(messages.get(0));
        tray.accept(messages.get(1));
        LocalDiceTray.Runner runner = tray.newRunner();
        assertTrue(runner.load());
        assertTrue(tray.ready());
        run(runner, 990, 1059, 3);
        tray.accept(messages.get(2));
        run(runner, 1060, 2800, 5);

        // Ticks come in order, without gaps, from the first throw's start until the tray emptied.
        assertEquals(1001L, rec.order.get(0));
        for (int i = 1; i < rec.order.size(); i++) assertEquals(rec.order.get(i - 1) + 1, rec.order.get(i));
        assertEquals("", rec.frames.lastEntry().getValue(), "the last frame has no dice: the tray emptied");
        // The faces it reports for the host are the ones the browsers settled on.
        List<String> expected = new ArrayList<>();
        for (JsonNode r : scenario.get("results")) {
            int[] values = new int[r.get("values").size()];
            for (int i = 0; i < values.length; i++) values[i] = r.get("values").get(i).asInt();
            expected.add(r.get("throwId").asText() + "=" + Arrays.toString(values));
        }
        assertEquals(expected, settled);

        // The same throws fed straight to the sim give the same dice at every tick after the late throw was fitted in.
        try (TraySim direct = new TraySim()) {
            for (JsonNode m : messages) direct.addThrow(LocalDiceTray.parseThrow(m));
            for (long t = 1061; t <= rec.frames.lastKey(); t += 7) {
                direct.advanceTo(t, Long.MAX_VALUE);
                assertEquals(text(direct.frame()), rec.frames.get(t), "tick " + t);
            }
        }
        runner.close();
    }

    @Test
    void aTrayStartedMidRollCatchesUpToTheSameDice() {
        Recorder first = new Recorder(), second = new Recorder();
        LocalDiceTray one = new LocalDiceTray(() -> 0, first), two = new LocalDiceTray(() -> 0, second);
        for (JsonNode m : throwMessages()) {
            one.accept(m);
            two.accept(m);
        }
        LocalDiceTray.Runner a = one.newRunner();
        assertTrue(a.load());
        run(a, 1000, 1400, 4);
        // The second tray only starts at tick 1300 (the DM turned the view on), with every throw kept.
        LocalDiceTray.Runner b = two.newRunner();
        assertTrue(b.load());
        run(b, 1300, 1400, 4);
        assertFalse(second.frames.isEmpty());
        for (long t = 1300; t <= 1400; t++) assertEquals(first.frames.get(t), second.frames.get(t), "tick " + t);
        a.close();
        b.close();
    }

    @Test
    void turningTheTableOffEmptiesTheTrayAndForgetsItsThrows() {
        Recorder rec = new Recorder();
        LocalDiceTray tray = new LocalDiceTray(() -> 0, rec);
        tray.accept(throwMessages().get(0));
        LocalDiceTray.Runner runner = tray.newRunner();
        assertTrue(runner.load());
        run(runner, 1000, 1100, 4);
        assertFalse(rec.frames.get(1100L).isEmpty(), "dice roll at tick 1100");

        tray.accept(JSON.createObjectNode().put("type", "diceTable").put("enabled", false));
        runner.step(1104);
        assertEquals("", rec.frames.get(1104L), "an empty frame clears the view");
        assertTrue(runner.step(1200) > 0, "nothing left to simulate");
        assertEquals(1104L, rec.frames.lastKey());
        // Restarted (the DM turned a view off and on), the tray has no throws left to replay.
        LocalDiceTray.Runner again = tray.newRunner();
        assertTrue(again.load());
        assertTrue(again.step(1300) > 0);
        assertEquals(1104L, rec.frames.lastKey());
        runner.close();
        again.close();
    }

    @Test
    void ignoresMalformedThrows() {
        ObjectNode m = (ObjectNode) throwMessages().get(0);
        assertNotNull(LocalDiceTray.parseThrow(m));
        ObjectNode badSides = m.deepCopy();
        ((ObjectNode) badSides.get("dice").get(0)).put("sides", 7);
        assertEquals(null, LocalDiceTray.parseThrow(badSides));
        ObjectNode badStart = m.deepCopy();
        ((ObjectNode) badStart.get("dice").get(0).get("start")).putArray("q").add(1).add(0);
        assertEquals(null, LocalDiceTray.parseThrow(badStart));
        ObjectNode noTick = m.deepCopy();
        noTick.remove("startTick");
        assertEquals(null, LocalDiceTray.parseThrow(noTick));
    }

    @Test
    void theDmAppDrawsAThrowItSimulatedOnItsOwnThread() throws Exception {
        // Real time: the tray thread loads the physics, the throw starts 50 ticks from now, and the DM view draws it
        // DiceFeed.DELAY_TICKS behind host time.
        dmmt.model.Tuning.apply(key -> key.equals("online.dice.volume") ? "0" : null);
        try {
            DmDice dice = new DmDice();
            dice.prepare();
            long deadline = System.currentTimeMillis() + 60_000;
            while (dice.wantsStream() && System.currentTimeMillis() < deadline) Thread.sleep(50);
            assertFalse(dice.wantsStream(), "the physics loaded");
            ObjectNode m = (ObjectNode) throwMessages().get(0);
            long start = dmmt.online.dice.DiceTable.tickAt(System.currentTimeMillis()) + 50;
            m.put("startTick", start).put("throwId", "live");
            dice.accept(m);
            int mostDice = 0;
            long until = System.currentTimeMillis() + 4_000;
            while (System.currentTimeMillis() < until) {
                dice.frame();
                mostDice = Math.max(mostDice, dice.current().size());
                Thread.sleep(16);
            }
            assertEquals(3, mostDice, "the throw's three dice were drawn");
            dice.onWantsStreamChanged(null);
        } finally {
            dmmt.model.Tuning.reset();
        }
    }

    @Test
    void theDmChoosesBetweenTheOwnSimulationAndAPlayersStreamLive() throws Exception {
        java.util.concurrent.atomic.AtomicBoolean simulate = new java.util.concurrent.atomic.AtomicBoolean(false);
        dmmt.model.Tuning.apply(key -> key.equals("online.dice.volume") ? "0"
                : key.equals("online.dice.simulateInDmApp") ? String.valueOf(simulate.get()) : null);
        try {
            LocalDiceTray tray = new LocalDiceTray(System::currentTimeMillis, (tick, dice, impacts) -> { });
            DmDice dice = new DmDice(System::currentTimeMillis, tray);
            dice.prepare();
            dice.frame();
            assertEquals(LocalDiceTray.State.OFF, tray.state(), "streaming chosen: no physics runs in the DM app");
            assertTrue(dice.wantsStream());
            assertFalse(dice.trayReady(), "DM rolls wait for a player's browser");

            simulate.set(true);
            dmmt.model.Tuning.apply(key -> key.equals("online.dice.volume") ? "0"
                    : key.equals("online.dice.simulateInDmApp") ? String.valueOf(simulate.get()) : null);
            dice.frame();
            long deadline = System.currentTimeMillis() + 60_000;
            while (!tray.ready() && System.currentTimeMillis() < deadline) Thread.sleep(20);
            assertTrue(tray.ready(), "turned on mid-session, the physics loads");
            assertFalse(dice.wantsStream());

            simulate.set(false);
            dmmt.model.Tuning.apply(key -> key.equals("online.dice.volume") ? "0"
                    : key.equals("online.dice.simulateInDmApp") ? String.valueOf(simulate.get()) : null);
            dice.frame();
            assertEquals(LocalDiceTray.State.OFF, tray.state(), "turned off, the tray stops at once");
            assertTrue(dice.wantsStream(), "a player's stream takes over");
        } finally {
            dmmt.model.Tuning.reset();
        }
    }

    @Test
    void theDmAppStopsAskingForAStreamOnceItsOwnPhysicsRuns() {
        LocalDiceTray tray = new LocalDiceTray(() -> 0, (tick, dice, impacts) -> { });
        DmDice dice = new DmDice(() -> 0, tray);
        assertTrue(dice.wantsStream(), "no own physics yet: a player streams");
        LocalDiceTray.Runner runner = tray.newRunner();
        assertTrue(runner.load());
        assertFalse(dice.wantsStream());
        // Streamed frames are ignored now (they would mix with the DM app's own).
        dice.accept(DiceFeedTest.frames(DiceFeedTest.frame(1000, DiceFeedTest.die("a:0", 0, 1, 0, 1), "")));
        assertFalse(dice.active(), "the streamed frame was not taken");
        runner.close();
    }
}
