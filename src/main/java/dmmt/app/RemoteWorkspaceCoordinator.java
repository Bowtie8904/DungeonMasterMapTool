package dmmt.app;

import dmmt.model.DmProject;
import dmmt.remote.RemoteAssetStore;
import dmmt.remote.RemotePlayerSession;
import dmmt.remote.RemoteProjectChanges;
import dmmt.remote.RemoteProjectDocument;
import dmmt.remote.RemoteSettingsLink;
import dmmt.remote.RemoteWorkspaceAuthority;
import dmmt.remote.RemoteWorkspaceReplica;
import dmmt.service.FogService;
import dmmt.ui.AudioControls;
import dmmt.ui.MapBrowser;
import dmmt.ui.TokenBrowser;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.Tooltip;

/**
 * The shared DM Link workspace. As a client, this editor is a replica of the host's workspace: it keeps the local
 * workspace aside ({@link LocalWorkspaceRetention}), opens the other links to the host ({@link ReplicaLinks}), shows
 * the replica's states and commits edits to the host. Hosting the workspace for a client is
 * {@link RemoteWorkspaceHosting}; this class sends commits and frame boundaries to whichever side is active.
 * <p>Runs on the JavaFX application thread; the frame boundaries are called once per rendered frame.
 */
final class RemoteWorkspaceCoordinator {

    /** The rest of the editor as the client side needs it; the methods are called after construction. */
    interface Host {
        void finishPlayerViewportDrag();

        /** Ends the gestures of the collaborators created after this one: the player viewport and fog drags. */
        void cancelPointerGestures();

        /** Drops the room fog preview, which a change of the shown map invalidates. */
        void clearRoomPreview();

        void syncControlsFromProject();

        /** Ends the gestures that must not straddle an undo or redo step. */
        void finishGesturesForHistory();

        /** Applies settings the host changed to the controls, the player screen and audio. */
        void refreshSettings();

        /** Shuts remote-only audio down or returns the audio controls to local playback. */
        void endRemoteAudio();

        /** The map library sidebar; null before it is built. */
        MapBrowser mapBrowser();

        /** The token library sidebars (Tokens and Encounter tabs); empty before they are built. */
        java.util.List<TokenBrowser> tokenBrowsers();

        /** The audio controls; null while audio is off. */
        AudioControls audioControls();
    }

    /** The editing classes whose gestures end when the shown map changes under them. */
    record Editors(ImageLayerEditing imageLayers, WallPortalEditing walls, OverlayEditing overlays,
                   TextEditing text, TokenEditing tokens, LightEditing lights, GroupSelection groups) {
    }

    private final RemoteContext context;
    private final MapPointer pointer;
    private final Editors editors;
    private final PlayerWindowController playerWindow;
    private final ImageLayerImport imageImport;
    private final MultiLevelController multiLevel;
    private final RemoteSessionCoordinator remoteSession;
    private final RemoteMapOperations remoteMaps;
    private final RemoteHostSaving remoteSave;
    private final RemoteWorkspaceHosting hosting;
    private final ReplicaLinks links;
    private final LocalWorkspaceRetention localWorkspace;
    private final HistoryControls historyControls;
    private final Host host;
    RemoteWorkspaceReplica remoteWorkspaceReplica;
    UUID remoteDisplayedContext;
    boolean applyingReplica;
    String remoteEditLabel;
    RemoteWorkspaceAuthority.History displayedRemoteHistory;
    DmProject remoteTransitionProject;
    long remoteTransitionVersion;
    String remoteTransitionFingerprint;
    RemoteViewStamp remoteViewStamp;
    /** B's own DM camera per host map; it is never sent to the host. */
    final Map<String, DmProject.CameraState> remoteDmCameras = new HashMap<>();

    RemoteWorkspaceCoordinator(RemoteContext context, MapPointer pointer, Editors editors,
                               PlayerWindowController playerWindow, ImageLayerImport imageImport,
                               MultiLevelController multiLevel, RemoteSessionCoordinator remoteSession,
                               RemoteMapOperations remoteMaps, RemoteHostSaving remoteSave,
                               RemoteWorkspaceHosting hosting, ReplicaLinks links,
                               LocalWorkspaceRetention localWorkspace, HistoryControls historyControls, Host host) {
        this.context = context;
        this.pointer = pointer;
        this.editors = editors;
        this.playerWindow = playerWindow;
        this.imageImport = imageImport;
        this.multiLevel = multiLevel;
        this.remoteSession = remoteSession;
        this.remoteMaps = remoteMaps;
        this.remoteSave = remoteSave;
        this.hosting = hosting;
        this.links = links;
        this.localWorkspace = localWorkspace;
        this.historyControls = historyControls;
        this.host = host;
    }

