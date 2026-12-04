package dmmt.render;

import dmmt.model.DmProject;
import dmmt.service.Tuning;
import dmmt.ui.Icons;
import org.kordamp.ikonli.materialdesign2.MaterialDesignE;
import javafx.geometry.VPos;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.image.Image;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.Text;
import javafx.scene.text.TextAlignment;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static dmmt.render.CanvasMapRenderer.*;

/**
 * Text boxes: their background, border and laid-out text (cached per box), rotated on the player view, and the
 * DM's hidden-text badges.
 */
final class TextPass {
    private final CanvasMapRenderer renderer;
    final Text measureText = new Text();
    final Map<Integer, Font> fontCache = new HashMap<>();
    final Map<String, CachedTextLayout> textLayouts = new HashMap<>();
    static final double TEXT_BOX_PADDING = 12;
    static final double TEXT_BOX_CORNER_RADIUS = 12;
    static final double TEXT_BOX_BORDER_WIDTH = 6;

    record CachedTextLayout(List<DmProject.TextRun> runs, double width, TextLayout.Result result) {
    }

    TextPass(CanvasMapRenderer renderer) {
        this.renderer = renderer;
    }

    boolean textTouchesScreen(DmProject.TextBox box, int turns, double width, double height,
                              DmProject.CameraState camera) {
        double[] footprint = TextBoxGeometry.bounds(box, turns);
        double fx = renderer.worldToScreenX(footprint[0], width, camera);
        double fy = renderer.worldToScreenY(footprint[1], height, camera);
        return fx <= width && fy <= height && fx + (footprint[2] - footprint[0]) * camera.getZoom() >= 0
                && fy + (footprint[3] - footprint[1]) * camera.getZoom() >= 0;
    }

    /** Text boxes sit above the map, lighting and effects but below fog, so fog still hides them from players. */
    void drawTextBoxes(GraphicsContext gc, DmProject project, double width, double height,
                       DmProject.CameraState camera, boolean playerMode) {
        double zoom = camera.getZoom();
        textLayouts.keySet().retainAll(project.getTextBoxes().stream().map(DmProject.TextBox::getId).toList());
        TextLayout.Metrics metrics = new FxMetrics();
        int turns = playerMode ? renderer.settings.textQuarterTurns() : 0;
        for (DmProject.TextBox box : project.getTextBoxes()) {
            if (!playerMode && box.getId() != null && box.getId().equals(renderer.editingTextBoxId)) {
                continue;
            }
            if (playerMode && !box.isPlayerVisible()) {
                continue;
            }
            if (!textTouchesScreen(box, turns, width, height, camera)) {
                continue;
            }
            double innerWidth = box.getWidth() - 2 * TEXT_BOX_PADDING;
            double sw = box.getWidth() * zoom;
            double sh = box.getHeight() * zoom;
            double centerX = renderer.worldToScreenX(TextBoxGeometry.centerX(box), width, camera);
            double centerY = renderer.worldToScreenY(TextBoxGeometry.centerY(box), height, camera);
            gc.save();
            if (!playerMode && !box.isPlayerVisible() && !box.isRoomLabel()) {
                gc.setGlobalAlpha(Tuning.HIDDEN_TEXT_OPACITY.get());
            }
            gc.translate(centerX, centerY);
            gc.rotate(90.0 * turns);
            gc.translate(-sw / 2, -sh / 2);
            double sx = 0;
            double sy = 0;
            double arc = Math.min(TEXT_BOX_CORNER_RADIUS, Math.min(box.getWidth(), box.getHeight()) / 2.0) * zoom * 2;
            Color background = parseColor(box.getBackgroundColor());
            Color border = parseColor(box.getBorderColor());
            double lineWidth = border.getOpacity() > 0 ? Math.max(1, TEXT_BOX_BORDER_WIDTH * zoom) : 0;
            // Fill and stroke share the border's center line so the fill never shows outside the border.
            double inset = lineWidth / 2;
            double innerArc = Math.max(0, arc - lineWidth);
            if (background.getOpacity() > 0) {
                gc.setFill(background);
                gc.fillRoundRect(sx + inset, sy + inset, sw - lineWidth, sh - lineWidth, innerArc, innerArc);
            }
            if (lineWidth > 0) {
                gc.setStroke(border);
                gc.setLineWidth(lineWidth);
                gc.strokeRoundRect(sx + inset, sy + inset, sw - lineWidth, sh - lineWidth, innerArc, innerArc);
            }
            if (innerWidth <= 0) {
                gc.restore();
                continue;
            }
            TextLayout.Result layout = layoutFor(box, innerWidth, metrics);
            gc.save();
            gc.beginPath();
            gc.rect(sx, sy, sw, sh);
            gc.closePath();
            gc.clip();
            double innerHeight = box.getHeight() - 2 * TEXT_BOX_PADDING;
            double topOffset = Math.max(0, (innerHeight - layout.totalHeight()) / 2);
            gc.translate(sx + TEXT_BOX_PADDING * zoom, (sy + (TEXT_BOX_PADDING + topOffset) * zoom));
            gc.scale(zoom, zoom);
            gc.setTextAlign(TextAlignment.LEFT);
            gc.setTextBaseline(VPos.BASELINE);
            for (TextLayout.Line line : layout.lines()) {
                for (TextLayout.Fragment fragment : line.fragments()) {
                    gc.setFont(fontFor(fragment.fontSize()));
                    gc.setFill(parseColor(fragment.color()));
                    gc.fillText(fragment.text(), fragment.x(), line.y() + line.baseline());
                }
            }
            gc.restore();
            gc.restore();
        }
        if (!playerMode) {
            drawHiddenTextBadges(gc, project, width, height, camera);
        }
    }

