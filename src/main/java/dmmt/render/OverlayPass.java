package dmmt.render;

import dmmt.model.DmProject;
import dmmt.service.Tuning;
import dmmt.ui.Icons;
import org.kordamp.ikonli.materialdesign2.MaterialDesignE;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.image.Image;
import javafx.scene.paint.Color;
import javafx.scene.paint.ImagePattern;
import javafx.scene.paint.Paint;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.shape.StrokeLineJoin;

import java.awt.BasicStroke;
import java.awt.Shape;
import java.awt.geom.Area;
import java.awt.geom.FlatteningPathIterator;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static dmmt.render.CanvasMapRenderer.*;

/**
 * Effect shapes (circles, rectangles, brush, pen and line strokes), plain or textured and animated, above or
 * below the tokens, with the DM's hidden-shape badges.
 */
final class OverlayPass {
    private final CanvasMapRenderer renderer;
    final LayerCache playerFloorEffectsCache = new LayerCache();
    final LayerCache dmFloorEffectsCache = new LayerCache();
    Double frameEffectSeconds;

    OverlayPass(CanvasMapRenderer renderer) {
        this.renderer = renderer;
    }

    /** Effects under the tokens: drawn on their own canvas below the ambient multiply so light and darkness affect them. */
    void renderFloorEffectsLayer(GraphicsContext gc, DmProject project, double width, double height,
                                 DmProject.CameraState camera, boolean playerMode) {
        LayerCache cache = playerMode ? playerFloorEffectsCache : dmFloorEffectsCache;
        cache.bind(gc.getCanvas());
        if (project == null) {
            gc.getCanvas().setVisible(false);
            cache.valid = false;
            gc.clearRect(0, 0, width, height);
            return;
        }
        List<EffectState> effects = project.getOverlays().stream()
                .filter(shape -> !playerMode || shape.isPlayerVisible())
                .filter(shape -> !OverlayTextures.isAboveTokens(shape))
                .filter(shape -> !playerMode || overlayTouchesScreen(shape, width, height, camera))
                .map(EffectState::of).toList();
        boolean active = !effects.isEmpty();
        gc.getCanvas().setVisible(active);
        boolean moving = renderer.settings.effectAnimationsEnabled() && effects.stream()
                .anyMatch(effect -> OverlayTextures.isMoving(effect.texture()));
        boolean hardMoving = moving && effects.stream()
                .anyMatch(effect -> !effect.soft() && OverlayTextures.isMoving(effect.texture()));
        double seconds = renderer.effectSeconds();
        double tick = moving ? (hardMoving ? seconds : Math.floor(seconds * renderer.settings.animationFps()) / renderer.settings.animationFps()) : 0;
        EffectsLayerKey key = new EffectsLayerKey(project, renderer.viewKey(width, height, camera), 0,
                project.getMap().getGrid().getPixelsPerCell(), effects, tick, PerformanceMode.isEnabled(),
                OverlayTextures.tileCells(), OverlayTextures.featherCells(), OverlayTextures.featherPasses(),
                Tuning.EFFECT_SOFT_RESOLUTION.get(), playerMode ? 1 : Tuning.HIDDEN_SHAPE_OPACITY.get());
        if (cache.matches(key, active)) {
            return;
        }
        gc.clearRect(0, 0, width, height);
        frameEffectSeconds = seconds;
        try {
            drawOverlays(gc, project, width, height, camera, playerMode, false, true);
            drawOverlays(gc, project, width, height, camera, playerMode, true, true);
        } finally {
            frameEffectSeconds = null;
        }
        cache.update(key, active);
    }

    record EffectState(String id, String type, double x, double y, double width, double height,
                       double radius, double strokeWidth, List<Double> points, String color,
                       double alpha, String texture, boolean border, boolean emitsLight,
                       boolean soft, List<OverlayTextures.Layer> layers, boolean playerVisible) {
        static EffectState of(DmProject.OverlayShape shape) {
            return new EffectState(shape.getId(), shape.getType(), shape.getX(), shape.getY(), shape.getWidth(),
                    shape.getHeight(), shape.getRadius(), shape.getStrokeWidth(), List.copyOf(shape.getPoints()),
                    shape.getColor(), shape.getAlpha(), shape.getTexture(), shape.isBorder(), shape.isEmitsLight(),
                    OverlayTextures.isSoft(shape.getTexture()), List.copyOf(OverlayTextures.layers(shape.getTexture())),
                    shape.isPlayerVisible());
        }
    }

