package dmmt.app;

import dmmt.app.dice.DmDice;
import dmmt.app.editor.EditorTool;
import dmmt.model.DmProject;
import dmmt.model.Tuning;
import dmmt.online.OnlineMeasurement;
import dmmt.render.CanvasMapRenderer;
import dmmt.render.FrameProfiler;
import dmmt.ui.OnlineMeasurementOverlay;
import dmmt.ui.TextBoxEditor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.effect.BlendMode;
import javafx.scene.layout.StackPane;

/**
 * The DM map view: the stack of canvases, one per render layer, and drawing them. The base, token, light, weather and
 * fog layers are redrawn every frame; the pointer overlay on top (selection, tool previews, laser, measurements) is
 * redrawn only when what it shows changed or something on it moves.
 * <p>Runs on the JavaFX application thread. The editing classes draw on or measure the shared canvases (base, map
 * input, foreground and fog overlay).
 */
final class DmMapView {
    private final DungeonMasterMapToolApplication app;
    /** The shared layers: base, map input (it receives the mouse), foreground and fog overlay. */
    Canvas dmBaseCanvas;
    Canvas dmCanvas;
    Canvas dmForegroundCanvas;
    Canvas dmFogCanvas;
    Canvas floorEffectsCanvas;
    Canvas tokenCanvas = new Canvas(1280, 800);
    private final CanvasMapRenderer.TokenLayerState tokenState = new CanvasMapRenderer.TokenLayerState();
    private final CanvasMapRenderer.BaseLayerState baseState = new CanvasMapRenderer.BaseLayerState();
    Canvas brightCoreCanvas;
    Canvas ambientCanvas;
    Canvas weatherCanvas;
    Canvas lightningCanvas;
    Canvas fogMaskCanvas;
    /** The physical dice, above the fog and below the text box editor. */
    Canvas diceCanvas;
    /** What the pointer overlay last showed; the overlay is skipped while it is unchanged and nothing moves. */
    private List<?> overlayKey;
    /** How often the pointer overlay was redrawn; package-private for tests. */
    long overlayRedraws;

    DmMapView(DungeonMasterMapToolApplication app) {
        this.app = app;
    }

    /**
     * How much of the DM view's right side the dice keep clear of: the controls panel (chat and the other sections) floats
     * there, so the table is fitted to the map left of it, with a small gap.
     */
    double diceRightInset() {
        var controls = app.dmControls;
        if (controls == null || !controls.isVisible() || controls.getWidth() <= 0) return 0;
        double left = controls.getBoundsInParent().getMinX();
        return Math.max(0, Math.min(diceCanvas.getWidth() * 0.6, diceCanvas.getWidth() - left + 10));
    }

    /** Creates the render layers, the text box editor on top of them and the stack that holds them. */
    StackPane createLayerStack() {
        dmBaseCanvas = new Canvas(1280, 800);
        dmBaseCanvas.setMouseTransparent(true);
        floorEffectsCanvas = new Canvas(1280, 800);
        floorEffectsCanvas.setMouseTransparent(true);
        brightCoreCanvas = new Canvas(1280, 800);
        brightCoreCanvas.setMouseTransparent(true);
        brightCoreCanvas.setBlendMode(BlendMode.ADD);
        ambientCanvas = new Canvas(1280, 800);
        ambientCanvas.setMouseTransparent(true);
        ambientCanvas.setBlendMode(BlendMode.MULTIPLY);
        dmCanvas = new Canvas(1280, 800);
        weatherCanvas = new Canvas(1280, 800);
        lightningCanvas = new Canvas(1280, 800);
        dmForegroundCanvas = new Canvas(1280, 800);
        fogMaskCanvas = new Canvas(1280, 800);
        fogMaskCanvas.setMouseTransparent(true);
        dmFogCanvas = new Canvas(1280, 800);
        dmFogCanvas.setMouseTransparent(true);
        diceCanvas = DmDice.newLayer();
        app.textEditing.textEditor = new TextBoxEditor();
        app.textEditing.initTextEditor();
        StackPane center = new StackPane(dmBaseCanvas, floorEffectsCanvas, tokenCanvas, brightCoreCanvas, ambientCanvas, dmCanvas,
                lightningCanvas, weatherCanvas, dmForegroundCanvas,
                fogMaskCanvas, dmFogCanvas, diceCanvas, app.textEditing.textEditor.node());
        for (Canvas layer : List.of(floorEffectsCanvas, tokenCanvas, weatherCanvas, lightningCanvas, dmForegroundCanvas, diceCanvas)) {
            layer.setMouseTransparent(true);
            layer.widthProperty().bind(center.widthProperty());
            layer.heightProperty().bind(center.heightProperty());
        }
        center.setMinSize(0, 0);
        return center;
    }

