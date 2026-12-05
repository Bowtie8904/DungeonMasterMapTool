package dmmt.app;

import dmmt.DungeonMasterMapToolLauncher;
import javafx.application.Platform;
import javafx.scene.canvas.Canvas;

import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

public final class FxTestSupport {
    private FxTestSupport() {
    }

    /** Sets one of the gesture and pointer-mode flags, named as in the class that owns it, for tests that loop over them. */
    static void setGestureFlag(DungeonMasterMapToolApplication app, String flag, boolean value) {
        switch (flag) {
            case "draggingLight" -> app.lightEditing.draggingLight = value;
            case "draggingLayer" -> app.imageLayers.draggingLayer = value;
            case "resizingLayer" -> app.imageLayers.resizingLayer = value;
            case "draggingOverlay" -> app.overlayEditing.draggingOverlay = value;
            case "resizingOverlay" -> app.overlayEditing.resizingOverlay = value;
            case "draggingText" -> app.textEditing.draggingText = value;
            case "draggingToken" -> app.tokenEditing.draggingToken = value;
            case "resizingToken" -> app.tokenEditing.resizingToken = value;
            case "rotatingToken" -> app.tokenEditing.rotatingToken = value;
            case "draggingPlayerViewport" -> app.playerViewport.draggingPlayerViewport = value;
            case "panningDmCamera" -> app.pointer.panningDmCamera = value;
            case "canvasMouseDown" -> app.pointer.canvasMouseDown = value;
            case "pingArmed" -> app.pointer.pingArmed = value;
            case "laserToolActive" -> app.pointer.laserToolActive = value;
            case "laserActive" -> app.playerWindow.laserActive = value;
            case "draggingGroup" -> app.groupSelection.draggingGroup = value;
            case "marqueeActive" -> app.groupSelection.marqueeActive = value;
            case "fogDragging" -> app.fogEditing.fogDragging = value;
            default -> throw new IllegalArgumentException("Unknown gesture flag: " + flag);
        }
    }

    /**
     * Stops the adjacent-level prefetch and the level previews and waits for the image work already running, so a
     * test's temporary map files are no longer open when JUnit deletes them. Call it at the end of a test that opened
     * a multilevel map.
     */
    static void finishBackgroundMapWork(DungeonMasterMapToolApplication app) throws java.io.IOException {
        app.mapSession.stopPrefetch();
        app.multiLevel.levelPreviews.close();
        // The image lane has one worker: a foreground task runs only after the task in progress ended.
        dmmt.service.WorkScheduler.shared().run(dmmt.service.WorkScheduler.Kind.IMAGE, () -> null);
    }

    /** The remote session and workspace parts, named as in the class that owns them. */
    static Object remotePart(DungeonMasterMapToolApplication app, String name) {
        return switch (name) {
            case "remoteSessionWorker" -> app.remoteSession.remoteSessionWorker;
            case "remoteHostingController" -> app.remoteSession.remoteHostingController;
            case "remoteConnectionController" -> app.remoteSession.remoteConnectionController;
            case "remoteWorkspaceHost" -> app.remoteHosting.remoteWorkspaceHost;
            case "remoteWorkspaceReplica" -> app.remoteWorkspace.remoteWorkspaceReplica;
            case "remoteViewStamp" -> app.remoteHosting.remoteViewStamp;
            case "replicaViewStamp" -> app.remoteWorkspace.remoteViewStamp;
            case "remoteHandoutHost" -> app.remoteHandoutHost;
            case "remoteHandoutLibrary" -> app.remoteHandoutLibrary;
            case "remoteSettingsLink" -> app.replicaLinks.settings;
            case "remoteSaveLink" -> app.remoteSave.link;
            case "remotePlayerHost" -> app.remotePlayerHost;
            default -> throw new IllegalArgumentException("Unknown remote part: " + name);
        };
    }

    /**
     * Gives the DM view the map canvas, the fog overlay canvas and fresh 400 x 300 canvases for the other render layers,
     * as {@code start} would.
     */
    static void installMapCanvases(DungeonMasterMapToolApplication app, Canvas mapCanvas, Canvas fogCanvas) {
        app.mapView.dmCanvas = mapCanvas;
        app.mapView.dmFogCanvas = fogCanvas;
        app.mapView.dmBaseCanvas = new Canvas(400, 300);
        app.mapView.dmForegroundCanvas = new Canvas(400, 300);
        DmMapView view = app.mapView;
        view.floorEffectsCanvas = new Canvas(400, 300);
        view.brightCoreCanvas = new Canvas(400, 300);
        view.ambientCanvas = new Canvas(400, 300);
        view.weatherCanvas = new Canvas(400, 300);
        view.lightningCanvas = new Canvas(400, 300);
        view.fogMaskCanvas = new Canvas(400, 300);
    }

    public static void startJavaFx() throws Exception {
        DungeonMasterMapToolLauncher.configureDisplayLocale();
        FutureTask<Void> ready = new FutureTask<>(() -> {
            Platform.setImplicitExit(false);
            return null;
        });
        try {
            Platform.startup(ready);
        } catch (IllegalStateException alreadyStarted) {
            Platform.runLater(ready);
        }
        ready.get(10, TimeUnit.SECONDS);
    }
}
