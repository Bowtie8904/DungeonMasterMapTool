package dmmt;

import dmmt.model.DmProject;
import dmmt.online.OnlineSessionController;
import dmmt.service.MapLibraryService;
import dmmt.ui.MapBrowser;
import dmmt.remote.RemoteDirectories;
import dmmt.remote.RemotePlayerLink;
import dmmt.remote.RemoteWorkspaceAuthority;
import dmmt.ui.HandoutWindow;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.List;
import java.util.UUID;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.stage.Window;

/**
 * The application's side of the map session, multi-level, player window and online map controllers' {@code Host}
 * interfaces. Each adapter reaches the application's parts only when called, because several of them (the window,
 * the map library and its browser, Online Play) exist only after {@link DungeonMasterMapToolApplication#start}.
 */
final class ControllerHosts {
    private ControllerHosts() {
    }

    static SessionContext.Workspace workspace(DungeonMasterMapToolApplication app) {
        return new SessionContext.Workspace() {
            @Override
            public Stage stage() {
                return app.primaryStage;
            }

            @Override
            public MapLibraryService mapLibrary() {
                return app.mapLibrary;
            }

            @Override
            public MapBrowser mapBrowser() {
                return app.mapBrowser;
            }

            @Override
            public boolean remoteReplica() {
                return app.remoteWorkspace.remoteWorkspaceReplica != null;
            }

            @Override
            public boolean onlineRunning() {
                return app.onlineController != null && app.onlineController.running();
            }

            @Override
            public void switchProject(DmProject next, Path file, MapSessionController.LevelContext level) {
                app.switchProject(next, file, level);
            }
        };
    }

    static PlayerWindowController.Host playerWindow(DungeonMasterMapToolApplication app) {
        return new PlayerWindowController.Host() {
            @Override
            public RemotePlayerLink remotePlayerLink() {
                return app.remotePlayerLink;
            }

            @Override
            public UUID remoteDisplayedContext() {
                return app.remoteWorkspace.remoteDisplayedContext;
            }

            @Override
            public void playerOutputChanged() {
                if (app.remotePlayerHost != null) app.remotePlayerHost.outputChanged();
            }

            @Override
            public HandoutWindow handoutWindow() {
                return app.handoutWindow;
            }

            @Override
            public boolean remoteHandouts() {
                return app.remoteHandoutLink != null;
            }

            @Override
            public boolean stopping() {
                return app.stopping;
            }

            @Override
            public Double screenDiagonalSetting() {
                return app.controls.screenInchesSpinner == null ? null : app.controls.screenInchesSpinner.getValue();
            }

            @Override
            public void showScreenDiagonal(double inches) {
                if (app.controls.screenInchesSpinner != null) {
                    app.controls.screenInchesSpinner.getValueFactory().setValue(inches);
                }
            }

            @Override
            public Double tileInchesSetting() {
                return app.controls.tileInchesSpinner == null ? null : app.controls.tileInchesSpinner.getValue();
            }

            @Override
            public void finishPlayerViewportDrag() {
                app.playerViewport.finishPlayerViewportDrag();
            }

            @Override
            public void inputReceived() {
                app.lastInputNanos = System.nanoTime();
            }

            @Override
            public void requestRemoteCommit() {
                app.remoteWorkspace.requestRemoteWorkspaceCommit();
            }

            @Override
            public void requestReplicaCommit(String label) {
                app.remoteWorkspace.requestReplicaCommit(label);
            }

            @Override
            public void syncControlsFromProject() {
                app.controls.syncControlsFromProject();
            }
        };
    }

