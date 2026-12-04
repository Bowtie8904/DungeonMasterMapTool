package dmmt;

import dmmt.app.editor.EditorMath;
import dmmt.log.Log;
import dmmt.lighting.LightingEngine;
import dmmt.model.DmProject;
import dmmt.remote.RemotePlayerSession;
import dmmt.render.CanvasMapRenderer;
import dmmt.render.FrameProfiler;
import dmmt.service.Tuning;
import dmmt.ui.HandoutWindow;
import dmmt.ui.Icons;
import dmmt.ui.PlayerViewTransition;
import dmmt.ui.WindowsPlayerWindow;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.effect.BlendMode;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.Objects;

/**
 * The player window: its stage and canvas layers, rendering the player view, the laser pointer, the
 * player-screen scale (diagonal, PPI, tile size), freezing the player view and remote player output.
 * <p>Runs on the JavaFX application thread. Reaches the rest of the editor through the application ({@code app}).
 */
final class PlayerWindowController {
    private static final Log LOG = Log.of(PlayerWindowController.class);
    private final DungeonMasterMapToolApplication app;
    Canvas playerFloorEffectsCanvas;
    Canvas playerTokenCanvas;
    CanvasMapRenderer.TokenLayerState playerTokenState = new CanvasMapRenderer.TokenLayerState();
    Canvas playerBaseCanvas;
    CanvasMapRenderer.BaseLayerState playerBaseState = new CanvasMapRenderer.BaseLayerState();
    Canvas playerBrightCoreCanvas;
    Canvas playerAmbientCanvas;
    Canvas playerCanvas;
    Canvas playerWeatherCanvas;
    Canvas playerLightningCanvas;
    Canvas playerForegroundCanvas;
    Canvas playerFogMaskCanvas;
    Canvas playerFogCanvas;
    Stage playerStage;
    PlayerViewTransition playerTransition;
    CanvasMapRenderer lastPlayerLayerRenderer;
    final LightingEngine playerLightingEngine = new LightingEngine();
    final CanvasMapRenderer playerRenderer = new CanvasMapRenderer(playerLightingEngine);
    DmProject.CameraState frozenPlayerCamera;
    DmProject frozenPlayerProject;
    Path frozenPlayerProjectFile;
    final ArrayList<CanvasMapRenderer.LaserPoint> laserTrail = new ArrayList<>();
    boolean laserActive;
    final ArrayList<CanvasMapRenderer.LaserPoint> remoteLaserTrail = new ArrayList<>();
    boolean remoteLaserActive;
    long remoteLaserReceivedMillis;
    UUID remotePointerContext;

    PlayerWindowController(DungeonMasterMapToolApplication app) {
        this.app = app;
    }

    void openPlayerWindow() {
        if (app.remoteWorkspace.remoteWorkspaceReplica != null) {
            controlRemotePlayer(RemotePlayerSession.Action.WINDOW, true, 0);
            return;
        }
        refreshPlayerScreenSelector();
        if (playerStage != null) {
            LOG.debug("Player window already open; bringing it to the front.");
            playerStage.toFront();
            return;
        }
        LOG.info("Opening player window.");
        StackPane root = createPlayerLayers();
        playerTransition = new PlayerViewTransition(root);
        Scene scene = new Scene(root, 1280, 720, Color.BLACK);

        playerStage = new Stage(StageStyle.UNDECORATED);
        playerStage.setTitle("Player View");
        playerStage.getIcons().setAll(Icons.playerWindowIcons());
        playerStage.setScene(scene);
        playerStage.setOnHidden(event -> playerWindowHidden());

        Screen target = resolveSelectedPlayerScreen();
        Rectangle2D bounds = target.getBounds();
        playerStage.setX(bounds.getMinX());
        playerStage.setY(bounds.getMinY());
        playerStage.setWidth(bounds.getWidth());
        playerStage.setHeight(bounds.getHeight());
        playerStage.show();
        if (app.remotePlayerHost != null) app.remotePlayerHost.outputChanged();
        boolean windowsIntegrationReady = WindowsPlayerWindow.configure(playerStage);
        syncPlayerWindowToggle();
        updatePlayerOutputStatus();
        app.status(windowsIntegrationReady ? "Player window opened."
                : "Player window opened, but Windows taskbar/Peek integration failed; see error output.");
    }

