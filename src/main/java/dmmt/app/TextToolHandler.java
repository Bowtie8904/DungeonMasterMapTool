package dmmt.app;

import dmmt.app.editor.EditorTool;
import dmmt.model.DmProject;
import dmmt.render.CanvasMapRenderer;
import javafx.scene.Cursor;
import javafx.scene.input.MouseEvent;

/** Text box tool: a click edits the text box under it, a drag draws a new box that the release opens for typing. */
final class TextToolHandler extends EditorToolHandler {
    TextToolHandler(DungeonMasterMapToolApplication app) {
        super(app, EditorTool.TEXT, "Text box: drag to draw a box and type; click a text box to edit it.", () -> Cursor.TEXT);
    }

    @Override
    public void onPress(MouseEvent event, CanvasMapRenderer.WorldPoint world, DmProject.CameraState camera) {
        app.textEditing.pressWithTextTool(world.x(), world.y());
    }

    @Override
    public void onDrag(MouseEvent event, CanvasMapRenderer.WorldPoint world) {
        if (app.textEditing.draftText != null) {
            app.textEditing.updateTextDraft(world.x(), world.y());
        }
    }

    @Override
    public boolean onRelease(MouseEvent event) {
        if (app.textEditing.draftText == null) {
            return false;
        }
        app.textEditing.finishTextDraft();
        return true;
    }
}
