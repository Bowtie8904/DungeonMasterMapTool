package dmmt;

import dmmt.app.editor.EditorHistory;
import dmmt.app.editor.EditorTool;
import dmmt.lighting.LightingEngine;
import dmmt.model.DmProject;
import dmmt.model.FogMask;
import dmmt.model.MultiLevelManifest;
import dmmt.remote.RemoteAssetStore;
import dmmt.remote.RemoteProjectChanges;
import dmmt.remote.RemoteWorkspaceAuthority;
import dmmt.remote.RemoteWorkspaceHost;
import dmmt.remote.RemoteWorkspaceReplica;
import dmmt.remote.RemoteSettingsLink;
import dmmt.remote.RemoteProjectDocument;
import dmmt.remote.RemotePlayerSession;
import dmmt.remote.RemotePlayerLink;
import dmmt.remote.RemoteHandoutSession;
import dmmt.remote.RemoteHandoutLink;
import dmmt.remote.RemoteSaves;
import dmmt.remote.RemoteSaveLink;
import dmmt.remote.RemoteHandouts;
import dmmt.service.FogService;
import dmmt.service.RecentMaps;
import dmmt.service.Tuning;
import dmmt.ui.AudioControls;
import dmmt.ui.HandoutWindow;
import dmmt.ui.RecentHandouts;
import dmmt.ui.SettingsWindow;
import javafx.application.Platform;
import javafx.scene.control.Tooltip;
import javafx.scene.control.Slider;
import javafx.stage.Stage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import com.fasterxml.jackson.databind.JsonNode;
import dmmt.online.Campaign;
import dmmt.remote.RemoteActorLights;
import dmmt.remote.RemoteAssetTransfer;
import dmmt.remote.RemoteAudio;
import dmmt.remote.RemoteHandoutLibrary;
import dmmt.remote.RemoteMapCatalog;
import dmmt.remote.RemoteMaps;
import dmmt.remote.RemoteOperationLink;
import dmmt.remote.RemoteOperations;
import dmmt.remote.RemoteTokens;
import dmmt.service.JsonMappers;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.stream.Stream;
import javafx.scene.Node;
import javafx.stage.Modality;
import javafx.stage.Window;

/**
 * The shared remote workspace: hosting the DM workspace for a remote client (commits, shared history, protected
 * targets) and being a replica of a remote host's workspace (retaining and restoring the local workspace,
 * displaying replica states and committing edits to the host).
 * <p>Runs on the JavaFX application thread; the frame boundaries are called once per rendered frame.
 */
final class RemoteWorkspaceCoordinator {
    private final DungeonMasterMapToolApplication app;
    RemoteWorkspaceHost remoteWorkspaceHost;
    RemoteWorkspaceReplica remoteWorkspaceReplica;
    LocalWorkspace retainedLocalWorkspace;
    UUID remoteDisplayedContext;
    boolean applyingReplica;
    String remoteEditLabel;
    RemoteWorkspaceAuthority.History displayedRemoteHistory;
    DmProject remoteTransitionProject;
    long remoteTransitionVersion;
    String remoteTransitionFingerprint;
    boolean remoteCommitPending;
    boolean remoteCommitScheduled;
    boolean applyingRemoteWorkspace;
    boolean remoteControlsPending;
    RemoteViewStamp remoteViewStamp;
    /** B's own DM camera per host map; it is never sent to the host. */
    final Map<String, DmProject.CameraState> remoteDmCameras = new HashMap<>();

    RemoteWorkspaceCoordinator(DungeonMasterMapToolApplication app) {
        this.app = app;
    }

    RemoteViewStamp remoteViewStamp() {
        var view = app.state.getProject().getViews();
        var camera = view.getPlayerCamera();
        var mask = app.state.getProject().getFog().getMask();
        return new RemoteViewStamp(mask, mask == null ? 0 : mask.getVersion(), camera.getX(), camera.getY(),
                camera.getZoom(), view.getPlayerZoomStep(), remoteWorkspaceReplica == null
                ? app.playerWindow.frozenPlayerProject != null : view.isPlayerFrozen());
    }

    void remoteFrameBoundary() {
        if (remoteWorkspaceHost != null) remoteWorkspaceFrameBoundary();
        if (remoteWorkspaceReplica != null) remoteReplicaFrameBoundary();
        if (remoteWorkspaceHost != null || remoteWorkspaceReplica != null
                || app.remoteSession.remoteHostingController != null && app.remoteSession.remoteHostingController.active()
                || app.remoteSession.remoteConnectionController != null && app.remoteSession.remoteConnectionController.active()
                || app.remoteSession.sessionWasActive) {
            app.remoteSession.remoteSessionLifecycleBoundary();
        }
    }

    record LocalWorkspace(DmProject project, Path file, Path manifestFile, MultiLevelManifest manifest,
                                  String levelId, List<EditorHistory.Action> undo, List<EditorHistory.Action> redo,
                                  long historyVersion, String savedFingerprint, EditorTool tool,
                                  String tokenId, DmProject.ImageLayer layer, DmProject.LightSource light,
                                  String overlayId, String textId, Set<String> group,
                                  DmProject frozenProject, Path frozenFile, DmProject.CameraState frozenCamera,
                                  boolean scaleTest, boolean laserTool, boolean pingTool) {
    }

