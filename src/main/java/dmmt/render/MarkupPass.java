package dmmt.render;

import dmmt.model.DmProject;
import dmmt.service.Tuning;
import dmmt.ui.Icons;
import org.kordamp.ikonli.Ikon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignD;
import org.kordamp.ikonli.materialdesign2.MaterialDesignL;
import org.kordamp.ikonli.materialdesign2.MaterialDesignW;
import javafx.geometry.VPos;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.image.Image;
import javafx.scene.paint.Color;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;

import java.util.List;

import static dmmt.render.CanvasMapRenderer.*;

/**
 * The DM's map markup above the fog: walls, doors and windows with their badges, pings, the laser pointer,
 * light tokens and the player viewport frame with its title bar.
 */
final class MarkupPass {
    private final CanvasMapRenderer renderer;
    static final Font VIEWPORT_TITLE_FONT = Font.font("System", FontWeight.BOLD, 12);
    static final double VIEWPORT_RESET_WIDTH = 46;
    static final double VIEWPORT_RESET_MIN_BAR = 190;
    static final double VIEWPORT_ZOOM_MIN_BAR = 130;

    /** Zoom text (e.g. "125%") and whether it differs from normal zoom; shown in the player viewport's title bar. */
    String viewportZoomLabel = "";
    boolean viewportZoomChanged;

    MarkupPass(CanvasMapRenderer renderer) {
        this.renderer = renderer;
    }

    void drawLightTokens(GraphicsContext gc, DmProject project, double width, double height, DmProject.CameraState camera, String selectedLightId) {
        for (DmProject.LightSource light : project.getLighting().getLights()) {
            double x = renderer.worldToScreenX(light.getX(), width, camera);
            double y = renderer.worldToScreenY(light.getY(), height, camera);
            boolean selected = light.getId() != null && light.getId().equals(selectedLightId);
            boolean mapLamp = light.getRevealMode() == DmProject.RevealMode.NONE;
            if (selected) {
                double radius = light.getRange() * camera.getZoom();
                gc.setStroke(Color.color(1, 0.9, 0.3, 0.8));
                gc.setLineWidth(1.5);
                gc.setLineDashes(8, 6);
                gc.strokeOval(x - radius, y - radius, radius * 2, radius * 2);
                gc.setLineDashes();
            }
            double r = mapLamp ? 5 : 8;
            Color color;
            try {
                color = Color.web(light.getColor() == null ? "#FFD9A0" : light.getColor());
            } catch (IllegalArgumentException ex) {
                color = Color.ORANGE;
            }
            if (!light.isEnabled()) {
                gc.setFill(Color.color(0.15, 0.15, 0.15, 0.75));
                gc.fillOval(x - r, y - r, r * 2, r * 2);
                gc.setStroke(color.deriveColor(0, 1, 1, 0.9));
                gc.setLineWidth(selected ? 2.5 : 1.5);
                gc.strokeOval(x - r, y - r, r * 2, r * 2);
                continue;
            }
            gc.setFill(mapLamp ? color.deriveColor(0, 1, 1, 0.7) : color);
            gc.fillOval(x - r, y - r, r * 2, r * 2);
            gc.setStroke(selected ? Color.YELLOW : Color.color(0, 0, 0, 0.8));
            gc.setLineWidth(selected ? 2.5 : 1.5);
            gc.strokeOval(x - r, y - r, r * 2, r * 2);
            if (!mapLamp) {
                gc.setFill(Color.color(0, 0, 0, 0.8));
                gc.fillOval(x - 2, y - 2, 4, 4);
            }
        }
    }

