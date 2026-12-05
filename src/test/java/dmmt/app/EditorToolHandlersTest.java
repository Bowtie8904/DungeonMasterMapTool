package dmmt.app;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import dmmt.app.editor.EditorTool;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class EditorToolHandlersTest {
    @BeforeAll
    static void startFx() throws Exception {
        FxTestSupport.startJavaFx();
    }

    @Test
    void everyEditorToolHasAHandlerWithAnActivationStatus() {
        DungeonMasterMapToolApplication app = new DungeonMasterMapToolApplication();
        for (EditorTool tool : EditorTool.values()) {
            ToolHandler handler = app.canvas.handlerFor(tool);
            assertNotNull(handler, tool.name());
            assertFalse(handler.activationStatus().isBlank(), tool.name());
        }
    }
}