    RemoteWorkspaceReplica beginRemoteReplica(RemoteWorkspaceReplica.Connection connection,
                                               RemoteSettingsLink.Connection settingsConnection,
                                               RemoteAssetStore store, Path cache,
                                               Executor workerExecutor) {
        if (!Platform.isFxApplicationThread() || remoteWorkspaceReplica != null || remoteWorkspaceHost != null
                || app.state.isIoBusy() || app.imageImport.imageAddTask != null || !app.imageImport.pendingImageAdds.isEmpty()) {
            throw new IllegalStateException("Finish local file operations before entering remote control.");
        }
        app.groupSelection.finishNudge();
        app.playerViewport.finishPlayerViewportDrag();
        app.textEditing.commitTextEdit();
        if (remoteWorkspaceGestureInProgress() || remoteModalShowing()) {
            throw new IllegalStateException("Finish the local edit and close its dialog before entering remote control.");
        }
        retainedLocalWorkspace = new LocalWorkspace(app.state.getProject(), app.state.getProjectFile(), app.state.getMultiLevelFile(), app.state.getMultiLevelManifest(),
                app.state.getCurrentLevelId(), app.editorHistory.undoEntries(), app.editorHistory.redoEntries(), app.editorHistory.version(), app.mapSession.savedFingerprint,
                app.state.getActiveTool(), app.state.getSelectedTokenId(), app.state.getSelectedLayer(), app.state.getSelectedLight(), app.state.getSelectedOverlayId(), app.state.getSelectedTextId(),
                Set.copyOf(app.state.getGroupKeys()), app.playerWindow.frozenPlayerProject, app.playerWindow.frozenPlayerProjectFile, app.playerWindow.frozenPlayerCamera,
                app.showScaleTestSquare, app.canvas.laserToolActive, app.canvas.pingArmed);
        app.playerWindow.closePlayerWindow();
        if (app.handoutWindow != null) {
            app.handoutWindow.close();
        }
        app.retainedLocalHandoutWindow = app.handoutWindow;
        app.handoutWindow = null;
        if (app.audioControls != null) {
            app.audioControls.engine().stopMusic();
            app.audioControls.engine().stopAllEffects();
            app.audioControls.closeOverlay();
        }
        if (app.localApi.server != null) {
            app.localApi.server.close();
            app.localApi.server = null;
        }
        app.mapSession.prefetchGeneration++;
        if (app.mapSession.adjacentPrefetch != null) {
            app.mapSession.adjacentPrefetch.close();
            app.mapSession.adjacentPrefetch = null;
        }
        // Keep the original object exclusively in the retained local context, even before assets finish loading.
        try {
            app.state.setProject(app.projectService.copy(app.state.getProject()));
            app.playerWindow.frozenPlayerProject = null;
            app.playerWindow.frozenPlayerProjectFile = null;
            app.playerWindow.frozenPlayerCamera = null;
            app.state.setProjectFile(null);
            app.state.setMultiLevelFile(null);
            app.state.setMultiLevelManifest(null);
            app.state.setCurrentLevelId(null);
            app.editorHistory.clearStacks();
            app.remoteSettingsLink = new RemoteSettingsLink(app.preferences, settingsConnection,
                    this::refreshRemoteSettings, app::status, Platform::runLater);
            remoteWorkspaceReplica = new RemoteWorkspaceReplica(settingsAwareConnection(connection), store, cache, () -> app.state.getProject(),
                    this::remoteWorkspaceGestureInProgress, this::cancelReplicaGesture,
                    this::displayRemoteReplica, app::status, Platform::runLater, workerExecutor);
            remoteWorkspaceReplica.setErrorHandler(app.remoteSession::reportRemoteError);
            app.remoteOperationLink = new RemoteOperationLink(
                    () -> connection.connected() && app.remoteSettingsLink != null && app.remoteSettingsLink.usable(),
                    connection::operation, connection::transfer, store, cache.resolve("operations"),
                    workerExecutor, Platform::runLater);
            app.remoteOperationLink.setErrorHandler(app.remoteSession::reportRemoteError);
            app.remoteOperationLink.setUploadObserver(app.remoteMaps::beginRemoteUploadBusy);
            app.remoteOperationLink.setProgressSource(() -> app.remoteSession.remoteConnectionController != null
                    && app.remoteSession.remoteConnectionController.active()
                    ? app.remoteSession.remoteConnectionController.transferProgress() : List.of());
            if (app.tokenBrowser != null) app.tokenBrowser.beginRemote(app.remoteOperationLink);
            if (app.audioControls == null) {
                app.audioControls = AudioControls.remoteReplica(app.preferences, () -> app.primaryStage, app.remoteOperationLink);
                app.remoteOnlyAudioControls = true;
            } else app.audioControls.beginRemote(app.remoteOperationLink);
            app.audioControls.setRemoteStatusHandler(app::status);
            app.attachAudioControls();
            if (app.mapBrowser != null) {
                app.mapBrowser.getProperties().put("remote.lifecycle", true);
                app.mapBrowser.setRemoteErrorHandler(app.remoteSession::reportRemoteError);
                app.mapBrowser.beginRemote(app.remoteMaps.remoteLibraryConnection());
            }
            var player = connection.player();
            var saves = connection.saves();
            if (saves != null) {
                app.remoteSaveLink = new RemoteSaveLink(saves, Platform::runLater, app::status);
            }
            if (player != null) {
                app.remotePlayerLink = new RemotePlayerLink(player, app.playerWindow::displayRemotePlayer,
                        app.playerWindow::receiveRemotePointer, app::status, Platform::runLater);
            }
            var handouts = connection.handouts();
            if (handouts != null) {
                app.remoteHandoutLink = new RemoteHandoutLink(handouts, store,
                        new RemoteHandouts.Artwork(store, cache.resolve("handouts")),
                        workerExecutor, Platform::runLater, snapshot -> {
                            app.ensureHandoutWindow(app.primaryStage);
                            app.handoutWindow.applySnapshot(snapshot);
                        }, (readOnly, message) -> {
                            if (app.handoutWindow != null) app.handoutWindow.remoteStatus(readOnly, message);
                        }, app::status);
                app.remoteHandoutLink.configureLibrary((library, thumbnails) -> app.handoutWindow.applyRemoteRecents(thumbnails, library.max()));
            }
            app.playerWindow.laserTrail.clear();
            app.playerWindow.receiveRemotePointer(RemotePlayerSession.Pointer.empty(null));
            app.playerWindow.refreshPlayerScreenSelector();
            remoteViewStamp = remoteViewStamp();
            remoteWorkspaceReplica.tick();
            return remoteWorkspaceReplica;
        } catch (IOException | RuntimeException failure) {
            endRemoteReplica();
            throw new IllegalStateException("Could not enter remote control; the local workspace was restored.", failure);
        }
    }

