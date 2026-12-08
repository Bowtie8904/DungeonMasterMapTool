package dmmt.online.dice;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The physical throws the host is waiting on, and which reported faces settle each one. A throw completes exactly once:
 * <ul>
 *     <li>with the roller's own report (the roller must never see a card that disagrees with their dice);</li>
 *     <li>when the roller's connection is gone: with the first report another client sent (stored until then), or the
 *     next one that arrives;</li>
 *     <li>for a throw without a roller connection (a DM roll): with the first report of any client;</li>
 *     <li>{@link #TIMEOUT_MS} after its start without a usable report: with no faces ({@code null}), so the host rolls.</li>
 * </ul>
 * A finished throw is kept for {@link #RECENT_MS} so a client that (re)connects meanwhile still gets it.
 *
 * <p>Not thread-safe: the caller holds its lock. Completions run inside the call that settles the throw.
 *
 * @param <T> what the caller keeps with each throw (its message), returned by {@link #recent}
 */
public final class ThrowBook<T> {
    public static final long TIMEOUT_MS = 15_000;
    public static final long RECENT_MS = 4_000;

    /** What a report did. */
    public enum Report { COMPLETED, STORED, IGNORED }

    private static final class Entry<T> {
        final T payload;
        final List<Integer> sides;
        final String rollerSession;
        final long startMs;
        final Consumer<List<Integer>> completion;
        final Map<String, List<Integer>> fallbacks = new LinkedHashMap<>();
        boolean rollerGone;
        long finishedMs = -1;

        Entry(T payload, List<Integer> sides, String rollerSession, long startMs, Consumer<List<Integer>> completion) {
            this.payload = payload;
            this.sides = List.copyOf(sides);
            this.rollerSession = rollerSession;
            this.startMs = startMs;
            this.completion = completion;
        }
    }

    private final Map<String, Entry<T>> throwsById = new LinkedHashMap<>();

    /**
     * Waits on a throw. {@code rollerSession} is the connection whose report counts (null: the first report of anyone);
     * {@code startMs} the host time its dice start; {@code completion} gets the faces in {@code sides} order, or null
     * when the host has to roll.
     */
    public void add(String throwId, T payload, List<Integer> sides, String rollerSession, long startMs,
                    Consumer<List<Integer>> completion) {
        if (throwsById.containsKey(throwId)) throw new IllegalArgumentException("Duplicate throw " + throwId);
        throwsById.put(throwId, new Entry<>(payload, sides, rollerSession, startMs, completion));
    }

    /**
     * A client's faces for a throw. Faces of an unknown or finished throw are ignored; invalid faces (a wrong count, a
     * value outside its die) are refused with {@link IllegalArgumentException}.
     */
    public Report report(String throwId, String sessionId, List<Integer> values, long nowMs) {
        Entry<T> entry = throwsById.get(throwId);
        if (entry == null || entry.finishedMs >= 0) return Report.IGNORED;
        if (values == null || values.size() != entry.sides.size())
            throw new IllegalArgumentException("The throw has " + entry.sides.size() + " dice.");
        for (int i = 0; i < values.size(); i++)
            if (values.get(i) == null || values.get(i) < 1 || values.get(i) > entry.sides.get(i))
                throw new IllegalArgumentException("A d" + entry.sides.get(i) + " cannot show " + values.get(i) + ".");
        if (entry.rollerSession == null || entry.rollerSession.equals(sessionId) || entry.rollerGone) {
            finish(entry, List.copyOf(values), nowMs);
            return Report.COMPLETED;
        }
        entry.fallbacks.putIfAbsent(sessionId, List.copyOf(values));
        return Report.STORED;
    }

    /** A connection closed: the throws it rolled complete with another client's stored report, or wait for the next one. */
    public void disconnected(String sessionId, long nowMs) {
        for (Entry<T> entry : List.copyOf(throwsById.values())) {
            if (entry.finishedMs >= 0 || !sessionId.equals(entry.rollerSession)) continue;
            entry.rollerGone = true;
            if (!entry.fallbacks.isEmpty()) finish(entry, entry.fallbacks.values().iterator().next(), nowMs);
        }
    }

    /** Completes the throws that started {@link #TIMEOUT_MS} ago without a usable report, and forgets old finished ones. */
    public void expire(long nowMs) {
        for (Entry<T> entry : List.copyOf(throwsById.values()))
            if (entry.finishedMs < 0 && nowMs - entry.startMs >= TIMEOUT_MS) finish(entry, null, nowMs);
        for (Iterator<Entry<T>> it = throwsById.values().iterator(); it.hasNext(); ) {
            Entry<T> entry = it.next();
            if (entry.finishedMs >= 0 && nowMs - entry.finishedMs >= RECENT_MS) it.remove();
        }
    }

    /**
     * Completes every throw still waiting, at once (the table's physical dice were turned off, so no browser reports any
     * more): with a stored report from another client when there is one, else with the host's dice.
     */
    public void finishAll(long nowMs) {
        for (Entry<T> entry : List.copyOf(throwsById.values())) {
            if (entry.finishedMs >= 0) continue;
            finish(entry, entry.fallbacks.isEmpty() ? null : entry.fallbacks.values().iterator().next(), nowMs);
        }
    }

    /** The throws a (re)connecting client needs: every unfinished one and those finished less than {@link #RECENT_MS} ago. */
    public List<T> recent(long nowMs) {
        List<T> out = new ArrayList<>();
        for (Entry<T> entry : throwsById.values())
            if (entry.finishedMs < 0 || nowMs - entry.finishedMs < RECENT_MS) out.add(entry.payload);
        return out;
    }

    /** True while the throw waits for its faces. */
    public boolean pending(String throwId) {
        Entry<T> entry = throwsById.get(throwId);
        return entry != null && entry.finishedMs < 0;
    }

    private void finish(Entry<T> entry, List<Integer> faces, long nowMs) {
        entry.finishedMs = nowMs;
        entry.fallbacks.clear();
        entry.completion.accept(faces);
    }
}