    /** The player render layers, sized with the window. */
    private StackPane createPlayerLayers() {
        playerBaseCanvas = new Canvas(1280, 720);
        playerTokenCanvas = new Canvas(1280, 720);
        playerTokenState = new CanvasMapRenderer.TokenLayerState();
        lastPlayerLayerRenderer = null;
        playerBaseCanvas.setMouseTransparent(true);
        playerFloorEffectsCanvas = new Canvas(1280, 720);
        playerBaseState = new CanvasMapRenderer.BaseLayerState();
        playerBrightCoreCanvas = new Canvas(1280, 720);
        playerBrightCoreCanvas.setMouseTransparent(true);
        playerBrightCoreCanvas.setBlendMode(BlendMode.ADD);
        playerAmbientCanvas = new Canvas(1280, 720);
        playerAmbientCanvas.setMouseTransparent(true);
        playerAmbientCanvas.setBlendMode(BlendMode.MULTIPLY);
        playerCanvas = new Canvas(1280, 720);
        playerWeatherCanvas = new Canvas(1280, 720);
        playerLightningCanvas = new Canvas(1280, 720);
        playerForegroundCanvas = new Canvas(1280, 720);
        playerFogMaskCanvas = new Canvas(1280, 720);
        playerFogMaskCanvas.setMouseTransparent(true);
        playerFogCanvas = new Canvas(1280, 720);
        playerFogCanvas.setMouseTransparent(true);
        StackPane root = new StackPane(playerBaseCanvas, playerFloorEffectsCanvas, playerTokenCanvas, playerBrightCoreCanvas, playerAmbientCanvas,
                playerCanvas, playerLightningCanvas, playerWeatherCanvas, playerForegroundCanvas,
                playerFogMaskCanvas, playerFogCanvas);
        for (Canvas layer : List.of(playerFloorEffectsCanvas, playerTokenCanvas, playerWeatherCanvas, playerLightningCanvas, playerForegroundCanvas)) {
            layer.setMouseTransparent(true);
            layer.widthProperty().bind(root.widthProperty());
            layer.heightProperty().bind(root.heightProperty());
        }
        playerBaseCanvas.widthProperty().bind(root.widthProperty());
        playerBaseCanvas.heightProperty().bind(root.heightProperty());
        playerBrightCoreCanvas.widthProperty().bind(root.widthProperty());
        playerBrightCoreCanvas.heightProperty().bind(root.heightProperty());
        playerAmbientCanvas.widthProperty().bind(root.widthProperty());
        playerAmbientCanvas.heightProperty().bind(root.heightProperty());
        playerCanvas.widthProperty().bind(root.widthProperty());
        playerCanvas.heightProperty().bind(root.heightProperty());
        playerFogMaskCanvas.widthProperty().bind(root.widthProperty());
        playerFogMaskCanvas.heightProperty().bind(root.heightProperty());
        playerFogCanvas.widthProperty().bind(root.widthProperty());
        playerFogCanvas.heightProperty().bind(root.heightProperty());
        return root;
    }

    /** Drops the closed window's layers; the player output and its toggle follow. */
    private void playerWindowHidden() {
        app.playerViewport.finishPlayerViewportDrag();
        playerTransition.cancel();
        playerTransition = null;
        playerStage = null;
        playerCanvas = null;
        playerWeatherCanvas = null;
        playerLightningCanvas = null;
        playerForegroundCanvas = null;
        playerBaseCanvas = null;
        playerTokenCanvas = null;
        playerTokenState = new CanvasMapRenderer.TokenLayerState();
        playerBrightCoreCanvas = null;
        playerAmbientCanvas = null;
        playerFogMaskCanvas = null;
        playerFogCanvas = null;
        if (app.remotePlayerHost != null) app.remotePlayerHost.outputChanged();
        syncPlayerWindowToggle();
        updatePlayerOutputStatus();
    }

    void closePlayerWindow() {
        if (app.remoteWorkspace.remoteWorkspaceReplica != null && !app.stopping) {
            app.playerViewport.finishPlayerViewportDrag();
            controlRemotePlayer(RemotePlayerSession.Action.WINDOW, false, 0);
            return;
        }
        app.playerViewport.finishPlayerViewportDrag();
        if (playerStage != null) {
            LOG.info("Closing player window.");
            playerStage.close();
            playerStage = null;
            playerCanvas = null;
            playerWeatherCanvas = null;
            playerLightningCanvas = null;
            playerForegroundCanvas = null;
            playerBaseCanvas = null;
            playerTokenCanvas = null;
            playerTokenState = new CanvasMapRenderer.TokenLayerState();
            playerBrightCoreCanvas = null;
            playerAmbientCanvas = null;
            playerFogMaskCanvas = null;
            playerFogCanvas = null;
            if (app.remotePlayerHost != null) app.remotePlayerHost.outputChanged();
        }
        syncPlayerWindowToggle();
    }

