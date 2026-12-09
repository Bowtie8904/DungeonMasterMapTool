package dmmt.app.dice;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The shape and numbering of each tray die: vertices, faces (counter-clockwise from outside), the printed value of each
 * face (opposite faces add up to sides + 1), the axes a number is printed along and, on the d4, the value at each vertex.
 * The d2 is a coin: a 24-sided prism whose caps are 1 (heads, facing +y) and 2 (tails); its rim faces have value 0.
 *
 * <p>This mirrors {@code web/src/dice3d/geometry.ts} line by line (same vertex literals, same hull walk, same numbering
 * order), so the DM app draws the same faces and numbers as the players' browsers. Change both together;
 * {@code DieGeometryTest} pins a few values.
 */
public final class DieGeometry {
    /** One face: vertex indices, outward unit normal, centroid, value, number axes and half the size of its square. */
    public record Face(int[] idx, double[] normal, double[] centroid, int value, double[] x, double[] y, double halfSize) {
    }

    /** A die shape; {@code vertexValues} is set on the d4 only (its result is read at the top vertex). */
    public record Shape(int sides, double[][] vertices, List<Face> faces, int[] vertexValues) {
    }

    private static final double V0 = 0.800000011920929;
    private static final double V6 = 0.7200000286102295;
    private static final double V8 = 1.25;
    private static final double R10 = 1.1200000047683716, A10 = 0.9060990214347839, B10 = 0.6583194732666016,
            C10 = 0.34609901905059814, D10 = 1.0651832818984985, E10 = 0.13597777485847473, H10 = 1.2879999876022339;
    private static final double C12 = 0.7400000095367432, Q12 = 0.4573451578617096, P12 = 1.1973451375961304;
    private static final double A20 = 0.6800000071525574, P20 = 1.1002631187438965;
    /** The coin: {@code r * cos(k * 15 degrees)} for k = 0..6 (radius 0.95) and the half thickness. */
    private static final double[] COIN = {0.949999988079071, 0.9176295399665833, 0.8227241039276123, 0.6717514395713806,
            0.4749999940395355, 0.24587808549404144, 0};
    private static final double COIN_HALF = 0.10999999940395355;

    private static final Map<Integer, Shape> CACHE = new ConcurrentHashMap<>();

    private DieGeometry() {
    }

    /** True for the dice sizes the tray throws. */
    public static boolean supported(int sides) {
        return sides == 2 || sides == 4 || sides == 6 || sides == 8 || sides == 10 || sides == 12 || sides == 20;
    }

    /** The shape of a tray die (built once per size). */
    public static Shape shape(int sides) {
        if (!supported(sides)) throw new IllegalArgumentException("No tray die with " + sides + " sides.");
        return CACHE.computeIfAbsent(sides, DieGeometry::build);
    }

    /** Rotates a die-space vector by a unit quaternion {@code [x, y, z, w]}. */
    public static double[] rotate(double[] v, double[] q) {
        double[] u = {q[0], q[1], q[2]};
        double[] t = scale(cross(u, v), 2);
        return add(add(v, scale(t, q[3])), cross(u, t));
    }

