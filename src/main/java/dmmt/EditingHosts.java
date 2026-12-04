package dmmt;

import javafx.scene.control.ToggleButton;

/**
 * The application's side of the editing classes' {@code Host} interfaces. Each method returns an adapter that reaches
 * the collaborator it needs only when called, so the collaborators may be created in any order.
 */
final class EditingHosts {
    private EditingHosts() {
    }

    static ImageLayerEditing.Host imageLayers(DungeonMasterMapToolApplication app) {
        return new ImageLayerEditing.Host() {
            @Override
            public void finishNudge() {
                app.groupSelection.finishNudge();
            }

            @Override
            public void updateCanvasCursor() {
                app.canvas.updateCanvasCursor();
            }

            @Override
            public ToggleButton imageLockToggle() {
                return app.controls.imageLockToggle;
            }
        };
    }
}
