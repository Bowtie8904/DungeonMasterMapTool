package dmmt;

import dmmt.log.Log;
import dmmt.model.DmProject;
import dmmt.remote.RemoteAssetStore;
import dmmt.remote.RemoteWorkspaceReplica;
import dmmt.remote.RemoteSettingsLink;
import dmmt.remote.RemoteHostingController;
import dmmt.remote.RemoteConnectionController;
import dmmt.remote.RemoteSessionStorage;
import dmmt.ui.Dialogs;
import javafx.application.Platform;
import java.nio.file.Path;
import java.util.UUID;
import dmmt.remote.RemoteProtocol;
import dmmt.remote.RemoteSessionAccess;
import dmmt.remote.RemoteWorkspaceEndpoint;
import dmmt.ui.RemoteApprovalDialog;
import dmmt.ui.RemoteErrorDialogs;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Remote sessions between DM instances: hosting and connecting, the session controllers and their worker,
 * approval requests, lifecycle boundaries and remote error reporting.
 * <p>Lifecycle changes run on the JavaFX application thread; network work runs on the remote session worker.
 */
final class RemoteSessionCoordinator {
    private static final Log LOG = Log.of(RemoteSessionCoordinator.class);
    private final DungeonMasterMapToolApplication app;
    RemoteApprovalDialog remoteApprovalDialog;
    RemoteErrorDialogs remoteErrors;
    RemoteSessionStorage remoteSessionStorage;
    RemoteHostingController remoteHostingController;
    RemoteConnectionController remoteConnectionController;
    ExecutorService remoteSessionWorker;
    boolean sessionWasActive;
    UUID displayedRemoteApproval;

    RemoteSessionCoordinator(DungeonMasterMapToolApplication app) {
        this.app = app;
    }

    CompletableFuture<RemoteHostingController.Details> startRemoteHosting(
            RemoteHostingController.Configuration configuration) {
        if (app.stopping || app.remoteWorkspace.retainedLocalWorkspace != null
                || remoteConnectionController != null && remoteConnectionController.active()) {
            throw new IllegalStateException("Return to the standalone workspace before hosting.");
        }
        remoteSessionStorage = configuration.storage();
        if (remoteHostingController == null) {
            remoteHostingController = new RemoteHostingController(app.preferences, new RemoteHostingController.Workspace() {
                @Override
                public RemoteWorkspaceEndpoint open(RemoteAssetStore store, Path cache,
                                                                Executor worker) {
                    return app.remoteWorkspace.beginRemoteWorkspace(store, cache, worker);
                }
                @Override public void close() { app.remoteWorkspace.endRemoteWorkspace(); }
            }, Platform::runLater, remoteSessionWorker());
        }
        LOG.info("Remote host: starting hosting session");
        return remoteHostingController.start(configuration);
    }

