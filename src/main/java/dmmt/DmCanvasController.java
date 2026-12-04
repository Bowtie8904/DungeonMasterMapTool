package dmmt;

import dmmt.app.editor.EditorMath;
import dmmt.app.editor.EditorTool;
import dmmt.model.DmProject;
import dmmt.remote.RemotePlayerSession;
import dmmt.render.CanvasMapRenderer;
import dmmt.service.Tuning;
import dmmt.ui.Icons;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.Cursor;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Label;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignB;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignE;
import org.kordamp.ikonli.materialdesign2.MaterialDesignL;
import org.kordamp.ikonli.materialdesign2.MaterialDesignP;
import org.kordamp.ikonli.materialdesign2.MaterialDesignR;
import javafx.scene.input.ScrollEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.DragEvent;
import javafx.scene.input.Dragboard;
import javafx.scene.input.MouseButton;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.util.Duration;
import java.io.File;
import java.util.EnumMap;
import java.util.Map;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import dmmt.online.Campaign;
import dmmt.online.OnlineMeasurement;
import dmmt.ui.OnlineMeasurementOverlay;
import dmmt.ui.OnlinePlayPanel;
import dmmt.ui.TokenBrowser;
import java.util.Objects;
import javafx.geometry.VPos;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.Text;
import javafx.scene.text.TextAlignment;

/**
 * Mouse, keyboard, scroll and drag-and-drop input on the DM map, and the active editor tool: what a press, drag,
 * release or wheel turn does with each tool, the tool chip and cursor, hover state, brush size labels, pings,
 * the laser pointer and measuring.
 * <p>Runs on the JavaFX application thread. Edits made here are recorded through the editor history.
 */
final class DmCanvasController {
    private final DungeonMasterMapToolApplication app;
    boolean canvasMouseDown;
    boolean panningDmCamera;
    boolean pingArmed;
    boolean laserToolActive;
    double lastMouseX;
    double lastMouseY;
    double startCameraX;
    double startCameraY;
    boolean rightClickCancelCandidate;
    double rightPressScreenX;
    double rightPressScreenY;
    Label brushSizeLabel;
    final PauseTransition brushSizeLabelTimeout = new PauseTransition(Duration.millis(900));
    double brushLabelCursorX;
    double brushLabelCursorY;
    boolean hoverInsideCanvas;
    boolean geometryPreviewHover;
    double hoverWorldX;
    double hoverWorldY;
    HBox toolChip;
    FontIcon toolChipIcon;
    Label toolChipLabel;
    String measureMode;
    OnlineMeasurement measureDraft;
    boolean measureDraftPublished;
    long measureLastSend;
    String colorCampaignId;
    OnlineMeasurement measurementDrag;
    double measurementStartX;
    double measurementStartY;
    String measurementMapKey;

    private final Map<EditorTool, ToolHandler> toolHandlers;

    DmCanvasController(DungeonMasterMapToolApplication app) {
        this.app = app;
        this.toolHandlers = createToolHandlers();
    }

    /** One handler per editor tool; handlers shared by several tools get the tool, its status text and cursor. */
    private Map<EditorTool, ToolHandler> createToolHandlers() {
        Map<EditorTool, ToolHandler> handlers = new EnumMap<>(EditorTool.class);
        handlers.put(EditorTool.SELECT, new SelectToolHandler(app));
        handlers.put(EditorTool.REVEAL_BRUSH, new FogPaintToolHandler(app, EditorTool.REVEAL_BRUSH,
                "Reveal brush: paint to uncover the map.", () -> Icons.cursor(MaterialDesignE.ERASER, 0.2, 0.82)));
        handlers.put(EditorTool.HIDE_BRUSH, new FogPaintToolHandler(app, EditorTool.HIDE_BRUSH,
                "Hide brush: paint to cover the map with fog.", () -> Icons.cursor(MaterialDesignB.BRUSH, 0.15, 0.85)));
        handlers.put(EditorTool.REVEAL_RECT, new FogPaintToolHandler(app, EditorTool.REVEAL_RECT,
                "Reveal rectangle: drag to uncover an area.", () -> Cursor.CROSSHAIR));
        handlers.put(EditorTool.HIDE_RECT, new FogPaintToolHandler(app, EditorTool.HIDE_RECT,
                "Hide rectangle: drag to cover an area with fog.", () -> Cursor.CROSSHAIR));
        handlers.put(EditorTool.REVEAL_ROOM, new RoomToolHandlers.RevealRoom(app));
        handlers.put(EditorTool.AOE_CIRCLE, new EffectDrawToolHandler(app, EditorTool.AOE_CIRCLE,
                "Circle effect: drag from the center outward.", () -> Cursor.CROSSHAIR));
        handlers.put(EditorTool.AOE_RECT, new EffectDrawToolHandler(app, EditorTool.AOE_RECT,
                "Box effect: drag from corner to corner.", () -> Cursor.CROSSHAIR));
        handlers.put(EditorTool.AOE_BRUSH, new EffectDrawToolHandler(app, EditorTool.AOE_BRUSH,
                "Draw effect: paint a freeform area (brush size sets thickness).", () -> Icons.tipCursor(MaterialDesignB.BRUSH, 0.0, 1.0)));
        handlers.put(EditorTool.AOE_PEN, new EffectDrawToolHandler(app, EditorTool.AOE_PEN,
                "Pen: draw a thin freehand line in the selected color.", () -> Icons.tipCursor(MaterialDesignP.PEN, 0.0, 1.0)));
        handlers.put(EditorTool.AOE_LINE, new EffectDrawToolHandler(app, EditorTool.AOE_LINE,
                "Line: drag to draw a straight line (brush size and color, no texture).", () -> Cursor.CROSSHAIR));
        handlers.put(EditorTool.TEXT, new TextToolHandler(app));
        handlers.put(EditorTool.WALL_DRAW, new WallToolHandlers.WallChain(app));
        handlers.put(EditorTool.DOOR_DRAW, new WallToolHandlers.PortalDraw(app, EditorTool.DOOR_DRAW));
        handlers.put(EditorTool.WINDOW_DRAW, new WallToolHandlers.PortalDraw(app, EditorTool.WINDOW_DRAW));
        handlers.put(EditorTool.ROOM_LABEL, new RoomToolHandlers.RoomLabel(app));
        handlers.put(EditorTool.WALL_ERASE, new WallToolHandlers.WallErase(app));
        handlers.put(EditorTool.LIGHT_ADD, new LightPlaceToolHandler(app, EditorTool.LIGHT_ADD,
                "Add light: click the map where the torch should go."));
        for (EditorTool light : List.of(EditorTool.LIGHT_CANDLE, EditorTool.LIGHT_CAMPFIRE, EditorTool.LIGHT_MAGIC)) {
            handlers.put(light, new LightPlaceToolHandler(app, light, light.label() + ": click the map where the light should go."));
        }
        return handlers;
    }