    void endRemoteReplica() {
        if (app.remoteMaps.queuedMapOperation != null) app.remoteMaps.queuedMapOperation.result().completeExceptionally(
                new IOException("Remote workspace closed before the map operation was confirmed."));
        app.remoteMaps.queuedMapOperation = null;
        app.remoteMaps.preparingRemoteMapOperation = false;
        app.remoteMaps.remoteLevelStamp = null;
        app.remoteMaps.endRemoteMapBusy();
        remoteDmCameras.clear();
        if (app.remoteMaps.remoteBusyDialog != null) app.remoteMaps.remoteBusyDialog.close();
        if (app.remoteMaps.remoteTransferOverlay != null) app.remoteMaps.remoteTransferOverlay.update(null);
        if (app.remoteOperationLink != null) {
            app.remoteOperationLink.close();
            app.remoteOperationLink = null;
        }
        app.remoteSaveQueued = false;
        app.remoteSaveContext = null;
        if (app.remoteSaveLink != null) {
            app.remoteSaveLink.close();
            app.remoteSaveLink = null;
        }
        if (app.remoteHandoutLink != null) {
            app.remoteHandoutLink.close();
            app.remoteHandoutLink = null;
        }
        if (retainedLocalWorkspace != null) {
            if (app.handoutWindow != null) app.handoutWindow.close();
            app.handoutWindow = app.retainedLocalHandoutWindow;
            app.retainedLocalHandoutWindow = null;
        }
        if (app.remotePlayerLink != null) {
            app.remotePlayerLink.close();
            app.remotePlayerLink = null;
        }
        if (remoteWorkspaceReplica != null) {
            remoteWorkspaceReplica.close();
            remoteWorkspaceReplica = null;
        }
        if (app.remoteSettingsLink != null) {
            app.remoteSettingsLink.close();
            app.remoteSettingsLink = null;
        }
        if (app.audioControls != null) {
            app.audioControls.endRemote();
            if (app.remoteOnlyAudioControls) {
                app.audioControls.shutdown();
                if (app.mapCenter != null) app.mapCenter.getChildren().remove(app.audioControls.overlayLayer());
                if (app.applicationStatusBar != null && app.audioStatusSection != null) app.applicationStatusBar.getChildren().remove(app.audioStatusSection);
                app.audioControls = null;
                app.audioStatusSection = null;
                app.controls.registerAudioApiControls();
                app.remoteOnlyAudioControls = false;
            } else app.attachAudioControls();
        }
        if (retainedLocalWorkspace == null) {
            return;
        }
        app.imageImport.cancelImageAdds();
        cancelReplicaGesture();
        var local = retainedLocalWorkspace;
        retainedLocalWorkspace = null;
        app.state.setProject(local.project());
        app.playerWindow.frozenPlayerProject = local.frozenProject();
        app.playerWindow.frozenPlayerProjectFile = local.frozenFile();
        app.playerWindow.frozenPlayerCamera = local.frozenCamera();
        app.showScaleTestSquare = local.scaleTest();
        app.state.setProjectFile(local.file());
        app.state.setMultiLevelFile(local.manifestFile());
        app.state.setMultiLevelManifest(local.manifest());
        app.state.setCurrentLevelId(local.levelId());
        app.editorHistory.restore(local.undo(), local.redo(), local.historyVersion());
        app.mapSession.savedFingerprint = local.savedFingerprint();
        app.state.setActiveTool(local.tool());
        app.canvas.laserToolActive = local.laserTool();
        app.canvas.pingArmed = local.pingTool();
        if (app.controls.laserToggle != null) app.controls.laserToggle.setSelected(app.canvas.laserToolActive);
        if (app.controls.pingToggle != null) app.controls.pingToggle.setSelected(app.canvas.pingArmed);
        app.indicators.updateToolChip();
        app.canvas.updateCanvasCursor();
        app.state.setSelectedTokenId(local.tokenId());
        app.state.setSelectedLayer(local.layer());
        app.state.setSelectedLight(local.light());
        app.state.setSelectedOverlayId(local.overlayId());
        app.state.setSelectedTextId(local.textId());
        app.state.getGroupKeys().addAll(local.group());
        remoteDisplayedContext = null;
        remoteEditLabel = null;
        remoteViewStamp = null;
        displayedRemoteHistory = null;
        if (app.controls.undoButton != null) {
            app.controls.undoButton.setTooltip(new Tooltip("Undo (Ctrl+Z)"));
            app.controls.redoButton.setTooltip(new Tooltip("Redo (Ctrl+Y)"));
            app.controls.undoButton.setDisable(false);
            app.controls.redoButton.setDisable(false);
        }
        app.lightingEngine.reset();
        app.editorHistory.feedback().clear();
        app.controls.syncControlsFromProject();
        app.playerWindow.refreshPlayerScreenSelector();
        app.playerWindow.syncPlayerWindowToggle();
        if (app.controls.scaleTestToggle != null) app.controls.scaleTestToggle.setSelected(app.showScaleTestSquare);
        app.multiLevel.updateLevelSwitcher();
        app.mapSession.updateWindowTitle();
        if (app.mapBrowser != null) {
            app.mapBrowser.endRemote();
            app.mapBrowser.getProperties().remove("remote.lifecycle");
            app.mapBrowser.updateCurrentMap();
        }
        if (!app.stopping) {
            app.localApi.applySettings();
            app.mapSession.scheduleAdjacentPrefetch();
        }
        app.status("Returned to the local workspace. Local player output and audio remain stopped.");
    }

