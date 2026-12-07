package dmmt.render;

import dmmt.lighting.VisibilityService;
import dmmt.model.DmProject;
import javafx.scene.image.WritableImage;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * The per-view light map of a {@link LightingPass} at light-map resolution: the lit amount and colour per pixel, the
 * images drawn from it (glow, ambient, lightning), the per-pixel environment samples (inside, daylight, lightning
 * exposure) and the screen polygons of the lights, each reused until its inputs change.
 */
final class LightBuffer {
    boolean hasAmbient;
    boolean hasGlow;
    DmProject project;
    LightingPass.EnvironmentKey environmentKey;
    CanvasMapRenderer.LightViewKey viewKey;
    final Map<VisibilityService.Polygon, LightingPass.ScreenPolygon> polygons = new IdentityHashMap<>();
    boolean[] inside = new boolean[0];
    double[] daylight = new double[0];
    int[] lightningAlpha = new int[0];
    int lightningRgb = -1;
    long environmentSamples;
    long polygonTransforms;
    long lightningUpdates;
    int width;
    int height;
    float[] lit = new float[0];
    float[] litR = new float[0];
    float[] litG = new float[0];
    float[] litB = new float[0];
    /** Horizontal pass of {@link LightingPass#softenLightEdges}. */
    float[] blurScratch = new float[0];
    int[] argb = new int[0];
    WritableImage image;
    // Ambient (time-of-day) darkness/tint, rendered separately as an opaque image on its own
    // multiply-blended canvas layer so it darkens/tints the map beneath it while preserving its own
    // detail, instead of a flat overlay painted over everything (see renderAmbientLight).
    int[] ambientArgb = new int[0];
    WritableImage ambientImage;
    float[] lightningExposure = new float[0];
    int[] lightningArgb = new int[0];
    WritableImage lightningImage;
    int[] flashAmbientArgb = new int[0];
    WritableImage flashAmbientImage;
    long key;
    boolean valid;

    void ensureSize(int w, int h) {
        if (image != null && w == width && h == height) {
            return;
        }
        valid = false;
        environmentKey = null;
        viewKey = null;
        polygons.clear();
        width = w;
        height = h;
        lit = new float[w * h];
        litR = new float[w * h];
        litG = new float[w * h];
        litB = new float[w * h];
        blurScratch = new float[w * h];
        argb = new int[w * h];
        image = new WritableImage(w, h);
        ambientArgb = new int[w * h];
        ambientImage = new WritableImage(w, h);
        lightningExposure = new float[w * h];
        inside = new boolean[w * h];
        daylight = new double[w * h];
        lightningAlpha = new int[w * h];
        lightningArgb = new int[w * h];
        lightningImage = new WritableImage(w, h);
        flashAmbientArgb = new int[w * h];
        flashAmbientImage = new WritableImage(w, h);
    }
}