    /** The handler of the given tool; package-private for tests. */
    ToolHandler handlerFor(EditorTool tool) {
        return toolHandlers.get(tool);
    }

    private ToolHandler toolHandler() {
        return toolHandlers.get(app.state.getActiveTool());
    }

    void installDmInteractions() {
        app.playerViewport.viewportTitleTooltip = Icons.tooltip("Drag the Player view title bar to move the player viewport. "
                + "Hold near a map edge to scroll across the map.");
        app.dmCanvas.setFocusTraversable(true);
        app.dmCanvas.setOnKeyPressed(app.groupSelection::handleNudgePressed);
        app.dmCanvas.setOnKeyReleased(event -> {
            if (app.groupSelection.nudgeArrowKeys.remove(event.getCode())) {
                event.consume();
                if (app.groupSelection.nudgeArrowKeys.isEmpty()) {
                    app.groupSelection.finishNudge();
                }
            }
        });
        app.dmCanvas.focusedProperty().addListener((obs, was, focused) -> {
            if (!focused) {
                app.groupSelection.finishNudge();
                app.playerViewport.finishPlayerViewportDrag();
            }
        });
        app.dmCanvas.sceneProperty().addListener((obs, oldScene, scene) -> {
            if (scene != null) {
                app.groupSelection.installNudgeFocusListener(scene);
                app.fogEditing.installRoomPreviewKeyFilter(scene);
            }
        });
        if (app.dmCanvas.getScene() != null) {
            app.groupSelection.installNudgeFocusListener(app.dmCanvas.getScene());
            app.fogEditing.installRoomPreviewKeyFilter(app.dmCanvas.getScene());
        }
        app.dmCanvas.addEventFilter(MouseEvent.ANY, event ->
                app.fogEditing.roomHidePreview = event.isShiftDown());
        app.dmCanvas.addEventFilter(MouseEvent.MOUSE_PRESSED, event -> {
            app.groupSelection.finishNudge();
            canvasMouseDown = true;
        });
        app.dmCanvas.addEventFilter(MouseEvent.MOUSE_RELEASED, event ->
                canvasMouseDown = event.isPrimaryButtonDown() || event.isSecondaryButtonDown() || event.isMiddleButtonDown());
        app.dmCanvas.addEventFilter(MouseEvent.MOUSE_PRESSED, event -> {
            if (measureMode == null || app.state.getProject() == null || app.onlineController == null || app.onlineController.server() == null
                    || event.getButton() != MouseButton.PRIMARY) return;
            if (!app.onlineController.server().isPublished(app.onlineController.mapKey())) {
                app.status("Go to a map online players are on before using online measurements.");
                event.consume();
                return;
            }
            app.dmCanvas.requestFocus();
            var camera = app.state.getProject().getViews().getDmCamera();
            var point = app.renderer.screenToWorld(event.getX(), event.getY(), app.dmCanvas.getWidth(), app.dmCanvas.getHeight(), camera);
            var deleteHit = OnlineMeasurementOverlay.pickDelete(app.onlineController.server().measurements(),
                    point.x(), point.y(), camera.getZoom());
            if (deleteHit != null) {
                app.onlineController.server().dmMeasurement(deleteHit, true);
            } else {
                measureDraft = new OnlineMeasurement("dm-" + UUID.randomUUID(), "dm", measureMode,
                        point.x(), point.y(), point.x(), point.y(), OverlayEditing.toHex(app.controls.measureColorPicker.getValue()));
                measureDraftPublished = false;
                measureLastSend = 0;
                measurementMapKey = app.onlineController.mapKey();
            }
            event.consume();
            app.renderDm();
        });
        app.dmCanvas.addEventFilter(MouseEvent.MOUSE_DRAGGED, event -> {
            if (measureDraft == null) return;
            event.consume();
            if (app.onlineController == null || app.onlineController.server() == null
                    || !Objects.equals(measurementMapKey, app.onlineController.mapKey())) {
                cancelMeasureDraft();
                return;
            }
            var point = app.renderer.screenToWorld(event.getX(), event.getY(), app.dmCanvas.getWidth(), app.dmCanvas.getHeight(),
                    app.state.getProject().getViews().getDmCamera());
            measureDraft = new OnlineMeasurement(measureDraft.id(), "dm", measureDraft.kind(),
                    measureDraft.x1(), measureDraft.y1(), point.x(), point.y(), measureDraft.color());
            long now = System.currentTimeMillis();
            if (now - measureLastSend >= 100) {
                measureLastSend = now;
                measureDraftPublished = app.onlineController.server().dmMeasurementUpsert(measureDraft);
            }
            app.renderDm();
        });
        app.dmCanvas.addEventFilter(MouseEvent.MOUSE_RELEASED, event -> {
            if (measureDraft == null || event.getButton() != MouseButton.PRIMARY) return;
            event.consume();
            var draft = measureDraft;
            measureDraft = null;
            if (app.onlineController != null && app.onlineController.server() != null
                    && Objects.equals(measurementMapKey, app.onlineController.mapKey())
                    && !app.onlineController.server().dmMeasurementUpsert(draft)) {
                app.status("Measurement limit reached; delete old measurements.");
            }
            app.renderDm();
        });
        app.dmCanvas.addEventFilter(MouseEvent.MOUSE_PRESSED, event -> {
            if (app.state.getProject() == null || app.state.getActiveTool() != EditorTool.SELECT || measureMode != null || app.onlineController == null
                    || app.onlineController.server() == null
                    || !app.onlineController.server().isPublished(app.onlineController.mapKey())) return;
            var camera = app.state.getProject().getViews().getDmCamera();
            var point = app.renderer.screenToWorld(event.getX(), event.getY(), app.dmCanvas.getWidth(), app.dmCanvas.getHeight(), camera);
            var deleteHit = OnlineMeasurementOverlay.pickDelete(app.onlineController.server().measurements(),
                    point.x(), point.y(), camera.getZoom());
            if (deleteHit != null && event.getButton() == MouseButton.PRIMARY) {
                app.onlineController.server().dmMeasurement(deleteHit, true);
                app.state.setSelectedMeasurementId(null);
                event.consume();
                app.renderDm();
                return;
            }
            var hit = OnlineMeasurementOverlay.pick(app.onlineController.server().measurements(),
                    point.x(), point.y(), 10 / camera.getZoom());
            app.state.setSelectedMeasurementId(hit == null ? null : hit.id());
            if (hit == null) return;
            app.dmCanvas.requestFocus();
            if (event.getButton() != MouseButton.PRIMARY) return;
            measurementDrag = hit;
            measurementStartX = point.x(); measurementStartY = point.y();
            measurementMapKey = app.onlineController.mapKey();
            event.consume();
            app.renderDm();
        });
        app.dmCanvas.addEventFilter(MouseEvent.MOUSE_DRAGGED, event -> {
            if (measurementDrag == null) return;
            if (app.onlineController != null && app.onlineController.server() != null
                    && Objects.equals(measurementMapKey, app.onlineController.mapKey())) {
                var point = app.renderer.screenToWorld(event.getX(), event.getY(), app.dmCanvas.getWidth(), app.dmCanvas.getHeight(),
                        app.state.getProject().getViews().getDmCamera());
                app.onlineController.server().dmMeasurement(measurementDrag.translate(point.x() - measurementStartX,
                        point.y() - measurementStartY), false);
                app.renderDm();
            }
            event.consume();
        });
        app.dmCanvas.addEventFilter(MouseEvent.MOUSE_RELEASED, event -> {
            if (measurementDrag != null) {
                measurementDrag = null;
                event.consume();
            }
        });
        app.dmCanvas.setOnDragOver(this::onDragOver);

        app.dmCanvas.setOnDragDropped(this::onDragDropped);

        app.dmCanvas.setOnScroll(this::onScroll);

        app.dmCanvas.setOnMouseMoved(event -> {
            String previousPortal = app.wallEditing.hoveredInteractableId();
            updateHover(event.getX(), event.getY());
            app.playerViewport.showViewportTitleTooltip(app.state.getActiveTool() == EditorTool.SELECT
                    && app.playerViewport.isOnPlayerViewportTitleBar(hoverWorldX, hoverWorldY));
            brushLabelCursorX = event.getX();
            brushLabelCursorY = event.getY();
            positionBrushSizeLabel();
            if (laserToolActive) {
                app.playerWindow.addLaserPoint(hoverWorldX, hoverWorldY);
            }
            updateCanvasCursor();
            mapHoverChanged(previousPortal);
        });
        app.dmCanvas.setOnMouseExited(event -> {
            String previousPortal = app.wallEditing.hoveredInteractableId();
            app.playerViewport.showViewportTitleTooltip(false);
            hoverInsideCanvas = false;
            geometryPreviewHover = false;
            app.fogEditing.roomPreview = null;
            hideBrushSizeLabel();
            if (laserToolActive && !event.isPrimaryButtonDown()) {
                app.playerWindow.laserTrail.clear();
            }
            app.dmHoverPending = true;
            mapHoverChanged(previousPortal);
        });

        // Runs after the press/release handlers below have updated the drag state.
        app.dmCanvas.addEventHandler(MouseEvent.MOUSE_PRESSED, event -> {
            // Take keyboard focus away from the map tree so Delete/F2 act on the canvas selection.
            app.dmCanvas.requestFocus();
            Platform.runLater(this::updateCanvasCursor);
        });
        app.dmCanvas.addEventHandler(MouseEvent.MOUSE_RELEASED, event -> Platform.runLater(this::updateCanvasCursor));

        app.dmCanvas.setOnMousePressed(this::onMousePressed);

        app.dmCanvas.setOnMouseDragged(this::onMouseDragged);

        app.dmCanvas.setOnMouseReleased(this::onMouseReleased);
    }

