package dmmt;

import dmmt.model.DmProject;
import dmmt.remote.RemoteAssetStore;
import dmmt.remote.RemoteProjectDocument;
import dmmt.remote.RemoteWorkspaceAuthority;
import dmmt.remote.RemoteWorkspaceHost;
import dmmt.remote.RemoteWorkspaceReplica;
import dmmt.remote.RemoteSettingsLink;
import dmmt.remote.RemoteAssetTransfer;
import dmmt.remote.RemotePlayerSession;
import dmmt.remote.RemotePlayerLink;
import dmmt.service.AppSettings;
import dmmt.service.FogService;
import dmmt.service.HostSettingsAuthority;
import dmmt.service.ProjectService;
import javafx.application.Platform;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class RemoteEditorIntegrationTest {
    @TempDir
    Path directory;

    @BeforeAll
    static void startFx() throws Exception {
        FxTestSupport.startJavaFx();
    }

    @Test
    void applicationClientMapBrowserLoadsOnlyHostCatalogAndRestoresTheLocalTree() throws Exception {
        var fixture = new AtomicReference<ClientFixture>();
        onFx(() -> fixture.set(clientFixture(false, false, true)));
        try {
            awaitFx(() -> {
                var browser = (dmmt.ui.MapBrowser) get(fixture.get().client, "mapBrowser");
                var tree = (javafx.scene.control.TreeView<?>) browser.getChildren().stream()
                        .filter(javafx.scene.control.TreeView.class::isInstance).findFirst().orElseThrow();
                return tree.getRoot() != null && tree.getRoot().getChildren().size() == 1
                        && ((dmmt.service.MapLibraryService.Entry) tree.getRoot().getChildren().getFirst().getValue()).name().equals("Host-only map");
            });
            onFx(() -> {
                var f = fixture.get();
                var browser = (dmmt.ui.MapBrowser) get(f.client, "mapBrowser");
                assertTrue(((javafx.scene.control.TextField) browser.lookup(".search-field")).getText().isEmpty());
                set(f.client, "stopping", true);
                f.client.remoteWorkspace.endRemoteReplica();
                assertEquals("Local-only map", ((javafx.scene.control.TextField) browser.lookup(".search-field")).getText());
                var tree = (javafx.scene.control.TreeView<?>) browser.getChildren().stream()
                        .filter(javafx.scene.control.TreeView.class::isInstance).findFirst().orElseThrow();
                assertEquals("Local-only map",
                        ((dmmt.service.MapLibraryService.Entry) tree.getRoot().getChildren().getFirst().getValue()).name());
                assertEquals(13, f.local.getTokens().getFirst().getX());
            });
        } finally {
            onFx(() -> {
                var f = fixture.get();
                set(f.client, "stopping", true);
                f.client.remoteWorkspace.endRemoteReplica();
                f.settings.close();
                f.host.app.remoteWorkspace.endRemoteWorkspace();
            });
        }
    }

    @Test
    void clientNewMapSaveDialogUsesTheHostLibraryAndKeepsBWithoutAProjectFile() throws Exception {
        Path root = java.nio.file.Files.createDirectory(directory.resolve("dialog-host-library"));
        var fixture = new AtomicReference<ClientFixture>();
        var dialogFailure = new AtomicReference<Throwable>();
        onFx(() -> {
            var f = clientFixture();
            fixture.set(f);
            set(f.host.app, "mapLibrary", new dmmt.service.MapLibraryService(root, new dmmt.service.ProjectService()));
            f.client.mapSession.handleSave();
            Platform.runLater(() -> {
                try {
                    var window = javafx.stage.Window.getWindows().stream()
                            .filter(candidate -> candidate instanceof javafx.stage.Stage stage
                                    && stage.getTitle().equals("Save map on host A"))
                            .findFirst().orElseThrow();
                    var pane = (javafx.scene.control.DialogPane) window.getScene().getRoot();
                    var name = (javafx.scene.control.TextField) pane.lookup("#remote-save-name");
                    var folder = (javafx.scene.control.TextField) pane.lookup("#remote-save-folder");
                    assertEquals(root.toString(), folder.getText());
                    name.setText("Created from B");
                    var save = pane.getButtonTypes().stream().filter(button ->
                            button.getButtonData() == javafx.scene.control.ButtonBar.ButtonData.OK_DONE).findFirst().orElseThrow();
                    ((javafx.scene.control.Button) pane.lookupButton(save)).fire();
                } catch (Throwable failure) {
                    dialogFailure.set(failure);
                    for (var window : java.util.List.copyOf(javafx.stage.Window.getWindows())) {
                        if (window instanceof javafx.stage.Stage stage && stage.getTitle().equals("Save map on host A")) window.hide();
                    }
                }
            });
        });
        try {
            Path file = root.resolve("Created from B").resolve("Created from B.dmmap");
            awaitFx(() -> {
                if (dialogFailure.get() != null) throw new AssertionError("Host save dialog failed", dialogFailure.get());
                var f = fixture.get();
                f.client.remoteWorkspace.remoteReplicaFrameBoundary();
                return java.nio.file.Files.isRegularFile(file) && !(boolean) f.host.app.state.isIoBusy()
                        && !((dmmt.remote.RemoteSaveLink) get(f.client, "remoteSaveLink")).busy();
            });
            onFx(() -> {
                assertEquals(file, fixture.get().host.app.state.getProjectFile());
                assertNull(fixture.get().client.state.getProjectFile());
            });
        } finally {
            onFx(() -> {
                var f = fixture.get();
                set(f.client, "stopping", true);
                f.client.remoteWorkspace.endRemoteReplica();
                f.settings.close();
                f.host.app.remoteWorkspace.endRemoteWorkspace();
            });
        }
    }

    @Test
    void clientSaveWaitsForItsCompletedEditAndNeverWritesItsLocalReplica() throws Exception {
        Path root = java.nio.file.Files.createDirectory(directory.resolve("client-save-host-library"));
        Path file = root.resolve("Dungeon").resolve("Dungeon.dmmap");
        var fixture = new AtomicReference<ClientFixture>();
        onFx(() -> {
            var f = clientFixture();
            fixture.set(f);
            set(f.host.app, "mapLibrary", new dmmt.service.MapLibraryService(root, new dmmt.service.ProjectService()));
            f.host.app.state.setProjectFile(file);
            assertTrue(f.replica.canEdit());
            var project = f.client.state.getProject();
            var token = project.getTokens().getFirst();
            f.client.editorHistory.execute("Client move before Save",
                    (Runnable) () -> token.setX(55), (Runnable) () -> token.setX(0));
            f.client.mapSession.handleSave();
        });
        try {
            awaitFx(() -> {
                var f = fixture.get();
                f.client.remoteWorkspace.remoteReplicaFrameBoundary();
                var link = (dmmt.remote.RemoteSaveLink) get(f.client, "remoteSaveLink");
                return !(boolean) get(f.client, "remoteSaveQueued") && !link.busy()
                        && !(boolean) f.host.app.state.isIoBusy() && java.nio.file.Files.isRegularFile(file);
            });
            assertEquals(55, new dmmt.service.ProjectService().load(file).getTokens().getFirst().getX());
            onFx(() -> {
                var f = fixture.get();
                assertNull(f.client.state.getProjectFile(), "B must not adopt or persist A's filesystem target.");
                assertNull(get(f.client, "mapLibrary"), "Save must not require B's local map library.");
                assertFalse((boolean) f.client.state.isIoBusy());
                assertEquals(13, f.local.getTokens().getFirst().getX(), "The retained local map stays untouched.");
            });
        } finally {
            onFx(() -> {
                var f = fixture.get();
                set(f.client, "stopping", true);
                f.client.remoteWorkspace.endRemoteReplica();
                f.settings.close();
                f.host.app.remoteWorkspace.endRemoteWorkspace();
            });
        }
    }

    @Test
    void invalidNewMapDestinationFailsWithoutChangingHostTarget() throws Exception {
        Path root = java.nio.file.Files.createDirectory(directory.resolve("valid-library"));
        Path outside = java.nio.file.Files.createDirectory(directory.resolve("outside-library"));
        var fixture = new AtomicReference<Fixture>();
        var result = new AtomicReference<CompletableFuture<dmmt.remote.RemoteSaves.Update>>();
        onFx(() -> {
            var f = fixture();
            fixture.set(f);
            set(f.app, "mapLibrary", new dmmt.service.MapLibraryService(root, new dmmt.service.ProjectService()));
            var state = f.host.saves().state();
            result.set(f.host.saves().exchange(new dmmt.remote.RemoteSaves.Query(new dmmt.remote.RemoteSaves.Request(
                    state.sessionId(), state.contextId(), UUID.randomUUID(), state.nextSequence(), state.revision(),
                    "Dungeon", outside.toString())), () -> {}));
        });
        try {
            assertEquals(dmmt.remote.RemotePlayerSession.Status.FAILED,
                    result.get().get(30, TimeUnit.SECONDS).receipt().status());
            assertFalse(java.nio.file.Files.exists(outside.resolve("Dungeon")));
            onFx(() -> assertNull(fixture.get().app.state.getProjectFile()));
        } finally {
            onFx(() -> fixture.get().app.remoteWorkspace.endRemoteWorkspace());
        }
    }

    @Test
    void hostSavePersistsTheAcceptedSnapshotAndKeepsNewerEditsDirty() throws Exception {
        var fixture = new AtomicReference<Fixture>();
        var result = new AtomicReference<CompletableFuture<dmmt.remote.RemoteSaves.Update>>();
        Path root = java.nio.file.Files.createDirectory(directory.resolve("saved-library"));
        Path file = root.resolve("Dungeon").resolve("Dungeon.dmmap");
        onFx(() -> {
            var f = fixture();
            fixture.set(f);
            set(f.app, "mapLibrary", new dmmt.service.MapLibraryService(root, new dmmt.service.ProjectService()));
            f.app.state.setProjectFile(file);
            var state = f.host.saves().state();
            result.set(f.host.saves().exchange(new dmmt.remote.RemoteSaves.Query(new dmmt.remote.RemoteSaves.Request(
                    state.sessionId(), state.contextId(), UUID.randomUUID(), state.nextSequence(), state.revision(), null, null)), () -> {}));
            assertFalse(result.get().isDone());
            f.project.getTokens().getFirst().setX(91);
            f.app.editorHistory.bumpVersion();
        });
        try {
            assertEquals(dmmt.remote.RemotePlayerSession.Status.ACCEPTED,
                    result.get().get(30, TimeUnit.SECONDS).receipt().status());
            var saved = new dmmt.service.ProjectService().load(file);
            assertEquals(0, saved.getTokens().getFirst().getX());
            onFx(() -> {
                var f = fixture.get();
                assertEquals(91, f.project.getTokens().getFirst().getX());
                assertNotEquals(f.app.mapSession.savedFingerprint,
                        new dmmt.service.ProjectService().fingerprint(f.project));
            });
        } finally {
            onFx(() -> fixture.get().app.remoteWorkspace.endRemoteWorkspace());
        }
    }

    @Test
    void newHostMapSaveValidatesLibraryDestinationAndRetainsTheCreatedFileReceipt() throws Exception {
        var fixture = new AtomicReference<Fixture>();
        var result = new AtomicReference<CompletableFuture<dmmt.remote.RemoteSaves.Update>>();
        var request = new AtomicReference<dmmt.remote.RemoteSaves.Request>();
        Path root = java.nio.file.Files.createDirectory(directory.resolve("new-map-library"));
        onFx(() -> {
            var f = fixture();
            fixture.set(f);
            set(f.app, "mapLibrary", new dmmt.service.MapLibraryService(root, new dmmt.service.ProjectService()));
            var state = f.host.saves().state();
            request.set(new dmmt.remote.RemoteSaves.Request(state.sessionId(), state.contextId(), UUID.randomUUID(),
                    state.nextSequence(), state.revision(), "New dungeon", root.toString()));
            result.set(f.host.saves().exchange(new dmmt.remote.RemoteSaves.Query(request.get()), () -> {}));
        });
        try {
            var accepted = result.get().get(30, TimeUnit.SECONDS);
            assertEquals(dmmt.remote.RemotePlayerSession.Status.ACCEPTED, accepted.receipt().status());
            Path file = root.resolve("New dungeon").resolve("New dungeon.dmmap");
            assertTrue(java.nio.file.Files.isRegularFile(file));
            onFx(() -> {
                var f = fixture.get();
                assertEquals(file, f.app.state.getProjectFile());
                assertEquals(accepted.receipt(),
                        f.host.saves().exchange(new dmmt.remote.RemoteSaves.Query(request.get()), () -> {}).join().receipt());
            });
        } finally {
            onFx(() -> fixture.get().app.remoteWorkspace.endRemoteWorkspace());
        }
    }

    @Test
    void remoteMultilevelSavePersistsSharedSettingsInTheManifest() throws Exception {
        Path root = java.nio.file.Files.createDirectory(directory.resolve("multilevel-save-library"));
        var service = new dmmt.service.ProjectService();
        var library = new dmmt.service.MapLibraryService(root, service);
        var multi = library.multiLevels();
        var created = multi.create(root, "Tower", java.util.List.of(
                new dmmt.service.MultiLevelService.PlanItem(new dmmt.service.MultiLevelService.Empty(), "Ground"),
                new dmmt.service.MultiLevelService.PlanItem(new dmmt.service.MultiLevelService.Empty(), "Upper")), null);
        var loaded = multi.loadLevel(created.manifestFile(), null);
        var fixture = new AtomicReference<Fixture>();
        var result = new AtomicReference<CompletableFuture<dmmt.remote.RemoteSaves.Update>>();
        onFx(() -> {
            var f = fixture();
            fixture.set(f);
            set(f.app, "mapLibrary", library);
            f.app.state.setProject(loaded.project());
            f.app.state.setProjectFile(loaded.levelFile());
            f.app.state.setMultiLevelFile(created.manifestFile());
            f.app.state.setMultiLevelManifest(loaded.manifest());
            f.app.state.setCurrentLevelId(loaded.level().getId());
            loaded.project().getLighting().setTimeOfDayPreset("NIGHT");
            f.host.switchedContext();
            var state = f.host.saves().state();
            result.set(f.host.saves().exchange(new dmmt.remote.RemoteSaves.Query(new dmmt.remote.RemoteSaves.Request(
                    state.sessionId(), state.contextId(), UUID.randomUUID(), state.nextSequence(), state.revision(), null, null)), () -> {}));
        });
        try {
            assertEquals(dmmt.remote.RemotePlayerSession.Status.ACCEPTED,
                    result.get().get(30, TimeUnit.SECONDS).receipt().status());
            var manifest = multi.loadManifest(created.manifestFile());
            String other = manifest.getLevels().stream().filter(level -> !level.getId().equals(loaded.level().getId()))
                    .findFirst().orElseThrow().getId();
            assertEquals("NIGHT", multi.loadLevelForPreparation(created.manifestFile(), other).project()
                    .getLighting().getTimeOfDayPreset());
        } finally {
            onFx(() -> fixture.get().app.remoteWorkspace.endRemoteWorkspace());
        }
    }

    @Test
    void standaloneFramesAndEditsNeverInitializeRemoteServicesOrInspectRemoteState() throws Exception {
        onFx(() -> {
            var app = application("standalone-opt-in.ini");
            // A missing project makes accidental synchronization capture fail rather than hiding its cost.
            app.state.setProject(null);
            for (int i = 0; i < 100; i++) {
                app.remoteWorkspace.remoteFrameBoundary();
                app.remoteWorkspace.requestRemoteWorkspaceCommit();
                invoke(app, "handoutsChanged");
            }
            for (String name : java.util.List.of("remoteSessionWorker", "remoteHostingController",
                    "remoteConnectionController", "remoteWorkspaceHost", "remoteWorkspaceReplica",
                    "remoteHandoutHost", "remoteHandoutLibrary", "remoteSettingsLink", "remoteViewStamp", "remoteSaveLink")) {
                assertNull(get(FxTestSupport.fieldOwner(app, name), name), name + " must remain uninitialized in standalone mode.");
            }
            assertFalse((boolean) app.remoteWorkspace.remoteCommitPending);
            assertFalse((boolean) app.remoteWorkspace.remoteCommitScheduled);
        });
    }

    @Test
    void remotePreparationWorkersAreLazyAndReleaseTheirThreadsAfterExplicitWork() throws Exception {
        var executor = new AtomicReference<java.util.concurrent.ThreadPoolExecutor>();
        onFx(() -> {
            var app = application("worker-opt-in.ini");
            assertNull(app.remoteSession.remoteSessionWorker);
            var worker = (java.util.concurrent.ThreadPoolExecutor) app.remoteSession.remoteSessionWorker();
            executor.set(worker);
            assertEquals(0, worker.getPoolSize(), "Even opening setup must not start preparation threads by itself.");
            assertTrue(worker.allowsCoreThreadTimeOut());
        });
        try {
            executor.get().submit(() -> {}).get(5, TimeUnit.SECONDS);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (executor.get().getPoolSize() != 0 && System.nanoTime() < deadline) Thread.sleep(20);
            assertEquals(0, executor.get().getPoolSize(), "No idle remote preparation threads may remain.");
            executor.get().submit(() -> {}).get(5, TimeUnit.SECONDS);
        } finally {
            executor.get().shutdown();
            assertTrue(executor.get().awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void stoppedHostReturnsToInertStandaloneBoundariesAndCanHostAgain() throws Exception {
        onFx(() -> {
            var f = fixture();
            try {
                f.app.remoteWorkspace.endRemoteWorkspace();
                f.app.state.setProject(null);
                f.app.remoteWorkspace.remoteFrameBoundary();
                f.app.remoteWorkspace.requestRemoteWorkspaceCommit();
                invoke(f.app, "handoutsChanged");
                for (String name : java.util.List.of("remoteWorkspaceHost", "remoteHandoutHost",
                        "remoteHandoutLibrary", "remotePlayerHost", "remoteViewStamp")) {
                    assertNull(get(FxTestSupport.fieldOwner(f.app, name), name), name + " must be detached on stop.");
                }
                assertFalse((boolean) f.app.remoteWorkspace.remoteCommitPending);
                f.app.state.setProject(f.project);
                var restarted = f.app.remoteWorkspace.beginRemoteWorkspace(f.store, directory.resolve("cache"), Runnable::run);
                assertTrue(restarted.ready());
                assertNotEquals(f.host, restarted);
                f.project.getTokens().getFirst().setX(42);
                f.app.remoteWorkspace.requestRemoteWorkspaceCommit();
                assertEquals(42, restarted.state().document().materialize(new DmProject.CameraState())
                        .getTokens().getFirst().getX());
            } finally {
                f.app.remoteWorkspace.endRemoteWorkspace();
            }
        });
    }

    @Test
    void sameHandoutWindowControlsHostPresentationAndDisconnectRestoresLocalBoardWithoutHidingHost() throws Exception {
        var fixture = new AtomicReference<ClientFixture>();
        onFx(() -> {
            var f = clientFixture(true, true);
            fixture.set(f);
            f.host.app.playerWindow.playerStage = new javafx.stage.Stage();
            f.host.app.playerWindow.playerCanvas = new javafx.scene.canvas.Canvas(1920, 1080);
        });
        try {
            awaitFx(() -> {
                var f = fixture.get();
                f.client.remoteWorkspace.remoteReplicaFrameBoundary();
                var link = (dmmt.remote.RemoteHandoutLink) get(f.client, "remoteHandoutLink");
                return link.canEdit();
            });
            onFx(() -> {
                var f = fixture.get();
                var window = (dmmt.ui.HandoutWindow) get(f.client, "handoutWindow");
                assertNull(get(window, "recents"), "Remote board must not open the standalone client recent library.");
                window.applySnapshot(new dmmt.ui.HandoutWindow.Snapshot(
                        java.util.List.of(new javafx.scene.image.WritableImage(12, 8)), 90, true, true, java.util.List.of(0)));
                invoke(f.client, "handoutsChanged");
            });
            awaitFx(() -> {
                var f = fixture.get();
                f.client.remoteWorkspace.remoteReplicaFrameBoundary();
                return ((dmmt.remote.RemoteHandoutLink) get(f.client, "remoteHandoutLink")).canEdit();
            });
            onFx(() -> {
                var f = fixture.get();
                var host = (dmmt.ui.HandoutWindow) get(f.host.app, "handoutWindow");
                assertNotNull(host, () -> f.host.host.handouts().exchange(new dmmt.remote.RemoteHandouts.Query(null), () -> {}).join().toString());
                assertTrue(host.isShownToPlayers());
                assertEquals(90, host.getRotation());
                assertTrue(host.isMirrored());
                assertEquals(1, host.getImages().size());
                var local = get(f.client, "retainedLocalHandoutWindow");
                assertNotSame(local, get(f.client, "handoutWindow"));
                set(f.client, "stopping", true);
                f.client.remoteWorkspace.endRemoteReplica();
                assertTrue(host.isShownToPlayers(), "Disconnect must leave A's handout output running.");
                assertSame(local, get(f.client, "handoutWindow"));
                assertEquals(7, ((dmmt.ui.HandoutWindow) local).getImages().getFirst().getWidth());
                assertNull(f.client.playerWindow.playerStage);
            });
        } finally {
            onFx(() -> {
                var f = fixture.get();
                set(f.client, "stopping", true);
                f.client.remoteWorkspace.endRemoteReplica();
                f.settings.close();
                f.host.app.remoteWorkspace.endRemoteWorkspace();
                f.host.app.playerWindow.closePlayerWindow();
                var hostWindow = (dmmt.ui.HandoutWindow) get(f.host.app, "handoutWindow");
                if (hostWindow != null) hostWindow.close();
                var local = (dmmt.ui.HandoutWindow) get(f.client, "handoutWindow");
                if (local != null) local.close();
            });
        }
    }

    private static void awaitFx(java.util.concurrent.Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        var result = new java.util.concurrent.atomic.AtomicBoolean();
        do {
            onFx(() -> result.set(condition.call()));
            if (result.get()) return;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        fail("Remote JavaFX state did not become ready.");
    }

    @Test
    void acceptedClientCalibrationRefreshesHostControlsWithoutWaitingForAFocusChange() throws Exception {
        onFx(() -> {
            var f = clientFixture();
            try {
                var tile = new javafx.scene.control.Spinner<Double>(0.1, 10, 1, 0.05);
                f.host.app.controls.tileInchesSpinner = tile;
                ((AppSettings) get(f.client, "preferences")).putDouble("player.tileInches", 2);
                f.client.remoteWorkspace.remoteReplicaFrameBoundary();
                assertEquals(2, ((AppSettings) get(f.host.app, "preferences")).getDouble("player.tileInches", 0));
                assertEquals(1, tile.getValue());
                f.host.app.remoteSession.remoteSessionLifecycleBoundary();
                assertEquals(2, tile.getValue());
            } finally {
                set(f.client, "stopping", true);
                f.client.remoteWorkspace.endRemoteReplica();
                f.settings.close();
                f.host.app.remoteWorkspace.endRemoteWorkspace();
            }
        });
    }

    @Test
    void clientUsesHostPlayerGeometryAndControlsOutputAndPointersWithoutCreatingLocalCanvases() throws Exception {
        var fixture = new AtomicReference<ClientFixture>();
        onFx(() -> {
            var f = clientFixture(true);
            fixture.set(f);
            assertFalse(f.replica.canEdit());
            f.host.app.playerWindow.playerStage = new javafx.stage.Stage();
            f.host.app.playerWindow.playerCanvas = new javafx.scene.canvas.Canvas(1920, 1080);
            f.client.remoteWorkspace.remoteReplicaFrameBoundary();
            f.client.remoteWorkspace.remoteReplicaFrameBoundary();
            assertTrue(f.replica.canEdit());
            var rect = (dmmt.render.CanvasMapRenderer.WorldRect) f.client.playerViewport.getPlayerViewportRect();
            double zoom = (f.client.state.getProject()).getViews().getPlayerCamera().getZoom();
            assertEquals(1920 / zoom, rect.width());
            assertEquals(1080 / zoom, rect.height());
            assertTrue((boolean) f.client.playerWindow.playerOutputVisible());
            assertNull(f.client.playerWindow.playerCanvas);
            assertNull(f.client.playerWindow.playerStage);
            f.client.playerWindow.controlRemotePlayer(RemotePlayerSession.Action.SCALE_TEST, true, 0);
            assertTrue((boolean) get(f.host.app, "showScaleTestSquare"));
        });
        onFx(() -> {
            var f = fixture.get();
            f.client.remoteWorkspace.remoteReplicaFrameBoundary();
            assertTrue((boolean) get(f.client, "showScaleTestSquare"));
            int history = f.host.app.editorHistory.undoEntries().size();
            f.client.canvas.addPing(125.0, 200.0);
            assertEquals(1, f.host.project.getActivePings().size());
            assertEquals(125, f.host.project.getActivePings().getFirst().getX());
            assertEquals(1, (f.client.state.getProject()).getActivePings().size());
            f.host.app.canvas.addPing(600.0, 700.0);
            f.client.remoteWorkspace.remoteReplicaFrameBoundary();
            assertEquals(2, (f.client.state.getProject()).getActivePings().size());
            assertEquals(history, f.host.app.editorHistory.undoEntries().size());

            f.client.canvas.hoverInsideCanvas = true;
            f.client.canvas.laserToolActive = true;
            f.client.playerWindow.addLaserPoint(40.0, 50.0);
            f.host.app.canvas.hoverInsideCanvas = true;
            f.host.app.canvas.laserToolActive = true;
            f.host.app.playerWindow.addLaserPoint(80.0, 90.0);
            f.client.remoteWorkspace.remoteReplicaFrameBoundary();
            var receivedHost = (java.util.List<?>) f.host.app.playerWindow.remoteLaserTrail;
            var receivedClient = (java.util.List<?>) f.client.playerWindow.remoteLaserTrail;
            assertEquals(40, ((dmmt.render.CanvasMapRenderer.LaserPoint) receivedHost.getLast()).x());
            assertEquals(80, ((dmmt.render.CanvasMapRenderer.LaserPoint) receivedClient.getLast()).x());
            assertEquals(1, ((java.util.List<?>) f.host.app.playerWindow.laserTrail).size());
            var hostSettings = (AppSettings) get(f.host.app, "preferences");
            int priorTrail = dmmt.service.Tuning.LASER_TRAIL_MS.get();
            try {
                hostSettings.applyEdit("laser.trailMs", "0");
                Thread.sleep(2);
                f.client.playerWindow.pruneLaserTrail();
                assertFalse(((java.util.List<?>) f.client.playerWindow.remoteLaserTrail).isEmpty());
                f.client.playerWindow.remoteLaserReceivedMillis = System.currentTimeMillis() - 600;
                f.client.playerWindow.pruneLaserTrail();
                assertFalse((boolean) f.client.playerWindow.remoteLaserActive);
                assertTrue(((java.util.List<?>) f.client.playerWindow.remoteLaserTrail).isEmpty());
            } finally {
                hostSettings.applyEdit("laser.trailMs", String.valueOf(priorTrail));
            }
            f.client.playerWindow.closePlayerWindow();
            assertNull(f.host.app.playerWindow.playerStage);
            assertNull(f.client.playerWindow.playerStage);
        });
        onFx(() -> {
            var f = fixture.get();
            try {
                f.client.remoteWorkspace.remoteReplicaFrameBoundary();
                assertNull(f.client.playerViewport.getPlayerViewportRect());
                f.connected.set(false);
                f.client.remoteWorkspace.remoteReplicaFrameBoundary();
                assertTrue(((java.util.List<?>) f.client.playerWindow.remoteLaserTrail).isEmpty());
            } finally {
                set(f.client, "stopping", true);
                f.client.remoteWorkspace.endRemoteReplica();
                f.settings.close();
                f.host.app.remoteWorkspace.endRemoteWorkspace();
                f.host.app.playerWindow.closePlayerWindow();
            }
        });
    }

    @Test
    void realClientEditorSubmitsToHostHistoryAndReturnsToItsOriginalObjectsAndPreferences() throws Exception {
        var context = new AtomicReference<ClientFixture>();
        onFx(() -> {
            var f = clientFixture();
            context.set(f);
            assertNotSame(f.local, f.client.state.getProject());
            assertTrue(f.replica.canEdit());
            assertEquals("0.4", ((AppSettings) get(f.client, "preferences")).get("ui.gridOpacity", null));
            var live = f.client.state.getProject();
            var token = live.getTokens().getFirst();
            f.client.editorHistory.execute("Client move",
                    (Runnable) () -> token.setX(88), (Runnable) () -> token.setX(0));
            assertEquals(88, f.host.project.getTokens().getFirst().getX());
            assertTrue(f.client.editorHistory.undoEntries().isEmpty());
            assertEquals(RemoteWorkspaceAuthority.Origin.REMOTE, f.host.host.state().history().undo().origin());
            assertEquals(13, f.local.getTokens().getFirst().getX());
        });
        onFx(() -> {
            var f = context.get();
            assertTrue(f.replica.canEdit());
            f.client.editorHistory.undo();
            assertEquals(0, f.host.project.getTokens().getFirst().getX());
        });
        onFx(() -> {
            var f = context.get();
            try {
                assertTrue(f.replica.canEdit());
                assertEquals(0, (f.client.state.getProject()).getTokens().getFirst().getX());
                set(f.client, "stopping", true);
                f.client.remoteWorkspace.endRemoteReplica();
                assertSame(f.local, f.client.state.getProject());
                assertEquals("local-token", f.client.state.getSelectedTokenId());
                assertEquals(1, f.client.editorHistory.undoEntries().size());
                assertEquals("0.9", ((AppSettings) get(f.client, "preferences")).get("ui.gridOpacity", null));
                f.client.editorHistory.undo();
                assertEquals(3, f.local.getTokens().getFirst().getX());
            } finally {
                f.client.remoteWorkspace.endRemoteReplica();
                f.settings.close();
                f.host.app.remoteWorkspace.endRemoteWorkspace();
            }
        });
    }

    @Test
    void clientLossCancelsUnfinishedGestureAndNeverRunsPersistentRevealOrCreatesPlayerOutput() throws Exception {
        onFx(() -> {
            var f = clientFixture();
            try {
                var live = f.client.state.getProject();
                var mask = live.getFog().getMask();
                var before = mask.copyBits();
                live.getLighting().getLights().add(DmProject.LightSource.builder().id("local-preview-light")
                        .x(300).y(300).range(140).castsShadows(false)
                        .revealMode(DmProject.RevealMode.PERSISTENT).build());
                invoke(f.client, "updateWorkspaceLighting");
                assertEquals(before, mask.copyBits());
                f.client.playerWindow.setPlayerFrozen(true);
                assertNull(f.client.playerWindow.frozenPlayerProject);
                f.client.playerWindow.openPlayerWindow();
                assertNull(f.client.playerWindow.playerStage);
                // The accepted freeze request is delivered asynchronously. Do not start a second edit while pending.
                f.client.tokenEditing.draggingToken = true;
                live.getTokens().getFirst().setX(999);
                f.connected.set(false);
                f.client.remoteWorkspace.remoteReplicaFrameBoundary();
                assertFalse((boolean) f.client.tokenEditing.draggingToken);
                assertFalse(f.replica.canEdit());
                assertEquals(0, (f.client.state.getProject()).getTokens().getFirst().getX());
                assertEquals(0, f.host.project.getTokens().getFirst().getX());
                assertEquals(13, f.local.getTokens().getFirst().getX());
            } finally {
                set(f.client, "stopping", true);
                f.client.remoteWorkspace.endRemoteReplica();
                f.settings.close();
                f.host.app.remoteWorkspace.endRemoteWorkspace();
            }
        });
    }

    private ClientFixture clientFixture() throws Exception {
        return clientFixture(false);
    }

    private ClientFixture clientFixture(boolean includePlayer) throws Exception {
        return clientFixture(includePlayer, false);
    }

    private ClientFixture clientFixture(boolean includePlayer, boolean includeHandouts) throws Exception {
        return clientFixture(includePlayer, includeHandouts, false);
    }

    private ClientFixture clientFixture(boolean includePlayer, boolean includeHandouts, boolean includeMapBrowser) throws Exception {
        var host = fixture();
        var client = application("client.ini");
        var local = new DmProject();
        var definition = new DmProject.TokenDefinition();
        definition.setId("local-definition");
        local.getTokenDefinitions().put(definition.getId(), definition);
        var token = DmProject.TokenInstance.builder().id("local-token").definitionId(definition.getId()).x(3).build();
        local.getTokens().add(token);
        local.getViews().getDmCamera().setX(800);
        client.state.setProject(local);
        client.state.setSelectedTokenId(token.getId());
        client.editorHistory.execute("Original local move",
                (Runnable) () -> token.setX(13), (Runnable) () -> token.setX(3));
        var preferences = (AppSettings) get(client, "preferences");
        if (includeMapBrowser) {
            var service = new dmmt.service.ProjectService();
            Path hostRoot = java.nio.file.Files.createDirectory(directory.resolve("host-map-browser"));
            java.nio.file.Files.writeString(hostRoot.resolve("Host-only map.dmmap"), "{}");
            set(host.app, "mapLibrary", new dmmt.service.MapLibraryService(hostRoot, service));
            Path localRoot = java.nio.file.Files.createDirectory(directory.resolve("local-map-browser"));
            java.nio.file.Files.writeString(localRoot.resolve("Local-only map.dmmap"), "{}");
            var localLibrary = new dmmt.service.MapLibraryService(localRoot, service);
            set(client, "mapLibrary", localLibrary);
            var browser = new dmmt.ui.MapBrowser(localLibrary, (dmmt.ui.MapBrowser.Host) client.library.createBrowserHost(),
                    new dmmt.service.RecentMaps(preferences));
            set(client, "mapBrowser", browser);
            ((javafx.scene.control.TextField) browser.lookup(".search-field")).setText("Local-only map");
        }
        preferences.applyEdit("ui.gridOpacity", "0.9");
        var hostPreferences = (AppSettings) get(host.app, "preferences");
        hostPreferences.applyEdit("ui.gridOpacity", "0.4");
        var settings = new HostSettingsAuthority(hostPreferences);
        var connected = new java.util.concurrent.atomic.AtomicBoolean(true);
        RemoteSettingsLink.Connection settingsWire = new RemoteSettingsLink.Connection() {
            @Override public boolean connected() { return connected.get(); }
            @Override public HostSettingsAuthority.State latest() { return settings.stateInMemory(); }
            @Override public CompletableFuture<HostSettingsAuthority.Result> send(HostSettingsAuthority.Request request) {
                return CompletableFuture.completedFuture(settings.execute(request));
            }
        };
        RemoteWorkspaceReplica.Connection wire = new RemoteWorkspaceReplica.Connection() {
            @Override public CompletableFuture<dmmt.remote.RemoteOperations.Reply> operation(
                    dmmt.remote.RemoteOperations.Query query) {
                return host.host.operations().exchange(query, () -> {});
            }
            @Override public java.util.function.Supplier<CompletableFuture<dmmt.remote.RemoteMapCatalog.Listing>> maps() {
                return () -> host.host.maps().query();
            }
            @Override public dmmt.remote.RemoteSaveLink.Connection saves() {
                return new dmmt.remote.RemoteSaveLink.Connection() {
                    @Override public boolean connected() { return connected.get(); }
                    @Override public CompletableFuture<dmmt.remote.RemoteSaves.Update> query(dmmt.remote.RemoteSaves.Query query) {
                        return host.host.saves().exchange(query, () -> {});
                    }
                };
            }
            @Override public dmmt.remote.RemoteHandoutLink.Connection handouts() {
                if (!includeHandouts) return null;
                return new dmmt.remote.RemoteHandoutLink.Connection() {
                    @Override public boolean connected() { return connected.get(); }
                    @Override public dmmt.remote.RemoteHandouts.State latest() {
                        return host.host.handouts().exchange(new dmmt.remote.RemoteHandouts.Query(null), () -> {}).join().state();
                    }
                    @Override public CompletableFuture<dmmt.remote.RemoteHandouts.Update> send(
                            dmmt.remote.RemoteHandouts.Request request) {
                        return host.host.handouts().exchange(new dmmt.remote.RemoteHandouts.Query(request), () -> {});
                    }
                    @Override public CompletableFuture<RemoteAssetStore.AssetDescriptor> transfer(
                            RemoteAssetTransfer.Direction direction, RemoteAssetStore.AssetDescriptor asset) {
                        return CompletableFuture.completedFuture(asset);
                    }
                };
            }
            @Override public RemotePlayerLink.Connection player() {
                if (!includePlayer) return null;
                return new RemotePlayerLink.Connection() {
                    UUID context;
                    RemotePlayerSession.Point laser;
                    final java.util.List<RemotePlayerSession.Pointer> received = new java.util.ArrayList<>();
                    private RemotePlayerSession.Update exchange(RemotePlayerSession.Request request,
                                                                 java.util.List<RemotePlayerSession.Ping> pings) {
                        var response = host.host.player().exchange(new RemotePlayerSession.Query(request,
                                new RemotePlayerSession.Pointer(context, laser, pings)));
                        received.add(response.pointer());
                        return response;
                    }
                    @Override public boolean connected() { return connected.get(); }
                    @Override public RemotePlayerSession.State latest() { return host.host.player().state(); }
                    @Override public java.util.List<RemotePlayerSession.Pointer> pointers() {
                        var frames = java.util.List.copyOf(received);
                        received.clear();
                        return frames;
                    }
                    @Override public CompletableFuture<RemotePlayerSession.Update> send(RemotePlayerSession.Request request) {
                        return CompletableFuture.completedFuture(exchange(request, java.util.List.of()));
                    }
                    @Override public void laser(UUID map, RemotePlayerSession.Point point) {
                        context = map;
                        laser = point;
                        exchange(null, java.util.List.of());
                    }
                    @Override public void ping(UUID map, RemotePlayerSession.Point point, long durationMillis) {
                        context = map;
                        exchange(null, java.util.List.of(new RemotePlayerSession.Ping(point, durationMillis)));
                    }
                };
            }
            @Override public boolean connected() { return connected.get(); }
            @Override public boolean ready() { return host.host.ready(); }
            @Override public RemoteWorkspaceAuthority.State latest() { return host.host.state(); }
            @Override public void close() { connected.set(false); }
            @Override public CompletableFuture<RemoteWorkspaceAuthority.Result> send(RemoteWorkspaceAuthority.Request request) {
                return host.host.executeAsync(request);
            }
            @Override public CompletableFuture<RemoteAssetStore.AssetDescriptor> transfer(
                    RemoteAssetTransfer.Direction direction, RemoteAssetStore.AssetDescriptor asset) {
                return CompletableFuture.failedFuture(new AssertionError("This fixture has no artwork."));
            }
        };
        if (includeHandouts) {
            var localHandout = new dmmt.ui.HandoutWindow(null, java.util.List.of(), () -> true, () -> {}, () -> {});
            localHandout.applySnapshot(new dmmt.ui.HandoutWindow.Snapshot(
                    java.util.List.of(new javafx.scene.image.WritableImage(7, 5)), 0, false, false, null));
            set(client, "handoutWindow", localHandout);
        }
        var replica = client.remoteWorkspace.beginRemoteReplica(wire, settingsWire, host.store,
                directory.resolve("client-cache"), Runnable::run);
        return new ClientFixture(client, local, host, settings, replica, connected);
    }

    private record ClientFixture(DungeonMasterMapToolApplication client, DmProject local, Fixture host,
                                 HostSettingsAuthority settings, RemoteWorkspaceReplica replica,
                                 java.util.concurrent.atomic.AtomicBoolean connected) {
    }

    @Test
    void remoteUndoAndRedoOperateTheHostsSharedHistoryAndRejectStaleDescriptions() throws Exception {
        onFx(() -> {
            var f = fixture();
            try {
                var token = f.project.getTokens().getFirst();
                f.app.editorHistory.execute("Host move",
                        (Runnable) () -> token.setX(25), (Runnable) () -> token.setX(0));
                var baseline = f.host.state();
                assertEquals("Host move", baseline.history().undo().label());
                assertEquals(RemoteWorkspaceAuthority.Origin.HOST, baseline.history().undo().origin());
                var undo = RemoteWorkspaceAuthority.historyRequest(baseline, RemoteWorkspaceAuthority.Operation.UNDO);
                var result = f.host.executeAsync(undo).join();
                assertEquals(RemoteWorkspaceAuthority.Status.ACCEPTED, result.status());
                assertEquals(0, token.getX());
                assertSame(result, f.host.executeAsync(undo).join());
                assertEquals("Host move", result.state().history().redo().label());
                var redo = RemoteWorkspaceAuthority.historyRequest(result.state(), RemoteWorkspaceAuthority.Operation.REDO);
                f.app.editorHistory.execute("New host move",
                        (Runnable) () -> token.setX(70), (Runnable) () -> token.setX(0));
                assertEquals(RemoteWorkspaceAuthority.Status.CONFLICT, f.host.executeAsync(redo).join().status());
                assertEquals(70, token.getX());
                baseline = f.host.state();
                assertEquals(RemoteWorkspaceAuthority.Status.ACCEPTED, f.host.executeAsync(
                        RemoteWorkspaceAuthority.historyRequest(baseline, RemoteWorkspaceAuthority.Operation.UNDO))
                        .join().status());
                baseline = f.host.state();
                assertEquals(RemoteWorkspaceAuthority.Status.ACCEPTED, f.host.executeAsync(
                        RemoteWorkspaceAuthority.historyRequest(baseline, RemoteWorkspaceAuthority.Operation.REDO))
                        .join().status());
                assertEquals(70, token.getX());
            } finally {
                f.app.remoteWorkspace.endRemoteWorkspace();
            }
        });
    }

    @Test
    void remoteEditsUseExistingHostHistoryPreservingCapturedObjectReferencesAndUnrelatedChanges() throws Exception {
        onFx(() -> {
            var f = fixture();
            try {
                var token = f.project.getTokens().getFirst();
                f.app.editorHistory.execute("Host move",
                        (Runnable) () -> token.setX(25), (Runnable) () -> token.setX(0));
                assertTrue(f.host.ready());
                var baseline = f.host.state();
                var client = baseline.document().materialize(new DmProject.CameraState());
                client.getTokens().getFirst().setX(80);
                var result = f.host.executeAsync(RemoteWorkspaceAuthority.diff(
                        baseline, RemoteProjectDocument.capture(client), "Move token")).join();
                assertEquals(RemoteWorkspaceAuthority.Status.ACCEPTED, result.status());
                assertSame(f.project, f.app.state.getProject());
                assertSame(token, f.project.getTokens().getFirst());
                var history = f.app.editorHistory.undoEntries();
                assertEquals(2, history.size());
                assertEquals(RemoteWorkspaceAuthority.Origin.REMOTE, history.getFirst().origin());
                f.project.getWeather().setType("RAIN");
                f.app.remoteWorkspace.requestRemoteWorkspaceCommit();
                assertTrue(f.host.ready());
                f.app.editorHistory.undo();
                assertEquals(25, token.getX());
                assertEquals("RAIN", f.project.getWeather().getType());
                assertTrue(f.host.ready());
                f.app.editorHistory.undo();
                assertEquals(0, token.getX(), "The original host history closure still refers to the live token.");
                f.app.editorHistory.redo();
                assertEquals(25, token.getX());
                f.app.editorHistory.redo();
                assertEquals(80, token.getX());
                assertEquals("RAIN", f.project.getWeather().getType());
            } finally {
                f.app.remoteWorkspace.endRemoteWorkspace();
            }
        });
    }

    @Test
    void hostDragLocksOnlyItsTargetsAndNeverPublishesTheUnfinishedPreview() throws Exception {
        onFx(() -> {
            var f = fixture();
            try {
                var token = f.project.getTokens().getFirst();
                f.app.state.setSelectedTokenId(token.getId());
                f.app.tokenEditing.draggingToken = true;
                token.setX(999);
                var baseline = f.host.state();
                var client = baseline.document().materialize(new DmProject.CameraState());
                client.getWeather().setType("SNOW");
                var result = f.host.execute(RemoteWorkspaceAuthority.diff(
                        baseline, RemoteProjectDocument.capture(client), "Snow"));
                assertEquals(RemoteWorkspaceAuthority.Status.ACCEPTED, result.status());
                assertEquals(999, token.getX());
                assertEquals(0, f.host.state().document().materialize(
                        new DmProject.CameraState()).getTokens().getFirst().getX());
                baseline = f.host.state();
                client = baseline.document().materialize(new DmProject.CameraState());
                client.getTokens().getFirst().setX(17);
                assertEquals(RemoteWorkspaceAuthority.Status.BUSY, f.host.execute(RemoteWorkspaceAuthority.diff(
                        baseline, RemoteProjectDocument.capture(client), "Conflicting drag")).status());
                f.app.tokenEditing.draggingToken = false;
                f.app.editorHistory.record("Host drag",
                        (Runnable) () -> token.setX(999), (Runnable) () -> token.setX(0));
                assertTrue(f.host.ready());
                assertEquals(999, f.host.state().document().materialize(
                        new DmProject.CameraState()).getTokens().getFirst().getX());
            } finally {
                f.app.remoteWorkspace.endRemoteWorkspace();
            }
        });
    }

    @Test
    void hostCompletesPersistentRevealInTheSameRemoteHistoryEntryAndUndoDoesNotRevealItAgain() throws Exception {
        onFx(() -> {
            var f = fixture();
            try {
                f.app.remoteWorkspace.endRemoteWorkspace();
                f.project.getLighting().getLights().add(DmProject.LightSource.builder()
                        .id("persistent").x(300).y(300).range(140).castsShadows(false).enabled(true)
                        .revealMode(DmProject.RevealMode.PERSISTENT).build());
                var host = f.app.remoteWorkspace.beginRemoteWorkspace(f.store, directory.resolve("cache"), Runnable::run);
                var before = f.project.getFog().getMask().copyBits();
                var baseline = host.state();
                var client = baseline.document().materialize(new DmProject.CameraState());
                client.getLighting().getLights().getFirst().setX(700);
                f.app.fogEditing.fogDragging = true;
                assertEquals(RemoteWorkspaceAuthority.Status.BUSY, host.execute(RemoteWorkspaceAuthority.diff(
                        baseline, RemoteProjectDocument.capture(client), "Move while host paints fog")).status());
                assertEquals(300, f.project.getLighting().getLights().getFirst().getX());
                assertEquals(before, f.project.getFog().getMask().copyBits());
                f.app.fogEditing.fogDragging = false;
                baseline = host.state();
                var result = host.execute(RemoteWorkspaceAuthority.diff(
                        baseline, RemoteProjectDocument.capture(client), "Move persistent light"));
                assertEquals(RemoteWorkspaceAuthority.Status.ACCEPTED, result.status());
                assertNotEquals(before, f.project.getFog().getMask().copyBits());
                assertEquals(f.project.getFog().getMask().copyBits(),
                        host.state().document().materialize(new DmProject.CameraState()).getFog().getMask().copyBits());
                f.app.editorHistory.undo();
                assertTrue(host.ready());
                f.app.remoteWorkspace.remoteWorkspaceFrameBoundary();
                assertEquals(before, f.project.getFog().getMask().copyBits());
                assertEquals(300, f.project.getLighting().getLights().getFirst().getX());
                f.app.editorHistory.redo();
                assertTrue(host.ready());
                assertEquals(700, f.project.getLighting().getLights().getFirst().getX());
            } finally {
                f.app.remoteWorkspace.endRemoteWorkspace();
            }
        });
    }

    @Test
    void unrelatedRemoteEditsDoNotSuppressTheHostsUnfinishedPersistentLightReveal() throws Exception {
        onFx(() -> {
            var f = fixture();
            try {
                f.app.remoteWorkspace.endRemoteWorkspace();
                var light = DmProject.LightSource.builder().id("host-light").x(300).y(300).range(100)
                        .castsShadows(false).enabled(true).revealMode(DmProject.RevealMode.PERSISTENT).build();
                f.project.getLighting().getLights().add(light);
                var host = f.app.remoteWorkspace.beginRemoteWorkspace(f.store, directory.resolve("cache"), Runnable::run);
                var before = f.project.getFog().getMask().copyBits();
                f.app.state.setSelectedLight(light);
                f.app.lightEditing.draggingLight = true;
                light.setX(700);
                var baseline = host.state();
                var client = baseline.document().materialize(new DmProject.CameraState());
                client.getWeather().setType("RAIN");
                assertEquals(RemoteWorkspaceAuthority.Status.ACCEPTED, host.execute(RemoteWorkspaceAuthority.diff(
                        baseline, RemoteProjectDocument.capture(client), "Rain")).status());
                ((dmmt.lighting.LightingEngine) get(f.app, "lightingEngine")).update(f.project);
                assertNotEquals(before, f.project.getFog().getMask().copyBits());
                assertEquals(before, host.state().document().materialize(
                        new DmProject.CameraState()).getFog().getMask().copyBits());
                f.app.lightEditing.draggingLight = false;
            } finally {
                f.app.remoteWorkspace.endRemoteWorkspace();
            }
        });
    }

    @Test
    void freezingChangesRealPlayerOutputAndIsUndoableWithoutOpeningALocalPlayerWindow() throws Exception {
        onFx(() -> {
            var f = fixture();
            try {
                var baseline = f.host.state();
                var client = baseline.document().materialize(new DmProject.CameraState());
                client.getViews().setPlayerFrozen(true);
                assertEquals(RemoteWorkspaceAuthority.Status.ACCEPTED, f.host.execute(RemoteWorkspaceAuthority.diff(
                        baseline, RemoteProjectDocument.capture(client), "Freeze player view")).status());
                assertNotNull(f.app.playerWindow.frozenPlayerProject);
                assertNull(f.app.playerWindow.playerStage);
                f.app.editorHistory.undo();
                assertNull(f.app.playerWindow.frozenPlayerProject);
                assertFalse(f.project.getViews().isPlayerFrozen());
                f.app.editorHistory.redo();
                assertNotNull(f.app.playerWindow.frozenPlayerProject);
            } finally {
                f.app.remoteWorkspace.endRemoteWorkspace();
            }
        });
    }

    @Test
    void realMapSwitchRotatesContextEvenWhenReturningToTheSameMap() throws Exception {
        onFx(() -> {
            var f = fixture();
            try {
                var initial = f.host.state().contextId();
                var other = new DmProject();
                invoke(f.app, "switchProject", other, null);
                var second = f.host.state().contextId();
                assertNotEquals(initial, second);
                invoke(f.app, "switchProject", f.project, null);
                assertNotEquals(initial, f.host.state().contextId());
                assertNotEquals(second, f.host.state().contextId());
            } finally {
                f.app.remoteWorkspace.endRemoteWorkspace();
            }
        });
    }

    @Test
    void hostMapOperationsCreateRenameAndRejectStaleWorkspaceConfirmations() throws Exception {
        Fixture f = fxValue(this::fixture);
        Path root = Files.createDirectory(directory.resolve("remote-map-actions"));
        onFx(() -> set(f.app, "mapLibrary", new dmmt.service.MapLibraryService(root, new ProjectService())));
        var mapper = dmmt.service.JsonMappers.create();
        try {
            var listing = mapper.treeToValue(operationQuery(f, "maps", "list", mapper.nullNode()),
                    dmmt.remote.RemoteMaps.Listing.class);
            var options = mapper.createObjectNode().put("discardUnsaved", true)
                    .put("workspaceRevision", fxValue(() -> f.host.state().revision()));
            var create = new dmmt.remote.RemoteMaps.Command(listing.context(), listing.revision(), List.of(),
                    listing.nodes().getFirst().id(), "Remote cave", options);
            assertEquals(dmmt.remote.RemoteOperations.Status.ACCEPTED,
                    operationCommand(f, "maps", "new", mapper.valueToTree(create)).status());
            Path file = fxValue(() -> f.app.state.getProjectFile());
            assertTrue(Files.isRegularFile(file));
            assertTrue(file.startsWith(root));
            awaitFx(f.host::ready);
            DmProject beforeRename = fxValue(() -> f.app.state.getProject());
            onFx(() -> f.app.editorHistory.execute("Before rename",
                    (Runnable) () -> beforeRename.getViews().setPlayerZoomStep(1),
                    (Runnable) () -> beforeRename.getViews().setPlayerZoomStep(0)));
            awaitFx(f.host::ready);
            var beforeRenameHistory = fxValue(() -> f.host.state().history());
            listing = mapper.treeToValue(operationQuery(f, "maps", "list", mapper.nullNode()),
                    dmmt.remote.RemoteMaps.Listing.class);
            options = mapper.createObjectNode().put("workspaceRevision", fxValue(() -> f.host.state().revision()));
            var rename = new dmmt.remote.RemoteMaps.Command(listing.context(), listing.revision(),
                    List.of(listing.current()), null, "Renamed on A", options);
            assertEquals(dmmt.remote.RemoteOperations.Status.ACCEPTED,
                    operationCommand(f, "maps", "rename", mapper.valueToTree(rename)).status());
            Path renamed = fxValue(() -> f.app.state.getProjectFile());
            assertFalse(Files.exists(file));
            assertTrue(Files.isRegularFile(renamed));
            assertEquals("Renamed on A.dmmap", renamed.getFileName().toString());
            awaitFx(f.host::ready);
            assertSame(beforeRename, fxValue(() -> f.app.state.getProject()));
            assertEquals(beforeRenameHistory, fxValue(() -> f.host.state().history()));
            listing = mapper.treeToValue(operationQuery(f, "maps", "list", mapper.nullNode()),
                    dmmt.remote.RemoteMaps.Listing.class);
            long staleRevision = fxValue(() -> f.host.state().revision());
            onFx(() -> {
                DmProject live = f.app.state.getProject();
                f.app.editorHistory.execute("Host viewport change",
                        (Runnable) () -> live.getViews().setPlayerZoomStep(2),
                        (Runnable) () -> live.getViews().setPlayerZoomStep(0));
            });
            awaitFx(f.host::ready);
            var stale = new dmmt.remote.RemoteMaps.Command(listing.context(), listing.revision(),
                    List.of(listing.current()), null, "Should not be renamed",
                    mapper.createObjectNode().put("workspaceRevision", staleRevision));
            assertEquals(dmmt.remote.RemoteOperations.Status.FAILED,
                    operationCommand(f, "maps", "rename", mapper.valueToTree(stale)).status());
            assertTrue(Files.isRegularFile(renamed));
            assertEquals(renamed, fxValue(() -> f.app.state.getProjectFile()));
        } finally {
            onFx(f.app.remoteWorkspace::endRemoteWorkspace);
        }
    }

    @Test
    void importingOneFileAsAFolderDoesNotLeaveTheUnsavedHostWorkspace() throws Exception {
        Fixture f = fxValue(this::fixture);
        Path root = Files.createDirectory(directory.resolve("remote-folder-import"));
        onFx(() -> set(f.app, "mapLibrary", new dmmt.service.MapLibraryService(root, new ProjectService())));
        Path source = Files.writeString(directory.resolve("FolderSource.uvtt"), "{\"pixels_per_grid\":100}");
        var asset = f.store.publishRequiredAsset(source);
        Files.delete(source);
        var mapper = dmmt.service.JsonMappers.create();
        try {
            var listing = mapper.treeToValue(operationQuery(f, "maps", "list", mapper.nullNode()),
                    dmmt.remote.RemoteMaps.Listing.class);
            var options = mapper.valueToTree(new dmmt.remote.RemoteMapFiles.Import(List.of(
                    new dmmt.remote.RemoteMapFiles.Input("FolderSource.uvtt", asset, "Subfolder")), false, null, null));
            ((com.fasterxml.jackson.databind.node.ObjectNode) options)
                    .put("workspaceRevision", fxValue(() -> f.host.state().revision()));
            var checkOptions = mapper.createObjectNode();
            checkOptions.putArray("names").add("FolderSource.uvtt");
            var preflight = operationQuery(f, "maps", "importPreflight", mapper.valueToTree(
                    new dmmt.remote.RemoteMaps.Command(listing.context(), listing.revision(), List.of(), null, null, checkOptions)));
            ((com.fasterxml.jackson.databind.node.ObjectNode) options).set("preflight", preflight.path("preflight"));
            ((com.fasterxml.jackson.databind.node.ObjectNode) options).putArray("duplicateAccepted");
            var command = new dmmt.remote.RemoteMaps.Command(listing.context(), listing.revision(), List.of(),
                    listing.nodes().getFirst().id(), null, options);
            assertEquals(dmmt.remote.RemoteOperations.Status.ACCEPTED,
                    operationCommand(f, "maps", "importFolder", mapper.valueToTree(command)).status());
            assertSame(f.project, fxValue(() -> f.app.state.getProject()));
            assertNull(fxValue(() -> f.app.state.getProjectFile()));
            assertTrue(Files.isRegularFile(root.resolve("Subfolder").resolve("FolderSource").resolve("FolderSource.dmmap")));
        } finally {
            onFx(f.app.remoteWorkspace::endRemoteWorkspace);
        }
    }

    @Test
    void unavailableAudioRemovesItsApiGroupWithoutRemovingOtherControls() throws Exception {
        onFx(() -> {
            var f = fixture();
            try {
                var api = new dmmt.api.DmControlApi(new dmmt.ui.ControlVisibility());
                api.add("audio.play", new javafx.scene.control.Button("Play"));
                api.add("ui.settings", new javafx.scene.control.Button("Settings"));
                set(f.app, "controlApi", api);
                assertEquals(1, api.describe(List.of("audio.play")).size());
                f.app.controls.registerAudioApiControls();
                assertTrue(api.describe(List.of("audio.play")).isEmpty());
                assertEquals(1, api.describe(List.of("ui.settings")).size());
            } finally {
                f.app.remoteWorkspace.endRemoteWorkspace();
            }
        });
    }

    private com.fasterxml.jackson.databind.JsonNode operationQuery(Fixture fixture, String domain, String action,
                                                                    com.fasterxml.jackson.databind.JsonNode payload) throws Exception {
        var result = fxValue(() -> fixture.host.operations().exchange(
                new dmmt.remote.RemoteOperations.Query(null, domain, action, payload), () -> {}));
        return result.get(10, TimeUnit.SECONDS).value();
    }

    private dmmt.remote.RemoteOperations.Reply operationCommand(Fixture fixture, String domain, String action,
                                                                com.fasterxml.jackson.databind.JsonNode payload) throws Exception {
        var baseline = fxValue(() -> fixture.host.operations().exchange(
                new dmmt.remote.RemoteOperations.Query(null, null, null, null), () -> {}).join());
        var command = new dmmt.remote.RemoteOperations.Command(baseline.sessionId(), java.util.UUID.randomUUID(),
                baseline.nextSequence(), domain, action, payload);
        var query = new dmmt.remote.RemoteOperations.Query(command, null, null, null);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        dmmt.remote.RemoteOperations.Reply reply;
        do {
            reply = fxValue(() -> fixture.host.operations().exchange(query, () -> {}).join());
            if (reply.status() != dmmt.remote.RemoteOperations.Status.RUNNING) return reply;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        fail("The host map operation did not finish.");
        return reply;
    }

    private static <T> T fxValue(java.util.concurrent.Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(30, TimeUnit.SECONDS);
    }

    private Fixture fixture() throws Exception {
        var app = application("settings.ini");
        var project = new DmProject();
        var definition = new DmProject.TokenDefinition();
        definition.setId("definition");
        project.getTokenDefinitions().put(definition.getId(), definition);
        project.getTokens().add(DmProject.TokenInstance.builder().id("token").definitionId("definition").build());
        app.state.setProject(project);
        new FogService().ensureMask(project);
        var store = new RemoteAssetStore(directory.resolve("store"), 1024, 8192, 4096);
        var host = app.remoteWorkspace.beginRemoteWorkspace(store, directory.resolve("cache"), Runnable::run);
        assertTrue(host.ready());
        return new Fixture(app, project, store, host);
    }

    private DungeonMasterMapToolApplication application(String settingsFile) {
        String prior = System.getProperty(AppSettings.SYSTEM_PROPERTY);
        System.setProperty(AppSettings.SYSTEM_PROPERTY, directory.resolve(settingsFile).toString());
        try {
            return new DungeonMasterMapToolApplication();
        } finally {
            if (prior == null) {
                System.clearProperty(AppSettings.SYSTEM_PROPERTY);
            } else {
                System.setProperty(AppSettings.SYSTEM_PROPERTY, prior);
            }
        }
    }

    private record Fixture(DungeonMasterMapToolApplication app, DmProject project,
                           RemoteAssetStore store, RemoteWorkspaceHost host) {
    }

    private static Object get(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static void set(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Object invoke(Object target, String name, Object... arguments) throws Exception {
        Method method = java.util.Arrays.stream(target.getClass().getDeclaredMethods())
                .filter(m -> m.getName().equals(name) && m.getParameterCount() == arguments.length)
                .findFirst().orElseThrow();
        method.setAccessible(true);
        return method.invoke(target, arguments);
    }

    private static void onFx(CheckedAction action) throws Exception {
        var task = new FutureTask<Void>(() -> {
            action.run();
            return null;
        });
        Platform.runLater(task);
        task.get(30, TimeUnit.SECONDS);
    }

    private interface CheckedAction {
        void run() throws Exception;
    }
}