    record EffectsLayerKey(DmProject project, LightViewKey view, long lightKey, double grid,
                           List<EffectState> effects, double tick, boolean reduced, double tileCells,
                           double featherCells, int featherPasses, double softResolution, double hiddenOpacity) {
    }

    /**
     * AOE shapes sit above the map and below fog. The above-token layer is drawn after the lighting glow (not
     * dimmed by darkness); the floor layer sits under the tokens and the ambient multiply, so lights and darkness
     * act on it like on the map. Non-emitting shapes are drawn first, emitting ones on top.
     */
    void drawOverlays(GraphicsContext gc, DmProject project, double width, double height, DmProject.CameraState camera,
                      boolean playerMode, boolean emitting, boolean floor) {
        double zoom = camera.getZoom();
        brushOutlines.keySet().retainAll(project.getOverlays().stream().map(DmProject.OverlayShape::getId).toList());
        softEffects.retain(project.getOverlays().stream().map(DmProject.OverlayShape::getId).toList());
        for (DmProject.OverlayShape shape : project.getOverlays()) {
            if (playerMode && !shape.isPlayerVisible()) {
                continue;
            }
            if (OverlayTextures.isAboveTokens(shape) == floor) {
                continue;
            }
            if (LightingPass.emitsLight(shape) != emitting) {
                continue;
            }
            if (!overlayTouchesScreen(shape, width, height, camera)) {
                continue;
            }
            boolean dmOnly = !playerMode && !shape.isPlayerVisible();
            Color base;
            try {
                base = Color.web(shape.getColor() == null ? "#55AA33" : shape.getColor());
            } catch (IllegalArgumentException ex) {
                base = Color.web("#55AA33");
            }
            double alpha = Math.max(0.05, Math.min(1.0, shape.getAlpha())) * (dmOnly ? Tuning.HIDDEN_SHAPE_OPACITY.get() : 1.0);
            Color fill = base.deriveColor(0, 1, 1, alpha);
            Color edge = base.deriveColor(0, 1, 1, Math.min(1.0, alpha + 0.35));
            gc.setFill(fill);
            gc.setStroke(edge);
            gc.setLineWidth(2);
            gc.setLineDashes(dmOnly ? new double[]{8, 6} : null);
            String type = shape.getType() == null ? "" : shape.getType();
            String texture = OverlayTextures.normalize(shape.getTexture());
            if (OverlayTextures.isAnimated(texture)) {
                drawTexturedShape(gc, project, shape, type, texture, base, edge, dmOnly ? Tuning.HIDDEN_SHAPE_OPACITY.get() : 1.0, width, height, camera, playerMode);
                gc.setLineDashes(null);
                continue;
            }
            switch (type) {
                case "circle" -> {
                    double cx = renderer.worldToScreenX(shape.getX(), width, camera);
                    double cy = renderer.worldToScreenY(shape.getY(), height, camera);
                    double r = shape.getRadius() * zoom;
                    gc.fillOval(cx - r, cy - r, r * 2, r * 2);
                    gc.strokeOval(cx - r, cy - r, r * 2, r * 2);
                }
                case "rect" -> {
                    double sx = renderer.worldToScreenX(shape.getX(), width, camera);
                    double sy = renderer.worldToScreenY(shape.getY(), height, camera);
                    gc.fillRect(sx, sy, shape.getWidth() * zoom, shape.getHeight() * zoom);
                    gc.strokeRect(sx, sy, shape.getWidth() * zoom, shape.getHeight() * zoom);
                }
                case "brush" -> {
                    drawBrushStroke(gc, shape, fill, width, height, camera);
                    if (shape.isBorder()) {
                        gc.setLineWidth(3);
                        strokeBrushOutline(gc, shape, width, height, camera);
                    }
                }
                case "pen" -> drawBrushStroke(gc, shape, edge, width, height, camera,
                        Math.max(2, shape.getStrokeWidth() * zoom));
                case "line" -> drawBrushStroke(gc, shape, fill, width, height, camera,
                        Math.max(2, shape.getStrokeWidth() * zoom));
                default -> {
                }
            }
            gc.setLineDashes(null);
        }
    }

