package dmmt.app;

import dmmt.model.Tuning;
import dmmt.render.CanvasMapRenderer;
import dmmt.app.editor.EditorState;
import dmmt.app.editor.EditorMath;
import dmmt.app.editor.EditorHistory;
import dmmt.app.editor.EditorTool;
import dmmt.model.DmProject;
import dmmt.render.OverlayTextures;
import javafx.beans.property.DoubleProperty;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.ContextMenu;
import javafx.scene.paint.Color;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Editing effect overlays (spell areas, pen and line strokes): drawing, picking, moving, resizing, styling,
 * deleting and their selection outline.
 * <p>Runs on the JavaFX application thread; edits are recorded through the editor history.
 */
final class OverlayEditing {
    private final EditorState state;
    private final EditorHistory history;
    private final CanvasMapRenderer renderer;
    private final DmMapView view;
    private final MapContextMenu contextMenu;
    private final StatusReporter reporter;
    private final DoubleProperty brushSize;
    private final OverlayControls overlayControls;
    private final ControlsSync controlsSync;
    String overlayColor = Tuning.EFFECT_DEFAULT_COLOR.get();
    double overlayAlpha = Tuning.EFFECT_DEFAULT_OPACITY.get();
    boolean overlayPlayerVisible = true;
    String overlayTexture = OverlayTextures.NONE;
    boolean overlayBorder;
    boolean overlayEmitsLight;
    boolean overlayAboveTokens = true;
    DmProject.OverlayShape draftOverlay;
    double overlayStartX;
    double overlayStartY;
    boolean draggingOverlay;
    boolean resizingOverlay;
    DmProject.OverlayShape overlayDragBefore;
    DmProject.OverlayShape overlayStyleBefore;
    double overlayLastX;
    double overlayLastY;

    OverlayEditing(EditingContext context, DoubleProperty brushSize, OverlayControls overlayControls,
                   ControlsSync controlsSync) {
        this.state = context.state();
        this.history = context.history();
        this.renderer = context.renderer();
        this.view = context.view();
        this.contextMenu = context.contextMenu();
        this.reporter = context.reporter();
        this.brushSize = brushSize;
        this.overlayControls = overlayControls;
        this.controlsSync = controlsSync;
    }

    DmProject.OverlayShape findOverlay(String id) {
        if (id == null) {
            return null;
        }
        return state.getProject().getOverlays().stream().filter(o -> id.equals(o.getId())).findFirst().orElse(null);
    }

    DmProject.OverlayShape cloneOverlay(DmProject.OverlayShape source) {
        return DmProject.OverlayShape.builder()
                .id(source.getId())
                .ownerId(source.getOwnerId())
                .ownerCampaignId(source.getOwnerCampaignId())
                .type(source.getType())
                .x(source.getX())
                .y(source.getY())
                .width(source.getWidth())
                .height(source.getHeight())
                .radius(source.getRadius())
                .strokeWidth(source.getStrokeWidth())
                .points(new ArrayList<>(source.getPoints()))
                .color(source.getColor())
                .alpha(source.getAlpha())
                .playerVisible(source.isPlayerVisible())
                .texture(source.getTexture())
                .border(source.isBorder())
                .emitsLight(source.isEmitsLight())
                .aboveTokens(source.getAboveTokens())
                .build();
    }

    DmProject.OverlayShape cloneOverlayOrNull(DmProject.OverlayShape source) {
        return source == null ? null : cloneOverlay(source);
    }

    /** Sets the overlay to the given state, inserting it if missing, or removes it when shape is null. */
    void applyOverlayState(String id, DmProject.OverlayShape shape) {
        List<DmProject.OverlayShape> overlays = state.getProject().getOverlays();
        int index = -1;
        for (int i = 0; i < overlays.size(); i++) {
            if (id.equals(overlays.get(i).getId())) {
                index = i;
                break;
            }
        }
        if (shape == null) {
            if (index >= 0) {
                overlays.remove(index);
            }
            if (id.equals(state.getSelectedOverlayId())) {
                state.setSelectedOverlayId(null);
            }
            return;
        }
        DmProject.OverlayShape copy = cloneOverlay(shape);
        if (index >= 0) {
            overlays.set(index, copy);
        } else {
            overlays.add(copy);
        }
    }

