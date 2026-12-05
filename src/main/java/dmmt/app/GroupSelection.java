package dmmt.app;

import dmmt.model.Tuning;
import dmmt.render.CanvasMapRenderer;
import dmmt.app.editor.EditorHistory;
import dmmt.app.editor.EditorState;
import dmmt.app.editor.EditorMath;
import dmmt.model.DmProject;
import dmmt.model.FogMask;
import dmmt.render.HistoryFeedback;
import javafx.scene.Scene;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.input.KeyCode;
import javafx.scene.paint.Color;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import dmmt.render.TokenGeometry;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import javafx.scene.input.KeyEvent;

/**
 * The multi-selection on the DM map: group keys, marquee selection, moving and nudging the group with history,
 * deleting it, copy and paste, and drawing the group outline.
 * <p>Runs on the JavaFX application thread; edits are recorded through the editor history.
 */
final class GroupSelection {
    private final EditorState state;
    private final EditorHistory history;
    private final CanvasMapRenderer renderer;
    private final DmMapView view;
    private final MapPointer pointer;
    private final StatusReporter reporter;
    private final TokenEditing tokenEditing;
    private final LightEditing lightEditing;
    private final TextEditing textEditing;
    private final OverlayEditing overlayEditing;
    private final ImageLayerEditing imageLayers;
    private final Host host;
    boolean draggingGroup;
    double groupLastX;
    double groupLastY;
    Map<String, double[]> groupStartPositions;
    FogMask.Snapshot groupFogBefore;
    final Set<KeyCode> nudgeArrowKeys = EnumSet.noneOf(KeyCode.class);
    Map<String, double[]> nudgeStartPositions;
    FogMask.Snapshot nudgeFogBefore;
    boolean marqueeActive;
    double marqueeStartX;
    double marqueeStartY;
    double marqueeCurrentX;
    double marqueeCurrentY;
    double groupPressX;
    double groupPressY;
    /** What the group selection needs from the rest of the editor. */
    interface Host {
        /** A mouse gesture on the map canvas is under way. */
        boolean canvasInteractionInProgress();

        /** The laser pointer is drawing on the player view. */
        boolean playerLaserActive();

        void finishPlayerViewportDrag();

        /** Recomputes lighting and line of sight after lights or tokens moved. */
        void updateWorkspaceLighting();

        /** This editor is a DM Link client working on the host's map. */
        boolean remoteReplica();

        /** Marks user input now, so the frame loop keeps the full frame rate. */
        void inputHappened();

        void renderDm();

        void renderPlayer();
    }

    GroupSelection(EditingContext context, TokenEditing tokenEditing, LightEditing lightEditing,
                   TextEditing textEditing, OverlayEditing overlayEditing, ImageLayerEditing imageLayers, Host host) {
        this.state = context.state();
        this.history = context.history();
        this.renderer = context.renderer();
        this.view = context.view();
        this.pointer = context.pointer();
        this.reporter = context.reporter();
        this.tokenEditing = tokenEditing;
        this.lightEditing = lightEditing;
        this.textEditing = textEditing;
        this.overlayEditing = overlayEditing;
        this.imageLayers = imageLayers;
        this.host = host;
    }

    static String groupKey(String kind, String id) {
        return kind + ":" + id;
    }

    void clearGroup() {
        finishNudge();
        state.getGroupKeys().clear();
        draggingGroup = false;
        marqueeActive = false;
        groupStartPositions = null;
        groupFogBefore = null;
    }

    void clearSingleSelection() {
        finishNudge();
        state.setSelectedTokenId(null);
        state.setSelectedLight(null);
        state.setSelectedTextId(null);
        state.setSelectedOverlayId(null);
        state.setSelectedLayer(null);
    }

    /** Drops group members that no longer exist (deleted, undone, or image layers that got locked). */
    void pruneGroup() {
        state.getGroupKeys().removeIf(key -> groupBounds(key) == null);
    }

