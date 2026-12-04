package dmmt.render;

import dmmt.model.DmProject;
import dmmt.service.Tuning;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.paint.Color;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static dmmt.render.CanvasMapRenderer.BaseLayerState;
import static dmmt.render.CanvasMapRenderer.GridMode;
import static dmmt.render.CanvasMapRenderer.WorldPoint;

/**
 * The base canvas of a view: background, grid and map images. Nothing here moves with light flicker or effect
 * animations, so the canvas is only redrawn when the view, the layers or the loaded image detail change.
 */
final class BasePass {
    private final CanvasMapRenderer renderer;
    private final ImagePyramidStore imageStore = ImagePyramidStore.shared();

    BasePass(CanvasMapRenderer renderer) {
        this.renderer = renderer;
    }

    void renderBase(
                    GraphicsContext gc,
                    BaseLayerState state,
                    DmProject project,
                    Path projectFile,
                    double width,
                    double height,
                    DmProject.CameraState camera,
                    GridMode gridMode
    ) {
        long imageVersion = imageStore.changeVersion();
        long signature = baseSignature(project, projectFile, width, height, camera, gridMode);
        if (state.valid && state.signature == signature && state.imageVersion == imageVersion) {
            return;
        }
        long profileStart = FrameProfiler.start();
        gc.setFill(Color.web("#202125"));
        gc.fillRect(0, 0, width, height);
        boolean complete = true;
        if (project == null) {
            gc.setFill(Color.web("#cccccc"));
            gc.fillText("Open or import a map to begin.", 20, 30);
        } else {
            if (gridMode == GridMode.BACKGROUND) {
                drawGrid(gc, project, width, height, camera);
            }
            complete = drawLayers(gc, project, projectFile, width, height, camera);
            if (gridMode == GridMode.OVERLAY) {
                drawGrid(gc, project, width, height, camera);
            }
        }
        FrameProfiler.lap("base redraw", profileStart);
        state.signature = signature;
        state.imageVersion = imageVersion;
        // Detail tiles that are still loading need another pass once they arrive.
        state.valid = complete;
    }

    static long baseSignature(DmProject project, Path projectFile, double width, double height,
                              DmProject.CameraState camera, GridMode gridMode) {
        long hash = 1125899906842597L;
        hash = 31 * hash + Double.hashCode(width);
        hash = 31 * hash + Double.hashCode(height);
        hash = 31 * hash + (PerformanceMode.isEnabled() ? 1 : 0);
        hash = 31 * hash + gridMode.ordinal();
        hash = 31 * hash + Double.hashCode(Tuning.GRID_OPACITY.get());
        if (project == null) {
            return hash;
        }
        hash = 31 * hash + System.identityHashCode(project);
        hash = 31 * hash + (projectFile == null ? 0 : projectFile.hashCode());
        hash = 31 * hash + Double.hashCode(camera.getX());
        hash = 31 * hash + Double.hashCode(camera.getY());
        hash = 31 * hash + Double.hashCode(camera.getZoom());
        hash = 31 * hash + Double.hashCode(project.getMap().getGrid().getPixelsPerCell());
        for (DmProject.ImageLayer layer : project.getImageLayers()) {
            hash = 31 * hash + (layer.getPath() == null ? 0 : layer.getPath().hashCode());
            hash = 31 * hash + (layer.isVisible() ? 1 : 0);
            hash = 31 * hash + layer.getZIndex();
            hash = 31 * hash + Double.hashCode(layer.getX());
            hash = 31 * hash + Double.hashCode(layer.getY());
            hash = 31 * hash + Double.hashCode(layer.getWidth());
            hash = 31 * hash + Double.hashCode(layer.getHeight());
            hash = 31 * hash + Double.hashCode(layer.getRotationDeg());
        }
        return hash;
    }

    private void drawGrid(GraphicsContext gc, DmProject project, double width, double height, DmProject.CameraState camera) {
        double cell = Math.max(5.0, project.getMap().getGrid().getPixelsPerCell());
        gc.setStroke(Color.color(1, 1, 1, Tuning.GRID_OPACITY.get()));
        gc.setLineWidth(1);

        WorldPoint topLeft = renderer.screenToWorld(0, 0, width, height, camera);
        WorldPoint bottomRight = renderer.screenToWorld(width, height, width, height, camera);

        double startX = Math.floor(topLeft.x() / cell) * cell;
        double endX = Math.ceil(bottomRight.x() / cell) * cell;
        for (double x = startX; x <= endX; x += cell) {
            double sx = renderer.worldToScreenX(x, width, camera);
            gc.strokeLine(sx, 0, sx, height);
        }

        double startY = Math.floor(topLeft.y() / cell) * cell;
        double endY = Math.ceil(bottomRight.y() / cell) * cell;
        for (double y = startY; y <= endY; y += cell) {
            double sy = renderer.worldToScreenY(y, height, camera);
            gc.strokeLine(0, sy, width, sy);
        }
    }

    /** Returns false if some detail tiles were not available yet. */
    private boolean drawLayers(GraphicsContext gc, DmProject project, Path projectFile, double width, double height, DmProject.CameraState camera) {
        boolean complete = true;
        List<DmProject.ImageLayer> sorted = project.getImageLayers().stream()
                .filter(DmProject.ImageLayer::isVisible)
                .sorted((a, b) -> Integer.compare(a.getZIndex(), b.getZIndex()))
                .toList();

        for (DmProject.ImageLayer layer : sorted) {
            ImagePyramidStore.MapImage image = resolveImage(layer.getPath(), projectFile);
            if (image == null) {
                continue;
            }
            double sx = renderer.worldToScreenX(layer.getX(), width, camera);
            double sy = renderer.worldToScreenY(layer.getY(), height, camera);
            double sw = layer.getWidth() * camera.getZoom();
            double sh = layer.getHeight() * camera.getZoom();

            gc.save();
            double centerX = sx + sw / 2.0;
            double centerY = sy + sh / 2.0;
            gc.translate(centerX, centerY);
            gc.rotate(layer.getRotationDeg());
            // The layer rectangle is the on-screen footprint; at 90/270 degrees the unrotated image is drawn with swapped sides.
            boolean sideways = Math.round(layer.getRotationDeg() / 90.0) % 2 != 0;
            double dw = sideways ? sh : sw;
            double dh = sideways ? sw : sh;
            complete &= image.draw(gc, -dw / 2.0, -dh / 2.0, dw, dh);
            gc.restore();
        }
        return complete;
    }

    private ImagePyramidStore.MapImage resolveImage(String path, Path projectFile) {
        if (path == null || path.isBlank()) {
            return null;
        }
        try {
            Path resolved = Path.of(path);
            if (!resolved.isAbsolute() && projectFile != null && projectFile.getParent() != null) {
                resolved = projectFile.getParent().resolve(path).normalize();
            }
            if (!Files.exists(resolved)) {
                return null;
            }
            return imageStore.get(resolved);
        } catch (Exception ex) {
            return null;
        }
    }
}