    /** Accepts library tokens, campaign actors and image files dragged over the map. */
    private void onDragOver(DragEvent event) {
        Dragboard board = event.getDragboard();
        if (board.hasContent(TokenBrowser.TOKEN)
                || board.hasContent(OnlinePlayPanel.ACTOR) && app.state.getProject() != null
                || board.hasFiles() && board.getFiles().stream().anyMatch(app.library::isImageFile)) {
            event.acceptTransferModes(TransferMode.COPY);
        }
        event.consume();
    }

    /** Places a dropped campaign actor or library token, or adds dropped image files as image layers. */
    private void onDragDropped(DragEvent event) {
        Dragboard board = event.getDragboard();
        boolean success = false;
        if (board.hasContent(OnlinePlayPanel.ACTOR) && app.onlinePanel != null && app.state.getProject() != null) {
            Campaign campaign = app.onlinePanel.selectedCampaign();
            Campaign.Actor actor = app.onlinePanel.actorForDrop((String) board.getContent(OnlinePlayPanel.ACTOR));
            if (campaign != null && actor != null) {
                var world = app.renderer.screenToWorld(event.getX(), event.getY(), app.dmCanvas.getWidth(),
                        app.dmCanvas.getHeight(), app.state.getProject().getViews().getDmCamera());
                app.tokenEditing.placeCampaignActor(campaign, actor, world.x(), world.y());
                success = true;
            }
        } else if (board.hasContent(TokenBrowser.TOKEN)) {
            DmProject.TokenDefinition definition = app.tokenBrowser.resolveDefinition((String) board.getContent(TokenBrowser.TOKEN));
            if (definition != null) {
                var world = app.renderer.screenToWorld(event.getX(), event.getY(), app.dmCanvas.getWidth(),
                        app.dmCanvas.getHeight(), app.state.getProject().getViews().getDmCamera());
                app.tokenEditing.addToken(definition, world.x(), world.y());
                success = true;
            } else {
                app.status("The token no longer exists in the library.");
            }
        } else if (board.hasFiles()) {
            for (File file : board.getFiles()) {
                if (app.library.isImageFile(file)) {
                    app.mapSession.addImageLayerFromFile(file.toPath());
                    success = true;
                }
            }
        }
        event.setDropCompleted(success);
        event.consume();
    }

