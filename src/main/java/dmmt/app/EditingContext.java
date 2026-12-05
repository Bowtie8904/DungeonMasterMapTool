package dmmt.app;

import dmmt.app.editor.EditorHistory;
import dmmt.app.editor.EditorState;
import dmmt.render.CanvasMapRenderer;

/**
 * What every editing class shares: the open map and its selection, the undo history, the renderer that converts
 * between screen and map coordinates, the DM map view with its canvases, the pointer, the one context menu on the
 * map and the status bar.
 */
record EditingContext(EditorState state, EditorHistory history, CanvasMapRenderer renderer, DmMapView view,
                      MapPointer pointer, MapContextMenu contextMenu, StatusReporter reporter) {
}
