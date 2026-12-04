package dmmt;

import dmmt.app.editor.EditorTool;
import dmmt.log.Log;
import dmmt.model.DmProject;
import dmmt.online.ActorTokenArtwork;
import dmmt.remote.RemotePlayerSession;
import dmmt.service.FogService;
import dmmt.service.Tuning;
import java.io.IOException;
import java.nio.file.Path;

/**
 * Makes another map the open one: settles online players and gestures on the old map, installs the new map and its
 * file or level, resets every editing state and history, and refreshes the controls, online play and the remote
 * workspace. Runs on the JavaFX application thread.
 */
final class MapActivation {
    private static final Log LOG = Log.of(DungeonMasterMapToolApplication.class);
    private final DungeonMasterMapToolApplication app;

    MapActivation(DungeonMasterMapToolApplication app) {
        this.app = app;
    }

    /**
     * Opens {@code next}, read from {@code file} (or a level of a multilevel map); throws {@link IllegalStateException}
     * when the players' map could not be saved first.
     */
    void activate(DmProject next, Path file, MapSessionController.LevelContext level) {
        if (app.measuring.measureDraft != null) app.measuring.cancelMeasureDraft();
        app.measuring.measurementDrag = null;
        app.state.setSelectedMeasurementId(null);
        next = settleOnlinePlayers(next, file, level);
        LOG.info("Activating map {}{}", file, level == null ? "" : " (level " + level.levelId() + " of " + level.manifestFile() + ")");
        stopBackgroundWork();
        app.groupSelection.finishNudge();
        app.playerViewport.finishPlayerViewportDrag();
        app.textEditing.commitTextEdit();
        if (app.playerWindow.frozenPlayerProject == null) {
            app.playerWindow.capturePlayerTransition();
        }
        install(next, file, level);
        resetEditing();
        refreshAfterSwitch();
    }

    /**
     * Saves the map online players are on and, when hosting, returns the parked copy of the map players are going back
     * to instead of {@code next}.
     */
    private DmProject settleOnlinePlayers(DmProject next, Path file, MapSessionController.LevelContext level) {
        OnlineMapCoordinator onlineMaps = app.onlineMaps;
        try {
            onlineMaps.prepareOnlineMapSwitch(next, file, level);
        } catch (IOException ex) {
            onlineMaps.reportOnlineMapFailure("Could not save the players' map", ex);
            throw new IllegalStateException("Could not save the players' map: " + ex.getMessage(), ex);
        }
        if (onlineMaps.onlineHosted() && app.state.getProject() != null && next != app.state.getProject()) {
            OnlineMapCoordinator.ParkedOnlineMap returning = onlineMaps.parkedOnlineMap(file, level, next);
            if (returning != null) {
                next = returning.map.project();
                if (level != null && level.manifest().getShared() != null) {
                    app.mapLibrary.multiLevels().applyShared(level.manifest().getShared(), next);
                }
                onlineMaps.onlinePlayerMaps.remove(returning.map.key());
            }
            if (Tuning.ONLINE_AUTO_PULL_PLAYERS.get()) onlineMaps.clearOnlinePlayerMaps();
        }
        return next;
    }

    /** Stops prefetching neighbours and level previews and adding images, which all belong to the old map. */
    private void stopBackgroundWork() {
        if (app.remoteMapsHost != null) app.remoteMapsHost.invalidate();
        app.mapSession.prefetchGeneration++;
        app.imageImport.cancelImageAdds();
        if (app.mapSession.adjacentPrefetch != null) {
            app.mapSession.adjacentPrefetch.close();
            app.mapSession.adjacentPrefetch = null;
        }
        app.multiLevel.levelPreviews.clear();
    }

    private void install(DmProject next, Path file, MapSessionController.LevelContext level) {
        var state = app.state;
        state.setProject(next);
        if (app.onlinePanel != null && app.onlinePanel.selectedCampaign() != null) {
            ActorTokenArtwork.synchronize(state.getProject(), app.onlinePanel.selectedCampaign(), app.onlineController.store());
        }
        state.setSelectedTokenId(null);
        app.tokenEditing.tokenDragBefore = null;
        app.tokenEditing.draggingToken = false;
        app.tokenEditing.resizingToken = false;
        app.tokenEditing.rotatingToken = false;
        state.getProject().getViews().setPlayerFrozen(false);
        state.setProjectFile(file);
        state.setMultiLevelFile(level == null ? null : level.manifestFile());
        state.setMultiLevelManifest(level == null ? null : level.manifest());
        state.setCurrentLevelId(level == null ? null : level.levelId());
        app.multiLevel.updateLevelSwitcher();
        new FogService().ensureMask(state.getProject());
        app.mapSession.centerUnsetCameras(state.getProject());
        app.lightingEngine.reset();
    }

    /** Clears the selection, drafts and drags of the old map and starts a fresh history. */
    private void resetEditing() {
        var state = app.state;
        app.fogEditing.roomBarrier = null;
        app.fogEditing.roomPreview = null;
        app.pointer.geometryPreviewHover = false;
        app.groupSelection.clearGroup();
        state.setSelectedLayer(null);
        state.setSelectedLight(null);
        state.setSelectedOverlayId(null);
        app.overlayEditing.draftOverlay = null;
        app.wallEditing.draftWall = null;
        app.overlayEditing.draggingOverlay = false;
        app.overlayEditing.resizingOverlay = false;
        state.setSelectedTextId(null);
        app.textEditing.draftText = null;
        app.textEditing.draggingText = false;
        app.textEditing.resizingTextHandle = -1;
        app.fogEditing.fogDragging = false;
        app.editorHistory.clearStacks();
        app.editorHistory.bumpVersion();
        app.editorHistory.feedback().clear();
        app.mapSession.savedFingerprint = app.mapSession.fingerprintOrNull(state.getProject());
    }

    /** Controls, library, online play, title, prefetching and the remote workspace follow the new map. */
    private void refreshAfterSwitch() {
        app.controls.syncControlsFromProject();
        if (app.state.getActiveTool() == EditorTool.TEXT) {
            app.textEditing.loadTextSettingsIntoControls();
        }
        if (app.mapBrowser != null) {
            app.mapBrowser.updateCurrentMap();
        }
        app.onlineMaps.updateOnlineMapControls();
        if (app.onlineController != null && app.onlineController.running()) app.onlineController.publishNow();
        app.mapSession.updateWindowTitle();
        app.mapSession.scheduleAdjacentPrefetch();
        RemoteWorkspaceCoordinator remote = app.remoteWorkspace;
        if (remote.remoteWorkspaceHost != null) {
            app.playerWindow.receiveRemotePointer(RemotePlayerSession.Pointer.empty(null));
            app.state.getProject().getViews().setPlayerFrozen(app.playerWindow.frozenPlayerProject != null);
            remote.remoteCommitPending = false;
            remote.remoteWorkspaceHost.switchedContext();
            remote.remoteViewStamp = remote.remoteViewStamp();
        }
    }
}
