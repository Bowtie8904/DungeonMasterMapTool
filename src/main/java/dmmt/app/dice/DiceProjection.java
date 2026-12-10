package dmmt.app.dice;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Turns the dice of a frame into flat drawing instructions (the approved 2D look of the dice on the DM view): the table
 * {@code 26 x 15} units fitted (contain) and centred in the view, seen straight down (screen x = x, screen y = z). Per
 * die: a soft shadow, the faces turned up (glass also its far side, faintly) shaded by the light, and the numbers painted
 * along each face's own axes. Pure geometry without JavaFX, so it is unit tested; {@link DiceRenderer} draws the result.
 */
public final class DiceProjection {
    static final double TABLE_HALF_WIDTH = 13;
    static final double TABLE_HALF_DEPTH = 7.5;
    /** Number size per die size, relative to the face's half size (as the players' dice print them). */
    static final Map<Integer, Double> FONT = Map.of(2, 0.5, 4, 0.18, 6, 0.48, 8, 0.34, 10, 0.32, 12, 0.4, 20, 0.3);
    /** How far from the centre towards its corner a d4 number sits, relative to the corner distance. */
    static final double D4_REACH = 0.5;
    static final double[] LIGHT = DieGeometry.unit(new double[]{-0.45, 1, -0.55});
    private static final double[] HALF = DieGeometry.unit(new double[]{LIGHT[0], LIGHT[1] + 1, LIGHT[2]});

    /** Where the table lies in a view: pixels per unit and the screen position of the table centre. */
    public record Fit(double scale, double cx, double cy) {
        /** The table fitted (contain) and centred in a view of {@code width x height} pixels. */
        public static Fit of(double width, double height) {
            double scale = Math.max(0, Math.min(width / (TABLE_HALF_WIDTH * 2), height / (TABLE_HALF_DEPTH * 2)));
            return new Fit(scale, width / 2, height / 2);
        }

        double x(double worldX) {
            return cx + worldX * scale;
        }

        double y(double worldZ) {
            return cy + worldZ * scale;
        }
    }

    /**
     * A number on a face: its text, the affine transform {@code [mxx, myx, mxy, myy, tx, ty]} that maps text space (pixels,
     * centred on the number) onto the face as seen from above, its size in pixels, an underline (6 and 9), how much it
     * is dimmed on a tilted face and the widest it may be drawn in text-space pixels (0: any width; a coin's word is drawn
     * smaller when it would be wider).
     */
    public record Label(String text, double[] transform, double size, boolean underline, double dim, double maxWidth) {
        public Label(String text, double[] transform, double size, boolean underline, double dim) {
            this(text, transform, size, underline, dim, 0);
        }
    }

    /** How wide a coin's text may be, in table units: inside its inner rim. */
    static final double COIN_TEXT_WIDTH = 1.25;
    /**
     * How wide a dice preset's side text may be, relative to the face's size (twice its half size); a d4's three corner
     * texts share its face. Wider text is drawn smaller. Mirrors {@code WORD_WIDTH} in web/src/dice3d/view/look.ts.
     */
    static final Map<Integer, Double> WORD_WIDTH = Map.of(4, 0.3, 6, 0.8, 8, 0.55, 10, 0.5, 12, 0.6, 20, 0.5);

    /**
     * One face to draw: screen polygon, turned up or not (glass far side), fill colour (0..255) and alpha, the highlight
     * strength, the soft light gradient (focus, centre, radius) and its numbers. A coin's rim faces are {@code smooth} (no
     * face edges: one round band) and its caps have an {@code innerRim} (a raised ring inside the edge).
     */
    public record FaceDraw(double[] xs, double[] ys, boolean up, double[] rgb, double alpha, double spec,
                           double focusX, double focusY, double centerX, double centerY, double radius, List<Label> labels,
                           boolean smooth, boolean innerRim) {
    }

    /** The shadow blob below a die: centre, radius and darkness. */
    public record Shadow(double x, double y, double radius, double alpha) {
    }

    /** The gold ring around a secret die on the DM view: centre, radius, line width and dash lengths. */
    public record Ring(double x, double y, double radius, double lineWidth, double dash, double gap) {
    }

    /**
     * The light under a duality die after its throw stopped: a halo (centre, radius, centre alpha, colour 0..255) and on a
     * critical, during its first second, a burst of {@link #BURST_RAYS} rays from {@code burstInner} to {@code burstOuter}
     * pixels (alpha 0 when none). Mirrors {@code glowLook} in {@code web/src/dice3d/view/look.ts}.
     */
    public record Glow(double x, double y, double radius, double alpha, double[] rgb,
                       double burstInner, double burstOuter, double burstAlpha, double[] burstRgb) {
    }

    /**
     * Everything to draw for one die, back to front; {@code font} is the number font ({@link DiceFonts}, null for the
     * default) and {@code glow} is null when the die does not glow.
     */
    public record DieDraw(String key, String finish, String edge, String ink, String font, double opacity, double edgeWidth,
                          Shadow shadow, List<FaceDraw> faces, Ring ring, Glow glow) {
    }

