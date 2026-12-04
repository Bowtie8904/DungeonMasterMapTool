package dmmt.render;

import dmmt.lighting.IndoorLighting;
import dmmt.lighting.LightFlicker;
import dmmt.lighting.PolygonRaster;
import dmmt.lighting.TimeOfDayPreset;
import dmmt.lighting.VisibilityService;
import dmmt.model.DmProject;
import dmmt.service.Tuning;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.effect.BlendMode;
import javafx.scene.image.Image;
import javafx.scene.image.PixelFormat;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.RadialGradient;
import javafx.scene.paint.Stop;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.IntStream;

import static dmmt.render.CanvasMapRenderer.*;

/**
 * The light map of a view: rasterises the lights and light-emitting shapes once per changed input into a shared
 * buffer, and draws from it the light glow, the ambient darkness and tint layer and the bright-core layer.
 */
final class LightingPass {
    private final CanvasMapRenderer renderer;
    /** Light map is computed at 1/scale of screen resolution and smoothed when scaled up (lighting.lightMapScale). */
    int activeLightMapScale = 4;

    LightingPass(CanvasMapRenderer renderer) {
        this.renderer = renderer;
    }

    static IntStream lightingRows(int count, boolean parallel) {
        IntStream rows = IntStream.range(0, count);
        return parallel ? rows.parallel() : rows;
    }

    /** Light map divisor of the frame being drawn: the configured one, raised on large canvases to fit the pixel budget. */
    int lightMapScale() {
        return activeLightMapScale;
    }

    static int lightMapScaleFor(double width, double height) {
        int base = PerformanceMode.isEnabled() ? PerformanceMode.lightMapScale() : Tuning.LIGHT_MAP_SCALE.get();
        double budget = PerformanceMode.isEnabled() ? PerformanceMode.lightMapMaxPixels() : Tuning.LIGHT_MAP_MAX_PIXELS.get();
        int forBudget = (int) Math.ceil(Math.sqrt(Math.max(1, width * height) / budget));
        int scale = Math.max(base, forBudget);
        while (Math.max(1, Math.ceil(width / scale)) * Math.max(1, Math.ceil(height / scale)) > budget) {
            scale++;
        }
        return scale;
    }

    final LightBuffer dmLightBuffer = new LightBuffer();
    final LightBuffer playerLightBuffer = new LightBuffer();
    final LayerCache dmBrightCoreCache = new LayerCache();
    final LayerCache playerBrightCoreCache = new LayerCache();
    final LayerCache dmAmbientCache = new LayerCache();
    final LayerCache playerAmbientCache = new LayerCache();

    double lightningBrightness(DmProject project) {
        DmProject.WeatherState weather = project.getWeather();
        return weather != null && WeatherType.from(weather.getType()) == WeatherType.THUNDERSTORM
                ? WeatherEffects.lightningFlash(renderer.weatherSeconds(), weather.getLightningIntervalSeconds())
                    * Tuning.WEATHER_FLASH_BRIGHTNESS.get() : 0;
    }

    void drawLighting(GraphicsContext gc, DmProject project, double width, double height, DmProject.CameraState camera, boolean playerMode) {
        TimeOfDayPreset preset = TimeOfDayPreset.from(project.getLighting().getTimeOfDayPreset());
        double ambientBrightness = project.getLighting().ambientBrightnessFor(preset.name());
        double darkness = preset.darkness(ambientBrightness) * (playerMode ? 1.0 : Tuning.DM_DARKNESS_FACTOR.get());
        if (darkness < 0.01 && !renderer.lightingEngine.getIndoorLighting().hasIndoorDarkness(preset)) {
            return;
        }
        LightComposite composite = ensureLightComposite(project, width, height, camera, playerMode, preset, ambientBrightness, darkness);
        LightBuffer buffer = composite.buffer();
        gc.setImageSmoothing(true);
        gc.drawImage(buffer.image, 0, 0, composite.bw(), composite.bh(), 0, 0,
                composite.bw() * (double) lightMapScale(), composite.bh() * (double) lightMapScale());
    }