    void syncPlayerWindowToggle() {
        if (app.handoutWindow != null) {
            if (app.remoteHandoutLink == null) app.handoutWindow.playerWindowChanged();
            else app.handoutWindow.refreshPlayerAvailability();
        }
        if (app.controls.playerWindowToggle != null) {
            app.controls.playerWindowToggle.setSelected(playerOutputVisible());
        }
        updatePlayerOutputStatus();
    }

    void addLaserPoint(double worldX, double worldY) {
        laserTrail.add(new CanvasMapRenderer.LaserPoint(worldX, worldY, System.currentTimeMillis()));
    }

    RemotePlayerSession.Output remotePlayerOutput() {
        return app.remotePlayerLink == null || app.remotePlayerLink.state() == null
                || !Objects.equals(app.remoteWorkspace.remoteDisplayedContext, app.remotePlayerLink.state().contextId())
                ? null : app.remotePlayerLink.state().output();
    }

    boolean playerOutputVisible() {
        return app.remoteWorkspace.remoteWorkspaceReplica == null ? playerStage != null
                : remotePlayerOutput() != null && remotePlayerOutput().visible();
    }

    void controlRemotePlayer(RemotePlayerSession.Action action, boolean enabled, int screenIndex) {
        if (app.remotePlayerLink == null) app.status("The host player-output controls are not available yet.");
        else app.remotePlayerLink.control(action, enabled, screenIndex);
        syncPlayerWindowToggle();
        if (app.controls.scaleTestToggle != null) app.controls.scaleTestToggle.setSelected(
                remotePlayerOutput() != null && remotePlayerOutput().scaleTest());
        refreshPlayerScreenSelector();
    }

    void displayRemotePlayer(RemotePlayerSession.State state) {
        app.showScaleTestSquare = state.output().scaleTest();
        syncPlayerWindowToggle();
        refreshPlayerScreenSelector();
        if (app.controls.scaleTestToggle != null) app.controls.scaleTestToggle.setSelected(app.showScaleTestSquare);
        if (app.controls.screenInchesSpinner != null) {
            boolean wasSyncing = app.controls.syncingControls;
            app.controls.syncingControls = true;
            try {
                app.controls.screenInchesSpinner.getValueFactory().setValue(loadScreenDiagonal());
            } finally {
                app.controls.syncingControls = wasSyncing;
            }
        }
    }

    RemotePlayerSession.Output capturePlayerOutput() {
        var screens = Screen.getScreens();
        var monitors = screens.stream().map(screen -> {
            var bounds = screen.getBounds();
            String label = "Screen " + (screens.indexOf(screen) + 1) + " (" + (int) bounds.getWidth()
                    + "x" + (int) bounds.getHeight() + " at " + (int) bounds.getMinX() + "," + (int) bounds.getMinY() + ")";
            return new RemotePlayerSession.Monitor(label, Math.max(1, bounds.getWidth()), Math.max(1, bounds.getHeight()),
                    validScale(screen.getOutputScaleX()), validScale(screen.getOutputScaleY()),
                    screen.getDpi() > 0 && screen.getDpi() <= 10_000 ? screen.getDpi() : 96);
        }).toList();
        return new RemotePlayerSession.Output(playerStage != null, app.showScaleTestSquare,
                playerCanvas == null ? 0 : playerCanvas.getWidth(), playerCanvas == null ? 0 : playerCanvas.getHeight(),
                Math.clamp(selectedScreenIndex(), 0, monitors.size() - 1), monitors);
    }

    static double validScale(double scale) {
        return scale > 0 && scale <= 32 ? scale : 1;
    }

    RemotePlayerSession.Point localLaserPoint() {
        if (!(laserActive || app.canvas.laserToolActive) || !app.canvas.hoverInsideCanvas || laserTrail.isEmpty()) return null;
        var point = laserTrail.getLast();
        return new RemotePlayerSession.Point(point.x(), point.y());
    }