    RemoteViewStamp remoteViewStamp() {
        var project = context.state().getProject();
        return RemoteViewStamp.of(project, project.getViews().isPlayerFrozen());
    }

    /** A local workspace is kept aside: this editor is, or is becoming, a DM Link client. */
    boolean localWorkspaceRetained() {
        return localWorkspace.retained();
    }

    void remoteFrameBoundary() {
        if (hosting.remoteWorkspaceHost != null) hosting.remoteWorkspaceFrameBoundary();
        if (remoteWorkspaceReplica != null) remoteReplicaFrameBoundary();
        if (hosting.remoteWorkspaceHost != null || remoteWorkspaceReplica != null
                || remoteSession.remoteHostingController != null && remoteSession.remoteHostingController.active()
                || remoteSession.remoteConnectionController != null && remoteSession.remoteConnectionController.active()
                || remoteSession.sessionWasActive) {
            remoteSession.remoteSessionLifecycleBoundary();
        }
    }

    RemoteWorkspaceReplica beginRemoteReplica(RemoteWorkspaceReplica.Connection connection,
                                               RemoteSettingsLink.Connection settingsConnection,
                                               RemoteAssetStore store, Path cache,
                                               Executor workerExecutor) {
        var state = context.state();
        if (!Platform.isFxApplicationThread() || remoteWorkspaceReplica != null || hosting.remoteWorkspaceHost != null
                || state.isIoBusy() || imageImport.imageAddTask != null || !imageImport.pendingImageAdds.isEmpty()) {
            throw new IllegalStateException("Finish local file operations before entering remote control.");
        }
        editors.groups().finishNudge();
        host.finishPlayerViewportDrag();
        editors.text().commitTextEdit();
        if (context.guard().gestureInProgress() || RemoteEditGuard.modalShowing()) {
            throw new IllegalStateException("Finish the local edit and close its dialog before entering remote control.");
        }
        localWorkspace.retain();
        // Keep the original object exclusively in the retained local context, even before assets finish loading.
        try {
            state.setProject(context.projectService().copy(state.getProject()));
            playerWindow.frozenPlayerProject = null;
            playerWindow.frozenPlayerProjectFile = null;
            playerWindow.frozenPlayerCamera = null;
            state.setProjectFile(null);
            state.setMultiLevelFile(null);
            state.setMultiLevelManifest(null);
            state.setCurrentLevelId(null);
            context.history().clearStacks();
            links.openSettings(settingsConnection, host::refreshSettings);
            remoteWorkspaceReplica = new RemoteWorkspaceReplica(links.settingsAware(connection), store, cache,
                    () -> state.getProject(), context.guard()::gestureInProgress, this::cancelReplicaGesture,
                    this::displayRemoteReplica, context.reporter()::status, Platform::runLater, workerExecutor);
            remoteWorkspaceReplica.setErrorHandler(remoteSession::reportRemoteError);
            links.connect(connection, store, cache, workerExecutor);
            playerWindow.laserTrail.clear();
            playerWindow.receiveRemotePointer(RemotePlayerSession.Pointer.empty(null));
            playerWindow.refreshPlayerScreenSelector();
            remoteViewStamp = remoteViewStamp();
            remoteWorkspaceReplica.tick();
            return remoteWorkspaceReplica;
        } catch (IOException | RuntimeException failure) {
            endRemoteReplica();
            throw new IllegalStateException("Could not enter remote control; the local workspace was restored.", failure);
        }
    }

    void endRemoteReplica() {
        closeReplicaLinks();
        if (!localWorkspace.retained()) {
            return;
        }
        imageImport.cancelImageAdds();
        cancelReplicaGesture();
        remoteDisplayedContext = null;
        remoteEditLabel = null;
        remoteViewStamp = null;
        displayedRemoteHistory = null;
        localWorkspace.restore();
    }

    /** Fails queued map operations and closes every link to the host; remote-only audio is shut down. */
    private void closeReplicaLinks() {
        remoteMaps.endRemote();
        remoteDmCameras.clear();
        links.closeOperations();
        remoteSave.close();
        links.closeHandouts();
        localWorkspace.restoreHandoutWindowIfRetained();
        links.closePlayer();
        if (remoteWorkspaceReplica != null) {
            remoteWorkspaceReplica.close();
            remoteWorkspaceReplica = null;
        }
        links.closeSettings();
        host.endRemoteAudio();
    }