    void drawWalls(GraphicsContext gc, List<DmProject.WallSegment> walls, double width, double height, DmProject.CameraState camera) {
        gc.setStroke(Color.web(Tuning.WALL_COLOR.get(), Tuning.WALL_OPACITY.get()));
        gc.setLineWidth(2);
        for (DmProject.WallSegment wall : walls) {
            gc.strokeLine(
                    renderer.worldToScreenX(wall.getX1(), width, camera),
                    renderer.worldToScreenY(wall.getY1(), height, camera),
                    renderer.worldToScreenX(wall.getX2(), width, camera),
                    renderer.worldToScreenY(wall.getY2(), height, camera)
            );
        }
    }

    static boolean isOpen(DmProject.Interactable interactable) {
        return "open".equalsIgnoreCase(interactable.getState());
    }

    static boolean isWindow(DmProject.Interactable interactable) {
        return "window".equalsIgnoreCase(interactable.getType());
    }

    static Color interactableColor(DmProject.Interactable interactable) {
        if (isWindow(interactable)) {
            return Color.web(isOpen(interactable) ? Tuning.WINDOW_OPEN_COLOR.get() : Tuning.WINDOW_CLOSED_COLOR.get());
        }
        return Color.web(isOpen(interactable) ? Tuning.DOOR_OPEN_COLOR.get() : Tuning.DOOR_CLOSED_COLOR.get());
    }

    void drawInteractableBadges(GraphicsContext gc, List<DmProject.Interactable> interactables, double width, double height,
                                DmProject.CameraState camera, String hoveredId) {
        double r = INTERACTABLE_BADGE_RADIUS;
        for (DmProject.Interactable interactable : interactables) {
            double sx1 = renderer.worldToScreenX(interactable.getX1(), width, camera);
            double sy1 = renderer.worldToScreenY(interactable.getY1(), height, camera);
            double sx2 = renderer.worldToScreenX(interactable.getX2(), width, camera);
            double sy2 = renderer.worldToScreenY(interactable.getY2(), height, camera);
            double cx = (sx1 + sx2) / 2.0;
            double cy = (sy1 + sy2) / 2.0;
            if (cx < -r || cy < -r || cx > width + r || cy > height + r) {
                continue;
            }
            boolean hovered = interactable.getId() != null && interactable.getId().equals(hoveredId);
            Color color = interactableColor(interactable);
            if (hovered) {
                gc.setStroke(color.deriveColor(0, 1, 1.2, 0.9));
                gc.setLineWidth(8);
                gc.setLineCap(StrokeLineCap.ROUND);
                gc.strokeLine(sx1, sy1, sx2, sy2);
                gc.setLineCap(StrokeLineCap.SQUARE);
            }
            double radius = hovered ? r + 2 : r;
            gc.setFill(Color.color(0.1, 0.1, 0.12, hovered ? 0.95 : 0.85));
            gc.fillOval(cx - radius, cy - radius, radius * 2, radius * 2);
            gc.setStroke(hovered ? Color.WHITE : color);
            gc.setLineWidth(2);
            gc.strokeOval(cx - radius, cy - radius, radius * 2, radius * 2);
            Ikon ikon = isWindow(interactable)
                    ? (isOpen(interactable) ? MaterialDesignW.WINDOW_OPEN_VARIANT : MaterialDesignW.WINDOW_CLOSED_VARIANT)
                    : (isOpen(interactable) ? MaterialDesignD.DOOR_OPEN : MaterialDesignD.DOOR_CLOSED);
            Image glyph = Icons.image(ikon, 14, color.deriveColor(0, 0.6, 1.4, 1));
            if (glyph != null) {
                gc.drawImage(glyph, Math.round(cx - glyph.getWidth() / 2.0), Math.round(cy - glyph.getHeight() / 2.0));
            }
            if (interactable.isLocked()) {
                gc.setFill(Color.web("#F2BB55"));
                gc.fillOval(cx + 4, cy + 4, 12, 12);
                Image lock = Icons.image(MaterialDesignL.LOCK, 10, Color.web("#202024"));
                if (lock != null) gc.drawImage(lock, Math.round(cx + 5), Math.round(cy + 5));
            }
        }
    }

