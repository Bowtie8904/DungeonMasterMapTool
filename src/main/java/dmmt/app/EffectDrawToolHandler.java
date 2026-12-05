package dmmt.app;

import dmmt.app.editor.EditorTool;
import dmmt.model.DmProject;
import dmmt.render.CanvasMapRenderer;
import java.util.function.Supplier;
import javafx.scene.Cursor;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.paint.Color;

/** The effect tools (circle, box, freehand, pen, line): a drag draws a draft effect that the release keeps. */
final class EffectDrawToolHandler extends EditorToolHandler {
    EffectDrawToolHandler(DungeonMasterMapToolApplication app, EditorTool tool, String activationStatus, Supplier<Cursor> cursor) {
        super(app, tool, activationStatus, cursor);
    }

    @Override
    public void onPress(MouseEvent event, CanvasMapRenderer.WorldPoint world, DmProject.CameraState camera) {
        app.overlayEditing.beginOverlayDraw(world.x(), world.y());
    }

    @Override
    public void onDrag(MouseEvent event, CanvasMapRenderer.WorldPoint world) {
        if (app.overlayEditing.draftOverlay != null) {
            app.overlayEditing.updateOverlayDraw(world.x(), world.y());
        }
    }

    @Override
    public boolean onRelease(MouseEvent event) {
        if (app.overlayEditing.draftOverlay == null) {
            return false;
        }
        app.overlayEditing.finishOverlayDraw();
        return true;
    }

    @Override
    public void onAltScroll(ScrollEvent event) {
        if (tool.supportsBrushSize()) {
            app.canvas.changeBrushSize(event);
        }
    }

    /** The draft's size label, and the brush ring of the freehand and line tools under the cursor. */
    @Override
    public void drawPreview(GraphicsContext gc) {
        if (app.overlayEditing.draftOverlay != null) {
            app.overlayEditing.drawOverlaySizeLabel(gc);
        }
        if ((tool == EditorTool.AOE_BRUSH || tool == EditorTool.AOE_LINE) && app.pointer.hoverInsideCanvas) {
            DmProject.CameraState brushCamera = app.state.getProject().getViews().getDmCamera();
            double bcx = app.renderer.worldToScreenX(app.pointer.hoverWorldX, app.mapView.dmFogCanvas.getWidth(), brushCamera);
            double bcy = app.renderer.worldToScreenY(app.pointer.hoverWorldY, app.mapView.dmFogCanvas.getHeight(), brushCamera);
            double br = app.fogEditing.brushRadiusWorld() * brushCamera.getZoom();
            gc.setStroke(Color.web("#FFFFFF", 0.9));
            gc.setLineWidth(1.5);
            gc.setLineDashes(6, 4);
            gc.strokeOval(bcx - br, bcy - br, br * 2, br * 2);
            gc.setLineDashes((double[]) null);
        }
    }
}
