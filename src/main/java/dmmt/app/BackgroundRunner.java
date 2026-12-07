package dmmt.app;

import dmmt.app.editor.EditorState;
import java.io.IOException;
import java.util.function.Consumer;
import javafx.application.Platform;

/**
 * Runs one blocking file operation at a time off the JavaFX application thread.
 *
 * <p>While the work runs, {@link EditorState#isIoBusy()} is true; edits, map switches and API actions check it and
 * wait. The success and failure callbacks run on the JavaFX application thread after the flag is cleared.
 */
public final class BackgroundRunner {

    /** Blocking file work. */
    public interface IoWork<T> {
        T run() throws IOException;
    }

    /** What the runner needs from the application. Called on the JavaFX application thread. */
    public interface Host {
        /** True while this editor is a replica of a remote workspace, which has no local files. */
        boolean remoteReplica();

        /** Called whenever {@link EditorState#isIoBusy()} changes. */
        void ioBusyChanged();

        void status(String text);

        /** Shows the busy message of a running operation; its outcome is logged, so the message itself need not be. */
        default void statusBusy(String text) {
            status(text);
        }

        void statusFailure(String text, Throwable failure);
    }

    private final EditorState state;
    private final Host host;

    public BackgroundRunner(EditorState state, Host host) {
        this.state = state;
        this.host = host;
    }

    public <T> void run(String busyMessage, String failurePrefix, IoWork<T> work, Consumer<T> onSuccess) {
        run(busyMessage, failurePrefix, work, onSuccess, null);
    }

    /**
     * Starts {@code work} on a daemon thread unless another operation is running or the editor is a remote replica;
     * reports {@code busyMessage} in the status bar while it runs and {@code failurePrefix} plus the error if it fails.
     */
    public <T> void run(String busyMessage, String failurePrefix, IoWork<T> work, Consumer<T> onSuccess,
                        Consumer<Exception> onFailure) {
        if (host.remoteReplica()) {
            host.status("Local workspace file operations are unavailable while controlling host A.");
            return;
        }
        if (state.isIoBusy()) {
            host.status("Still working on the previous file operation.");
            return;
        }
        state.setIoBusy(true);
        host.ioBusyChanged();
        host.statusBusy(busyMessage);
        Thread thread = new Thread(() -> {
            try {
                T result = work.run();
                Platform.runLater(() -> {
                    state.setIoBusy(false);
                    host.ioBusyChanged();
                    onSuccess.accept(result);
                });
            } catch (IOException | RuntimeException ex) {
                Platform.runLater(() -> fail(failurePrefix, ex, onFailure));
            } catch (OutOfMemoryError ex) {
                IOException failure = new IOException("Not enough memory to prepare the map.", ex);
                Platform.runLater(() -> fail(failurePrefix, failure, onFailure));
            }
        }, "dmmt-io");
        thread.setDaemon(true);
        thread.start();
    }

    private void fail(String failurePrefix, Exception failure, Consumer<Exception> onFailure) {
        state.setIoBusy(false);
        host.ioBusyChanged();
        host.statusFailure(failurePrefix + failure.getMessage(), failure);
        if (onFailure != null) {
            onFailure.accept(failure);
        }
    }
}