    private static double[][] rawVertices(int sides) {
        int[] signs = {-1, 1};
        List<double[]> out = new ArrayList<>();
        switch (sides) {
            case 2 -> {
                // 24 rim points around the y axis from +x towards +z, the quarter turns built by swapping signs; top ring first.
                for (double y : new double[]{COIN_HALF, -COIN_HALF}) {
                    for (int k = 0; k < 24; k++) {
                        double a = COIN[k % 6], b = COIN[6 - k % 6];
                        double[] xz = switch (k / 6) {
                            case 0 -> new double[]{a, b};
                            case 1 -> new double[]{-b, a};
                            case 2 -> new double[]{-a, -b};
                            default -> new double[]{b, -a};
                        };
                        out.add(new double[]{xz[0], y, xz[1]});
                    }
                }
            }
            case 4 -> {
                return new double[][]{{V0, V0, V0}, {V0, -V0, -V0}, {-V0, V0, -V0}, {-V0, -V0, V0}};
            }
            case 6 -> {
                for (int x : signs) for (int y : signs) for (int z : signs) out.add(new double[]{x * V6, y * V6, z * V6});
            }
            case 8 -> {
                return new double[][]{{V8, 0, 0}, {-V8, 0, 0}, {0, V8, 0}, {0, -V8, 0}, {0, 0, V8}, {0, 0, -V8}};
            }
            case 10 -> {
                return new double[][]{{R10, 0, E10}, {A10, B10, -E10}, {C10, D10, E10}, {-C10, D10, -E10}, {-A10, B10, E10},
                        {-R10, 0, -E10}, {-A10, -B10, E10}, {-C10, -D10, -E10}, {C10, -D10, E10}, {A10, -B10, -E10},
                        {0, 0, H10}, {0, 0, -H10}};
            }
            case 12 -> {
                for (int x : signs) for (int y : signs) for (int z : signs) out.add(new double[]{x * C12, y * C12, z * C12});
                for (int s : signs) for (int t : signs) {
                    out.add(new double[]{0, s * Q12, t * P12});
                    out.add(new double[]{s * Q12, t * P12, 0});
                    out.add(new double[]{s * P12, 0, t * Q12});
                }
            }
            case 20 -> {
                for (int s : signs) for (int t : signs) {
                    out.add(new double[]{0, s * A20, t * P20});
                    out.add(new double[]{s * A20, t * P20, 0});
                    out.add(new double[]{t * P20, 0, s * A20});
                }
            }
            default -> throw new IllegalArgumentException("No tray die with " + sides + " sides.");
        }
        return out.toArray(new double[0][]);
    }

    private record HullFace(int[] idx, double[] normal, double[] centroid) {
    }

    /** The faces of the convex hull: each supporting plane through three vertices (faces of 3 to 5 vertices). */
    private static List<HullFace> hullFaces(double[][] vertices) {
        double eps = 1e-3;
        List<HullFace> faces = new ArrayList<>();
        int n = vertices.length;
        for (int i = 0; i < n; i++) for (int j = i + 1; j < n; j++) for (int k = j + 1; k < n; k++) {
            double[] c = cross(sub(vertices[j], vertices[i]), sub(vertices[k], vertices[i]));
            if (length(c) < 1e-6) continue;
            double[] normal = unit(c);
            double d = dot(normal, vertices[i]);
            if (d < 0) {
                normal = scale(normal, -1);
                d = -d;
            }
            double[] fn = normal;
            if (faces.stream().anyMatch(f -> dot(f.normal(), fn) > 0.9999)) continue;
            boolean supporting = true;
            for (double[] v : vertices) {
                if (dot(normal, v) > d + eps) {
                    supporting = false;
                    break;
                }
            }
            if (!supporting) continue;
            List<Integer> idx = new ArrayList<>();
            for (int m = 0; m < n; m++) if (Math.abs(dot(normal, vertices[m]) - d) < eps) idx.add(m);
            double[] sum = {0, 0, 0};
            for (int m : idx) sum = add(sum, vertices[m]);
            double[] centroid = scale(sum, 1.0 / idx.size());
            faces.add(new HullFace(sortAround(idx, vertices, centroid, normal), normal, centroid));
        }
        return faces;
    }