    void recordOverlayChange(String label, String id, DmProject.OverlayShape before, DmProject.OverlayShape after) {
        DmProject.OverlayShape beforeCopy = cloneOverlayOrNull(before);
        DmProject.OverlayShape afterCopy = cloneOverlayOrNull(after);
        history.push(new EditorHistory.Action(
                label,
                () -> applyOverlayState(id, afterCopy),
                () -> applyOverlayState(id, beforeCopy)
        ));
    }

    void executeOverlayChange(String label, String id, Consumer<DmProject.OverlayShape> mutator) {
        DmProject.OverlayShape shape = findOverlay(id);
        if (shape == null) {
            return;
        }
        DmProject.OverlayShape before = cloneOverlay(shape);
        mutator.accept(shape);
        recordOverlayChange(label, id, before, cloneOverlay(shape));
    }

    void beginOverlayDraw(double worldX, double worldY) {
        double pixelsPerCell = state.getProject().getMap().getGrid().getPixelsPerCell();
        String type = switch (state.getActiveTool()) {
            case AOE_CIRCLE -> "circle";
            case AOE_RECT -> "rect";
            case AOE_PEN -> "pen";
            case AOE_LINE -> "line";
            default -> "brush";
        };
        boolean pen = "pen".equals(type) || "line".equals(type);
        DmProject.OverlayShape shape = DmProject.OverlayShape.builder()
                .id("overlay-" + UUID.randomUUID())
                .type(type)
                .x(worldX)
                .y(worldY)
                .strokeWidth("pen".equals(type) ? Tuning.PEN_WIDTH_CELLS.get() * pixelsPerCell : brushSize.get() * pixelsPerCell)
                .color(overlayColor)
                .alpha(overlayAlpha)
                .playerVisible(overlayPlayerVisible)
                .texture(pen ? OverlayTextures.NONE : overlayTexture)
                .border(!pen && overlayBorder)
                .emitsLight(!pen && overlayEmitsLight)
                .aboveTokens(pen || overlayAboveTokens)
                .build();
        if (isStrokeOverlay(shape)) {
            shape.getPoints().add(worldX);
            shape.getPoints().add(worldY);
            if ("line".equals(type)) {
                shape.getPoints().add(worldX);
                shape.getPoints().add(worldY);
            }
        }
        overlayStartX = worldX;
        overlayStartY = worldY;
        state.setSelectedOverlayId(null);
        state.getProject().getOverlays().add(shape);
        draftOverlay = shape;
    }

    void updateOverlayDraw(double worldX, double worldY) {
        DmProject.OverlayShape shape = draftOverlay;
        switch (shape.getType()) {
            case "circle" -> shape.setRadius(EditorMath.distance(overlayStartX, overlayStartY, worldX, worldY));
            case "rect" -> {
                shape.setX(Math.min(overlayStartX, worldX));
                shape.setY(Math.min(overlayStartY, worldY));
                shape.setWidth(Math.abs(worldX - overlayStartX));
                shape.setHeight(Math.abs(worldY - overlayStartY));
            }
            case "line" -> {
                List<Double> points = shape.getPoints();
                points.set(2, worldX);
                points.set(3, worldY);
            }
            default -> {
                List<Double> points = shape.getPoints();
                double lastX = points.get(points.size() - 2);
                double lastY = points.getLast();
                if (EditorMath.distance(lastX, lastY, worldX, worldY) >= Math.max(2, shape.getStrokeWidth() / 8.0)) {
                    points.add(worldX);
                    points.add(worldY);
                }
            }
        }
    }

    void finishOverlayDraw() {
        DmProject.OverlayShape shape = draftOverlay;
        draftOverlay = null;
        boolean tooSmall = switch (shape.getType()) {
            case "circle" -> shape.getRadius() < 3;
            case "rect" -> shape.getWidth() < 3 || shape.getHeight() < 3;
            case "line" -> EditorMath.distance(shape.getPoints().get(0), shape.getPoints().get(1),
                    shape.getPoints().get(2), shape.getPoints().get(3)) < 3;
            default -> false;
        };
        if (tooSmall) {
            state.getProject().getOverlays().removeIf(o -> o.getId().equals(shape.getId()));
            return;
        }
        state.setSelectedOverlayId(shape.getId());
        recordOverlayChange("Draw effect", shape.getId(), null, cloneOverlay(shape));
    }

