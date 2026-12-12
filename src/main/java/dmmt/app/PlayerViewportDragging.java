package dmmt.app;

import dmmt.app.editor.EditorMath;
import dmmt.app.editor.EditorTool;
import dmmt.model.DmProject;
import dmmt.model.Tuning;
import dmmt.render.CanvasMapRenderer;
import javafx.geometry.Rectangle2D;
import javafx.scene.control.Tooltip;
import dmmt.ui.ViewportEdgeScroll;
import javafx.geometry.Point2D;
import javafx.scene.Node;

/**
 * The player viewport frame on the DM map: dragging it by its title bar, edge scrolling while dragging, the
 * reset-zoom button and the title tooltip.
 * <p>Runs on the JavaFX application thread; the drag is advanced once per rendered frame.
 */
final class PlayerViewportDragging {
    private final DungeonMasterMapToolApplication app;
    boolean draggingPlayerViewport;
    double viewportDragOffsetX;
    double viewportDragOffsetY;
    double viewportDragSceneX;
    double viewportDragSceneY;
    long viewportScrollNanos;
    Tooltip viewportTitleTooltip;
    boolean viewportTitleTooltipInstalled;
    double startPlayerCameraX;
    double startPlayerCameraY;

    PlayerViewportDragging(DungeonMasterMapToolApplication app) {
        this.app = app;
    }

    void showViewportTitleTooltip(boolean enabled) {
        if (enabled == viewportTitleTooltipInstalled) {
            return;
        }
        viewportTitleTooltipInstalled = enabled;
        if (enabled) {
            Tooltip.install(app.mapView.dmCanvas, viewportTitleTooltip);
        } else {
            Tooltip.uninstall(app.mapView.dmCanvas, viewportTitleTooltip);
            viewportTitleTooltip.hide();
        }
    }

    Rectangle2D playerViewportInteractionArea() {
        double right = app.mapView.dmCanvas.getWidth();
        double top = 0;
        if (app.dmControls != null && app.dmControls.isVisible()) {
            var bounds = app.mapView.dmCanvas.sceneToLocal(app.dmControls.localToScene(app.dmControls.getBoundsInLocal()));
            right = EditorMath.clamp(bounds.getMinX(), 0, right);
        }
        for (Node overlay : new Node[]{app.indicators.toolChip, app.imageLayers.imageUnlockBanner, app.onlinePausedBanner,
                app.multiLevel.levelSwitcher,
                app.encounter.overlay != null && app.encounter.overlay.isVisible() ? app.encounter.overlay.pill() : null}) {
            if (overlay != null && overlay.isVisible()) {
                var bounds = app.mapView.dmCanvas.sceneToLocal(overlay.localToScene(overlay.getBoundsInLocal()));
                if (bounds.getMinX() < right && bounds.getMaxX() > 0) {
                    top = Math.max(top, bounds.getMaxY());
                }
            }
        }
        top = EditorMath.clamp(top, 0, app.mapView.dmCanvas.getHeight());
        return new Rectangle2D(0, top, right, app.mapView.dmCanvas.getHeight() - top);
    }

    Point2D playerViewportScrollVelocity() {
        if (!draggingPlayerViewport || !app.playerWindow.playerOutputVisible() || app.state.getActiveTool() != EditorTool.SELECT
                || !Tuning.PLAYER_VIEWPORT_EDGE_SCROLL.get() || app.state.isIoBusy()
                || (app.primaryStage != null && !app.primaryStage.isFocused())) {
            return Point2D.ZERO;
        }
        var cursor = app.mapView.dmCanvas.sceneToLocal(viewportDragSceneX, viewportDragSceneY);
        if (app.dmControls != null && app.dmControls.isVisible()
                && app.mapView.dmCanvas.sceneToLocal(app.dmControls.localToScene(app.dmControls.getBoundsInLocal())).contains(cursor)) {
            return Point2D.ZERO;
        }
        // Mouse drags are captured by the canvas, so the event target does not identify overlays beneath the cursor.
        if (app.mapCenter != null) {
            for (Node overlay : app.mapCenter.getChildren()) {
                if (overlay == app.mapView.dmCanvas || overlay.isMouseTransparent() || !overlay.isVisible()) {
                    continue;
                }
                var bounds = app.mapView.dmCanvas.sceneToLocal(overlay.localToScene(overlay.getBoundsInLocal()));
                if (bounds.contains(cursor)) {
                    return Point2D.ZERO;
                }
            }
        }
        return ViewportEdgeScroll.velocity(playerViewportInteractionArea(), cursor.getX(), cursor.getY(),
                Tuning.PLAYER_VIEWPORT_EDGE_ZONE.get(), Tuning.PLAYER_VIEWPORT_EDGE_SPEED.get());
    }

    void updatePlayerViewportDrag(long now) {
        if (!draggingPlayerViewport || !app.playerWindow.playerOutputVisible()) {
            viewportScrollNanos = 0;
            return;
        }
        var velocity = playerViewportScrollVelocity();
        if (velocity.magnitude() > 0) {
            if (viewportScrollNanos != 0) {
                double seconds = (now - viewportScrollNanos) / 1_000_000_000.0;
                var camera = app.state.getProject().getViews().getDmCamera();
                camera.setX(camera.getX() + velocity.getX() * seconds / camera.getZoom());
                camera.setY(camera.getY() + velocity.getY() * seconds / camera.getZoom());
            }
            viewportScrollNanos = now;
        } else {
            viewportScrollNanos = 0;
        }
        var cursor = app.mapView.dmCanvas.sceneToLocal(viewportDragSceneX, viewportDragSceneY);
        movePlayerViewportToCursor(cursor.getX(), cursor.getY());
    }

