package dmmt.app.dice;

import javafx.geometry.VPos;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.RadialGradient;
import javafx.scene.paint.Stop;
import javafx.scene.shape.StrokeLineJoin;
import javafx.scene.text.TextAlignment;

import java.util.List;

/**
 * Draws the {@link DiceProjection} of a frame with flat {@link GraphicsContext} calls (the approved mock-up's look):
 * shadow blobs first, then each die's faces filled with the shaded body colour, a soft light gradient, a highlight for
 * gloss and glass, the edge colour or a dark line, and the numbers in the design's font ({@link DiceFonts}). JavaFX
 * application thread only.
 */
final class DiceRenderer {
    private static final Color SECRET = Color.web("#e0b04a");

    private DiceRenderer() {
    }

    static void draw(GraphicsContext gc, List<DiceProjection.DieDraw> dice) {
        for (DiceProjection.DieDraw die : dice) drawShadow(gc, die.shadow());
        for (DiceProjection.DieDraw die : dice) if (die.glow() != null) drawGlow(gc, die.glow());
        for (DiceProjection.DieDraw die : dice) drawDie(gc, die);
    }

    /** The duality glow under a die: a soft halo, and the rays of a critical's burst. */
    private static void drawGlow(GraphicsContext gc, DiceProjection.Glow glow) {
        double[] c = glow.rgb();
        if (glow.radius() > 0 && glow.alpha() > 0) {
            gc.setFill(new RadialGradient(0, 0, glow.x(), glow.y(), glow.radius(), false, CycleMethod.NO_CYCLE,
                    new Stop(0.09, color(c, glow.alpha())), new Stop(0.55, color(c, glow.alpha() * 0.4)), new Stop(1, color(c, 0))));
            gc.fillOval(glow.x() - glow.radius(), glow.y() - glow.radius(), glow.radius() * 2, glow.radius() * 2);
        }
        if (glow.burstAlpha() <= 0) return;
        gc.setStroke(color(glow.burstRgb(), glow.burstAlpha()));
        gc.setLineWidth(Math.max(1.5, glow.burstOuter() * 0.06));
        gc.setLineCap(javafx.scene.shape.StrokeLineCap.ROUND);
        for (int r = 0; r < DiceProjection.BURST_RAYS; r++) {
            double angle = r * Math.PI * 2 / DiceProjection.BURST_RAYS, cos = Math.cos(angle), sin = Math.sin(angle);
            gc.strokeLine(glow.x() + cos * glow.burstInner(), glow.y() + sin * glow.burstInner(),
                    glow.x() + cos * glow.burstOuter(), glow.y() + sin * glow.burstOuter());
        }
    }

    private static Color color(double[] rgb, double alpha) {
        return Color.rgb((int) Math.round(Math.clamp(rgb[0], 0, 255)), (int) Math.round(Math.clamp(rgb[1], 0, 255)),
                (int) Math.round(Math.clamp(rgb[2], 0, 255)), clamp(alpha));
    }

    private static void drawShadow(GraphicsContext gc, DiceProjection.Shadow shadow) {
        if (shadow.radius() <= 0 || shadow.alpha() <= 0) return;
        gc.setFill(new RadialGradient(0, 0, shadow.x(), shadow.y(), shadow.radius(), false, CycleMethod.NO_CYCLE,
                new Stop(0, Color.rgb(0, 0, 0, clamp(shadow.alpha()))), new Stop(1, Color.TRANSPARENT)));
        gc.fillOval(shadow.x() - shadow.radius(), shadow.y() - shadow.radius(), shadow.radius() * 2, shadow.radius() * 2);
    }

