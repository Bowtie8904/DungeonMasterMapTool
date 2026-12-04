package dmmt.testkit;

import java.time.Duration;
import java.util.concurrent.Callable;

import static org.junit.jupiter.api.Assertions.fail;

/** Polling waits for conditions that other threads make true. */
public final class Await {
    private Await() {
    }

    /** Polls {@code condition} every 10 ms until it holds; fails with {@code message} after {@code timeout}. */
    public static void until(Duration timeout, String message, Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!condition.call()) {
            if (System.nanoTime() > deadline) fail(message);
            Thread.sleep(10);
        }
    }

    /** Polls {@code condition} until it holds or {@code timeout} passes, without failing; the caller asserts afterwards. */
    public static void quietly(Duration timeout, Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!condition.call() && System.nanoTime() < deadline) Thread.sleep(10);
    }

    /** Reruns {@code check} until it stops throwing {@link AssertionError}; rethrows the last failure after {@code timeout}. */
    public static void asserted(Duration timeout, Runnable check) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            try {
                check.run();
                return;
            } catch (AssertionError failure) {
                if (System.nanoTime() > deadline) throw failure;
                Thread.sleep(5);
            }
        }
    }
}
