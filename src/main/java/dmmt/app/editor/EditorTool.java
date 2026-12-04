package dmmt.app.editor;

import org.kordamp.ikonli.Ikon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignA;
import org.kordamp.ikonli.materialdesign2.MaterialDesignB;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignD;
import org.kordamp.ikonli.materialdesign2.MaterialDesignE;
import org.kordamp.ikonli.materialdesign2.MaterialDesignL;
import org.kordamp.ikonli.materialdesign2.MaterialDesignP;
import org.kordamp.ikonli.materialdesign2.MaterialDesignR;
import org.kordamp.ikonli.materialdesign2.MaterialDesignS;
import org.kordamp.ikonli.materialdesign2.MaterialDesignT;
import org.kordamp.ikonli.materialdesign2.MaterialDesignV;
import org.kordamp.ikonli.materialdesign2.MaterialDesignW;

/** The DM editor tools: what a press, drag or click on the map does. */
public enum EditorTool {
    SELECT("Select & move", "click doors and windows, drag lights, effects, text boxes, image layers and the player viewport; right-click an element for its options; Alt + mouse wheel adjusts each selected light's radius by 1 tile",
            MaterialDesignC.CURSOR_DEFAULT, false, false),
    REVEAL_BRUSH("Reveal brush", "paint to remove fog", MaterialDesignE.ERASER, true, false),
    HIDE_BRUSH("Fog brush", "paint fog back over the map", MaterialDesignB.BRUSH, false, false),
    REVEAL_RECT("Reveal area", "drag a rectangle to remove fog", MaterialDesignS.SELECTION_DRAG, true, true),
    HIDE_RECT("Fog area", "drag a rectangle to cover it with fog", MaterialDesignR.RECTANGLE, false, true),
    REVEAL_ROOM("Reveal room", "click inside a room to reveal it up to its walls and doors; Shift+click covers it with fog again",
            MaterialDesignD.DOOR_OPEN, true, false),
    AOE_CIRCLE("Circle effect", "drag from the center outward to draw a round spell area",
            MaterialDesignC.CIRCLE_OUTLINE, false, false),
    AOE_RECT("Box effect", "drag corner to corner to draw a rectangular spell area",
            MaterialDesignS.SQUARE_OUTLINE, false, true),
    AOE_BRUSH("Freehand effect", "paint a free-form spell area with the brush", MaterialDesignB.BRUSH, false, false),
    AOE_PEN("Pen", "draw a thin freehand line in the selected color (no texture, ignores brush size)",
            MaterialDesignP.PEN, false, false),
    AOE_LINE("Line", "drag to draw a straight line in the selected color and brush size (no texture)",
            MaterialDesignV.VECTOR_LINE, false, false),
    TEXT("Text box", "drag on the map to draw a text box and type; click a text box to edit it",
            MaterialDesignT.TEXT_BOX_OUTLINE, false, false),
    WALL_DRAW("Draw walls", "click points to draw connected walls; Esc or right-click ends the chain; half-tile snap, Shift for free placement",
            MaterialDesignW.WALL, false, false),
    DOOR_DRAW("Draw door", "click a wall to place a one-tile door there (splits the wall), or drag to draw a door; snaps to half tiles, hold Shift for free placement",
            MaterialDesignD.DOOR_CLOSED, false, false),
    WINDOW_DRAW("Draw window", "click a wall to place a one-tile window there (splits the wall), or drag to draw a window; snaps to half tiles, hold Shift for free placement",
            MaterialDesignW.WINDOW_CLOSED, false, false),
    ROOM_LABEL("Room label", "hover to preview a room in blue; click to place and edit its permanently DM-only name",
            MaterialDesignT.TEXT_BOX_OUTLINE, false, false),
    WALL_ERASE("Erase walls", "hover to highlight a wall, door or window; click to remove it (a removed door or window becomes a wall)", MaterialDesignE.ERASER_VARIANT, false, false),
    LIGHT_ADD("Add light", "click the map to place a torch", MaterialDesignL.LIGHTBULB_ON, false, false),
    LIGHT_CANDLE("Candle", "click the map to place a candle", MaterialDesignC.CANDLE, false, false),
    LIGHT_CAMPFIRE("Campfire", "click the map to place a campfire", MaterialDesignC.CAMPFIRE, false, false),
    LIGHT_MAGIC("Magic light", "click the map to place a magical light", MaterialDesignA.AUTO_FIX, false, false);

    private final String label;
    private final String description;
    private final Ikon icon;
    /** Fog tools: true reveals, false covers. */
    private final boolean reveal;
    /** Fog and effect tools: true draws a rectangle instead of a brush stroke or circle. */
    private final boolean rect;

    EditorTool(String label, String description, Ikon icon, boolean reveal, boolean rect) {
        this.label = label;
        this.description = description;
        this.icon = icon;
        this.reveal = reveal;
        this.rect = rect;
    }

    public String label() {
        return label;
    }

    public Ikon icon() {
        return icon;
    }

    public boolean reveal() {
        return reveal;
    }

    public boolean rect() {
        return rect;
    }

    public String description() {
        return description + (supportsBrushSize() ? "; Alt + mouse wheel over the map adjusts brush size" : "");
    }

    public boolean supportsBrushSize() {
        return this == REVEAL_BRUSH || this == HIDE_BRUSH || this == AOE_BRUSH || this == AOE_LINE;
    }

    public boolean isAoeTool() {
        return this == AOE_CIRCLE || this == AOE_RECT || this == AOE_BRUSH || this == AOE_PEN || this == AOE_LINE;
    }

    public boolean isWallTool() {
        return isSegmentDrawTool() || this == WALL_ERASE;
    }

    public boolean isSegmentDrawTool() {
        return this == WALL_DRAW || this == DOOR_DRAW || this == WINDOW_DRAW;
    }

    public boolean isLightTool() {
        return isLightPlaceTool();
    }

    public boolean isLightPlaceTool() {
        return this == LIGHT_ADD || this == LIGHT_CANDLE
                || this == LIGHT_CAMPFIRE || this == LIGHT_MAGIC;
    }

    public boolean isFogTool() {
        return this != SELECT && this != TEXT && this != ROOM_LABEL && !isAoeTool() && !isWallTool() && !isLightTool();
    }
}
