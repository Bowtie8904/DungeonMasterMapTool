package dmmt.app;

import dmmt.app.editor.EditorTool;
import java.util.function.Supplier;
import javafx.scene.Cursor;

/** Base of the tool handlers: the tool it serves, its activation status text and its cursor. */
abstract class EditorToolHandler implements ToolHandler {
    final DungeonMasterMapToolApplication app;
    final EditorTool tool;
    private final String activationStatus;
    private final Supplier<Cursor> cursor;

    EditorToolHandler(DungeonMasterMapToolApplication app, EditorTool tool, String activationStatus, Supplier<Cursor> cursor) {
        this.app = app;
        this.tool = tool;
        this.activationStatus = activationStatus;
        this.cursor = cursor;
    }

    @Override
    public String activationStatus() {
        return activationStatus;
    }

    @Override
    public Cursor cursor() {
        return cursor.get();
    }
}
