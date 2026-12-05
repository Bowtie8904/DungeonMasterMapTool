package dmmt.app;

import dmmt.app.editor.EditorTool;
import dmmt.model.DmProject;
import dmmt.render.CanvasMapRenderer;
import javafx.scene.Cursor;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.input.MouseEvent;

/** The tools that act on the room under the cursor and preview it while hovering. */
final class RoomToolHandlers {
    private RoomToolHandlers() {
    }

    /** Reveal room: a click uncovers the room up to its walls and doors; Shift+click covers it again. */
    static final class RevealRoom extends EditorToolHandler {
        RevealRoom(DungeonMasterMapToolApplication app) {
            super(app, EditorTool.REVEAL_ROOM, "Reveal room: click inside a room to uncover it (Shift+click covers it).",
                    () -> Cursor.CROSSHAIR);
        }

        @Override
        public void onPress(MouseEvent event, CanvasMapRenderer.WorldPoint world, DmProject.CameraState camera) {
            app.fogEditing.revealRoomAt(world.x(), world.y(), !event.isShiftDown());
        }

        @Override
        public void drawPreview(GraphicsContext gc) {
            app.fogEditing.drawRoomPreview(gc);
        }
    }

    /** Room label: a click places a DM-only name in the room and starts typing it. */
    static final class RoomLabel extends EditorToolHandler {
        RoomLabel(DungeonMasterMapToolApplication app) {
            super(app, EditorTool.ROOM_LABEL, "Room label: preview a room in blue; click and type its DM-only name.",
                    () -> Cursor.TEXT);
        }

        @Override
        public void onPress(MouseEvent event, CanvasMapRenderer.WorldPoint world, DmProject.CameraState camera) {
            app.textEditing.placeRoomLabel(world.x(), world.y());
        }

        @Override
        public void drawPreview(GraphicsContext gc) {
            app.fogEditing.drawRoomPreview(gc);
        }
    }
}
