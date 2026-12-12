package dmmt.app;

import dmmt.remote.RemoteAssetStore;
import dmmt.remote.RemoteOperationLink;
import dmmt.remote.RemoteWorkspaceHost;
import dmmt.ui.AudioControls;
import dmmt.ui.HandoutWindow;
import dmmt.ui.MapBrowser;
import dmmt.ui.TokenBrowser;
import java.nio.file.Path;
import java.util.concurrent.Executor;
import java.util.stream.Stream;
import javafx.scene.control.Slider;

/**
 * The application's side of the DM Link workspace classes' {@code Host} interfaces. Each adapter reaches the
 * application's parts only when called, because the controls, the library sidebars and several collaborators exist
 * only after the DM Link classes are created or after {@link DungeonMasterMapToolApplication#start}.
 */
final class RemoteHosts {
    private RemoteHosts() {
    }

    static RemoteEditGuard.Host guard(DungeonMasterMapToolApplication app) {
        return new RemoteEditGuard.Host() {
            @Override
            public boolean canvasInteractionInProgress() {
                return app.canvas.interactionInProgress();
            }

            @Override
            public Stream<Slider> editSliders() {
                var atmosphere = app.atmosphere;
                return Stream.of(atmosphere.ambientBrightnessSlider, atmosphere.lightTintSlider,
                        atmosphere.brightCoreSlider, atmosphere.weatherIntensitySlider,
                        atmosphere.lightningIntervalSlider, app.playerControls.playerZoomSlider);
            }
        };
    }

    static RemoteWorkspaceHosting.Host hosting(DungeonMasterMapToolApplication app) {
        return new RemoteWorkspaceHosting.Host() {
            @Override
            public void finishPlayerViewportDrag() {
                app.playerViewport.finishPlayerViewportDrag();
            }

            @Override
            public void clearRoomPreview() {
                RemoteHosts.clearRoomPreview(app);
            }

            @Override
            public void syncControlsFromProject() {
                app.controls.syncControlsFromProject();
            }

            @Override
            public RemoteProtectedTargets protectedTargets() {
                return new RemoteProtectedTargets(app);
            }

            @Override
            public void configureServices(RemoteWorkspaceHost host, RemoteAssetStore store, Path cache,
                                          Executor workerExecutor) {
                new RemoteHostServices(app).configure(host, store, cache, workerExecutor);
            }

            @Override
            public void clearServices() {
                app.remoteMapsHost = null;
                app.remoteHandoutHost = null;
                app.remoteHandoutLibrary = null;
                app.remotePlayerHost = null;
            }
        };
    }

    static ReplicaLinks.Host links(DungeonMasterMapToolApplication app) {
        return new ReplicaLinks.Host() {
            @Override
            public java.util.List<TokenBrowser> tokenBrowsers() {
                return java.util.stream.Stream.of(app.tokenBrowser, app.encounterBrowser)
                        .filter(java.util.Objects::nonNull).toList();
            }

            @Override
            public MapBrowser mapBrowser() {
                return app.mapBrowser;
            }

            @Override
            public void beginRemoteAudio(RemoteOperationLink operations) {
                app.beginRemoteAudio(operations);
            }

            @Override
            public HandoutWindow openHandoutWindow() {
                app.ensureHandoutWindow(app.primaryStage);
                return app.handoutWindow;
            }

            @Override
            public HandoutWindow handoutWindow() {
                return app.handoutWindow;
            }
        };
    }

    static LocalWorkspaceRetention.Host localWorkspace(DungeonMasterMapToolApplication app) {
        return new LocalWorkspaceRetention.Host() {
            @Override
            public void retainLocalHandoutWindow() {
                app.retainLocalHandoutWindow();
            }

            @Override
            public void restoreLocalHandoutWindow() {
                app.restoreLocalHandoutWindow();
            }

            @Override
            public void stopLocalAudio() {
                app.stopLocalAudio();
            }

            @Override
            public void closeLocalApi() {
                if (app.localApi.server != null) {
                    app.localApi.server.close();
                    app.localApi.server = null;
                }
            }

            @Override
            public void applyLocalApiSettings() {
                app.localApi.applySettings();
            }

            @Override
            public void showActiveTool() {
                app.indicators.updateToolChip();
                app.canvas.updateCanvasCursor();
            }

            @Override
            public void syncControlsFromProject() {
                app.controls.syncControlsFromProject();
            }

            @Override
            public MapBrowser mapBrowser() {
                return app.mapBrowser;
            }

            @Override
            public boolean stopping() {
                return app.stopping;
            }
        };
    }

    static RemoteWorkspaceCoordinator.Host workspace(DungeonMasterMapToolApplication app) {
        return new RemoteWorkspaceCoordinator.Host() {
            @Override
            public void finishPlayerViewportDrag() {
                app.playerViewport.finishPlayerViewportDrag();
            }

            @Override
            public void cancelPointerGestures() {
                app.playerViewport.draggingPlayerViewport = false;
                app.fogEditing.fogDragging = false;
            }

            @Override
            public void clearRoomPreview() {
                RemoteHosts.clearRoomPreview(app);
            }

            @Override
            public void syncControlsFromProject() {
                app.controls.syncControlsFromProject();
            }

            @Override
            public void finishGesturesForHistory() {
                app.finishGesturesForHistory();
            }

            @Override
            public void refreshSettings() {
                app.refreshRemoteSettings();
            }

            @Override
            public void endRemoteAudio() {
                app.endRemoteAudio();
            }

            @Override
            public MapBrowser mapBrowser() {
                return app.mapBrowser;
            }

            @Override
            public java.util.List<TokenBrowser> tokenBrowsers() {
                return java.util.stream.Stream.of(app.tokenBrowser, app.encounterBrowser)
                        .filter(java.util.Objects::nonNull).toList();
            }

            @Override
            public AudioControls audioControls() {
                return app.audioControls;
            }
        };
    }

    private static void clearRoomPreview(DungeonMasterMapToolApplication app) {
        app.fogEditing.roomBarrier = null;
        app.fogEditing.roomPreview = null;
    }
}