    /** Sizes the remaining layers with the stack; the brush size label stays inside the map when it resizes. */
    void bindLayerSizes(StackPane center) {
        dmBaseCanvas.widthProperty().bind(center.widthProperty());
        dmBaseCanvas.heightProperty().bind(center.heightProperty());
        brightCoreCanvas.widthProperty().bind(center.widthProperty());
        brightCoreCanvas.heightProperty().bind(center.heightProperty());
        ambientCanvas.widthProperty().bind(center.widthProperty());
        ambientCanvas.heightProperty().bind(center.heightProperty());
        dmCanvas.widthProperty().bind(center.widthProperty());
        dmCanvas.heightProperty().bind(center.heightProperty());
        dmCanvas.widthProperty().addListener((obs, oldValue, newValue) -> app.indicators.positionBrushSizeLabel());
        dmCanvas.heightProperty().addListener((obs, oldValue, newValue) -> app.indicators.positionBrushSizeLabel());
        fogMaskCanvas.widthProperty().bind(center.widthProperty());
        fogMaskCanvas.heightProperty().bind(center.heightProperty());
        dmFogCanvas.widthProperty().bind(center.widthProperty());
        dmFogCanvas.heightProperty().bind(center.heightProperty());
    }

    /** Draws every layer of the DM view for the current frame, then the controls that follow the selection. */
    void render() {
        DmProject project = app.state.getProject();
        CanvasMapRenderer renderer = app.renderer;
        renderer.beginWeatherFrame();
        if (app.groupSelection.nudgeStartPositions != null
                && !app.groupSelection.nudgeStartPositions.keySet().equals(app.groupSelection.selectedMovementKeys())) {
            app.groupSelection.finishNudge();
        }
        double playerZoomStep = project.getViews().getPlayerZoomStep();
        renderer.setViewportZoom(ControlsPanel.formatPlayerZoom(playerZoomStep), Math.abs(playerZoomStep) > 1e-9);
        double width = dmCanvas.getWidth();
        double height = dmCanvas.getHeight();
        DmProject.CameraState camera = project.getViews().getDmCamera();
        renderer.renderBase(dmBaseCanvas.getGraphicsContext2D(), baseState, project, app.state.getProjectFile(),
                width, height, camera);
        renderer.renderFloorEffectsLayer(floorEffectsCanvas.getGraphicsContext2D(), project, width, height, camera, false);
        renderer.renderTokenLayer(tokenCanvas.getGraphicsContext2D(), tokenState, project, width, height, camera, false);
        long section = FrameProfiler.start();
        renderer.renderBrightCore(brightCoreCanvas.getGraphicsContext2D(), project, width, height, camera, false);
        FrameProfiler.lap("dm bright-core", section);
        section = FrameProfiler.start();
        renderer.renderAmbientLight(ambientCanvas.getGraphicsContext2D(), project, width, height, camera, false);
        FrameProfiler.lap("dm ambient/light-map", section);
        renderer.renderEffectsLayer(dmCanvas.getGraphicsContext2D(), project, width, height, camera, false);
        section = FrameProfiler.start();
        renderer.renderWeatherLayer(weatherCanvas, lightningCanvas, project, width, height, camera, false);
        FrameProfiler.lap("dm weather", section);
        renderer.renderForegroundLayer(dmForegroundCanvas.getGraphicsContext2D(), project, width, height, camera, false);
        section = FrameProfiler.start();
        renderer.renderFogMaskLayer(fogMaskCanvas.getGraphicsContext2D(), project, fogMaskCanvas.getWidth(),
                fogMaskCanvas.getHeight(), camera, false);
        FrameProfiler.lap("dm fog", section);
        long toolsStart = FrameProfiler.start();
        app.overlayEditing.updateEffectStyleControls();
        app.controls.updateSelectionControls();
        renderPointerOverlay();
        app.dice.draw(diceCanvas, true, diceRightInset());
        app.textEditing.updateTextEditorPlacement();
        FrameProfiler.lap("dm tools/ui", toolsStart);
    }

    /**
     * Redraws the overlay with selections, tool previews, the laser, pings, measurements and undo feedback when what it
     * shows changed or something on it moves.
     */
    void renderPointerOverlay() {
        app.dmHoverPending = false;
        app.playerWindow.pruneLaserTrail();
        long now = System.currentTimeMillis();
        app.state.getProject().getActivePings().removeIf(p -> now - p.getCreatedAtMillis() > p.getDurationMillis());
        String hoveredPortal = app.wallEditing.hoveredInteractableId();
        CanvasMapRenderer.WorldRect viewport = app.playerViewport.getPlayerViewportRect();
        List<OnlineMeasurement> measurements = visibleMeasurements();
        List<?> key = Arrays.asList(overlayKey(hoveredPortal, viewport), measurements, app.state.getSelectedMeasurementId());
        boolean dynamic = overlayMoves();
        if (!dynamic && key.equals(overlayKey)) {
            return;
        }
        overlayKey = dynamic ? null : key;
        overlayRedraws++;
        drawPointerOverlay(hoveredPortal, viewport, measurements);
    }