    static final int BURST_RAYS = 10;
    private static final double[] GOLD = {255, 196, 70}, PURPLE = {168, 104, 255};

    /**
     * The glow of a die {@code ageTicks} after its throw stopped: the halo fades in over 0.35 s and then breathes; a
     * critical bursts during its first second. Null for a die that does not glow.
     */
    static Glow glow(int code, double ageTicks, double opacity, double x, double y, double scale) {
        if (code < DiceFeed.GLOW_GOLD || code > DiceFeed.GLOW_CRIT) return null;
        boolean crit = code == DiceFeed.GLOW_CRIT;
        double[] rgb = code == DiceFeed.GLOW_PURPLE ? PURPLE : GOLD;
        double seconds = Math.max(0, ageTicks) / 120.0;
        double fadeIn = Math.min(1, seconds / 0.35);
        double radius = 2.2 * (1 + 0.08 * Math.sin(seconds * 3.2)) * scale;
        double alpha = Math.min(1, 0.55 * fadeIn * opacity * (crit ? 1.15 : 1));
        boolean burst = crit && seconds < 1;
        double outer = (1.6 + seconds * 2.6) * scale;
        return new Glow(x, y, radius, alpha, rgb, burst ? outer * 0.6 : 0, burst ? outer * 0.96 : 0,
                burst ? Math.min(1, (1 - seconds) * 0.9 * opacity) : 0, mix(rgb, new double[]{255, 255, 255}, 0.6));
    }

    private DiceProjection() {
    }

    /**
     * The drawing of {@code dice} in a view, lowest die first. {@code dmView}: secret dice show their numbers and a gold
     * ring; otherwise (the player screen) they show {@code ?}.
     */
    public static List<DieDraw> project(List<DiceFeed.ShownDie> dice, Fit fit, boolean dmView) {
        List<DiceFeed.ShownDie> sorted = new ArrayList<>(dice);
        sorted.sort(Comparator.comparingDouble(d -> d.pos()[1]));
        List<DieDraw> out = new ArrayList<>(sorted.size());
        for (DiceFeed.ShownDie die : sorted) out.add(projectDie(die, fit, dmView));
        return out;
    }

    static DieDraw projectDie(DiceFeed.ShownDie shown, Fit fit, boolean dmView) {
        DiceFeed.ThrowDie info = shown.die();
        DieGeometry.Shape shape = DieGeometry.shape(info.sides());
        double[] pos = shown.pos(), q = shown.q();
        double s = fit.scale();
        String finish = info.finish();
        boolean glass = finish.equals("glass"), metal = finish.equals("metal");
        int[] body = rgb(info.body());
        double[][] pts = new double[shape.vertices().length][];
        for (int i = 0; i < pts.length; i++) pts[i] = DieGeometry.add(pos, DieGeometry.rotate(shape.vertices()[i], q));
        boolean showNumbers = !(info.hidden() && !dmView);

        List<FaceDraw> back = new ArrayList<>(), front = new ArrayList<>();
        for (DieGeometry.Face f : shape.faces()) {
            double[] n = DieGeometry.rotate(f.normal(), q);
            boolean up = n[1] > 0;
            if (!up && !glass) continue;
            double[] xs = new double[f.idx().length], ys = new double[f.idx().length];
            for (int k = 0; k < xs.length; k++) {
                xs[k] = fit.x(pts[f.idx()[k]][0]);
                ys[k] = fit.y(pts[f.idx()[k]][2]);
            }
            double diffuse = Math.max(0, DieGeometry.dot(n, LIGHT));
            double spec = Math.pow(Math.max(0, DieGeometry.dot(n, HALF)), metal ? 14 : 40);
            double[] base = mix(body, new double[]{0, 0, 0}, metal ? 0.55 - diffuse * 0.65 : 0.42 - diffuse * 0.5);
            if (metal) base = mix(base, mix(body, new double[]{255, 255, 255}, 0.45), spec * 0.9);
            double alpha = glass ? (up ? 0.34 : 0.16) : 1;
            double[] fc = DieGeometry.rotate(f.centroid(), q);
            double cx = fit.x(pos[0] + fc[0]), cy = fit.y(pos[2] + fc[2]);
            double r = f.halfSize() * s * 1.1;
            List<Label> labels = up ? labels(shape, f, q, pos, fit, info, showNumbers, n) : List.of();
            boolean coinShape = info.sides() == 2;
            FaceDraw face = new FaceDraw(xs, ys, up, base, alpha, spec, cx - LIGHT[0] * r * 0.6, cy - LIGHT[2] * r * 0.6,
                    cx, cy, r * 1.2, labels, coinShape && f.value() == 0, coinShape && f.value() != 0);
            (up ? front : back).add(face);
        }
        List<FaceDraw> faces = new ArrayList<>(back);
        faces.addAll(front);

        double height = Math.max(0, pos[1] - 0.7);
        double radius = s * (0.95 + height * 0.12) * (info.sides() == 4 ? 0.85 : 1);
        Shadow shadow = new Shadow(fit.x(pos[0] + height * 0.35), fit.y(pos[2] + height * 0.4), radius * 1.25,
                0.42 * shown.opacity() / (1 + height * 0.35));
        double edgeWidth = info.edge() != null ? Math.max(1.2, s * 0.07) : Math.max(1, s * (glass ? 0.035 : 0.03));
        Ring ring = info.hidden() && dmView
                ? new Ring(fit.x(pos[0]), fit.y(pos[2]), s * 1.55, Math.max(1.5, s * 0.06), s * 0.18, s * 0.12) : null;
        return new DieDraw(shown.key(), finish, info.edge(), info.ink(), info.font(), shown.opacity(), edgeWidth, shadow,
                List.copyOf(faces), ring, glow(shown.glow(), shown.glowAge(), shown.opacity(), fit.x(pos[0]), fit.y(pos[2]), s));
    }

