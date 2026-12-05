package dmmt.app;

import javafx.scene.control.ToggleButton;

/**
 * The toggles of the map tools that other parts of the editor keep in line with their state: ping, laser pointer, the
 * wall layer and the image layer lock. The section builder creates them. Each field is null until the controls panel
 * is built.
 */
final class MapToolToggles {
    ToggleButton pingToggle;
    ToggleButton laserToggle;
    ToggleButton wallLayerToggle;
    ToggleButton imageLockToggle;
}