    /** Crossed-out eye at the center of every text box that players cannot see. */
    void drawHiddenTextBadges(GraphicsContext gc, DmProject project, double width, double height,
                              DmProject.CameraState camera) {
        double r = 11;
        for (DmProject.TextBox box : project.getTextBoxes()) {
            if (box.isRoomLabel() || box.isPlayerVisible() || (box.getId() != null && box.getId().equals(renderer.editingTextBoxId))) {
                continue;
            }
            double cx = renderer.worldToScreenX(box.getX() + box.getWidth() / 2.0, width, camera);
            double cy = renderer.worldToScreenY(box.getY() + box.getHeight() / 2.0, height, camera);
            if (cx < -r || cy < -r || cx > width + r || cy > height + r) {
                continue;
            }
            gc.setFill(Color.color(0.1, 0.1, 0.12, 0.8));
            gc.fillOval(cx - r, cy - r, r * 2, r * 2);
            Image glyph = Icons.image(MaterialDesignE.EYE_OFF_OUTLINE, 14, Color.web("#dddddd"));
            if (glyph != null) {
                gc.drawImage(glyph, Math.round(cx - glyph.getWidth() / 2.0), Math.round(cy - glyph.getHeight() / 2.0));
            }
        }
    }

    TextLayout.Result layoutFor(DmProject.TextBox box, double innerWidth, TextLayout.Metrics metrics) {
        CachedTextLayout cached = textLayouts.get(box.getId());
        if (cached != null && cached.width == innerWidth && cached.runs.equals(box.getRuns())) {
            return cached.result;
        }
        List<DmProject.TextRun> snapshot = new ArrayList<>();
        for (DmProject.TextRun run : box.getRuns()) {
            snapshot.add(DmProject.TextRun.builder().text(run.getText()).fontSize(run.getFontSize()).color(run.getColor()).build());
        }
        TextLayout.Result result = TextLayout.layout(snapshot, innerWidth, metrics);
        textLayouts.put(box.getId(), new CachedTextLayout(snapshot, innerWidth, result));
        return result;
    }

    /**
     * Resizes an auto-size box to its text: wrapped at {@code maxWidth}, otherwise as wide as the longest line.
     * An empty box is one line of {@code emptyFontSize} high.
     */
    void fitTextBox(DmProject.TextBox box, double maxWidth, int emptyFontSize) {
        TextLayout.fitBox(box, maxWidth, emptyFontSize, TEXT_BOX_PADDING, new FxMetrics());
    }

    Font fontFor(int size) {
        return fontCache.computeIfAbsent(size, s -> Font.font(s));
    }

    final class FxMetrics implements TextLayout.Metrics {
        @Override
        public double width(String text, int fontSize) {
            measureText.setFont(fontFor(fontSize));
            measureText.setText(text);
            return measureText.getLayoutBounds().getWidth();
        }

        @Override
        public double lineHeight(int fontSize) {
            measureText.setFont(fontFor(fontSize));
            measureText.setText("Ag");
            return measureText.getLayoutBounds().getHeight();
        }

        @Override
        public double ascent(int fontSize) {
            measureText.setFont(fontFor(fontSize));
            measureText.setText("Ag");
            return measureText.getBaselineOffset();
        }
    }
}
