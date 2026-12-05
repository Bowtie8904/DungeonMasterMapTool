package dmmt.app;

import dmmt.model.DmProject;
import dmmt.model.FogMask;

/**
 * The parts of the player view that change without an editor history entry (fog mask and its version, player camera,
 * zoom step, freeze). DM Link compares stamps once per frame and shares the view when the stamp changed.
 */
record RemoteViewStamp(FogMask mask, long fogVersion, double x, double y, double zoom, double zoomStep,
                       boolean frozen) {

    static RemoteViewStamp of(DmProject project, boolean frozen) {
        var view = project.getViews();
        var camera = view.getPlayerCamera();
        var mask = project.getFog().getMask();
        return new RemoteViewStamp(mask, mask == null ? 0 : mask.getVersion(), camera.getX(), camera.getY(),
                camera.getZoom(), view.getPlayerZoomStep(), frozen);
    }
}
