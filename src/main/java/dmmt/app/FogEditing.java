package dmmt.app;

import dmmt.app.editor.EditorHistory;
import dmmt.app.editor.EditorMath;
import dmmt.app.editor.EditorState;
import dmmt.app.editor.EditorTool;
import dmmt.model.DmProject;
import dmmt.model.FogMask;
import dmmt.render.CanvasMapRenderer;
import dmmt.service.RoomFillService;
import javafx.beans.property.DoubleProperty;
import javafx.scene.Scene;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.input.KeyCode;
import javafx.scene.paint.Color;
import java.util.BitSet;
import javafx.scene.input.KeyEvent;

/**
 * Editing fog of war: the reveal and hide brushes and rectangles, filling and clearing all fog, revealing a room
 * up to its walls and doors, and the room preview.
 * <p>Runs on the JavaFX application thread; edits are recorded through the editor history with fog snapshots.
 */
final class FogEditing {
    private final EditorState state;
    private final EditorHistory history;
    private final CanvasMapRenderer renderer;
    private final DmMapView view;
    private final MapPointer pointer;
    private final StatusReporter reporter;
    private final DoubleProperty brushSize;
    private final TextEditing textEditing;
    /** Brings the DM controls in line with the open map after the fog was switched on or off. */
    private final Runnable syncControls;
    boolean fogDragging;
    double fogDragStartWorldX;
    double fogDragStartWorldY;
    double fogLastWorldX;
    double fogLastWorldY;
    double fogCurrentWorldX;
    double fogCurrentWorldY;
    FogMask.Snapshot fogBeforeSnapshot;
    BitSet roomBarrier;
    long roomBarrierSignature;
    RoomFillService.Result roomPreview;
    boolean roomHidePreview;

    FogEditing(EditingContext context, DoubleProperty brushSize, TextEditing textEditing, Runnable syncControls) {
        this.state = context.state();
        this.history = context.history();
        this.renderer = context.renderer();
        this.view = context.view();
        this.pointer = context.pointer();
        this.reporter = context.reporter();
        this.brushSize = brushSize;
        this.textEditing = textEditing;
        this.syncControls = syncControls;
    }

    double brushRadiusWorld() {
        return brushSize.get() * state.getProject().getMap().getGrid().getPixelsPerCell() / 2.0;
    }

    void paintBrushSegment(FogMask mask, double fromX, double fromY, double toX, double toY) {
        double radius = brushRadiusWorld();
        double length = EditorMath.distance(fromX, fromY, toX, toY);
        double step = Math.max(mask.getCellSize(), radius / 2.0);
        int steps = Math.max(1, (int) Math.ceil(length / step));
        for (int i = 1; i <= steps; i++) {
            double t = (double) i / steps;
            mask.applyCircle(fromX + (toX - fromX) * t, fromY + (toY - fromY) * t, radius, state.getActiveTool().reveal());
        }
    }

    void fillFog(boolean reveal) {
        FogMask mask = state.getProject().getFog().getMask();
        if (mask == null) {
            return;
        }
        FogMask.Snapshot before = mask.snapshot();
        mask.applyRect(mask.getOriginX(), mask.getOriginY(), mask.getWidth(), mask.getHeight(), reveal);
        FogMask.Snapshot after = mask.snapshot();
        if (!before.sameBits(after)) {
            history.record(reveal ? "Reveal all fog" : "Hide all fog", () -> history.restoreFog(after), () -> history.restoreFog(before));
        }
        reporter.status(reveal ? "Revealed the whole map." : "Covered the whole map with fog.");
    }

    void setFogEnabled(boolean enabled) {
        state.getProject().getFog().setEnabled(enabled);
        syncControls.run();
    }

    RoomFillService.Result roomAt(double worldX, double worldY) {
        FogMask mask = state.getProject().getFog().getMask();
        if (mask == null) {
            return null;
        }
        long signature = RoomFillService.geometrySignature(mask, state.getProject().getWalls(), state.getProject().getInteractables());
        if (roomBarrier == null || signature != roomBarrierSignature) {
            roomBarrier = RoomFillService.buildBarrier(mask, state.getProject().getWalls(), state.getProject().getInteractables());
            roomBarrierSignature = signature;
            roomPreview = null;
        }
        int col = (int) Math.floor((worldX - mask.getOriginX()) / mask.getCellSize());
        int row = (int) Math.floor((worldY - mask.getOriginY()) / mask.getCellSize());
        if (col < 0 || row < 0 || col >= mask.getCols() || row >= mask.getRows()) {
            return new RoomFillService.Result(new BitSet(), false);
        }
        int index = row * mask.getCols() + col;
        if (roomPreview != null && !roomBarrier.get(index) && roomPreview.cells().get(index)) {
            return roomPreview;
        }
        roomPreview = RoomFillService.fill(mask, roomBarrier, worldX, worldY);
        return roomPreview;
    }

