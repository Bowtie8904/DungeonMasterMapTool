package dmmt.app;

import dmmt.remote.RemoteAssetStore;
import dmmt.remote.RemoteAssetTransfer;
import dmmt.remote.RemoteHandoutLink;
import dmmt.remote.RemoteHandouts;
import dmmt.remote.RemoteMapCatalog;
import dmmt.remote.RemoteOperationLink;
import dmmt.remote.RemoteOperations;
import dmmt.remote.RemotePlayerLink;
import dmmt.remote.RemoteSaveLink;
import dmmt.remote.RemoteSettingsLink;
import dmmt.remote.RemoteWorkspaceAuthority;
import dmmt.remote.RemoteWorkspaceReplica;
import dmmt.service.AppSettings;
import dmmt.ui.HandoutWindow;
import dmmt.ui.MapBrowser;
import dmmt.ui.TokenBrowser;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import javafx.application.Platform;

/**
 * A DM Link client's links to the host besides the workspace itself: the host's settings, its operations (maps,
 * tokens, audio), its saves, its player output and its handouts. Each link is null while this editor is not a client
 * or the host does not offer it.
 * <p>Runs on the JavaFX application thread.
 */
final class ReplicaLinks {

    /** The parts of the editor that switch to the host while the links are open. */
    interface Host {
        /** The token library sidebars (Tokens and Encounter tabs); empty before they are built. */
        java.util.List<TokenBrowser> tokenBrowsers();

        /** The map library sidebar; null before it is built. */
        MapBrowser mapBrowser();

        /** Lets the audio controls play the host's audio through {@code operations}. */
        void beginRemoteAudio(RemoteOperationLink operations);

        /** Opens the handout window if needed and returns it. */
        HandoutWindow openHandoutWindow();

        /** The handout window; null until it is first opened. */
        HandoutWindow handoutWindow();
    }

    private final AppSettings settingsFile;
    private final StatusReporter reporter;
    private final RemoteSessionCoordinator remoteSession;
    private final RemoteMapOperations remoteMaps;
    private final RemoteHostSaving remoteSave;
    private final PlayerWindowController playerWindow;
    private final Host host;
    RemoteSettingsLink settings;
    RemoteOperationLink operations;
    RemotePlayerLink player;
    RemoteHandoutLink handouts;

    ReplicaLinks(AppSettings settingsFile, StatusReporter reporter, RemoteSessionCoordinator remoteSession,
                 RemoteMapOperations remoteMaps, RemoteHostSaving remoteSave, PlayerWindowController playerWindow,
                 Host host) {
        this.settingsFile = settingsFile;
        this.reporter = reporter;
        this.remoteSession = remoteSession;
        this.remoteMaps = remoteMaps;
        this.remoteSave = remoteSave;
        this.playerWindow = playerWindow;
        this.host = host;
    }

    /** Takes the settings from the host; {@code refresh} runs after each change the host sends. */
    void openSettings(RemoteSettingsLink.Connection connection, Runnable refresh) {
        settings = new RemoteSettingsLink(settingsFile, connection, refresh, reporter::status, Platform::runLater);
    }

    /** The links to the host's operations, saves, player output and handouts, and remote mode for audio and libraries. */
    void connect(RemoteWorkspaceReplica.Connection connection, RemoteAssetStore store, Path cache,
                 Executor workerExecutor) {
        operations = new RemoteOperationLink(
                () -> connection.connected() && settings != null && settings.usable(),
                connection::operation, connection::transfer, store, cache.resolve("operations"),
                workerExecutor, Platform::runLater);
        operations.setErrorHandler(remoteSession::reportRemoteError);
        operations.setUploadObserver(remoteMaps::beginRemoteUploadBusy);
        operations.setProgressSource(() -> remoteSession.remoteConnectionController != null
                && remoteSession.remoteConnectionController.active()
                ? remoteSession.remoteConnectionController.transferProgress() : List.of());
        host.tokenBrowsers().forEach(browser -> browser.beginRemote(operations));
        host.beginRemoteAudio(operations);
        MapBrowser mapBrowser = host.mapBrowser();
        if (mapBrowser != null) {
            mapBrowser.getProperties().put("remote.lifecycle", true);
            mapBrowser.setRemoteErrorHandler(remoteSession::reportRemoteError);
            mapBrowser.beginRemote(remoteMaps.remoteLibraryConnection());
        }
        var playerConnection = connection.player();
        var saves = connection.saves();
        if (saves != null) {
            remoteSave.link = new RemoteSaveLink(saves, Platform::runLater, reporter::status);
        }
        if (playerConnection != null) {
            player = new RemotePlayerLink(playerConnection, playerWindow::displayRemotePlayer,
                    playerWindow::receiveRemotePointer, reporter::status, Platform::runLater);
        }
        var handoutConnection = connection.handouts();
        if (handoutConnection != null) {
            handouts = new RemoteHandoutLink(handoutConnection, store,
                    new RemoteHandouts.Artwork(store, cache.resolve("handouts")),
                    workerExecutor, Platform::runLater, snapshot -> host.openHandoutWindow().applySnapshot(snapshot),
                    (readOnly, message) -> {
                        if (host.handoutWindow() != null) host.handoutWindow().remoteStatus(readOnly, message);
                    }, reporter::status);
            handouts.configureLibrary((library, thumbnails) ->
                    host.handoutWindow().applyRemoteRecents(thumbnails, library.max()));
        }
    }

    /**
     * The workspace connection as the replica uses it: connected only while the host's settings are usable, ready only
     * once the player output and the handouts caught up with the host's map.
     */
    RemoteWorkspaceReplica.Connection settingsAware(RemoteWorkspaceReplica.Connection workspace) {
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
                return workspace.connected() && settings.usable();
            }
            @Override public boolean ready() {
                return workspace.ready() && (player == null || player.state() != null
                        && workspace.latest() != null
                        && player.state().contextId().equals(workspace.latest().contextId()))
                        && (handouts == null || handouts.hasBaseline());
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

    void closeOperations() {
        if (operations != null) {
            operations.close();
            operations = null;
        }
    }

    void closeHandouts() {
        if (handouts != null) {
            handouts.close();
            handouts = null;
        }
    }

    void closePlayer() {
        if (player != null) {
            player.close();
            player = null;
        }
    }

    void closeSettings() {
        if (settings != null) {
            settings.close();
            settings = null;
        }
    }
}
