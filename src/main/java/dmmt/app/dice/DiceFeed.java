package dmmt.app.dice;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.app.dice.physics.TraySim;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * The dice the DM app replays: the throws the host announced ({@code diceThrow}) and their motion, one frame per tick from
 * the DM app's own physics ({@link #acceptLocalFrame}, {@link LocalDiceTray}) or, while that is not running, the frames
 * one player's tray streams ({@code diceFrames}, forwarded by the host). {@link #accept} is called on host threads; {@link #frameAt} and
 * {@link #takeImpacts} on the JavaFX thread; every method is synchronized.
 *
 * <p>Playback (the contract in docs/ONLINE_PLAY.md, "Physical dice"): the dice are drawn {@link #DELAY_TICKS} behind host
 * time; position is interpolated linearly and rotation by nlerp between the two frames around the render tick; the last
 * frame is held while newer ones are missing (at most {@link #STALE_TICKS}); a die missing from the latest frame at or
 * before the render tick is gone. Impacts play once their frame's tick has passed.
 */
public final class DiceFeed {
    /** How far behind host time the dice are drawn (400 ms: a hidden streamer's 250 ms bursts and the network). */
    public static final int DELAY_TICKS = 48;
    /** A held frame older than this (no frames came for 5 s: the stream broke off) is dropped. */
    static final int STALE_TICKS = 5 * 120;
    /** Impacts older than this when their frame is passed (frames that came late) are not played. */
    static final int MAX_IMPACT_AGE_TICKS = 36;
    /** Throws are forgotten this long after their start (a throw ends after at most 9 s, then holds and fades). */
    static final int THROW_KEEP_TICKS = 40 * 120;
    /** A throw that arrived counts as activity for this long, so the frame loop is fast before its first frames. */
    static final int THROW_ACTIVE_TICKS = 3 * 120;
    private static final int MAX_FRAMES = 2000;
    private static final int MAX_THROWS = 200;

    /**
     * How one die of a throw looks: size, role, design (with its number font, null for the default), whether its
     * number is hidden from some player and, on a dice preset's die, the texts it prints on its sides instead of the numbers
     * ({@code faces}, null otherwise).
     */
    public record ThrowDie(int sides, String role, String body, String ink, String finish, String edge, String font, boolean hidden,
                           List<String> faces) {
        /** A die printing its numbers. */
        public ThrowDie(int sides, String role, String body, String ink, String finish, String edge, String font, boolean hidden) {
            this(sides, role, body, ink, finish, edge, font, hidden, null);
        }

        /** A die in the default number font. */
        public ThrowDie(int sides, String role, String body, String ink, String finish, String edge, boolean hidden) {
            this(sides, role, body, ink, finish, edge, null, hidden);
        }
    }

    /**
     * A die to draw now: its throw definition, position, rotation {@code [x, y, z, w]}, opacity, and its duality glow
     * ({@link #GLOW_GOLD}, {@link #GLOW_PURPLE}, {@link #GLOW_CRIT}, 0 for none) with the ticks since it began.
     */
    public record ShownDie(String key, ThrowDie die, double[] pos, double[] q, double opacity, int glow, double glowAge) {
        public ShownDie(String key, ThrowDie die, double[] pos, double[] q, double opacity) {
            this(key, die, pos, q, opacity, 0, 0);
        }
    }

    /** The glow codes of a streamed die (the tenth entry, {@code STREAM_GLOW} in {@code web/src/dice3d/frame-stream.ts}). */
    public static final int GLOW_GOLD = 1, GLOW_PURPLE = 2, GLOW_CRIT = 3;

    /** One impact of a frame: kind ({@code floor}, {@code wall}, {@code die}), strength 0..1, size, finish, x -1..1. */
    public record Impact(long tick, String kind, double strength, int sides, String finish, double x) {
    }

    private record FrameDie(double[] pos, double[] q, double opacity, int glow) {
    }

    private record Frame(long tick, Map<String, FrameDie> dice, List<Impact> impacts) {
    }

    private record Throw(long startTick, List<ThrowDie> dice) {
    }

    private final Map<String, Throw> throwsById = new LinkedHashMap<>();
    private final NavigableMap<Long, Frame> frames = new TreeMap<>();
    /** The first frame tick each die glowed at: its glow's age counts from there (the throw stopped then). */
    private final Map<String, Long> glowSince = new HashMap<>();
    private long lastThrowTick = Long.MIN_VALUE;
    private long impactsPlayedTo = Long.MIN_VALUE;

    /** Takes one message the host forwards: {@code diceThrow}, {@code diceFrames} or {@code diceTable}. */
    public synchronized void accept(JsonNode message) {
        if (message == null) return;
        switch (message.path("type").asText("")) {
            case "diceThrow" -> acceptThrow(message);
            case "diceFrames" -> acceptFrames(message);
            case "diceTable" -> {
                if (!message.path("enabled").asBoolean(true)) clear();
            }
            default -> {
            }
        }
    }

    /** Forgets every throw and frame (the table was turned off, or nobody shows the dice). */
    public synchronized void clear() {
        throwsById.clear();
        frames.clear();
        glowSince.clear();
        lastThrowTick = Long.MIN_VALUE;
    }

    /**
     * A dice preset die's side texts ({@code faces} of a thrown die: one non-empty text of up to 64 characters per side), or
     * null when it has none or they are malformed.
     */
    static List<String> sideTexts(JsonNode faces, int sides) {
        if (!faces.isArray() || faces.size() != sides) return null;
        List<String> out = new ArrayList<>();
        for (JsonNode face : faces) {
            String text = face.isTextual() ? face.asText() : "";
            if (text.isEmpty() || text.length() > 64) return null;
            out.add(text);
        }
        return List.copyOf(out);
    }

    private void acceptThrow(JsonNode message) {
        String id = message.path("throwId").asText("");
        JsonNode dice = message.path("dice");
        if (id.isEmpty() || !dice.isArray()) return;
        List<ThrowDie> list = new ArrayList<>();
        for (JsonNode die : dice) {
            JsonNode design = die.path("design");
            String edge = design.path("edge").isTextual() ? design.path("edge").asText() : null;
            String font = DiceFonts.known(design.path("font").asText("")) ? design.path("font").asText() : null;
            list.add(new ThrowDie(die.path("sides").asInt(), die.path("role").asText("other"),
                    colour(design.path("body").asText(""), "#cccccc"), colour(design.path("ink").asText(""), "#111111"),
                    design.path("finish").asText("matte"), edge == null ? null : colour(edge, null), font,
                    die.path("hidden").asBoolean(false), sideTexts(die.path("faces"), die.path("sides").asInt())));
        }
        long start = message.path("startTick").asLong(0);
        throwsById.remove(id);
        throwsById.put(id, new Throw(start, List.copyOf(list)));
        while (throwsById.size() > MAX_THROWS) throwsById.remove(throwsById.keySet().iterator().next());
        lastThrowTick = Math.max(lastThrowTick, start);
    }

    private static String colour(String value, String fallback) {
        return value != null && value.matches("#[0-9a-fA-F]{6}") ? value : fallback;
    }

    private void acceptFrames(JsonNode message) {
        for (JsonNode frame : message.path("frames")) {
            if (!frame.path("t").canConvertToLong()) continue;
            long tick = frame.path("t").asLong();
            Map<String, FrameDie> dice = new LinkedHashMap<>();
            for (JsonNode d : frame.path("d")) {
                if (!d.isArray() || d.size() < 9) continue;
                double[] values = new double[8];
                boolean finite = true;
                for (int i = 0; i < 8; i++) {
                    values[i] = d.get(i + 1).asDouble(Double.NaN);
                    finite &= Double.isFinite(values[i]);
                }
                if (!finite) continue;
                int glow = d.size() > 9 ? d.get(9).asInt(0) : 0;
                if (glow < GLOW_GOLD || glow > GLOW_CRIT) glow = 0;
                if (glow != 0) glowSince.merge(d.get(0).asText(), tick, Math::min);
                dice.put(d.get(0).asText(), new FrameDie(new double[]{values[0], values[1], values[2]},
                        new double[]{values[3], values[4], values[5], values[6]}, Math.clamp(values[7], 0, 1), glow));
            }
            List<Impact> impacts = new ArrayList<>();
            for (JsonNode i : frame.path("i")) {
                if (!i.isArray() || i.size() < 5) continue;
                double strength = i.get(1).asDouble(Double.NaN), x = i.get(4).asDouble(Double.NaN);
                if (!Double.isFinite(strength) || !Double.isFinite(x)) continue;
                impacts.add(new Impact(tick, i.get(0).asText(), Math.clamp(strength, 0, 1), i.get(2).asInt(),
                        i.get(3).asText("matte"), Math.clamp(x, -1, 1)));
            }
            frames.put(tick, new Frame(tick, dice, List.copyOf(impacts)));
        }
        while (frames.size() > MAX_FRAMES) frames.pollFirstEntry();
    }

    /**
     * Takes one tick the DM app simulated itself ({@link LocalDiceTray}): the dice at {@code tick} and the impacts heard
     * since the tick before, kept like a streamed frame.
     */
    public synchronized void acceptLocalFrame(long tick, List<TraySim.FrameDie> dice, List<TraySim.Impact> impacts) {
        Map<String, FrameDie> shown = new LinkedHashMap<>();
        for (TraySim.FrameDie d : dice) {
            int glow = d.glow() == null ? 0 : d.glow().crit() ? GLOW_CRIT : "purple".equals(d.glow().color()) ? GLOW_PURPLE : GLOW_GOLD;
            if (glow != 0) glowSince.merge(d.key(), tick, Math::min);
            shown.put(d.key(), new FrameDie(d.position().clone(), d.rotation().clone(), Math.clamp(d.opacity(), 0, 1), glow));
        }
        List<Impact> heard = new ArrayList<>();
        for (TraySim.Impact i : impacts) {
            heard.add(new Impact(tick, i.kind(), Math.clamp(i.strength(), 0, 1), i.sides(), i.finish(), Math.clamp(i.x(), -1, 1)));
        }
        frames.put(tick, new Frame(tick, shown, List.copyOf(heard)));
        while (frames.size() > MAX_FRAMES) frames.pollFirstEntry();
    }

    /**
     * The dice at {@code renderTick} (fractional host ticks); also drops frames and throws that can no longer be shown.
     * Dice of unknown throws or sizes are left out.
     */
    public synchronized List<ShownDie> frameAt(double renderTick) {
        prune(renderTick);
        Map.Entry<Long, Frame> before = frames.floorEntry((long) Math.floor(renderTick));
        if (before == null) return List.of();
        Frame a = before.getValue();
        Map.Entry<Long, Frame> afterEntry = frames.higherEntry(a.tick());
        Frame b = afterEntry == null ? a : afterEntry.getValue();
        double k = b == a ? 0 : Math.clamp((renderTick - a.tick()) / (double) (b.tick() - a.tick()), 0, 1);
        List<ShownDie> shown = new ArrayList<>();
        for (Map.Entry<String, FrameDie> entry : a.dice().entrySet()) {
            ThrowDie die = die(entry.getKey());
            if (die == null) continue;
            FrameDie da = entry.getValue();
            FrameDie db = b.dice().getOrDefault(entry.getKey(), da);
            double[] pos = new double[3];
            for (int i = 0; i < 3; i++) pos[i] = da.pos()[i] * (1 - k) + db.pos()[i] * k;
            Long since = da.glow() == 0 ? null : glowSince.get(entry.getKey());
            shown.add(new ShownDie(entry.getKey(), die, pos, nlerp(da.q(), db.q(), k),
                    da.opacity() * (1 - k) + db.opacity() * k, since == null ? 0 : da.glow(),
                    since == null ? 0 : Math.max(0, renderTick - since)));
        }
        return shown;
    }

    /** The impacts of the frames passed since the last call, strongest per frame, kind and size; late ones are skipped. */
    public synchronized List<Impact> takeImpacts(double renderTick) {
        long now = (long) Math.floor(renderTick);
        if (impactsPlayedTo == Long.MIN_VALUE) impactsPlayedTo = now - 1;
        if (now <= impactsPlayedTo) return List.of();
        Map<String, Impact> best = new LinkedHashMap<>();
        for (Frame frame : frames.subMap(impactsPlayedTo, false, now, true).values()) {
            if (now - frame.tick() > MAX_IMPACT_AGE_TICKS) continue;
            for (Impact impact : frame.impacts()) {
                if (impact.strength() <= 0) continue;
                String key = frame.tick() + ":" + impact.kind() + ":" + impact.sides();
                Impact before = best.get(key);
                if (before == null || impact.strength() > before.strength()) best.put(key, impact);
            }
        }
        impactsPlayedTo = now;
        return List.copyOf(best.values());
    }

    /** True while dice are shown or a throw just started (the frame loop keeps the animation rate). */
    public synchronized boolean active(double renderTick) {
        if (lastThrowTick != Long.MIN_VALUE && renderTick - lastThrowTick < THROW_ACTIVE_TICKS
                && renderTick - lastThrowTick > -THROW_ACTIVE_TICKS) return true;
        if (frames.isEmpty()) return false;
        Frame latest = frames.lastEntry().getValue();
        return !latest.dice().isEmpty() || latest.tick() > renderTick;
    }

    private ThrowDie die(String key) {
        int colon = key.lastIndexOf(':');
        if (colon <= 0) return null;
        Throw t = throwsById.get(key.substring(0, colon));
        if (t == null) return null;
        try {
            int index = Integer.parseInt(key.substring(colon + 1));
            if (index < 0 || index >= t.dice().size()) return null;
            ThrowDie die = t.dice().get(index);
            return DieGeometry.supported(die.sides()) ? die : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Keeps the latest frame at or before the render tick and everything after it; drops a stale held frame. */
    private void prune(double renderTick) {
        Long current = frames.floorKey((long) Math.floor(renderTick));
        if (current != null) {
            // Older frames go once their impacts were taken (or are too old to be played anyway).
            frames.headMap(current, false).keySet().removeIf(tick -> tick <= impactsPlayedTo
                    || current - tick > MAX_IMPACT_AGE_TICKS);
            if (frames.higherKey(current) == null && renderTick - current > STALE_TICKS) frames.clear();
        }
        for (Iterator<Map.Entry<String, Throw>> it = throwsById.entrySet().iterator(); it.hasNext(); ) {
            if (renderTick - it.next().getValue().startTick() > THROW_KEEP_TICKS) it.remove();
        }
        glowSince.values().removeIf(tick -> renderTick - tick > THROW_KEEP_TICKS);
    }

    /** Normalized linear interpolation of two unit quaternions along the shorter way. */
    static double[] nlerp(double[] a, double[] b, double k) {
        double sign = a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3] < 0 ? -1 : 1;
        double[] q = new double[4];
        double len = 0;
        for (int i = 0; i < 4; i++) {
            q[i] = a[i] * (1 - k) + b[i] * sign * k;
            len += q[i] * q[i];
        }
        len = Math.sqrt(len);
        if (len < 1e-9) return new double[]{0, 0, 0, 1};
        for (int i = 0; i < 4; i++) q[i] /= len;
        return q;
    }

    /** For tests: the ticks of the frames kept. */
    synchronized List<Long> frameTicks() {
        return List.copyOf(frames.keySet());
    }

    /** For tests: the number of throws known. */
    synchronized int throwCount() {
        return throwsById.size();
    }
}