    void receiveRemotePointer(RemotePlayerSession.Pointer pointer) {
        long now = System.currentTimeMillis();
        if (!Objects.equals(remotePointerContext, pointer.contextId())) remoteLaserTrail.clear();
        remotePointerContext = pointer.contextId();
        remoteLaserActive = pointer.laser() != null;
        remoteLaserReceivedMillis = now;
        if (pointer.contextId() == null) remoteLaserTrail.clear();
        if (pointer.laser() != null) {
            if (remoteLaserTrail.size() >= 256) remoteLaserTrail.removeFirst();
            remoteLaserTrail.add(new CanvasMapRenderer.LaserPoint(pointer.laser().x(), pointer.laser().y(), now));
        }
        for (var ping : pointer.pings()) {
            if (app.state.getProject().getActivePings().size() >= 256) app.state.getProject().getActivePings().removeFirst();
            app.state.getProject().getActivePings().add(DmProject.PingEvent.builder().x(ping.point().x()).y(ping.point().y())
                    .createdAtMillis(now).durationMillis(ping.remainingMillis()).build());
        }
        if (remoteLaserActive || !pointer.pings().isEmpty()) app.lastInputNanos = System.nanoTime();
    }

    /** Drops expired trail points; while the button is held the newest point stays so the dot remains visible. */
    void pruneLaserTrail() {
        long now = System.currentTimeMillis();
        if (!remoteLaserTrail.isEmpty()) {
            if (now - remoteLaserReceivedMillis > 500) remoteLaserActive = false;
            var remoteHead = remoteLaserActive ? remoteLaserTrail.getLast() : null;
            remoteLaserTrail.removeIf(p -> p != remoteHead && now - p.millis() > CanvasMapRenderer.laserTrailMillis());
        }
        if ((laserActive || app.canvas.laserToolActive) && !laserTrail.isEmpty()) {
            CanvasMapRenderer.LaserPoint last = laserTrail.getLast();
            if (now - last.millis() > 50) {
                laserTrail.set(laserTrail.size() - 1,
                        new CanvasMapRenderer.LaserPoint(last.x(), last.y(), now));
            }
        }
        laserTrail.removeIf(p -> now - p.millis() > CanvasMapRenderer.laserTrailMillis());
    }

    void drawLaser(GraphicsContext gc, Canvas canvas, DmProject.CameraState camera, double dotRadius) {
        if (!remoteLaserTrail.isEmpty()) {
            app.renderer.drawLaser(gc, remoteLaserTrail, remoteLaserActive, dotRadius,
                    canvas.getWidth(), canvas.getHeight(), camera);
        }
        if (!laserTrail.isEmpty()) {
            app.renderer.drawLaser(gc, laserTrail, laserActive || app.canvas.laserToolActive, dotRadius,
                    canvas.getWidth(), canvas.getHeight(), camera);
        }
    }

    void renderPlayer() {
        if (playerCanvas == null || playerStage == null) {
            return;
        }
        GraphicsContext gc = playerCanvas.getGraphicsContext2D();
        if (app.handoutWindow != null && app.handoutWindow.isShownToPlayers()) {
            renderHandoutBoard(gc);
            return;
        }
        boolean frozen = frozenPlayerProject != null;
        playerBaseCanvas.setVisible(true);
        DmProject shown = frozen ? frozenPlayerProject : app.state.getProject();
        CanvasMapRenderer playerView = frozen ? playerRenderer : app.renderer;
        if (lastPlayerLayerRenderer != playerView) {
            playerView.invalidatePlayerLayerCaches();
            lastPlayerLayerRenderer = playerView;
        }
        playerView.beginWeatherFrame();
        playerView.renderBase(playerBaseCanvas.getGraphicsContext2D(), playerBaseState, shown,
                frozen ? frozenPlayerProjectFile : app.state.getProjectFile(), playerCanvas.getWidth(), playerCanvas.getHeight(),
                getEffectivePlayerCamera(), app.showPlayerGrid
                        ? CanvasMapRenderer.GridMode.OVERLAY : CanvasMapRenderer.GridMode.HIDDEN);
        playerView.renderFloorEffectsLayer(playerFloorEffectsCanvas.getGraphicsContext2D(), shown,
                playerCanvas.getWidth(), playerCanvas.getHeight(), getEffectivePlayerCamera(), true);
        playerView.renderTokenLayer(playerTokenCanvas.getGraphicsContext2D(), playerTokenState, shown,
                playerCanvas.getWidth(), playerCanvas.getHeight(), getEffectivePlayerCamera(), true);
        long section = FrameProfiler.start();
        playerView.renderBrightCore(playerBrightCoreCanvas.getGraphicsContext2D(), shown, playerCanvas.getWidth(),
                playerCanvas.getHeight(), getEffectivePlayerCamera(), true);
        FrameProfiler.lap("player bright-core", section);
        section = FrameProfiler.start();
        playerView.renderAmbientLight(playerAmbientCanvas.getGraphicsContext2D(), shown, playerCanvas.getWidth(),
                playerCanvas.getHeight(), getEffectivePlayerCamera(), true);
        FrameProfiler.lap("player ambient/light-map", section);
        playerView.renderEffectsLayer(gc, shown, playerCanvas.getWidth(), playerCanvas.getHeight(),
                getEffectivePlayerCamera(), true);
        section = FrameProfiler.start();
        playerView.renderWeatherLayer(playerWeatherCanvas, playerLightningCanvas, shown,
                playerCanvas.getWidth(), playerCanvas.getHeight(), getEffectivePlayerCamera(), true);
        FrameProfiler.lap("player weather", section);
        playerView.renderForegroundLayer(playerForegroundCanvas.getGraphicsContext2D(), shown,
                playerCanvas.getWidth(), playerCanvas.getHeight(), getEffectivePlayerCamera(), true);
        section = FrameProfiler.start();
        playerView.renderFogMaskLayer(
                playerFogMaskCanvas.getGraphicsContext2D(),
                shown,
                playerFogMaskCanvas.getWidth(),
                playerFogMaskCanvas.getHeight(),
                getEffectivePlayerCamera(),
                true
        );
        FrameProfiler.lap("player fog", section);
        boolean pointers = renderPlayerPointers(playerView, shown, frozen);
        playerFogCanvas.setVisible(pointers);
        playerTransition.frameRendered();
    }