    DmProject.OverlayShape pickOverlay(double worldX, double worldY, double zoom) {
        List<DmProject.OverlayShape> overlays = state.getProject().getOverlays();
        double tolerance = Tuning.SHAPE_PICK_RADIUS.get() / Math.max(0.01, zoom);
        for (int i = overlays.size() - 1; i >= 0; i--) {
            DmProject.OverlayShape shape = overlays.get(i);
            boolean hit = switch (shape.getType() == null ? "" : shape.getType()) {
                case "circle" -> EditorMath.distance(worldX, worldY, shape.getX(), shape.getY()) <= shape.getRadius();
                case "rect" -> worldX >= shape.getX() && worldX <= shape.getX() + shape.getWidth()
                        && worldY >= shape.getY() && worldY <= shape.getY() + shape.getHeight();
                case "brush", "pen", "line" -> brushHit(shape, worldX, worldY, shape.getStrokeWidth() / 2.0 + tolerance);
                default -> false;
            };
            if (hit) {
                return shape;
            }
        }
        return null;
    }

    boolean brushHit(DmProject.OverlayShape shape, double worldX, double worldY, double reach) {
        List<Double> points = shape.getPoints();
        int n = points.size() / 2;
        if (n == 1) {
            return EditorMath.distance(worldX, worldY, points.get(0), points.get(1)) <= reach;
        }
        for (int i = 0; i + 1 < n; i++) {
            if (EditorMath.pointToSegmentDistance(worldX, worldY,
                    points.get(2 * i), points.get(2 * i + 1), points.get(2 * i + 2), points.get(2 * i + 3)) <= reach) {
                return true;
            }
        }
        return false;
    }

    static boolean isStrokeOverlay(DmProject.OverlayShape shape) {
        return "brush".equals(shape.getType()) || "pen".equals(shape.getType()) || "line".equals(shape.getType());
    }

    /** Bounds {minX, minY, maxX, maxY} of the point path of a freehand/pen shape, without stroke padding. */
    static double[] pointBounds(DmProject.OverlayShape shape) {
        List<Double> points = shape.getPoints();
        double minX = Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        for (int i = 0; i + 1 < points.size(); i += 2) {
            minX = Math.min(minX, points.get(i));
            maxX = Math.max(maxX, points.get(i));
            minY = Math.min(minY, points.get(i + 1));
            maxY = Math.max(maxY, points.get(i + 1));
        }
        return new double[]{minX, minY, maxX, maxY};
    }

    /** World position of the resize handle: bottom-right corner of the shape's bounds, or null if it has none. */
    static double[] overlayHandle(DmProject.OverlayShape shape) {
        if (shape == null) {
            return null;
        }
        if ("circle".equals(shape.getType())) {
            return new double[]{shape.getX() + shape.getRadius(), shape.getY() + shape.getRadius()};
        }
        if ("rect".equals(shape.getType())) {
            return new double[]{shape.getX() + shape.getWidth(), shape.getY() + shape.getHeight()};
        }
        if (isStrokeOverlay(shape) && shape.getPoints().size() >= 2) {
            double[] b = pointBounds(shape);
            double pad = shape.getStrokeWidth() / 2.0;
            return new double[]{b[2] + pad, b[3] + pad};
        }
        return null;
    }

    boolean isOnOverlayHandle(DmProject.OverlayShape shape, double worldX, double worldY, double zoom) {
        double[] handle = overlayHandle(shape);
        return handle != null && EditorMath.distance(worldX, worldY, handle[0], handle[1]) < Tuning.SHAPE_HANDLE_RADIUS.get() / Math.max(0.01, zoom);
    }

