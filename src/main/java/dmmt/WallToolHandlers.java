package dmmt;

import dmmt.app.editor.EditorTool;
import dmmt.model.DmProject;
import dmmt.render.CanvasMapRenderer;
import dmmt.ui.Icons;
import java.util.Locale;
import javafx.scene.Cursor;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.input.MouseEvent;
import org.kordamp.ikonli.materialdesign2.MaterialDesignE;
import org.kordamp.ikonli.materialdesign2.MaterialDesignP;

/** The map building tools that draw and erase walls, doors and windows. */
final class WallToolHandlers {
    private WallToolHandlers() {
    }

    /** Draw walls: each click adds a point to a connected chain; Esc or right-click ends it. */
    static final class WallChain extends EditorToolHandler {
        WallChain(DungeonMasterMapToolApplication app) {
            super(app, EditorTool.WALL_DRAW, "Wall: click points to draw connected walls; Esc or right-click ends the chain "
                    + "(half-tile snap; Shift for free placement).", () -> Icons.tipCursor(MaterialDesignP.PENCIL, 0.0, 1.0));
        }

        @Override
        public void onPress(MouseEvent event, CanvasMapRenderer.WorldPoint world, DmProject.CameraState camera) {
            app.canvas.updateHover(event.getX(), event.getY());
            app.wallEditing.placeWallPoint(world.x(), world.y(), event.isShiftDown());
        }

        /** The chain's next segment follows the hover point, so hover tracks the pointer through zoom and release. */
        @Override
        public boolean tracksPointer() {
            return true;
        }

        @Override
        public void drawPreview(GraphicsContext gc) {
            app.wallEditing.drawDraftPreview(gc);
        }
    }

    /** Draw door or window: a click on a wall places a one-tile portal there, a drag draws one freely. */
    static final class PortalDraw extends EditorToolHandler {
        PortalDraw(DungeonMasterMapToolApplication app, EditorTool tool) {
            super(app, tool, tool.label() + ": click a wall to place a one-tile " + tool.label().substring(5).toLowerCase(Locale.ROOT)
                            + " there, or drag endpoints (half-tile snap; Shift for free placement without wall suggestion).",
                    () -> Icons.tipCursor(MaterialDesignP.PENCIL, 0.0, 1.0));
        }

        @Override
        public void onPress(MouseEvent event, CanvasMapRenderer.WorldPoint world, DmProject.CameraState camera) {
            app.wallEditing.pressedPortalSuggestion = event.isShiftDown() ? null
                    : app.wallEditing.suggestPortalOnWall(world.x(), world.y(), camera.getZoom());
            double[] p = app.wallEditing.snapWallPoint(world.x(), world.y(), event.isShiftDown());
            app.wallEditing.draftWall = DmProject.WallSegment.builder().x1(p[0]).y1(p[1]).x2(p[0]).y2(p[1]).build();
        }

        @Override
        public void onDrag(MouseEvent event, CanvasMapRenderer.WorldPoint world) {
            if (app.wallEditing.draftWall != null) {
                double[] p = app.wallEditing.snapWallPoint(world.x(), world.y(), event.isShiftDown());
                app.wallEditing.draftWall.setX2(p[0]);
                app.wallEditing.draftWall.setY2(p[1]);
            }
        }

        @Override
        public boolean onRelease(MouseEvent event) {
            if (app.wallEditing.draftWall == null) {
                return false;
            }
            app.wallEditing.finishWallDraw();
            return true;
        }

        @Override
        public void drawPreview(GraphicsContext gc) {
            app.wallEditing.drawDraftPreview(gc);
        }
    }

    /** Erase walls: hover highlights a wall, door or window; a click removes it. */
    static final class WallErase extends EditorToolHandler {
        WallErase(DungeonMasterMapToolApplication app) {
            super(app, EditorTool.WALL_ERASE, "Erase walls: hover to highlight a wall, door or window; click to remove it "
                    + "(doors/windows become walls).", () -> Icons.cursor(MaterialDesignE.ERASER_VARIANT, 0.2, 0.82));
        }

        @Override
        public void onPress(MouseEvent event, CanvasMapRenderer.WorldPoint world, DmProject.CameraState camera) {
            app.wallEditing.eraseWallAt(world.x(), world.y(), camera.getZoom());
        }

        @Override
        public void drawPreview(GraphicsContext gc) {
            app.wallEditing.drawErasePreview(gc);
        }
    }
}