    /**
     * Draws the time-of-day ambient darkness/tint as an opaque image on its own canvas layer. The caller must
     * draw this on a canvas layer whose (node-level) blend mode is {@code MULTIPLY}, stacked directly above
     * the bright-core layer and below the base map's own walls/overlays/light-glow canvas. Multiplying the
     * map underneath by a per-pixel {@code lerp(white, presetColor, darknessHere)} colour darkens/tints it in
     * proportion to the map's own brightness and detail instead of overwriting it with a flat colour, so
     * texture and contrast stay visible even in heavily darkened areas (most noticeable at Dawn/Dusk, which
     * previously washed the whole map toward one flat colour). Day darkens enclosed rooms only when indoor darkness is on.
     */
    void renderAmbientLight(GraphicsContext gc, DmProject project, double width, double height, DmProject.CameraState camera, boolean playerMode) {
        LayerCache cache = playerMode ? playerAmbientCache : dmAmbientCache;
        cache.bind(gc.getCanvas());
        TimeOfDayPreset preset = TimeOfDayPreset.from(project.getLighting().getTimeOfDayPreset());
        double ambientBrightness = project.getLighting().ambientBrightnessFor(preset.name());
        double darkness = preset.darkness(ambientBrightness) * (playerMode ? 1.0 : Tuning.DM_DARKNESS_FACTOR.get());
        if (darkness < 0.01 && !renderer.lightingEngine.getIndoorLighting().hasIndoorDarkness(preset)) {
            gc.getCanvas().setVisible(false);
            if (!cache.matches(null, false)) {
                gc.clearRect(0, 0, width, height);
                cache.update(null, false);
            }
            return;
        }
        LightComposite composite = ensureLightComposite(project, width, height, camera, playerMode, preset, ambientBrightness, darkness);
        LightBuffer buffer = composite.buffer();
        gc.getCanvas().setVisible(buffer.hasAmbient);
        // Only exposed pixels lose ambient darkness; the aperture footprint is available even at Night.
        double flash = lightningBrightness(project);
        AmbientLayerKey key = new AmbientLayerKey(composite.key(), Double.doubleToLongBits(flash),
                Double.doubleToLongBits(width), Double.doubleToLongBits(height));
        if (cache.matches(key, true)) {
            return;
        }
        gc.clearRect(0, 0, width, height);
        gc.setImageSmoothing(true);
        Image ambientImage = buffer.ambientImage;
        if (flash > 0) {
            for (int i = 0; i < buffer.ambientArgb.length; i++) {
                buffer.flashAmbientArgb[i] = (clampByte(255 * (1 - flash * buffer.lightningExposure[i])) << 24)
                        | (buffer.ambientArgb[i] & 0xFFFFFF);
            }
            buffer.flashAmbientImage.getPixelWriter().setPixels(0, 0, composite.bw(), composite.bh(),
                    PixelFormat.getIntArgbInstance(), buffer.flashAmbientArgb, 0, composite.bw());
            ambientImage = buffer.flashAmbientImage;
        }
        gc.save();
        gc.drawImage(ambientImage, 0, 0, composite.bw(), composite.bh(), 0, 0,
                composite.bw() * (double) lightMapScale(), composite.bh() * (double) lightMapScale());
        gc.restore();
        cache.update(key, true);
    }

    record AmbientLayerKey(long compositeKey, long flash, long width, long height) {
    }

    record LightComposite(LightBuffer buffer, int bw, int bh, long key) {
    }