    /** Stretches the shape so that its bottom-right handle follows the mouse; always derived from the state before the drag. */
    void resizeOverlay(DmProject.OverlayShape shape, DmProject.OverlayShape before, double worldX, double worldY) {
        double min = 8;
        switch (before.getType() == null ? "" : before.getType()) {
            case "circle" -> shape.setRadius(Math.max(min / 2, ((worldX - before.getX()) + (worldY - before.getY())) / 2.0));
            case "rect" -> {
                shape.setWidth(Math.max(min, worldX - before.getX()));
                shape.setHeight(Math.max(min, worldY - before.getY()));
            }
            default -> {
                List<Double> original = before.getPoints();
                if (original.size() < 2) {
                    return;
                }
                double[] b = pointBounds(before);
                double stroke = before.getStrokeWidth();
                double extentX = b[2] - b[0];
                double extentY = b[3] - b[1];
                double boxW = extentX + stroke;
                double boxH = extentY + stroke;
                double left = b[0] - stroke / 2.0;
                double top = b[1] - stroke / 2.0;
                double factorX = Math.max(min, worldX - left) / boxW;
                double factorY = Math.max(min, worldY - top) / boxH;
                // Freehand blobs scale as a whole (stroke included) so they do not turn into rings; pen lines keep their width.
                double newStroke = "pen".equals(before.getType()) || "line".equals(before.getType()) ? stroke : stroke * (factorX + factorY) / 2.0;
                double newExtentX = Math.max(0, boxW * factorX - newStroke);
                double newExtentY = Math.max(0, boxH * factorY - newStroke);
                double scaleX = extentX < 1 ? 1 : newExtentX / extentX;
                double scaleY = extentY < 1 ? 1 : newExtentY / extentY;
                double originX = left + newStroke / 2.0;
                double originY = top + newStroke / 2.0;
                shape.setStrokeWidth(newStroke);
                List<Double> points = shape.getPoints();
                for (int i = 0; i + 1 < original.size(); i += 2) {
                    points.set(i, originX + (original.get(i) - b[0]) * scaleX);
                    points.set(i + 1, originY + (original.get(i + 1) - b[1]) * scaleY);
                }
            }
        }
    }

    void translateOverlay(DmProject.OverlayShape shape, double dx, double dy) {
        shape.setX(shape.getX() + dx);
        shape.setY(shape.getY() + dy);
        List<Double> points = shape.getPoints();
        for (int i = 0; i + 1 < points.size(); i += 2) {
            points.set(i, points.get(i) + dx);
            points.set(i + 1, points.get(i + 1) + dy);
        }
    }

    void deleteSelectedOverlay() {
        DmProject.OverlayShape shape = findOverlay(state.getSelectedOverlayId());
        if (shape == null) {
            return;
        }
        DmProject.OverlayShape before = cloneOverlay(shape);
        applyOverlayState(shape.getId(), null);
        recordOverlayChange("Delete effect", before.getId(), before, null);
        reporter.status("Deleted effect.");
    }

    void clearOverlays() {
        if (state.getProject().getOverlays().isEmpty()) {
            return;
        }
        List<DmProject.OverlayShape> backup = new ArrayList<>();
        for (DmProject.OverlayShape shape : state.getProject().getOverlays()) {
            backup.add(cloneOverlay(shape));
        }
        history.execute(
                "Clear effects",
                () -> {
                    state.getProject().getOverlays().clear();
                    state.setSelectedOverlayId(null);
                },
                () -> {
                    state.getProject().getOverlays().clear();
                    for (DmProject.OverlayShape shape : backup) {
                        state.getProject().getOverlays().add(cloneOverlay(shape));
                    }
                }
        );
        reporter.status("Cleared all effects.");
    }

    void syncOverlayControls(DmProject.OverlayShape shape) {
        controlsSync.active = true;
        try {
            overlayControls.colorPicker.setValue(Color.web(shape.getColor()));
            overlayControls.alphaSlider.setValue(shape.getAlpha());
            overlayControls.playerToggle.setSelected(shape.isPlayerVisible());
            overlayTexture = OverlayTextures.normalize(shape.getTexture());
            overlayControls.textureBox.setValue(overlayTexture);
            overlayBorder = shape.isBorder();
            overlayControls.borderToggle.setSelected(overlayBorder);
            overlayEmitsLight = shape.isEmitsLight();
            overlayControls.lightToggle.setSelected(overlayEmitsLight);
            overlayAboveTokens = OverlayTextures.isAboveTokens(shape);
            overlayControls.aboveToggle.setSelected(overlayAboveTokens);
            overlayAlpha = shape.getAlpha();
            overlayPlayerVisible = shape.isPlayerVisible();
        } finally {
            controlsSync.active = false;
        }
    }