    private static void drawDie(GraphicsContext gc, DiceProjection.DieDraw die) {
        boolean glass = die.finish().equals("glass"), gloss = die.finish().equals("gloss");
        Color ink = Color.web(die.ink());
        gc.save();
        gc.setGlobalAlpha(clamp(die.opacity()));
        gc.setLineJoin(StrokeLineJoin.ROUND);
        for (DiceProjection.FaceDraw face : die.faces()) {
            double[] rgb = face.rgb();
            gc.setFill(Color.rgb(channel(rgb[0]), channel(rgb[1]), channel(rgb[2]), face.alpha()));
            gc.fillPolygon(face.xs(), face.ys(), face.xs().length);
            if (!face.up()) {
                gc.setStroke(Color.rgb(255, 255, 255, 0.18));
                gc.setLineWidth(1);
                gc.strokePolygon(face.xs(), face.ys(), face.xs().length);
                continue;
            }
            // Soft shading across the face: lighter towards the light.
            gc.setFill(gradient(face, glass));
            gc.fillPolygon(face.xs(), face.ys(), face.xs().length);
            if (gloss || glass) {
                gc.setFill(Color.rgb(255, 255, 255, clamp(face.spec() * (glass ? 0.55 : 0.45))));
                gc.fillPolygon(face.xs(), face.ys(), face.xs().length);
            }
            if (face.innerRim()) drawInnerRim(gc, face);
            if (face.smooth()) continue; // a coin's rim: one round band, no face edges
            // Face edges: the design's edge colour, or a dark line.
            gc.setStroke(die.edge() != null ? Color.web(die.edge())
                    : glass ? Color.rgb(255, 255, 255, 0.55) : Color.rgb(0, 0, 0, 0.45));
            gc.setLineWidth(die.edgeWidth());
            gc.strokePolygon(face.xs(), face.ys(), face.xs().length);
            for (DiceProjection.Label label : face.labels()) drawLabel(gc, label, ink, die.font(), die.opacity());
        }
        if (die.ring() != null) {
            // The DM's secret dice: a gold ring, so the DM knows the players see "?".
            DiceProjection.Ring ring = die.ring();
            gc.setGlobalAlpha(clamp(die.opacity() * 0.9));
            gc.setLineDashes(ring.dash(), ring.gap());
            gc.setStroke(SECRET);
            gc.setLineWidth(ring.lineWidth());
            gc.strokeOval(ring.x() - ring.radius(), ring.y() - ring.radius(), ring.radius() * 2, ring.radius() * 2);
            gc.setLineDashes((double[]) null);
        }
        gc.restore();
    }

    /** A coin cap's raised inner rim: a dark groove with a light ridge beside it, inside the edge (as the 3D coin paints it). */
    private static void drawInnerRim(GraphicsContext gc, DiceProjection.FaceDraw face) {
        strokeShrunk(gc, face, 0.8, Color.rgb(0, 0, 0, 0.3), Math.max(1, face.radius() * 0.06));
        strokeShrunk(gc, face, 0.84, Color.rgb(255, 255, 255, 0.22), Math.max(0.6, face.radius() * 0.025));
    }

    private static void strokeShrunk(GraphicsContext gc, DiceProjection.FaceDraw face, double k, Color color, double width) {
        int n = face.xs().length;
        double[] xs = new double[n], ys = new double[n];
        for (int i = 0; i < n; i++) {
            xs[i] = face.centerX() + (face.xs()[i] - face.centerX()) * k;
            ys[i] = face.centerY() + (face.ys()[i] - face.centerY()) * k;
        }
        gc.setStroke(color);
        gc.setLineWidth(width);
        gc.strokePolygon(xs, ys, n);
    }

    private static RadialGradient gradient(DiceProjection.FaceDraw face, boolean glass) {
        double dx = face.focusX() - face.centerX(), dy = face.focusY() - face.centerY();
        double distance = face.radius() <= 0 ? 0 : Math.min(0.95, Math.hypot(dx, dy) / face.radius());
        return new RadialGradient(Math.toDegrees(Math.atan2(dy, dx)), distance, face.centerX(), face.centerY(),
                Math.max(0.01, face.radius()), false, CycleMethod.NO_CYCLE,
                new Stop(0, Color.rgb(255, 255, 255, glass ? 0.12 : 0.08)), new Stop(1, Color.rgb(0, 0, 0, 0.12)));
    }

    private static void drawLabel(GraphicsContext gc, DiceProjection.Label label, Color ink, String font, double opacity) {
        double size = fittedSize(label, font);
        if (!(size > 0.5)) return;
        double[] m = label.transform();
        gc.save();
        gc.transform(m[0], m[1], m[2], m[3], m[4], m[5]);
        gc.setGlobalAlpha(clamp(opacity * label.dim()));
        gc.setFont(DiceFonts.font(font, size));
        gc.setTextAlign(TextAlignment.CENTER);
        gc.setTextBaseline(VPos.CENTER);
        gc.setLineWidth(size * 0.12);
        gc.setLineJoin(StrokeLineJoin.ROUND);
        gc.setStroke(Color.rgb(0, 0, 0, 0.3));
        gc.strokeText(label.text(), 0, size * 0.04);
        gc.setFill(ink);
        gc.fillText(label.text(), 0, size * 0.04);
        if (label.underline()) gc.fillRect(-size * 0.25, size * 0.48, size * 0.5, size * 0.08);
        gc.restore();
    }

    /** The label's size, made smaller so its text fits {@code maxWidth} when it has one (a coin's word). */
    static double fittedSize(DiceProjection.Label label, String font) {
        double size = label.size();
        if (label.maxWidth() <= 0 || !(size > 0.5)) return size;
        javafx.scene.text.Text probe = new javafx.scene.text.Text(label.text());
        probe.setFont(DiceFonts.font(font, size));
        double width = probe.getLayoutBounds().getWidth();
        return width > label.maxWidth() ? size * label.maxWidth() / width : size;
    }

    private static int channel(double value) {
        return (int) Math.round(Math.max(0, Math.min(255, value)));
    }

    private static double clamp(double value) {
        return Math.max(0, Math.min(1, value));
    }
}