    /**
     * Wheel: Ctrl zooms the player view around the cursor; Alt lets the tool resize its brush or the selected lights;
     * the tool may take a plain wheel turn (Select rotates the selected token); otherwise it zooms the DM view.
     */
    private void onScroll(ScrollEvent event) {
        app.groupSelection.finishNudge();
        if (event.isControlDown()) {
            zoomPlayerView(event);
            return;
        }
        ToolHandler handler = toolHandler();
        if (event.isAltDown()) {
            event.consume();
            if (event.getDeltaY() == 0 || app.fogEditing.fogDragging
                    || app.overlayEditing.draftOverlay != null || pingArmed || app.playerWindow.laserActive || laserToolActive) {
                return;
            }
            handler.onAltScroll(event);
            return;
        }
        DmProject.CameraState camera = app.state.getProject().getViews().getDmCamera();
        CanvasMapRenderer.WorldPoint wheelPoint = app.renderer.screenToWorld(
                event.getX(), event.getY(), app.dmCanvas.getWidth(), app.dmCanvas.getHeight(), camera);
        if (handler.onScroll(event, wheelPoint)) {
            return;
        }
        double wheel = Tuning.DM_ZOOM_WHEEL_FACTOR.get();
        double factor = event.getDeltaY() > 0 ? wheel : 1 / wheel;
        double newZoom = EditorMath.clamp(camera.getZoom() * factor, Math.min(Tuning.DM_ZOOM_MIN.get(), Tuning.DM_ZOOM_MAX.get()),
                Math.max(Tuning.DM_ZOOM_MIN.get(), Tuning.DM_ZOOM_MAX.get()));
        CanvasMapRenderer.WorldPoint before = app.renderer.screenToWorld(
                event.getX(), event.getY(), app.dmCanvas.getWidth(), app.dmCanvas.getHeight(), camera);
        camera.setZoom(newZoom);
        CanvasMapRenderer.WorldPoint after = app.renderer.screenToWorld(
                event.getX(), event.getY(), app.dmCanvas.getWidth(), app.dmCanvas.getHeight(), camera);
        camera.setX(camera.getX() + (before.x() - after.x()));
        camera.setY(camera.getY() + (before.y() - after.y()));
        if (handler.tracksPointer()) {
            updateHover(event.getX(), event.getY());
        }
    }

    /** Ctrl + wheel: steps the player zoom; over the player viewport the world point under the cursor stays put. */
    private void zoomPlayerView(ScrollEvent event) {
        if (event.getDeltaY() == 0 || app.controls.playerZoomSlider == null) {
            return;
        }
        double delta = Math.log(Tuning.PLAYER_ZOOM_WHEEL_FACTOR.get()) / Math.log(2);
        double oldStep = app.controls.playerZoomSlider.getValue();
        CanvasMapRenderer.WorldRect box = app.playerViewport.getPlayerViewportRect();
        CanvasMapRenderer.WorldPoint cursor = app.renderer.screenToWorld(
                event.getX(), event.getY(), app.dmCanvas.getWidth(), app.dmCanvas.getHeight(),
                app.state.getProject().getViews().getDmCamera());
        app.controls.playerZoomSlider.setValue(oldStep + (event.getDeltaY() > 0 ? delta : -delta));
        double ratio = Math.pow(2, oldStep - app.controls.playerZoomSlider.getValue());
        boolean inside = box != null && cursor.x() >= box.x() && cursor.x() <= box.x() + box.width()
                && cursor.y() >= box.y() && cursor.y() <= box.y() + box.height();
        if (inside) {
            // Keep the world point under the cursor at the same spot inside the box.
            DmProject.CameraState playerCamera = app.state.getProject().getViews().getPlayerCamera();
            double anchoredX = cursor.x() + (playerCamera.getX() - cursor.x()) * ratio;
            double anchoredY = cursor.y() + (playerCamera.getY() - cursor.y()) * ratio;
            // When zooming in, also pull the box centre towards the cursor so the target ends up centred.
            double pull = ratio < 1 ? Tuning.PLAYER_ZOOM_CURSOR_PULL.get() : 0;
            playerCamera.setX(anchoredX + (cursor.x() - anchoredX) * pull);
            playerCamera.setY(anchoredY + (cursor.y() - anchoredY) * pull);
        }
    }

    /** Alt + wheel with a brush tool: steps the brush size by a tenth of a tile and shows it. */
    void changeBrushSize(ScrollEvent event) {
        double size = Math.round((app.brushSize.get() + Math.copySign(0.1, event.getDeltaY())) * 1e10) / 1e10;
        app.brushSize.set(EditorMath.clamp(size, Math.min(Tuning.BRUSH_MIN.get(), Tuning.BRUSH_MAX.get()),
                Math.max(Tuning.BRUSH_MIN.get(), Tuning.BRUSH_MAX.get())));
        updateHover(event.getX(), event.getY());
        showSizeLabel(String.format(Locale.ROOT, "Brush: %.1f tiles", app.brushSize.get()),
                event.getX(), event.getY());
        app.renderDm();
    }

    /**
     * Right-click opens context menus and pans the camera, the middle button shows the laser briefly, and a primary
     * press goes to the laser pointer, an armed ping or else the active tool.
     */
    private void onMousePressed(MouseEvent event) {
        if (app.onlinePanel != null) app.onlinePanel.partyDock().closeUnlessPinned();
        hideBrushSizeLabel();
        app.textEditing.commitTextEdit();
        lastMouseX = event.getX();
        lastMouseY = event.getY();
        DmProject.CameraState camera = app.state.getProject().getViews().getDmCamera();
        CanvasMapRenderer.WorldPoint world = app.renderer.screenToWorld(
                event.getX(), event.getY(), app.dmCanvas.getWidth(), app.dmCanvas.getHeight(), camera);
        if (event.getButton() == MouseButton.SECONDARY) {
            pressSecondary(event, world, camera);
            return;
        }
        if (event.getButton() == MouseButton.MIDDLE) {
            app.playerWindow.laserActive = true;
            app.playerWindow.addLaserPoint(world.x(), world.y());
            return;
        }
        if (event.getButton() != MouseButton.PRIMARY) {
            return;
        }
        if (laserToolActive) {
            app.playerWindow.addLaserPoint(world.x(), world.y());
            return;
        }
        if (pingArmed) {
            addPing(world.x(), world.y());
            setPingArmed(false);
            app.status("Ping placed.");
            return;
        }
        toolHandler().onPress(event, world, camera);
    }

