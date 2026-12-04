package dmmt;

import dmmt.app.editor.EditorMath;
import dmmt.model.DmProject;
import dmmt.model.FogMask;
import dmmt.render.HistoryFeedback;
import dmmt.service.Tuning;
import javafx.scene.Scene;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.input.KeyCode;
import javafx.scene.paint.Color;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import dmmt.model.DaggerheartAdversary;
import dmmt.render.TokenGeometry;
import dmmt.service.DaggerheartAdversaryClipboard;
import dmmt.service.TokenLibraryService;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import javafx.scene.input.Clipboard;
import javafx.scene.input.KeyEvent;

/**
 * The multi-selection on the DM map: group keys, marquee selection, moving and nudging the group with history,
 * deleting it, copy and paste, and drawing the group outline.
 * <p>Runs on the JavaFX application thread; edits are recorded through the editor history.
 */
final class GroupSelection {
    private final DungeonMasterMapToolApplication app;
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
    CopiedItems copiedItems;

    GroupSelection(DungeonMasterMapToolApplication app) {
        this.app = app;
    }

    /** Copied items in the coordinates of the map they came from; survives map switches. */
    static final class CopiedItems {
        final List<DmProject.TokenInstance> tokens = new ArrayList<>();
        final Map<String, DmProject.TokenDefinition> definitions = new LinkedHashMap<>();
        final List<DmProject.LightSource> lights = new ArrayList<>();
        final List<DmProject.OverlayShape> overlays = new ArrayList<>();
        final List<DmProject.TextBox> texts = new ArrayList<>();
        double centerX;
        double centerY;

        boolean isEmpty() {
            return tokens.isEmpty() && lights.isEmpty() && overlays.isEmpty() && texts.isEmpty();
        }
    }

    static String groupKey(String kind, String id) {
        return kind + ":" + id;
    }

    void clearGroup() {
        finishNudge();
        app.state.getGroupKeys().clear();
        draggingGroup = false;
        marqueeActive = false;
        groupStartPositions = null;
        groupFogBefore = null;
    }

    void clearSingleSelection() {
        finishNudge();
        app.state.setSelectedTokenId(null);
        app.state.setSelectedLight(null);
        app.state.setSelectedTextId(null);
        app.state.setSelectedOverlayId(null);
        app.state.setSelectedLayer(null);
    }

    /** Drops group members that no longer exist (deleted, undone, or image layers that got locked). */
    void pruneGroup() {
        app.state.getGroupKeys().removeIf(key -> groupBounds(key) == null);
    }

    void seedGroupFromSingleSelection() {
        if (app.tokenEditing.findToken(app.state.getSelectedTokenId()) != null) app.state.getGroupKeys().add(groupKey("token", app.state.getSelectedTokenId()));
        if (app.state.getSelectedLight() != null && app.lightEditing.findLightById(app.state.getSelectedLight().getId()) != null) {
            app.state.getGroupKeys().add(groupKey("light", app.state.getSelectedLight().getId()));
        }
        if (app.textEditing.findTextBox(app.state.getSelectedTextId()) != null) {
            app.state.getGroupKeys().add(groupKey("text", app.state.getSelectedTextId()));
        }
        if (app.overlayEditing.findOverlay(app.state.getSelectedOverlayId()) != null) {
            app.state.getGroupKeys().add(groupKey("overlay", app.state.getSelectedOverlayId()));
        }
        if (app.state.getSelectedLayer() != null && !app.imageLayers.isImageLayerLocked() && app.imageLayers.findLayerById(app.state.getSelectedLayer().getId()) != null) {
            app.state.getGroupKeys().add(groupKey("layer", app.state.getSelectedLayer().getId()));
        }
    }