    void revealRoomAt(double worldX, double worldY, boolean reveal) {
        if (!state.getProject().getFog().isEnabled()) {
            reporter.status("Fog is off. Turn fog on to edit it.");
            return;
        }
        FogMask mask = state.getProject().getFog().getMask();
        RoomFillService.Result room = mask == null ? null : roomAt(worldX, worldY);
        if (room == null || room.isEmpty()) {
            reporter.status("Click inside a room, not on a wall.");
            return;
        }
        FogMask.Snapshot before = mask.snapshot();
        mask.applyCells(room.cells().stream().toArray(), reveal);
        FogMask.Snapshot after = mask.snapshot();
        if (!before.sameBits(after)) {
            history.record(reveal ? "Reveal room" : "Hide room", () -> history.restoreFog(after), () -> history.restoreFog(before));
        }
        String verb = reveal ? "Revealed" : "Covered";
        reporter.status(room.leaked()
                ? verb + " an area that is not closed off — check for gaps in the walls."
                : verb + " the room.");
    }

    void drawRoomPreview(GraphicsContext gc) {
        FogMask mask = state.getProject().getFog().getMask();
        boolean labelPreview = state.getActiveTool() == EditorTool.ROOM_LABEL;
        if (!pointer.hoverInsideCanvas || (labelPreview && !pointer.geometryPreviewHover) || mask == null
                || textEditing.editingTextId != null || pointer.pingArmed || pointer.laserToolActive
                || pointer.panningDmCamera || (!labelPreview && !state.getProject().getFog().isEnabled())) {
            return;
        }
        RoomFillService.Result room = roomAt(pointer.hoverWorldX, pointer.hoverWorldY);
        if (room == null || room.isEmpty()) {
            return;
        }
        DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
        double w = view.dmFogCanvas.getWidth();
        double h = view.dmFogCanvas.getHeight();
        CanvasMapRenderer.WorldPoint topLeft = renderer.screenToWorld(0, 0, w, h, camera);
        CanvasMapRenderer.WorldPoint bottomRight = renderer.screenToWorld(w, h, w, h, camera);
        double cell = mask.getCellSize();
        int cols = mask.getCols();
        int minCol = Math.max(0, (int) Math.floor((Math.min(topLeft.x(), bottomRight.x()) - mask.getOriginX()) / cell));
        int maxCol = Math.min(cols - 1, (int) Math.floor((Math.max(topLeft.x(), bottomRight.x()) - mask.getOriginX()) / cell));
        int minRow = Math.max(0, (int) Math.floor((Math.min(topLeft.y(), bottomRight.y()) - mask.getOriginY()) / cell));
        int maxRow = Math.min(mask.getRows() - 1, (int) Math.floor((Math.max(topLeft.y(), bottomRight.y()) - mask.getOriginY()) / cell));
        gc.setFill(labelPreview ? Color.web("#429BFF", 0.3) : roomHidePreview ? Color.web("#FF8A7A", 0.3)
                : room.leaked() ? Color.web("#FFB020", 0.35) : Color.web("#7CFFB2", 0.3));
        BitSet cells = room.cells();
        double cellScreen = cell * camera.getZoom();
        for (int row = minRow; row <= maxRow; row++) {
            double y = renderer.worldToScreenY(mask.getOriginY() + row * cell, h, camera);
            int col = minCol;
            while (col <= maxCol) {
                if (!cells.get(row * cols + col)) {
                    col++;
                    continue;
                }
                int runStart = col;
                while (col <= maxCol && cells.get(row * cols + col)) {
                    col++;
                }
                double x = renderer.worldToScreenX(mask.getOriginX() + runStart * cell, w, camera);
                gc.fillRect(x, y, (col - runStart) * cellScreen + 0.5, cellScreen + 0.5);
            }
        }
    }

    void installRoomPreviewKeyFilter(Scene scene) {
        scene.addEventFilter(KeyEvent.ANY, event -> {
            if (event.getEventType() == KeyEvent.KEY_PRESSED
                    || event.getEventType() == KeyEvent.KEY_RELEASED) {
                roomHidePreview = event.getCode() == KeyCode.SHIFT
                        ? event.getEventType() == KeyEvent.KEY_PRESSED
                        : event.isShiftDown();
            }
        });
    }

