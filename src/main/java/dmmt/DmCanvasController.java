package dmmt;

import dmmt.app.editor.EditorTool;
import dmmt.model.DmProject;
import dmmt.model.FogMask;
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
import javafx.scene.input.Dragboard;
import javafx.scene.input.MouseButton;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.util.Duration;
import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Mouse, keyboard, scroll and drag-and-drop input on the DM map, and the active editor tool: what a press, drag,
 * release or wheel turn does with each tool, the tool chip and cursor, hover state, brush size labels, pings,
 * the laser pointer and measuring.
 * <p>Runs on the JavaFX application thread. Edits made here are recorded through the editor history.
 */
final class DmCanvasController {
    private final DungeonMasterMapToolApplication app;
    boolean canvasMouseDown;
    boolean draggingLayer;
    boolean resizingLayer;
    boolean draggingLight;
    boolean panningDmCamera;
    boolean pingArmed;
    boolean laserToolActive;
    double dragOffsetX;
    double dragOffsetY;
    double lastMouseX;
    double lastMouseY;
    double startCameraX;
    double startCameraY;
    double startLightX;
    double startLightY;
    double startLayerX;
    double startLayerY;
    double startLayerWidth;
    double startLayerHeight;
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
    FogMask.Snapshot lightDragFogBefore;
    FogMask.Snapshot tokenDragFogBefore;
    String measureMode;
    dmmt.online.OnlineMeasurement measureDraft;
    boolean measureDraftPublished;
    long measureLastSend;
    String colorCampaignId;
    dmmt.online.OnlineMeasurement measurementDrag;
    double measurementStartX;
    double measurementStartY;
    String measurementMapKey;