    /** Hashes, not mutable model objects, so that in-place edits change the key of what the overlay shows. */
    private List<?> overlayKey(String hoveredPortal, CanvasMapRenderer.WorldRect viewport) {
        DmProject project = app.state.getProject();
        var camera = project.getViews().getDmCamera();
        return Arrays.asList(dmFogCanvas, project, dmFogCanvas.getWidth(), dmFogCanvas.getHeight(),
                camera.getX(), camera.getY(), camera.getZoom(), project.getMap().getGrid().getPixelsPerCell(),
                project.getLighting().getLights().hashCode(), project.getInteractables().hashCode(),
                app.renderer.isWallLayerVisible(), hoveredPortal, viewport, project.getViews().getPlayerZoomStep(),
                app.state.getSelectedLight() == null ? null : app.state.getSelectedLight().getId(),
                Objects.hashCode(app.state.getSelectedLayer()), app.imageLayers.isImageLayerLocked(),
                Objects.hashCode(app.overlayEditing.findOverlay(app.state.getSelectedOverlayId())),
                Objects.hashCode(app.textEditing.findTextBox(app.state.getSelectedTextId())), app.textEditing.editingTextId, project.isTextLayerVisible(),
                Objects.hashCode(app.tokenEditing.findToken(app.state.getSelectedTokenId())), List.copyOf(app.state.getGroupKeys()),
                app.state.getGroupKeys().isEmpty() ? 0 : Objects.hash(project.getImageLayers(), project.getTextBoxes(),
                        project.getOverlays(), project.getTokens()),
                Tuning.DOOR_OPEN_COLOR.get(), Tuning.DOOR_CLOSED_COLOR.get(),
                Tuning.WINDOW_OPEN_COLOR.get(), Tuning.WINDOW_CLOSED_COLOR.get());
    }

    /**
     * The measurements players see on this map plus the DM's unfinished draft; drops the selection of a measurement
     * that no longer exists.
     */
    private List<OnlineMeasurement> visibleMeasurements() {
        var controller = app.onlineController;
        List<OnlineMeasurement> measurements = controller == null || controller.server() == null
                || !controller.server().isPublished(controller.mapKey())
                ? List.of() : controller.server().measurements();
        String selected = app.state.getSelectedMeasurementId();
        if (selected != null && measurements.stream().noneMatch(m -> m.id().equals(selected))) {
            app.state.setSelectedMeasurementId(null);
        }
        OnlineMeasurement draft = app.measuring.measureDraft;
        if (draft != null) {
            var withDraft = new ArrayList<>(measurements.stream().filter(m -> !m.id().equals(draft.id())).toList());
            withDraft.add(draft);
            measurements = withDraft;
        }
        return measurements;
    }

    /** True while something on the overlay moves, so it is redrawn every frame. */
    private boolean overlayMoves() {
        return app.state.getActiveTool() != EditorTool.SELECT || app.tokenEditing.resizingToken || app.tokenEditing.rotatingToken
                || app.overlayEditing.draftOverlay != null || app.wallEditing.draftWall != null
                || app.textEditing.draftText != null || app.fogEditing.fogDragging || app.groupSelection.marqueeActive
                || !app.playerWindow.laserTrail.isEmpty() || !app.playerWindow.remoteLaserTrail.isEmpty()
                || !app.state.getProject().getActivePings().isEmpty() || app.editorHistory.feedback().active(System.nanoTime());
    }

    private void drawPointerOverlay(String hoveredPortal, CanvasMapRenderer.WorldRect viewport, List<OnlineMeasurement> measurements) {
        DmProject project = app.state.getProject();
        var camera = project.getViews().getDmCamera();
        GraphicsContext fogGc = dmFogCanvas.getGraphicsContext2D();
        app.renderer.renderFogOverlayLayer(
                fogGc, project, dmFogCanvas.getWidth(), dmFogCanvas.getHeight(), camera, false, viewport,
                app.state.getSelectedLight() == null ? null : app.state.getSelectedLight().getId(), hoveredPortal);
        app.playerWindow.drawLaser(fogGc, dmFogCanvas, camera, Tuning.LASER_DM_DOT.get());
        app.imageLayers.drawSelectionHandle(fogGc);
        app.overlayEditing.drawOverlaySelection(fogGc);
        app.textEditing.drawTextSelection(fogGc);
        app.tokenEditing.drawTokenSelection(fogGc);
        app.groupSelection.drawGroupSelection(fogGc);
        app.canvas.drawToolPreview(fogGc);
        OnlineMeasurementOverlay.draw(fogGc, measurements, camera, dmCanvas.getWidth(), dmCanvas.getHeight(),
                project.getMap().getGrid().getPixelsPerCell(), app.state.getSelectedMeasurementId());
        app.editorHistory.feedback().draw(fogGc, dmCanvas.getWidth(), dmCanvas.getHeight(), camera, System.nanoTime());
    }
}