    /** Starts a reveal or hide stroke at the pressed point; a brush paints its first dab right away. */
    void beginStroke(double worldX, double worldY) {
        if (!state.getProject().getFog().isEnabled()) {
            reporter.status("Fog is off. Turn fog on to edit it.");
            return;
        }
        FogMask mask = state.getProject().getFog().getMask();
        if (mask == null) {
            return;
        }
        fogDragging = true;
        fogDragStartWorldX = worldX;
        fogDragStartWorldY = worldY;
        fogLastWorldX = worldX;
        fogLastWorldY = worldY;
        fogCurrentWorldX = worldX;
        fogCurrentWorldY = worldY;
        fogBeforeSnapshot = mask.snapshot();
        if (!state.getActiveTool().rect()) {
            mask.applyCircle(worldX, worldY, brushRadiusWorld(), state.getActiveTool().reveal());
        }
    }

    /** Extends the running stroke: brushes paint along the path, rectangles only follow the corner. */
    void continueStroke(double worldX, double worldY) {
        if (!fogDragging) {
            return;
        }
        FogMask mask = state.getProject().getFog().getMask();
        fogCurrentWorldX = worldX;
        fogCurrentWorldY = worldY;
        if (mask != null && !state.getActiveTool().rect()) {
            paintBrushSegment(mask, fogLastWorldX, fogLastWorldY, worldX, worldY);
        }
        fogLastWorldX = worldX;
        fogLastWorldY = worldY;
    }

    /** Applies a rectangle and records the stroke as one history step; false when no stroke ran. */
    boolean finishStroke() {
        if (!fogDragging) {
            return false;
        }
        fogDragging = false;
        FogMask mask = state.getProject().getFog().getMask();
        if (mask != null && fogBeforeSnapshot != null) {
            if (state.getActiveTool().rect()) {
                mask.applyRect(
                        Math.min(fogDragStartWorldX, fogCurrentWorldX),
                        Math.min(fogDragStartWorldY, fogCurrentWorldY),
                        Math.abs(fogCurrentWorldX - fogDragStartWorldX),
                        Math.abs(fogCurrentWorldY - fogDragStartWorldY),
                        state.getActiveTool().reveal());
            }
            FogMask.Snapshot before = fogBeforeSnapshot;
            FogMask.Snapshot after = mask.snapshot();
            if (!before.sameBits(after)) {
                String label = state.getActiveTool().reveal() ? "Reveal fog" : "Hide fog";
                history.record(label, () -> history.restoreFog(after), () -> history.restoreFog(before));
            }
        }
        fogBeforeSnapshot = null;
        return true;
    }

    /** The dashed brush ring under the cursor, or the rectangle being dragged, in the color of reveal or hide. */
    void drawStrokePreview(GraphicsContext gc) {
        DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
        double w = view.dmFogCanvas.getWidth();
        double h = view.dmFogCanvas.getHeight();
        Color stroke = state.getActiveTool().reveal() ? Color.web("#7CFFB2") : Color.web("#FF8A7A");
        gc.setStroke(stroke);
        gc.setLineWidth(1.5);
        gc.setLineDashes(6, 4);
        if (state.getActiveTool().rect()) {
            if (fogDragging) {
                double x1 = renderer.worldToScreenX(fogDragStartWorldX, w, camera);
                double y1 = renderer.worldToScreenY(fogDragStartWorldY, h, camera);
                double x2 = renderer.worldToScreenX(fogCurrentWorldX, w, camera);
                double y2 = renderer.worldToScreenY(fogCurrentWorldY, h, camera);
                gc.setFill(stroke.deriveColor(0, 1, 1, 0.15));
                gc.fillRect(Math.min(x1, x2), Math.min(y1, y2), Math.abs(x2 - x1), Math.abs(y2 - y1));
                gc.strokeRect(Math.min(x1, x2), Math.min(y1, y2), Math.abs(x2 - x1), Math.abs(y2 - y1));
            }
        } else if (pointer.hoverInsideCanvas) {
            double cx = renderer.worldToScreenX(pointer.hoverWorldX, w, camera);
            double cy = renderer.worldToScreenY(pointer.hoverWorldY, h, camera);
            double r = brushRadiusWorld() * camera.getZoom();
            gc.strokeOval(cx - r, cy - r, r * 2, r * 2);
        }
        gc.setLineDashes((double[]) null);
    }
}