    private static List<Label> labels(DieGeometry.Shape shape, DieGeometry.Face f, double[] q, double[] pos, Fit fit,
                                      DiceFeed.ThrowDie info, boolean showNumbers, double[] n) {
        int sides = info.sides();
        if (sides == 2 && f.value() == 0) return List.of(); // a coin's rim prints nothing
        double s = fit.scale();
        double[] fx = DieGeometry.rotate(f.x(), q), fy = DieGeometry.rotate(f.y(), q), fc = DieGeometry.rotate(f.centroid(), q);
        // The face's own axes seen from above (text y runs down the face): a skewed transform that tilts the number with it.
        double ax0 = fx[0], ax1 = fx[2], ay0 = -fy[0], ay1 = -fy[2];
        double ox = fit.x(pos[0] + fc[0]), oy = fit.y(pos[2] + fc[2]);
        double size = FONT.get(sides) * 2 * f.halfSize() * s;
        double dim = 0.55 + 0.45 * Math.max(0, n[1]);
        List<Label> labels = new ArrayList<>();
        if (shape.vertexValues() != null) {
            for (int vi : f.idx()) {
                double[] d = DieGeometry.sub(shape.vertices()[vi], f.centroid());
                double du = DieGeometry.dot(d, f.x()), dv = DieGeometry.dot(d, f.y());
                int value = shape.vertexValues()[vi];
                String text = !showNumbers ? "?" : info.faces() != null ? info.faces().get(value - 1) : String.valueOf(value);
                labels.add(new Label(text, transform(ax0, ax1, ay0, ay1, ox, oy, du * D4_REACH * s, -dv * D4_REACH * s,
                        Math.atan2(du, dv)), size, false, dim, info.faces() != null ? WORD_WIDTH.get(4) * 2 * f.halfSize() * s : 0));
            }
        } else {
            boolean words = info.faces() != null;
            String text = !showNumbers ? "?" : words ? info.faces().get(f.value() - 1) : String.valueOf(f.value());
            // A lone 6 or 9 (also a d100's units die, which prints 0 to 9 as side texts) gets a bar (look.ts faceLabels).
            boolean underline = sides >= 8 && (text.equals("6") || text.equals("9"));
            double maxWidth = sides == 2 ? COIN_TEXT_WIDTH * s : words ? WORD_WIDTH.get(sides) * 2 * f.halfSize() * s : 0;
            labels.add(new Label(text, transform(ax0, ax1, ay0, ay1, ox, oy, 0, 0, 0), size, underline, dim, maxWidth));
        }
        return labels;
    }

    /** The face axes, then a shift {@code (tu, tv)} and a rotation by {@code angle} in text space, as one affine matrix. */
    static double[] transform(double ax0, double ax1, double ay0, double ay1, double ox, double oy,
                              double tu, double tv, double angle) {
        double cos = Math.cos(angle), sin = Math.sin(angle);
        // A * R, with A = [[ax0, ay0], [ax1, ay1]] and R = [[cos, -sin], [sin, cos]].
        double mxx = ax0 * cos + ay0 * sin, mxy = -ax0 * sin + ay0 * cos;
        double myx = ax1 * cos + ay1 * sin, myy = -ax1 * sin + ay1 * cos;
        return new double[]{mxx, myx, mxy, myy, ox + ax0 * tu + ay0 * tv, oy + ax1 * tu + ay1 * tv};
    }

    static int[] rgb(String hex) {
        if (hex == null || !hex.matches("#[0-9a-fA-F]{6}")) return new int[]{128, 128, 128};
        return new int[]{Integer.parseInt(hex.substring(1, 3), 16), Integer.parseInt(hex.substring(3, 5), 16),
                Integer.parseInt(hex.substring(5, 7), 16)};
    }

    private static double[] mix(int[] a, double[] b, double k) {
        return mix(new double[]{a[0], a[1], a[2]}, b, k);
    }

    private static double[] mix(double[] a, double[] b, double k) {
        return new double[]{a[0] * (1 - k) + b[0] * k, a[1] * (1 - k) + b[1] * k, a[2] * (1 - k) + b[2] * k};
    }
}