    /**
     * Right-click: with Select, opens the context menu of the token, door or window, light, text box or effect under
     * the cursor; otherwise starts panning the camera. With another tool active, a click without movement leaves it.
     */
    private void pressSecondary(MouseEvent event, CanvasMapRenderer.WorldPoint world, DmProject.CameraState camera) {
        app.playerViewport.finishPlayerViewportDrag();
        rightClickCancelCandidate = pingArmed || laserToolActive || measureMode != null || app.state.getActiveTool() != EditorTool.SELECT;
        rightPressScreenX = event.getX();
        rightPressScreenY = event.getY();
        if (rightClickCancelCandidate || !openContextMenu(event, world, camera)) {
            panningDmCamera = true;
            startCameraX = camera.getX();
            startCameraY = camera.getY();
        }
    }

    private boolean openContextMenu(MouseEvent event, CanvasMapRenderer.WorldPoint world, DmProject.CameraState camera) {
        DmProject.TokenInstance token = app.tokenEditing.pickToken(world.x(), world.y());
        if (token != null) {
            app.groupSelection.clearGroup();
            app.groupSelection.clearSingleSelection();
            app.state.setSelectedTokenId(token.getId());
            app.tokenEditing.showTokenContextMenu(token, event.getScreenX(), event.getScreenY());
            return true;
        }
        DmProject.Interactable portal = app.wallEditing.pickInteractableForClick(world.x(), world.y());
        if (portal != null) {
            app.wallEditing.showInteractableContextMenu(portal, event.getScreenX(), event.getScreenY());
            return true;
        }
        DmProject.LightSource light = app.lightEditing.pickNearestLight(world.x(), world.y(), Tuning.LIGHT_PICK_RADIUS.get() / Math.max(0.01, camera.getZoom()));
        if (light != null) {
            app.state.setSelectedTokenId(null);
            app.state.setSelectedLight(light);
            app.state.setSelectedLayer(null);
            app.lightEditing.showLightContextMenu(light, event.getScreenX(), event.getScreenY());
            return true;
        }
        DmProject.TextBox textBox = app.textEditing.pickTextBox(world.x(), world.y());
        if (textBox != null) {
            app.state.setSelectedTokenId(null);
            app.state.setSelectedTextId(textBox.getId());
            app.state.setSelectedOverlayId(null);
            app.state.setSelectedLayer(null);
            app.state.setSelectedLight(null);
            app.textEditing.syncTextControls(textBox);
            app.textEditing.showTextContextMenu(textBox, event.getScreenX(), event.getScreenY());
            return true;
        }
        DmProject.OverlayShape shape = app.overlayEditing.pickOverlay(world.x(), world.y(), camera.getZoom());
        if (shape != null) {
            app.state.setSelectedTokenId(null);
            app.state.setSelectedOverlayId(shape.getId());
            app.state.setSelectedLayer(null);
            app.state.setSelectedLight(null);
            app.overlayEditing.syncOverlayControls(shape);
            app.overlayEditing.showOverlayContextMenu(shape, event.getScreenX(), event.getScreenY());
            return true;
        }
        return false;
    }

    /** Continues the gesture started by {@link #onMousePressed}: viewport drag, laser, camera pan or the tool's own. */
    private void onMouseDragged(MouseEvent event) {
        if (app.playerViewport.draggingPlayerViewport) {
            app.playerViewport.dragViewport(event.getSceneX(), event.getSceneY(), event.getX(), event.getY(),
                    event.isPrimaryButtonDown());
            return;
        }
        updateHover(event.getX(), event.getY());
        DmProject.CameraState camera = app.state.getProject().getViews().getDmCamera();
        CanvasMapRenderer.WorldPoint world = app.renderer.screenToWorld(
                event.getX(), event.getY(), app.dmCanvas.getWidth(), app.dmCanvas.getHeight(), camera);
        if (laserToolActive && !panningDmCamera) {
            app.playerWindow.addLaserPoint(world.x(), world.y());
            return;
        }
        if (app.playerWindow.laserActive) {
            if (event.isMiddleButtonDown()) {
                app.playerWindow.addLaserPoint(world.x(), world.y());
            }
            return;
        }
        if (panningDmCamera) {
            double dxScreen = event.getX() - lastMouseX;
            double dyScreen = event.getY() - lastMouseY;
            camera.setX(camera.getX() - dxScreen / camera.getZoom());
            camera.setY(camera.getY() - dyScreen / camera.getZoom());
            lastMouseX = event.getX();
            lastMouseY = event.getY();
            return;
        }
        toolHandler().onDrag(event, world);
    }

    /** Finishes the gesture started by {@link #onMousePressed} and records it in the editor history. */
    private void onMouseReleased(MouseEvent event) {
        ToolHandler handler = toolHandler();
        if (handler.tracksPointer()) {
            updateHover(event.getX(), event.getY());
        }
        if (event.getButton() == MouseButton.PRIMARY) {
            app.playerViewport.finishPlayerViewportDrag();
        }
        if (event.getButton() == MouseButton.MIDDLE) {
            app.playerWindow.laserActive = false;
            return;
        }
        if (event.getButton() == MouseButton.SECONDARY && rightClickCancelCandidate) {
            rightClickCancelCandidate = false;
            if (panningDmCamera && Math.hypot(event.getX() - rightPressScreenX, event.getY() - rightPressScreenY)
                    <= Tuning.RIGHT_CLICK_MAX_MOVE.get()) {
                DmProject.CameraState camera = app.state.getProject().getViews().getDmCamera();
                camera.setX(startCameraX);
                camera.setY(startCameraY);
                panningDmCamera = false;
                cancelActiveTool();
                return;
            }
        }
        if (handler.onReleaseBeforePan(event)) {
            return;
        }
        recordCameraPan();
        if (handler.onRelease(event)) {
            return;
        }
        app.imageLayers.draggingLayer = false;
        app.imageLayers.resizingLayer = false;
        app.lightEditing.draggingLight = false;
        panningDmCamera = false;
        app.playerViewport.draggingPlayerViewport = false;
        app.fogEditing.fogDragging = false;
        app.fogEditing.fogBeforeSnapshot = null;
    }

