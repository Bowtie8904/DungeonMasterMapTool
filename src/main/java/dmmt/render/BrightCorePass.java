package dmmt.render;

import dmmt.lighting.LightFlicker;
import dmmt.lighting.TimeOfDayPreset;
import dmmt.model.DmProject;
import dmmt.service.Tuning;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.effect.BlendMode;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.RadialGradient;
import javafx.scene.paint.Stop;

import java.util.ArrayList;
import java.util.List;

import static dmmt.render.CanvasMapRenderer.clampBrightCore;
import static dmmt.render.LightingPass.parseRgb;

/**
 * The bright-core layer of a view: a small additive radial glow at each light's own position that brightens the map art
 * underneath instead of covering it.
 */
final class BrightCorePass {
    private final CanvasMapRenderer renderer;
    final LayerCache dmBrightCoreCache = new LayerCache();
    final LayerCache playerBrightCoreCache = new LayerCache();

    BrightCorePass(CanvasMapRenderer renderer) {
        this.renderer = renderer;
    }

    /**
     * Draws each enabled light's bright-core highlight: a small additive radial glow at the light's own
     * position that brightens the map art underneath instead of covering it, matching the look of baked-in
     * bright highlights some map art already has at lamp/torch positions. The caller must draw this on a
     * canvas layer whose (node-level) blend mode is {@code ADD}, stacked directly above the base map canvas
     * and below the walls/overlays/tokens/fog layer, so only the base map is brightened. A no-op (and free)
     * when the bright core slider is at 0%. Outside Night, only lights in darkened indoor rooms get bright cores.
     */
    void renderBrightCore(GraphicsContext gc, DmProject project, double width, double height, DmProject.CameraState camera, boolean playerMode) {
        LayerCache cache = playerMode ? playerBrightCoreCache : dmBrightCoreCache;
        cache.bind(gc.getCanvas());
        if (project == null) {
            hide(gc, cache, width, height);
            return;
        }
        double brightCore = clampBrightCore(project.getLighting().getBrightCore());
        if (brightCore <= 0) {
            hide(gc, cache, width, height);
            return;
        }
        TimeOfDayPreset preset = TimeOfDayPreset.from(project.getLighting().getTimeOfDayPreset());
        double ambientBrightness = project.getLighting().ambientBrightnessFor(preset.name());
        double darkness = preset.darkness(ambientBrightness) * (playerMode ? 1.0 : Tuning.DM_DARKNESS_FACTOR.get());
        if (darkness < 0.01 && !renderer.lightingEngine.getIndoorLighting().hasIndoorDarkness(preset)) {
            hide(gc, cache, width, height);
            return;
        }
        double radiusFraction = Tuning.BRIGHT_CORE_RADIUS.get();
        int fps = renderer.settings.animationFps();
        boolean flicker = renderer.settings.flickerOn();
        long now = flicker
                ? (long) (Math.floor(System.currentTimeMillis() * fps / 1000.0) * 1000.0 / fps)
                : 0;
        double zoom = camera.getZoom();
        List<BrightCoreLight> lightKeys = lightKeys(project, preset, flicker, now, width, height, camera);
        BrightCoreKey key = new BrightCoreKey(Double.doubleToLongBits(width), Double.doubleToLongBits(height),
                Double.doubleToLongBits(camera.getX()), Double.doubleToLongBits(camera.getY()),
                Double.doubleToLongBits(zoom), Double.doubleToLongBits(brightCore),
                Double.doubleToLongBits(radiusFraction), Double.doubleToLongBits(ambientBrightness),
                Double.doubleToLongBits(darkness),
                renderer.lightingEngine.getIndoorLighting().version(), playerMode, preset, List.copyOf(lightKeys));
        if (cache.matches(key, true)) {
            gc.getCanvas().setVisible(cache.hasContent);
            return;
        }
        // JavaFX's node-level ADD only adds exactly for opaque pixels; translucent pixels are composited
        // (0.8 + 15% white gives 0.83 instead of the browser's 0.95). So the layer is opaque black (adds nothing)
        // and each core adds its premultiplied RGB, matching the browser's 'lighter' compositing.
        gc.clearRect(0, 0, width, height);
        gc.setFill(Color.BLACK);
        gc.fillRect(0, 0, width, height);
        gc.setGlobalBlendMode(BlendMode.ADD);
        boolean drawn = drawCores(gc, project, preset, brightCore, radiusFraction, flicker, now, width, height, camera);
        gc.setGlobalBlendMode(BlendMode.SRC_OVER);
        if (!drawn) {
            gc.clearRect(0, 0, width, height);
        }
        gc.getCanvas().setVisible(drawn);
        cache.hasContent = drawn;
        cache.update(key, true);
    }