    /**
     * Rasterises lights (if the inputs changed since the last call) and builds both final images shared by
     * {@link #drawLighting} and {@link #renderAmbientLight}: the light-glow overlay (colour highlight over lit
     * areas, normal alpha blend) and the ambient darkness/tint image (opaque, meant for a multiply-blended
     * layer). Both outputs are derived from the same per-pixel "how lit is this point" raster, computed once
     * per frame and cached, so computing both costs no more than the glow alone used to.
     */
    LightComposite ensureLightComposite(DmProject project, double width, double height, DmProject.CameraState camera,
                                        boolean playerMode, TimeOfDayPreset preset, double ambientBrightness, double darkness) {
        activeLightMapScale = lightMapScaleFor(width, height);
        int bw = Math.max(1, (int) Math.ceil(width / lightMapScale()));
        int bh = Math.max(1, (int) Math.ceil(height / lightMapScale()));
        LightBuffer buffer = playerMode ? playerLightBuffer : dmLightBuffer;
        buffer.ensureSize(bw, bh);
        if (buffer.project != project) {
            buffer.project = project;
            buffer.valid = false;
            buffer.environmentKey = null;
            buffer.viewKey = null;
        }

        double lightTint = clampLightTint(project.getLighting().getLightTint());
        double pixelsPerCell = project.getMap().getGrid().getPixelsPerCell();
        IndoorLighting indoors = renderer.lightingEngine.getIndoorLighting();
        boolean indoorDarkness = preset == TimeOfDayPreset.NIGHT || PerformanceMode.indoorDarkness();
        double nightDarkness = TimeOfDayPreset.NIGHT.darkness(project.getLighting().ambientBrightnessFor("NIGHT"))
                * (playerMode ? 1.0 : Tuning.DM_DARKNESS_FACTOR.get());
        List<DmProject.LightSource> lights = project.effectiveLights();
        int fps = renderer.settings.animationFps();
        long now = (long) (Math.floor(System.currentTimeMillis() * fps / 1000.0) * 1000.0 / fps);
        double zoom = camera.getZoom();
        double[] flickers = new double[lights.size()];
        // Rasterising the light map is the expensive part, so it is redone only when one of its inputs changed.
        long key = 1125899906842597L;
        key = 31 * key + Double.hashCode(pixelsPerCell);
        key = 31 * key + Double.hashCode(darkness);
        key = 31 * key + indoors.version();
        key = 31 * key + Boolean.hashCode(indoorDarkness);
        key = 31 * key + Boolean.hashCode(PerformanceMode.daylightThroughOpenings());
        key = 31 * key + Double.hashCode(nightDarkness);
        key = 31 * key + Double.hashCode(TimeOfDayPreset.NIGHT.red());
        key = 31 * key + Double.hashCode(TimeOfDayPreset.NIGHT.green());
        key = 31 * key + Double.hashCode(TimeOfDayPreset.NIGHT.blue());
        key = 31 * key + Double.hashCode(preset.red());
        key = 31 * key + Double.hashCode(preset.green());
        key = 31 * key + Double.hashCode(preset.blue());
        key = 31 * key + lightMapScale();
        key = 31 * key + Double.hashCode(lightTint);
        key = 31 * key + preset.name().hashCode();
        key = 31 * key + Double.hashCode(ambientBrightness);
        key = 31 * key + Double.hashCode(width);
        key = 31 * key + Double.hashCode(height);
        key = 31 * key + Double.hashCode(camera.getX());
        key = 31 * key + Double.hashCode(camera.getY());
        key = 31 * key + Double.hashCode(zoom);
        boolean indoorStorm = WeatherType.THUNDERSTORM.indoors();
        int lightningRgb = parseRgb(Tuning.WEATHER_FLASH_COLOR.get());
        LightViewKey viewKey = new LightViewKey(width, height, camera.getX(), camera.getY(), zoom, lightMapScale());
        if (!viewKey.equals(buffer.viewKey)) {
            buffer.viewKey = viewKey;
            buffer.polygons.clear();
        }
        EnvironmentKey environmentKey = new EnvironmentKey(viewKey, indoors, indoors.version(),
                PerformanceMode.daylightThroughOpenings(), indoorStorm);
        refreshLightEnvironment(buffer, environmentKey, camera, bw, bh, lightningRgb);
        key = 31 * key + Boolean.hashCode(indoorStorm);
        key = 31 * key + lightningRgb;
        Map<VisibilityService.Polygon, Boolean> usedPolygons = new IdentityHashMap<>();
        for (int li = 0; li < lights.size(); li++) {
            DmProject.LightSource light = lights.get(li);
            boolean relevant = light.isEnabled() && indoors.lightActive(preset, light.getX(), light.getY())
                    && lightRangeTouchesScreen(light, width, height, camera);
            key = 31 * key + (relevant ? 1 : 0);
            if (!relevant) {
                continue;
            }
            flickers[li] = renderer.settings.flickerOn() ? LightFlicker.amount(light, now) : 0;
            key = 31 * key + Double.hashCode(flickers[li]);
            key = 31 * key + Double.hashCode(light.getRange());
            key = 31 * key + Double.hashCode(light.getIntensity());
            key = 31 * key + (light.getColor() == null ? 0 : light.getColor().hashCode());
            VisibilityService.Polygon polygon = renderer.lightingEngine.polygonFor(light);
            usedPolygons.put(polygon, Boolean.TRUE);
            key = 31 * key + System.identityHashCode(polygon);
            key = 31 * key + Double.hashCode(light.getX());
            key = 31 * key + Double.hashCode(light.getY());
        }
        buffer.polygons.keySet().retainAll(usedPolygons.keySet());
        List<DmProject.OverlayShape> emitters = new ArrayList<>();
        List<Double> emitterFlickers = new ArrayList<>();
        for (DmProject.OverlayShape shape : project.getOverlays()) {
            if (emitsLight(shape) && (!playerMode || shape.isPlayerVisible())) {
                String texture = OverlayTextures.normalize(shape.getTexture());
                double flicker = renderer.settings.flickerOn()
                        ? LightFlicker.amount(shape.getId(), OverlayTextures.lightFlicker(texture),
                        OverlayTextures.lightFlickerSpeed(texture), now)
                        : 0;
                emitters.add(shape);
                emitterFlickers.add(flicker);
                key = 31 * key + shapeLightKey(shape);
                key = 31 * key + Double.hashCode(flicker);
            }
        }
        if (buffer.valid && buffer.key == key) {
            return new LightComposite(buffer, bw, bh, key);
        }
        buffer.key = key;
        buffer.valid = true;
        Arrays.fill(buffer.lit, 0f);
        Arrays.fill(buffer.litR, 0f);
        Arrays.fill(buffer.litG, 0f);
        Arrays.fill(buffer.litB, 0f);

        List<LightRaster> rasters = new ArrayList<>();
        for (int li = 0; li < lights.size(); li++) {
            DmProject.LightSource light = lights.get(li);
            int rgb = parseRgb(light.getColor());
            if (!light.isEnabled() || !indoors.lightActive(preset, light.getX(), light.getY())
                    || !lightRangeTouchesScreen(light, width, height, camera)) {
                continue;
            }
            double flicker = flickers[li];
            double radius = light.getRange() * zoom * (1.0 - 0.25 * flicker) / lightMapScale();
            if (radius < 0.5) {
                continue;
            }
            double lx = renderer.worldToScreenX(light.getX(), width, camera) / lightMapScale();
            double ly = renderer.worldToScreenY(light.getY(), height, camera) / lightMapScale();
            if (lx + radius < 0 || ly + radius < 0 || lx - radius > bw || ly - radius > bh) {
                continue;
            }
            double brightness = (0.35 + 0.65 * Math.min(1.0, Math.max(0, light.getIntensity()))) * (1.0 - 0.6 * flicker);
            VisibilityService.Polygon polygon = renderer.lightingEngine.polygonFor(light);
            ScreenPolygon screen = buffer.polygons.get(polygon);
            if (screen == null) {
                double[] xs = new double[polygon.size()];
                double[] ys = new double[polygon.size()];
                double minY = Double.POSITIVE_INFINITY;
                double maxY = Double.NEGATIVE_INFINITY;
                for (int i = 0; i < xs.length; i++) {
                    xs[i] = renderer.worldToScreenX(polygon.xs()[i], width, camera) / lightMapScale();
                    ys[i] = renderer.worldToScreenY(polygon.ys()[i], height, camera) / lightMapScale();
                    minY = Math.min(minY, ys[i]);
                    maxY = Math.max(maxY, ys[i]);
                }
                screen = new ScreenPolygon(xs, ys, minY, maxY);
                buffer.polygons.put(polygon, screen);
                buffer.polygonTransforms++;
            }
            rasters.add(new LightRaster(screen.xs(), screen.ys(), lx, ly, radius, brightness, screen.minY(), screen.maxY(),
                    (rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF));
        }
        boolean parallel = renderer.parallelLighting(bw * bh);
        rasterizeLights(buffer, rasters, bw, bh, parallel);

        for (int ei = 0; ei < emitters.size(); ei++) {
            DmProject.OverlayShape shape = emitters.get(ei);
            int rgb = parseRgb(shape.getColor());
            emitShapeLight(buffer, shape, rgb, pixelsPerCell, emitterFlickers.get(ei), bw, bh, width, height, camera);
        }

        double ambRNorm = preset.red();
        double ambGNorm = preset.green();
        double ambBNorm = preset.blue();
        double nightR = TimeOfDayPreset.NIGHT.red();
        double nightG = TimeOfDayPreset.NIGHT.green();
        double nightB = TimeOfDayPreset.NIGHT.blue();
        int[] argb = buffer.argb;
        int[] ambientArgb = buffer.ambientArgb;
        final float[] litArr = buffer.lit;
        final float[] litRArr = buffer.litR;
        final float[] litGArr = buffer.litG;
        final float[] litBArr = buffer.litB;
        final double fDarkness = darkness;
        lightingRows(bh, parallel).forEach(row -> {
            for (int i = row * bw, end = i + bw; i < end; i++) {
                boolean inside = indoorDarkness && buffer.inside[i];
                double sun = inside && preset != TimeOfDayPreset.NIGHT ? buffer.daylight[i] : 0;
                double baseDarkness = inside ? nightDarkness : fDarkness;
                double total = preset == TimeOfDayPreset.NIGHT || inside ? litArr[i] : 0;
                double l = Math.min(1.0, total);
                double dark = (baseDarkness * (1.0 - sun) + fDarkness * sun) * (1.0 - l);

                // Ambient tint: an always-opaque colour that lerps from "no change" (white) toward the
                // preset's ambient colour as this pixel gets darker. Meant to be drawn on a multiply-blended
                // layer, so it darkens/tints the map proportionally to the map's own colour instead of
                // overwriting it with a flat tone.
                double tr = 1.0 - dark + dark * (inside ? nightR * (1 - sun) + ambRNorm * sun : ambRNorm);
                double tg = 1.0 - dark + dark * (inside ? nightG * (1 - sun) + ambGNorm * sun : ambGNorm);
                double tb = 1.0 - dark + dark * (inside ? nightB * (1 - sun) + ambBNorm * sun : ambBNorm);
                ambientArgb[i] = 0xFF000000
                        | (clampByte(tr * 255) << 16)
                        | (clampByte(tg * 255) << 8)
                        | clampByte(tb * 255);

                // Light glow: tints lit areas toward the blended colour of every overlapping light, weighted
                // by how much each contributed. Independent of the ambient darkening above (now handled
                // entirely by the multiply layer), so this is zero wherever nothing is lit.
                double glow = l > 0 ? lightTint * Math.sqrt(baseDarkness) * l : 0;
                double a = Math.min(1.0, glow);
                if (a <= 0.002 || total <= 0) {
                    argb[i] = 0;
                    continue;
                }
                double rgbR = litRArr[i] / total;
                double rgbG = litGArr[i] / total;
                double rgbB = litBArr[i] / total;
                argb[i] = ((int) Math.round(a * 255) << 24)
                        | ((int) Math.round(rgbR) << 16)
                        | ((int) Math.round(rgbG) << 8)
                        | (int) Math.round(rgbB);
            }
        });
        buffer.image.getPixelWriter().setPixels(0, 0, bw, bh, PixelFormat.getIntArgbInstance(), argb, 0, bw);
        buffer.ambientImage.getPixelWriter().setPixels(0, 0, bw, bh, PixelFormat.getIntArgbInstance(), ambientArgb, 0, bw);
        buffer.hasAmbient = false;
        buffer.hasGlow = false;
        for (int i = 0; i < argb.length && (!buffer.hasAmbient || !buffer.hasGlow); i++) {
            buffer.hasAmbient |= ambientArgb[i] != 0xFFFFFFFF;
            buffer.hasGlow |= (argb[i] >>> 24) != 0;
        }
        return new LightComposite(buffer, bw, bh, key);
    }

    void refreshLightEnvironment(LightBuffer buffer, EnvironmentKey key, DmProject.CameraState camera,
                                 int bw, int bh, int lightningRgb) {
        boolean changed = !key.equals(buffer.environmentKey);
        if (changed) {
            LightViewKey view = key.view();
            lightingRows(bh, renderer.parallelLighting(bw * bh)).forEach(row -> {
                double wy = camera.getY() + ((row + 0.5) * view.scale() - view.height() / 2) / camera.getZoom();
                for (int i = row * bw, end = i + bw; i < end; i++) {
                    double wx = camera.getX() + ((i % bw + 0.5) * view.scale() - view.width() / 2) / camera.getZoom();
                    buffer.inside[i] = key.indoors().isInside(wx, wy);
                    buffer.daylight[i] = key.indoors().daylightAt(wx, wy);
                    double exposure = key.indoors().lightningExposureAt(wx, wy, key.indoorStorm());
                    buffer.lightningExposure[i] = (float) exposure;
                    buffer.lightningAlpha[i] = clampByte(255 * exposure);
                }
            });
            buffer.environmentKey = key;
            buffer.environmentSamples++;
        }
        if (changed || buffer.lightningRgb != lightningRgb) {
            for (int i = 0; i < buffer.lightningArgb.length; i++) {
                buffer.lightningArgb[i] = (buffer.lightningAlpha[i] << 24) | lightningRgb;
            }
            buffer.lightningImage.getPixelWriter().setPixels(0, 0, bw, bh,
                    PixelFormat.getIntArgbInstance(), buffer.lightningArgb, 0, bw);
            buffer.lightningRgb = lightningRgb;
            buffer.lightningUpdates++;
        }
    }

    record EnvironmentKey(LightViewKey view, IndoorLighting indoors, long version,
                          boolean daylightEnabled, boolean indoorStorm) {
    }

    record ScreenPolygon(double[] xs, double[] ys, double minY, double maxY) {
    }

    static int clampByte(double value) {
        return Math.max(0, Math.min(255, (int) Math.round(value)));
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
            gc.getCanvas().setVisible(false);
            if (!cache.matches(null, false)) {
                gc.clearRect(0, 0, width, height);
                cache.update(null, false);
            }
            return;
        }
        double brightCore = clampBrightCore(project.getLighting().getBrightCore());
        if (brightCore <= 0) {
            gc.getCanvas().setVisible(false);
            if (!cache.matches(null, false)) {
                gc.clearRect(0, 0, width, height);
                cache.update(null, false);
            }
            return;
        }
        TimeOfDayPreset preset = TimeOfDayPreset.from(project.getLighting().getTimeOfDayPreset());
        double ambientBrightness = project.getLighting().ambientBrightnessFor(preset.name());
        double darkness = preset.darkness(ambientBrightness) * (playerMode ? 1.0 : Tuning.DM_DARKNESS_FACTOR.get());
        if (darkness < 0.01 && !renderer.lightingEngine.getIndoorLighting().hasIndoorDarkness(preset)) {
            gc.getCanvas().setVisible(false);
            if (!cache.matches(null, false)) {
                gc.clearRect(0, 0, width, height);
                cache.update(null, false);
            }
            return;
        }
        double radiusFraction = Tuning.BRIGHT_CORE_RADIUS.get();
        int fps = renderer.settings.animationFps();
        boolean flicker = renderer.settings.flickerOn();
        long now = flicker
                ? (long) (Math.floor(System.currentTimeMillis() * fps / 1000.0) * 1000.0 / fps)
                : 0;
        double zoom = camera.getZoom();
        List<BrightCoreLight> lightKeys = new ArrayList<>();
        for (DmProject.LightSource light : project.effectiveLights()) {
            boolean active = light.isEnabled()
                    && renderer.lightingEngine.getIndoorLighting().lightActive(preset, light.getX(), light.getY())
                    && lightRangeTouchesScreen(light, width, height, camera);
            double amount = active && flicker ? LightFlicker.amount(light, now) : 0;
            lightKeys.add(new BrightCoreLight(light.isEnabled(), active, light.getX(), light.getY(),
                    light.getRange(), light.getIntensity(), parseRgb(light.getColor()), amount));
        }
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
        boolean drawn = false;
        for (DmProject.LightSource light : project.effectiveLights()) {
            if (!light.isEnabled() || !renderer.lightingEngine.getIndoorLighting().lightActive(preset, light.getX(), light.getY())
                    || !lightRangeTouchesScreen(light, width, height, camera)) {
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
        gc.setGlobalBlendMode(BlendMode.SRC_OVER);
        if (!drawn) {
            gc.clearRect(0, 0, width, height);
        }
        gc.getCanvas().setVisible(drawn);
        cache.hasContent = drawn;
        cache.update(key, true);
    }

    record BrightCoreLight(boolean enabled, boolean active, double x, double y, double range,
                           double intensity, int color, double flicker) {
    }

    record BrightCoreKey(long width, long height, long cameraX, long cameraY, long zoom,
                         long brightCore, long radiusFraction, long ambientBrightness,
                         long darkness, long indoorVersion, boolean playerMode,
                         TimeOfDayPreset preset, List<BrightCoreLight> lights) {
    }

    record LightRaster(double[] xs, double[] ys, double lx, double ly, double radius,
                       double brightness, double minY, double maxY, int red, int green, int blue) {
    }

    /**
     * Rasterises all lights into the light map. Rows are split into bands that are filled in parallel; inside a
     * band the lights run in their original order so the result is identical to a sequential pass.
     */
    static void rasterizeLights(LightBuffer buffer, List<LightRaster> rasters, int bw, int bh, boolean parallel) {
        if (rasters.isEmpty()) {
            return;
        }
        final float[] lit = buffer.lit;
        final float[] litR = buffer.litR;
        final float[] litG = buffer.litG;
        final float[] litB = buffer.litB;
        int bandHeight = parallel ? Math.max(8, (bh + 31) / 32) : bh;
        int bands = (bh + bandHeight - 1) / bandHeight;
        lightingRows(bands, parallel).forEach(band -> {
            int first = band * bandHeight;
            int end = Math.min(bh, first + bandHeight);
            for (LightRaster r : rasters) {
                if (r.maxY() < first || r.minY() >= end) {
                    continue;
                }
                double invR2 = 1.0 / (r.radius() * r.radius());
                double lx = r.lx();
                double ly = r.ly();
                double brightness = r.brightness();
                float cr = r.red();
                float cg = r.green();
                float cb = r.blue();
                PolygonRaster.fill(r.xs(), r.ys(), bw, first, end, (row, colStart, colEnd) -> {
                    double dy = row + 0.5 - ly;
                    double dy2 = dy * dy;
                    int base = row * bw;
                    for (int col = colStart; col <= colEnd; col++) {
                        double dx = col + 0.5 - lx;
                        double d2 = (dx * dx + dy2) * invR2;
                        if (d2 >= 1.0) {
                            continue;
                        }
                        double f = d2 <= 0.25 ? 1.0 : falloff(Math.sqrt(d2));
                        float value = (float) (f * brightness);
                        int idx = base + col;
                        // Additive blend: every light contributes brightness and its own color weight, so
                        // overlapping lights brighten the area and mix color instead of the brightest one winning.
                        lit[idx] += value;
                        litR[idx] += value * cr;
                        litG[idx] += value * cg;
                        litB[idx] += value * cb;
                    }
                });
            }
        });
    }

    /** Pen and line strokes are annotations and never emit light. */
    static boolean emitsLight(DmProject.OverlayShape shape) {
        return shape.isEmitsLight() && !"pen".equals(shape.getType()) && !"line".equals(shape.getType());
    }

    static long shapeLightKey(DmProject.OverlayShape shape) {
        String texture = OverlayTextures.normalize(shape.getTexture());
        long h = Objects.hash(shape.getId(), shape.getType(), shape.getX(), shape.getY(), shape.getWidth(),
                shape.getHeight(), shape.getRadius(), shape.getStrokeWidth(), shape.getColor(),
                OverlayTextures.lightStrength(texture), OverlayTextures.lightRangeCells(texture),
                OverlayTextures.lightFlicker(texture), OverlayTextures.lightFlickerSpeed(texture));
        List<Double> points = shape.getPoints();
        h = 31 * h + points.size();
        if (!points.isEmpty()) {
            h = 31 * h + Double.hashCode(points.getLast());
            h = 31 * h + Double.hashCode(points.get(points.size() - 2));
        }
        return h;
    }

    /**
     * Adds the glow of one emissive effect to the light map: full strength inside the shape, fading to zero over
     * the texture's light range beyond its edge. Walls do not block this light.
     */
    void emitShapeLight(LightBuffer buffer, DmProject.OverlayShape shape, int rgb, double ppc,
                        double flicker, int bw, int bh, double width, double height, DmProject.CameraState camera) {
        String texture = OverlayTextures.normalize(shape.getTexture());
        double strength = OverlayTextures.lightStrength(texture) * (1.0 - 0.6 * flicker);
        double scale = camera.getZoom() / lightMapScale();
        double glow = Math.max(0.001, OverlayTextures.lightRangeCells(texture) * ppc * scale * (1.0 - 0.25 * flicker));
        if (strength <= 0) {
            return;
        }
        String type = shape.getType() == null ? "" : shape.getType();
        double[] px = null;
        double[] py = null;
        double x0;
        double y0;
        double x1;
        double y1;
        double inner = 0;
        switch (type) {
            case "circle" -> {
                double cx = renderer.worldToScreenX(shape.getX(), width, camera) / lightMapScale();
                double cy = renderer.worldToScreenY(shape.getY(), height, camera) / lightMapScale();
                double r = shape.getRadius() * scale;
                x0 = cx - r;
                x1 = cx + r;
                y0 = cy - r;
                y1 = cy + r;
                px = new double[]{cx};
                py = new double[]{cy};
                inner = r;
            }
            case "rect" -> {
                x0 = renderer.worldToScreenX(shape.getX(), width, camera) / lightMapScale();
                y0 = renderer.worldToScreenY(shape.getY(), height, camera) / lightMapScale();
                x1 = x0 + shape.getWidth() * scale;
                y1 = y0 + shape.getHeight() * scale;
            }
            case "brush" -> {
                List<Double> points = shape.getPoints();
                int n = points.size() / 2;
                if (n == 0) {
                    return;
                }
                int step = Math.max(1, (int) Math.ceil((n - 1) / 32.0));
                int count = (int) Math.ceil((n - 1) / (double) step) + 1;
                px = new double[count];
                py = new double[count];
                for (int i = 0; i < count; i++) {
                    int src = Math.min(n - 1, i * step);
                    px[i] = renderer.worldToScreenX(points.get(2 * src), width, camera) / lightMapScale();
                    py[i] = renderer.worldToScreenY(points.get(2 * src + 1), height, camera) / lightMapScale();
                }
                inner = Math.max(0.5, shape.getStrokeWidth() * scale / 2);
                x0 = Double.MAX_VALUE;
                y0 = Double.MAX_VALUE;
                x1 = -Double.MAX_VALUE;
                y1 = -Double.MAX_VALUE;
                for (int i = 0; i < count; i++) {
                    x0 = Math.min(x0, px[i] - inner);
                    x1 = Math.max(x1, px[i] + inner);
                    y0 = Math.min(y0, py[i] - inner);
                    y1 = Math.max(y1, py[i] + inner);
                }
            }
            default -> {
                return;
            }
        }
        int colStart = Math.max(0, (int) Math.floor(x0 - glow));
        int colEnd = Math.min(bw - 1, (int) Math.ceil(x1 + glow));
        int rowStart = Math.max(0, (int) Math.floor(y0 - glow));
        int rowEnd = Math.min(bh - 1, (int) Math.ceil(y1 + glow));
        final double[] fpx = px;
        final double[] fpy = py;
        final double fInner = inner;
        final double fx0 = x0;
        final double fy0 = y0;
        final double fx1 = x1;
        final double fy1 = y1;
        final double fGlow = glow;
        final double fStrength = strength;
        final int fColStart = colStart;
        final int fColEnd = colEnd;
        final float cr = (rgb >> 16) & 0xFF;
        final float cg = (rgb >> 8) & 0xFF;
        final float cb = rgb & 0xFF;
        final float[] lit = buffer.lit;
        final float[] litR = buffer.litR;
        final float[] litG = buffer.litG;
        final float[] litB = buffer.litB;
        IntStream.rangeClosed(rowStart, rowEnd).parallel().forEach(row -> {
            double y = row + 0.5;
            for (int col = fColStart; col <= fColEnd; col++) {
                double x = col + 0.5;
                double d;
                if (fpx == null) {
                    double dx = Math.max(Math.max(fx0 - x, 0), x - fx1);
                    double dy = Math.max(Math.max(fy0 - y, 0), y - fy1);
                    d = Math.sqrt(dx * dx + dy * dy);
                } else if (fpx.length == 1) {
                    double dx = x - fpx[0];
                    double dy = y - fpy[0];
                    d = Math.max(0, Math.sqrt(dx * dx + dy * dy) - fInner);
                } else {
                    double best = Double.MAX_VALUE;
                    for (int i = 0; i + 1 < fpx.length; i++) {
                        best = Math.min(best, segmentDistance(x, y, fpx[i], fpy[i], fpx[i + 1], fpy[i + 1]));
                    }
                    d = Math.max(0, best - fInner);
                }
                if (d >= fGlow) {
                    continue;
                }
                double t = d / fGlow;
                float value = (float) (fStrength * (1 - t * t * (3 - 2 * t)));
                int idx = row * bw + col;
                // Additive blend, same as point lights: emitters brighten and mix color with overlapping lights.
                lit[idx] += value;
                litR[idx] += value * cr;
                litG[idx] += value * cg;
                litB[idx] += value * cb;
            }
        });
    }

    static double segmentDistance(double x, double y, double ax, double ay, double bx, double by) {
        double dx = bx - ax;
        double dy = by - ay;
        double len2 = dx * dx + dy * dy;
        double t = len2 == 0 ? 0 : Math.max(0, Math.min(1, ((x - ax) * dx + (y - ay) * dy) / len2));
        return Math.hypot(x - (ax + t * dx), y - (ay + t * dy));
    }

    /**
     * True if the light's full range circle overlaps the canvas. Flicker only shrinks the radius, so a light that
     * fails this test can never contribute to the light map.
     */
    boolean lightRangeTouchesScreen(DmProject.LightSource light, double width, double height, DmProject.CameraState camera) {
        double radius = light.getRange() * camera.getZoom();
        double cx = renderer.worldToScreenX(light.getX(), width, camera);
        double cy = renderer.worldToScreenY(light.getY(), height, camera);
        double dx = cx - Math.max(0, Math.min(width, cx));
        double dy = cy - Math.max(0, Math.min(height, cy));
        return dx * dx + dy * dy <= radius * radius;
    }

    /** End of the full-brightness "bright light" core, as a fraction of the light's range (matches the usual
     * D&D bright/dim light radius split: the inner half is bright light, the outer half dims to dark). */
    static final double FALLOFF_INNER = 0.5;

    /** Shapes how quickly the dim-light band decays like an inverse square before the window forces it to zero. */
    static final double FALLOFF_STEEPNESS = 8.0;

    /**
     * Full brightness in the inner half of the radius (bright light). Beyond that (dim light), a windowed
     * inverse-square-style curve decays faster near the bright/dim boundary and levels out towards the edge,
     * which reads as more physically realistic than a generic cubic ease, while still reaching exactly zero at
     * the edge so the light map never has a hard cutoff.
     */
    static double falloff(double normalizedDistance) {
        if (normalizedDistance <= FALLOFF_INNER) {
            return 1.0;
        }
        double u = (normalizedDistance - FALLOFF_INNER) / (1.0 - FALLOFF_INNER);
        double window = 1.0 - u * u * u * u;
        window *= window;
        return window / (1.0 + FALLOFF_STEEPNESS * u * u);
    }

    static int parseRgb(String hex) {
        try {
            Color c = Color.web(hex == null ? "#FFD9A0" : hex);
            return ((int) Math.round(c.getRed() * 255) << 16)
                    | ((int) Math.round(c.getGreen() * 255) << 8)
                    | (int) Math.round(c.getBlue() * 255);
        } catch (IllegalArgumentException ex) {
            return 0xFFD9A0;
        }
    }
}
