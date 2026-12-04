package dmmt;

import dmmt.app.BackgroundRunner;
import dmmt.app.editor.EditorHistory;
import dmmt.app.editor.EditorState;
import dmmt.model.DmProject;
import dmmt.service.MapLibraryService;
import dmmt.service.ProjectService;
import dmmt.ui.MapBrowser;
import java.nio.file.Path;
import javafx.stage.Stage;

/**
 * What the map session controllers share: the open map and its history, background file work, reading and writing
 * maps, the status bar, and the parts of the application that exist only once the window is built or that change
 * with DM Link and Online Play.
 */
record SessionContext(EditorState state, EditorHistory history, BackgroundRunner background,
                      ProjectService projectService, StatusReporter reporter, Workspace workspace) {

    /** The application's parts that the controllers reach when they need them, not when they are created. */
    interface Workspace {
        /** The DM window; null before it is shown. */
        Stage stage();

        MapLibraryService mapLibrary();

        /** The map library sidebar; null before it is built. */
        MapBrowser mapBrowser();

        /** This editor is a DM Link client working on the host's map. */
        boolean remoteReplica();

        /** An Online Play session is running. */
        boolean onlineRunning();

        /** Makes {@code next} the open map; see {@link MapActivation#activate}. */
        void switchProject(DmProject next, Path file, MapSessionController.LevelContext level);

        default void switchProject(DmProject next, Path file) {
            switchProject(next, file, null);
        }
    }
}