    /** Records a finished right-button camera pan as one history step. */
    private void recordCameraPan() {
        if (!panningDmCamera) {
            return;
        }
        DmProject.CameraState camera = app.state.getProject().getViews().getDmCamera();
        if (EditorMath.same(startCameraX, camera.getX()) && EditorMath.same(startCameraY, camera.getY())) {
            return;
        }
        double beforeX = startCameraX;
        double beforeY = startCameraY;
        double afterX = camera.getX();
        double afterY = camera.getY();
        app.editorHistory.execute(
                "Pan DM camera",
                () -> {
                    camera.setX(afterX);
                    camera.setY(afterY);
                },
                () -> {
                    camera.setX(beforeX);
                    camera.setY(beforeY);
                }
        );
    }

    Cursor toolCursor() {
        if (laserToolActive) {
            return Cursor.CROSSHAIR;
        }
        if (pingArmed) {
            return Icons.cursor(MaterialDesignC.CROSSHAIRS_GPS, 0.5, 0.5);
        }
        if (measureMode != null) {
            return Cursor.CROSSHAIR;
        }
        return toolHandler().cursor();
    }

    /** The size label of a token being resized, then the active tool's preview. */
    void drawToolPreview(GraphicsContext gc) {
        if (app.tokenEditing.resizingToken) {
            DmProject.TokenInstance token = app.tokenEditing.findToken(app.state.getSelectedTokenId());
            if (token != null) {
                DmProject.CameraState camera = app.state.getProject().getViews().getDmCamera();
                drawSizeLabel(gc, formatTiles(token.getSizeTiles()) + " tiles",
                        app.renderer.worldToScreenX(token.getX(), app.dmFogCanvas.getWidth(), camera),
                        app.renderer.worldToScreenY(token.getY(), app.dmFogCanvas.getHeight(), camera));
            }
        }
        toolHandler().drawPreview(gc);
    }

    void setActiveTool(EditorTool tool) {
        app.tokenEditing.finishTokenDrag();
        app.state.setSelectedTokenId(null);
        app.playerViewport.finishPlayerViewportDrag();
        hideBrushSizeLabel();
        app.textEditing.commitTextEdit();
        app.groupSelection.clearGroup();
        if (app.textEditing.draftText != null) {
            DmProject.TextBox abandoned = app.textEditing.draftText;
            app.state.getProject().getTextBoxes().remove(abandoned);
        }
        app.textEditing.draftText = null;
        app.textEditing.draggingText = false;
        app.textEditing.resizingTextHandle = -1;
        app.state.setActiveTool(tool == null ? EditorTool.SELECT : tool);
        if (app.state.getActiveTool().isAoeTool()) {
            app.state.setSelectedOverlayId(null);
            app.controls.overlayColorPicker.setValue(Color.web(app.overlayEditing.overlayColor));
        }
        if (app.state.getActiveTool() != EditorTool.SELECT) {
            setMeasureMode(null);
        }
        app.fogEditing.roomPreview = null;
        geometryPreviewHover = false;
        if (app.state.getActiveTool() == EditorTool.TEXT || app.state.getActiveTool() == EditorTool.ROOM_LABEL) {
            if (!app.state.getProject().isTextLayerVisible()) {
                app.textEditing.setTextLayerVisible(true);
            }
            app.state.setSelectedTextId(null);
            app.textEditing.loadTextSettingsIntoControls();
        }
        if (app.state.getActiveTool().isWallTool() && !app.renderer.isWallLayerVisible()) {
            app.wallEditing.setWallLayerVisible(true);
        }
        app.fogEditing.fogDragging = false;
        app.fogEditing.fogBeforeSnapshot = null;
        app.overlayEditing.draftOverlay = null;
        app.wallEditing.draftWall = null;
        app.controls.toolButtons.forEach((key, button) -> button.setSelected(key == app.state.getActiveTool()));
        if (pingArmed) {
            setPingArmed(false);
        }
        if (laserToolActive && tool != null && tool != EditorTool.SELECT) {
            setLaserToolActive(false);
        }
        updateToolChip();
        updateCanvasCursor();
        app.status(toolHandler().activationStatus());
    }

    void cancelActiveTool() {
        app.playerViewport.finishPlayerViewportDrag();
        if (app.fogEditing.fogDragging) {
            app.editorHistory.restoreFog(app.fogEditing.fogBeforeSnapshot);
        }
        if (measureDraft != null) {
            cancelMeasureDraft();
            return;
        }
        setPingArmed(false);
        setLaserToolActive(false);
        setMeasureMode(null);
        setActiveTool(EditorTool.SELECT);
    }

    void setMeasureMode(String kind) {
        if (kind == null && measureMode == null) {
            return;
        }
        if (measureMode != null && kind == null || kind != null && !kind.equals(measureMode)) {
            measureDraft = null;
            measureDraftPublished = false;
        }
        measureMode = kind;
        if (kind != null) {
            setPingArmed(false);
            setLaserToolActive(false);
            setActiveTool(EditorTool.SELECT);
            app.status("Measure: drag on the map. Shapes stay until you click their x. Esc leaves the tool.");
        }
        if (app.controls.measureGroup != null) {
            app.controls.measureGroup.getToggles().stream().filter(t -> t.getUserData().equals(kind)).findFirst()
                    .ifPresentOrElse(app.controls.measureGroup::selectToggle, () -> app.controls.measureGroup.selectToggle(null));
        }
        updateToolChip();
        updateCanvasCursor();
    }

    /** Drops an unfinished measurement, also removing it from players if it was already shared. */
    void cancelMeasureDraft() {
        var draft = measureDraft;
        measureDraft = null;
        if (draft != null && measureDraftPublished && app.onlineController != null && app.onlineController.server() != null) {
            app.onlineController.server().dmMeasurement(draft, true);
        }
        measureDraftPublished = false;
        app.renderDm();
    }