    boolean remoteEditsReady() {
        return remoteWorkspaceReplica != null && links.settings.usable() && remoteWorkspaceReplica.canEdit();
    }

    static boolean isRemoteLifecycleControl(Object target) {
        if (target instanceof Node node) {
            for (var current = node; current != null; current = current.getParent()) {
                if (Boolean.TRUE.equals(current.getProperties().get("remote.lifecycle"))) {
                    return true;
                }
            }
        }
        return false;
    }

    void cancelReplicaGesture() {
        var state = context.state();
        playerWindow.laserActive = false;
        playerWindow.laserTrail.clear();
        playerWindow.remoteLaserActive = false;
        playerWindow.remoteLaserTrail.clear();
        var tokens = editors.tokens();
        var layers = editors.imageLayers();
        var overlays = editors.overlays();
        var text = editors.text();
        var groups = editors.groups();
        tokens.draggingToken = tokens.resizingToken = tokens.rotatingToken = false;
        layers.draggingLayer = layers.resizingLayer = editors.lights().draggingLight = false;
        overlays.draggingOverlay = overlays.resizingOverlay = text.draggingText = false;
        groups.draggingGroup = pointer.panningDmCamera = false;
        host.cancelPointerGestures();
        pointer.canvasMouseDown = false;
        text.resizingTextHandle = -1;
        editors.walls().draftWall = null;
        overlays.draftOverlay = null;
        text.draftText = null;
        overlays.overlayStyleBefore = null;
        text.editingTextId = null;
        text.editingTextBefore = null;
        text.editingTextIsNew = false;
        groups.groupStartPositions = null;
        groups.nudgeStartPositions = null;
        groups.nudgeArrowKeys.clear();
        state.getGroupKeys().clear();
        if (text.textEditor != null) {
            text.textEditor.hide();
        }
        context.renderer().setEditingTextBoxId(null);
        remoteEditLabel = null;
    }

    void rememberRemoteDmCamera(DmProject left) {
        if (left == null || left.getId() == null) return;
        var camera = left.getViews().getDmCamera();
        remoteDmCameras.put(left.getId(), new DmProject.CameraState(camera.getX(), camera.getY(), camera.getZoom()));
    }

    /** Returns to the remembered camera of this map, or centers on its content like a local map does. */
    void restoreRemoteDmCamera(DmProject shown) {
        var camera = shown.getViews().getDmCamera();
        var remembered = shown.getId() == null ? null : remoteDmCameras.get(shown.getId());
        if (remembered != null) {
            camera.setX(remembered.getX());
            camera.setY(remembered.getY());
            camera.setZoom(remembered.getZoom());
            return;
        }
        camera.setX(0);
        camera.setY(0);
        camera.setZoom(1.0);
        double[] bounds = new FogService().contentBounds(shown);
        camera.setX((bounds[0] + bounds[2]) / 2.0);
        camera.setY((bounds[1] + bounds[3]) / 2.0);
    }

    void displayRemoteReplica(RemoteWorkspaceReplica.Display shown) {
        var state = context.state();
        applyingReplica = true;
        try {
            boolean contextChanged = !shown.contextId().equals(remoteDisplayedContext);
            if (contextChanged) {
                cancelReplicaGesture();
                if (remoteDisplayedContext != null) rememberRemoteDmCamera(state.getProject());
                state.setProject(shown.project());
                restoreRemoteDmCamera(state.getProject());
                remoteMaps.endRemoteMapBusy();
                state.setProjectFile(null);
                state.setSelectedTokenId(null);
                state.setSelectedOverlayId(null);
                state.setSelectedTextId(null);
                state.setSelectedLayer(null);
                state.setSelectedLight(null);
                remoteDisplayedContext = shown.contextId();
                context.lighting().reset();
                context.history().feedback().clear();
            } else {
                var before = RemoteProjectDocument.capture(state.getProject()).parts();
                var after = RemoteProjectDocument.capture(shown.project()).parts();
                Set<String> changed = new LinkedHashSet<>(before.keySet());
                changed.addAll(after.keySet());
                changed.removeIf(key -> Objects.equals(before.get(key), after.get(key)));
                RemoteProjectChanges.apply(state.getProject(), shown.project(), changed);
                editors.groups().forgetRemovedSelection();
            }
            context.lighting().updateReplica(state.getProject());
            host.clearRoomPreview();
            context.renderer().invalidatePlayerLayerCaches();
            host.syncControlsFromProject();
            if (host.mapBrowser() != null) host.mapBrowser().remoteContext(shown.contextId());
            remoteViewStamp = remoteViewStamp();
        } finally {
            applyingReplica = false;
        }
    }