    /** False when the shape (including stroke, border and soft edge) lies completely outside the canvas. */
    boolean overlayTouchesScreen(DmProject.OverlayShape shape, double width, double height,
                                 DmProject.CameraState camera) {
        double zoom = camera.getZoom();
        double minX;
        double maxX;
        double minY;
        double maxY;
        String type = shape.getType() == null ? "" : shape.getType();
        double margin = 8;
        switch (type) {
            case "circle" -> {
                double cx = renderer.worldToScreenX(shape.getX(), width, camera);
                double cy = renderer.worldToScreenY(shape.getY(), height, camera);
                double r = shape.getRadius() * zoom;
                minX = cx - r;
                maxX = cx + r;
                minY = cy - r;
                maxY = cy + r;
            }
            case "rect" -> {
                minX = renderer.worldToScreenX(shape.getX(), width, camera);
                minY = renderer.worldToScreenY(shape.getY(), height, camera);
                maxX = minX + shape.getWidth() * zoom;
                maxY = minY + shape.getHeight() * zoom;
            }
            case "brush", "pen", "line" -> {
                List<Double> points = shape.getPoints();
                if (points.size() < 2) {
                    return true;
                }
                minX = Double.MAX_VALUE;
                minY = Double.MAX_VALUE;
                maxX = -Double.MAX_VALUE;
                maxY = -Double.MAX_VALUE;
                for (int i = 0; i + 1 < points.size(); i += 2) {
                    double sx = renderer.worldToScreenX(points.get(i), width, camera);
                    double sy = renderer.worldToScreenY(points.get(i + 1), height, camera);
                    minX = Math.min(minX, sx);
                    maxX = Math.max(maxX, sx);
                    minY = Math.min(minY, sy);
                    maxY = Math.max(maxY, sy);
                }
                margin += Math.max(2, shape.getStrokeWidth() * zoom) / 2;
            }
            default -> {
                return true;
            }
        }
        return maxX + margin >= 0 && minX - margin <= width && maxY + margin >= 0 && minY - margin <= height;
    }

    /** Small crossed-out eye on every shape that players cannot see, so hidden shapes stand out in the DM view. */
    void drawHiddenOverlayBadges(GraphicsContext gc, DmProject project, double width, double height,
                                 DmProject.CameraState camera) {
        double r = 11;
        for (DmProject.OverlayShape shape : project.getOverlays()) {
            if (shape.isPlayerVisible()) {
                continue;
            }
            double wx;
            double wy;
            String type = shape.getType() == null ? "" : shape.getType();
            if ("rect".equals(type)) {
                wx = shape.getX() + shape.getWidth() / 2.0;
                wy = shape.getY() + shape.getHeight() / 2.0;
            } else if ("circle".equals(type)) {
                wx = shape.getX();
                wy = shape.getY();
            } else if (shape.getPoints().size() >= 2) {
                List<Double> points = shape.getPoints();
                double minX = Double.MAX_VALUE;
                double minY = Double.MAX_VALUE;
                double maxX = -Double.MAX_VALUE;
                double maxY = -Double.MAX_VALUE;
                for (int i = 0; i + 1 < points.size(); i += 2) {
                    minX = Math.min(minX, points.get(i));
                    maxX = Math.max(maxX, points.get(i));
                    minY = Math.min(minY, points.get(i + 1));
                    maxY = Math.max(maxY, points.get(i + 1));
                }
                wx = (minX + maxX) / 2.0;
                wy = (minY + maxY) / 2.0;
            } else {
                continue;
            }
            double cx = renderer.worldToScreenX(wx, width, camera);
            double cy = renderer.worldToScreenY(wy, height, camera);
            if (cx < -r || cy < -r || cx > width + r || cy > height + r) {
                continue;
            }
            drawHiddenBadge(gc, cx, cy);
        }
    }