    static MapSessionController.Host mapSession(DungeonMasterMapToolApplication app) {
        return new MapSessionController.Host() {
            @Override
            public boolean apiActionRunning() {
                return app.localApi.routes.isActionRunning();
            }

            @Override
            public boolean stopping() {
                return app.stopping;
            }

            @Override
            public void requestRemoteCommit() {
                app.remoteWorkspace.requestRemoteWorkspaceCommit();
            }

            @Override
            public void invalidateRemoteMaps() {
                if (app.remoteMapsHost != null) app.remoteMapsHost.invalidate();
            }

            @Override
            public String statusText() {
                return app.statusBarView.statusLabel.getText();
            }

            @Override
            public void refreshEquipmentLights(DmProject loaded) throws IOException {
                if (app.onlineController != null) app.onlineController.refreshEquipmentLights(loaded);
            }

            @Override
            public void updateLevelSwitcher() {
                app.multiLevel.updateLevelSwitcher();
            }

            @Override
            public void clearLevelPreviews() {
                app.multiLevel.levelPreviews.clear();
            }

            @Override
            public void prepareOnlineMapSwitch(DmProject next, Path file, MapSessionController.LevelContext level)
                    throws IOException {
                app.onlineMaps.prepareOnlineMapSwitch(next, file, level);
            }

            @Override
            public void forgetParkedOnlineMap(DmProject project) {
                OnlineMapCoordinator.ParkedOnlineMap parked = app.onlineMaps.parkedOnlineMap(project);
                if (parked != null) app.onlineMaps.onlinePlayerMaps.remove(parked.map.key());
            }

            @Override
            public void reportOnlineMapFailure(String header, Throwable failure) {
                app.onlineMaps.reportOnlineMapFailure(header, failure);
            }
        };
    }

    static RemoteHostSaving.Host remoteSave(DungeonMasterMapToolApplication app) {
        return new RemoteHostSaving.Host() {
            @Override
            public Window owner() {
                return app.primaryStage;
            }

            @Override
            public RemoteWorkspaceAuthority.State accepted() {
                return app.remoteWorkspace.remoteWorkspaceReplica.accepted();
            }

            @Override
            public void flushReplicaCommit() {
                app.remoteWorkspace.flushReplicaCommit();
            }

            @Override
            public boolean editsSettled() {
                return app.remoteWorkspace.remoteEditsReady() && !app.remoteWorkspace.remoteWorkspaceGestureInProgress()
                        && app.remoteWorkspace.remoteEditLabel == null;
            }

            @Override
            public CompletableFuture<RemoteDirectories.Listing> hostDirectories(RemoteDirectories.Query query) {
                return app.remoteSession.remoteConnectionController == null
                        ? CompletableFuture.failedFuture(new IOException("Host folder browsing is unavailable."))
                        : app.remoteSession.remoteConnectionController.directories(query);
            }
        };
    }

    static MultiLevelController.Host multiLevel(DungeonMasterMapToolApplication app) {
        return new MultiLevelController.Host() {
            @Override
            public void applyInitialImportDirectory(FileChooser chooser) {
                app.library.applyInitialImportDirectory(chooser);
            }

            @Override
            public void rememberImportDirectory(Path directory) {
                app.library.rememberImportDirectory(directory);
            }

            @Override
            public List<Path> filterOutDuplicates(Window owner, List<Path> sources) {
                return app.library.filterOutDuplicates(owner, sources);
            }

            @Override
            public void invalidateRemoteMaps() {
                if (app.remoteMapsHost != null) app.remoteMapsHost.invalidate();
            }
        };
    }

    static OnlineMapCoordinator.Host onlineMaps(DungeonMasterMapToolApplication app) {
        return new OnlineMapCoordinator.Host() {
            @Override
            public Stage stage() {
                return app.primaryStage;
            }

            @Override
            public OnlineSessionController onlineController() {
                return app.onlineController;
            }

            @Override
            public String startupProjectId() {
                return app.startupProjectId;
            }

            @Override
            public boolean showPlayerGrid() {
                return app.playerWindow.showPlayerGrid;
            }

            @Override
            public MapLibraryService mapLibrary() {
                return app.mapLibrary;
            }

            @Override
            public MapBrowser mapBrowser() {
                return app.mapBrowser;
            }

            @Override
            public boolean apiActionRunning() {
                return app.localApi.routes.isActionRunning();
            }

            @Override
            public void switchProject(DmProject project, Path file) {
                app.switchProject(project, file);
            }
        };
    }
}