    /** Shares the open map after a change: a client commits it to the host, a host shares it with its client. */
    void requestRemoteWorkspaceCommit() {
        if (remoteWorkspaceReplica != null) {
            requestReplicaCommit("Change workspace");
            return;
        }
        hosting.requestCommit();
    }

    void requestReplicaCommit(String label) {
        if (applyingReplica) {
            return;
        }
        if (!remoteEditsReady()) {
            remoteWorkspaceReplica.discardUnsentEdit();
            return;
        }
        remoteEditLabel = label;
        flushReplicaCommit();
        if (remoteEditLabel != null) {
            Platform.runLater(this::flushReplicaCommit);
        }
    }

    void flushReplicaCommit() {
        if (remoteWorkspaceReplica == null || remoteEditLabel == null || applyingReplica
                || context.guard().gestureInProgress() || !remoteEditsReady()) {
            return;
        }
        String label = remoteEditLabel;
        remoteEditLabel = null;
        remoteWorkspaceReplica.committed(label);
        remoteViewStamp = remoteViewStamp();
    }

    void remoteReplicaFrameBoundary() {
        if (remoteWorkspaceReplica == null) {
            return;
        }
        links.settings.tick();
        remoteMaps.updateRemoteBusyProgress();
        if (links.operations != null) links.operations.tick();
        host.tokenBrowsers().forEach(TokenBrowser::tickRemote);
        if (host.audioControls() != null) host.audioControls().tickRemote();
        MapBrowser mapBrowser = host.mapBrowser();
        if (mapBrowser != null) {
            mapBrowser.tickRemote();
            String stamp = mapBrowser.remoteCurrentLevelId() + ":" + mapBrowser.remoteLevels();
            if (!stamp.equals(remoteMaps.remoteLevelStamp)) {
                remoteMaps.remoteLevelStamp = stamp;
                multiLevel.updateLevelSwitcher();
            }
        }
        remoteMaps.flushRemoteMapOperation();
        if (!remoteEditsReady()) {
            remoteWorkspaceReplica.tick();
        }
        flushReplicaCommit();
        if (remoteWorkspaceReplica.canEdit() && !context.guard().gestureInProgress()
                && !Objects.equals(remoteViewStamp, remoteViewStamp())) {
            requestReplicaCommit("Change player view");
        }
        remoteWorkspaceReplica.tick();
        if (links.player != null) links.player.tick(remoteDisplayedContext,
                remoteEditsReady() ? playerWindow.localLaserPoint() : null);
        if (links.handouts != null) links.handouts.tick();
        if (remoteSave.link != null) {
            remoteSave.link.tick();
            remoteSave.flush();
        }
        showSharedHistory();
    }

    /** The undo and redo buttons describe and enable the host's shared history. */
    private void showSharedHistory() {
        var accepted = remoteWorkspaceReplica.accepted();
        if (historyControls.undoButton != null && accepted != null) {
            var history = accepted.history();
            if (!history.equals(displayedRemoteHistory)) {
                displayedRemoteHistory = history;
                historyControls.undoButton.setTooltip(new Tooltip(remoteHistoryDescription("Undo", history.undo())));
                historyControls.redoButton.setTooltip(new Tooltip(remoteHistoryDescription("Redo", history.redo())));
            }
            historyControls.undoButton.setDisable(!remoteEditsReady() || history.undo() == null);
            historyControls.redoButton.setDisable(!remoteEditsReady() || history.redo() == null);
        }
    }

    static String remoteHistoryDescription(String operation, RemoteWorkspaceAuthority.HistoryEntry entry) {
        return entry == null ? "Nothing to " + operation.toLowerCase(Locale.ROOT)
                : operation + ": " + entry.label() + " (" + (entry.origin() == RemoteWorkspaceAuthority.Origin.HOST
                ? "Host" : "Remote") + ")";
    }

    void changeRemoteHistory(RemoteWorkspaceAuthority.Operation operation) {
        host.finishGesturesForHistory();
        if (!remoteEditsReady() || context.guard().gestureInProgress()) {
            context.reporter().status("Finish the current edit and wait for host confirmation before changing shared history.");
            return;
        }
        var history = remoteWorkspaceReplica.accepted().history();
        var entry = operation == RemoteWorkspaceAuthority.Operation.UNDO ? history.undo() : history.redo();
        if (entry == null) {
            context.reporter().status(operation == RemoteWorkspaceAuthority.Operation.UNDO
                    ? "Nothing to undo." : "Nothing to redo.");
            return;
        }
        remoteWorkspaceReplica.history(operation);
    }
}
