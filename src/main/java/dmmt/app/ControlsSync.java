package dmmt.app;

/**
 * Set while code copies the open map or the selection into the DM controls, so the controls' change listeners know
 * the change did not come from the user and do not record it as an edit.
 */
final class ControlsSync {
    boolean active;
}