    void drawInteractables(GraphicsContext gc, List<DmProject.Interactable> interactables, double width, double height, DmProject.CameraState camera) {
        gc.setLineWidth(4);
        for (DmProject.Interactable interactable : interactables) {
            gc.setStroke(interactableColor(interactable));
            gc.strokeLine(
                    renderer.worldToScreenX(interactable.getX1(), width, camera),
                    renderer.worldToScreenY(interactable.getY1(), height, camera),
                    renderer.worldToScreenX(interactable.getX2(), width, camera),
                    renderer.worldToScreenY(interactable.getY2(), height, camera)
            );
        }
    }

    void drawPings(GraphicsContext gc, DmProject project, double width, double height, DmProject.CameraState camera) {
        long now = System.currentTimeMillis();
        project.getActivePings().removeIf(p -> now - p.getCreatedAtMillis() > p.getDurationMillis());
        Color color = Color.web(Tuning.PING_COLOR.get());
        double startRadius = Tuning.PING_START_RADIUS.get();
        double grow = Tuning.PING_GROW.get();
        for (DmProject.PingEvent ping : project.getActivePings()) {
            double progress = Math.min(1.0, (now - ping.getCreatedAtMillis()) / (double) ping.getDurationMillis());
            double alpha = 1.0 - progress;
            double radius = startRadius + grow * progress;
            double x = renderer.worldToScreenX(ping.getX(), width, camera);
            double y = renderer.worldToScreenY(ping.getY(), height, camera);
            gc.setStroke(Color.color(color.getRed(), color.getGreen(), color.getBlue(), alpha));
            gc.setLineWidth(3);
            gc.strokeOval(x - radius, y - radius, radius * 2, radius * 2);
            gc.setFill(Color.color(color.getRed(), color.getGreen(), color.getBlue(), alpha * 0.7));
            gc.fillOval(x - 6, y - 6, 12, 12);
        }
    }

