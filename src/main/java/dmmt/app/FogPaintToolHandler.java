package dmmt.app;

import dmmt.app.editor.EditorTool;
import dmmt.model.DmProject;
import dmmt.render.CanvasMapRenderer;
import java.util.function.Supplier;
import javafx.scene.Cursor;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;

/** The reveal and hide brushes and rectangles: a drag paints or spans the fog change, recorded as one step. */
final class FogPaintToolHandler extends EditorToolHandler {
    FogPaintToolHandler(DungeonMasterMapToolApplication app, EditorTool tool, String activationStatus, Supplier<Cursor> cursor) {
        super(app, tool, activationStatus, cursor);
    }

    @Override
    public void onPress(MouseEvent event, CanvasMapRenderer.WorldPoint world, DmProject.CameraState camera) {
        app.fogEditing.beginStroke(world.x(), world.y());
    }

    @Override
    public void onDrag(MouseEvent event, CanvasMapRenderer.WorldPoint world) {
        app.fogEditing.continueStroke(world.x(), world.y());
    }

    @Override
    public boolean onRelease(MouseEvent event) {
        return app.fogEditing.finishStroke();
    }

    @Override
    public void onAltScroll(ScrollEvent event) {
        if (tool.supportsBrushSize()) {
            app.canvas.changeBrushSize(event);
        }
    }

    @Override
    public void drawPreview(GraphicsContext gc) {
        app.fogEditing.drawStrokePreview(gc);
    }
}
