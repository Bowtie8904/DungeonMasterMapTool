package dmmt.app;

import dmmt.model.DmProject;
import dmmt.render.CanvasMapRenderer;
import javafx.scene.Cursor;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;

/**
 * What one editor tool does on the DM map. {@link DmCanvasController} handles what every tool shares (right-click
 * menus and camera panning, the laser pointer, pings, wheel zoom) and passes the rest to the handler of the active
 * tool, registered per {@link dmmt.app.editor.EditorTool}.
 *
 * <p>Handlers keep their gesture state in the editing collaborators and act only while that state is set, so a drag or
 * release that arrives without a matching press does nothing. Everything runs on the JavaFX application thread.
 */
interface ToolHandler {
    /** Status bar text shown when the tool becomes active. */
    String activationStatus();

    /** Cursor over the map while the tool is active and nothing is being dragged. */
    Cursor cursor();

    /** A primary-button press that the laser pointer or an armed ping did not take. */
    default void onPress(MouseEvent event, CanvasMapRenderer.WorldPoint world, DmProject.CameraState camera) {
    }

    /** Continues the tool's gesture while the mouse is dragged and the camera is not being panned. */
    default void onDrag(MouseEvent event, CanvasMapRenderer.WorldPoint world) {
    }

    /**
     * Ends gestures that finish before a right-button camera pan is recorded. Returning {@code true} ends the release
     * handling: neither the pan nor the shared drag state is touched.
     */
    default boolean onReleaseBeforePan(MouseEvent event) {
        return false;
    }

    /**
     * Ends the tool's gesture after a camera pan was recorded. Returning {@code true} ends the release handling before
     * the shared drag state is reset.
     */
    default boolean onRelease(MouseEvent event) {
        return false;
    }

    /** Alt + wheel once no other gesture runs: resizes the brush or the selected lights. */
    default void onAltScroll(ScrollEvent event) {
    }

    /** A plain wheel turn before it zooms the DM view; {@code true} when the tool used it instead. */
    default boolean onScroll(ScrollEvent event, CanvasMapRenderer.WorldPoint point) {
        return false;
    }

    /** True when hover must follow the pointer during releases and wheel zoom, for a preview anchored to it. */
    default boolean tracksPointer() {
        return false;
    }

    /** Draws the tool's preview (brush ring, draft, room outline) on the DM overlay. */
    default void drawPreview(GraphicsContext gc) {
    }
}