    /** Handouts shown to players replace the map: only the board is drawn, on black. */
    private void renderHandoutBoard(GraphicsContext gc) {
        playerTransition.cancel();
        app.renderer.invalidatePlayerLayerCaches();
        playerRenderer.invalidatePlayerLayerCaches();
        for (Canvas layer : List.of(playerBaseCanvas, playerFloorEffectsCanvas, playerTokenCanvas, playerWeatherCanvas, playerLightningCanvas,
                playerForegroundCanvas, playerFogMaskCanvas, playerFogCanvas, playerBrightCoreCanvas, playerAmbientCanvas)) {
            layer.setVisible(false);
        }
        playerCanvas.setVisible(true);
        gc.setFill(Color.BLACK);
        gc.fillRect(0, 0, playerCanvas.getWidth(), playerCanvas.getHeight());
        HandoutWindow.drawBoard(gc, app.handoutWindow.getImages(), app.handoutWindow.getRotation(),
                playerCanvas.getWidth(), playerCanvas.getHeight(), app.handoutWindow.isMirrored());
    }

    /**
     * Laser, pings and the scale test square on the fog overlay; returns whether any is shown. The overlay is drawn
     * once more after the last one disappears, to clear it.
     */
    private boolean renderPlayerPointers(CanvasMapRenderer playerView, DmProject shown, boolean frozen) {
        long pointerTime = System.currentTimeMillis();
        shown.getActivePings().removeIf(p -> pointerTime - p.getCreatedAtMillis() > p.getDurationMillis());
        boolean pointers = app.showScaleTestSquare || (!frozen && (!laserTrail.isEmpty() || !remoteLaserTrail.isEmpty()))
                || !shown.getActivePings().isEmpty();
        if (pointers || playerFogCanvas.isVisible()) {
            playerView.renderFogOverlayLayer(
                    playerFogCanvas.getGraphicsContext2D(), shown,
                    playerFogCanvas.getWidth(), playerFogCanvas.getHeight(),
                    getEffectivePlayerCamera(), true, null, null, null);
            if (!frozen) {
                drawLaser(playerFogCanvas.getGraphicsContext2D(), playerFogCanvas, getEffectivePlayerCamera(),
                        Math.max(Tuning.LASER_PLAYER_DOT_MIN.get(), Tuning.LASER_PLAYER_DOT_INCHES.get() * playerPixelsPerInch()));
            }
            if (app.showScaleTestSquare) {
                drawScaleTestSquare(playerFogCanvas.getGraphicsContext2D());
            }
        }
        return pointers;
    }

    void capturePlayerTransition() {
        if (playerTransition != null && (app.handoutWindow == null || !app.handoutWindow.isShownToPlayers())) {
            playerTransition.capture();
            app.lastInputNanos = System.nanoTime();
        }
    }

    int selectedScreenIndex() {
        if (app.remoteWorkspace.remoteWorkspaceReplica != null) {
            return remotePlayerOutput() == null ? app.preferences.getInt(DungeonMasterMapToolApplication.PREF_PLAYER_SCREEN_INDEX, 0)
                    : remotePlayerOutput().screenIndex();
        }
        int index = app.playerScreenSelector == null ? -1 : app.playerScreenSelector.getSelectionModel().getSelectedIndex();
        return index >= 0 ? index : app.preferences.getInt(DungeonMasterMapToolApplication.PREF_PLAYER_SCREEN_INDEX, 0);
    }

