package dmmt.app;

import dmmt.app.editor.EditorTool;
import dmmt.fx.Icons;
import dmmt.model.DmProject;
import dmmt.render.CanvasMapRenderer;
import java.util.Locale;
import javafx.scene.input.MouseEvent;

/** The light tools (torch, candle, campfire, magic light): a click places the light and returns to Select. */
final class LightPlaceToolHandler extends EditorToolHandler {
    LightPlaceToolHandler(DungeonMasterMapToolApplication app, EditorTool tool, String activationStatus) {
        super(app, tool, activationStatus, () -> Icons.cursor(tool.icon(), 0.5, 0.5));
    }

    @Override
    public void onPress(MouseEvent event, CanvasMapRenderer.WorldPoint world, DmProject.CameraState camera) {
        String name = tool == EditorTool.LIGHT_ADD ? "torch" : tool.label().toLowerCase(Locale.ROOT);
        app.lightEditing.addLightAt(world.x(), world.y(), LightEditing.LightPreset.forTool(tool));
        app.canvas.setActiveTool(EditorTool.SELECT);
        app.status("Added " + name + ". Drag it to move; right-click for range, flicker, color and fog reveal.");
    }
}
