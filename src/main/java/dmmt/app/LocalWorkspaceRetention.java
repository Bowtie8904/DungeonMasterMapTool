package dmmt.app;

import dmmt.app.editor.EditorHistory;
import dmmt.app.editor.EditorTool;
import dmmt.model.DmProject;
import dmmt.model.MultiLevelManifest;
import dmmt.ui.MapBrowser;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import javafx.scene.control.Tooltip;

/**
 * Keeps the local workspace aside while this editor is a DM Link client showing the host's workspace, and puts it
 * back afterwards: the map and its files, the history, the saved state, the tool and selection, the frozen player view
 * and the pointer tools.
 * <p>Runs on the JavaFX application thread.
 */
final class LocalWorkspaceRetention {

    /** The rest of the editor as the retention needs it; the methods are called after construction. */
    interface Host {
        /** Closes the local handout window and keeps it for {@link #restoreLocalHandoutWindow}. */
        void retainLocalHandoutWindow();

        /** Closes the host's handout window and shows the retained local one again. */
        void restoreLocalHandoutWindow();

        /** Stops local music and effects and closes the audio overlay. */
        void stopLocalAudio();

        /** Stops the local control API server. */
        void closeLocalApi();

        /** Starts, moves or stops the local control API server to match the settings. */
        void applyLocalApiSettings();

        /** Shows the active tool in the tool chip and the map cursor. */
        void showActiveTool();

        void syncControlsFromProject();

        /** The map library sidebar; null before it is built. */
        MapBrowser mapBrowser();

        /** The application is closing. */
        boolean stopping();
    }

    record LocalWorkspace(DmProject project, Path file, Path manifestFile, MultiLevelManifest manifest,
                          String levelId, List<EditorHistory.Action> undo, List<EditorHistory.Action> redo,
                          long historyVersion, String savedFingerprint, EditorTool tool,
                          String tokenId, DmProject.ImageLayer layer, DmProject.LightSource light,
                          String overlayId, String textId, Set<String> group,
                          DmProject frozenProject, Path frozenFile, DmProject.CameraState frozenCamera,
                          boolean scaleTest, boolean laserTool, boolean pingTool) {
    }

    private final RemoteContext context;
    private final MapPointer pointer;
    private final PlayerWindowController playerWindow;
    private final MapSessionController mapSession;
    private final MultiLevelController multiLevel;
    private final HistoryControls historyControls;
    private final MapToolToggles toolToggles;
    private final PlayerViewControls playerControls;
    private final Host host;
    private LocalWorkspace retained;

    LocalWorkspaceRetention(RemoteContext context, MapPointer pointer, PlayerWindowController playerWindow,
                            MapSessionController mapSession, MultiLevelController multiLevel,
                            HistoryControls historyControls, MapToolToggles toolToggles,
                            PlayerViewControls playerControls, Host host) {
        this.context = context;
        this.pointer = pointer;
        this.playerWindow = playerWindow;
        this.mapSession = mapSession;
        this.multiLevel = multiLevel;
        this.historyControls = historyControls;
        this.toolToggles = toolToggles;
        this.playerControls = playerControls;
        this.host = host;
    }

    /** A local workspace is kept aside: this editor is, or is becoming, a DM Link client. */
    boolean retained() {
        return retained != null;
    }

    /**
     * Keeps the local map, history, selection, tools and player output aside while the replica shows the host's
     * workspace, and stops local player output, audio, the local API and prefetching.
     */
    void retain() {
        var state = context.state();
        var history = context.history();
        retained = new LocalWorkspace(state.getProject(), state.getProjectFile(), state.getMultiLevelFile(),
                state.getMultiLevelManifest(), state.getCurrentLevelId(), history.undoEntries(),
                history.redoEntries(), history.version(), mapSession.savedFingerprint, state.getActiveTool(),
                state.getSelectedTokenId(), state.getSelectedLayer(), state.getSelectedLight(),
                state.getSelectedOverlayId(), state.getSelectedTextId(), Set.copyOf(state.getGroupKeys()),
                playerWindow.frozenPlayerProject, playerWindow.frozenPlayerProjectFile, playerWindow.frozenPlayerCamera,
                playerWindow.showScaleTestSquare, pointer.laserToolActive, pointer.pingArmed);
        playerWindow.closePlayerWindow();
        host.retainLocalHandoutWindow();
        host.stopLocalAudio();
        host.closeLocalApi();
        mapSession.prefetchGeneration++;
        if (mapSession.adjacentPrefetch != null) {
            mapSession.adjacentPrefetch.close();
            mapSession.adjacentPrefetch = null;
        }
    }

    /** Called while the replica's links close: the local handout window comes back if a workspace is retained. */
    void restoreHandoutWindowIfRetained() {
        if (retained != null) {
            host.restoreLocalHandoutWindow();
        }
    }

    /** Puts the retained local workspace back: map, history, tools, selection, controls and the local API. */
    void restore() {
        var state = context.state();
        var local = retained;
        retained = null;
        state.setProject(local.project());
        playerWindow.frozenPlayerProject = local.frozenProject();
        playerWindow.frozenPlayerProjectFile = local.frozenFile();
        playerWindow.frozenPlayerCamera = local.frozenCamera();
        playerWindow.showScaleTestSquare = local.scaleTest();
        state.setProjectFile(local.file());
        state.setMultiLevelFile(local.manifestFile());
        state.setMultiLevelManifest(local.manifest());
        state.setCurrentLevelId(local.levelId());
        context.history().restore(local.undo(), local.redo(), local.historyVersion());
        mapSession.savedFingerprint = local.savedFingerprint();
        state.setActiveTool(local.tool());
        pointer.laserToolActive = local.laserTool();
        pointer.pingArmed = local.pingTool();
        if (toolToggles.laserToggle != null) toolToggles.laserToggle.setSelected(pointer.laserToolActive);
        if (toolToggles.pingToggle != null) toolToggles.pingToggle.setSelected(pointer.pingArmed);
        host.showActiveTool();
        state.setSelectedTokenId(local.tokenId());
        state.setSelectedLayer(local.layer());
        state.setSelectedLight(local.light());
        state.setSelectedOverlayId(local.overlayId());
        state.setSelectedTextId(local.textId());
        state.getGroupKeys().addAll(local.group());
        if (historyControls.undoButton != null) {
            historyControls.undoButton.setTooltip(new Tooltip("Undo (Ctrl+Z)"));
            historyControls.redoButton.setTooltip(new Tooltip("Redo (Ctrl+Y)"));
            historyControls.undoButton.setDisable(false);
            historyControls.redoButton.setDisable(false);
        }
        context.lighting().reset();
        context.history().feedback().clear();
        host.syncControlsFromProject();
        playerWindow.refreshPlayerScreenSelector();
        playerWindow.syncPlayerWindowToggle();
        if (playerControls.scaleTestToggle != null) {
            playerControls.scaleTestToggle.setSelected(playerWindow.showScaleTestSquare);
        }
        multiLevel.updateLevelSwitcher();
        mapSession.updateWindowTitle();
        MapBrowser mapBrowser = host.mapBrowser();
        if (mapBrowser != null) {
            mapBrowser.endRemote();
            mapBrowser.getProperties().remove("remote.lifecycle");
            mapBrowser.updateCurrentMap();
        }
        if (!host.stopping()) {
            host.applyLocalApiSettings();
            mapSession.scheduleAdjacentPrefetch();
        }
        context.reporter().status("Returned to the local workspace. Local player output and audio remain stopped.");
    }
}