    void drawOverlaySelection(GraphicsContext gc) {
        DmProject.OverlayShape shape = findOverlay(state.getSelectedOverlayId());
        if (shape == null) {
            return;
        }
        DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
        double w = view.dmFogCanvas.getWidth();
        double h = view.dmFogCanvas.getHeight();
        double zoom = camera.getZoom();
        gc.setStroke(Color.YELLOW);
        gc.setLineWidth(1.5);
        gc.setLineDashes(8, 6);
        switch (shape.getType()) {
            case "circle" -> {
                double cx = renderer.worldToScreenX(shape.getX(), w, camera);
                double cy = renderer.worldToScreenY(shape.getY(), h, camera);
                double r = shape.getRadius() * zoom;
                gc.strokeOval(cx - r, cy - r, r * 2, r * 2);
            }
            case "rect" -> gc.strokeRect(
                    renderer.worldToScreenX(shape.getX(), w, camera),
                    renderer.worldToScreenY(shape.getY(), h, camera),
                    shape.getWidth() * zoom, shape.getHeight() * zoom);
            default -> {
                List<Double> points = shape.getPoints();
                double minX = Double.MAX_VALUE;
                double minY = Double.MAX_VALUE;
                double maxX = -Double.MAX_VALUE;
                double maxY = -Double.MAX_VALUE;
                for (int i = 0; i + 1 < points.size(); i += 2) {
                    minX = Math.min(minX, points.get(i));
                    maxX = Math.max(maxX, points.get(i));
                    minY = Math.min(minY, points.get(i + 1));
                    maxY = Math.max(maxY, points.get(i + 1));
                }
                double pad = shape.getStrokeWidth() / 2.0;
                gc.strokeRect(
                        renderer.worldToScreenX(minX - pad, w, camera),
                        renderer.worldToScreenY(minY - pad, h, camera),
                        (maxX - minX + 2 * pad) * zoom, (maxY - minY + 2 * pad) * zoom);
            }
        }
        gc.setLineDashes((double[]) null);
        double[] handle = overlayHandle(shape);
        if (handle != null) {
            double hx = renderer.worldToScreenX(handle[0], w, camera);
            double hy = renderer.worldToScreenY(handle[1], h, camera);
            gc.setFill(Color.YELLOW);
            gc.fillRect(hx - 5, hy - 5, 10, 10);
            gc.setStroke(Color.BLACK);
            gc.setLineWidth(1);
            gc.strokeRect(hx - 5, hy - 5, 10, 10);
        }
    }

    void showOverlayContextMenu(DmProject.OverlayShape shape, double screenX, double screenY) {
        String id = shape.getId();
        ContextMenu menu = new ContextMenu();
        CheckMenuItem visible = new CheckMenuItem("Visible to players");
        visible.setSelected(shape.isPlayerVisible());
        visible.setOnAction(e -> {
            boolean value = visible.isSelected();
            executeOverlayChange(value ? "Show effect to players" : "Hide effect from players", id, s -> s.setPlayerVisible(value));
            DmProject.OverlayShape current = findOverlay(id);
            if (current != null) {
                syncOverlayControls(current);
            }
        });
        menu.getItems().add(visible);
        contextMenu.show(menu, screenX, screenY);
    }

    void updateEffectStyleControls() {
        if (overlayControls.textureBox == null) {
            return;
        }
        DmProject.OverlayShape selected = findOverlay(state.getSelectedOverlayId());
        boolean pen = state.getActiveTool() == EditorTool.AOE_PEN || state.getActiveTool() == EditorTool.AOE_LINE
                || selected != null && ("pen".equals(selected.getType()) || "line".equals(selected.getType()));
        overlayControls.textureBox.setDisable(pen);
        overlayControls.borderToggle.setDisable(pen);
        overlayControls.lightToggle.setDisable(pen);
        overlayControls.aboveToggle.setDisable(pen);
    }

    static String toHex(Color color) {
        return String.format(Locale.ROOT, "#%02X%02X%02X",
                (int) Math.round(color.getRed() * 255),
                (int) Math.round(color.getGreen() * 255),
                (int) Math.round(color.getBlue() * 255));
    }