    /** Draws the laser trail (oldest first) and, if {@code dotActive}, the bright dot at the newest point. */
    void drawLaser(GraphicsContext gc, List<LaserPoint> trail, boolean dotActive, double dotRadius,
                   double width, double height, DmProject.CameraState camera) {
        if (trail.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        double trailMillis = Math.max(1, laserTrailMillis());
        Color color = Color.web(Tuning.LASER_COLOR.get());
        double red = color.getRed();
        double green = color.getGreen();
        double blue = color.getBlue();
        gc.save();
        gc.setLineCap(javafx.scene.shape.StrokeLineCap.ROUND);
        for (int i = 1; i < trail.size(); i++) {
            LaserPoint a = trail.get(i - 1);
            LaserPoint b = trail.get(i);
            double alpha = 1.0 - Math.min(1.0, (now - b.millis()) / trailMillis);
            if (alpha <= 0) {
                continue;
            }
            gc.setStroke(Color.color(red, green, blue, alpha * 0.8));
            gc.setLineWidth(Math.max(1.5, dotRadius * 1.4 * alpha));
            gc.strokeLine(renderer.worldToScreenX(a.x(), width, camera), renderer.worldToScreenY(a.y(), height, camera),
                    renderer.worldToScreenX(b.x(), width, camera), renderer.worldToScreenY(b.y(), height, camera));
        }
        if (dotActive) {
            LaserPoint p = trail.getLast();
            double x = renderer.worldToScreenX(p.x(), width, camera);
            double y = renderer.worldToScreenY(p.y(), height, camera);
            gc.setFill(Color.color(red, green, blue, 0.35));
            gc.fillOval(x - dotRadius * 2, y - dotRadius * 2, dotRadius * 4, dotRadius * 4);
            gc.setFill(Color.color(red, green, blue, 1));
            gc.fillOval(x - dotRadius, y - dotRadius, dotRadius * 2, dotRadius * 2);
            gc.setFill(color.interpolate(Color.WHITE, 0.75).deriveColor(0, 1, 1, 0.9));
            gc.fillOval(x - dotRadius * 0.4, y - dotRadius * 0.4, dotRadius * 0.8, dotRadius * 0.8);
        }
        gc.restore();
    }

    void drawViewportRect(GraphicsContext gc, WorldRect rect, double width, double height, DmProject.CameraState camera) {
        double x = renderer.worldToScreenX(rect.x(), width, camera);
        double y = renderer.worldToScreenY(rect.y(), height, camera);
        double w = rect.width() * camera.getZoom();
        double h = rect.height() * camera.getZoom();
        double barHeight = VIEWPORT_TITLE_BAR_HEIGHT;
        double barY = y - barHeight;

        gc.setFill(Color.color(0.0, 0.55, 0.62, 0.9));
        gc.fillRect(x - 1, barY, w + 2, barHeight);
        gc.setStroke(Color.CYAN);
        gc.setLineWidth(2);
        gc.strokeRect(x, y, w, h);

        gc.save();
        gc.beginPath();
        gc.rect(x, barY, w, barHeight);
        gc.clip();
        gc.setFill(Color.WHITE);
        gc.setFont(VIEWPORT_TITLE_FONT);
        gc.setTextAlign(TextAlignment.LEFT);
        gc.setTextBaseline(VPos.CENTER);
        gc.fillText("Player view", x + 8, barY + barHeight / 2.0);
        if (w >= VIEWPORT_ZOOM_MIN_BAR) {
            boolean button = w >= VIEWPORT_RESET_MIN_BAR;
            double right = x + w - 6;
            if (button) {
                double bw = VIEWPORT_RESET_WIDTH;
                double bh = barHeight - 6;
                double bx = right - bw;
                double by = barY + 3;
                gc.setFill(Color.color(1, 1, 1, viewportZoomChanged ? 0.35 : 0.12));
                gc.fillRoundRect(bx, by, bw, bh, 6, 6);
                gc.setFill(viewportZoomChanged ? Color.WHITE : Color.color(1, 1, 1, 0.55));
                gc.setTextAlign(TextAlignment.CENTER);
                gc.fillText("Reset", bx + bw / 2.0, barY + barHeight / 2.0);
                right = bx - 8;
            }
            gc.setFill(Color.WHITE);
            gc.setTextAlign(TextAlignment.RIGHT);
            gc.fillText(viewportZoomLabel, right, barY + barHeight / 2.0);
        }
        gc.restore();
    }

    /** True if the screen point lies on the draggable title bar drawn above the player viewport rectangle. */
    boolean isOnViewportTitleBar(WorldRect rect, double screenX, double screenY,
                                 double width, double height, DmProject.CameraState camera) {
        if (rect == null) {
            return false;
        }
        double x = renderer.worldToScreenX(rect.x(), width, camera);
        double y = renderer.worldToScreenY(rect.y(), height, camera);
        double w = rect.width() * camera.getZoom();
        return screenX >= x - 1 && screenX <= x + w + 1
                && screenY >= y - VIEWPORT_TITLE_BAR_HEIGHT && screenY <= y + 1;
    }

    /** True if the screen point lies on the zoom reset button in the player viewport's title bar. */
    boolean isOnViewportResetButton(WorldRect rect, double screenX, double screenY,
                                    double width, double height, DmProject.CameraState camera) {
        if (rect == null) {
            return false;
        }
        double x = renderer.worldToScreenX(rect.x(), width, camera);
        double y = renderer.worldToScreenY(rect.y(), height, camera);
        double w = rect.width() * camera.getZoom();
        if (w < VIEWPORT_RESET_MIN_BAR) {
            return false;
        }
        double right = x + w - 6;
        return screenX >= right - VIEWPORT_RESET_WIDTH && screenX <= right
                && screenY >= y - VIEWPORT_TITLE_BAR_HEIGHT + 3 && screenY <= y - 3;
    }
}
