package dmmt.log;

import java.util.Map;
import java.util.TreeMap;

/**
 * Timings of host work that can make the game feel slow: the JavaFX thread's publishing and queue delay, waits for the
 * shared Online Play lock, socket messages, HTTP requests and file writes. Each {@link #record} adds one sample to its
 * operation; a sample at or above {@link #SLOW_MILLIS} is logged at once, and about once a minute one INFO line per
 * operation sums up the samples of that minute (count, average, maximum, total). Logger: {@code dmmt.log.Timings}.
 * Thread-safe.
 */
public final class Timings {
    /** A single sample this long (milliseconds) is logged on its own. */
    public static final long SLOW_MILLIS = 100;
    /** How often the summary is written (only when something was recorded). */
    static final long SUMMARY_NANOS = 60_000_000_000L;

    private static final Log LOG = Log.of(Timings.class);
    private static final Map<String, Stat> STATS = new TreeMap<>();
    private static long windowStart = System.nanoTime();

    private Timings() {
    }

    private static final class Stat {
        long count;
        long totalNanos;
        long maxNanos;
    }

    /** {@link System#nanoTime()}, to pass to {@link #record} when the operation ends. */
    public static long start() {
        return System.nanoTime();
    }

    /** Records the operation that began at {@code startNanos} ({@link #start()}) and ended now. */
    public static void record(String operation, long startNanos) {
        recordNanos(operation, System.nanoTime() - startNanos);
    }

    /** Records one sample of {@code nanos} for {@code operation}. */
    public static void recordNanos(String operation, long nanos) {
        if (nanos >= SLOW_MILLIS * 1_000_000L)
            LOG.info("Slow: {} took {} ms on {}", operation, nanos / 1_000_000L, Thread.currentThread().getName());
        String summary = null;
        synchronized (STATS) {
            Stat stat = STATS.computeIfAbsent(operation, key -> new Stat());
            stat.count++;
            stat.totalNanos += nanos;
            stat.maxNanos = Math.max(stat.maxNanos, nanos);
            long now = System.nanoTime();
            if (now - windowStart >= SUMMARY_NANOS) {
                summary = summary((now - windowStart) / 1_000_000_000L);
                STATS.clear();
                windowStart = now;
            }
        }
        if (summary != null) LOG.info("{}", summary);
    }

    private static String summary(long seconds) {
        StringBuilder out = new StringBuilder("Timings of the last ").append(seconds).append(" s (count, avg, max, total ms):");
        for (var entry : STATS.entrySet()) {
            Stat stat = entry.getValue();
            out.append(System.lineSeparator()).append("  ").append(entry.getKey()).append(": ").append(stat.count)
                    .append(", ").append(String.format(java.util.Locale.ROOT, "%.1f", stat.totalNanos / 1e6 / stat.count))
                    .append(", ").append(stat.maxNanos / 1_000_000L).append(", ").append(stat.totalNanos / 1_000_000L);
        }
        return out.toString();
    }
}