    void drawHiddenBadge(GraphicsContext gc, double cx, double cy) {
        gc.setFill(Color.color(0.1, 0.1, 0.12, 0.8));
        gc.fillOval(cx - 11, cy - 11, 22, 22);
        Image glyph = Icons.image(MaterialDesignE.EYE_OFF_OUTLINE, 14, Color.web("#dddddd"));
        if (glyph != null) {
            gc.drawImage(glyph, Math.round(cx - glyph.getWidth() / 2.0), Math.round(cy - glyph.getHeight() / 2.0));
        }
    }

    static double pulseFactor(OverlayTextures.Layer layer, double seconds) {
        if (layer.pulse() <= 0) {
            return 1;
        }
        double wave = 0.5 - 0.5 * Math.cos(2 * Math.PI * layer.pulseHz() * seconds);
        return 1 - layer.pulse() * wave;
    }

    /** Scrolls the texture layers over the shape; each layer is a tiled ImagePattern anchored to world origin plus a drift. */
    void drawTexturedShape(GraphicsContext gc, DmProject project, DmProject.OverlayShape shape, String type,
                           String texture, Color base, Color edge, double visibility, double width, double height,
                           DmProject.CameraState camera, boolean playerMode) {
        double zoom = camera.getZoom();
        double seconds = frameEffectSeconds != null ? frameEffectSeconds : renderer.effectSeconds();
        double tileWorld = project.getMap().getGrid().getPixelsPerCell() * OverlayTextures.tileCells();
        int rgb = ((int) Math.round(base.getRed() * 255) << 16) | ((int) Math.round(base.getGreen() * 255) << 8)
                | (int) Math.round(base.getBlue() * 255);
        Image tile = OverlayTextures.image(texture, rgb);
        double alpha = Math.max(0.05, Math.min(1.0, shape.getAlpha())) * visibility;
        double originX = renderer.worldToScreenX(0, width, camera);
        double originY = renderer.worldToScreenY(0, height, camera);
        boolean soft = OverlayTextures.isSoft(texture);
        int passes = soft ? OverlayTextures.featherPasses() : 1;
        double ppc = project.getMap().getGrid().getPixelsPerCell();
        double featherWorld = switch (type) {
            case "circle" -> Math.min(OverlayTextures.featherCells() * ppc, 0.4 * shape.getRadius());
            case "rect" -> Math.min(OverlayTextures.featherCells() * ppc, 0.4 * Math.min(shape.getWidth(), shape.getHeight()));
            default -> Math.min(OverlayTextures.featherCells() * ppc, 0.4 * shape.getStrokeWidth());
        };
        double feather = featherWorld * zoom;
        if (soft) {
            // Soft effects are cached images: stepping the clock at the animation rate lets frames above it reuse them.
            double softSeconds = Math.floor(seconds * renderer.settings.animationFps()) / renderer.settings.animationFps();
            softEffects.draw(gc, shape, type, texture, tile, OverlayTextures.layers(texture), alpha, softSeconds, tileWorld,
                    featherWorld, passes, playerMode, Tuning.EFFECT_SOFT_RESOLUTION.get(), width, height, camera);
            drawShapeBorder(gc, shape, type, edge, width, height, camera);
            return;
        }
        gc.save();
        for (OverlayTextures.Layer layer : OverlayTextures.layers(texture)) {
            double tileScreen = Math.max(8, tileWorld * layer.scale() * zoom);
            double phaseX = OverlayTextures.layerPhase(texture, layer, seconds, true);
            double phaseY = OverlayTextures.layerPhase(texture, layer, seconds, false);
            ImagePattern pattern = new ImagePattern(tile, originX + phaseX * tileScreen, originY + phaseY * tileScreen,
                    tileScreen, tileScreen, false);
            double layerAlpha = alpha * layer.alpha() * pulseFactor(layer, seconds);
            gc.setFill(pattern);
            gc.setStroke(pattern);
            // Soft textures are painted in several progressively inset passes whose combined alpha ramps up
            // towards the middle, so the edge fades out instead of ending in a hard cut.
            double previous = 0;
            for (int pass = 0; pass < passes; pass++) {
                double cumulative = soft ? Math.min(0.999, layerAlpha * smooth((pass + 1.0) / passes)) : layerAlpha;
                gc.setGlobalAlpha(soft ? 1 - (1 - cumulative) / (1 - previous) : layerAlpha);
                previous = cumulative;
                fillShapeInset(gc, shape, type, pattern, feather * pass / passes, width, height, camera);
            }
        }
        gc.restore();
        drawShapeBorder(gc, shape, type, edge, width, height, camera);
    }

