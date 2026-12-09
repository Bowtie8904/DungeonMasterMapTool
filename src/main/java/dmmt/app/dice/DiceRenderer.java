package dmmt.app.dice;

import javafx.geometry.VPos;
import javafx.scene.SnapshotParameters;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.image.Image;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.RadialGradient;
import javafx.scene.paint.Stop;
import javafx.scene.shape.StrokeLineJoin;
import javafx.scene.text.Text;
import javafx.scene.text.TextAlignment;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
            if (face.up() && !glass) {
                // An opaque face in one fill: its colour with the soft shading and the gloss highlight composited in
                // (each polygon fill is rasterized on the CPU, so three fills per face made many dice slow).
                gc.setFill(shadedFace(face, gloss));
                gc.fillPolygon(face.xs(), face.ys(), face.xs().length);
            } else {
                gc.setFill(Color.rgb(channel(rgb[0]), channel(rgb[1]), channel(rgb[2]), face.alpha()));
                gc.fillPolygon(face.xs(), face.ys(), face.xs().length);
                if (!face.up()) {
                    gc.setStroke(Color.rgb(255, 255, 255, 0.18));
                    gc.setLineWidth(1);
                    gc.strokePolygon(face.xs(), face.ys(), face.xs().length);
                    continue;
                }
                // Soft shading across the face: lighter towards the light.
                gc.setFill(gradient(face, true));
                gc.fillPolygon(face.xs(), face.ys(), face.xs().length);
                gc.setFill(Color.rgb(255, 255, 255, clamp(face.spec() * 0.55)));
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

    /** The soft shading over a glass face: lighter towards the light, darker away from it. */
    private static RadialGradient gradient(DiceProjection.FaceDraw face, boolean glass) {
        return shading(face, Color.rgb(255, 255, 255, glass ? 0.12 : 0.08), Color.rgb(0, 0, 0, 0.12));
    }

    /**
     * An opaque face's colour with the shading ({@link #gradient}, white 0.08 to black 0.12) and, on gloss, the highlight
     * (white at {@code spec * 0.45}) laid over it, as one gradient: the same look as three fills on top of each other.
     */
    static RadialGradient shadedFace(DiceProjection.FaceDraw face, boolean gloss) {
        double[] rgb = face.rgb();
        double spec = gloss ? clamp(face.spec() * 0.45) : 0;
        return shading(face, over(rgb, 255, 0.08, spec), over(rgb, 0, 0.12, spec));
    }

    /** {@code base} with {@code tone} (0 black, 255 white) laid over at {@code alpha}, then white at {@code spec}. */
    private static Color over(double[] base, double tone, double alpha, double spec) {
        int[] c = new int[3];
        for (int i = 0; i < 3; i++) {
            double shaded = Math.clamp(base[i], 0, 255) * (1 - alpha) + tone * alpha;
            c[i] = channel(shaded * (1 - spec) + 255 * spec);
        }
        return Color.rgb(c[0], c[1], c[2]);
    }

    private static RadialGradient shading(DiceProjection.FaceDraw face, Color light, Color dark) {
        double dx = face.focusX() - face.centerX(), dy = face.focusY() - face.centerY();
        double distance = face.radius() <= 0 ? 0 : Math.min(0.95, Math.hypot(dx, dy) / face.radius());
        return new RadialGradient(Math.toDegrees(Math.atan2(dy, dx)), distance, face.centerX(), face.centerY(),
                Math.max(0.01, face.radius()), false, CycleMethod.NO_CYCLE, new Stop(0, light), new Stop(1, dark));
    }

    /**
     * Draws a number as its cached image ({@link #labelImage}) laid onto the face with the label's transform: text drawn
     * skewed onto a canvas is rasterized as outlines every frame, which made many dice slow.
     */
    private static void drawLabel(GraphicsContext gc, DiceProjection.Label label, Color ink, String font, double opacity) {
        double size = fittedSize(label, font);
        if (!(size > 0.5)) return;
        LabelImage image = labelImage(label.text(), font, ink, label.underline(), size);
        double[] m = label.transform();
        double k = size / image.size();
        gc.save();
        gc.transform(m[0], m[1], m[2], m[3], m[4], m[5]);
        gc.setGlobalAlpha(clamp(opacity * label.dim()));
        gc.drawImage(image.image(), -image.centerX() * k, -image.centerY() * k,
                image.image().getWidth() * k, image.image().getHeight() * k);
        gc.restore();
    }

    /** A label drawn at {@code size} pixels high; ({@code centerX}, {@code centerY}) is where the label's origin lies. */
    private record LabelImage(Image image, double size, double centerX, double centerY) {
    }

    /** Label images are drawn this much larger than the largest size asked for, so they stay sharp when scaled down. */
    private static final double LABEL_OVERSAMPLE = 2;
    private static final int MAX_LABEL_IMAGES = 400;
    private static final Map<String, LabelImage> LABEL_IMAGES = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, LabelImage> eldest) {
            return size() > MAX_LABEL_IMAGES;
        }
    };
    private static final Map<String, Double> TEXT_WIDTHS = new HashMap<>();
    /** The size {@link #TEXT_WIDTHS} are measured at; a text's width grows in step with its size. */
    private static final double MEASURE_SIZE = 100;

    /**
     * The image of a label (outline, ink and underline as {@link #drawLabelText} draws them), made once per text, font,
     * ink and size step and kept (the sizes are the same every frame while the view keeps its size).
     */
    private static LabelImage labelImage(String text, String font, Color ink, boolean underline, double size) {
        // Whole pixels at twice the size: dice of one kind share an image, and it is scaled down by at most half.
        int drawn = (int) Math.ceil(size * LABEL_OVERSAMPLE);
        String key = text + '\u0000' + font + '\u0000' + ink + '\u0000' + underline + '\u0000' + drawn;
        LabelImage cached = LABEL_IMAGES.get(key);
        if (cached != null) return cached;
        double width = textWidth(text, font, drawn), pad = drawn * 0.2;
        int w = (int) Math.ceil(Math.max(width, drawn * 0.5) + 2 * pad), h = (int) Math.ceil(drawn * 1.6 + 2 * pad);
        Canvas canvas = new Canvas(w, h);
        GraphicsContext gc = canvas.getGraphicsContext2D();
        gc.translate(w / 2.0, h / 2.0);
        drawLabelText(gc, text, font, ink, underline, drawn);
        SnapshotParameters parameters = new SnapshotParameters();
        parameters.setFill(Color.TRANSPARENT);
        LabelImage made = new LabelImage(canvas.snapshot(parameters, null), drawn, w / 2.0, h / 2.0);
        LABEL_IMAGES.put(key, made);
        return made;
    }

    /** A label's text centred on the origin, {@code size} pixels high: a soft dark outline, the ink, and the underline. */
    private static void drawLabelText(GraphicsContext gc, String text, String font, Color ink, boolean underline, double size) {
        gc.setFont(DiceFonts.font(font, size));
        gc.setTextAlign(TextAlignment.CENTER);
        gc.setTextBaseline(VPos.CENTER);
        gc.setLineWidth(size * 0.12);
        gc.setLineJoin(StrokeLineJoin.ROUND);
        gc.setStroke(Color.rgb(0, 0, 0, 0.3));
        gc.strokeText(text, 0, size * 0.04);
        gc.setFill(ink);
        gc.fillText(text, 0, size * 0.04);
        if (underline) gc.fillRect(-size * 0.25, size * 0.48, size * 0.5, size * 0.08);
    }

    /** The width of {@code text} in {@code font} at {@code size} pixels (measured once per text and font). */
    private static double textWidth(String text, String font, double size) {
        double atMeasure = TEXT_WIDTHS.computeIfAbsent(text + '\u0000' + font, k -> {
            Text probe = new Text(text);
            probe.setFont(DiceFonts.font(font, MEASURE_SIZE));
            return probe.getLayoutBounds().getWidth();
        });
        return atMeasure * size / MEASURE_SIZE;
    }

    /** The label's size, made smaller so its text fits {@code maxWidth} when it has one (a coin's word). */
    static double fittedSize(DiceProjection.Label label, String font) {
        double size = label.size();
        if (label.maxWidth() <= 0 || !(size > 0.5)) return size;
        double width = textWidth(label.text(), font, size);
        return width > label.maxWidth() ? size * label.maxWidth() / width : size;
    }

    private static int channel(double value) {
        return (int) Math.round(Math.max(0, Math.min(255, value)));
    }

    private static double clamp(double value) {
        return Math.max(0, Math.min(1, value));
    }
}