    /** Topmost selectable item under the point, in the same priority order as single selection. */
    String pickGroupKey(double worldX, double worldY, double zoom) {
        DmProject.TokenInstance token = app.tokenEditing.pickToken(worldX, worldY);
        if (token != null) return groupKey("token", token.getId());
        DmProject.LightSource light = app.lightEditing.pickNearestLight(worldX, worldY, Tuning.LIGHT_PICK_RADIUS.get() / Math.max(0.01, zoom));
        if (light != null) {
            return groupKey("light", light.getId());
        }
        DmProject.TextBox box = app.textEditing.pickTextBox(worldX, worldY);
        if (box != null) {
            return groupKey("text", box.getId());
        }
        DmProject.OverlayShape overlay = app.overlayEditing.pickOverlay(worldX, worldY, zoom);
        if (overlay != null) {
            return groupKey("overlay", overlay.getId());
        }
        DmProject.ImageLayer layer = app.imageLayers.isImageLayerLocked() ? null : app.imageLayers.pickTopmostLayer(worldX, worldY);
        return layer == null ? null : groupKey("layer", layer.getId());
    }

    boolean onSingleSelectionHandle(double worldX, double worldY, double zoom) {
        if (app.tokenEditing.onTokenHandle(app.tokenEditing.findToken(app.state.getSelectedTokenId()), worldX, worldY, zoom)
                || app.tokenEditing.onTokenRotationHandle(app.tokenEditing.findToken(app.state.getSelectedTokenId()), worldX, worldY, zoom)) return true;
        DmProject.TextBox text = app.state.getProject().isTextLayerVisible() ? app.textEditing.findTextBox(app.state.getSelectedTextId()) : null;
        if (text != null && app.textEditing.pickTextHandle(text, worldX, worldY, zoom) >= 0) {
            return true;
        }
        if (app.overlayEditing.isOnOverlayHandle(app.overlayEditing.findOverlay(app.state.getSelectedOverlayId()), worldX, worldY, zoom)) {
            return true;
        }
        return app.state.getSelectedLayer() != null && !app.imageLayers.isImageLayerLocked()
                && EditorMath.distance(worldX, worldY, app.state.getSelectedLayer().getX() + app.state.getSelectedLayer().getWidth(),
                app.state.getSelectedLayer().getY() + app.state.getSelectedLayer().getHeight()) < Tuning.LAYER_HANDLE_RADIUS.get() / Math.max(0.01, zoom);
    }