    /** Stored diagonal for the selected screen, or an estimate from the OS-reported DPI. */
    double loadScreenDiagonal() {
        if (app.remoteWorkspace.remoteWorkspaceReplica != null) {
            var output = remotePlayerOutput();
            int index = output == null ? app.preferences.getInt(DungeonMasterMapToolApplication.PREF_PLAYER_SCREEN_INDEX, 0) : output.screenIndex();
            double stored = app.preferences.getDouble(DungeonMasterMapToolApplication.PREF_SCREEN_DIAGONAL_PREFIX + index, 0);
            if (stored >= diagonalMin()) return stored;
            if (output == null) return Tuning.PLAYER_DIAGONAL_FALLBACK.get();
            var screen = output.monitors().get(index);
            double guess = Math.hypot(screen.width() * screen.scaleX(), screen.height() * screen.scaleY())
                    / Math.max(48, screen.dpi());
            return Math.clamp(Math.round(guess * 2) / 2.0, diagonalMin(), diagonalMax());
        }
        List<Screen> screens = Screen.getScreens();
        int index = Math.max(0, Math.min(selectedScreenIndex(), screens.size() - 1));
        double stored = app.preferences.getDouble(DungeonMasterMapToolApplication.PREF_SCREEN_DIAGONAL_PREFIX + index, 0);
        if (stored >= diagonalMin()) {
            return stored;
        }
        Screen screen = screens.isEmpty() ? Screen.getPrimary() : screens.get(index);
        Rectangle2D bounds = screen.getBounds();
        double physicalWidth = bounds.getWidth() * screen.getOutputScaleX();
        double physicalHeight = bounds.getHeight() * screen.getOutputScaleY();
        double dpi = Math.max(48, screen.getDpi());
        double guess = Math.hypot(physicalWidth, physicalHeight) / dpi;
        return Math.max(diagonalMin(), Math.min(diagonalMax(), Math.round(guess * 2) / 2.0));
    }

    /** Player-canvas pixels (device-independent) per physical inch on the selected screen. */
    double playerPixelsPerInch() {
        if (app.remoteWorkspace.remoteWorkspaceReplica != null) {
            var output = remotePlayerOutput();
            if (output == null) return 0;
            var monitor = output.monitors().get(output.screenIndex());
            return Math.hypot(monitor.width(), monitor.height()) / Math.max(1, loadScreenDiagonal());
        }
        Screen screen = resolveSelectedPlayerScreen();
        Rectangle2D bounds = screen.getBounds();
        double diagonal = app.controls.screenInchesSpinner == null || app.controls.screenInchesSpinner.getValue() == null
                ? Tuning.PLAYER_DIAGONAL_FALLBACK.get() : app.controls.screenInchesSpinner.getValue();
        return Math.hypot(bounds.getWidth(), bounds.getHeight()) / Math.max(1, diagonal);
    }

    /** Keeps the player camera zoom so that one map tile measures the configured number of inches. */
    void applyPlayerScale() {
        if (app.remoteWorkspace.remoteWorkspaceReplica != null || playerStage == null
                || app.controls.tileInchesSpinner == null || app.controls.tileInchesSpinner.getValue() == null) {
            return;
        }
        double ppi = playerPixelsPerInch();
        applyScaleTo(app.state.getProject().getViews().getPlayerCamera(), app.state.getProject(), ppi);
        if (frozenPlayerProject != null && frozenPlayerCamera != null) {
            applyScaleTo(frozenPlayerCamera, frozenPlayerProject, ppi);
        }
    }

    void applyScaleTo(DmProject.CameraState camera, DmProject target, double ppi) {
        double cell = Math.max(1, target.getMap().getGrid().getPixelsPerCell());
        double step = EditorMath.clamp(target.getViews().getPlayerZoomStep(), Tuning.PLAYER_ZOOM_MIN_STEP.get(), Tuning.PLAYER_ZOOM_MAX_STEP.get());
        double zoom = EditorMath.clamp(ppi * app.controls.tileInchesSpinner.getValue() * Math.pow(2, step) / cell,
                Math.min(Tuning.PLAYER_ZOOM_MIN.get(), Tuning.PLAYER_ZOOM_MAX.get()), Math.max(Tuning.PLAYER_ZOOM_MIN.get(), Tuning.PLAYER_ZOOM_MAX.get()));
        if (Math.abs(camera.getZoom() - zoom) > 1e-4) {
            camera.setZoom(zoom);
        }
    }