    void connectRemoteSession(RemoteConnectionController.Configuration configuration, String pairingCode) {
        Objects.requireNonNull(configuration, "configuration");
        if (pairingCode == null) new RemoteProtocol.ControlRequest(configuration.clientName());
        else new RemoteProtocol.Pair(pairingCode, configuration.clientName());
        remoteSessionStorage = configuration.storage();
        LOG.info("Remote connect requested as '{}' ({})", configuration.clientName(),
                pairingCode == null ? "control request" : "pairing code");
        if (app.stopping || app.remoteWorkspace.remoteWorkspaceReplica != null || app.remoteWorkspace.remoteWorkspaceHost != null
                || remoteHostingController != null && remoteHostingController.active()
                || remoteConnectionController != null && remoteConnectionController.active()
                || app.state.isIoBusy() || app.imageImport.imageAddTask != null || !app.imageImport.pendingImageAdds.isEmpty()) {
            throw new IllegalStateException("Finish or stop the current workspace operation before connecting.");
        }
        app.groupSelection.finishNudge();
        app.playerViewport.finishPlayerViewportDrag();
        app.textEditing.commitTextEdit();
        if (app.remoteWorkspace.remoteWorkspaceGestureInProgress()) {
            throw new IllegalStateException("Finish the local gesture before connecting.");
        }
        Runnable connect = () -> {
            if (app.stopping || app.remoteWorkspace.retainedLocalWorkspace != null || app.remoteWorkspace.remoteWorkspaceHost != null
                    || remoteHostingController != null && remoteHostingController.active()
                    || remoteConnectionController != null && remoteConnectionController.active()
                    || app.state.isIoBusy() || app.imageImport.imageAddTask != null || !app.imageImport.pendingImageAdds.isEmpty()
                    || app.remoteWorkspace.remoteWorkspaceGestureInProgress()) {
                app.status("The local workspace is busy or its session role changed; remote connection was not started.");
                return;
            }
            DmProject expectedLocal = app.state.getProject();
            long expectedVersion = app.editorHistory.version();
            String expectedFingerprint = app.mapSession.fingerprintOrNull(app.state.getProject());
            if (expectedFingerprint == null) {
                app.status("Could not capture the local workspace before connecting; no connection was started.");
                return;
            }
            if (remoteConnectionController == null) {
                remoteConnectionController = createRemoteConnectionController();
            }
            app.remoteWorkspace.remoteTransitionProject = expectedLocal;
            app.remoteWorkspace.remoteTransitionVersion = expectedVersion;
            app.remoteWorkspace.remoteTransitionFingerprint = expectedFingerprint;
            remoteConnectionController.connect(configuration, pairingCode).whenComplete((unused, failure) ->
                    Platform.runLater(() -> {
                        app.remoteWorkspace.remoteTransitionProject = null;
                        app.remoteWorkspace.remoteTransitionFingerprint = null;
                        if (failure != null && !app.stopping) {
                            app.status(remoteConnectionController.status().message());
                        }
                    }));
        };
        if (app.state.getProjectFile() == null && app.mapSession.hasContent(app.state.getProject()) || app.mapSession.hasUnsavedChanges()) {
            switch (Dialogs.askSaveChanges(app.primaryStage, "Save the local workspace before connecting?",
                    "Remote control uses the host's workspace. Your local workspace is retained for Disconnect. "
                            + "Save its current changes before connecting?")) {
                case SAVE -> {
                    if (app.state.getProjectFile() == null) app.mapSession.saveNewMap(connect);
                    else app.mapSession.saveCurrentThen(connect);
                }
                case DISCARD -> connect.run();
                case CANCEL -> { }
            }
        } else {
            connect.run();
        }
    }

    RemoteConnectionController createRemoteConnectionController() {
        return new RemoteConnectionController(new RemoteConnectionController.Workspace() {
                    @Override
                    public RemoteWorkspaceReplica open(RemoteWorkspaceReplica.Connection workspace,
                                                       RemoteSettingsLink.Connection settings, RemoteAssetStore store,
                                                       Path cache, Executor worker) {
                        if (app.state.getProject() != app.remoteWorkspace.remoteTransitionProject || app.editorHistory.version() != app.remoteWorkspace.remoteTransitionVersion
                                || !Objects.equals(app.remoteWorkspace.remoteTransitionFingerprint, app.mapSession.fingerprintOrNull(app.state.getProject()))) {
                            throw new RemoteConnectionController.LocalWorkspaceChangedException();
                        }
                        return app.remoteWorkspace.beginRemoteReplica(workspace, settings, store, cache, worker);
                    }
                    @Override public void close() { app.remoteWorkspace.endRemoteReplica(); }
                }, Platform::runLater, remoteSessionWorker());
    }

    RemoteSessionStorage defaultRemoteSessionStorage() {
        if (remoteSessionStorage == null) {
            long gibibyte = 1024L * 1024 * 1024;
            remoteSessionStorage = new RemoteSessionStorage(
                    app.preferences.getFile().toAbsolutePath().getParent().resolve("remote-session"),
                    gibibyte, 16 * gibibyte, 2 * gibibyte);
        }
        return remoteSessionStorage;
    }

    CompletableFuture<Void> disconnectRemoteSession() {
        if (remoteConnectionController != null && remoteConnectionController.active()) LOG.info("Remote: disconnecting from the host");
        return remoteConnectionController != null && remoteConnectionController.active()
                ? remoteConnectionController.disconnect()
                : closeInternalReplica();
    }

    CompletableFuture<Void> closeInternalReplica() {
        app.remoteWorkspace.endRemoteReplica();
        return CompletableFuture.completedFuture(null);
    }

    CompletableFuture<Void> stopRemoteSessions() {
        if (remoteHostingController != null && remoteHostingController.active()) LOG.info("Remote host: stopping hosting session");
        var host = remoteHostingController == null ? CompletableFuture.<Void>completedFuture(null)
                : remoteHostingController.stop();
        var client = disconnectRemoteSession();
        return CompletableFuture.allOf(host, client);
    }