    void refreshRemoteSettings() {
        SettingsWindow.refresh(app.preferences);
        app.controls.applySectionVisibility();
        app.playerWindow.applyPlayerGridSetting();
        app.atmosphere.syncWeatherIndoorsToggle();
        app.controls.applyApiUrlOptionVisibility();
        app.playerWindow.refreshPlayerScreenSelector();
        boolean wasSyncing = app.controls.syncingControls;
        app.controls.syncingControls = true;
        try {
            if (app.controls.screenInchesSpinner != null) app.controls.screenInchesSpinner.getValueFactory().setValue(app.playerWindow.loadScreenDiagonal());
            if (app.controls.tileInchesSpinner != null) app.controls.tileInchesSpinner.getValueFactory().setValue(
                    app.preferences.getDouble(DungeonMasterMapToolApplication.PREF_TILE_INCHES, 1.0));
        } finally {
            app.controls.syncingControls = wasSyncing;
        }
        app.synchronizeAudioControls();
    }

    RemoteWorkspaceReplica.Connection settingsAwareConnection(RemoteWorkspaceReplica.Connection workspace) {
        return new RemoteWorkspaceReplica.Connection() {
            @Override public CompletableFuture<RemoteOperations.Reply> operation(
                    RemoteOperations.Query query) {
                return workspace.operation(query);
            }

            @Override public Supplier<CompletableFuture<RemoteMapCatalog.Listing>> maps() {
                return workspace.maps();
            }
            @Override public RemoteSaveLink.Connection saves() { return workspace.saves(); }
            @Override public RemoteHandoutLink.Connection handouts() { return workspace.handouts(); }
            @Override public RemotePlayerLink.Connection player() { return workspace.player(); }
            @Override public boolean connected() {
                return workspace.connected() && app.remoteSettingsLink.usable();
            }
            @Override public boolean ready() {
                return workspace.ready() && (app.remotePlayerLink == null || app.remotePlayerLink.state() != null
                        && workspace.latest() != null
                        && app.remotePlayerLink.state().contextId().equals(workspace.latest().contextId()))
                        && (app.remoteHandoutLink == null || app.remoteHandoutLink.hasBaseline());
            }
            @Override public String unavailableReason() { return workspace.unavailableReason(); }
            @Override public RemoteWorkspaceAuthority.State latest() { return workspace.latest(); }
            @Override public CompletableFuture<RemoteWorkspaceAuthority.Result> send(
                    RemoteWorkspaceAuthority.Request request) { return workspace.send(request); }
            @Override public CompletableFuture<RemoteAssetStore.AssetDescriptor> transfer(
                    RemoteAssetTransfer.Direction direction, RemoteAssetStore.AssetDescriptor asset) {
                return workspace.transfer(direction, asset);
            }
            @Override public void close() { workspace.close(); }
        };
    }

