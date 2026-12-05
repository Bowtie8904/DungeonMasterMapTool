package dmmt.app;

import dmmt.remote.RemoteDirectories;
import dmmt.remote.RemoteSaveLink;
import dmmt.remote.RemoteSaves;
import dmmt.remote.RemoteWorkspaceAuthority;
import dmmt.ui.RemoteDirectoryWindow;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

/**
 * Saving the host's map from a DM Link client. A save waits until the client's completed edits were accepted by the
 * host, and is cancelled when the host switched maps in the meantime. Nothing is saved on the client.
 * <p>Runs on the JavaFX application thread.
 */
final class RemoteHostSaving {
    private final StatusReporter reporter;
    private final Host host;
    /** The host's save service while connected to a host that offers one; null otherwise. */
    RemoteSaveLink link;
    /** A save waits for the client's edits to be accepted. */
    boolean queued;
    /** The host map context the queued save was requested for. */
    UUID queuedContext;

    /** What saving on the host needs from the DM Link session. */
    interface Host {
        /** The DM window, owner of the destination dialog. */
        Window owner();

        /** The host map as last accepted by the host, or null before the first synchronization. */
        RemoteWorkspaceAuthority.State accepted();

        /** Sends the client's completed edits to the host now. */
        void flushReplicaCommit();

        /** The host confirmed the map, and no edit gesture or remote edit is under way. */
        boolean editsSettled();

        /** Lists folders of the host's map library; fails when folder browsing is unavailable. */
        CompletableFuture<RemoteDirectories.Listing> hostDirectories(RemoteDirectories.Query query);
    }

    RemoteHostSaving(StatusReporter reporter, Host host) {
        this.reporter = reporter;
        this.host = host;
    }

    /** Queues a save of the host map and sends it once the client's edits are accepted. */
    void save() {
        if (link == null) {
            reporter.status("The host save service is unavailable.");
        } else if (host.accepted() == null) {
            reporter.status("Wait for the host map to synchronize before saving.");
        } else if (queued || link.busy()) {
            reporter.status("A host save is already pending; wait for its acknowledgement.");
        } else {
            queued = true;
            queuedContext = host.accepted().contextId();
            reporter.status("Waiting for completed edits to be accepted before saving on host A.");
            host.flushReplicaCommit();
            flush();
        }
    }

    /** Sends the queued save once the edits are settled; drops it when the host switched maps. */
    void flush() {
        if (!queued || link == null || !host.editsSettled()) return;
        queued = false;
        if (queuedContext != null && !queuedContext.equals(host.accepted().contextId())) {
            reporter.status("The host switched maps. The queued save was cancelled.");
            return;
        }
        link.save(host.accepted(), this::chooseDestination);
    }

    /** Asks for the name and host library folder of a new map; null when the DM cancels. */
    RemoteSaveLink.Destination chooseDestination(RemoteSaves.Target target) {
        var dialog = new Dialog<RemoteSaveLink.Destination>();
        dialog.initOwner(host.owner());
        dialog.setTitle("Save map on host A");
        var name = new TextField("New map");
        name.setId("remote-save-name");
        var folder = new TextField(target.libraryFolder());
        folder.setId("remote-save-folder");
        var browse = new Button("Browse host");
        browse.setOnAction(event -> RemoteDirectoryWindow.show(dialog.getDialogPane().getScene().getWindow(),
                host::hostDirectories, selected -> { if (dialog.isShowing()) folder.setText(selected); }));
        dialog.getDialogPane().setContent(new VBox(10,
                new Label("Name and destination in A's map library. Nothing is saved on this PC."),
                new Label("Map name"), name, new Label("Host library folder"), new HBox(8, folder, browse)));
        var save = new ButtonType("Save on host", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(save, ButtonType.CANCEL);
        dialog.getDialogPane().lookupButton(save).disableProperty().bind(
                name.textProperty().isEmpty().or(folder.textProperty().isEmpty()));
        dialog.setResultConverter(button -> button == save
                ? new RemoteSaveLink.Destination(name.getText().strip(), folder.getText().strip()) : null);
        return dialog.showAndWait().orElse(null);
    }

    /** Drops a queued save and closes the save service when the DM Link session ends. */
    void close() {
        queued = false;
        queuedContext = null;
        if (link != null) {
            link.close();
            link = null;
        }
    }
}
