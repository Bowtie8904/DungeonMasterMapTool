package dmmt.app;

/**
 * Where the pointer is on the DM map and which pointer gestures are under way. {@link DmCanvasController} writes it
 * from mouse input; the editing classes and tool handlers read it to place pasted items, previews and cursors.
 * <p>Used on the JavaFX application thread only.
 */
final class MapPointer {
    /** A mouse button is held on the map canvas. */
    boolean canvasMouseDown;
    /** The right mouse button drags the DM camera. */
    boolean panningDmCamera;
    /** The next click on the map pings the players. */
    boolean pingArmed;
    /** The laser pointer tool is on. */
    boolean laserToolActive;
    /** The pointer is over the map canvas; the hover position below is valid only while this is set. */
    boolean hoverInsideCanvas;
    /** The pointer is inside the drawn map area, so geometry tools show their hover preview. */
    boolean geometryPreviewHover;
    double hoverWorldX;
    double hoverWorldY;
}
