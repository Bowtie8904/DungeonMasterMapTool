package dmmt.app;

import javafx.scene.control.Button;

/**
 * The undo and redo buttons of the Tools section. The section builder creates them; a DM Link client shows the host's
 * shared history on them. Each field is null until the controls panel is built.
 */
final class HistoryControls {
    Button undoButton;
    Button redoButton;
}