    DmCanvasController(DungeonMasterMapToolApplication app) {
        this.app = app;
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
        app.dmCanvas.addEventFilter(javafx.scene.input.MouseEvent.ANY, event ->
                app.fogEditing.roomHidePreview = event.isShiftDown());
        app.dmCanvas.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, event -> {
            app.groupSelection.finishNudge();
            canvasMouseDown = true;
        });
        app.dmCanvas.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_RELEASED, event ->
                canvasMouseDown = event.isPrimaryButtonDown() || event.isSecondaryButtonDown() || event.isMiddleButtonDown());
        app.dmCanvas.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, event -> {
            if (measureMode == null || app.state.getProject() == null || app.onlineController == null || app.onlineController.server() == null
                    || event.getButton() != javafx.scene.input.MouseButton.PRIMARY) return;
            if (!app.onlineController.server().isPublished(app.onlineController.mapKey())) {
                app.status("Go to a map online players are on before using online measurements.");
                event.consume();
                return;
            }
            app.dmCanvas.requestFocus();
            var camera = app.state.getProject().getViews().getDmCamera();
            var point = app.renderer.screenToWorld(event.getX(), event.getY(), app.dmCanvas.getWidth(), app.dmCanvas.getHeight(), camera);
            var deleteHit = dmmt.ui.OnlineMeasurementOverlay.pickDelete(app.onlineController.server().measurements(),
                    point.x(), point.y(), camera.getZoom());
            if (deleteHit != null) {
                app.onlineController.server().dmMeasurement(deleteHit, true);
            } else {
                measureDraft = new dmmt.online.OnlineMeasurement("dm-" + java.util.UUID.randomUUID(), "dm", measureMode,
                        point.x(), point.y(), point.x(), point.y(), OverlayEditing.toHex(app.controls.measureColorPicker.getValue()));
                measureDraftPublished = false;
                measureLastSend = 0;
                measurementMapKey = app.onlineController.mapKey();
            }
            event.consume();
            app.renderDm();
        });
        app.dmCanvas.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_DRAGGED, event -> {
            if (measureDraft == null) return;
            event.consume();
            if (app.onlineController == null || app.onlineController.server() == null
                    || !java.util.Objects.equals(measurementMapKey, app.onlineController.mapKey())) {
                cancelMeasureDraft();
                return;
            }
            var point = app.renderer.screenToWorld(event.getX(), event.getY(), app.dmCanvas.getWidth(), app.dmCanvas.getHeight(),
                    app.state.getProject().getViews().getDmCamera());
            measureDraft = new dmmt.online.OnlineMeasurement(measureDraft.id(), "dm", measureDraft.kind(),
                    measureDraft.x1(), measureDraft.y1(), point.x(), point.y(), measureDraft.color());
            long now = System.currentTimeMillis();
            if (now - measureLastSend >= 100) {
                measureLastSend = now;
                measureDraftPublished = app.onlineController.server().dmMeasurementUpsert(measureDraft);
            }
            app.renderDm();
        });
        app.dmCanvas.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_RELEASED, event -> {
            if (measureDraft == null || event.getButton() != javafx.scene.input.MouseButton.PRIMARY) return;
            event.consume();
            var draft = measureDraft;
            measureDraft = null;
            if (app.onlineController != null && app.onlineController.server() != null
                    && java.util.Objects.equals(measurementMapKey, app.onlineController.mapKey())
                    && !app.onlineController.server().dmMeasurementUpsert(draft)) {
                app.status("Measurement limit reached; delete old measurements.");
            }
            app.renderDm();
        });
        app.dmCanvas.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, event -> {
            if (app.state.getProject() == null || app.state.getActiveTool() != EditorTool.SELECT || measureMode != null || app.onlineController == null
                    || app.onlineController.server() == null
                    || !app.onlineController.server().isPublished(app.onlineController.mapKey())) return;
            var camera = app.state.getProject().getViews().getDmCamera();
            var point = app.renderer.screenToWorld(event.getX(), event.getY(), app.dmCanvas.getWidth(), app.dmCanvas.getHeight(), camera);
            var deleteHit = dmmt.ui.OnlineMeasurementOverlay.pickDelete(app.onlineController.server().measurements(),
                    point.x(), point.y(), camera.getZoom());
            if (deleteHit != null && event.getButton() == javafx.scene.input.MouseButton.PRIMARY) {
                app.onlineController.server().dmMeasurement(deleteHit, true);
                app.state.setSelectedMeasurementId(null);
                event.consume();
                app.renderDm();
                return;
            }
            var hit = dmmt.ui.OnlineMeasurementOverlay.pick(app.onlineController.server().measurements(),
                    point.x(), point.y(), 10 / camera.getZoom());
            app.state.setSelectedMeasurementId(hit == null ? null : hit.id());
            if (hit == null) return;
            app.dmCanvas.requestFocus();
            if (event.getButton() != javafx.scene.input.MouseButton.PRIMARY) return;
            measurementDrag = hit;
            measurementStartX = point.x(); measurementStartY = point.y();
            measurementMapKey = app.onlineController.mapKey();
            event.consume();
            app.renderDm();
        });
        app.dmCanvas.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_DRAGGED, event -> {
            if (measurementDrag == null) return;
            if (app.onlineController != null && app.onlineController.server() != null
                    && java.util.Objects.equals(measurementMapKey, app.onlineController.mapKey())) {
                var point = app.renderer.screenToWorld(event.getX(), event.getY(), app.dmCanvas.getWidth(), app.dmCanvas.getHeight(),
                        app.state.getProject().getViews().getDmCamera());
                app.onlineController.server().dmMeasurement(measurementDrag.translate(point.x() - measurementStartX,
                        point.y() - measurementStartY), false);
                app.renderDm();
            }
            event.consume();
        });
        app.dmCanvas.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_RELEASED, event -> {
            if (measurementDrag != null) {
                measurementDrag = null;
                event.consume();
            }
        });
        app.dmCanvas.setOnDragOver(event -> {
            Dragboard board = event.getDragboard();
            if (board.hasContent(dmmt.ui.TokenBrowser.TOKEN)
                    || board.hasContent(dmmt.ui.OnlinePlayPanel.ACTOR) && app.state.getProject() != null
                    || board.hasFiles() && board.getFiles().stream().anyMatch(app.library::isImageFile)) {
                event.acceptTransferModes(TransferMode.COPY);
            }
            event.consume();
        });

        app.dmCanvas.setOnDragDropped(event -> {
            Dragboard board = event.getDragboard();
            boolean success = false;
            if (board.hasContent(dmmt.ui.OnlinePlayPanel.ACTOR) && app.onlinePanel != null && app.state.getProject() != null) {
                dmmt.online.Campaign campaign = app.onlinePanel.selectedCampaign();
                dmmt.online.Campaign.Actor actor = app.onlinePanel.actorForDrop((String) board.getContent(dmmt.ui.OnlinePlayPanel.ACTOR));
                if (campaign != null && actor != null) {
                    var world = app.renderer.screenToWorld(event.getX(), event.getY(), app.dmCanvas.getWidth(),
                            app.dmCanvas.getHeight(), app.state.getProject().getViews().getDmCamera());
                    app.tokenEditing.placeCampaignActor(campaign, actor, world.x(), world.y());
                    success = true;
                }
            } else if (board.hasContent(dmmt.ui.TokenBrowser.TOKEN)) {
                DmProject.TokenDefinition definition = app.tokenBrowser.resolveDefinition((String) board.getContent(dmmt.ui.TokenBrowser.TOKEN));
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
        });

        app.dmCanvas.setOnScroll(event -> {
            app.groupSelection.finishNudge();
            if (event.isControlDown()) {
                if (event.getDeltaY() != 0 && app.controls.playerZoomSlider != null) {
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
                return;
            }
            if (event.isAltDown()) {
                event.consume();
                if (event.getDeltaY() == 0 || app.fogEditing.fogDragging
                        || app.overlayEditing.draftOverlay != null || pingArmed || app.playerWindow.laserActive || laserToolActive) {
                    return;
                }
                if (app.state.getActiveTool() == EditorTool.SELECT) {
                    if (interactionInProgress() || app.groupSelection.draggingGroup || app.groupSelection.marqueeActive) {
                        return;
                    }
                    java.util.List<String> ids = app.lightEditing.selectedLightIds();
                    if (ids.isEmpty()) {
                        return;
                    }
                    double cell = app.state.getProject().getMap().getGrid().getPixelsPerCell();
                    java.util.List<DmProject.LightSource> before = new java.util.ArrayList<>();
                    java.util.List<DmProject.LightSource> after = new java.util.ArrayList<>();
                    double minRadius = Double.POSITIVE_INFINITY;
                    double maxRadius = Double.NEGATIVE_INFINITY;
                    for (String id : ids) {
                        DmProject.LightSource light = app.lightEditing.findLightById(id);
                        double radius = Math.max(cell, light.getRange() + Math.copySign(cell, event.getDeltaY()));
                        minRadius = Math.min(minRadius, radius);
                        maxRadius = Math.max(maxRadius, radius);
                        if (!app.same(radius, light.getRange())) {
                            before.add(LightEditing.cloneLight(light));
                            DmProject.LightSource changed = LightEditing.cloneLight(light);
                            changed.setRange(radius);
                            after.add(changed);
                        }
                    }
                    if (!after.isEmpty()) {
                        app.editorHistory.executeWithFog("Change light range",
                                () -> after.forEach(app.lightEditing::applyLightState),
                                () -> before.forEach(app.lightEditing::applyLightState));
                        app.status("Change light range.");
                    }
                    updateHover(event.getX(), event.getY());
                    String label = ids.size() == 1
                            ? String.format(Locale.ROOT, "Light radius: %.1f tiles", minRadius / cell)
                            : String.format(Locale.ROOT, "Light radii: %.1f-%.1f tiles (%d lights)",
                                    minRadius / cell, maxRadius / cell, ids.size());
                    showSizeLabel(label, event.getX(), event.getY());
                    app.renderDm();
                    return;
                }
                if (!app.state.getActiveTool().supportsBrushSize()) {
                    return;
                }
                double size = Math.round((app.brushSize.get() + Math.copySign(0.1, event.getDeltaY())) * 1e10) / 1e10;
                app.brushSize.set(app.clamp(size, Math.min(Tuning.BRUSH_MIN.get(), Tuning.BRUSH_MAX.get()),
                        Math.max(Tuning.BRUSH_MIN.get(), Tuning.BRUSH_MAX.get())));
                updateHover(event.getX(), event.getY());
                showSizeLabel(String.format(Locale.ROOT, "Brush: %.1f tiles", app.brushSize.get()),
                        event.getX(), event.getY());
                app.renderDm();
                return;
            }
            DmProject.CameraState camera = app.state.getProject().getViews().getDmCamera();
            DmProject.TokenInstance selectedToken = app.tokenEditing.findToken(app.state.getSelectedTokenId());
            CanvasMapRenderer.WorldPoint wheelPoint = app.renderer.screenToWorld(
                    event.getX(), event.getY(), app.dmCanvas.getWidth(), app.dmCanvas.getHeight(), camera);
            if (!event.isShiftDown() && app.state.getActiveTool() == EditorTool.SELECT && app.state.getGroupKeys().isEmpty()
                    && !pingArmed && !app.playerWindow.laserActive && !laserToolActive && selectedToken != null
                    && dmmt.render.TokenGeometry.contains(app.state.getProject(), selectedToken, wheelPoint.x(), wheelPoint.y())) {
                event.consume();
                if (event.getDeltaY() != 0 && !interactionInProgress() && !app.groupSelection.draggingGroup && !app.groupSelection.marqueeActive) {
                    app.tokenEditing.changeToken(selectedToken.getId(), "Rotate token",
                            token -> token.setRotationDeg(dmmt.render.TokenGeometry.normalizeDegrees(
                                    token.getRotationDeg() + event.getDeltaY() / 4.0)));
                    app.renderDm();
                }
                return;
            }
            double wheel = Tuning.DM_ZOOM_WHEEL_FACTOR.get();
            double factor = event.getDeltaY() > 0 ? wheel : 1 / wheel;
            double newZoom = app.clamp(camera.getZoom() * factor, Math.min(Tuning.DM_ZOOM_MIN.get(), Tuning.DM_ZOOM_MAX.get()),
                    Math.max(Tuning.DM_ZOOM_MIN.get(), Tuning.DM_ZOOM_MAX.get()));
            CanvasMapRenderer.WorldPoint before = app.renderer.screenToWorld(
                    event.getX(), event.getY(), app.dmCanvas.getWidth(), app.dmCanvas.getHeight(), camera);
            camera.setZoom(newZoom);
            CanvasMapRenderer.WorldPoint after = app.renderer.screenToWorld(
                    event.getX(), event.getY(), app.dmCanvas.getWidth(), app.dmCanvas.getHeight(), camera);
            camera.setX(camera.getX() + (before.x() - after.x()));
            camera.setY(camera.getY() + (before.y() - after.y()));
            if (app.state.getActiveTool() == EditorTool.WALL_DRAW) {
                updateHover(event.getX(), event.getY());
            }
        });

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
        app.dmCanvas.addEventHandler(javafx.scene.input.MouseEvent.MOUSE_PRESSED, event -> {
            // Take keyboard focus away from the map tree so Delete/F2 act on the canvas selection.
            app.dmCanvas.requestFocus();
            Platform.runLater(this::updateCanvasCursor);
        });
        app.dmCanvas.addEventHandler(javafx.scene.input.MouseEvent.MOUSE_RELEASED, event -> Platform.runLater(this::updateCanvasCursor));

        app.dmCanvas.setOnMousePressed(event -> {
            if (app.onlinePanel != null) app.onlinePanel.partyDock().closeUnlessPinned();
            hideBrushSizeLabel();
            app.textEditing.commitTextEdit();
            lastMouseX = event.getX();
            lastMouseY = event.getY();
            DmProject.CameraState camera = app.state.getProject().getViews().getDmCamera();
            CanvasMapRenderer.WorldPoint world = app.renderer.screenToWorld(
                    event.getX(), event.getY(), app.dmCanvas.getWidth(), app.dmCanvas.getHeight(), camera);

            if (event.getButton() == MouseButton.SECONDARY) {
                app.playerViewport.finishPlayerViewportDrag();
                rightClickCancelCandidate = pingArmed || laserToolActive || measureMode != null || app.state.getActiveTool() != EditorTool.SELECT;
                rightPressScreenX = event.getX();
                rightPressScreenY = event.getY();
                DmProject.TokenInstance token = rightClickCancelCandidate ? null : app.tokenEditing.pickToken(world.x(), world.y());
                if (token != null) {
                    app.groupSelection.clearGroup();
                    app.groupSelection.clearSingleSelection();
                    app.state.setSelectedTokenId(token.getId());
                    app.tokenEditing.showTokenContextMenu(token, event.getScreenX(), event.getScreenY());
                    return;
                }
                DmProject.Interactable portal = rightClickCancelCandidate ? null : app.wallEditing.pickInteractableForClick(world.x(), world.y());
                if (portal != null) {
                    app.wallEditing.showInteractableContextMenu(portal, event.getScreenX(), event.getScreenY());
                    return;
                }
                DmProject.LightSource light = rightClickCancelCandidate ? null : app.lightEditing.pickNearestLight(world.x(), world.y(), Tuning.LIGHT_PICK_RADIUS.get() / Math.max(0.01, camera.getZoom()));
                if (light != null) {
                    app.state.setSelectedTokenId(null);
                    app.state.setSelectedLight(light);
                    app.state.setSelectedLayer(null);
                    app.lightEditing.showLightContextMenu(light, event.getScreenX(), event.getScreenY());
                    return;
                }
                DmProject.TextBox textBox = rightClickCancelCandidate ? null : app.textEditing.pickTextBox(world.x(), world.y());
                if (textBox != null) {
                    app.state.setSelectedTokenId(null);
                    app.state.setSelectedTextId(textBox.getId());
                    app.state.setSelectedOverlayId(null);
                    app.state.setSelectedLayer(null);
                    app.state.setSelectedLight(null);
                    app.textEditing.syncTextControls(textBox);
                    app.textEditing.showTextContextMenu(textBox, event.getScreenX(), event.getScreenY());
                    return;
                }
                DmProject.OverlayShape shape = rightClickCancelCandidate ? null : app.overlayEditing.pickOverlay(world.x(), world.y(), camera.getZoom());
                if (shape != null) {
                    app.state.setSelectedTokenId(null);
                    app.state.setSelectedOverlayId(shape.getId());
                    app.state.setSelectedLayer(null);
                    app.state.setSelectedLight(null);
                    app.overlayEditing.syncOverlayControls(shape);
                    app.overlayEditing.showOverlayContextMenu(shape, event.getScreenX(), event.getScreenY());
                    return;
                }
                panningDmCamera = true;
                startCameraX = camera.getX();
                startCameraY = camera.getY();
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

            if (app.state.getActiveTool().isLightPlaceTool()) {
                LightEditing.LightPreset preset = LightEditing.LightPreset.forTool(app.state.getActiveTool());
                app.lightEditing.addLightAt(world.x(), world.y(), preset);
                setActiveTool(EditorTool.SELECT);
                String name = app.state.getActiveTool() == EditorTool.LIGHT_ADD ? "torch" : app.state.getActiveTool().label().toLowerCase(Locale.ROOT);
                app.status("Added " + name + ". Drag it to move; right-click for range, flicker, color and fog reveal.");
                return;
            }

            if (app.state.getActiveTool() == EditorTool.REVEAL_ROOM) {
                app.fogEditing.revealRoomAt(world.x(), world.y(), !event.isShiftDown());
                return;
            }
            if (app.state.getActiveTool() == EditorTool.ROOM_LABEL) {
                app.textEditing.placeRoomLabel(world.x(), world.y());
                return;
            }

            if (app.state.getActiveTool().isFogTool()) {
                if (!app.state.getProject().getFog().isEnabled()) {
                    app.status("Fog is off. Turn fog on to edit it.");
                    return;
                }
                FogMask mask = app.state.getProject().getFog().getMask();
                if (mask == null) {
                    return;
                }
                app.fogEditing.fogDragging = true;
                app.fogEditing.fogDragStartWorldX = world.x();
                app.fogEditing.fogDragStartWorldY = world.y();
                app.fogEditing.fogLastWorldX = world.x();
                app.fogEditing.fogLastWorldY = world.y();
                app.fogEditing.fogCurrentWorldX = world.x();
                app.fogEditing.fogCurrentWorldY = world.y();
                app.fogEditing.fogBeforeSnapshot = mask.snapshot();
                if (!app.state.getActiveTool().rect()) {
                    mask.applyCircle(world.x(), world.y(), app.fogEditing.brushRadiusWorld(), app.state.getActiveTool().reveal());
                }
                return;
            }

            if (app.state.getActiveTool().isAoeTool()) {
                app.overlayEditing.beginOverlayDraw(world.x(), world.y());
                return;
            }

            if (app.state.getActiveTool() == EditorTool.TEXT) {
                app.textEditing.pressWithTextTool(world.x(), world.y());
                return;
            }

            if (app.state.getActiveTool() == EditorTool.WALL_DRAW) {
                updateHover(event.getX(), event.getY());
                app.wallEditing.placeWallPoint(world.x(), world.y(), event.isShiftDown());
                return;
            }

            if (app.state.getActiveTool().isSegmentDrawTool()) {
                app.wallEditing.pressedPortalSuggestion = event.isShiftDown() ? null
                        : app.wallEditing.suggestPortalOnWall(world.x(), world.y(), camera.getZoom());
                double[] p = app.wallEditing.snapWallPoint(world.x(), world.y(), event.isShiftDown());
                app.wallEditing.draftWall = DmProject.WallSegment.builder().x1(p[0]).y1(p[1]).x2(p[0]).y2(p[1]).build();
                return;
            }

            if (app.state.getActiveTool() == EditorTool.WALL_ERASE) {
                app.wallEditing.eraseWallAt(world.x(), world.y(), camera.getZoom());
                return;
            }

            // The viewport grab bar sits on top of everything else, like a window title bar.
            if (app.playerViewport.isOnPlayerViewportResetButton(world.x(), world.y())) {
                app.playerViewport.resetPlayerZoom();
                return;
            }
            if (app.playerViewport.isOnPlayerViewportTitleBar(world.x(), world.y())) {
                CanvasMapRenderer.WorldRect playerRect = app.playerViewport.getPlayerViewportRect();
                app.playerViewport.draggingPlayerViewport = true;
                app.playerViewport.viewportDragSceneX = event.getSceneX();
                app.playerViewport.viewportDragSceneY = event.getSceneY();
                app.playerViewport.viewportScrollNanos = 0;
                app.playerViewport.showViewportTitleTooltip(false);
                app.playerViewport.viewportDragOffsetX = world.x() - playerRect.x();
                app.playerViewport.viewportDragOffsetY = world.y() - playerRect.y();
                app.playerViewport.startPlayerCameraX = app.state.getProject().getViews().getPlayerCamera().getX();
                app.playerViewport.startPlayerCameraY = app.state.getProject().getViews().getPlayerCamera().getY();
                return;
            }

            DmProject.Interactable door = app.wallEditing.pickInteractableForClick(world.x(), world.y());
            if (door != null) {
                // Debounce only mouse switch chatter (a few ms); real human double-clicks toggle twice.
                long nowNanos = System.nanoTime();
                boolean chatter = door.getId() != null && door.getId().equals(app.wallEditing.lastDoorToggleId)
                        && nowNanos - app.wallEditing.lastDoorToggleNanos < (Tuning.DOOR_DEBOUNCE_MS.get() * 1_000_000L);
                if (!chatter) {
                    app.wallEditing.toggleInteractable(door);
                    app.wallEditing.lastDoorToggleId = door.getId();
                    app.wallEditing.lastDoorToggleNanos = nowNanos;
                }
                return;
            }

            if (app.groupSelection.pressGroupSelection(world.x(), world.y(), camera.getZoom(), event.isControlDown())) {
                return;
            }

            DmProject.TokenInstance tokenHandle = app.tokenEditing.findToken(app.state.getSelectedTokenId());
            boolean handle = app.tokenEditing.onTokenHandle(tokenHandle, world.x(), world.y(), camera.getZoom());
            boolean rotationHandle = app.tokenEditing.onTokenRotationHandle(tokenHandle, world.x(), world.y(), camera.getZoom());
            DmProject.TokenInstance token = handle || rotationHandle ? tokenHandle : app.tokenEditing.pickToken(world.x(), world.y());
            if (token != null) {
                if (app.state.getActiveTool() == EditorTool.SELECT && !handle && !rotationHandle
                        && event.getClickCount() == 2 && app.tokenEditing.isAdversary(token)) {
                    app.groupSelection.clearSingleSelection();
                    app.state.setSelectedTokenId(token.getId());
                    app.tokenEditing.openAdversaryStatblock(token.getId());
                    event.consume();
                    return;
                }
                if (app.state.getActiveTool() == EditorTool.SELECT && !handle && !rotationHandle
                        && event.getClickCount() == 2 && token.getActorId() != null) {
                    var campaign = app.onlineController == null ? null : app.onlineController.campaign();
                    if (campaign != null && campaign.getId().equals(token.getCampaignId())) {
                        var actor = campaign.actor(token.getActorId());
                        if (actor != null && campaign.player(actor.getOwnerId()) != null) {
                            app.groupSelection.clearSingleSelection();
                            app.state.setSelectedTokenId(token.getId());
                            app.onlinePlay.openCharacterSheet(campaign, actor);
                            event.consume();
                            return;
                        }
                    }
                }
                app.groupSelection.clearSingleSelection();
                app.state.setSelectedTokenId(token.getId());
                app.tokenEditing.tokenDragBefore = TokenEditing.cloneToken(token);
                tokenDragFogBefore = token.getLight() == null && token.getEquipmentLight() == null ? null : app.editorHistory.snapshotFog();
                app.tokenEditing.tokenPressX = world.x();
                app.tokenEditing.tokenPressY = world.y();
                app.tokenEditing.draggingToken = !handle && !rotationHandle;
                app.tokenEditing.resizingToken = handle;
                app.tokenEditing.rotatingToken = rotationHandle;
                return;
            }
            app.state.setSelectedTokenId(null);

            app.state.setSelectedLight(app.lightEditing.pickNearestLight(world.x(), world.y(), Tuning.LIGHT_PICK_RADIUS.get() / Math.max(0.01, camera.getZoom())));
            if (app.state.getSelectedLight() != null) {
                draggingLight = true;
                dragOffsetX = world.x() - app.state.getSelectedLight().getX();
                dragOffsetY = world.y() - app.state.getSelectedLight().getY();
                startLightX = app.state.getSelectedLight().getX();
                startLightY = app.state.getSelectedLight().getY();
                lightDragFogBefore = app.editorHistory.snapshotFog();
                app.state.setSelectedLayer(null);
                app.state.setSelectedOverlayId(null);
                app.state.setSelectedTextId(null);
                return;
            }

            if (app.textEditing.pressTextWithSelectTool(world.x(), world.y(), camera.getZoom(), event.getClickCount())) {
                return;
            }
            app.state.setSelectedTextId(null);

            DmProject.OverlayShape handleOverlay = app.overlayEditing.findOverlay(app.state.getSelectedOverlayId());
            if (app.overlayEditing.isOnOverlayHandle(handleOverlay, world.x(), world.y(), camera.getZoom())) {
                app.state.setSelectedLayer(null);
                app.state.setSelectedLight(null);
                app.overlayEditing.resizingOverlay = true;
                app.overlayEditing.overlayDragBefore = app.overlayEditing.cloneOverlay(handleOverlay);
                return;
            }

            DmProject.OverlayShape hitOverlay = app.overlayEditing.pickOverlay(world.x(), world.y(), camera.getZoom());
            if (hitOverlay != null) {
                app.state.setSelectedOverlayId(hitOverlay.getId());
                app.state.setSelectedLayer(null);
                app.state.setSelectedLight(null);
                app.overlayEditing.draggingOverlay = true;
                app.overlayEditing.overlayDragBefore = app.overlayEditing.cloneOverlay(hitOverlay);
                app.overlayEditing.overlayLastX = world.x();
                app.overlayEditing.overlayLastY = world.y();
                app.overlayEditing.syncOverlayControls(hitOverlay);
                return;
            }
            app.state.setSelectedOverlayId(null);

            app.state.setSelectedLayer(app.isImageLayerLocked() ? null : pickTopmostLayer(world.x(), world.y()));
            if (app.state.getSelectedLayer() == null) {
                return;
            }
            app.state.setSelectedLight(null);
            startLayerX = app.state.getSelectedLayer().getX();
            startLayerY = app.state.getSelectedLayer().getY();
            startLayerWidth = app.state.getSelectedLayer().getWidth();
            startLayerHeight = app.state.getSelectedLayer().getHeight();

            double handleX = app.state.getSelectedLayer().getX() + app.state.getSelectedLayer().getWidth();
            double handleY = app.state.getSelectedLayer().getY() + app.state.getSelectedLayer().getHeight();
            double handleDistance = app.distance(world.x(), world.y(), handleX, handleY);
            if (handleDistance < Tuning.LAYER_HANDLE_RADIUS.get() / Math.max(0.01, camera.getZoom())) {
                resizingLayer = true;
            } else {
                draggingLayer = true;
                dragOffsetX = world.x() - app.state.getSelectedLayer().getX();
                dragOffsetY = world.y() - app.state.getSelectedLayer().getY();
            }
        });

        app.dmCanvas.setOnMouseDragged(event -> {
            if (app.playerViewport.draggingPlayerViewport) {
                if (!event.isPrimaryButtonDown()) {
                    app.playerViewport.finishPlayerViewportDrag();
                    return;
                }
                app.playerViewport.viewportDragSceneX = event.getSceneX();
                app.playerViewport.viewportDragSceneY = event.getSceneY();
                if (app.playerViewport.playerViewportScrollVelocity().magnitude() == 0) {
                    app.playerViewport.viewportScrollNanos = 0;
                }
                app.playerViewport.movePlayerViewportToCursor(event.getX(), event.getY());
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

            if (app.groupSelection.marqueeActive) {
                app.groupSelection.marqueeCurrentX = world.x();
                app.groupSelection.marqueeCurrentY = world.y();
                return;
            }

            if (app.groupSelection.draggingGroup) {
                if (app.state.getGroupKeys().stream().anyMatch(k -> k.startsWith("token:"))) {
                    double[] anchor = app.groupSelection.groupStartPositions.entrySet().stream()
                            .filter(entry -> entry.getKey().startsWith("token:")).findFirst().orElseThrow().getValue();
                    double dx = app.tokenEditing.snapToken(anchor[0] + world.x() - app.groupSelection.groupPressX, event.isShiftDown()) - anchor[0];
                    double dy = app.tokenEditing.snapToken(anchor[1] + world.y() - app.groupSelection.groupPressY, event.isShiftDown()) - anchor[1];
                    app.groupSelection.groupStartPositions.forEach((key, position) -> app.groupSelection.moveGroupItemTo(key, position[0] + dx, position[1] + dy));
                } else {
                    app.groupSelection.moveGroupBy(world.x() - app.groupSelection.groupLastX, world.y() - app.groupSelection.groupLastY);
                    app.groupSelection.groupLastX = world.x();
                    app.groupSelection.groupLastY = world.y();
                }
                return;
            }

            if (app.tokenEditing.draggingToken || app.tokenEditing.resizingToken || app.tokenEditing.rotatingToken) {
                DmProject.TokenInstance moving = app.tokenEditing.findToken(app.state.getSelectedTokenId());
                if (moving != null && app.tokenEditing.tokenDragBefore != null) {
                    if (app.tokenEditing.draggingToken) {
                        moving.setX(app.tokenEditing.snapToken(app.tokenEditing.tokenDragBefore.getX() + world.x() - app.tokenEditing.tokenPressX, event.isShiftDown()));
                        moving.setY(app.tokenEditing.snapToken(app.tokenEditing.tokenDragBefore.getY() + world.y() - app.tokenEditing.tokenPressY, event.isShiftDown()));
                    } else if (app.tokenEditing.rotatingToken) {
                        double angle = Math.atan2(world.y() - moving.getY(), world.x() - moving.getX());
                        double start = Math.atan2(app.tokenEditing.tokenPressY - moving.getY(), app.tokenEditing.tokenPressX - moving.getX());
                        if (app.distance(world.x(), world.y(), moving.getX(), moving.getY()) > 0.001) {
                            moving.setRotationDeg(dmmt.render.TokenGeometry.normalizeDegrees(
                                    app.tokenEditing.tokenDragBefore.getRotationDeg() + Math.toDegrees(angle - start)));
                        }
                    } else {
                        var local = dmmt.render.TokenGeometry.toLocal(moving, world.x(), world.y());
                        double radius = Math.max(Math.abs(local.getX()), Math.abs(local.getY()));
                        moving.setSizeTiles(Math.max(.5, Math.round(radius * 4 / app.state.getProject().getMap().getGrid().getPixelsPerCell()) / 2.0));
                    }
                }
                return;
            }

            if (app.fogEditing.fogDragging) {
                FogMask mask = app.state.getProject().getFog().getMask();
                app.fogEditing.fogCurrentWorldX = world.x();
                app.fogEditing.fogCurrentWorldY = world.y();
                if (mask != null && !app.state.getActiveTool().rect()) {
                    app.fogEditing.paintBrushSegment(mask, app.fogEditing.fogLastWorldX, app.fogEditing.fogLastWorldY, world.x(), world.y());
                }
                app.fogEditing.fogLastWorldX = world.x();
                app.fogEditing.fogLastWorldY = world.y();
                return;
            }

            if (app.overlayEditing.draftOverlay != null) {
                app.overlayEditing.updateOverlayDraw(world.x(), world.y());
                return;
            }

            if (app.wallEditing.draftWall != null) {
                if (app.state.getActiveTool() == EditorTool.WALL_DRAW) {
                    return;
                }
                double[] p = app.wallEditing.snapWallPoint(world.x(), world.y(), event.isShiftDown());
                app.wallEditing.draftWall.setX2(p[0]);
                app.wallEditing.draftWall.setY2(p[1]);
                return;
            }

            if (app.textEditing.draftText != null) {
                app.textEditing.updateTextDraft(world.x(), world.y());
                return;
            }

            if (app.textEditing.draggingText) {
                DmProject.TextBox moving = app.textEditing.findTextBox(app.state.getSelectedTextId());
                if (moving != null) {
                    if (!app.same(world.x(), app.textEditing.textLastX) || !app.same(world.y(), app.textEditing.textLastY)) {
                        moving.setRoomLabelAnchored(false);
                    }
                    moving.setX(moving.getX() + world.x() - app.textEditing.textLastX);
                    moving.setY(moving.getY() + world.y() - app.textEditing.textLastY);
                }
                app.textEditing.textLastX = world.x();
                app.textEditing.textLastY = world.y();
                return;
            }

            if (app.textEditing.resizingTextHandle >= 0) {
                DmProject.TextBox resizing = app.textEditing.findTextBox(app.state.getSelectedTextId());
                if (resizing != null && app.textEditing.textDragBefore != null) {
                    app.textEditing.resizeText(resizing, app.textEditing.textDragBefore, app.textEditing.resizingTextHandle, world.x(), world.y());
                }
                return;
            }

            if (app.overlayEditing.draggingOverlay) {
                DmProject.OverlayShape moving = app.overlayEditing.findOverlay(app.state.getSelectedOverlayId());
                if (moving != null) {
                    app.overlayEditing.translateOverlay(moving, world.x() - app.overlayEditing.overlayLastX, world.y() - app.overlayEditing.overlayLastY);
                }
                app.overlayEditing.overlayLastX = world.x();
                app.overlayEditing.overlayLastY = world.y();
                return;
            }

            if (app.overlayEditing.resizingOverlay) {
                DmProject.OverlayShape resizing = app.overlayEditing.findOverlay(app.state.getSelectedOverlayId());
                if (resizing != null && app.overlayEditing.overlayDragBefore != null) {
                    app.overlayEditing.resizeOverlay(resizing, app.overlayEditing.overlayDragBefore, world.x(), world.y());
                }
                return;
            }

            if (app.state.getSelectedLight() != null && draggingLight) {
                app.state.getSelectedLight().setX(world.x() - dragOffsetX);
                app.state.getSelectedLight().setY(world.y() - dragOffsetY);
                return;
            }

            if (app.state.getSelectedLayer() == null) {
                return;
            }
            if (draggingLayer) {
                app.state.getSelectedLayer().setX(app.snapLayer(world.x() - dragOffsetX));
                app.state.getSelectedLayer().setY(app.snapLayer(world.y() - dragOffsetY));
            } else if (resizingLayer) {
                app.state.getSelectedLayer().setWidth(Math.max(16, app.snapLayer(world.x()) - app.state.getSelectedLayer().getX()));
                app.state.getSelectedLayer().setHeight(Math.max(16, app.snapLayer(world.y()) - app.state.getSelectedLayer().getY()));
            }
        });

        app.dmCanvas.setOnMouseReleased(event -> {
            if (app.state.getActiveTool() == EditorTool.WALL_DRAW) {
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
            if (app.groupSelection.marqueeActive) {
                app.groupSelection.marqueeActive = false;
                app.groupSelection.selectInMarquee();
                return;
            }
            if (app.groupSelection.draggingGroup) {
                app.groupSelection.finishGroupDrag();
                return;
            }

            if (panningDmCamera) {
                DmProject.CameraState camera = app.state.getProject().getViews().getDmCamera();
                if (!app.same(startCameraX, camera.getX()) || !app.same(startCameraY, camera.getY())) {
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
            }

            if (app.fogEditing.fogDragging) {
                app.fogEditing.fogDragging = false;
                FogMask mask = app.state.getProject().getFog().getMask();
                if (mask != null && app.fogEditing.fogBeforeSnapshot != null) {
                    if (app.state.getActiveTool().rect()) {
                        mask.applyRect(
                                Math.min(app.fogEditing.fogDragStartWorldX, app.fogEditing.fogCurrentWorldX),
                                Math.min(app.fogEditing.fogDragStartWorldY, app.fogEditing.fogCurrentWorldY),
                                Math.abs(app.fogEditing.fogCurrentWorldX - app.fogEditing.fogDragStartWorldX),
                                Math.abs(app.fogEditing.fogCurrentWorldY - app.fogEditing.fogDragStartWorldY),
                                app.state.getActiveTool().reveal());
                    }
                    FogMask.Snapshot before = app.fogEditing.fogBeforeSnapshot;
                    FogMask.Snapshot after = mask.snapshot();
                    if (!before.sameBits(after)) {
                        String label = app.state.getActiveTool().reveal() ? "Reveal fog" : "Hide fog";
                        app.editorHistory.record(label, () -> app.editorHistory.restoreFog(after), () -> app.editorHistory.restoreFog(before));
                    }
                }
                app.fogEditing.fogBeforeSnapshot = null;
                return;
            }

            if (app.overlayEditing.draftOverlay != null) {
                app.overlayEditing.finishOverlayDraw();
                return;
            }

            if (app.wallEditing.draftWall != null && app.state.getActiveTool() != EditorTool.WALL_DRAW) {
                app.wallEditing.finishWallDraw();
                return;
            }

            if (app.textEditing.draftText != null) {
                app.textEditing.finishTextDraft();
                return;
            }

            if (app.tokenEditing.draggingToken || app.tokenEditing.resizingToken || app.tokenEditing.rotatingToken) {
                app.tokenEditing.finishTokenDrag();
                return;
            }

            if (app.textEditing.draggingText || app.textEditing.resizingTextHandle >= 0) {
                DmProject.TextBox changed = app.textEditing.findTextBox(app.state.getSelectedTextId());
                if (changed != null && app.textEditing.textDragBefore != null && !app.textEditing.textDragBefore.equals(changed)) {
                    app.textEditing.recordTextChange(app.textEditing.draggingText ? "Move text" : "Resize text", changed.getId(), app.textEditing.textDragBefore, app.textEditing.cloneText(changed));
                }
                app.textEditing.draggingText = false;
                app.textEditing.resizingTextHandle = -1;
                app.textEditing.textDragBefore = null;
                return;
            }

            if (app.overlayEditing.draggingOverlay) {
                DmProject.OverlayShape moved = app.overlayEditing.findOverlay(app.state.getSelectedOverlayId());
                if (moved != null && app.overlayEditing.overlayDragBefore != null
                        && (!app.same(moved.getX(), app.overlayEditing.overlayDragBefore.getX()) || !app.same(moved.getY(), app.overlayEditing.overlayDragBefore.getY())
                        || !moved.getPoints().equals(app.overlayEditing.overlayDragBefore.getPoints()))) {
                    app.overlayEditing.recordOverlayChange("Move effect", moved.getId(), app.overlayEditing.overlayDragBefore, app.overlayEditing.cloneOverlay(moved));
                }
                app.overlayEditing.draggingOverlay = false;
                app.overlayEditing.overlayDragBefore = null;
                return;
            }

            if (app.overlayEditing.resizingOverlay) {
                DmProject.OverlayShape resized = app.overlayEditing.findOverlay(app.state.getSelectedOverlayId());
                if (resized != null && app.overlayEditing.overlayDragBefore != null && !app.overlayEditing.overlayDragBefore.equals(resized)) {
                    app.overlayEditing.recordOverlayChange("Resize effect", resized.getId(), app.overlayEditing.overlayDragBefore, app.overlayEditing.cloneOverlay(resized));
                }
                app.overlayEditing.resizingOverlay = false;
                app.overlayEditing.overlayDragBefore = null;
                return;
            }

            if (draggingLight && app.state.getSelectedLight() != null) {
                if (!app.same(startLightX, app.state.getSelectedLight().getX()) || !app.same(startLightY, app.state.getSelectedLight().getY())) {
                    String lightId = app.state.getSelectedLight().getId();
                    double beforeX = startLightX;
                    double beforeY = startLightY;
                    double afterX = app.state.getSelectedLight().getX();
                    double afterY = app.state.getSelectedLight().getY();
                    app.editorHistory.recordWithFog(
                            "Move light",
                            lightDragFogBefore,
                            () -> {
                                DmProject.LightSource light = app.lightEditing.findLightById(lightId);
                                if (light != null) {
                                    light.setX(afterX);
                                    light.setY(afterY);
                                }
                            },
                            () -> {
                                DmProject.LightSource light = app.lightEditing.findLightById(lightId);
                                if (light != null) {
                                    light.setX(beforeX);
                                    light.setY(beforeY);
                                }
                            }
                    );
                }
                lightDragFogBefore = null;
            }

            if (app.state.getSelectedLayer() != null && (draggingLayer || resizingLayer)) {
                if (!app.same(startLayerX, app.state.getSelectedLayer().getX())
                        || !app.same(startLayerY, app.state.getSelectedLayer().getY())
                        || !app.same(startLayerWidth, app.state.getSelectedLayer().getWidth())
                        || !app.same(startLayerHeight, app.state.getSelectedLayer().getHeight())) {
                    String layerId = app.state.getSelectedLayer().getId();
                    double beforeX = startLayerX;
                    double beforeY = startLayerY;
                    double beforeW = startLayerWidth;
                    double beforeH = startLayerHeight;
                    double afterX = app.state.getSelectedLayer().getX();
                    double afterY = app.state.getSelectedLayer().getY();
                    double afterW = app.state.getSelectedLayer().getWidth();
                    double afterH = app.state.getSelectedLayer().getHeight();
                    app.editorHistory.execute(
                            "Edit image layer",
                            () -> app.applyLayerBounds(layerId, afterX, afterY, afterW, afterH),
                            () -> app.applyLayerBounds(layerId, beforeX, beforeY, beforeW, beforeH)
                    );
                }
            }

            draggingLayer = false;
            resizingLayer = false;
            draggingLight = false;
            panningDmCamera = false;
            app.playerViewport.draggingPlayerViewport = false;
            app.fogEditing.fogDragging = false;
            app.fogEditing.fogBeforeSnapshot = null;
        });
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
        switch (app.state.getActiveTool()) {
            case SELECT -> app.status("Select: click a door/window icon to open or close it; drag lights, layers and the player viewport. Right-click an element for options.");
            case REVEAL_BRUSH -> app.status("Reveal brush: paint to uncover the map.");
            case HIDE_BRUSH -> app.status("Hide brush: paint to cover the map with fog.");
            case REVEAL_RECT -> app.status("Reveal rectangle: drag to uncover an area.");
            case HIDE_RECT -> app.status("Hide rectangle: drag to cover an area with fog.");
            case REVEAL_ROOM -> app.status("Reveal room: click inside a room to uncover it (Shift+click covers it).");
            case AOE_CIRCLE -> app.status("Circle effect: drag from the center outward.");
            case AOE_RECT -> app.status("Box effect: drag from corner to corner.");
            case AOE_BRUSH -> app.status("Draw effect: paint a freeform area (brush size sets thickness).");
            case AOE_PEN -> app.status("Pen: draw a thin freehand line in the selected color.");
            case AOE_LINE -> app.status("Line: drag to draw a straight line (brush size and color, no texture).");
            case TEXT -> app.status("Text box: drag to draw a box and type; click a text box to edit it.");
            case WALL_DRAW -> app.status("Wall: click points to draw connected walls; Esc or right-click ends the chain (half-tile snap; Shift for free placement).");
            case DOOR_DRAW, WINDOW_DRAW -> app.status(app.state.getActiveTool().label() + ": click a wall to place a one-tile " + app.state.getActiveTool().label().substring(5).toLowerCase(java.util.Locale.ROOT)
                    + " there, or drag endpoints (half-tile snap; Shift for free placement without wall suggestion).");
            case ROOM_LABEL -> app.status("Room label: preview a room in blue; click and type its DM-only name.");
            case WALL_ERASE -> app.status("Erase walls: hover to highlight a wall, door or window; click to remove it (doors/windows become walls).");
            case LIGHT_ADD -> app.status("Add light: click the map where the torch should go.");
            case LIGHT_CANDLE, LIGHT_CAMPFIRE, LIGHT_MAGIC ->
                    app.status(app.state.getActiveTool().label() + ": click the map where the light should go.");
        }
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
        return switch (app.state.getActiveTool()) {
            case SELECT -> Cursor.DEFAULT;
            case REVEAL_BRUSH -> Icons.cursor(MaterialDesignE.ERASER, 0.2, 0.82);
            case HIDE_BRUSH -> Icons.cursor(MaterialDesignB.BRUSH, 0.15, 0.85);
            case AOE_BRUSH -> Icons.tipCursor(MaterialDesignB.BRUSH, 0.0, 1.0);
            case AOE_PEN -> Icons.tipCursor(MaterialDesignP.PEN, 0.0, 1.0);
            case AOE_LINE -> Cursor.CROSSHAIR;
            case TEXT, ROOM_LABEL -> Cursor.TEXT;
            case WALL_DRAW, DOOR_DRAW, WINDOW_DRAW -> Icons.tipCursor(MaterialDesignP.PENCIL, 0.0, 1.0);
            case WALL_ERASE -> Icons.cursor(MaterialDesignE.ERASER_VARIANT, 0.2, 0.82);
            case LIGHT_ADD, LIGHT_CANDLE, LIGHT_CAMPFIRE, LIGHT_MAGIC ->
                    Icons.cursor(app.state.getActiveTool().icon(), 0.5, 0.5);
            default -> Cursor.CROSSHAIR;
        };
    }

    /** Cursor for the current tool, or for what is under the mouse in Select mode. */
    void updateCanvasCursor() {
        if (app.dmCanvas == null) {
            return;
        }
        Cursor cursor;
        if (panningDmCamera || draggingLight || draggingLayer || app.overlayEditing.draggingOverlay || app.textEditing.draggingText || app.tokenEditing.draggingToken || app.playerViewport.draggingPlayerViewport
                || app.groupSelection.draggingGroup) {
            cursor = Cursor.CLOSED_HAND;
        } else if (app.tokenEditing.rotatingToken) {
            cursor = Cursor.CLOSED_HAND;
        } else if (app.textEditing.resizingTextHandle >= 0) {
            cursor = app.textEditing.textResizeCursor(app.textEditing.resizingTextHandle);
        } else if (resizingLayer || app.overlayEditing.resizingOverlay || app.tokenEditing.resizingToken) {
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
        DmProject.ImageLayer layer = app.isImageLayerLocked() ? null : pickTopmostLayer(worldX, worldY);
        if (layer != null
                && app.distance(worldX, worldY, layer.getX() + layer.getWidth(), layer.getY() + layer.getHeight()) < Tuning.LAYER_HANDLE_RADIUS.get() / zoom) {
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
        brushSizeLabel.relocate(app.clamp(brushLabelCursorX + 16, 0, app.dmCanvas.getWidth() - width),
                app.clamp(brushLabelCursorY + 20, 0, app.dmCanvas.getHeight() - height));
    }

    void drawSizeLabel(GraphicsContext gc, String text, double cx, double cy) {
        javafx.scene.text.Text measure = new javafx.scene.text.Text(text);
        measure.setFont(javafx.scene.text.Font.font("System", javafx.scene.text.FontWeight.BOLD, 16));
        double tw = measure.getLayoutBounds().getWidth();
        double th = measure.getLayoutBounds().getHeight();
        gc.setFill(Color.web("#000000", 0.65));
        gc.fillRoundRect(cx - tw / 2 - 8, cy - th / 2 - 4, tw + 16, th + 8, 8, 8);
        gc.setFont(measure.getFont());
        gc.setFill(Color.WHITE);
        gc.setTextAlign(javafx.scene.text.TextAlignment.CENTER);
        gc.setTextBaseline(javafx.geometry.VPos.CENTER);
        gc.fillText(text, cx, cy);
        gc.setTextAlign(javafx.scene.text.TextAlignment.LEFT);
        gc.setTextBaseline(javafx.geometry.VPos.BASELINE);
    }

    static String formatTiles(double tiles) {
        double rounded = Math.round(tiles * 10.0) / 10.0;
        return rounded == Math.floor(rounded) ? String.valueOf((long) rounded) : String.valueOf(rounded);
    }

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
        if (app.state.getActiveTool() == EditorTool.ROOM_LABEL) {
            app.fogEditing.drawRoomPreview(gc);
            return;
        }
        if (app.state.getActiveTool() == EditorTool.WALL_ERASE) {
            app.wallEditing.drawErasePreview(gc);
            return;
        }
        if (app.overlayEditing.draftOverlay != null) {
            app.overlayEditing.drawOverlaySizeLabel(gc);
        }
        WallPortalEditing.PortalSuggestion portalSuggestion = app.wallEditing.previewPortalSuggestion();
        if (portalSuggestion != null) {
            app.wallEditing.drawPortalSuggestion(gc, portalSuggestion);
        } else if (app.wallEditing.draftWall != null && (app.state.getActiveTool() != EditorTool.WALL_DRAW
                || (hoverInsideCanvas && geometryPreviewHover && !panningDmCamera && !pingArmed && !laserToolActive))) {
            DmProject.CameraState wallCamera = app.state.getProject().getViews().getDmCamera();
            double ww = app.dmFogCanvas.getWidth();
            double wh = app.dmFogCanvas.getHeight();
            double[] endpoint = app.state.getActiveTool() == EditorTool.WALL_DRAW
                    ? app.wallEditing.snapWallPoint(hoverWorldX, hoverWorldY, app.fogEditing.roomHidePreview)
                    : new double[]{app.wallEditing.draftWall.getX2(), app.wallEditing.draftWall.getY2()};
            gc.setStroke(Color.web("#FFD24A"));
            gc.setLineWidth(3);
            gc.strokeLine(app.renderer.worldToScreenX(app.wallEditing.draftWall.getX1(), ww, wallCamera), app.renderer.worldToScreenY(app.wallEditing.draftWall.getY1(), wh, wallCamera),
                    app.renderer.worldToScreenX(endpoint[0], ww, wallCamera), app.renderer.worldToScreenY(endpoint[1], wh, wallCamera));
            if (app.state.getActiveTool() == EditorTool.WALL_DRAW) {
                gc.setFill(Color.web("#FFD24A"));
                gc.fillOval(app.renderer.worldToScreenX(app.wallEditing.draftWall.getX1(), ww, wallCamera) - 4,
                        app.renderer.worldToScreenY(app.wallEditing.draftWall.getY1(), wh, wallCamera) - 4, 8, 8);
                gc.fillOval(app.renderer.worldToScreenX(endpoint[0], ww, wallCamera) - 4,
                        app.renderer.worldToScreenY(endpoint[1], wh, wallCamera) - 4, 8, 8);
            }
        }
        if ((app.state.getActiveTool() == EditorTool.AOE_BRUSH || app.state.getActiveTool() == EditorTool.AOE_LINE) && hoverInsideCanvas) {
            DmProject.CameraState brushCamera = app.state.getProject().getViews().getDmCamera();
            double bcx = app.renderer.worldToScreenX(hoverWorldX, app.dmFogCanvas.getWidth(), brushCamera);
            double bcy = app.renderer.worldToScreenY(hoverWorldY, app.dmFogCanvas.getHeight(), brushCamera);
            double br = app.fogEditing.brushRadiusWorld() * brushCamera.getZoom();
            gc.setStroke(Color.web("#FFFFFF", 0.9));
            gc.setLineWidth(1.5);
            gc.setLineDashes(6, 4);
            gc.strokeOval(bcx - br, bcy - br, br * 2, br * 2);
            gc.setLineDashes((double[]) null);
            return;
        }
        if (!app.state.getActiveTool().isFogTool()) {
            return;
        }
        if (app.state.getActiveTool() == EditorTool.REVEAL_ROOM) {
            app.fogEditing.drawRoomPreview(gc);
            return;
        }
        DmProject.CameraState camera = app.state.getProject().getViews().getDmCamera();
        double w = app.dmFogCanvas.getWidth();
        double h = app.dmFogCanvas.getHeight();
        Color stroke = app.state.getActiveTool().reveal() ? Color.web("#7CFFB2") : Color.web("#FF8A7A");
        gc.setStroke(stroke);
        gc.setLineWidth(1.5);
        gc.setLineDashes(6, 4);
        if (app.state.getActiveTool().rect()) {
            if (app.fogEditing.fogDragging) {
                double x1 = app.renderer.worldToScreenX(app.fogEditing.fogDragStartWorldX, w, camera);
                double y1 = app.renderer.worldToScreenY(app.fogEditing.fogDragStartWorldY, h, camera);
                double x2 = app.renderer.worldToScreenX(app.fogEditing.fogCurrentWorldX, w, camera);
                double y2 = app.renderer.worldToScreenY(app.fogEditing.fogCurrentWorldY, h, camera);
                gc.setFill(stroke.deriveColor(0, 1, 1, 0.15));
                gc.fillRect(Math.min(x1, x2), Math.min(y1, y2), Math.abs(x2 - x1), Math.abs(y2 - y1));
                gc.strokeRect(Math.min(x1, x2), Math.min(y1, y2), Math.abs(x2 - x1), Math.abs(y2 - y1));
            }
        } else if (hoverInsideCanvas) {
            double cx = app.renderer.worldToScreenX(hoverWorldX, w, camera);
            double cy = app.renderer.worldToScreenY(hoverWorldY, h, camera);
            double r = app.fogEditing.brushRadiusWorld() * camera.getZoom();
            gc.strokeOval(cx - r, cy - r, r * 2, r * 2);
        }
        gc.setLineDashes((double[]) null);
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
        return app.tokenEditing.draggingToken || app.tokenEditing.resizingToken || app.tokenEditing.rotatingToken || draggingLayer || resizingLayer || draggingLight || app.fogEditing.fogDragging || app.overlayEditing.draggingOverlay || app.overlayEditing.resizingOverlay
                || app.textEditing.draggingText || app.textEditing.resizingTextHandle >= 0 || app.textEditing.draftText != null
                || app.playerViewport.draggingPlayerViewport || panningDmCamera
                || (app.wallEditing.draftWall != null && (app.state.getActiveTool() != EditorTool.WALL_DRAW || canvasMouseDown))
                || app.overlayEditing.draftOverlay != null;
    }

    DmProject.ImageLayer pickTopmostLayer(double worldX, double worldY) {
        return app.state.getProject().getImageLayers().stream()
                .filter(layer -> app.contains(layer, worldX, worldY))
                .max(Comparator.comparingInt(DmProject.ImageLayer::getZIndex))
                .orElse(null);
    }

    void mapHoverChanged(String previousPortal) {
        if (!java.util.Objects.equals(previousPortal, app.wallEditing.hoveredInteractableId())) {
            app.dmHoverPending = true;
        }
        if (hoverInsideCanvas && (app.state.getActiveTool() != EditorTool.SELECT || pingArmed || laserToolActive)) {
            app.lastInputNanos = System.nanoTime();
        }
    }
}