    void drawOverlaySizeLabel(GraphicsContext gc) {
        DmProject.OverlayShape shape = draftOverlay;
        boolean circle = "circle".equals(shape.getType());
        if (!circle && !"rect".equals(shape.getType())) {
            return;
        }
        DmProject.CameraState cam = state.getProject().getViews().getDmCamera();
        double w = view.dmFogCanvas.getWidth();
        double h = view.dmFogCanvas.getHeight();
        double cell = state.getProject().getMap().getGrid().getPixelsPerCell();
        double cx;
        double cy;
        String text;
        if (circle) {
            cx = renderer.worldToScreenX(shape.getX(), w, cam);
            cy = renderer.worldToScreenY(shape.getY(), h, cam);
            text = MapToolIndicators.formatTiles(shape.getRadius() / cell);
        } else {
            cx = renderer.worldToScreenX(shape.getX() + shape.getWidth() / 2.0, w, cam);
            cy = renderer.worldToScreenY(shape.getY() + shape.getHeight() / 2.0, h, cam);
            text = MapToolIndicators.formatTiles(shape.getWidth() / cell) + " x " + MapToolIndicators.formatTiles(shape.getHeight() / cell);
        }
        MapToolIndicators.drawSizeLabel(gc, text, cx, cy);
    }

    /**
     * Select tool press on effects: starts resizing the selected effect at its handle, or selects and starts moving the
     * effect under the cursor. False when the press hit no effect.
     */
    boolean pressOverlayWithSelectTool(double worldX, double worldY, double zoom) {
        DmProject.OverlayShape handleOverlay = findOverlay(state.getSelectedOverlayId());
        if (isOnOverlayHandle(handleOverlay, worldX, worldY, zoom)) {
            state.setSelectedLayer(null);
            state.setSelectedLight(null);
            resizingOverlay = true;
            overlayDragBefore = cloneOverlay(handleOverlay);
            return true;
        }
        DmProject.OverlayShape hitOverlay = pickOverlay(worldX, worldY, zoom);
        if (hitOverlay == null) {
            return false;
        }
        state.setSelectedOverlayId(hitOverlay.getId());
        state.setSelectedLayer(null);
        state.setSelectedLight(null);
        draggingOverlay = true;
        overlayDragBefore = cloneOverlay(hitOverlay);
        overlayLastX = worldX;
        overlayLastY = worldY;
        syncOverlayControls(hitOverlay);
        return true;
    }

    /** Moves or resizes the selected effect while it is dragged; false when no effect drag runs. */
    boolean dragOverlay(double worldX, double worldY) {
        if (draggingOverlay) {
            DmProject.OverlayShape moving = findOverlay(state.getSelectedOverlayId());
            if (moving != null) {
                translateOverlay(moving, worldX - overlayLastX, worldY - overlayLastY);
            }
            overlayLastX = worldX;
            overlayLastY = worldY;
            return true;
        }
        if (resizingOverlay) {
            DmProject.OverlayShape resizing = findOverlay(state.getSelectedOverlayId());
            if (resizing != null && overlayDragBefore != null) {
                resizeOverlay(resizing, overlayDragBefore, worldX, worldY);
            }
            return true;
        }
        return false;
    }

    /** Records a finished move or resize of the selected effect; false when no effect drag ran. */
    boolean finishOverlayDrag() {
        if (draggingOverlay) {
            DmProject.OverlayShape moved = findOverlay(state.getSelectedOverlayId());
            if (moved != null && overlayDragBefore != null
                    && (!EditorMath.same(moved.getX(), overlayDragBefore.getX()) || !EditorMath.same(moved.getY(), overlayDragBefore.getY())
                    || !moved.getPoints().equals(overlayDragBefore.getPoints()))) {
                recordOverlayChange("Move effect", moved.getId(), overlayDragBefore, cloneOverlay(moved));
            }
            draggingOverlay = false;
            overlayDragBefore = null;
            return true;
        }
        if (resizingOverlay) {
            DmProject.OverlayShape resized = findOverlay(state.getSelectedOverlayId());
            if (resized != null && overlayDragBefore != null && !overlayDragBefore.equals(resized)) {
                recordOverlayChange("Resize effect", resized.getId(), overlayDragBefore, cloneOverlay(resized));
            }
            resizingOverlay = false;
            overlayDragBefore = null;
            return true;
        }
        return false;
    }
}