    void seedGroupFromSingleSelection() {
        if (tokenEditing.findToken(state.getSelectedTokenId()) != null) state.getGroupKeys().add(groupKey("token", state.getSelectedTokenId()));
        if (state.getSelectedLight() != null && lightEditing.findLightById(state.getSelectedLight().getId()) != null) {
            state.getGroupKeys().add(groupKey("light", state.getSelectedLight().getId()));
        }
        if (textEditing.findTextBox(state.getSelectedTextId()) != null) {
            state.getGroupKeys().add(groupKey("text", state.getSelectedTextId()));
        }
        if (overlayEditing.findOverlay(state.getSelectedOverlayId()) != null) {
            state.getGroupKeys().add(groupKey("overlay", state.getSelectedOverlayId()));
        }
        if (state.getSelectedLayer() != null && !imageLayers.isImageLayerLocked() && imageLayers.findLayerById(state.getSelectedLayer().getId()) != null) {
            state.getGroupKeys().add(groupKey("layer", state.getSelectedLayer().getId()));
        }
    }

    /** Topmost selectable item under the point, in the same priority order as single selection. */
    String pickGroupKey(double worldX, double worldY, double zoom) {
        DmProject.TokenInstance token = tokenEditing.pickToken(worldX, worldY);
        if (token != null) return groupKey("token", token.getId());
        DmProject.LightSource light = lightEditing.pickNearestLight(worldX, worldY, Tuning.LIGHT_PICK_RADIUS.get() / Math.max(0.01, zoom));
        if (light != null) {
            return groupKey("light", light.getId());
        }
        DmProject.TextBox box = textEditing.pickTextBox(worldX, worldY);
        if (box != null) {
            return groupKey("text", box.getId());
        }
        DmProject.OverlayShape overlay = overlayEditing.pickOverlay(worldX, worldY, zoom);
        if (overlay != null) {
            return groupKey("overlay", overlay.getId());
        }
        DmProject.ImageLayer layer = imageLayers.isImageLayerLocked() ? null : imageLayers.pickTopmostLayer(worldX, worldY);
        return layer == null ? null : groupKey("layer", layer.getId());
    }

    boolean onSingleSelectionHandle(double worldX, double worldY, double zoom) {
        if (tokenEditing.onTokenHandle(tokenEditing.findToken(state.getSelectedTokenId()), worldX, worldY, zoom)
                || tokenEditing.onTokenRotationHandle(tokenEditing.findToken(state.getSelectedTokenId()), worldX, worldY, zoom)) return true;
        DmProject.TextBox text = state.getProject().isTextLayerVisible() ? textEditing.findTextBox(state.getSelectedTextId()) : null;
        if (text != null && textEditing.pickTextHandle(text, worldX, worldY, zoom) >= 0) {
            return true;
        }
        if (overlayEditing.isOnOverlayHandle(overlayEditing.findOverlay(state.getSelectedOverlayId()), worldX, worldY, zoom)) {
            return true;
        }
        return state.getSelectedLayer() != null && !imageLayers.isImageLayerLocked()
                && EditorMath.distance(worldX, worldY, state.getSelectedLayer().getX() + state.getSelectedLayer().getWidth(),
                state.getSelectedLayer().getY() + state.getSelectedLayer().getHeight()) < Tuning.LAYER_HANDLE_RADIUS.get() / Math.max(0.01, zoom);
    }

    /** Handles Select-tool presses for group selection; returns true when the press was consumed. */
    boolean pressGroupSelection(double worldX, double worldY, double zoom, boolean ctrl) {
        pruneGroup();
        String hit = pickGroupKey(worldX, worldY, zoom);
        if (ctrl) {
            if (hit == null) {
                return true;
            }
            if (state.getGroupKeys().isEmpty()) {
                seedGroupFromSingleSelection();
            }
            if (!state.getGroupKeys().remove(hit)) {
                state.getGroupKeys().add(hit);
            }
            clearSingleSelection();
            reporter.status(state.getGroupKeys().size() + " selected. Drag to move, Del to delete, Ctrl+click to add or remove.");
            return true;
        }
        if (!state.getGroupKeys().isEmpty()) {
            if (hit != null && state.getGroupKeys().contains(hit)) {
                draggingGroup = true;
                groupLastX = worldX;
                groupLastY = worldY;
                groupPressX = worldX;
                groupPressY = worldY;
                groupStartPositions = captureGroupPositions();
                groupFogBefore = tokenEditing.movesFogLight(state.getGroupKeys()) ? history.snapshotFog() : null;
                return true;
            }
            clearGroup();
        }
        if (hit == null && !onSingleSelectionHandle(worldX, worldY, zoom)) {
            clearSingleSelection();
            marqueeActive = true;
            marqueeStartX = worldX;
            marqueeStartY = worldY;
            marqueeCurrentX = worldX;
            marqueeCurrentY = worldY;
            return true;
        }
        return false;
    }

