package dmmt.render;

import dmmt.lighting.IndoorLighting;
import dmmt.lighting.TimeOfDayPreset;
import dmmt.model.DmProject;
import dmmt.service.Tuning;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.paint.Color;
import javafx.scene.shape.ClosePath;
import javafx.scene.shape.LineTo;
import javafx.scene.shape.MoveTo;

import java.util.Objects;

import static dmmt.render.CanvasMapRenderer.*;

/**
 * Weather particles and lightning flashes, clipped to the outdoors (indoor regions are cut out of the clip).
 */
final class WeatherPass {
    private final CanvasMapRenderer renderer;
    final WeatherLayerCache dmWeatherCache = new WeatherLayerCache();
    final WeatherLayerCache playerWeatherCache = new WeatherLayerCache();
    final LayerCache dmFlashCache = new LayerCache();
    final LayerCache playerFlashCache = new LayerCache();

    WeatherPass(CanvasMapRenderer renderer) {
        this.renderer = renderer;
    }

    void drawWeather(GraphicsContext gc, DmProject project, double width, double height,
                     DmProject.CameraState camera, boolean playerMode) {
        DmProject.WeatherState weather = project.getWeather();
        WeatherType type = weather == null ? WeatherType.NONE : WeatherType.from(weather.getType());
        double seconds = renderer.weatherSeconds();
        drawWeatherFlash(gc, project, width, height, camera, playerMode, type, weather, seconds);
        WeatherLayerCache cache = playerMode ? playerWeatherCache : dmWeatherCache;
        if (!type.indoors() && type != WeatherType.NONE) {
            updateOutdoorClip(cache, project, new OutdoorClipKey(renderer.lightingEngine.getIndoorLighting().version(),
                    width, height, camera.getX(), camera.getY(), camera.getZoom()), width, height, camera);
        }
        gc.save();
        if (!type.indoors() && type != WeatherType.NONE) {
            applyOutdoorClip(gc, cache.clipPath);
        }
        WeatherEffects.draw(gc, type, weather == null ? 0 : weather.getIntensity(),
                width, height, seconds, PerformanceMode.isEnabled());
        gc.restore();
    }

    void drawWeatherFlash(GraphicsContext gc, DmProject project, double width, double height,
                          DmProject.CameraState camera, boolean playerMode, WeatherType type,
                          DmProject.WeatherState weather, double seconds) {
        if (type == WeatherType.THUNDERSTORM) {
            double flash = WeatherEffects.lightningFlash(seconds, weather.getLightningIntervalSeconds());
            if (flash > 0) {
                TimeOfDayPreset preset = TimeOfDayPreset.from(project.getLighting().getTimeOfDayPreset());
                double ambient = project.getLighting().ambientBrightnessFor(preset.name());
                double darkness = preset.darkness(ambient) * (playerMode ? 1 : Tuning.DM_DARKNESS_FACTOR.get());
                LightingPass.LightComposite composite = renderer.lightingPass.ensureLightComposite(project, width, height, camera, playerMode, preset, ambient, darkness);
                gc.save();
                gc.setGlobalAlpha(flash * Tuning.WEATHER_FLASH_OPACITY.get());
                gc.setImageSmoothing(true);
                gc.drawImage(composite.buffer().lightningImage, 0, 0, composite.bw(), composite.bh(), 0, 0,
                        composite.bw() * (double) renderer.lightingPass.lightMapScale(), composite.bh() * (double) renderer.lightingPass.lightMapScale());
                gc.restore();
            }
        }
    }

