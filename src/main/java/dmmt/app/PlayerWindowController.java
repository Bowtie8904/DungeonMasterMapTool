package dmmt.app;

import dmmt.app.dice.DmDice;
import dmmt.app.editor.EditorMath;
import dmmt.app.editor.EditorState;
import dmmt.log.Log;
import dmmt.lighting.LightingEngine;
import dmmt.model.DmProject;
import dmmt.model.Tuning;
import dmmt.remote.RemotePlayerLink;
import dmmt.remote.RemotePlayerSession;
import dmmt.render.CanvasMapRenderer;
import dmmt.render.FrameProfiler;
import dmmt.service.ProjectService;
import dmmt.ui.HandoutWindow;
import dmmt.fx.Icons;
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
 * <p>Runs on the JavaFX application thread.
 */
final class PlayerWindowController {
    private static final Log LOG = Log.of(PlayerWindowController.class);

    /** The rest of the editor as the player window needs it; the methods are called after construction. */
    interface Host {
        /** The DM Link client's view of the host's player output; null when this editor is not a client. */
        RemotePlayerLink remotePlayerLink();

        /** The physical dice replayed over the player screen. */
        DmDice dice();

        /** The host map context the client currently shows; null when none is shown. */
        UUID remoteDisplayedContext();

        /** Tells a connected DM Link client that the player output (window, screen, scale test) changed. */
        void playerOutputChanged();

        /** The handout window; null until it is first opened. */
        HandoutWindow handoutWindow();

        /** Handouts are shared with a DM Link host. */
        boolean remoteHandouts();

        /** The application is closing. */
        boolean stopping();

        void finishPlayerViewportDrag();

        /** Counts as input for the frame rate. */
        void inputReceived();

        /** Shares the open map with DM Link after a change. */
        void requestRemoteCommit();

        /** Sends a DM Link client's change of the host's map, labelled for the shared history. */
        void requestReplicaCommit(String label);

        void syncControlsFromProject();
    }

    private final EditorState state;
    private final ProjectService projectService;
    private final StatusReporter reporter;
    private final SessionContext.Workspace workspace;
    private final CanvasMapRenderer renderer;
    private final MapPointer pointer;
    private final AppPreferences prefs;
    private final PlayerViewControls controls;
    private final ControlsSync controlsSync;
    private final Host host;
    /** The player map shows a grid overlay; remembered between runs. */
    boolean showPlayerGrid;
    /** A one-inch test square is shown on the player screen. */
    boolean showScaleTestSquare;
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
    /** The physical dice over everything else on the player screen. */
    Canvas playerDiceCanvas;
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

    PlayerWindowController(SessionContext session, CanvasMapRenderer renderer, MapPointer pointer,
                           AppPreferences prefs, PlayerViewControls controls, ControlsSync controlsSync, Host host) {
        this.state = session.state();
        this.projectService = session.projectService();
        this.reporter = session.reporter();
        this.workspace = session.workspace();
        this.renderer = renderer;
        this.pointer = pointer;
        this.prefs = prefs;
        this.controls = controls;
        this.controlsSync = controlsSync;
        this.host = host;
        this.showPlayerGrid = prefs.get(AppPreferences.PLAYER_SHOW_GRID);
    }

