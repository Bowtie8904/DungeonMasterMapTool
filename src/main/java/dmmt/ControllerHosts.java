package dmmt;

import dmmt.model.DmProject;
import dmmt.online.OnlineSessionController;
import dmmt.service.MapLibraryService;
import dmmt.ui.MapBrowser;
import java.nio.file.Path;
import javafx.stage.Stage;

/**
 * The application's side of the map session, multi-level, player window and online map controllers' {@code Host}
 * interfaces. Each adapter reaches the application's parts only when called, because several of them (the window,
 * the map library and its browser, Online Play) exist only after {@link DungeonMasterMapToolApplication#start}.
 */
final class ControllerHosts {
    private ControllerHosts() {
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
                return app.showPlayerGrid;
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
