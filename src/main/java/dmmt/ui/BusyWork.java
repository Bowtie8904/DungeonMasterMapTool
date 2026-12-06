package dmmt.ui;

import dmmt.log.Log;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.event.Event;
import javafx.event.EventHandler;
import javafx.scene.Cursor;
import javafx.scene.Scene;
import javafx.scene.input.InputEvent;
import javafx.stage.Window;
import javafx.util.Duration;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Runs slow work (file reads, image decoding, downloads, folder scans) off the JavaFX application thread while the
 * owner window shows a wait cursor and ignores input, and a {@link RemoteBusyDialog} appears if the work takes longer
 * than a moment. Ignoring input from the start keeps the DM from starting the same operation twice before the modal
 * card appears. Must be called on the JavaFX application thread.
 */
public final class BusyWork {
    private static final Log LOG = Log.of(BusyWork.class);

    /** The slow part; reports progress through the relay (a negative fraction means indeterminate). */
    @FunctionalInterface
    public interface Job<T> {
        T run(ProgressRelay progress) throws Exception;
    }

    private BusyWork() {
    }

    /**
     * Starts {@code job} on a daemon thread; {@code onSuccess} or {@code onFailure} runs on the JavaFX application
     * thread once the owner is usable again.
     */
    public static <T> void run(Window owner, String title, String message, Job<T> job, Consumer<T> onSuccess,
                               Consumer<Exception> onFailure) {
        Guard guard = new Guard(owner, title, message);
        start(job, guard.progress, (result, failure) -> Platform.runLater(() -> {
            guard.close();
            if (failure != null) onFailure.accept(failure);
            else onSuccess.accept(result);
        }));
    }

    /**
     * Runs {@code job} on a daemon thread and waits for it while the JavaFX application thread keeps handling events
     * (a nested event loop, like {@code showAndWait}), so callers keep their synchronous flow without freezing the
     * window. Returns the result or throws the job's failure.
     */
    public static <T> T await(Window owner, String title, String message, Job<T> job) throws Exception {
        if (!Platform.canStartNestedEventLoop()) {
            return job.run(new ProgressRelay(Runnable::run, (fraction, text) -> { }));
        }
        Guard guard = new Guard(owner, title, message);
        Object key = new Object();
        AtomicReference<T> value = new AtomicReference<>();
        AtomicReference<Exception> error = new AtomicReference<>();
        start(job, guard.progress, (result, failure) -> {
            value.set(result);
            error.set(failure);
            Platform.runLater(() -> exitWhenInnermost(key));
        });
        try {
            Platform.enterNestedEventLoop(key);
        } finally {
            guard.close();
        }
        if (error.get() != null) throw error.get();
        return value.get();
    }

    private interface Done<T> {
        void accept(T result, Exception failure);
    }

    private static <T> void start(Job<T> job, ProgressRelay progress, Done<T> done) {
        Thread thread = new Thread(() -> {
            T result = null;
            Exception failure = null;
            try {
                result = job.run(progress);
            } catch (Exception e) {
                failure = e;
            } catch (OutOfMemoryError e) {
                failure = new IOException("Not enough memory for this image or file.", e);
            } catch (Error e) {
                failure = new IOException(e.toString(), e);
            }
            done.accept(result, failure);
        }, "dmmt-busy");
        thread.setDaemon(true);
        thread.start();
    }

    /** A dialog opened meanwhile runs its own nested loop; ours can only end once that one has. */
    private static void exitWhenInnermost(Object key) {
        try {
            Platform.exitNestedEventLoop(key, null);
        } catch (IllegalArgumentException | IllegalStateException notInnermost) {
            LOG.debug("Waiting for an inner event loop before finishing background work");
            PauseTransition retry = new PauseTransition(Duration.millis(50));
            retry.setOnFinished(event -> exitWhenInnermost(key));
            retry.play();
        }
    }

    /** The owner's busy state: wait cursor, swallowed input and the delayed progress card. */
    private static final class Guard {
        private final Runnable finishDialog;
        private final ProgressRelay progress;
        private final Scene scene;
        private final Cursor previousCursor;
        private final EventHandler<InputEvent> blocker = Event::consume;

        Guard(Window owner, String title, String message) {
            RemoteBusyDialog dialog = new RemoteBusyDialog(owner);
            finishDialog = dialog.begin(title, message);
            progress = ProgressRelay.onFx(dialog::progress);
            scene = owner == null ? null : owner.getScene();
            previousCursor = scene == null ? null : scene.getCursor();
            if (scene != null) {
                scene.setCursor(Cursor.WAIT);
                scene.addEventFilter(InputEvent.ANY, blocker);
            }
        }

        void close() {
            finishDialog.run();
            if (scene != null) {
                scene.removeEventFilter(InputEvent.ANY, blocker);
                scene.setCursor(previousCursor);
            }
        }
    }
}