    /**
     * Drops the parts of the selection that the open map no longer has, after the map changed underneath the editor
     * (a DM Link commit). The selected image layer and light are replaced by the map's objects with the same id.
     */
    void forgetRemovedSelection() {
        state.setSelectedLayer(state.getSelectedLayer() == null ? null : imageLayers.findLayerById(state.getSelectedLayer().getId()));
        state.setSelectedLight(state.getSelectedLight() == null ? null : lightEditing.findLightById(state.getSelectedLight().getId()));
        if (tokenEditing.findToken(state.getSelectedTokenId()) == null) {
            state.setSelectedTokenId(null);
        }
        if (overlayEditing.findOverlay(state.getSelectedOverlayId()) == null) {
            state.setSelectedOverlayId(null);
        }
        if (textEditing.findTextBox(state.getSelectedTextId()) == null) {
            state.setSelectedTextId(null);
        }
        state.getGroupKeys().removeIf(key -> groupPosition(key) == null);
    }

    static String keyId(String key) {
        return key.substring(key.indexOf(':') + 1);
    }

    double[] groupPosition(String key) {
        String id = keyId(key);
        if (key.startsWith("token:")) {
            DmProject.TokenInstance token = tokenEditing.findToken(id);
            return token == null ? null : new double[]{token.getX(), token.getY()};
        }
        if (key.startsWith("light:")) {
            DmProject.LightSource light = lightEditing.findLightById(id);
            return light == null ? null : new double[]{light.getX(), light.getY()};
        }
        if (key.startsWith("text:")) {
            DmProject.TextBox box = textEditing.findTextBox(id);
            return box == null ? null : box.isRoomLabel()
                    ? new double[]{box.getX(), box.getY(), box.isRoomLabelAnchored() ? 1 : 0,
                    box.getRoomLabelCenterX(), box.getRoomLabelCenterY()}
                    : new double[]{box.getX(), box.getY()};
        }
        if (key.startsWith("overlay:")) {
            DmProject.OverlayShape shape = overlayEditing.findOverlay(id);
            return shape == null ? null : new double[]{shape.getX(), shape.getY()};
        }
        DmProject.ImageLayer layer = imageLayers.findLayerById(id);
        return layer == null ? null : new double[]{layer.getX(), layer.getY()};
    }

    Map<String, double[]> captureGroupPositions() {
        return capturePositions(state.getGroupKeys());
    }

    Map<String, double[]> capturePositions(Set<String> keys) {
        Map<String, double[]> positions = new LinkedHashMap<>();
        for (String key : keys) {
            double[] position = groupPosition(key);
            if (position != null) {
                positions.put(key, position);
            }
        }
        return positions;
    }

    void moveGroupBy(double dx, double dy) {
        for (String key : state.getGroupKeys()) {
            double[] p = groupPosition(key);
            if (p != null) {
                moveGroupItemTo(key, p[0] + dx, p[1] + dy);
            }
        }
    }