    void drawShapeBorder(GraphicsContext gc, DmProject.OverlayShape shape, String type, Color edge, double width,
                         double height, DmProject.CameraState camera) {
        double zoom = camera.getZoom();
        if (shape.isBorder()) {
            gc.save();
            gc.setStroke(edge);
            gc.setLineWidth(3);
            if ("circle".equals(type)) {
                double cx = renderer.worldToScreenX(shape.getX(), width, camera);
                double cy = renderer.worldToScreenY(shape.getY(), height, camera);
                double r = shape.getRadius() * zoom;
                gc.strokeOval(cx - r, cy - r, r * 2, r * 2);
            } else if ("rect".equals(type)) {
                gc.strokeRect(renderer.worldToScreenX(shape.getX(), width, camera), renderer.worldToScreenY(shape.getY(), height, camera),
                        shape.getWidth() * zoom, shape.getHeight() * zoom);
            } else if ("brush".equals(type)) {
                strokeBrushOutline(gc, shape, width, height, camera);
            }
            gc.restore();
        }
    }

    void fillShapeInset(GraphicsContext gc, DmProject.OverlayShape shape, String type, Paint paint, double inset,
                        double width, double height, DmProject.CameraState camera) {
        double zoom = camera.getZoom();
        gc.setFill(paint);
        switch (type) {
            case "circle" -> {
                double cx = renderer.worldToScreenX(shape.getX(), width, camera);
                double cy = renderer.worldToScreenY(shape.getY(), height, camera);
                double r = Math.max(0.5, shape.getRadius() * zoom - inset);
                gc.fillOval(cx - r, cy - r, r * 2, r * 2);
            }
            case "rect" -> {
                double w = shape.getWidth() * zoom - 2 * inset;
                double h = shape.getHeight() * zoom - 2 * inset;
                if (w > 0 && h > 0) {
                    gc.fillRect(renderer.worldToScreenX(shape.getX(), width, camera) + inset,
                            renderer.worldToScreenY(shape.getY(), height, camera) + inset, w, h);
                }
            }
            case "brush" -> drawBrushStroke(gc, shape, paint, width, height, camera,
                    Math.max(1, shape.getStrokeWidth() * zoom - 2 * inset));
            default -> {
            }
        }
    }

    record BrushOutline(long key, List<double[]> polygons) {
    }

    final Map<String, BrushOutline> brushOutlines = new HashMap<>();
    final SoftEffectRenderer softEffects = new SoftEffectRenderer();

    /**
     * Outlines the final area covered by a freehand stroke: the stroked path is merged into one area (so movement
     * inside the stroke and self-crossings leave no lines) and only its boundary is drawn. Cached in world coordinates.
     */
    BrushOutline brushOutline(DmProject.OverlayShape shape) {
        List<Double> points = shape.getPoints();
        if (points.size() < 2) {
            return null;
        }
        long key = points.size() * 31L + Double.doubleToLongBits(shape.getStrokeWidth())
                + Double.doubleToLongBits(points.getLast()) * 17L;
        String id = shape.getId() == null ? "" : shape.getId();
        BrushOutline outline = brushOutlines.get(id);
        if (outline == null || outline.key() != key) {
            outline = new BrushOutline(key, computeBrushOutline(points, shape.getStrokeWidth()));
            brushOutlines.put(id, outline);
        }
        return outline;
    }