    /** Cursor for the current tool, or for what is under the mouse in Select mode. */
    void updateCanvasCursor() {
        if (app.dmCanvas == null) {
            return;
        }
        Cursor cursor;
        if (panningDmCamera || app.lightEditing.draggingLight || app.imageLayers.draggingLayer || app.overlayEditing.draggingOverlay || app.textEditing.draggingText || app.tokenEditing.draggingToken || app.playerViewport.draggingPlayerViewport
                || app.groupSelection.draggingGroup) {
            cursor = Cursor.CLOSED_HAND;
        } else if (app.tokenEditing.rotatingToken) {
            cursor = Cursor.CLOSED_HAND;
        } else if (app.textEditing.resizingTextHandle >= 0) {
            cursor = app.textEditing.textResizeCursor(app.textEditing.resizingTextHandle);
        } else if (app.imageLayers.resizingLayer || app.overlayEditing.resizingOverlay || app.tokenEditing.resizingToken) {
            cursor = Cursor.SE_RESIZE;
        } else if (pingArmed || laserToolActive || measureMode != null || app.state.getActiveTool() != EditorTool.SELECT) {
            cursor = toolCursor();
        } else {
            cursor = hoverInsideCanvas ? selectHoverCursor(hoverWorldX, hoverWorldY) : Cursor.DEFAULT;
        }
        if (app.dmCanvas.getCursor() != cursor) {
            app.dmCanvas.setCursor(cursor);
        }
    }

    Cursor selectHoverCursor(double worldX, double worldY) {
        double zoom = Math.max(0.01, app.state.getProject().getViews().getDmCamera().getZoom());
        if (app.playerViewport.isOnPlayerViewportResetButton(worldX, worldY)) {
            return Cursor.HAND;
        }
        if (app.playerViewport.isOnPlayerViewportTitleBar(worldX, worldY)) {
            return Cursor.MOVE;
        }
        if (app.tokenEditing.onTokenRotationHandle(app.tokenEditing.findToken(app.state.getSelectedTokenId()), worldX, worldY, zoom)) return Cursor.HAND;
        if (app.tokenEditing.onTokenHandle(app.tokenEditing.findToken(app.state.getSelectedTokenId()), worldX, worldY, zoom)) return Cursor.SE_RESIZE;
        if (app.tokenEditing.pickToken(worldX, worldY) != null) return Cursor.OPEN_HAND;
        if (app.renderer.isWallLayerVisible() && app.wallEditing.pickInteractableBadge(worldX, worldY) != null) {
            return Cursor.HAND;
        }
        if (app.lightEditing.pickNearestLight(worldX, worldY, Tuning.LIGHT_PICK_RADIUS.get() / zoom) != null) {
            return Cursor.HAND;
        }
        if (app.renderer.isWallLayerVisible() && app.wallEditing.pickInteractableLine(worldX, worldY) != null) {
            return Cursor.HAND;
        }
        if (app.state.getProject().isTextLayerVisible()) {
            DmProject.TextBox selectedText = app.textEditing.findTextBox(app.state.getSelectedTextId());
            int handle = selectedText == null ? -1 : app.textEditing.pickTextHandle(selectedText, worldX, worldY, zoom);
            if (handle >= 0) {
                return app.textEditing.textResizeCursor(handle);
            }
            if (app.textEditing.pickTextBox(worldX, worldY) != null) {
                return Cursor.OPEN_HAND;
            }
        }
        if (app.overlayEditing.isOnOverlayHandle(app.overlayEditing.findOverlay(app.state.getSelectedOverlayId()), worldX, worldY, zoom)) {
            return Cursor.SE_RESIZE;
        }
        if (app.overlayEditing.pickOverlay(worldX, worldY, zoom) != null) {
            return Cursor.OPEN_HAND;
        }
        DmProject.ImageLayer layer = app.imageLayers.isImageLayerLocked() ? null : app.imageLayers.pickTopmostLayer(worldX, worldY);
        if (layer != null
                && EditorMath.distance(worldX, worldY, layer.getX() + layer.getWidth(), layer.getY() + layer.getHeight()) < Tuning.LAYER_HANDLE_RADIUS.get() / zoom) {
            return Cursor.SE_RESIZE;
        }
        return layer != null ? Cursor.OPEN_HAND : Cursor.DEFAULT;
    }

    void updateHover(double screenX, double screenY) {
        CanvasMapRenderer.WorldPoint world = app.renderer.screenToWorld(
                screenX, screenY, app.dmCanvas.getWidth(), app.dmCanvas.getHeight(), app.state.getProject().getViews().getDmCamera());
        hoverInsideCanvas = true;
        geometryPreviewHover = screenX >= 0 && screenY >= 0
                && screenX < app.dmCanvas.getWidth() && screenY < app.dmCanvas.getHeight();
        hoverWorldX = world.x();
        hoverWorldY = world.y();
    }

    Label createBrushSizeLabel() {
        brushSizeLabel = new Label();
        brushSizeLabel.setManaged(false);
        brushSizeLabel.setMouseTransparent(true);
        brushSizeLabel.setVisible(false);
        brushSizeLabel.setStyle("-fx-background-color: rgba(0,0,0,0.75); -fx-text-fill: white; "
                + "-fx-padding: 4 8; -fx-background-radius: 4;");
        brushSizeLabelTimeout.setOnFinished(event -> brushSizeLabel.setVisible(false));
        return brushSizeLabel;
    }

    void hideBrushSizeLabel() {
        brushSizeLabelTimeout.stop();
        if (brushSizeLabel != null) {
            brushSizeLabel.setVisible(false);
        }
    }

    void showSizeLabel(String text, double x, double y) {
        brushSizeLabel.setText(text);
        brushSizeLabel.setVisible(true);
        brushLabelCursorX = x;
        brushLabelCursorY = y;
        positionBrushSizeLabel();
        brushSizeLabelTimeout.playFromStart();
    }

    void positionBrushSizeLabel() {
        if (brushSizeLabel == null || !brushSizeLabel.isVisible()) {
            return;
        }
        double width = Math.min(brushSizeLabel.prefWidth(-1), app.dmCanvas.getWidth());
        double height = Math.min(brushSizeLabel.prefHeight(width), app.dmCanvas.getHeight());
        brushSizeLabel.resize(width, height);
        brushSizeLabel.relocate(EditorMath.clamp(brushLabelCursorX + 16, 0, app.dmCanvas.getWidth() - width),
                EditorMath.clamp(brushLabelCursorY + 20, 0, app.dmCanvas.getHeight() - height));
    }