    void moveGroupItemTo(String key, double x, double y) {
        String id = keyId(key);
        if (key.startsWith("token:")) {
            DmProject.TokenInstance token = tokenEditing.findToken(id);
            if (token != null) { token.setX(x); token.setY(y); }
        } else if (key.startsWith("light:")) {
            DmProject.LightSource light = lightEditing.findLightById(id);
            if (light != null) {
                light.setX(x);
                light.setY(y);
            }
        } else if (key.startsWith("text:")) {
            DmProject.TextBox box = textEditing.findTextBox(id);
            if (box != null) {
                if (!EditorMath.same(box.getX(), x) || !EditorMath.same(box.getY(), y)) {
                    box.setRoomLabelAnchored(false);
                }
                box.setX(x);
                box.setY(y);
            }
        } else if (key.startsWith("overlay:")) {
            DmProject.OverlayShape shape = overlayEditing.findOverlay(id);
            if (shape != null) {
                overlayEditing.translateOverlay(shape, x - shape.getX(), y - shape.getY());
            }
        } else {
            DmProject.ImageLayer layer = imageLayers.findLayerById(id);
            if (layer != null) {
                layer.setX(x);
                layer.setY(y);
            }
        }
    }

    void finishGroupDrag() {
        draggingGroup = false;
        Map<String, double[]> before = groupStartPositions;
        FogMask.Snapshot fogBefore = groupFogBefore;
        groupStartPositions = null;
        groupFogBefore = null;
        if (before == null) {
            return;
        }
        recordPositionMove(before, capturePositions(before.keySet()), fogBefore);
    }

    void recordPositionMove(Map<String, double[]> before, Map<String, double[]> after,
                                    FogMask.Snapshot fogBefore) {
        boolean changed = before.entrySet().stream().anyMatch(e -> {
            double[] now = after.get(e.getKey());
            return now != null && !Arrays.equals(e.getValue(), now);
        });
        if (!changed) {
            FogMask.Snapshot fogAfter = fogBefore == null ? null : history.snapshotFog();
            if (fogAfter == null || fogBefore.sameBits(fogAfter)) {
                return;
            }
        }
        Runnable redo = () -> after.forEach(this::restoreGroupPosition);
        Runnable undo = () -> before.forEach(this::restoreGroupPosition);
        if (fogBefore != null) {
            history.recordWithFog("Move selection", fogBefore, redo, undo);
        } else {
            history.record("Move selection", redo, undo);
        }
    }

    void restoreGroupPosition(String key, double[] position) {
        moveGroupItemTo(key, position[0], position[1]);
        if (key.startsWith("text:") && position.length >= 5) {
            DmProject.TextBox box = textEditing.findTextBox(keyId(key));
            if (box != null) {
                box.setRoomLabelAnchored(position[2] != 0);
                box.setRoomLabelCenterX(position[3]);
                box.setRoomLabelCenterY(position[4]);
            }
        }
    }

    Set<String> selectedMovementKeys() {
        Set<String> keys = new LinkedHashSet<>(state.getGroupKeys());
        if (keys.isEmpty()) {
            if (state.getSelectedTokenId() != null) keys.add(groupKey("token", state.getSelectedTokenId()));
            if (state.getSelectedLight() != null) {
                keys.add(groupKey("light", state.getSelectedLight().getId()));
            }
            if (state.getSelectedTextId() != null) {
                keys.add(groupKey("text", state.getSelectedTextId()));
            }
            if (state.getSelectedOverlayId() != null) {
                keys.add(groupKey("overlay", state.getSelectedOverlayId()));
            }
            if (state.getSelectedLayer() != null) {
                keys.add(groupKey("layer", state.getSelectedLayer().getId()));
            }
        }
        keys.removeIf(key -> groupBounds(key) == null);
        return keys;
    }