    /** Handles Select-tool presses for group selection; returns true when the press was consumed. */
    boolean pressGroupSelection(double worldX, double worldY, double zoom, boolean ctrl) {
        pruneGroup();
        String hit = pickGroupKey(worldX, worldY, zoom);
        if (ctrl) {
            if (hit == null) {
                return true;
            }
            if (app.state.getGroupKeys().isEmpty()) {
                seedGroupFromSingleSelection();
            }
            if (!app.state.getGroupKeys().remove(hit)) {
                app.state.getGroupKeys().add(hit);
            }
            clearSingleSelection();
            app.status(app.state.getGroupKeys().size() + " selected. Drag to move, Del to delete, Ctrl+click to add or remove.");
            return true;
        }
        if (!app.state.getGroupKeys().isEmpty()) {
            if (hit != null && app.state.getGroupKeys().contains(hit)) {
                draggingGroup = true;
                groupLastX = worldX;
                groupLastY = worldY;
                groupPressX = worldX;
                groupPressY = worldY;
                groupStartPositions = captureGroupPositions();
                groupFogBefore = app.tokenEditing.movesFogLight(app.state.getGroupKeys()) ? app.editorHistory.snapshotFog() : null;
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

    static String keyId(String key) {
        return key.substring(key.indexOf(':') + 1);
    }

    double[] groupPosition(String key) {
        String id = keyId(key);
        if (key.startsWith("token:")) {
            DmProject.TokenInstance token = app.tokenEditing.findToken(id);
            return token == null ? null : new double[]{token.getX(), token.getY()};
        }
        if (key.startsWith("light:")) {
            DmProject.LightSource light = app.lightEditing.findLightById(id);
            return light == null ? null : new double[]{light.getX(), light.getY()};
        }
        if (key.startsWith("text:")) {
            DmProject.TextBox box = app.textEditing.findTextBox(id);
            return box == null ? null : box.isRoomLabel()
                    ? new double[]{box.getX(), box.getY(), box.isRoomLabelAnchored() ? 1 : 0,
                    box.getRoomLabelCenterX(), box.getRoomLabelCenterY()}
                    : new double[]{box.getX(), box.getY()};
        }
        if (key.startsWith("overlay:")) {
            DmProject.OverlayShape shape = app.overlayEditing.findOverlay(id);
            return shape == null ? null : new double[]{shape.getX(), shape.getY()};
        }
        DmProject.ImageLayer layer = app.imageLayers.findLayerById(id);
        return layer == null ? null : new double[]{layer.getX(), layer.getY()};
    }

    Map<String, double[]> captureGroupPositions() {
        return capturePositions(app.state.getGroupKeys());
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
        for (String key : app.state.getGroupKeys()) {
            double[] p = groupPosition(key);
            if (p != null) {
                moveGroupItemTo(key, p[0] + dx, p[1] + dy);
            }
        }
    }

    void moveGroupItemTo(String key, double x, double y) {
        String id = keyId(key);
        if (key.startsWith("token:")) {
            DmProject.TokenInstance token = app.tokenEditing.findToken(id);
            if (token != null) { token.setX(x); token.setY(y); }
        } else if (key.startsWith("light:")) {
            DmProject.LightSource light = app.lightEditing.findLightById(id);
            if (light != null) {
                light.setX(x);
                light.setY(y);
            }
        } else if (key.startsWith("text:")) {
            DmProject.TextBox box = app.textEditing.findTextBox(id);
            if (box != null) {
                if (!EditorMath.same(box.getX(), x) || !EditorMath.same(box.getY(), y)) {
                    box.setRoomLabelAnchored(false);
                }
                box.setX(x);
                box.setY(y);
            }
        } else if (key.startsWith("overlay:")) {
            DmProject.OverlayShape shape = app.overlayEditing.findOverlay(id);
            if (shape != null) {
                app.overlayEditing.translateOverlay(shape, x - shape.getX(), y - shape.getY());
            }
        } else {
            DmProject.ImageLayer layer = app.imageLayers.findLayerById(id);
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
            FogMask.Snapshot fogAfter = fogBefore == null ? null : app.editorHistory.snapshotFog();
            if (fogAfter == null || fogBefore.sameBits(fogAfter)) {
                return;
            }
        }
        Runnable redo = () -> after.forEach(this::restoreGroupPosition);
        Runnable undo = () -> before.forEach(this::restoreGroupPosition);
        if (fogBefore != null) {
            app.editorHistory.recordWithFog("Move selection", fogBefore, redo, undo);
        } else {
            app.editorHistory.record("Move selection", redo, undo);
        }
    }

    void restoreGroupPosition(String key, double[] position) {
        moveGroupItemTo(key, position[0], position[1]);
        if (key.startsWith("text:") && position.length >= 5) {
            DmProject.TextBox box = app.textEditing.findTextBox(keyId(key));
            if (box != null) {
                box.setRoomLabelAnchored(position[2] != 0);
                box.setRoomLabelCenterX(position[3]);
                box.setRoomLabelCenterY(position[4]);
            }
        }
    }

    Set<String> selectedMovementKeys() {
        Set<String> keys = new LinkedHashSet<>(app.state.getGroupKeys());
        if (keys.isEmpty()) {
            if (app.state.getSelectedTokenId() != null) keys.add(groupKey("token", app.state.getSelectedTokenId()));
            if (app.state.getSelectedLight() != null) {
                keys.add(groupKey("light", app.state.getSelectedLight().getId()));
            }
            if (app.state.getSelectedTextId() != null) {
                keys.add(groupKey("text", app.state.getSelectedTextId()));
            }
            if (app.state.getSelectedOverlayId() != null) {
                keys.add(groupKey("overlay", app.state.getSelectedOverlayId()));
            }
            if (app.state.getSelectedLayer() != null) {
                keys.add(groupKey("layer", app.state.getSelectedLayer().getId()));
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
        if (app.dmCanvas.getScene() == null || app.dmCanvas.getScene().getFocusOwner() != app.dmCanvas
                || (app.dmCanvas.getScene().getWindow() != null && !app.dmCanvas.getScene().getWindow().isFocused())
                || event.isControlDown() || event.isAltDown() || event.isMetaDown()
                || app.textEditing.editingTextId != null
                || (app.textEditing.textEditor != null && app.textEditing.textEditor.isShowing())
                || app.canvas.interactionInProgress() || draggingGroup || marqueeActive || app.canvas.canvasMouseDown
                || app.canvas.pingArmed || app.playerWindow.laserActive || app.canvas.laserToolActive) {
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
            nudgeFogBefore = app.tokenEditing.movesFogLight(keys) ? app.editorHistory.snapshotFog() : null;
        }
        nudgeArrowKeys.add(code);
        double step = app.state.getProject().getMap().getGrid().getPixelsPerCell() * (event.isShiftDown() ? 1.0 : 0.1);
        double dx = code == KeyCode.LEFT ? -step : code == KeyCode.RIGHT ? step : 0;
        double dy = code == KeyCode.UP ? -step : code == KeyCode.DOWN ? step : 0;
        for (String key : keys) {
            double[] position = groupPosition(key);
            moveGroupItemTo(key, position[0] + dx, position[1] + dy);
        }
        // Rotation transforms the model itself; world axes already match the displayed DM axes.
        app.updateWorkspaceLighting();
        if (app.remoteWorkspace.remoteWorkspaceReplica == null) {
            app.editorHistory.bumpVersion();
        }
        app.lastInputNanos = System.nanoTime();
        app.renderDm();
        app.playerWindow.renderPlayer();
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
        app.textEditing.commitTextEdit();
        List<String> keys = new ArrayList<>(app.state.getGroupKeys());
        Map<String, Object> backups = new LinkedHashMap<>();
        for (String key : keys) {
            String id = keyId(key);
            if (key.startsWith("token:")) {
                backups.put(key, TokenEditing.cloneToken(app.tokenEditing.findToken(id)));
            } else if (key.startsWith("light:")) {
                backups.put(key, LightEditing.cloneLight(app.lightEditing.findLightById(id)));
            } else if (key.startsWith("text:")) {
                backups.put(key, app.textEditing.cloneText(app.textEditing.findTextBox(id)));
            } else if (key.startsWith("overlay:")) {
                backups.put(key, app.overlayEditing.cloneOverlay(app.overlayEditing.findOverlay(id)));
            } else {
                backups.put(key, ImageLayerEditing.cloneLayer(app.imageLayers.findLayerById(id)));
            }
        }
        Runnable redo = () -> {
            for (String key : keys) {
                String id = keyId(key);
                if (key.startsWith("token:")) {
                    app.tokenEditing.applyTokenState(id, null);
                } else if (key.startsWith("light:")) {
                    app.state.getProject().getLighting().getLights().removeIf(l -> id.equals(l.getId()));
                } else if (key.startsWith("text:")) {
                    app.textEditing.applyTextState(id, null);
                } else if (key.startsWith("overlay:")) {
                    app.overlayEditing.applyOverlayState(id, null);
                } else {
                    app.state.getProject().getImageLayers().removeIf(l -> id.equals(l.getId()));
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
                    app.tokenEditing.applyTokenState(id, (DmProject.TokenInstance) entry.getValue());
                } else if (key.startsWith("light:")) {
                    if (app.lightEditing.findLightById(id) == null) {
                        app.state.getProject().getLighting().getLights().add(LightEditing.cloneLight((DmProject.LightSource) entry.getValue()));
                    }
                } else if (key.startsWith("text:")) {
                    app.textEditing.applyTextState(id, (DmProject.TextBox) entry.getValue());
                } else if (key.startsWith("overlay:")) {
                    app.overlayEditing.applyOverlayState(id, (DmProject.OverlayShape) entry.getValue());
                } else if (app.imageLayers.findLayerById(id) == null) {
                    app.state.getProject().getImageLayers().add(ImageLayerEditing.cloneLayer((DmProject.ImageLayer) entry.getValue()));
                }
            }
            app.state.getGroupKeys().clear();
            app.state.getGroupKeys().addAll(keys);
        };
        int count = keys.size();
        app.editorHistory.executeWithFog("Delete selection", redo, undo);
        app.status("Deleted " + count + " selected items.");
    }

    /** World bounds {minX, minY, maxX, maxY} of a group member, or null when it no longer exists / is not selectable. */
    double[] groupBounds(String key) {
        String id = keyId(key);
        if (key.startsWith("token:")) {
            DmProject.TokenInstance token = app.tokenEditing.findToken(id);
            if (token == null) return null;
            double r = TokenGeometry.halfExtent(app.state.getProject(), token);
            return new double[]{token.getX() - r, token.getY() - r, token.getX() + r, token.getY() + r};
        }
        if (key.startsWith("light:")) {
            DmProject.LightSource light = app.lightEditing.findLightById(id);
            return light == null ? null : new double[]{light.getX(), light.getY(), light.getX(), light.getY()};
        }
        if (key.startsWith("text:")) {
            DmProject.TextBox box = app.state.getProject().isTextLayerVisible() ? app.textEditing.findTextBox(id) : null;
            return box == null ? null
                    : new double[]{box.getX(), box.getY(), box.getX() + box.getWidth(), box.getY() + box.getHeight()};
        }
        if (key.startsWith("overlay:")) {
            DmProject.OverlayShape shape = app.overlayEditing.findOverlay(id);
            if (shape == null) {
                return null;
            }
            HistoryFeedback.Target bounds = HistoryFeedback.overlayBounds(shape);
            return bounds == null ? null : new double[]{bounds.x1(), bounds.y1(), bounds.x2(), bounds.y2()};
        }
        DmProject.ImageLayer layer = app.imageLayers.isImageLayerLocked() ? null : app.imageLayers.findLayerById(id);
        return layer == null ? null
                : new double[]{layer.getX(), layer.getY(), layer.getX() + layer.getWidth(), layer.getY() + layer.getHeight()};
    }

    void selectInMarquee() {
        double zoom = Math.max(0.01, app.state.getProject().getViews().getDmCamera().getZoom());
        if (Math.abs(marqueeCurrentX - marqueeStartX) < Tuning.MARQUEE_MIN_DRAG.get() / zoom
                && Math.abs(marqueeCurrentY - marqueeStartY) < Tuning.MARQUEE_MIN_DRAG.get() / zoom) {
            return;
        }
        app.state.getGroupKeys().clear();
        app.state.getGroupKeys().addAll(keysInMarquee());
        if (!app.state.getGroupKeys().isEmpty()) {
            app.status(app.state.getGroupKeys().size() + " selected. Drag to move, Del to delete, Ctrl+click to add or remove.");
        }
    }

    List<String> keysInMarquee() {
        double minX = Math.min(marqueeStartX, marqueeCurrentX);
        double maxX = Math.max(marqueeStartX, marqueeCurrentX);
        double minY = Math.min(marqueeStartY, marqueeCurrentY);
        double maxY = Math.max(marqueeStartY, marqueeCurrentY);
        List<String> candidates = new ArrayList<>();
        app.state.getProject().getTokens().forEach(t -> candidates.add(groupKey("token", t.getId())));
        app.state.getProject().getLighting().getLights().forEach(l -> candidates.add(groupKey("light", l.getId())));
        app.state.getProject().getTextBoxes().forEach(t -> candidates.add(groupKey("text", t.getId())));
        app.state.getProject().getOverlays().forEach(o -> candidates.add(groupKey("overlay", o.getId())));
        app.state.getProject().getImageLayers().forEach(l -> candidates.add(groupKey("layer", l.getId())));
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
        double x = app.renderer.worldToScreenX(b[0], w, camera);
        double y = app.renderer.worldToScreenY(b[1], h, camera);
        if (key.startsWith("light:")) {
            gc.strokeOval(x - 14, y - 14, 28, 28);
        } else {
            gc.strokeRect(x - 2, y - 2, (b[2] - b[0]) * zoom + 4, (b[3] - b[1]) * zoom + 4);
        }
    }

    void drawGroupSelection(GraphicsContext gc) {
        DmProject.CameraState camera = app.state.getProject().getViews().getDmCamera();
        double w = app.dmFogCanvas.getWidth();
        double h = app.dmFogCanvas.getHeight();
        double zoom = camera.getZoom();
        gc.setLineDashes(8, 6);
        if (!app.state.getGroupKeys().isEmpty()) {
            gc.setStroke(Color.YELLOW);
            gc.setLineWidth(1.5);
            for (String key : app.state.getGroupKeys()) {
                strokeGroupItem(gc, key, camera, w, h);
            }
        }
        if (marqueeActive) {
            List<String> inside = keysInMarquee();
            boolean any = !inside.isEmpty();
            Color accent = any ? Color.LIMEGREEN : Color.CYAN;
            double x = app.renderer.worldToScreenX(Math.min(marqueeStartX, marqueeCurrentX), w, camera);
            double y = app.renderer.worldToScreenY(Math.min(marqueeStartY, marqueeCurrentY), h, camera);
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

    /** Keys of the copyable items (lights, text boxes, effect shapes) in the current selection. */
    List<String> copyableKeys() {
        pruneGroup();
        List<String> keys = new ArrayList<>(app.state.getGroupKeys());
        if (keys.isEmpty()) {
            if (app.tokenEditing.findToken(app.state.getSelectedTokenId()) != null) {
                keys.add(groupKey("token", app.state.getSelectedTokenId()));
            }
            if (app.state.getSelectedLight() != null && app.lightEditing.findLightById(app.state.getSelectedLight().getId()) != null) {
                keys.add(groupKey("light", app.state.getSelectedLight().getId()));
            }
            if (app.textEditing.findTextBox(app.state.getSelectedTextId()) != null) {
                keys.add(groupKey("text", app.state.getSelectedTextId()));
            }
            if (app.overlayEditing.findOverlay(app.state.getSelectedOverlayId()) != null) {
                keys.add(groupKey("overlay", app.state.getSelectedOverlayId()));
            }
        }
        keys.removeIf(key -> key.startsWith("layer:"));
        return keys;
    }

    boolean copySelection() {
        List<String> keys = copyableKeys();
        if (keys.isEmpty()) {
            app.status("Select tokens, lights, effects or text boxes first, then copy them with Ctrl+C.");
            return false;
        }
        CopiedItems content = new CopiedItems();
        double minX = Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        for (String key : keys) {
            String id = keyId(key);
            if (key.startsWith("token:")) {
                DmProject.TokenInstance token = app.tokenEditing.findToken(id);
                DmProject.TokenInstance copy = TokenEditing.cloneToken(token);
                if (app.tokenEditing.isAdversary(token)) {
                    copy.setPlayerVisible(false);
                    copy.setConditions(new ArrayList<>());
                    copy.setAdversaryState(new DaggerheartAdversary.CombatState(0, 0, 0, false));
                }
                content.tokens.add(copy);
                content.definitions.put(token.getDefinitionId(),
                        TokenLibraryService.copy(app.state.getProject().getTokenDefinitions().get(token.getDefinitionId())));
            } else if (key.startsWith("light:")) {
                content.lights.add(LightEditing.cloneLight(app.lightEditing.findLightById(id)));
            } else if (key.startsWith("text:")) {
                content.texts.add(app.textEditing.cloneText(app.textEditing.findTextBox(id)));
            } else {
                content.overlays.add(app.overlayEditing.cloneOverlay(app.overlayEditing.findOverlay(id)));
            }
            double[] bounds = groupBounds(key);
            if (bounds != null) {
                minX = Math.min(minX, bounds[0]);
                minY = Math.min(minY, bounds[1]);
                maxX = Math.max(maxX, bounds[2]);
                maxY = Math.max(maxY, bounds[3]);
            }
        }
        content.centerX = (minX + maxX) / 2.0;
        content.centerY = (minY + maxY) / 2.0;
        copiedItems = content;
        // A leftover adversary export on the system clipboard would otherwise win over the copied tokens when pasting.
        Clipboard.getSystemClipboard().clear();
        app.status("Copied " + keys.size() + (keys.size() == 1 ? " item" : " items")
                + ". Paste with Ctrl+V, also on another map.");
        return true;
    }

    /** Pastes the copied items centered on the cursor as one undo step. */
    boolean pasteSelection() {
        String systemText = Clipboard.getSystemClipboard().getString();
        if (systemText != null && systemText.contains(DaggerheartAdversaryClipboard.FORMAT)) {
            app.tokenEditing.pasteAdversary(systemText);
            return true;
        }
        CopiedItems content = copiedItems;
        if (content == null || content.isEmpty()) {
            return false;
        }
        app.textEditing.commitTextEdit();
        if (!content.texts.isEmpty() && !app.state.getProject().isTextLayerVisible()) {
            app.textEditing.setTextLayerVisible(true);
        }
        DmProject.CameraState camera = app.state.getProject().getViews().getDmCamera();
        double targetDx = (app.canvas.hoverInsideCanvas ? app.canvas.hoverWorldX : camera.getX()) - content.centerX;
        double targetDy = (app.canvas.hoverInsideCanvas ? app.canvas.hoverWorldY : camera.getY()) - content.centerY;
        double dx = content.tokens.isEmpty() ? targetDx : app.tokenEditing.snapToken(targetDx, false);
        double dy = content.tokens.isEmpty() ? targetDy : app.tokenEditing.snapToken(targetDy, false);

        List<DmProject.LightSource> lights = new ArrayList<>();
        for (DmProject.LightSource source : content.lights) {
            DmProject.LightSource copy = LightEditing.cloneLight(source);
            copy.setId("light-" + UUID.randomUUID());
            copy.setX(copy.getX() + dx);
            copy.setY(copy.getY() + dy);
            lights.add(copy);
        }
        List<DmProject.OverlayShape> overlays = new ArrayList<>();
        for (DmProject.OverlayShape source : content.overlays) {
            DmProject.OverlayShape copy = app.overlayEditing.cloneOverlay(source);
            copy.setId("overlay-" + UUID.randomUUID());
            app.overlayEditing.translateOverlay(copy, dx, dy);
            overlays.add(copy);
        }
        List<DmProject.TextBox> texts = new ArrayList<>();
        for (DmProject.TextBox source : content.texts) {
            DmProject.TextBox copy = app.textEditing.cloneText(source);
            copy.setRoomLabelAnchored(false);
            copy.setId("text-" + UUID.randomUUID());
            copy.setX(copy.getX() + dx);
            copy.setY(copy.getY() + dy);
            texts.add(copy);
        }

        List<DmProject.TokenInstance> tokens = new ArrayList<>();
        Map<String, DmProject.TokenDefinition> adversaryDefinitions = new LinkedHashMap<>();
        for (DmProject.TokenInstance source : content.tokens) {
            var copy = TokenEditing.cloneToken(source);
            copy.setId(UUID.randomUUID().toString());
            DmProject.TokenDefinition sourceDefinition = content.definitions.get(source.getDefinitionId());
            if (sourceDefinition != null && sourceDefinition.getAdversary() != null) {
                // Each adversary token owns its definition; the copy keeps the original's color, shape and artwork.
                DmProject.TokenDefinition own = TokenLibraryService.copy(sourceDefinition);
                own.setId("adversary:" + UUID.randomUUID());
                adversaryDefinitions.put(own.getId(), own);
                copy.setDefinitionId(own.getId());
                copy.setPlayerVisible(false);
                copy.setConditions(new ArrayList<>());
                copy.setAdversaryState(new DaggerheartAdversary.CombatState(0, 0, 0, false));
            }
            if (copy.getLight() != null) {
                copy.getLight().setId(DmProject.tokenLightId(copy.getId()));
            }
            if (copy.getEquipmentLight() != null) copy.getEquipmentLight().setId("equipment-torch-" + copy.getId());
            copy.setX(copy.getX() + dx);
            copy.setY(copy.getY() + dy);
            tokens.add(copy);
        }

        Runnable redo = () -> {
            content.definitions.forEach((id, definition) -> {
                if (definition.getAdversary() == null) app.state.getProject().getTokenDefinitions().putIfAbsent(id,
                        TokenLibraryService.copy(definition));
            });
            adversaryDefinitions.forEach((id, definition) -> app.state.getProject().getTokenDefinitions().put(id,
                    TokenLibraryService.copy(definition)));
            tokens.forEach(token -> app.tokenEditing.applyTokenState(token.getId(), token));
            for (DmProject.LightSource light : lights) {
                if (app.lightEditing.findLightById(light.getId()) == null) {
                    app.state.getProject().getLighting().getLights().add(LightEditing.cloneLight(light));
                }
            }
            overlays.forEach(shape -> app.overlayEditing.applyOverlayState(shape.getId(), shape));
            texts.forEach(box -> app.textEditing.applyTextState(box.getId(), box));
        };
        Runnable undo = () -> {
            tokens.forEach(token -> app.tokenEditing.applyTokenState(token.getId(), null));
            lights.forEach(light -> app.state.getProject().getLighting().getLights()
                    .removeIf(l -> light.getId().equals(l.getId())));
            overlays.forEach(shape -> app.overlayEditing.applyOverlayState(shape.getId(), null));
            texts.forEach(box -> app.textEditing.applyTextState(box.getId(), null));
            pruneGroup();
        };
        app.editorHistory.executeWithFog("Paste", redo, undo);

        clearGroup();
        clearSingleSelection();
        List<String> pasted = new ArrayList<>();
        tokens.forEach(t -> pasted.add(groupKey("token", t.getId())));
        lights.forEach(l -> pasted.add(groupKey("light", l.getId())));
        overlays.forEach(o -> pasted.add(groupKey("overlay", o.getId())));
        texts.forEach(t -> pasted.add(groupKey("text", t.getId())));
        if (pasted.size() == 1) {
            if (!tokens.isEmpty()) {
                app.state.setSelectedTokenId(tokens.get(0).getId());
            } else if (!lights.isEmpty()) {
                app.state.setSelectedLight(app.lightEditing.findLightById(lights.get(0).getId()));
            } else if (!overlays.isEmpty()) {
                app.state.setSelectedOverlayId(overlays.get(0).getId());
            } else {
                app.state.setSelectedTextId(texts.get(0).getId());
                app.textEditing.syncTextControls(app.textEditing.findTextBox(app.state.getSelectedTextId()));
            }
        } else {
            app.state.getGroupKeys().addAll(pasted);
        }
        app.status("Pasted " + pasted.size() + (pasted.size() == 1 ? " item." : " items."));
        return true;
    }

    void installNudgeFocusListener(Scene scene) {
        scene.focusOwnerProperty().addListener((obs, oldOwner, owner) -> {
            if (owner != app.dmCanvas) {
                finishNudge();
                app.playerViewport.finishPlayerViewportDrag();
            }
        });
    }

    /**
     * Moves the dragged group. With tokens in it, the first token snaps (unless {@code free}) and the rest keep their
     * offsets; otherwise everything follows the pointer.
     */
    void dragGroup(double worldX, double worldY, boolean free) {
        if (app.state.getGroupKeys().stream().anyMatch(k -> k.startsWith("token:"))) {
            double[] anchor = groupStartPositions.entrySet().stream()
                    .filter(entry -> entry.getKey().startsWith("token:")).findFirst().orElseThrow().getValue();
            double dx = app.tokenEditing.snapToken(anchor[0] + worldX - groupPressX, free) - anchor[0];
            double dy = app.tokenEditing.snapToken(anchor[1] + worldY - groupPressY, free) - anchor[1];
            groupStartPositions.forEach((key, position) -> moveGroupItemTo(key, position[0] + dx, position[1] + dy));
        } else {
            moveGroupBy(worldX - groupLastX, worldY - groupLastY);
            groupLastX = worldX;
            groupLastY = worldY;
        }
    }
}
