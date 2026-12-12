package dmmt.app;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.handout.HandoutSnapshot;
import dmmt.model.Tuning;
import dmmt.online.Campaign;
import dmmt.remote.RemoteActorLights;
import dmmt.remote.RemoteAssetStore;
import dmmt.remote.RemoteAudio;
import dmmt.remote.RemoteHandoutLibrary;
import dmmt.remote.RemoteHandoutSession;
import dmmt.remote.RemoteHandouts;
import dmmt.remote.RemoteMapCatalog;
import dmmt.remote.RemoteMaps;
import dmmt.remote.RemoteOperations;
import dmmt.remote.RemotePlayerSession;
import dmmt.remote.RemoteSaves;
import dmmt.remote.RemoteTokens;
import dmmt.remote.RemoteWorkspaceHost;
import dmmt.service.JsonMappers;
import dmmt.service.RecentMaps;
import dmmt.handout.RecentHandouts;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import javafx.application.Platform;

/**
 * The services a remote client reaches through a hosted workspace: player output, handouts, tokens, audio, character
 * lights, the workspace state query, maps, saves and the map catalog. Each one calls back into the editor on the
 * JavaFX application thread.
 */
final class RemoteHostServices {
    private final DungeonMasterMapToolApplication app;
    private final RemoteWorkspaceHosting remote;

    RemoteHostServices(DungeonMasterMapToolApplication app) {
        this.app = app;
        this.remote = app.remoteHosting;
    }

    /** Registers every service with the host; {@code cache} holds the downloaded assets of each one. */
    void configure(RemoteWorkspaceHost host, RemoteAssetStore store, Path cache, Executor workerExecutor) {
        configurePlayer(host);
        configureHandouts(host, store, cache);
        configureOperations(host, store, cache, workerExecutor);
        configureMaps(host, store, cache, workerExecutor);
    }

    private void configurePlayer(RemoteWorkspaceHost host) {
        app.remotePlayerHost = new RemotePlayerSession(() -> remote.remoteWorkspaceHost.state().contextId(),
                app.playerWindow::capturePlayerOutput, app.playerWindow::localLaserPoint, app.playerWindow::receiveRemotePointer,
                request -> {
                    switch (request.action()) {
                        case WINDOW -> { if (request.enabled()) app.playerWindow.openPlayerWindow(); else app.playerWindow.closePlayerWindow(); }
                        case SCALE_TEST -> {
                            app.playerWindow.showScaleTestSquare = request.enabled();
                            if (app.playerControls.scaleTestToggle != null) app.playerControls.scaleTestToggle.setSelected(app.playerWindow.showScaleTestSquare);
                        }
                        case SCREEN -> {
                            app.prefs.set(AppPreferences.PLAYER_SCREEN_INDEX, request.screenIndex());
                            app.playerWindow.refreshPlayerScreenSelector();
                        }
                    }
                    app.lastInputNanos = System.nanoTime();
                }, () -> !app.stopping && !app.state.isIoBusy() && !RemoteEditGuard.modalShowing() && !app.playerViewport.draggingPlayerViewport);
        host.configurePlayer(app.remotePlayerHost);
    }

    private void configureHandouts(RemoteWorkspaceHost host, RemoteAssetStore store, Path cache) {
        app.remoteHandoutHost = new RemoteHandoutSession(
                () -> app.handoutWindow == null
                        ? new HandoutSnapshot(List.of(), 0, false, false, null) : app.handoutWindow.snapshot(),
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
                existingRecents == null ? () -> DungeonMasterMapToolApplication.openRecentHandouts(handoutSettingsFile) : () -> existingRecents,
                store, cache.resolve("recent-handouts"));
        app.remoteHandoutHost.configureLibrary(app.remoteHandoutLibrary, () -> Tuning.HANDOUT_RECENT_MAX.get());
        host.configureHandouts(app.remoteHandoutHost);
    }

    /** Tokens, audio, character lights and the workspace state query. */
    private void configureOperations(RemoteWorkspaceHost saveHost, RemoteAssetStore store, Path cache, Executor workerExecutor) {
        saveHost.configureOperations(new RemoteOperations(Platform::runLater));
        var tokens = new RemoteTokens(
                () -> app.tokenLibrary, store, cache.resolve("tokens"), workerExecutor, Platform::runLater,
                app.tokenEditing::tokenDefinitionChanged);
        tokens.setLibraryChanged(() -> {
            if (app.tokenBrowser != null) app.tokenBrowser.refresh();
            if (app.encounterBrowser != null) app.encounterBrowser.refresh();
        });
        saveHost.operations().register("tokens", tokens);
        var audio = new RemoteAudio(
                () -> Tuning.AUDIO_ENABLED.get() ? app.audioControls : null,
                store, cache.resolve("audio"), workerExecutor, Platform::runLater, app::status);
        audio.configureSettings(app.preferences);
        saveHost.operations().register("audio", audio);
        saveHost.operations().register("actorLights", new RemoteActorLights(
                () -> saveHost.state().contextId(), (lightId, expected, settings) -> {
                    app.groupSelection.finishNudge();
                    remote.flushRemoteWorkspaceCommit();
                    if (app.stopping || app.state.isIoBusy() || remote.remoteCommitPending || app.remoteGuard.gestureInProgress() || RemoteEditGuard.modalShowing())
                        throw new IOException("The host is finishing an edit; wait and reopen the token menu.");
                    var token = app.lightEditing.equipmentLightToken(lightId);
                    if (token == null || !expected.equals(Campaign.ActorLightSettings.from(token.getEquipmentLight(),
                            app.state.getProject().getMap().getGrid().getPixelsPerCell())))
                        throw new IOException("The character light changed; reopen the token menu.");
                    app.characterLights.setCharacterLight(lightId, settings, "Change character light");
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
    }

    /** Map operations, saves and the map catalog. */
    private void configureMaps(RemoteWorkspaceHost saveHost, RemoteAssetStore store, Path cache, Executor workerExecutor) {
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
                () -> saveHost.ready() && !app.remoteGuard.gestureInProgress(),
                app.mapSession::saveRemoteSnapshot, Platform::runLater));
        saveHost.configureMaps(new RemoteMapCatalog(
                () -> new RemoteMapCatalog.Source(app.mapLibrary, app.mapSession.openMapFile(),
                        app.state.getProjectFile() == null ? "Unsaved new map" : app.mapSession.currentSaveTarget().displayName(),
                        saveHost.state().contextId()),
                workerExecutor, Platform::runLater));
    }
}
