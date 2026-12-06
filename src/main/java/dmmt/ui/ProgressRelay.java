package dmmt.ui;

import javafx.application.Platform;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Hands progress from a worker thread to the JavaFX application thread without flooding it: at most one delivery is
 * queued at a time, and it shows the newest update, so a fast loop costs one {@code runLater} per frame at most.
 * {@link #update} may be called from any thread; the sink runs on the thread {@code executor} posts to.
 */
public final class ProgressRelay {
    /** Receives the newest progress: a negative fraction means indeterminate. */
    @FunctionalInterface
    public interface Sink {
        void show(double fraction, String text);
    }

    private record Update(double fraction, String text) { }

    private final Consumer<Runnable> executor;
    private final Sink sink;
    private final AtomicReference<Update> latest = new AtomicReference<>();
    private final AtomicBoolean queued = new AtomicBoolean();

    ProgressRelay(Consumer<Runnable> executor, Sink sink) {
        this.executor = executor;
        this.sink = sink;
    }

    /** A relay that delivers on the JavaFX application thread. */
    public static ProgressRelay onFx(Sink sink) {
        return new ProgressRelay(Platform::runLater, sink);
    }

    public void update(double fraction, String text) {
        latest.set(new Update(fraction, text));
        if (queued.compareAndSet(false, true)) executor.accept(this::deliver);
    }

    /** Progress {@code index} of {@code total} (1-based), with {@code text}. */
    public void step(int index, int total, String text) {
        update(fraction(index, total), text);
    }

    /** The share of {@code total} that is done when item {@code index} (1-based) starts; -1 if unknown. */
    static double fraction(int index, int total) {
        if (total <= 0) return -1;
        return Math.max(0, Math.min(1.0, (index - 1) / (double) total));
    }

    private void deliver() {
        queued.set(false);
        Update update = latest.getAndSet(null);
        if (update != null) sink.show(update.fraction(), update.text());
    }
}