    void handleNudgePressed(KeyEvent event) {
        KeyCode code = event.getCode();
        if (code != KeyCode.UP && code != KeyCode.DOWN && code != KeyCode.LEFT && code != KeyCode.RIGHT) {
            return;
        }
        if (view.dmCanvas.getScene() == null || view.dmCanvas.getScene().getFocusOwner() != view.dmCanvas
                || (view.dmCanvas.getScene().getWindow() != null && !view.dmCanvas.getScene().getWindow().isFocused())
                || event.isControlDown() || event.isAltDown() || event.isMetaDown()
                || textEditing.editingTextId != null
                || (textEditing.textEditor != null && textEditing.textEditor.isShowing())
                || host.canvasInteractionInProgress() || draggingGroup || marqueeActive || pointer.canvasMouseDown
                || pointer.pingArmed || host.playerLaserActive() || pointer.laserToolActive) {
            return;
        }
        Set<String> keys = selectedMovementKeys();
        if (nudgeStartPositions != null && !nudgeStartPositions.keySet().equals(keys)) {
            finishNudge();
        }
        if (keys.isEmpty()) {
            return;
        }
        if (nudgeStartPositions == null) {
            nudgeStartPositions = capturePositions(keys);
            nudgeFogBefore = tokenEditing.movesFogLight(keys) ? history.snapshotFog() : null;
        }
        nudgeArrowKeys.add(code);
        double step = state.getProject().getMap().getGrid().getPixelsPerCell() * (event.isShiftDown() ? 1.0 : 0.1);
        double dx = code == KeyCode.LEFT ? -step : code == KeyCode.RIGHT ? step : 0;
        double dy = code == KeyCode.UP ? -step : code == KeyCode.DOWN ? step : 0;
        for (String key : keys) {
            double[] position = groupPosition(key);
            moveGroupItemTo(key, position[0] + dx, position[1] + dy);
        }
        // Rotation transforms the model itself; world axes already match the displayed DM axes.
        host.updateWorkspaceLighting();
        if (!host.remoteReplica()) {
            history.bumpVersion();
        }
        host.inputHappened();
        host.renderDm();
        host.renderPlayer();
        event.consume();
    }

    void finishNudge() {
        Map<String, double[]> before = nudgeStartPositions;
        FogMask.Snapshot fogBefore = nudgeFogBefore;
        nudgeStartPositions = null;
        nudgeFogBefore = null;
        nudgeArrowKeys.clear();
        if (before != null) {
            recordPositionMove(before, capturePositions(before.keySet()), fogBefore);
        }
    }

    void deleteGroup() {
        textEditing.commitTextEdit();
        List<String> keys = new ArrayList<>(state.getGroupKeys());
        Map<String, Object> backups = new LinkedHashMap<>();
        for (String key : keys) {
            String id = keyId(key);
            if (key.startsWith("token:")) {
                backups.put(key, TokenEditing.cloneToken(tokenEditing.findToken(id)));
            } else if (key.startsWith("light:")) {
                backups.put(key, LightEditing.cloneLight(lightEditing.findLightById(id)));
            } else if (key.startsWith("text:")) {
                backups.put(key, textEditing.cloneText(textEditing.findTextBox(id)));
            } else if (key.startsWith("overlay:")) {
                backups.put(key, overlayEditing.cloneOverlay(overlayEditing.findOverlay(id)));
            } else {
                backups.put(key, ImageLayerEditing.cloneLayer(imageLayers.findLayerById(id)));
            }
        }
        Runnable redo = () -> {
            for (String key : keys) {
                String id = keyId(key);
                if (key.startsWith("token:")) {
                    tokenEditing.applyTokenState(id, null);
                } else if (key.startsWith("light:")) {
                    state.getProject().getLighting().getLights().removeIf(l -> id.equals(l.getId()));
                } else if (key.startsWith("text:")) {
                    textEditing.applyTextState(id, null);
                } else if (key.startsWith("overlay:")) {
                    overlayEditing.applyOverlayState(id, null);
                } else {
                    state.getProject().getImageLayers().removeIf(l -> id.equals(l.getId()));
                }
            }
            clearGroup();
            clearSingleSelection();
        };
        Runnable undo = () -> {
            for (Map.Entry<String, Object> entry : backups.entrySet()) {
                String key = entry.getKey();
                String id = keyId(key);
                if (key.startsWith("token:")) {
                    tokenEditing.applyTokenState(id, (DmProject.TokenInstance) entry.getValue());
                } else if (key.startsWith("light:")) {
                    if (lightEditing.findLightById(id) == null) {
                        state.getProject().getLighting().getLights().add(LightEditing.cloneLight((DmProject.LightSource) entry.getValue()));
                    }
                } else if (key.startsWith("text:")) {
                    textEditing.applyTextState(id, (DmProject.TextBox) entry.getValue());
                } else if (key.startsWith("overlay:")) {
                    overlayEditing.applyOverlayState(id, (DmProject.OverlayShape) entry.getValue());
                } else if (imageLayers.findLayerById(id) == null) {
                    state.getProject().getImageLayers().add(ImageLayerEditing.cloneLayer((DmProject.ImageLayer) entry.getValue()));
                }
            }
            state.getGroupKeys().clear();
            state.getGroupKeys().addAll(keys);
        };
        int count = keys.size();
        history.executeWithFog("Delete selection", redo, undo);
        reporter.status("Deleted " + count + " selected items.");
    }

