package dmmt.model;

/** How far from the token sight reaches through an open door or window. */
public final class PortalSight {
    /** A sight distance of this many tiles or more does not limit sight. */
    public static final double UNLIMITED_TILES = 100;

    private PortalSight() {
    }

    /** The portal's own distance, or the door or window default of the settings. */
    public static double tiles(DmProject.Interactable portal) {
        if (portal.getSightTiles() != null) {
            return Math.max(0, portal.getSightTiles());
        }
        return "window".equalsIgnoreCase(portal.getType())
                ? Tuning.FOG_WINDOW_SIGHT_TILES.get() : Tuning.FOG_DOOR_SIGHT_TILES.get();
    }

    /** Whether the portal limits sight at all. */
    public static boolean limits(DmProject.Interactable portal) {
        return tiles(portal) < UNLIMITED_TILES;
    }
}