    void openPlayerWindow() {
        if (workspace.remoteReplica()) {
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
        host.playerOutputChanged();
        boolean windowsIntegrationReady = WindowsPlayerWindow.configure(playerStage);
        syncPlayerWindowToggle();
        updatePlayerOutputStatus();
        reporter.status(windowsIntegrationReady ? "Player window opened."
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
        playerDiceCanvas = DmDice.newLayer();
        StackPane root = new StackPane(playerBaseCanvas, playerFloorEffectsCanvas, playerTokenCanvas, playerBrightCoreCanvas, playerAmbientCanvas,
                playerCanvas, playerLightningCanvas, playerWeatherCanvas, playerForegroundCanvas,
                playerFogMaskCanvas, playerFogCanvas, playerDiceCanvas);
        for (Canvas layer : List.of(playerFloorEffectsCanvas, playerTokenCanvas, playerWeatherCanvas, playerLightningCanvas, playerForegroundCanvas,
                playerDiceCanvas)) {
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
        host.finishPlayerViewportDrag();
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
        playerDiceCanvas = null;
        host.playerOutputChanged();
        syncPlayerWindowToggle();
        updatePlayerOutputStatus();
    }

    void closePlayerWindow() {
        if (workspace.remoteReplica() && !host.stopping()) {
            host.finishPlayerViewportDrag();
            controlRemotePlayer(RemotePlayerSession.Action.WINDOW, false, 0);
            return;
        }
        host.finishPlayerViewportDrag();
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
            playerDiceCanvas = null;
            host.playerOutputChanged();
        }
        syncPlayerWindowToggle();
    }

    void syncPlayerWindowToggle() {
        if (host.handoutWindow() != null) {
            if (!host.remoteHandouts()) host.handoutWindow().playerWindowChanged();
            else host.handoutWindow().refreshPlayerAvailability();
        }
        if (controls.windowToggle != null) {
            controls.windowToggle.setSelected(playerOutputVisible());
        }
        updatePlayerOutputStatus();
    }

    void addLaserPoint(double worldX, double worldY) {
        laserTrail.add(new CanvasMapRenderer.LaserPoint(worldX, worldY, System.currentTimeMillis()));
    }

    RemotePlayerSession.Output remotePlayerOutput() {
        return host.remotePlayerLink() == null || host.remotePlayerLink().state() == null
                || !Objects.equals(host.remoteDisplayedContext(), host.remotePlayerLink().state().contextId())
                ? null : host.remotePlayerLink().state().output();
    }

    boolean playerOutputVisible() {
        return !workspace.remoteReplica() ? playerStage != null
                : remotePlayerOutput() != null && remotePlayerOutput().visible();
    }

    void controlRemotePlayer(RemotePlayerSession.Action action, boolean enabled, int screenIndex) {
        if (host.remotePlayerLink() == null) reporter.status("The host player-output controls are not available yet.");
        else host.remotePlayerLink().control(action, enabled, screenIndex);
        syncPlayerWindowToggle();
        if (controls.scaleTestToggle != null) controls.scaleTestToggle.setSelected(
                remotePlayerOutput() != null && remotePlayerOutput().scaleTest());
        refreshPlayerScreenSelector();
    }

    void displayRemotePlayer(RemotePlayerSession.State state) {
        showScaleTestSquare = state.output().scaleTest();
        syncPlayerWindowToggle();
        refreshPlayerScreenSelector();
        if (controls.scaleTestToggle != null) controls.scaleTestToggle.setSelected(showScaleTestSquare);
        boolean wasSyncing = controlsSync.active;
        controlsSync.active = true;
        try {
            if (controls.screenInchesSpinner != null) {
                controls.screenInchesSpinner.getValueFactory().setValue(loadScreenDiagonal());
            }
        } finally {
            controlsSync.active = wasSyncing;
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
        return new RemotePlayerSession.Output(playerStage != null, showScaleTestSquare,
                playerCanvas == null ? 0 : playerCanvas.getWidth(), playerCanvas == null ? 0 : playerCanvas.getHeight(),
                Math.clamp(selectedScreenIndex(), 0, monitors.size() - 1), monitors);
    }

    static double validScale(double scale) {
        return scale > 0 && scale <= 32 ? scale : 1;
    }

    RemotePlayerSession.Point localLaserPoint() {
        if (!(laserActive || pointer.laserToolActive) || !pointer.hoverInsideCanvas || laserTrail.isEmpty()) return null;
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
            if (state.getProject().getActivePings().size() >= 256) state.getProject().getActivePings().removeFirst();
            state.getProject().getActivePings().add(DmProject.PingEvent.builder().x(ping.point().x()).y(ping.point().y())
                    .createdAtMillis(now).durationMillis(ping.remainingMillis()).build());
        }
        if (remoteLaserActive || !pointer.pings().isEmpty()) host.inputReceived();
    }

    /** Drops expired trail points; while the button is held the newest point stays so the dot remains visible. */
    void pruneLaserTrail() {
        long now = System.currentTimeMillis();
        if (!remoteLaserTrail.isEmpty()) {
            if (now - remoteLaserReceivedMillis > 500) remoteLaserActive = false;
            var remoteHead = remoteLaserActive ? remoteLaserTrail.getLast() : null;
            remoteLaserTrail.removeIf(p -> p != remoteHead && now - p.millis() > CanvasMapRenderer.laserTrailMillis());
        }
        if ((laserActive || pointer.laserToolActive) && !laserTrail.isEmpty()) {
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
            renderer.drawLaser(gc, remoteLaserTrail, remoteLaserActive, dotRadius,
                    canvas.getWidth(), canvas.getHeight(), camera);
        }
        if (!laserTrail.isEmpty()) {
            renderer.drawLaser(gc, laserTrail, laserActive || pointer.laserToolActive, dotRadius,
                    canvas.getWidth(), canvas.getHeight(), camera);
        }
    }

    void renderPlayer() {
        if (playerCanvas == null || playerStage == null) {
            return;
        }
        GraphicsContext gc = playerCanvas.getGraphicsContext2D();
        if (host.handoutWindow() != null && host.handoutWindow().isShownToPlayers()) {
            renderHandoutBoard(gc);
            return;
        }
        boolean frozen = frozenPlayerProject != null;
        playerBaseCanvas.setVisible(true);
        DmProject shown = frozen ? frozenPlayerProject : state.getProject();
        CanvasMapRenderer playerView = frozen ? playerRenderer : renderer;
        if (lastPlayerLayerRenderer != playerView) {
            playerView.invalidatePlayerLayerCaches();
            lastPlayerLayerRenderer = playerView;
        }
        playerView.beginWeatherFrame();
        playerView.renderBase(playerBaseCanvas.getGraphicsContext2D(), playerBaseState, shown,
                frozen ? frozenPlayerProjectFile : state.getProjectFile(), playerCanvas.getWidth(), playerCanvas.getHeight(),
                getEffectivePlayerCamera(), showPlayerGrid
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
        if (playerDiceCanvas != null) {
            playerDiceCanvas.setVisible(true);
            host.dice().draw(playerDiceCanvas, false);
        }
        playerTransition.frameRendered();
    }

    /** Handouts shown to players replace the map: only the board is drawn, on black. */
    private void renderHandoutBoard(GraphicsContext gc) {
        playerTransition.cancel();
        renderer.invalidatePlayerLayerCaches();
        playerRenderer.invalidatePlayerLayerCaches();
        for (Canvas layer : List.of(playerBaseCanvas, playerFloorEffectsCanvas, playerTokenCanvas, playerWeatherCanvas, playerLightningCanvas,
                playerForegroundCanvas, playerFogMaskCanvas, playerFogCanvas, playerBrightCoreCanvas, playerAmbientCanvas)) {
            layer.setVisible(false);
        }
        if (playerDiceCanvas != null) playerDiceCanvas.setVisible(false);
        playerCanvas.setVisible(true);
        gc.setFill(Color.BLACK);
        gc.fillRect(0, 0, playerCanvas.getWidth(), playerCanvas.getHeight());
        HandoutWindow.drawBoard(gc, host.handoutWindow().getImages(), host.handoutWindow().getRotation(),
                playerCanvas.getWidth(), playerCanvas.getHeight(), host.handoutWindow().isMirrored());
    }

    /**
     * Laser, pings and the scale test square on the fog overlay; returns whether any is shown. The overlay is drawn
     * once more after the last one disappears, to clear it.
     */
    private boolean renderPlayerPointers(CanvasMapRenderer playerView, DmProject shown, boolean frozen) {
        long pointerTime = System.currentTimeMillis();
        shown.getActivePings().removeIf(p -> pointerTime - p.getCreatedAtMillis() > p.getDurationMillis());
        boolean pointers = showScaleTestSquare || (!frozen && (!laserTrail.isEmpty() || !remoteLaserTrail.isEmpty()))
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
            if (showScaleTestSquare) {
                drawScaleTestSquare(playerFogCanvas.getGraphicsContext2D());
            }
        }
        return pointers;
    }

    void capturePlayerTransition() {
        if (playerTransition != null && (host.handoutWindow() == null || !host.handoutWindow().isShownToPlayers())) {
            playerTransition.capture();
            host.inputReceived();
        }
    }

    int selectedScreenIndex() {
        if (workspace.remoteReplica()) {
            return remotePlayerOutput() == null ? prefs.get(AppPreferences.PLAYER_SCREEN_INDEX)
                    : remotePlayerOutput().screenIndex();
        }
        int index = controls.screenSelector == null ? -1 : controls.screenSelector.getSelectionModel().getSelectedIndex();
        return index >= 0 ? index : prefs.get(AppPreferences.PLAYER_SCREEN_INDEX);
    }

    /** Stored diagonal for the selected screen, or an estimate from the OS-reported DPI. */
    double loadScreenDiagonal() {
        if (workspace.remoteReplica()) {
            var output = remotePlayerOutput();
            int index = output == null ? prefs.get(AppPreferences.PLAYER_SCREEN_INDEX) : output.screenIndex();
            double stored = prefs.get(AppPreferences.screenDiagonalInches(index));
            if (stored >= diagonalMin()) return stored;
            if (output == null) return Tuning.PLAYER_DIAGONAL_FALLBACK.get();
            var screen = output.monitors().get(index);
            double guess = Math.hypot(screen.width() * screen.scaleX(), screen.height() * screen.scaleY())
                    / Math.max(48, screen.dpi());
            return Math.clamp(Math.round(guess * 2) / 2.0, diagonalMin(), diagonalMax());
        }
        List<Screen> screens = Screen.getScreens();
        int index = Math.max(0, Math.min(selectedScreenIndex(), screens.size() - 1));
        double stored = prefs.get(AppPreferences.screenDiagonalInches(index));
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
        if (workspace.remoteReplica()) {
            var output = remotePlayerOutput();
            if (output == null) return 0;
            var monitor = output.monitors().get(output.screenIndex());
            return Math.hypot(monitor.width(), monitor.height()) / Math.max(1, loadScreenDiagonal());
        }
        Screen screen = resolveSelectedPlayerScreen();
        Rectangle2D bounds = screen.getBounds();
        double diagonal = controls.screenInchesSpinner == null ? Tuning.PLAYER_DIAGONAL_FALLBACK.get()
                : controls.screenInchesSpinner.getValue();
        return Math.hypot(bounds.getWidth(), bounds.getHeight()) / Math.max(1, diagonal);
    }

    /** Keeps the player camera zoom so that one map tile measures the configured number of inches. */
    void applyPlayerScale() {
        if (workspace.remoteReplica() || playerStage == null || controls.tileInchesSpinner == null) {
            return;
        }
        double tileInches = controls.tileInchesSpinner.getValue();
        double ppi = playerPixelsPerInch();
        applyScaleTo(state.getProject().getViews().getPlayerCamera(), state.getProject(), ppi, tileInches);
        if (frozenPlayerProject != null && frozenPlayerCamera != null) {
            applyScaleTo(frozenPlayerCamera, frozenPlayerProject, ppi, tileInches);
        }
    }

    private static void applyScaleTo(DmProject.CameraState camera, DmProject target, double ppi, double tileInches) {
        double cell = Math.max(1, target.getMap().getGrid().getPixelsPerCell());
        double step = EditorMath.clamp(target.getViews().getPlayerZoomStep(), Tuning.PLAYER_ZOOM_MIN_STEP.get(), Tuning.PLAYER_ZOOM_MAX_STEP.get());
        double zoom = EditorMath.clamp(ppi * tileInches * Math.pow(2, step) / cell,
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
        if (controls.screenSelector == null) {
            return;
        }
        if (workspace.remoteReplica()) {
            var output = remotePlayerOutput();
            boolean wasSyncing = controlsSync.active;
            controlsSync.active = true;
            try {
                controls.screenSelector.getItems().setAll(output == null ? List.of("Loading host monitors...")
                        : output.monitors().stream().map(m -> "Host " + m.label()).toList());
                controls.screenSelector.setDisable(output == null);
                if (output != null) controls.screenSelector.getSelectionModel().select(output.screenIndex());
            } finally {
                controlsSync.active = wasSyncing;
            }
            return;
        }
        controls.screenSelector.setDisable(false);
        List<Screen> screens = Screen.getScreens();
        controls.screenSelector.getItems().clear();
        for (int i = 0; i < screens.size(); i++) {
            Rectangle2D bounds = screens.get(i).getVisualBounds();
            String label = "Screen " + (i + 1) + " (" + (int) bounds.getWidth() + "x" + (int) bounds.getHeight()
                    + " at " + (int) bounds.getMinX() + "," + (int) bounds.getMinY() + ")";
            controls.screenSelector.getItems().add(label);
        }

        int preferredIndex = prefs.get(AppPreferences.PLAYER_SCREEN_INDEX);
        int safeIndex = Math.max(0, Math.min(preferredIndex, Math.max(0, screens.size() - 1)));
        if (!controls.screenSelector.getItems().isEmpty()) {
            controls.screenSelector.getSelectionModel().select(safeIndex);
        }
    }

    void rememberSelectedPlayerScreenIndex() {
        if (controls.screenSelector == null || controlsSync.active) {
            return;
        }
        int selected = controls.screenSelector.getSelectionModel().getSelectedIndex();
        if (selected >= 0) {
            if (workspace.remoteReplica()) controlRemotePlayer(RemotePlayerSession.Action.SCREEN, false, selected);
            else {
                if (prefs.get(AppPreferences.PLAYER_SCREEN_INDEX) != selected) {
                    host.playerOutputChanged();
                }
                prefs.set(AppPreferences.PLAYER_SCREEN_INDEX, selected);
            }
        }
    }

    Screen resolveSelectedPlayerScreen() {
        List<Screen> screens = Screen.getScreens();
        if (screens.isEmpty()) {
            return Screen.getPrimary();
        }
        int preferred = prefs.get(AppPreferences.PLAYER_SCREEN_INDEX);
        if (controls.screenSelector != null) {
            int selected = controls.screenSelector.getSelectionModel().getSelectedIndex();
            if (selected >= 0) {
                preferred = selected;
            }
        }
        int safe = Math.max(0, Math.min(preferred, screens.size() - 1));
        return screens.get(safe);
    }

    void updatePlayerOutputStatus() {
        if (controls.outputLabel == null) {
            return;
        }
        String text;
        String tooltip;
        String stateClass;
        if (frozenPlayerProject != null || workspace.remoteReplica() && state.getProject().getViews().isPlayerFrozen()) {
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
        controls.outputLabel.setText(text);
        controls.outputLabel.setAccessibleText(text);
        controls.outputLabel.setTooltip(Icons.tooltip(tooltip));
        controls.outputLabel.getStyleClass().removeAll(
                "player-output-off", "player-output-frozen", "player-output-live");
        controls.outputLabel.getStyleClass().add(stateClass);
    }

    /**
     * Freezing snapshots the whole project (map, fog, lights, effects, camera) for the player view,
     * so the DM can edit or switch maps without the players seeing any of it until unfreezing.
     */
    void setPlayerFrozen(boolean frozen) {
        if (workspace.remoteReplica()) {
            state.getProject().getViews().setPlayerFrozen(frozen);
            host.requestReplicaCommit("Change player freeze");
            return;
        }
        if (!frozen) {
            if (frozenPlayerProject != null && PlayerViewTransition.contentChanged(
                    frozenPlayerProject, frozenPlayerProjectFile, frozenPlayerCamera,
                    state.getProject(), state.getProjectFile(), state.getProject().getViews().getPlayerCamera())) {
                capturePlayerTransition();
            }
            LOG.info("Unfreezing player view.");
            frozenPlayerProject = null;
            frozenPlayerProjectFile = null;
            frozenPlayerCamera = null;
            playerRenderer.setWeatherFrozen(false);
            playerLightingEngine.reset();
            state.getProject().getViews().setPlayerFrozen(false);
            host.requestRemoteCommit();
            updatePlayerOutputStatus();
            return;
        }
        LOG.info("Freezing player view.");
        try {
            frozenPlayerProject = projectService.copy(state.getProject());
            frozenPlayerProjectFile = state.getProjectFile();
            frozenPlayerCamera = copyCamera(state.getProject().getViews().getPlayerCamera());
            playerRenderer.setWeatherFrozen(true);
            playerLightingEngine.reset();
            state.getProject().getViews().setPlayerFrozen(true);
            host.requestRemoteCommit();
            updatePlayerOutputStatus();
        } catch (IOException ex) {
            frozenPlayerProject = null;
            state.getProject().getViews().setPlayerFrozen(false);
            host.requestRemoteCommit();
            updatePlayerOutputStatus();
            reporter.statusFailure("Could not freeze player view: " + ex.getMessage(), ex);
            host.syncControlsFromProject();
        }
    }

    DmProject.CameraState getEffectivePlayerCamera() {
        if (frozenPlayerProject == null || frozenPlayerCamera == null) {
            return state.getProject().getViews().getPlayerCamera();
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
        showPlayerGrid = prefs.get(AppPreferences.PLAYER_SHOW_GRID);
        if (controls.gridToggle != null) {
            controls.gridToggle.setSelected(showPlayerGrid);
        }
        if (controls.gridOpacitySlider != null) {
            boolean wasSyncing = controlsSync.active;
            controlsSync.active = true;
            try {
                controls.gridOpacitySlider.setValue(Tuning.GRID_OPACITY.get());
            } finally {
                controlsSync.active = wasSyncing;
            }
        }
    }
}