    void renderWeatherLayer(Canvas particlesCanvas, Canvas flashCanvas, DmProject project,
                            double width, double height, DmProject.CameraState camera, boolean playerMode) {
        DmProject.WeatherState weather = project.getWeather();
        WeatherType type = weather == null ? WeatherType.NONE : WeatherType.from(weather.getType());
        double seconds = renderer.weatherSeconds();
        GraphicsContext flashGc = flashCanvas.getGraphicsContext2D();
        LayerCache flashCache = playerMode ? playerFlashCache : dmFlashCache;
        flashCache.bind(flashCanvas);
        double flash = type == WeatherType.THUNDERSTORM
                ? WeatherEffects.lightningFlash(seconds, weather.getLightningIntervalSeconds()) : 0;
        Object flashKey = null;
        if (flash > 0) {
            TimeOfDayPreset preset = TimeOfDayPreset.from(project.getLighting().getTimeOfDayPreset());
            double ambient = project.getLighting().ambientBrightnessFor(preset.name());
            double darkness = preset.darkness(ambient) * (playerMode ? 1 : Tuning.DM_DARKNESS_FACTOR.get());
            LightingPass.LightComposite composite = renderer.lightingPass.ensureLightComposite(project, width, height, camera, playerMode, preset, ambient, darkness);
            flashKey = new FlashLayerKey(composite.key(), flash, Tuning.WEATHER_FLASH_OPACITY.get());
        }
        if (!flashCache.matches(flashKey, flash > 0)) {
            flashGc.clearRect(0, 0, width, height);
            drawWeatherFlash(flashGc, project, width, height, camera, playerMode, type, weather, seconds);
            flashCache.update(flashKey, flash > 0);
        }
        flashCanvas.setVisible(flash > 0 && Tuning.WEATHER_FLASH_OPACITY.get() > 0);
        WeatherLayerCache cache = playerMode ? playerWeatherCache : dmWeatherCache;
        boolean indoors = type.indoors();
        OutdoorClipKey clipKey = indoors || type == WeatherType.NONE ? null
                : new OutdoorClipKey(renderer.lightingEngine.getIndoorLighting().version(), width, height,
                camera.getX(), camera.getY(), camera.getZoom());
        double animationTime = type == WeatherType.NONE ? 0 : Math.floor(seconds * renderer.settings.animationFps()) / renderer.settings.animationFps();
        int particles = WeatherEffects.particleCount(type, weather == null ? 0 : weather.getIntensity(), width, height);
        particlesCanvas.setVisible(type != WeatherType.NONE && particles > 0 && type.opacity() > 0);
        WeatherFrameKey key = new WeatherFrameKey(type, weather == null ? 0 : weather.getIntensity(),
                animationTime, particles, type.color(), type.opacity(), indoors, PerformanceMode.isEnabled(),
                width, height, clipKey);
        if (cache.canvas != particlesCanvas || !cache.matches(project, key)) {
            if (cache.canvas != null && cache.canvas != particlesCanvas
                    && cache.canvas.getClip() == cache.clipPath) {
                cache.canvas.setClip(null);
            }
            cache.canvas = particlesCanvas;
            cache.project = project;
            cache.key = key;
            cache.valid = true;
            cache.redraws++;
            if (type == WeatherType.NONE || width <= 0 || height <= 0) {
                particlesCanvas.setClip(null);
                particlesCanvas.getGraphicsContext2D().clearRect(0, 0, width, height);
            } else {
                if (!indoors) {
                    updateOutdoorClip(cache, project, clipKey, width, height, camera);
                } else if (!cache.clipConfigured || cache.clipPath != null || cache.clipKey != null) {
                    cache.clipPath = null;
                    cache.clipProject = project;
                    cache.clipKey = null;
                    cache.clipConfigured = true;
                }
                particlesCanvas.setClip(cache.clipPath);
                GraphicsContext gc = cache.canvas.getGraphicsContext2D();
                gc.clearRect(0, 0, width, height);
                WeatherEffects.draw(gc, type, weather == null ? 0 : weather.getIntensity(),
                        width, height, animationTime, PerformanceMode.isEnabled());
            }
        }
    }

    void updateOutdoorClip(WeatherLayerCache cache, DmProject project, OutdoorClipKey key,
                           double width, double height, DmProject.CameraState camera) {
        if (cache.clipConfigured && cache.clipProject == project && Objects.equals(cache.clipKey, key)) {
            return;
        }
        cache.clipProject = project;
        cache.clipKey = key;
        cache.clipConfigured = true;
        cache.clipBuilds++;
        javafx.scene.shape.Path clip = new javafx.scene.shape.Path();
        clip.setFill(Color.BLACK);
        clip.setStroke(null);
        clip.getElements().addAll(
                new MoveTo(0, 0), new LineTo(width, 0), new LineTo(width, height),
                new LineTo(0, height), new ClosePath());
        for (IndoorLighting.Region region : renderer.lightingEngine.getIndoorLighting().indoorRegions()) {
            double x = renderer.worldToScreenX(region.x(), width, camera);
            double y = renderer.worldToScreenY(region.y(), height, camera);
            double w = region.width() * camera.getZoom();
            double h = region.height() * camera.getZoom();
            if (x < width && y < height && x + w > 0 && y + h > 0) {
                double left = Math.max(0, x);
                double top = Math.max(0, y);
                double right = Math.min(width, x + w);
                double bottom = Math.min(height, y + h);
                clip.getElements().addAll(new MoveTo(left, top), new LineTo(left, bottom),
                        new LineTo(right, bottom), new LineTo(right, top), new ClosePath());
            }
        }
        cache.clipPath = clip.getElements().size() > 5 ? clip : null;
    }

    static void applyOutdoorClip(GraphicsContext gc, javafx.scene.shape.Path clip) {
        if (clip == null) {
            return;
        }
        gc.beginPath();
        for (var element : clip.getElements()) {
            if (element instanceof MoveTo move) {
                gc.moveTo(move.getX(), move.getY());
            } else if (element instanceof LineTo line) {
                gc.lineTo(line.getX(), line.getY());
            } else if (element instanceof ClosePath) {
                gc.closePath();
            }
        }
        gc.clip();
    }

    record OutdoorClipKey(long indoorVersion, double width, double height,
                          double cameraX, double cameraY, double zoom) {
    }

    record FlashLayerKey(long compositeKey, double flash, double opacity) {
    }

    record WeatherFrameKey(WeatherType type, double intensity, double seconds, int particles,
                           Color color, double opacity, boolean indoors, boolean reduced,
                           double width, double height, OutdoorClipKey clipKey) {
    }

    static final class WeatherLayerCache {
        DmProject project;
        WeatherFrameKey key;
        boolean valid;
        Canvas canvas;
        javafx.scene.shape.Path clipPath;
        DmProject clipProject;
        OutdoorClipKey clipKey;
        boolean clipConfigured;
        long redraws;
        long clipBuilds;

        boolean matches(DmProject candidateProject, WeatherFrameKey candidateKey) {
            return valid && project == candidateProject && key.equals(candidateKey);
        }
    }
}