    boolean remoteEditsReady() {
        return remoteWorkspaceReplica != null && app.remoteSettingsLink.usable() && remoteWorkspaceReplica.canEdit();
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
        app.playerWindow.laserActive = false;
        app.playerWindow.laserTrail.clear();
        app.playerWindow.remoteLaserActive = false;
        app.playerWindow.remoteLaserTrail.clear();
        app.tokenEditing.draggingToken = app.tokenEditing.resizingToken = app.tokenEditing.rotatingToken = false;
        app.imageLayers.draggingLayer = app.imageLayers.resizingLayer = app.lightEditing.draggingLight = false;
        app.overlayEditing.draggingOverlay = app.overlayEditing.resizingOverlay = app.textEditing.draggingText = false;
        app.groupSelection.draggingGroup = app.playerViewport.draggingPlayerViewport = app.canvas.panningDmCamera = app.fogEditing.fogDragging = false;
        app.canvas.canvasMouseDown = false;
        app.textEditing.resizingTextHandle = -1;
        app.wallEditing.draftWall = null;
        app.overlayEditing.draftOverlay = null;
        app.textEditing.draftText = null;
        app.overlayEditing.overlayStyleBefore = null;
        app.textEditing.editingTextId = null;
        app.textEditing.editingTextBefore = null;
        app.textEditing.editingTextIsNew = false;
        app.groupSelection.groupStartPositions = null;
        app.groupSelection.nudgeStartPositions = null;
        app.groupSelection.nudgeArrowKeys.clear();
        app.state.getGroupKeys().clear();
        if (app.textEditing.textEditor != null) {
            app.textEditing.textEditor.hide();
        }
        app.renderer.setEditingTextBoxId(null);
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
        applyingReplica = true;
        try {
            boolean contextChanged = !shown.contextId().equals(remoteDisplayedContext);
            if (contextChanged) {
                cancelReplicaGesture();
                if (remoteDisplayedContext != null) rememberRemoteDmCamera(app.state.getProject());
                app.state.setProject(shown.project());
                restoreRemoteDmCamera(app.state.getProject());
                app.remoteMaps.endRemoteMapBusy();
                app.state.setProjectFile(null);
                app.state.setSelectedTokenId(null);
                app.state.setSelectedOverlayId(null);
                app.state.setSelectedTextId(null);
                app.state.setSelectedLayer(null);
                app.state.setSelectedLight(null);
                remoteDisplayedContext = shown.contextId();
                app.lightingEngine.reset();
                app.editorHistory.feedback().clear();
            } else {
                var before = RemoteProjectDocument.capture(app.state.getProject()).parts();
                var after = RemoteProjectDocument.capture(shown.project()).parts();
                Set<String> changed = new LinkedHashSet<>(before.keySet());
                changed.addAll(after.keySet());
                changed.removeIf(key -> Objects.equals(before.get(key), after.get(key)));
                RemoteProjectChanges.apply(app.state.getProject(), shown.project(), changed);
                app.state.setSelectedLayer(app.state.getSelectedLayer() == null ? null : app.imageLayers.findLayerById(app.state.getSelectedLayer().getId()));
                app.state.setSelectedLight(app.state.getSelectedLight() == null ? null : app.lightEditing.findLightById(app.state.getSelectedLight().getId()));
                if (app.tokenEditing.findToken(app.state.getSelectedTokenId()) == null) app.state.setSelectedTokenId(null);
                if (app.textEditing.findTextBox(app.state.getSelectedTextId()) == null) app.state.setSelectedTextId(null);
                if (app.overlayEditing.findOverlay(app.state.getSelectedOverlayId()) == null) app.state.setSelectedOverlayId(null);
                app.state.getGroupKeys().removeIf(key -> app.groupSelection.groupPosition(key) == null);
            }
            app.lightingEngine.updateReplica(app.state.getProject());
            app.fogEditing.roomBarrier = null;
            app.fogEditing.roomPreview = null;
            app.renderer.invalidatePlayerLayerCaches();
            app.controls.syncControlsFromProject();
            if (app.mapBrowser != null) app.mapBrowser.remoteContext(shown.contextId());
            remoteViewStamp = remoteViewStamp();
        } finally {
            applyingReplica = false;
        }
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
                || remoteWorkspaceGestureInProgress() || !remoteEditsReady()) {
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
        app.remoteSettingsLink.tick();
        app.remoteMaps.updateRemoteBusyProgress();
        if (app.remoteOperationLink != null) app.remoteOperationLink.tick();
        if (app.tokenBrowser != null) app.tokenBrowser.tickRemote();
        if (app.audioControls != null) app.audioControls.tickRemote();
        if (app.mapBrowser != null) {
            app.mapBrowser.tickRemote();
            String stamp = app.mapBrowser.remoteCurrentLevelId() + ":" + app.mapBrowser.remoteLevels();
            if (!stamp.equals(app.remoteMaps.remoteLevelStamp)) {
                app.remoteMaps.remoteLevelStamp = stamp;
                app.multiLevel.updateLevelSwitcher();
            }
        }
        app.remoteMaps.flushRemoteMapOperation();
        if (!remoteEditsReady()) {
            remoteWorkspaceReplica.tick();
        }
        flushReplicaCommit();
        if (remoteWorkspaceReplica.canEdit() && !remoteWorkspaceGestureInProgress()
                && !Objects.equals(remoteViewStamp, remoteViewStamp())) {
            requestReplicaCommit("Change player view");
        }
        remoteWorkspaceReplica.tick();
        if (app.remotePlayerLink != null) app.remotePlayerLink.tick(remoteDisplayedContext,
                remoteEditsReady() ? app.playerWindow.localLaserPoint() : null);
        if (app.remoteHandoutLink != null) app.remoteHandoutLink.tick();
        if (app.remoteSaveLink != null) {
            app.remoteSaveLink.tick();
            app.mapSession.flushRemoteSave();
        }
        var accepted = remoteWorkspaceReplica.accepted();
        if (app.controls.undoButton != null && accepted != null) {
            var history = accepted.history();
            if (!history.equals(displayedRemoteHistory)) {
                displayedRemoteHistory = history;
                app.controls.undoButton.setTooltip(new Tooltip(remoteHistoryDescription("Undo", history.undo())));
                app.controls.redoButton.setTooltip(new Tooltip(remoteHistoryDescription("Redo", history.redo())));
            }
            app.controls.undoButton.setDisable(!remoteEditsReady() || history.undo() == null);
            app.controls.redoButton.setDisable(!remoteEditsReady() || history.redo() == null);
        }
    }

    static String remoteHistoryDescription(String operation, RemoteWorkspaceAuthority.HistoryEntry entry) {
        return entry == null ? "Nothing to " + operation.toLowerCase(Locale.ROOT)
                : operation + ": " + entry.label() + " (" + (entry.origin() == RemoteWorkspaceAuthority.Origin.HOST
                ? "Host" : "Remote") + ")";
    }