    void movePlayerViewportToCursor(double x, double y) {
        var rect = getPlayerViewportRect();
        if (rect == null) {
            return;
        }
        app.canvas.updateHover(x, y);
        var playerCamera = app.state.getProject().getViews().getPlayerCamera();
        playerCamera.setX(app.pointer.hoverWorldX - viewportDragOffsetX + rect.width() / 2.0);
        playerCamera.setY(app.pointer.hoverWorldY - viewportDragOffsetY + rect.height() / 2.0);
    }

    void finishPlayerViewportDrag() {
        viewportScrollNanos = 0;
        if (!draggingPlayerViewport) {
            return;
        }
        draggingPlayerViewport = false;
        var playerCamera = app.state.getProject().getViews().getPlayerCamera();
        if (!EditorMath.same(startPlayerCameraX, playerCamera.getX()) || !EditorMath.same(startPlayerCameraY, playerCamera.getY())) {
            double beforeX = startPlayerCameraX;
            double beforeY = startPlayerCameraY;
            double afterX = playerCamera.getX();
            double afterY = playerCamera.getY();
            app.editorHistory.execute("Move player viewport",
                    () -> {
                        playerCamera.setX(afterX);
                        playerCamera.setY(afterY);
                    },
                    () -> {
                        playerCamera.setX(beforeX);
                        playerCamera.setY(beforeY);
                    });
        }
    }

    CanvasMapRenderer.WorldRect getPlayerViewportRect() {
        if (app.remoteWorkspace.remoteWorkspaceReplica != null) {
            var output = app.playerWindow.remotePlayerOutput();
            if (output == null || !output.visible()) return null;
            var camera = app.state.getProject().getViews().getPlayerCamera();
            double zoom = Math.max(camera.getZoom(), 0.01);
            return new CanvasMapRenderer.WorldRect(camera.getX() - output.width() / zoom / 2,
                    camera.getY() - output.height() / zoom / 2, output.width() / zoom, output.height() / zoom);
        }
        if (app.playerWindow.playerCanvas == null || app.playerWindow.playerStage == null) {
            return null;
        }
        DmProject.CameraState playerCamera = app.state.getProject().getViews().getPlayerCamera();
        double worldWidth = app.playerWindow.playerCanvas.getWidth() / Math.max(playerCamera.getZoom(), 0.01);
        double worldHeight = app.playerWindow.playerCanvas.getHeight() / Math.max(playerCamera.getZoom(), 0.01);
        return new CanvasMapRenderer.WorldRect(
                playerCamera.getX() - worldWidth / 2.0,
                playerCamera.getY() - worldHeight / 2.0,
                worldWidth,
                worldHeight
        );
    }

    boolean isOnPlayerViewportResetButton(double worldX, double worldY) {
        CanvasMapRenderer.WorldRect rect = getPlayerViewportRect();
        if (!app.playerWindow.playerOutputVisible() || rect == null || app.mapView.dmCanvas == null) {
            return false;
        }
        DmProject.CameraState dmCamera = app.state.getProject().getViews().getDmCamera();
        double w = app.mapView.dmCanvas.getWidth();
        double h = app.mapView.dmCanvas.getHeight();
        return app.renderer.isOnViewportResetButton(rect,
                app.renderer.worldToScreenX(worldX, w, dmCamera), app.renderer.worldToScreenY(worldY, h, dmCamera),
                w, h, dmCamera);
    }

    void resetPlayerZoom() {
        app.playerControls.playerZoomSlider.setValue(0);
        app.status("Player view zoom reset to normal (100%).");
    }

    /** True if the world point is on the player viewport's grab bar (only when the player window is open). */
    boolean isOnPlayerViewportTitleBar(double worldX, double worldY) {
        CanvasMapRenderer.WorldRect rect = getPlayerViewportRect();
        if (!app.playerWindow.playerOutputVisible() || rect == null || app.mapView.dmCanvas == null) {
            return false;
        }
        DmProject.CameraState dmCamera = app.state.getProject().getViews().getDmCamera();
        double w = app.mapView.dmCanvas.getWidth();
        double h = app.mapView.dmCanvas.getHeight();
        return app.renderer.isOnViewportTitleBar(rect,
                app.renderer.worldToScreenX(worldX, w, dmCamera), app.renderer.worldToScreenY(worldY, h, dmCamera),
                w, h, dmCamera);
    }

    /** Starts dragging the player viewport by its title bar from the given scene and world position. */
    void beginViewportDrag(double sceneX, double sceneY, double worldX, double worldY) {
        CanvasMapRenderer.WorldRect playerRect = getPlayerViewportRect();
        draggingPlayerViewport = true;
        viewportDragSceneX = sceneX;
        viewportDragSceneY = sceneY;
        viewportScrollNanos = 0;
        showViewportTitleTooltip(false);
        viewportDragOffsetX = worldX - playerRect.x();
        viewportDragOffsetY = worldY - playerRect.y();
        startPlayerCameraX = app.state.getProject().getViews().getPlayerCamera().getX();
        startPlayerCameraY = app.state.getProject().getViews().getPlayerCamera().getY();
    }

    /** Follows the pointer while the viewport is dragged; a drag without the primary button ends it. */
    void dragViewport(double sceneX, double sceneY, double x, double y, boolean primaryDown) {
        if (!primaryDown) {
            finishPlayerViewportDrag();
            return;
        }
        viewportDragSceneX = sceneX;
        viewportDragSceneY = sceneY;
        if (playerViewportScrollVelocity().magnitude() == 0) {
            viewportScrollNanos = 0;
        }
        movePlayerViewportToCursor(x, y);
    }
}