    /** World bounds {minX, minY, maxX, maxY} of a group member, or null when it no longer exists / is not selectable. */
    double[] groupBounds(String key) {
        String id = keyId(key);
        if (key.startsWith("token:")) {
            DmProject.TokenInstance token = tokenEditing.findToken(id);
            if (token == null) return null;
            double r = TokenGeometry.halfExtent(state.getProject(), token);
            return new double[]{token.getX() - r, token.getY() - r, token.getX() + r, token.getY() + r};
        }
        if (key.startsWith("light:")) {
            DmProject.LightSource light = lightEditing.findLightById(id);
            return light == null ? null : new double[]{light.getX(), light.getY(), light.getX(), light.getY()};
        }
        if (key.startsWith("text:")) {
            DmProject.TextBox box = state.getProject().isTextLayerVisible() ? textEditing.findTextBox(id) : null;
            return box == null ? null
                    : new double[]{box.getX(), box.getY(), box.getX() + box.getWidth(), box.getY() + box.getHeight()};
        }
        if (key.startsWith("overlay:")) {
            DmProject.OverlayShape shape = overlayEditing.findOverlay(id);
            if (shape == null) {
                return null;
            }
            HistoryFeedback.Target bounds = HistoryFeedback.overlayBounds(shape);
            return bounds == null ? null : new double[]{bounds.x1(), bounds.y1(), bounds.x2(), bounds.y2()};
        }
        DmProject.ImageLayer layer = imageLayers.isImageLayerLocked() ? null : imageLayers.findLayerById(id);
        return layer == null ? null
                : new double[]{layer.getX(), layer.getY(), layer.getX() + layer.getWidth(), layer.getY() + layer.getHeight()};
    }

    void selectInMarquee() {
        double zoom = Math.max(0.01, state.getProject().getViews().getDmCamera().getZoom());
        if (Math.abs(marqueeCurrentX - marqueeStartX) < Tuning.MARQUEE_MIN_DRAG.get() / zoom
                && Math.abs(marqueeCurrentY - marqueeStartY) < Tuning.MARQUEE_MIN_DRAG.get() / zoom) {
            return;
        }
        state.getGroupKeys().clear();
        state.getGroupKeys().addAll(keysInMarquee());
        if (!state.getGroupKeys().isEmpty()) {
            reporter.status(state.getGroupKeys().size() + " selected. Drag to move, Del to delete, Ctrl+click to add or remove.");
        }
    }

    List<String> keysInMarquee() {
        double minX = Math.min(marqueeStartX, marqueeCurrentX);
        double maxX = Math.max(marqueeStartX, marqueeCurrentX);
        double minY = Math.min(marqueeStartY, marqueeCurrentY);
        double maxY = Math.max(marqueeStartY, marqueeCurrentY);
        List<String> candidates = new ArrayList<>();
        state.getProject().getTokens().forEach(t -> candidates.add(groupKey("token", t.getId())));
        state.getProject().getLighting().getLights().forEach(l -> candidates.add(groupKey("light", l.getId())));
        state.getProject().getTextBoxes().forEach(t -> candidates.add(groupKey("text", t.getId())));
        state.getProject().getOverlays().forEach(o -> candidates.add(groupKey("overlay", o.getId())));
        state.getProject().getImageLayers().forEach(l -> candidates.add(groupKey("layer", l.getId())));
        List<String> result = new ArrayList<>();
        for (String key : candidates) {
            double[] b = groupBounds(key);
            if (b == null) {
                continue;
            }
            // Big image layers only count when fully enclosed; everything else when touched by the rectangle.
            boolean selected = key.startsWith("layer:")
                    ? b[0] >= minX && b[1] >= minY && b[2] <= maxX && b[3] <= maxY
                    : b[2] >= minX && b[0] <= maxX && b[3] >= minY && b[1] <= maxY;
            if (selected) {
                result.add(key);
            }
        }
        return result;
    }