    RemoteWorkspaceHost beginRemoteWorkspace(RemoteAssetStore store, Path cache,
                                            Executor workerExecutor) {
        if (!Platform.isFxApplicationThread() || remoteWorkspaceHost != null || app.preferences.usesHostSettings()) {
            throw new IllegalStateException("Only a standalone host can start an application-owned remote workspace.");
        }
        app.groupSelection.finishNudge();
        app.playerViewport.finishPlayerViewportDrag();
        app.textEditing.commitTextEdit();
        if (remoteWorkspaceGestureInProgress()) {
            throw new IllegalStateException("Finish the current edit before starting remote hosting.");
        }
        app.lightingEngine.update(app.state.getProject());
        app.state.getProject().getViews().setPlayerFrozen(app.playerWindow.frozenPlayerProject != null);
        remoteViewStamp = remoteViewStamp();
        remoteCommitPending = false;
        remoteWorkspaceHost = new RemoteWorkspaceHost(() -> app.state.getProject(), () -> app.state.getProjectFile(),
                this::remoteProtectedTargets, this::applyRemoteWorkspaceCommit, store, cache,
                Platform::runLater, workerExecutor, app::status, () -> {
                    flushRemoteWorkspaceCommit();
                    return !remoteCommitPending && !app.state.isIoBusy() && !remoteModalShowing();
                }, (before, after) -> new LightingEngine().completeCommittedEdit(before, after));
        remoteWorkspaceHost.configureHistory(() -> new RemoteWorkspaceAuthority.History(app.editorHistory.version(),
                remoteHistoryEntry(app.editorHistory.peekUndo()), remoteHistoryEntry(app.editorHistory.peekRedo())), operation -> {
            applyingRemoteWorkspace = true;
            try {
                if (operation == RemoteWorkspaceAuthority.Operation.UNDO) {
                    app.editorHistory.undo();
                } else {
                    app.editorHistory.redo();
                }
            } finally {
                applyingRemoteWorkspace = false;
            }
        });
        app.remotePlayerHost = new RemotePlayerSession(() -> remoteWorkspaceHost.state().contextId(),
                app.playerWindow::capturePlayerOutput, app.playerWindow::localLaserPoint, app.playerWindow::receiveRemotePointer,
                request -> {
                    switch (request.action()) {
                        case WINDOW -> { if (request.enabled()) app.playerWindow.openPlayerWindow(); else app.playerWindow.closePlayerWindow(); }
                        case SCALE_TEST -> {
                            app.showScaleTestSquare = request.enabled();
                            if (app.controls.scaleTestToggle != null) app.controls.scaleTestToggle.setSelected(app.showScaleTestSquare);
                        }
                        case SCREEN -> {
                            app.preferences.putInt(DungeonMasterMapToolApplication.PREF_PLAYER_SCREEN_INDEX, request.screenIndex());
                            app.playerWindow.refreshPlayerScreenSelector();
                        }
                    }
                    app.lastInputNanos = System.nanoTime();
                }, () -> !app.stopping && !app.state.isIoBusy() && !remoteModalShowing() && !app.playerViewport.draggingPlayerViewport);
        remoteWorkspaceHost.configurePlayer(app.remotePlayerHost);
        app.remoteHandoutHost = new RemoteHandoutSession(
                () -> app.handoutWindow == null
                        ? new HandoutWindow.Snapshot(List.of(), 0, false, false, null) : app.handoutWindow.snapshot(),
                snapshot -> {
                    if (snapshot.shown() && !app.playerWindow.playerOutputVisible()) {
                        throw new IllegalStateException("Open the host player window before showing handouts.");
                    }
                    app.ensureHandoutWindow(app.primaryStage);
                    app.handoutWindow.applySnapshot(snapshot);
                    app.lastInputNanos = System.nanoTime();
                }, new RemoteHandouts.Artwork(store, cache.resolve("handouts")),
                RecentHandouts.worker(), Platform::runLater, app::status);
        var existingRecents = app.handoutWindow == null ? null : app.handoutWindow.recentStore();
        Path handoutSettingsFile = app.preferences.getFile();
        app.remoteHandoutLibrary = new RemoteHandoutLibrary(
                existingRecents == null ? () -> RecentHandouts.open(handoutSettingsFile) : () -> existingRecents,
                store, cache.resolve("recent-handouts"));
        app.remoteHandoutHost.configureLibrary(app.remoteHandoutLibrary, () -> Tuning.HANDOUT_RECENT_MAX.get());
        remoteWorkspaceHost.configureHandouts(app.remoteHandoutHost);
        var saveHost = remoteWorkspaceHost;
        saveHost.configureOperations(new RemoteOperations(Platform::runLater));
        var tokens = new RemoteTokens(
                () -> app.tokenLibrary, store, cache.resolve("tokens"), workerExecutor, Platform::runLater,
                app.tokenEditing::tokenDefinitionChanged);
        if (app.tokenBrowser != null) tokens.setLibraryChanged(app.tokenBrowser::refresh);
        saveHost.operations().register("tokens", tokens);
        var audio = new RemoteAudio(
                () -> Tuning.AUDIO_ENABLED.get() ? app.audioControls : null,
                store, cache.resolve("audio"), workerExecutor, Platform::runLater, app::status);
        audio.configureSettings(app.preferences);
        saveHost.operations().register("audio", audio);
        saveHost.operations().register("actorLights", new RemoteActorLights(
                () -> saveHost.state().contextId(), (lightId, expected, settings) -> {
                    app.groupSelection.finishNudge();
                    flushRemoteWorkspaceCommit();
                    if (app.stopping || app.state.isIoBusy() || remoteCommitPending || remoteWorkspaceGestureInProgress() || remoteModalShowing())
                        throw new IOException("The host is finishing an edit; wait and reopen the token menu.");
                    var token = app.lightEditing.equipmentLightToken(lightId);
                    if (token == null || !expected.equals(Campaign.ActorLightSettings.from(token.getEquipmentLight(),
                            app.state.getProject().getMap().getGrid().getPixelsPerCell())))
                        throw new IOException("The character light changed; reopen the token menu.");
                    app.lightEditing.setCharacterLight(lightId, settings, "Change character light");
                }));
        saveHost.operations().register("workspace", new RemoteOperations.Endpoint() {
            @Override public CompletableFuture<JsonNode> query(
                    String action, JsonNode payload) {
                if (!"state".equals(action)) return CompletableFuture.failedFuture(
                        new IOException("Unknown host workspace query."));
                var state = saveHost.state();
                var value = JsonMappers.create().createObjectNode();
                value.put("context", state.contextId().toString()).put("revision", state.revision())
                        .put("historyVersion", app.editorHistory.version())
                        .put("saved", app.state.getProjectFile() != null).put("hasContent", app.mapSession.hasContent(app.state.getProject()));
                return CompletableFuture.completedFuture(value);
            }
            @Override public CompletableFuture<JsonNode> execute(
                    String action, JsonNode payload) {
                return CompletableFuture.failedFuture(new IOException("Use an explicit host map operation."));
            }
        });
        app.remoteMapsHost = new RemoteMaps(
                () -> new RemoteMapCatalog.Source(app.mapLibrary, app.mapSession.openMapFile(),
                        app.state.getProjectFile() == null ? "Unsaved new map" : app.mapSession.currentSaveTarget().displayName(),
                        saveHost.state().contextId()),
                () -> new RecentMaps(app.preferences).snapshot(), store, workerExecutor, Platform::runLater,
                request -> app.remoteMaps.executeRemoteMapRequest(request, store, cache.resolve("map-files")));
        saveHost.operations().register("maps", app.remoteMapsHost);
        saveHost.configureSaves(new RemoteSaves(saveHost::state,
                () -> new RemoteSaves.Target(app.state.getProjectFile() != null,
                        app.state.getProjectFile() == null ? "New map" : app.mapSession.currentSaveTarget().displayName(),
                        app.mapLibrary.getRoot().toString()),
                () -> saveHost.ready() && !remoteWorkspaceGestureInProgress(),
                app.mapSession::saveRemoteSnapshot, Platform::runLater));
        saveHost.configureMaps(new RemoteMapCatalog(
                () -> new RemoteMapCatalog.Source(app.mapLibrary, app.mapSession.openMapFile(),
                        app.state.getProjectFile() == null ? "Unsaved new map" : app.mapSession.currentSaveTarget().displayName(),
                        saveHost.state().contextId()),
                workerExecutor, Platform::runLater));
        return remoteWorkspaceHost;
    }