    void strokeBrushOutline(GraphicsContext gc, DmProject.OverlayShape shape, double width, double height,
                            DmProject.CameraState camera) {
        BrushOutline outline = brushOutline(shape);
        if (outline == null) {
            return;
        }
        for (double[] polygon : outline.polygons()) {
            gc.beginPath();
            for (int i = 0; i + 1 < polygon.length; i += 2) {
                double sx = renderer.worldToScreenX(polygon[i], width, camera);
                double sy = renderer.worldToScreenY(polygon[i + 1], height, camera);
                if (i == 0) {
                    gc.moveTo(sx, sy);
                } else {
                    gc.lineTo(sx, sy);
                }
            }
            gc.closePath();
            gc.stroke();
        }
    }

    static List<double[]> computeBrushOutline(List<Double> points, double strokeWidth) {
        double minGap = Math.max(1, strokeWidth * 0.12);
        Path2D.Double path = new Path2D.Double();
        double lastX = points.get(0);
        double lastY = points.get(1);
        path.moveTo(lastX, lastY);
        int count = points.size() / 2;
        for (int i = 1; i < count; i++) {
            double x = points.get(2 * i);
            double y = points.get(2 * i + 1);
            if (i == count - 1 || Math.hypot(x - lastX, y - lastY) >= minGap) {
                path.lineTo(x, y);
                lastX = x;
                lastY = y;
            }
        }
        if (count == 1) {
            path.lineTo(lastX + 0.01, lastY);
        }
        Shape stroked = new BasicStroke((float) Math.max(1, strokeWidth),
                BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND).createStrokedShape(path);
        Area area = new Area(stroked);
        List<double[]> polygons = new ArrayList<>();
        List<Double> current = new ArrayList<>();
        double[] coords = new double[6];
        PathIterator it = new FlatteningPathIterator(area.getPathIterator(null),
                Math.max(0.3, strokeWidth * 0.02));
        while (!it.isDone()) {
            int type = it.currentSegment(coords);
            if (type == PathIterator.SEG_MOVETO) {
                flushPolygon(current, polygons);
                current.add(coords[0]);
                current.add(coords[1]);
            } else if (type == PathIterator.SEG_LINETO) {
                current.add(coords[0]);
                current.add(coords[1]);
            } else if (type == PathIterator.SEG_CLOSE) {
                flushPolygon(current, polygons);
            }
            it.next();
        }
        flushPolygon(current, polygons);
        return polygons;
    }

    static void flushPolygon(List<Double> current, List<double[]> polygons) {
        if (current.size() >= 6) {
            polygons.add(current.stream().mapToDouble(Double::doubleValue).toArray());
        }
        current.clear();
    }

    void drawBrushStroke(GraphicsContext gc, DmProject.OverlayShape shape, Paint fill, double width, double height, DmProject.CameraState camera) {
        drawBrushStroke(gc, shape, fill, width, height, camera, Math.max(1, shape.getStrokeWidth() * camera.getZoom()));
    }

    void drawBrushStroke(GraphicsContext gc, DmProject.OverlayShape shape, Paint fill, double width, double height,
                         DmProject.CameraState camera, double lineWidth) {
        List<Double> points = shape.getPoints();
        int n = points.size() / 2;
        if (n == 0) {
            return;
        }
        if (n == 1) {
            double cx = renderer.worldToScreenX(points.get(0), width, camera);
            double cy = renderer.worldToScreenY(points.get(1), height, camera);
            gc.fillOval(cx - lineWidth / 2, cy - lineWidth / 2, lineWidth, lineWidth);
            return;
        }
        double[] xs = new double[n];
        double[] ys = new double[n];
        for (int i = 0; i < n; i++) {
            xs[i] = renderer.worldToScreenX(points.get(2 * i), width, camera);
            ys[i] = renderer.worldToScreenY(points.get(2 * i + 1), height, camera);
        }
        // One stroked path keeps the alpha uniform where the stroke overlaps itself.
        gc.setStroke(fill);
        gc.setLineWidth(lineWidth);
        gc.setLineCap(StrokeLineCap.ROUND);
        gc.setLineJoin(StrokeLineJoin.ROUND);
        gc.strokePolyline(xs, ys, n);
        gc.setLineCap(StrokeLineCap.BUTT);
        gc.setLineJoin(StrokeLineJoin.MITER);
    }
}