    void remoteSessionLifecycleBoundary() {
        if (app.remoteWorkspace.remoteWorkspaceHost != null && app.preferences.consumeAppliedChange()) app.remoteWorkspace.refreshRemoteSettings();
        if (app.remoteHandoutHost != null && app.handoutWindow != null && app.handoutWindow.isShowing()) app.handoutWindow.refreshRecents();
        if (remoteConnectionController != null && remoteConnectionController.active()) {
            remoteConnectionController.tick();
            var failure = remoteConnectionController.workspaceFailure();
            if (failure != null) remoteErrorDialogs().report(failure);
        } else if (remoteHostingController != null && remoteHostingController.active()) {
            var host = remoteHostingController.status();
            var pending = host.access() == null ? null : host.access().pending();
            if (pending != null && !pending.id().equals(displayedRemoteApproval) && app.primaryStage != null) {
                displayedRemoteApproval = pending.id();
                showRemoteApprovalDialog(pending, host.access().client());
            } else if (pending == null && remoteApprovalDialog != null) {
                remoteApprovalDialog.dismiss();
                remoteApprovalDialog = null;
            }
        }
        boolean active = remoteSessionActive();
        if (active != sessionWasActive) {
            sessionWasActive = active;
            app.controls.applySectionVisibility();
            if (active) revealRemoteSessionTab();
        }
    }

    boolean remoteSessionActive() {
        return app.remoteWorkspace.remoteWorkspaceReplica != null || app.remoteWorkspace.remoteWorkspaceHost != null
                || remoteHostingController != null && remoteHostingController.active()
                || remoteConnectionController != null && remoteConnectionController.active();
    }

    /** Shows a modal prompt for an incoming request; the Session tab buttons stay usable as an alternative. */
    void showRemoteApprovalDialog(RemoteSessionAccess.ApprovalRequest request,
                                          RemoteSessionAccess.Client current) {
        Platform.runLater(() -> {
            if (remoteHostingController == null || !remoteHostingController.active()) return;
            var access = remoteHostingController.status().access();
            if (access == null || access.pending() == null || !access.pending().id().equals(request.id())) return;
            if (remoteApprovalDialog != null) remoteApprovalDialog.dismiss();
            if (app.primaryStage.isIconified()) app.primaryStage.setIconified(false);
            app.primaryStage.toFront();
            var client = request.client();
            var dialog = new RemoteApprovalDialog(app.primaryStage, client.name(), client.address(),
                    current == null ? null : current.name(), decision -> {
                remoteApprovalDialog = null;
                LOG.info("Remote access request from '{}' ({}): {}", client.name(), client.address(), decision);
                if (remoteHostingController == null || !remoteHostingController.active()) return;
                try {
                    switch (decision) {
                        case ALLOW_ONCE -> remoteHostingController.approve(request.id());
                        case ALWAYS_ALLOW -> remoteHostingController.approveAlways(request.id());
                        case BLOCK -> remoteHostingController.block(request.id());
                        case DENY -> remoteHostingController.reject(request.id());
                    }
                } catch (IllegalStateException | RemoteSessionAccess.AccessException expired) {
                    // The request expired or was cancelled while the prompt was open.
                }
            });
            remoteApprovalDialog = dialog;
            dialog.show();
        });
    }

    /** Brings the Session tab to the front, re-showing the sidebar if it was collapsed. */
    void revealRemoteSessionTab() {
        if (app.sidebarTabs.sessionToggle == null) return;
        if (app.sidebarToggle != null && !app.sidebarToggle.isSelected()) app.sidebarToggle.setSelected(true);
        app.sidebarTabs.sessionToggle.setSelected(true);
        app.sessionPanel.show();
    }

    RemoteErrorDialogs remoteErrorDialogs() {
        if (remoteErrors == null) remoteErrors = new RemoteErrorDialogs(app.primaryStage);
        return remoteErrors;
    }

    void reportRemoteError(Throwable failure) {
        remoteErrorDialogs().report(failure);
    }

    ExecutorService remoteSessionWorker() {
        if (remoteSessionWorker == null) {
            var worker = new ThreadPoolExecutor(2, 2, 1,
                    TimeUnit.SECONDS, new LinkedBlockingQueue<>(),
                    Thread.ofPlatform().daemon().name("dmmt-remote-prepare-", 0).factory());
            worker.allowCoreThreadTimeOut(true);
            remoteSessionWorker = worker;
        }
        return remoteSessionWorker;
    }
}
