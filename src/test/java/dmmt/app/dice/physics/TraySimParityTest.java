package dmmt.app.dice.physics;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The JVM dice sim must compute exactly what the browsers' sim computes. {@code dice/tray-reference.json} holds
 * scenarios run on the browsers' own sim ({@code web/src/dice3d}, written by
 * {@code tools/rapier-jvm-spike/record/reference.ts}): the throws, a hash of every frame (positions and rotations as
 * float32 bits, opacity, glow, impacts) and the results. This test replays each scenario on {@link TraySim} and
 * compares every frame and result. Regenerate the fixture whenever the browser sim or Rapier changes.
 */
class TraySimParityTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @TestFactory
    Stream<DynamicTest> matchesTheBrowserSimFrameByFrame() throws Exception {
        JsonNode fixture;
        try (InputStream in = TraySimParityTest.class.getResourceAsStream("/dice/tray-reference.json")) {
            fixture = JSON.readTree(in);
        }
        List<DynamicTest> tests = new ArrayList<>();
        // Every scenario on both engines: Chicory runs everywhere; Wasmtime where its native library is available
        // (the Windows build), skipped elsewhere.
        for (String engine : List.of("chicory", "wasmtime")) {
            for (JsonNode scenario : fixture.get("scenarios")) {
                tests.add(DynamicTest.dynamicTest(engine + ": " + scenario.get("name").asText(), () -> {
                    if (engine.equals("wasmtime")) {
                        org.junit.jupiter.api.Assumptions.assumeTrue(RapierModule.wasmtimeAvailable(),
                                "Wasmtime is not available on this platform");
                    }
                    runScenario(scenario, engine);
                }));
            }
        }
        return tests.stream();
    }

    private static void runScenario(JsonNode s, String engine) throws Exception {
        long from = s.get("from").asLong(), to = s.get("to").asLong(), chunk = s.get("chunk").asLong();
        List<String> results = new ArrayList<>();
        long[] loopTick = {from};
        List<String> hashes = new ArrayList<>();
        try (TraySim sim = new TraySim(engine)) {
            assertEquals(engine, sim.engine());
            sim.onSettled(r -> results.add(r.throwId() + "=" + Arrays.toString(r.values()) + "@" + r.settledTick() + "/" + loopTick[0]));
            for (long tick = from; tick < to; ) {
                long target = Math.min(to, tick + chunk);
                for (JsonNode e : s.get("events")) {
                    long at = e.get("at").asLong();
                    if (at < tick || at >= target) continue;
                    if (e.has("add")) sim.addThrow(toThrow(e.get("add")));
                    if (e.has("remove")) sim.removeThrow(e.get("remove").asText());
                }
                sim.advanceTo(target, Long.MAX_VALUE);
                loopTick[0] = target;
                String text = frameText(target, sim.frame(), sim.takeImpacts());
                String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8))).substring(0, 16);
                int index = hashes.size();
                hashes.add(hash);
                String expected = s.get("hashes").get(index).asText();
                if (!expected.equals(hash)) {
                    throw new AssertionError("frame " + index + " (tick " + target + ") differs from the browser sim; JVM frame:\n"
                        + s.get("name").asText() + " " + text);
                }
                tick = target;
            }
        }
        List<String> expected = new ArrayList<>();
        for (JsonNode r : s.get("results")) {
            int[] values = new int[r.get("values").size()];
            for (int i = 0; i < values.length; i++) values[i] = r.get("values").get(i).asInt();
            expected.add(r.get("throwId").asText() + "=" + Arrays.toString(values) + "@" + r.get("settledTick").asLong() + "/"
                + r.get("at").asLong());
        }
        assertEquals(expected, results);
    }

    private static TraySim.Throw toThrow(JsonNode t) {
        List<TraySim.Die> dice = new ArrayList<>();
        for (JsonNode d : t.get("dice")) {
            JsonNode st = d.get("start");
            dice.add(new TraySim.Die(d.get("sides").asInt(), d.get("role").asText(), d.get("design").get("finish").asText(),
                d.path("hidden").asBoolean(false), doubles(st.get("p")), doubles(st.get("q")), doubles(st.get("v")),
                doubles(st.get("w"))));
        }
        return new TraySim.Throw(t.get("throwId").asText(), t.get("seq").asLong(), t.get("startTick").asLong(), dice);
    }

    private static double[] doubles(JsonNode a) {
        double[] out = new double[a.size()];
        for (int i = 0; i < out.length; i++) out[i] = a.get(i).asDouble();
        return out;
    }

    /** The canonical frame text, exactly as {@code frameText} in reference.ts builds it. */
    static String frameText(long tick, List<TraySim.FrameDie> dice, List<TraySim.Impact> impacts) {
        List<String> parts = new ArrayList<>();
        parts.add("t" + tick);
        for (TraySim.FrameDie d : dice) {
            List<String> f = new ArrayList<>(List.of(d.key(), String.valueOf(d.die().sides()), d.die().hidden() ? "1" : "0"));
            for (double v : d.position()) f.add(fhex(v));
            for (double v : d.rotation()) f.add(fhex(v));
            f.add(Long.toHexString(Double.doubleToRawLongBits(d.opacity())));
            f.add(d.glow() == null ? "-" : d.glow().color() + "/" + (d.glow().crit() ? 1 : 0) + "/" + d.glow().age());
            parts.add(String.join(",", f));
        }
        for (TraySim.Impact i : impacts) {
            parts.add(String.join(",", "i", String.valueOf(i.tick()), i.kind(), String.valueOf(i.sides()),
                new BigDecimal(i.strength()).setScale(6, RoundingMode.HALF_UP).toPlainString(),
                Long.toHexString(Double.doubleToRawLongBits(i.x()))));
        }
        return String.join(";", parts);
    }

    private static String fhex(double v) {
        float f = (float) v;
        if (f != v) throw new AssertionError("not a float32: " + v);
        return Integer.toHexString(Float.floatToRawIntBits(f));
    }
}