    /** Hides the layer and clears it once. */
    private static void hide(GraphicsContext gc, LayerCache cache, double width, double height) {
        gc.getCanvas().setVisible(false);
        if (!cache.matches(null, false)) {
            gc.clearRect(0, 0, width, height);
            cache.update(null, false);
        }
    }

    /** What each light contributes to the layer, for its cache key. */
    private List<BrightCoreLight> lightKeys(DmProject project, TimeOfDayPreset preset, boolean flicker, long now,
                                            double width, double height, DmProject.CameraState camera) {
        List<BrightCoreLight> lightKeys = new ArrayList<>();
        for (DmProject.LightSource light : project.effectiveLights()) {
            boolean active = light.isEnabled()
                    && renderer.lightingEngine.getIndoorLighting().lightActive(preset, light.getX(), light.getY())
                    && renderer.lightingPass.lightRangeTouchesScreen(light, width, height, camera);
            double amount = active && flicker ? LightFlicker.amount(light, now) : 0;
            lightKeys.add(new BrightCoreLight(light.isEnabled(), active, light.getX(), light.getY(),
                    light.getRange(), light.getIntensity(), parseRgb(light.getColor()), amount));
        }
        return lightKeys;
    }

    /** Adds one radial core per active light; returns whether any core was drawn. */
    private boolean drawCores(GraphicsContext gc, DmProject project, TimeOfDayPreset preset, double brightCore,
                              double radiusFraction, boolean flicker, long now, double width, double height,
                              DmProject.CameraState camera) {
        double zoom = camera.getZoom();
        boolean drawn = false;
        for (DmProject.LightSource light : project.effectiveLights()) {
            if (!light.isEnabled() || !renderer.lightingEngine.getIndoorLighting().lightActive(preset, light.getX(), light.getY())
                    || !renderer.lightingPass.lightRangeTouchesScreen(light, width, height, camera)) {
                continue;
            }
            double amount = flicker ? LightFlicker.amount(light, now) : 0;
            double brightness = (0.35 + 0.65 * Math.min(1.0, Math.max(0, light.getIntensity()))) * (1.0 - 0.6 * amount);
            double peak = Math.min(1.0, brightCore * brightness);
            if (peak <= 0.002) {
                continue;
            }
            double radius = light.getRange() * zoom * radiusFraction * (1.0 - 0.25 * amount);
            if (radius < 0.5) {
                continue;
            }
            double cx = renderer.worldToScreenX(light.getX(), width, camera);
            double cy = renderer.worldToScreenY(light.getY(), height, camera);
            if (cx + radius < 0 || cy + radius < 0 || cx - radius > width || cy - radius > height) {
                continue;
            }
            int rgb = parseRgb(light.getColor());
            RadialGradient gradient = new RadialGradient(0, 0, cx, cy, radius, false, CycleMethod.NO_CYCLE,
                    new Stop(0, Color.color(((rgb >> 16) & 0xFF) / 255.0 * peak, ((rgb >> 8) & 0xFF) / 255.0 * peak,
                            (rgb & 0xFF) / 255.0 * peak)),
                    new Stop(1, Color.BLACK));
            gc.setFill(gradient);
            gc.fillOval(cx - radius, cy - radius, radius * 2, radius * 2);
            drawn = true;
        }
        return drawn;
    }

    record BrightCoreLight(boolean enabled, boolean active, double x, double y, double range,
                           double intensity, int color, double flicker) {
    }

    record BrightCoreKey(long width, long height, long cameraX, long cameraY, long zoom,
                         long brightCore, long radiusFraction, long ambientBrightness,
                         long darkness, long indoorVersion, boolean playerMode,
                         TimeOfDayPreset preset, List<BrightCoreLight> lights) {
    }
}