    void drawScaleTestSquare(GraphicsContext gc) {
        double size = playerPixelsPerInch();
        double x = (playerFogCanvas.getWidth() - size) / 2.0;
        double y = (playerFogCanvas.getHeight() - size) / 2.0;
        gc.setFill(Color.color(1, 1, 1, 0.85));
        gc.fillRect(x, y, size, size);
        gc.setStroke(Color.RED);
        gc.setLineWidth(2);
        gc.strokeRect(x, y, size, size);
        gc.setFill(Color.BLACK);
        gc.fillText("1 inch", x + size / 2.0 - 16, y + size / 2.0 + 4);
    }

    static double diagonalMin() {
        return Math.min(Tuning.PLAYER_DIAGONAL_MIN.get(), Tuning.PLAYER_DIAGONAL_MAX.get());
    }

    static double diagonalMax() {
        return Math.max(Tuning.PLAYER_DIAGONAL_MIN.get(), Tuning.PLAYER_DIAGONAL_MAX.get());
    }

    void refreshPlayerScreenSelector() {
        if (app.playerScreenSelector == null) {
            return;
        }
        if (app.remoteWorkspace.remoteWorkspaceReplica != null) {
            var output = remotePlayerOutput();
            boolean wasSyncing = app.controls.syncingControls;
            app.controls.syncingControls = true;
            try {
                app.playerScreenSelector.getItems().setAll(output == null ? List.of("Loading host monitors...")
                        : output.monitors().stream().map(m -> "Host " + m.label()).toList());
                app.playerScreenSelector.setDisable(output == null);
                if (output != null) app.playerScreenSelector.getSelectionModel().select(output.screenIndex());
            } finally {
                app.controls.syncingControls = wasSyncing;
            }
            return;
        }
        app.playerScreenSelector.setDisable(false);
        List<Screen> screens = Screen.getScreens();
        app.playerScreenSelector.getItems().clear();
        for (int i = 0; i < screens.size(); i++) {
            Rectangle2D bounds = screens.get(i).getVisualBounds();
            String label = "Screen " + (i + 1) + " (" + (int) bounds.getWidth() + "x" + (int) bounds.getHeight()
                    + " at " + (int) bounds.getMinX() + "," + (int) bounds.getMinY() + ")";
            app.playerScreenSelector.getItems().add(label);
        }

        int preferredIndex = app.preferences.getInt(DungeonMasterMapToolApplication.PREF_PLAYER_SCREEN_INDEX, 0);
        int safeIndex = Math.max(0, Math.min(preferredIndex, Math.max(0, screens.size() - 1)));
        if (!app.playerScreenSelector.getItems().isEmpty()) {
            app.playerScreenSelector.getSelectionModel().select(safeIndex);
        }
    }

    void rememberSelectedPlayerScreenIndex() {
        if (app.playerScreenSelector == null || app.controls.syncingControls) {
            return;
        }
        int selected = app.playerScreenSelector.getSelectionModel().getSelectedIndex();
        if (selected >= 0) {
            if (app.remoteWorkspace.remoteWorkspaceReplica != null) controlRemotePlayer(RemotePlayerSession.Action.SCREEN, false, selected);
            else {
                if (app.remotePlayerHost != null && app.preferences.getInt(DungeonMasterMapToolApplication.PREF_PLAYER_SCREEN_INDEX, 0) != selected) {
                    app.remotePlayerHost.outputChanged();
                }
                app.preferences.putInt(DungeonMasterMapToolApplication.PREF_PLAYER_SCREEN_INDEX, selected);
            }
        }
    }

    Screen resolveSelectedPlayerScreen() {
        List<Screen> screens = Screen.getScreens();
        if (screens.isEmpty()) {
            return Screen.getPrimary();
        }
        int preferred = app.preferences.getInt(DungeonMasterMapToolApplication.PREF_PLAYER_SCREEN_INDEX, 0);
        if (app.playerScreenSelector != null) {
            int selected = app.playerScreenSelector.getSelectionModel().getSelectedIndex();
            if (selected >= 0) {
                preferred = selected;
            }
        }
        int safe = Math.max(0, Math.min(preferred, screens.size() - 1));
        return screens.get(safe);
    }

