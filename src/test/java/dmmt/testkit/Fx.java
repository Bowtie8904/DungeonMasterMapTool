package dmmt.testkit;

import dmmt.app.FxTestSupport;
import javafx.application.Platform;

import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.fail;

/** JavaFX helpers: start the toolkit once and run code on the FX thread, waiting for the result. */
public final class Fx {
    /** How long {@link #run} and {@link #call} wait for the FX thread by default. */
    public static final Duration TIMEOUT = Duration.ofSeconds(30);

    private Fx() {
    }

    /** An action that may throw. */
    @FunctionalInterface
    public interface Action {
        void run() throws Exception;
    }

    /** Starts the JavaFX toolkit if needed, with implicit exit off and the display locale the app uses. */
    public static void start() throws Exception {
        FxTestSupport.startJavaFx();
    }

    /** Runs {@code action} on the FX thread and waits for it; its exception fails the caller. */
    public static void run(Action action) throws Exception {
        run(TIMEOUT, action);
    }

    public static void run(Duration timeout, Action action) throws Exception {
        call(timeout, () -> {
            action.run();
            return null;
        });
    }

    /** Computes a value on the FX thread and waits for it. */
    public static <T> T call(Callable<T> action) throws Exception {
        return call(TIMEOUT, action);
    }

    public static <T> T call(Duration timeout, Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** Checks {@code condition} on the FX thread until it holds; fails with {@code message} after {@code timeout}. */
    public static void await(Duration timeout, String message, BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        AtomicBoolean done = new AtomicBoolean();
        do {
            run(() -> done.set(condition.getAsBoolean()));
            if (done.get()) return;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        fail(message);
    }
}
