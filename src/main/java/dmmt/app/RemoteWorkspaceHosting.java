package dmmt.app;

import dmmt.app.editor.EditorHistory;
import dmmt.lighting.LightingEngine;
import dmmt.model.DmProject;
import dmmt.remote.RemoteAssetStore;
import dmmt.remote.RemotePlayerSession;
import dmmt.remote.RemoteProjectChanges;
import dmmt.remote.RemoteWorkspaceAuthority;
import dmmt.remote.RemoteWorkspaceHost;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;
import javafx.application.Platform;

/**
 * Hosting the DM workspace for a DM Link client: sharing the open map after each edit and once per frame for view
 * changes, the shared undo history, and applying the client's commits to the open map.
 * <p>Runs on the JavaFX application thread; {@link #remoteWorkspaceFrameBoundary} is called once per rendered frame.
 */
final class RemoteWorkspaceHosting {

    /** The rest of the editor as hosting needs it; the methods are called after construction. */
    interface Host {
        void finishPlayerViewportDrag();

        /** Drops the room fog preview, which a shared change can invalidate. */
        void clearRoomPreview();

        void syncControlsFromProject();

        /** The map objects a client may not change right now (being dragged or edited on the host). */
        RemoteProtectedTargets protectedTargets();

        /** Registers the maps, handouts, player output, audio, tokens and saves services with {@code host}. */
        void configureServices(RemoteWorkspaceHost host, RemoteAssetStore store, Path cache, Executor workerExecutor);

        /** Forgets the services registered by {@link #configureServices}. */
        void clearServices();
    }

    private final RemoteContext context;
    private final PlayerWindowController playerWindow;
    private final GroupSelection groupSelection;
    private final TextEditing textEditing;
    private final Host host;
    RemoteWorkspaceHost remoteWorkspaceHost;
    boolean remoteCommitPending;
    boolean remoteCommitScheduled;
    /** Set while a client's commit or a shared undo or redo changes the open map. */
    boolean applyingRemoteWorkspace;
    boolean remoteControlsPending;
    RemoteViewStamp remoteViewStamp;

    RemoteWorkspaceHosting(RemoteContext context, PlayerWindowController playerWindow, GroupSelection groupSelection,
                           TextEditing textEditing, Host host) {
        this.context = context;
        this.playerWindow = playerWindow;
        this.groupSelection = groupSelection;
        this.textEditing = textEditing;
        this.host = host;
    }

    RemoteViewStamp remoteViewStamp() {
        return RemoteViewStamp.of(context.state().getProject(), playerWindow.frozenPlayerProject != null);
    }

    RemoteWorkspaceHost beginRemoteWorkspace(RemoteAssetStore store, Path cache, Executor workerExecutor) {
        var state = context.state();
        var history = context.history();
        if (!Platform.isFxApplicationThread() || remoteWorkspaceHost != null || context.settings().usesHostSettings()) {
            throw new IllegalStateException("Only a standalone host can start an application-owned remote workspace.");
        }
        groupSelection.finishNudge();
        host.finishPlayerViewportDrag();
        textEditing.commitTextEdit();
        if (context.guard().gestureInProgress()) {
            throw new IllegalStateException("Finish the current edit before starting remote hosting.");
        }
        context.lighting().update(state.getProject());
        state.getProject().getViews().setPlayerFrozen(playerWindow.frozenPlayerProject != null);
        remoteViewStamp = remoteViewStamp();
        remoteCommitPending = false;
        remoteWorkspaceHost = new RemoteWorkspaceHost(() -> state.getProject(), () -> state.getProjectFile(),
                host.protectedTargets()::current, this::applyRemoteWorkspaceCommit, store, cache,
                Platform::runLater, workerExecutor, context.reporter()::status, () -> {
                    flushRemoteWorkspaceCommit();
                    return !remoteCommitPending && !state.isIoBusy() && !RemoteEditGuard.modalShowing();
                }, (before, after) -> new LightingEngine().completeCommittedEdit(before, after));
        remoteWorkspaceHost.configureHistory(() -> new RemoteWorkspaceAuthority.History(history.version(),
                remoteHistoryEntry(history.peekUndo()), remoteHistoryEntry(history.peekRedo())), operation -> {
            applyingRemoteWorkspace = true;
            try {
                if (operation == RemoteWorkspaceAuthority.Operation.UNDO) {
                    history.undo();
                } else {
                    history.redo();
                }
            } finally {
                applyingRemoteWorkspace = false;
            }
        });
        host.configureServices(remoteWorkspaceHost, store, cache, workerExecutor);
        return remoteWorkspaceHost;
    }

    static RemoteWorkspaceAuthority.HistoryEntry remoteHistoryEntry(EditorHistory.Action action) {
        return action == null ? null : new RemoteWorkspaceAuthority.HistoryEntry(action.label(), action.origin());
    }

