package dmmt.app;

import javafx.scene.control.ToggleButton;

/**
 * The DM Link and Online Play tabs of the library sidebar. {@link LibraryActions} creates them; the DM controls hide
 * them with their sections and DM Link selects its tab when a session needs attention. Each field is null until the
 * sidebar is built.
 */
final class SidebarTabs {
    ToggleButton sessionToggle;
    ToggleButton onlineToggle;
}