    void drawSizeLabel(GraphicsContext gc, String text, double cx, double cy) {
        Text measure = new Text(text);
        measure.setFont(Font.font("System", FontWeight.BOLD, 16));
        double tw = measure.getLayoutBounds().getWidth();
        double th = measure.getLayoutBounds().getHeight();
        gc.setFill(Color.web("#000000", 0.65));
        gc.fillRoundRect(cx - tw / 2 - 8, cy - th / 2 - 4, tw + 16, th + 8, 8, 8);
        gc.setFont(measure.getFont());
        gc.setFill(Color.WHITE);
        gc.setTextAlign(TextAlignment.CENTER);
        gc.setTextBaseline(VPos.CENTER);
        gc.fillText(text, cx, cy);
        gc.setTextAlign(TextAlignment.LEFT);
        gc.setTextBaseline(VPos.BASELINE);
    }

    static String formatTiles(double tiles) {
        double rounded = Math.round(tiles * 10.0) / 10.0;
        return rounded == Math.floor(rounded) ? String.valueOf((long) rounded) : String.valueOf(rounded);
    }

    void addPing(double worldX, double worldY) {
        if (app.remoteWorkspace.remoteWorkspaceReplica != null && (app.remotePlayerLink == null || !app.remotePlayerLink.ping(
                app.remoteWorkspace.remoteDisplayedContext, worldX, worldY, Tuning.PING_DURATION_MS.get()))) {
            app.status("The player ping was not sent; wait for the host connection.");
            return;
        }
        if (app.remotePlayerHost != null && app.remoteWorkspace.remoteWorkspaceHost.ready()) {
            app.remotePlayerHost.ping(new RemotePlayerSession.Point(worldX, worldY), Tuning.PING_DURATION_MS.get());
        }
        if (app.state.getProject().getActivePings().size() >= 256) app.state.getProject().getActivePings().removeFirst();
        app.state.getProject().getActivePings().add(DmProject.PingEvent.builder()
                .x(worldX)
                .y(worldY)
                .createdAtMillis(System.currentTimeMillis())
                .durationMillis(Tuning.PING_DURATION_MS.get())
                .build());
    }

    void setLaserToolActive(boolean active) {
        if (active) {
            setPingArmed(false);
            setMeasureMode(null);
            setActiveTool(EditorTool.SELECT);
        }
        laserToolActive = active;
        if (app.controls.laserToggle != null && app.controls.laserToggle.isSelected() != active) {
            app.controls.laserToggle.setSelected(active);
        }
        if (active) {
            app.status("Laser pointer: move the mouse to point at the map.");
            if (hoverInsideCanvas) {
                app.playerWindow.addLaserPoint(hoverWorldX, hoverWorldY);
            }
        } else {
            app.playerWindow.laserTrail.clear();
        }
        updateToolChip();
        updateCanvasCursor();
    }

    void setPingArmed(boolean armed) {
        if (armed && app.state.getActiveTool() == EditorTool.WALL_DRAW) {
            app.wallEditing.draftWall = null;
        }
        if (armed && laserToolActive) {
            setLaserToolActive(false);
        }
        if (armed) {
            setMeasureMode(null);
        }
        pingArmed = armed;
        if (app.controls.pingToggle != null && app.controls.pingToggle.isSelected() != armed) {
            app.controls.pingToggle.setSelected(armed);
        }
        if (armed) {
            app.status("Ping mode: click the map to ping players.");
        }
        updateToolChip();
        updateCanvasCursor();
    }

    HBox createToolChip() {
        toolChipIcon = new FontIcon(MaterialDesignC.CURSOR_DEFAULT);
        toolChipLabel = new Label();
        toolChipLabel.getStyleClass().add("tool-chip-label");
        Label hint = new Label("Esc or right-click to exit");
        hint.getStyleClass().add("tool-chip-hint");
        toolChip = new HBox(toolChipIcon, toolChipLabel, hint);
        toolChip.getStyleClass().add("tool-chip");
        toolChip.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        toolChip.setMouseTransparent(true);
        toolChip.setVisible(false);
        return toolChip;
    }

    void updateToolChip() {
        if (toolChip == null) {
            return;
        }
        if (laserToolActive) {
            toolChipIcon.setIconCode(MaterialDesignL.LASER_POINTER);
            toolChipLabel.setText("Laser pointer");
            toolChip.setVisible(true);
        } else if (pingArmed) {
            toolChipIcon.setIconCode(MaterialDesignC.CROSSHAIRS_GPS);
            toolChipLabel.setText("Ping — click the map");
            toolChip.setVisible(true);
        } else if (measureMode != null) {
            toolChipIcon.setIconCode(MaterialDesignR.RULER);
            toolChipLabel.setText("Measure — drag on the map");
            toolChip.setVisible(true);
        } else if (app.state.getActiveTool() != EditorTool.SELECT) {
            toolChipIcon.setIconCode(app.state.getActiveTool().icon());
            toolChipLabel.setText(app.state.getActiveTool().label());
            toolChip.setVisible(true);
        } else {
            toolChip.setVisible(false);
        }
    }

    boolean interactionInProgress() {
        return app.tokenEditing.draggingToken || app.tokenEditing.resizingToken || app.tokenEditing.rotatingToken || app.imageLayers.draggingLayer || app.imageLayers.resizingLayer || app.lightEditing.draggingLight || app.fogEditing.fogDragging || app.overlayEditing.draggingOverlay || app.overlayEditing.resizingOverlay
                || app.textEditing.draggingText || app.textEditing.resizingTextHandle >= 0 || app.textEditing.draftText != null
                || app.playerViewport.draggingPlayerViewport || panningDmCamera
                || (app.wallEditing.draftWall != null && (app.state.getActiveTool() != EditorTool.WALL_DRAW || canvasMouseDown))
                || app.overlayEditing.draftOverlay != null;
    }

    void mapHoverChanged(String previousPortal) {
        if (!Objects.equals(previousPortal, app.wallEditing.hoveredInteractableId())) {
            app.dmHoverPending = true;
        }
        if (hoverInsideCanvas && (app.state.getActiveTool() != EditorTool.SELECT || pingArmed || laserToolActive)) {
            app.lastInputNanos = System.nanoTime();
        }
    }
}