    static RemoteWorkspaceAuthority.HistoryEntry remoteHistoryEntry(EditorHistory.Action action) {
        return action == null ? null : new RemoteWorkspaceAuthority.HistoryEntry(action.label(), action.origin());
    }

    void endRemoteWorkspace() {
        app.remoteMapsHost = null;
        app.remoteHandoutHost = null;
        app.remoteHandoutLibrary = null;
        app.remotePlayerHost = null;
        app.playerWindow.receiveRemotePointer(RemotePlayerSession.Pointer.empty(null));
        if (remoteWorkspaceHost != null) {
            remoteWorkspaceHost.close();
            remoteWorkspaceHost = null;
        }
        remoteCommitPending = false;
        remoteControlsPending = false;
        remoteViewStamp = null;
    }

    void requestRemoteWorkspaceCommit() {
        if (remoteWorkspaceReplica != null) {
            requestReplicaCommit("Change workspace");
            return;
        }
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
                || remoteWorkspaceGestureInProgress()) {
            return;
        }
        app.lightingEngine.update(app.state.getProject());
        remoteWorkspaceHost.committed();
        remoteCommitPending = false;
        remoteViewStamp = remoteViewStamp();
    }

    void remoteWorkspaceFrameBoundary() {
        if (remoteWorkspaceHost == null || applyingRemoteWorkspace || remoteWorkspaceGestureInProgress()) {
            return;
        }
        if (!Objects.equals(remoteViewStamp, remoteViewStamp())) {
            remoteCommitPending = true;
        }
        flushRemoteWorkspaceCommit();
        if (remoteControlsPending) {
            remoteControlsPending = false;
            app.controls.syncControlsFromProject();
        }
    }

    record RemoteViewStamp(FogMask mask, long fogVersion, double x, double y, double zoom,
                                   double zoomStep, boolean frozen) {
    }

    boolean remoteWorkspaceGestureInProgress() {
        return app.canvas.interactionInProgress() || app.groupSelection.draggingGroup || app.groupSelection.nudgeStartPositions != null || app.textEditing.editingTextId != null
                || app.overlayEditing.overlayStyleBefore != null
                || Stream.of(app.atmosphere.ambientBrightnessSlider, app.atmosphere.lightTintSlider, app.atmosphere.brightCoreSlider,
                        app.atmosphere.weatherIntensitySlider, app.atmosphere.lightningIntervalSlider, app.controls.playerZoomSlider, app.controls.overlayAlphaSlider)
                .anyMatch(slider -> slider != null && slider.isValueChanging());
    }

    boolean remoteModalShowing() {
        return Window.getWindows().stream().anyMatch(window -> window.isShowing()
                && window instanceof Stage stage && stage.getModality() != Modality.NONE);
    }

    Set<String> remoteProtectedTargets() {
        Set<String> targets = new LinkedHashSet<>();
        if ((app.tokenEditing.draggingToken || app.tokenEditing.resizingToken || app.tokenEditing.rotatingToken) && app.state.getSelectedTokenId() != null) {
            targets.add("tokens:" + app.state.getSelectedTokenId());
        }
        if ((app.imageLayers.draggingLayer || app.imageLayers.resizingLayer) && app.state.getSelectedLayer() != null) {
            targets.add("imageLayers:" + app.state.getSelectedLayer().getId());
        }
        if (app.lightEditing.draggingLight && app.state.getSelectedLight() != null) {
            targets.add("lights:" + app.state.getSelectedLight().getId());
            targets.add("fog:geometry");
        }
        if ((app.overlayEditing.draggingOverlay || app.overlayEditing.resizingOverlay || app.overlayEditing.overlayStyleBefore != null) && app.state.getSelectedOverlayId() != null) {
            targets.add("overlays:" + app.state.getSelectedOverlayId());
            targets.add("fog:geometry");
        }
        if ((app.textEditing.draggingText || app.textEditing.resizingTextHandle >= 0) && app.state.getSelectedTextId() != null) {
            targets.add("textBoxes:" + app.state.getSelectedTextId());
        }
        if (app.textEditing.editingTextId != null) {
            targets.add("textBoxes:" + app.textEditing.editingTextId);
        }
        if (app.fogEditing.fogDragging) {
            targets.add("fog:geometry");
        }
        if (app.playerViewport.draggingPlayerViewport || (app.controls.playerZoomSlider != null && app.controls.playerZoomSlider.isValueChanging())) {
            targets.add("views:playerCamera");
            targets.add("views:playerZoomStep");
        }
        if (app.groupSelection.draggingGroup && app.groupSelection.groupStartPositions != null) {
            app.groupSelection.groupStartPositions.keySet().forEach(key -> addRemoteMovementTarget(targets, key));
        }
        if (app.groupSelection.nudgeStartPositions != null) {
            app.groupSelection.nudgeStartPositions.keySet().forEach(key -> addRemoteMovementTarget(targets, key));
        }
        protectRemoteSlider(targets, app.atmosphere.ambientBrightnessSlider, "lighting:ambientBrightness");
        protectRemoteSlider(targets, app.atmosphere.lightTintSlider, "lighting:lightTint");
        protectRemoteSlider(targets, app.atmosphere.brightCoreSlider, "lighting:brightCore");
        protectRemoteSlider(targets, app.atmosphere.weatherIntensitySlider, "project:weather");
        protectRemoteSlider(targets, app.atmosphere.lightningIntervalSlider, "project:weather");
        if (targets.contains("fog:geometry")) {
            targets.add("fog:enabled");
            targets.add("fog:maskResolution");
        }
        return targets;
    }

    static void protectRemoteSlider(Set<String> targets, Slider slider, String target) {
        if (slider != null && slider.isValueChanging()) {
            targets.add(target);
        }
    }

    static void addRemoteMovementTarget(Set<String> targets, String key) {
        String[] parts = key.split(":", 2);
        String group = switch (parts[0]) {
            case "token" -> "tokens";
            case "layer" -> "imageLayers";
            case "light" -> "lights";
            case "overlay" -> "overlays";
            case "text" -> "textBoxes";
            default -> throw new IllegalArgumentException("Unknown editor movement target.");
        };
        targets.add(group + ":" + parts[1]);
        if (group.equals("lights") || group.equals("overlays")) {
            targets.add("fog:geometry");
        }
    }

    void applyRemoteWorkspaceCommit(RemoteWorkspaceAuthority.Commit commit) {
        applyingRemoteWorkspace = true;
        try {
            applyRemoteWorkspaceState(commit.after(), commit.targets());
            app.editorHistory.push(new EditorHistory.Action("Remote: " + commit.label(),
                    () -> applyRemoteWorkspaceState(commit.after(), commit.targets()),
                    () -> applyRemoteWorkspaceState(commit.before(), commit.targets()), commit.origin()));
        } finally {
            applyingRemoteWorkspace = false;
        }
    }

    void applyRemoteWorkspaceState(DmProject state, Set<String> targets) {
        DmProject freezeSnapshot = null;
        boolean freezeChanged = targets.contains("views:playerFrozen")
                && state.getViews().isPlayerFrozen() != (app.playerWindow.frozenPlayerProject != null);
        if (freezeChanged && state.getViews().isPlayerFrozen()) {
            try {
                freezeSnapshot = app.projectService.copy(state);
            } catch (IOException failure) {
                throw new IllegalArgumentException("Could not prepare the frozen player output.", failure);
            }
        }
        RemoteProjectChanges.apply(app.state.getProject(), state, targets);
        if (freezeChanged) {
            if (freezeSnapshot == null) {
                app.playerWindow.setPlayerFrozen(false);
            } else {
                app.playerWindow.frozenPlayerProject = freezeSnapshot;
                app.playerWindow.frozenPlayerProjectFile = app.state.getProjectFile();
                app.playerWindow.frozenPlayerCamera = app.playerWindow.copyCamera(state.getViews().getPlayerCamera());
                app.playerWindow.playerRenderer.setWeatherFrozen(true);
                app.playerWindow.playerLightingEngine.reset();
                app.playerWindow.updatePlayerOutputStatus();
            }
        }
        if (targets.stream().anyMatch(target -> target.startsWith("fog:") || target.startsWith("fogBits:"))) {
            app.lightingEngine.acceptCommittedState(app.state.getProject());
        }
        app.fogEditing.roomBarrier = null;
        app.fogEditing.roomPreview = null;
        app.state.setSelectedLayer(app.state.getSelectedLayer() == null ? null : app.imageLayers.findLayerById(app.state.getSelectedLayer().getId()));
        app.state.setSelectedLight(app.state.getSelectedLight() == null ? null : app.lightEditing.findLightById(app.state.getSelectedLight().getId()));
        if (app.tokenEditing.findToken(app.state.getSelectedTokenId()) == null) {
            app.state.setSelectedTokenId(null);
        }
        if (app.overlayEditing.findOverlay(app.state.getSelectedOverlayId()) == null) {
            app.state.setSelectedOverlayId(null);
        }
        if (app.textEditing.findTextBox(app.state.getSelectedTextId()) == null) {
            app.state.setSelectedTextId(null);
        }
        app.state.getGroupKeys().removeIf(key -> app.groupSelection.groupPosition(key) == null);
        app.renderer.invalidatePlayerLayerCaches();
        app.playerWindow.playerRenderer.invalidatePlayerLayerCaches();
        if (remoteWorkspaceGestureInProgress()) {
            remoteControlsPending = true;
        } else {
            app.controls.syncControlsFromProject();
        }
        remoteViewStamp = remoteViewStamp();
    }

    void changeRemoteHistory(RemoteWorkspaceAuthority.Operation operation) {
        app.finishGesturesForHistory();
        if (!remoteEditsReady() || remoteWorkspaceGestureInProgress()) {
            app.status("Finish the current edit and wait for host confirmation before changing shared history.");
            return;
        }
        var history = remoteWorkspaceReplica.accepted().history();
        var entry = operation == RemoteWorkspaceAuthority.Operation.UNDO ? history.undo() : history.redo();
        if (entry == null) {
            app.status(operation == RemoteWorkspaceAuthority.Operation.UNDO ? "Nothing to undo." : "Nothing to redo.");
            return;
        }
        remoteWorkspaceReplica.history(operation);
    }
}
