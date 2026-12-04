package dmmt;

import dmmt.api.DmControlApi;
import dmmt.api.LocalApiServer;
import dmmt.app.LocalApiRoutes;
import dmmt.model.DmProject;
import dmmt.online.Campaign;
import dmmt.service.MapLibraryService;
import dmmt.service.Tuning;
import dmmt.ui.MapBrowser;
import java.io.IOException;
import java.nio.file.Path;

/**
 * The local control API: its routes, connected to the editor, and the HTTP server that serves them on the configured
 * port. The server runs only while the API is enabled and no remote workspace replaces the local one.
 * <p>Settings are applied on the JavaFX application thread; requests reach the routes on the server's threads.
 */
final class LocalApiHosting {
    private final DungeonMasterMapToolApplication app;
    /** Package-private for tests. */
    final LocalApiRoutes routes;
    /** The running server, or {@code null} while the API is off. */
    LocalApiServer server;

    LocalApiHosting(DungeonMasterMapToolApplication app) {
        this.app = app;
        this.routes = new LocalApiRoutes(app.state, new RoutesHost());
    }

    /** The address the API is copied with: the loopback address or the host's network address. */
    String baseUrl() {
        int port = server == null ? Tuning.API_PORT.get() : server.port();
        return Tuning.API_COPY_ADDRESS.get().equals("local")
                ? "http://127.0.0.1:" + port : LocalApiServer.baseUrl(port);
    }

    /** The API URL that switches to the given library map. */
    String mapApiUrl(Path file) {
        try {
            var map = app.mapLibrary.findApiMap(file).orElseThrow(
                    () -> new LocalApiServer.ApiException(404, "Map is not in the library."));
            return baseUrl() + "/api/maps/" + map.id() + "/switch";
        } catch (IOException ex) {
            throw new LocalApiServer.ApiException(500, "Could not read map ID: " + ex.getMessage());
        }
    }

    /**
     * Starts, moves or stops the server to match the settings. A server that cannot start on a new port leaves the
     * previous one running.
     */
    void applySettings() {
        if (app.remoteWorkspace.retainedLocalWorkspace != null || !Tuning.API_ENABLED.get()) {
            if (server != null) {
                LocalApiServer previous = server;
                server = null;
                previous.close();
                app.status("Local control API disabled.");
            }
            return;
        }
        int port = Tuning.API_PORT.get();
        if (server != null && server.port() == port) {
            return;
        }
        LocalApiServer started = new LocalApiServer(port, routes::handle);
        try {
            started.start();
            LocalApiServer previous = server;
            server = started;
            if (previous != null) {
                previous.close();
            }
            app.status("Local control API listening at " + started.baseUrl());
        } catch (IOException ex) {
            started.close();
            app.statusFailure("Could not start local control API: " + ex.getMessage()
                    + (server == null ? "" : ". Still listening at " + server.baseUrl()), ex);
        }
    }

    /** Stops the server without a status message. */
    void close() {
        if (server != null) {
            server.close();
            server = null;
        }
    }

    /** Connects the routes to the editor. */
    private final class RoutesHost implements LocalApiRoutes.Host {
        @Override
        public DmControlApi controlApi() {
            return app.controlApi;
        }

        @Override
        public MapLibraryService mapLibrary() {
            return app.mapLibrary;
        }

        @Override
        public String baseUrl() {
            return LocalApiHosting.this.baseUrl();
        }

        @Override
        public boolean remoteReplica() {
            return app.remoteWorkspace.remoteWorkspaceReplica != null;
        }

        @Override
        public boolean gestureInProgress() {
            return app.pointer.canvasMouseDown || app.fogEditing.fogDragging;
        }

        @Override
        public void finishNudge() {
            app.groupSelection.finishNudge();
        }

        @Override
        public void markInput() {
            app.lastInputNanos = System.nanoTime();
        }

        @Override
        public void commitTextEdit() {
            app.textEditing.commitTextEdit();
        }

        @Override
        public boolean hasContent(DmProject project) {
            return app.mapSession.hasContent(project);
        }

        @Override
        public void switchToMap(Path file, String levelId) {
            app.mapSession.switchToMap(file, levelId);
        }

        @Override
        public Path openMapFile() {
            return app.mapSession.openMapFile();
        }

        @Override
        public boolean playerFrozen() {
            return app.playerWindow.frozenPlayerProject != null;
        }

        @Override
        public String mapDisplayName(Path file) {
            return MapBrowser.displayName(file);
        }

        @Override
        public void setCharacterLight(String lightId, Campaign.ActorLightSettings settings, String label)
                throws IOException {
            app.characterLights.setCharacterLight(lightId, settings, label);
        }
    }
}