    void endRemoteWorkspace() {
        host.clearServices();
        playerWindow.receiveRemotePointer(RemotePlayerSession.Pointer.empty(null));
        if (remoteWorkspaceHost != null) {
            remoteWorkspaceHost.close();
            remoteWorkspaceHost = null;
        }
        remoteCommitPending = false;
        remoteControlsPending = false;
        remoteViewStamp = null;
    }

    /** Another map became the open one: the client follows it from a fresh context without stale pointers. */
    void mapSwitched() {
        if (remoteWorkspaceHost == null) {
            return;
        }
        playerWindow.receiveRemotePointer(RemotePlayerSession.Pointer.empty(null));
        context.state().getProject().getViews().setPlayerFrozen(playerWindow.frozenPlayerProject != null);
        remoteCommitPending = false;
        remoteWorkspaceHost.switchedContext();
        remoteViewStamp = remoteViewStamp();
    }

    /** Shares the open map with the client now, or as soon as the edit in progress ends. */
    void requestCommit() {
        if (remoteWorkspaceHost == null || applyingRemoteWorkspace) {
            return;
        }
        remoteCommitPending = true;
        flushRemoteWorkspaceCommit();
        if (!remoteCommitPending) {
            return;
        }
        if (!remoteCommitScheduled) {
            remoteCommitScheduled = true;
            Platform.runLater(() -> {
                remoteCommitScheduled = false;
                flushRemoteWorkspaceCommit();
            });
        }
    }

    void flushRemoteWorkspaceCommit() {
        if (remoteWorkspaceHost == null || !remoteCommitPending || applyingRemoteWorkspace
                || context.guard().gestureInProgress()) {
            return;
        }
        context.lighting().update(context.state().getProject());
        remoteWorkspaceHost.committed();
        remoteCommitPending = false;
        remoteViewStamp = remoteViewStamp();
    }

    void remoteWorkspaceFrameBoundary() {
        if (remoteWorkspaceHost == null || applyingRemoteWorkspace || context.guard().gestureInProgress()) {
            return;
        }
        if (!Objects.equals(remoteViewStamp, remoteViewStamp())) {
            remoteCommitPending = true;
        }
        flushRemoteWorkspaceCommit();
        if (remoteControlsPending) {
            remoteControlsPending = false;
            host.syncControlsFromProject();
        }
    }

    void applyRemoteWorkspaceCommit(RemoteWorkspaceAuthority.Commit commit) {
        applyingRemoteWorkspace = true;
        try {
            applyRemoteWorkspaceState(commit.after(), commit.targets());
            context.history().push(new EditorHistory.Action("Remote: " + commit.label(),
                    () -> applyRemoteWorkspaceState(commit.after(), commit.targets()),
                    () -> applyRemoteWorkspaceState(commit.before(), commit.targets()), commit.origin()));
        } finally {
            applyingRemoteWorkspace = false;
        }
    }

    void applyRemoteWorkspaceState(DmProject shared, Set<String> targets) {
        var state = context.state();
        DmProject freezeSnapshot = null;
        boolean freezeChanged = targets.contains("views:playerFrozen")
                && shared.getViews().isPlayerFrozen() != (playerWindow.frozenPlayerProject != null);
        if (freezeChanged && shared.getViews().isPlayerFrozen()) {
            try {
                freezeSnapshot = context.projectService().copy(shared);
            } catch (IOException failure) {
                throw new IllegalArgumentException("Could not prepare the frozen player output.", failure);
            }
        }
        RemoteProjectChanges.apply(state.getProject(), shared, targets);
        if (freezeChanged) {
            if (freezeSnapshot == null) {
                playerWindow.setPlayerFrozen(false);
            } else {
                playerWindow.frozenPlayerProject = freezeSnapshot;
                playerWindow.frozenPlayerProjectFile = state.getProjectFile();
                playerWindow.frozenPlayerCamera = playerWindow.copyCamera(shared.getViews().getPlayerCamera());
                playerWindow.playerRenderer.setWeatherFrozen(true);
                playerWindow.playerLightingEngine.reset();
                playerWindow.updatePlayerOutputStatus();
            }
        }
        if (targets.stream().anyMatch(target -> target.startsWith("fog:") || target.startsWith("fogBits:"))) {
            context.lighting().acceptCommittedState(state.getProject());
        }
        host.clearRoomPreview();
        groupSelection.forgetRemovedSelection();
        context.renderer().invalidatePlayerLayerCaches();
        playerWindow.playerRenderer.invalidatePlayerLayerCaches();
        if (context.guard().gestureInProgress()) {
            remoteControlsPending = true;
        } else {
            host.syncControlsFromProject();
        }
        remoteViewStamp = remoteViewStamp();
    }
}
