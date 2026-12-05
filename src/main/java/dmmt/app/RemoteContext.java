package dmmt.app;

import dmmt.app.editor.EditorHistory;
import dmmt.app.editor.EditorState;
import dmmt.lighting.LightingEngine;
import dmmt.render.CanvasMapRenderer;
import dmmt.service.AppSettings;
import dmmt.service.ProjectService;

/**
 * What the DM Link workspace classes share: the open map and its history, copying maps, the DM lighting and renderer,
 * the status bar, the settings (which a DM Link client takes from the host) and the guard that holds shared changes
 * back while an edit is in progress.
 */
record RemoteContext(EditorState state, EditorHistory history, ProjectService projectService,
                     LightingEngine lighting, CanvasMapRenderer renderer, StatusReporter reporter,
                     AppSettings settings, RemoteEditGuard guard) {
}
