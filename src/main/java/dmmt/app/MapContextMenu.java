package dmmt.app;

import javafx.scene.control.ContextMenu;

/**
 * The one context menu open on the DM map (for a light, token, effect, text box or door). Opening a menu closes the
 * previous one.
 * <p>Used on the JavaFX application thread only.
 */
final class MapContextMenu {
    private final DmMapView view;
    /** The open menu, or null; package-private for tests. */
    ContextMenu active;

    MapContextMenu(DmMapView view) {
        this.view = view;
    }

    /** Closes the open menu and shows {@code menu} on the map canvas at the given screen position. */
    void show(ContextMenu menu, double screenX, double screenY) {
        hide();
        active = menu;
        menu.setOnHidden(e -> {
            if (active == menu) {
                active = null;
            }
        });
        menu.show(view.dmCanvas, screenX, screenY);
    }

    void hide() {
        if (active != null) {
            active.hide();
            active = null;
        }
    }
}