    /** Sorts a face's vertices counter-clockwise around its normal, by half-plane and cross-product sign. */
    private static int[] sortAround(List<Integer> idx, double[][] vertices, double[] centroid, double[] normal) {
        double[] u = unit(sub(vertices[idx.getFirst()], centroid));
        double[] w = cross(normal, u);
        Map<Integer, double[]> coords = new HashMap<>();
        for (int m : idx) {
            double[] p = sub(vertices[m], centroid);
            coords.put(m, new double[]{dot(p, u), dot(p, w)});
        }
        Comparator<Integer> order = (m1, m2) -> {
            int h = half(coords.get(m1)) - half(coords.get(m2));
            if (h != 0) return h;
            double[] c1 = coords.get(m1), c2 = coords.get(m2);
            return (int) Math.signum(-(c1[0] * c2[1] - c1[1] * c2[0]));
        };
        // A stable sort like Array.prototype.sort.
        List<Integer> sorted = new ArrayList<>(idx);
        sorted.sort(order);
        return sorted.stream().mapToInt(Integer::intValue).toArray();
    }

    private static int half(double[] c) {
        return c[1] > 1e-9 || (Math.abs(c[1]) <= 1e-9 && c[0] > 0) ? 0 : 1;
    }

    private static Shape build(int sides) {
        double[][] vertices = rawVertices(sides);
        List<HullFace> hull = hullFaces(vertices);
        Map<Integer, Integer> values = new HashMap<>();
        if (sides == 2) {
            for (int fi = 0; fi < hull.size(); fi++) {
                double ny = hull.get(fi).normal()[1];
                if (Math.abs(ny) > 0.5) values.put(fi, ny > 0 ? 1 : 2);
            }
        } else if (sides != 4) {
            int next = 1;
            for (int fi = 0; fi < hull.size(); fi++) {
                if (values.containsKey(fi)) continue;
                values.put(fi, next);
                int opposite = -1;
                double best = 2;
                for (int gi = 0; gi < hull.size(); gi++) {
                    double d = dot(hull.get(gi).normal(), hull.get(fi).normal());
                    if (!values.containsKey(gi) && d < best) {
                        best = d;
                        opposite = gi;
                    }
                }
                if (opposite >= 0) values.put(opposite, sides + 1 - next);
                next++;
            }
        }
        List<Face> faces = new ArrayList<>();
        for (int fi = 0; fi < hull.size(); fi++) {
            HullFace f = hull.get(fi);
            double[][] pts = Arrays.stream(f.idx()).mapToObj(m -> vertices[m]).toArray(double[][]::new);
            // Numbers point at a corner (on the d6 at an edge, on the d10 at the far tip of the kite), as printed dice do.
            double[] target;
            if (sides == 6) {
                target = scale(add(pts[0], pts[1]), 0.5);
            } else {
                target = pts[0];
                for (int p = 1; p < pts.length; p++) {
                    if (dist(pts[p], f.centroid()) > dist(target, f.centroid()) + 1e-6) target = pts[p];
                }
            }
            double[] y = unit(sub(target, f.centroid()));
            double[] x = cross(y, f.normal());
            double halfSize = 0;
            for (double[] p : pts) halfSize = Math.max(halfSize, dist(p, f.centroid()));
            faces.add(new Face(f.idx(), f.normal(), f.centroid(), values.getOrDefault(fi, 0), x, y, halfSize * 1.06));
        }
        return new Shape(sides, vertices, List.copyOf(faces), sides == 4 ? new int[]{1, 2, 3, 4} : null);
    }

    static double[] sub(double[] a, double[] b) {
        return new double[]{a[0] - b[0], a[1] - b[1], a[2] - b[2]};
    }

    static double[] add(double[] a, double[] b) {
        return new double[]{a[0] + b[0], a[1] + b[1], a[2] + b[2]};
    }

    static double[] scale(double[] a, double k) {
        return new double[]{a[0] * k, a[1] * k, a[2] * k};
    }

    static double dot(double[] a, double[] b) {
        return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
    }

    static double[] cross(double[] a, double[] b) {
        return new double[]{a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
    }

    static double length(double[] a) {
        return Math.sqrt(dot(a, a));
    }

    static double[] unit(double[] a) {
        return scale(a, 1 / length(a));
    }

    private static double dist(double[] a, double[] b) {
        return length(sub(a, b));
    }
}