    void strokeGroupItem(GraphicsContext gc, String key, DmProject.CameraState camera, double w, double h) {
        double[] b = groupBounds(key);
        if (b == null) {
            return;
        }
        double zoom = camera.getZoom();
        double x = renderer.worldToScreenX(b[0], w, camera);
        double y = renderer.worldToScreenY(b[1], h, camera);
        if (key.startsWith("light:")) {
            gc.strokeOval(x - 14, y - 14, 28, 28);
        } else {
            gc.strokeRect(x - 2, y - 2, (b[2] - b[0]) * zoom + 4, (b[3] - b[1]) * zoom + 4);
        }
    }

    void drawGroupSelection(GraphicsContext gc) {
        DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
        double w = view.dmFogCanvas.getWidth();
        double h = view.dmFogCanvas.getHeight();
        double zoom = camera.getZoom();
        gc.setLineDashes(8, 6);
        if (!state.getGroupKeys().isEmpty()) {
            gc.setStroke(Color.YELLOW);
            gc.setLineWidth(1.5);
            for (String key : state.getGroupKeys()) {
                strokeGroupItem(gc, key, camera, w, h);
            }
        }
        if (marqueeActive) {
            List<String> inside = keysInMarquee();
            boolean any = !inside.isEmpty();
            Color accent = any ? Color.LIMEGREEN : Color.CYAN;
            double x = renderer.worldToScreenX(Math.min(marqueeStartX, marqueeCurrentX), w, camera);
            double y = renderer.worldToScreenY(Math.min(marqueeStartY, marqueeCurrentY), h, camera);
            double rw = Math.abs(marqueeCurrentX - marqueeStartX) * zoom;
            double rh = Math.abs(marqueeCurrentY - marqueeStartY) * zoom;
            gc.setFill(Color.color(accent.getRed(), accent.getGreen(), accent.getBlue(), any ? 0.22 : 0.12));
            gc.fillRect(x, y, rw, rh);
            gc.setStroke(accent);
            gc.setLineWidth(1.5);
            gc.strokeRect(x, y, rw, rh);
            gc.setLineDashes((double[]) null);
            gc.setLineWidth(2.5);
            for (String key : inside) {
                strokeGroupItem(gc, key, camera, w, h);
            }
            if (any) {
                gc.setFill(accent);
                gc.fillText(String.valueOf(inside.size()), x + 6, y + 16);
            }
        }
        gc.setLineDashes((double[]) null);
    }

    void installNudgeFocusListener(Scene scene) {
        scene.focusOwnerProperty().addListener((obs, oldOwner, owner) -> {
            if (owner != view.dmCanvas) {
                finishNudge();
                host.finishPlayerViewportDrag();
            }
        });
    }

    /**
     * Moves the dragged group. With tokens in it, the first token snaps (unless {@code free}) and the rest keep their
     * offsets; otherwise everything follows the pointer.
     */
    void dragGroup(double worldX, double worldY, boolean free) {
        if (state.getGroupKeys().stream().anyMatch(k -> k.startsWith("token:"))) {
            double[] anchor = groupStartPositions.entrySet().stream()
                    .filter(entry -> entry.getKey().startsWith("token:")).findFirst().orElseThrow().getValue();
            double dx = tokenEditing.snapToken(anchor[0] + worldX - groupPressX, free) - anchor[0];
            double dy = tokenEditing.snapToken(anchor[1] + worldY - groupPressY, free) - anchor[1];
            groupStartPositions.forEach((key, position) -> moveGroupItemTo(key, position[0] + dx, position[1] + dy));
        } else {
            moveGroupBy(worldX - groupLastX, worldY - groupLastY);
            groupLastX = worldX;
            groupLastY = worldY;
        }
    }
}