    void updatePlayerOutputStatus() {
        if (app.playerOutputLabel == null) {
            return;
        }
        String text;
        String tooltip;
        String stateClass;
        if (frozenPlayerProject != null || app.remoteWorkspace.remoteWorkspaceReplica != null && app.state.getProject().getViews().isPlayerFrozen()) {
            text = !playerOutputVisible() ? "Player view: Frozen (window off)" : "Player view: Frozen";
            tooltip = !playerOutputVisible()
                    ? "The player window is closed. Its frozen snapshot is retained for when it is reopened."
                    : "Players see a frozen snapshot while you prepare changes in the DM view.";
            stateClass = "player-output-frozen";
        } else if (!playerOutputVisible()) {
            text = "Player view: Off";
            tooltip = "The player window is closed; no player output is currently visible.";
            stateClass = "player-output-off";
        } else {
            text = "Player view: Live";
            tooltip = "The player window is open and follows the current DM player view.";
            stateClass = "player-output-live";
        }
        app.playerOutputLabel.setText(text);
        app.playerOutputLabel.setAccessibleText(text);
        app.playerOutputLabel.setTooltip(Icons.tooltip(tooltip));
        app.playerOutputLabel.getStyleClass().removeAll(
                "player-output-off", "player-output-frozen", "player-output-live");
        app.playerOutputLabel.getStyleClass().add(stateClass);
    }

    /**
     * Freezing snapshots the whole project (map, fog, lights, effects, camera) for the player view,
     * so the DM can edit or switch maps without the players seeing any of it until unfreezing.
     */
    void setPlayerFrozen(boolean frozen) {
        if (app.remoteWorkspace.remoteWorkspaceReplica != null) {
            app.state.getProject().getViews().setPlayerFrozen(frozen);
            app.remoteWorkspace.requestReplicaCommit("Change player freeze");
            return;
        }
        if (!frozen) {
            if (frozenPlayerProject != null && PlayerViewTransition.contentChanged(
                    frozenPlayerProject, frozenPlayerProjectFile, frozenPlayerCamera,
                    app.state.getProject(), app.state.getProjectFile(), app.state.getProject().getViews().getPlayerCamera())) {
                capturePlayerTransition();
            }
            LOG.info("Unfreezing player view.");
            frozenPlayerProject = null;
            frozenPlayerProjectFile = null;
            frozenPlayerCamera = null;
            playerRenderer.setWeatherFrozen(false);
            playerLightingEngine.reset();
            app.state.getProject().getViews().setPlayerFrozen(false);
            app.remoteWorkspace.requestRemoteWorkspaceCommit();
            updatePlayerOutputStatus();
            return;
        }
        LOG.info("Freezing player view.");
        try {
            frozenPlayerProject = app.projectService.copy(app.state.getProject());
            frozenPlayerProjectFile = app.state.getProjectFile();
            frozenPlayerCamera = copyCamera(app.state.getProject().getViews().getPlayerCamera());
            playerRenderer.setWeatherFrozen(true);
            playerLightingEngine.reset();
            app.state.getProject().getViews().setPlayerFrozen(true);
            app.remoteWorkspace.requestRemoteWorkspaceCommit();
            updatePlayerOutputStatus();
        } catch (IOException ex) {
            frozenPlayerProject = null;
            app.state.getProject().getViews().setPlayerFrozen(false);
            app.remoteWorkspace.requestRemoteWorkspaceCommit();
            updatePlayerOutputStatus();
            app.statusFailure("Could not freeze player view: " + ex.getMessage(), ex);
            app.controls.syncControlsFromProject();
        }
    }

    DmProject.CameraState getEffectivePlayerCamera() {
        if (frozenPlayerProject == null || frozenPlayerCamera == null) {
            return app.state.getProject().getViews().getPlayerCamera();
        }
        return frozenPlayerCamera;
    }

    DmProject.CameraState copyCamera(DmProject.CameraState source) {
        return DmProject.CameraState.builder()
                .x(source.getX())
                .y(source.getY())
                .zoom(source.getZoom())
                .build();
    }

    void applyPlayerGridSetting() {
        app.showPlayerGrid = app.preferences.getBoolean(DungeonMasterMapToolApplication.PREF_PLAYER_SHOW_GRID, false);
        if (app.controls.playerGridToggle != null) {
            app.controls.playerGridToggle.setSelected(app.showPlayerGrid);
        }
        if (app.controls.gridOpacitySlider != null) {
            boolean wasSyncing = app.controls.syncingControls;
            app.controls.syncingControls = true;
            try {
                app.controls.gridOpacitySlider.setValue(Tuning.GRID_OPACITY.get());
            } finally {
                app.controls.syncingControls = wasSyncing;
            }
        }
    }
}
