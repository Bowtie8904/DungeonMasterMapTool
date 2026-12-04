package dmmt.render;

import dmmt.lighting.LightingEngine;
import dmmt.lighting.TimeOfDayPreset;
import dmmt.model.DmProject;
import dmmt.online.ActorTokenResources;
import dmmt.service.Tuning;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.paint.Color;
import lombok.Getter;
import lombok.Setter;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Draws a map view (DM or player) onto its stack of canvases. The base canvas holds the map images and the grid; the
 * layers above it are drawn by passes: {@link LightingPass} (light map, ambient darkness, bright cores), {@link FogPass},
 * {@link WeatherPass}, {@link OverlayPass} (effect shapes), {@link TokenDecorations} (tokens and their HUD),
 * {@link TextPass} (text boxes) and {@link MarkupPass} (walls, doors, pings, laser, light tokens, viewport frame). Each
 * layer is cached and only redrawn when what it shows changed.
 * <p>
 * The renderer reads the user's render preferences from its {@link RenderSettings}; the static setters below change the
 * shared settings that the application's renderers use.
 */
public class CanvasMapRenderer {
    /** Screen-pixel height of the grab bar drawn above the player viewport rectangle in the DM view. */
    public static final double VIEWPORT_TITLE_BAR_HEIGHT = 22;
    public static final double MIN_LIGHT_TINT = 0.0;
    /** Built-in light tint default; use {@link #defaultLightTint()} for the configured current default. */
    public static final double DEFAULT_LIGHT_TINT = 0.02;
    public static final double MIN_BRIGHT_CORE = 0.0;
    /** Built-in bright core default; use {@link #defaultBrightCore()} for the configured current default. */
    public static final double DEFAULT_BRIGHT_CORE = 0.15;
    public static final double DEFAULT_FOG_SOFTNESS = 0.3;

    final LightingPass lightingPass = new LightingPass(this);
    final FogPass fogPass = new FogPass(this);
    final WeatherPass weatherPass = new WeatherPass(this);
    final OverlayPass overlayPass = new OverlayPass(this);
    final TokenDecorations tokenDecorations = new TokenDecorations(this);
    final TextPass textPass = new TextPass(this);
    final MarkupPass markupPass = new MarkupPass(this);

    private final ImagePyramidStore imageStore = ImagePyramidStore.shared();
    final LightingEngine lightingEngine;
    final RenderSettings settings;
    private final LayerCache playerEffectsCache = new LayerCache();
    private final LayerCache playerTextCache = new LayerCache();
    private final LayerCache dmEffectsCache = new LayerCache();
    private final LayerCache dmForegroundCache = new LayerCache();
    private Double frozenWeatherSeconds;
    private Double frameWeatherSeconds;

    /** DM-only wall layer: wall lines, door/window lines and their icon badges. */
    @Getter
    @Setter
    private boolean wallLayerVisible = true;

    /** DM view only: the box being edited in the in-place editor, which draws it itself. */
    @Setter
    String editingTextBoxId;

    /** A renderer that reads the shared {@link RenderSettings}. */
    public CanvasMapRenderer(LightingEngine lightingEngine) {
        this(lightingEngine, RenderSettings.shared());
    }

    public CanvasMapRenderer(LightingEngine lightingEngine, RenderSettings settings) {
        this.lightingEngine = lightingEngine;
        this.settings = settings;
    }

    /** Whether moving effect textures and weather animate (shared {@link RenderSettings}). */
    public static boolean effectAnimationsOn() {
        return RenderSettings.shared().effectAnimationsEnabled();
    }

    /** Switches effect texture and weather animation for every renderer (shared {@link RenderSettings}). */
    public static void setEffectAnimationsEnabled(boolean enabled) {
        RenderSettings.shared().setEffectAnimationsEnabled(enabled);
    }

    /** Switches light flicker for every renderer (shared {@link RenderSettings}). */
    public static void setLightFlickerEnabled(boolean enabled) {
        RenderSettings.shared().setLightFlickerEnabled(enabled);
    }

    /** Whether light flicker runs (shared {@link RenderSettings}): the toggle is on and performance mode is off. */
    public static boolean flickerOn(DmProject project) {
        return RenderSettings.shared().flickerOn();
    }

    /** Sets the light flicker frame rate for every renderer (shared {@link RenderSettings}). */
    public static void setAnimationFps(int fps) {
        RenderSettings.shared().setAnimationFps(fps);
    }

    /** Width of the soft fog edge in grid tiles (shared {@link RenderSettings}). */
    public static double getFogSoftness() {
        return RenderSettings.shared().fogSoftness();
    }

    /** Sets the soft fog edge for every renderer (shared {@link RenderSettings}), clamped to [0, maxFogSoftness()]. */
    public static void setFogSoftness(double tiles) {
        RenderSettings.shared().setFogSoftness(tiles);
    }

    /** Whether fog fades when it is revealed or hidden (shared {@link RenderSettings}). */
    public static boolean isFogFadeEnabled() {
        return RenderSettings.shared().fogFadeEnabled();
    }

    public static void setFogFadeEnabled(boolean enabled) {
        RenderSettings.shared().setFogFadeEnabled(enabled);
    }

    /** Rotation of all text boxes on the player view in quarter turns (shared {@link RenderSettings}). */
    public static int getTextQuarterTurns() {
        return RenderSettings.shared().textQuarterTurns();
    }

    /** Rotates all text boxes on the player view in 90-degree clockwise steps; the DM view is never rotated. */
    public static void setTextQuarterTurns(int quarterTurns) {
        RenderSettings.shared().setTextQuarterTurns(quarterTurns);
    }

    /** Highest light tint (setting lighting.tint.max). */
    public static double maxLightTint() {
        return Tuning.LIGHT_TINT_MAX.get();
    }

    /** Configured light tint default, constrained by the current slider maximum. */
    public static double defaultLightTint() {
        return Tuning.defaultLightTint();
    }

    /** Clamps a light tint value (e.g. loaded from a project file) to the valid [MIN_LIGHT_TINT, maxLightTint()] range. */
    public static double clampLightTint(double value) {
        return Math.max(MIN_LIGHT_TINT, Math.min(maxLightTint(), value));
    }

    /** Highest bright core strength (setting lighting.brightCore.max). */
    public static double maxBrightCore() {
        return Tuning.BRIGHT_CORE_MAX.get();
    }

    /** Configured bright core default, constrained by the current slider maximum. */
    public static double defaultBrightCore() {
        return Tuning.defaultBrightCore();
    }

    /** Clamps a bright core value (e.g. loaded from a project file) to the valid [MIN_BRIGHT_CORE, maxBrightCore()] range. */
    public static double clampBrightCore(double value) {
        return Math.max(MIN_BRIGHT_CORE, Math.min(maxBrightCore(), value));
    }

    /** Widest soft fog edge in grid tiles (setting fog.softness.max). */
    public static double maxFogSoftness() {
        return Tuning.FOG_SOFTNESS_MAX.get();
    }

    /** Whether the light map of a frame of {@code pixels} light-map pixels is computed row-parallel. */
    protected boolean parallelLighting(int pixels) {
        return pixels >= 1_024 && Runtime.getRuntime().availableProcessors() > 1;
    }

    /** The HUD resources of the campaign's player actors, shown on their tokens when the project is that campaign's. */
    public void setActorResources(String campaignId, Map<String, ActorTokenResources> values) {
        tokenDecorations.setActorResources(campaignId, values);
    }

    /** Zoom text (e.g. "125%") and whether it differs from normal zoom; shown in the player viewport's title bar. */
    public void setViewportZoom(String label, boolean changed) {
        markupPass.viewportZoomLabel = label;
        markupPass.viewportZoomChanged = changed;
    }

    /** Sample once before drawing a view's layers so opening light and outdoor flashes are identical. */
    public void beginWeatherFrame() {
        frameWeatherSeconds = animatedWeatherSeconds();
    }

    public void setWeatherFrozen(boolean frozen) {
        frozenWeatherSeconds = frozen ? weatherSeconds() : null;
    }

    long brightCoreRedrawCount(boolean playerMode) {
        return (playerMode ? lightingPass.playerBrightCoreCache : lightingPass.dmBrightCoreCache).redraws;
    }

    long ambientRedrawCount(boolean playerMode) {
        return (playerMode ? lightingPass.playerAmbientCache : lightingPass.dmAmbientCache).redraws;
    }

    long environmentSampleCount(boolean playerMode) {
        return (playerMode ? lightingPass.playerLightBuffer : lightingPass.dmLightBuffer).environmentSamples;
    }

    long polygonTransformCount(boolean playerMode) {
        return (playerMode ? lightingPass.playerLightBuffer : lightingPass.dmLightBuffer).polygonTransforms;
    }

    long lightningImageUpdateCount(boolean playerMode) {
        return (playerMode ? lightingPass.playerLightBuffer : lightingPass.dmLightBuffer).lightningUpdates;
    }

    long fogRedrawCount(boolean playerMode) {
        return (playerMode ? fogPass.playerFogCache : fogPass.dmFogCache).redraws;
    }

    long weatherRedrawCount(boolean playerMode) {
        return (playerMode ? weatherPass.playerWeatherCache : weatherPass.dmWeatherCache).redraws;
    }

    long outdoorClipBuildCount(boolean playerMode) {
        return (playerMode ? weatherPass.playerWeatherCache : weatherPass.dmWeatherCache).clipBuilds;
    }

    public void invalidatePlayerLayerCaches() {
        lightingPass.playerBrightCoreCache.valid = false;
        lightingPass.playerAmbientCache.valid = false;
        fogPass.playerFogCache.valid = false;
        weatherPass.playerWeatherCache.valid = false;
        weatherPass.playerFlashCache.valid = false;
        playerEffectsCache.valid = false;
        overlayPass.playerFloorEffectsCache.valid = false;
        playerTextCache.valid = false;
    }

    long playerEffectsRedrawCount() {
        return playerEffectsCache.redraws;
    }

    long playerTextRedrawCount() {
        return playerTextCache.redraws;
    }

    long dmEffectsRedrawCount() {
        return dmEffectsCache.redraws;
    }

    long dmForegroundRedrawCount() {
        return dmForegroundCache.redraws;
    }

    /** Remembers what a base canvas currently shows, so it is only redrawn when that changes. */
    public static final class BaseLayerState {
        private long signature;
        private long imageVersion;
        private boolean valid;
    }

    public enum GridMode {
        BACKGROUND, OVERLAY, HIDDEN
    }

    /**
     * Draws background, grid and map images on their own canvas below the animated one. Nothing here moves
     * with light flicker or effect animations, so the canvas is only redrawn when the view, the layers or
     * the loaded image detail change.
     */
    public void renderBase(
                           GraphicsContext gc,
                           BaseLayerState state,
                           DmProject project,
                           Path projectFile,
                           double width,
                           double height,
                           DmProject.CameraState camera
    ) {
        renderBase(gc, state, project, projectFile, width, height, camera, GridMode.BACKGROUND);
    }

    public void renderBase(
                           GraphicsContext gc,
                           BaseLayerState state,
                           DmProject project,
                           Path projectFile,
                           double width,
                           double height,
                           DmProject.CameraState camera,
                           GridMode gridMode
    ) {
        long imageVersion = imageStore.changeVersion();
        long signature = baseSignature(project, projectFile, width, height, camera, gridMode);
        if (state.valid && state.signature == signature && state.imageVersion == imageVersion) {
            return;
        }
        long profileStart = FrameProfiler.start();
        gc.setFill(Color.web("#202125"));
        gc.fillRect(0, 0, width, height);
        boolean complete = true;
        if (project == null) {
            gc.setFill(Color.web("#cccccc"));
            gc.fillText("Open or import a map to begin.", 20, 30);
        } else {
            if (gridMode == GridMode.BACKGROUND) {
                drawGrid(gc, project, width, height, camera);
            }
            complete = drawLayers(gc, project, projectFile, width, height, camera);
            if (gridMode == GridMode.OVERLAY) {
                drawGrid(gc, project, width, height, camera);
            }
        }
        FrameProfiler.lap("base redraw", profileStart);
        state.signature = signature;
        state.imageVersion = imageVersion;
        // Detail tiles that are still loading need another pass once they arrive.
        state.valid = complete;
    }

    static long baseSignature(DmProject project, Path projectFile, double width, double height,
                              DmProject.CameraState camera, GridMode gridMode) {
        long hash = 1125899906842597L;
        hash = 31 * hash + Double.hashCode(width);
        hash = 31 * hash + Double.hashCode(height);
        hash = 31 * hash + (PerformanceMode.isEnabled() ? 1 : 0);
        hash = 31 * hash + gridMode.ordinal();
        hash = 31 * hash + Double.hashCode(Tuning.GRID_OPACITY.get());
        if (project == null) {
            return hash;
        }
        hash = 31 * hash + System.identityHashCode(project);
        hash = 31 * hash + (projectFile == null ? 0 : projectFile.hashCode());
        hash = 31 * hash + Double.hashCode(camera.getX());
        hash = 31 * hash + Double.hashCode(camera.getY());
        hash = 31 * hash + Double.hashCode(camera.getZoom());
        hash = 31 * hash + Double.hashCode(project.getMap().getGrid().getPixelsPerCell());
        for (DmProject.ImageLayer layer : project.getImageLayers()) {
            hash = 31 * hash + (layer.getPath() == null ? 0 : layer.getPath().hashCode());
            hash = 31 * hash + (layer.isVisible() ? 1 : 0);
            hash = 31 * hash + layer.getZIndex();
            hash = 31 * hash + Double.hashCode(layer.getX());
            hash = 31 * hash + Double.hashCode(layer.getY());
            hash = 31 * hash + Double.hashCode(layer.getWidth());
            hash = 31 * hash + Double.hashCode(layer.getHeight());
            hash = 31 * hash + Double.hashCode(layer.getRotationDeg());
        }
        return hash;
    }

    /** Draws everything that sits above the base canvas; the canvas itself stays transparent. */
    public void render(
                       GraphicsContext gc,
                       DmProject project,
                       Path projectFile,
                       double width,
                       double height,
                       DmProject.CameraState camera,
                       boolean playerMode,
                       WorldRect playerViewportWorld
    ) {
        renderContent(gc, project, width, height, camera, playerMode, false);
    }

    public void renderEffectsLayer(GraphicsContext gc, DmProject project, double width, double height,
                                   DmProject.CameraState camera, boolean playerMode) {
        LayerCache cache = playerMode ? playerEffectsCache : dmEffectsCache;
        if (project != null) {
            long section = FrameProfiler.start();
            TimeOfDayPreset preset = TimeOfDayPreset.from(project.getLighting().getTimeOfDayPreset());
            double ambient = project.getLighting().ambientBrightnessFor(preset.name());
            double darkness = preset.darkness(ambient) * (playerMode ? 1 : Tuning.DM_DARKNESS_FACTOR.get());
            boolean lighting = darkness >= 0.01 || lightingEngine.getIndoorLighting().hasIndoorDarkness(preset);
            LightingPass.LightComposite composite = lighting
                    ? lightingPass.ensureLightComposite(project, width, height, camera, playerMode, preset, ambient, darkness) : null;
            List<OverlayPass.EffectState> effects = project.getOverlays().stream()
                    .filter(shape -> !playerMode || shape.isPlayerVisible())
                    .filter(shape -> OverlayTextures.isAboveTokens(shape))
                    .filter(shape -> !playerMode || overlayPass.overlayTouchesScreen(shape, width, height, camera))
                    .map(OverlayPass.EffectState::of).toList();
            boolean moving = settings.effectAnimationsEnabled() && effects.stream()
                    .anyMatch(effect -> OverlayTextures.isMoving(effect.texture()));
            boolean hardMoving = moving && effects.stream()
                    .anyMatch(effect -> !effect.soft() && OverlayTextures.isMoving(effect.texture()));
            double seconds = effectSeconds();
            double tick = moving ? (hardMoving ? seconds : Math.floor(seconds * settings.animationFps()) / settings.animationFps()) : 0;
            boolean active = !effects.isEmpty() || composite != null && composite.buffer().hasGlow;
            OverlayPass.EffectsLayerKey key = new OverlayPass.EffectsLayerKey(project, viewKey(width, height, camera),
                    composite == null ? 0 : composite.key(), project.getMap().getGrid().getPixelsPerCell(),
                    effects, tick, PerformanceMode.isEnabled(), OverlayTextures.tileCells(),
                    OverlayTextures.featherCells(), OverlayTextures.featherPasses(), Tuning.EFFECT_SOFT_RESOLUTION.get(),
                    playerMode ? 1 : Tuning.HIDDEN_SHAPE_OPACITY.get());
            cache.bind(gc.getCanvas());
            // The DM effects canvas also receives map input and must remain visible even when empty.
            gc.getCanvas().setVisible(!playerMode || active);
            FrameProfiler.lap(playerMode ? "player effects" : "dm effects", section);
            if (cache.matches(key, active)) {
                return;
            }
            overlayPass.frameEffectSeconds = seconds;
            try {
                renderContent(gc, project, width, height, camera, playerMode, true);
            } finally {
                overlayPass.frameEffectSeconds = null;
            }
            cache.update(key, active);
            return;
        }
        if (playerMode) {
            gc.getCanvas().setVisible(false);
        }
        cache.valid = false;
        renderContent(gc, project, width, height, camera, playerMode, true);
    }

    LightViewKey viewKey(double width, double height, DmProject.CameraState camera) {
        return new LightViewKey(width, height, camera.getX(), camera.getY(), camera.getZoom(), 1);
    }

    /** Effects under the tokens: drawn on their own canvas below the ambient multiply so light and darkness affect them. */
    public void renderFloorEffectsLayer(GraphicsContext gc, DmProject project, double width, double height,
                                        DmProject.CameraState camera, boolean playerMode) {
        overlayPass.renderFloorEffectsLayer(gc, project, width, height, camera, playerMode);
    }

    private void renderContent(GraphicsContext gc, DmProject project, double width, double height,
                               DmProject.CameraState camera, boolean playerMode, boolean separateWeather) {
        gc.clearRect(0, 0, width, height);
        if (project == null) {
            return;
        }

        String who = playerMode ? "player " : "dm ";
        long t = FrameProfiler.start();
        overlayPass.drawOverlays(gc, project, width, height, camera, playerMode, false, false);
        t = FrameProfiler.lap(who + "effects", t);
        lightingPass.drawLighting(gc, project, width, height, camera, playerMode);
        t = FrameProfiler.lap(who + "lighting", t);
        overlayPass.drawOverlays(gc, project, width, height, camera, playerMode, true, false);
        if (!playerMode) {
            overlayPass.drawHiddenOverlayBadges(gc, project, width, height, camera);
        }
        t = FrameProfiler.lap(who + "effects", t);
        if (!separateWeather) {
            weatherPass.drawWeather(gc, project, width, height, camera, playerMode);
            t = FrameProfiler.lap(who + "weather", t);
            drawForeground(gc, project, width, height, camera, playerMode);
        }
    }

    public void renderForegroundLayer(GraphicsContext gc, DmProject project, double width, double height,
                                      DmProject.CameraState camera, boolean playerMode) {
        if (playerMode && project != null) {
            long section = FrameProfiler.start();
            List<TextState> boxes = project.isTextLayerVisible()
                    ? project.getTextBoxes().stream().filter(DmProject.TextBox::isPlayerVisible)
                    .filter(box -> textPass.textTouchesScreen(box, settings.textQuarterTurns(), width, height, camera))
                    .map(TextState::of).toList() : List.of();
            boolean active = !boxes.isEmpty();
            PlayerTextKey key = new PlayerTextKey(project, viewKey(width, height, camera), settings.textQuarterTurns(), boxes);
            playerTextCache.bind(gc.getCanvas());
            gc.getCanvas().setVisible(active);
            FrameProfiler.lap("player text", section);
            if (playerTextCache.matches(key, active)) {
                return;
            }
            gc.clearRect(0, 0, width, height);
            drawForeground(gc, project, width, height, camera, true);
            playerTextCache.update(key, active);
            return;
        }
        if (!playerMode) {
            renderDmForeground(gc, project, width, height, camera);
            return;
        }
        gc.getCanvas().setVisible(false);
        playerTextCache.valid = false;
        gc.clearRect(0, 0, width, height);
    }

    private record TextRunState(String text, int size, String color) {
    }

    private void renderDmForeground(GraphicsContext gc, DmProject project, double width, double height,
                                    DmProject.CameraState camera) {
        List<DmTextState> boxes = project != null && project.isTextLayerVisible()
                ? project.getTextBoxes().stream()
                .filter(box -> box.getId() == null || !box.getId().equals(editingTextBoxId))
                .map(box -> new DmTextState(TextState.of(box), box.isPlayerVisible(), box.isRoomLabel())).toList()
                : List.of();
        List<TokenDecorations.TokenDecorationState> tokens = project == null ? List.of() : project.getTokens().stream()
                .filter(token -> !token.isPlayerVisible() || token.isNameVisible() || tokenDecorations.hudOf(project, token) != null)
                .filter(token -> project.getTokenDefinitions().get(token.getDefinitionId()) != null)
                .map(token -> new TokenDecorations.TokenDecorationState(token.getX(), token.getY(), token.getSizeTiles(),
                        token.getRotationDeg(), project.getTokenDefinitions().get(token.getDefinitionId()).getShape(),
                        token.isPlayerVisible(), token.isNameVisible(),
                        project.getTokenDefinitions().get(token.getDefinitionId()).getName(), tokenDecorations.hudOf(project, token))).toList();
        List<SegmentState> walls = project != null && wallLayerVisible ? project.getWalls().stream()
                .map(wall -> new SegmentState(wall.getX1(), wall.getY1(), wall.getX2(), wall.getY2())).toList() : List.of();
        List<PortalState> portals = project != null && wallLayerVisible ? project.getInteractables().stream()
                .map(portal -> new PortalState(new SegmentState(portal.getX1(), portal.getY1(), portal.getX2(), portal.getY2()),
                        MarkupPass.interactableColor(portal))).toList() : List.of();
        DmForegroundKey key = new DmForegroundKey(project, viewKey(width, height, camera), boxes, tokens, walls, portals,
                project == null ? 0 : project.getMap().getGrid().getPixelsPerCell(),
                Tuning.HIDDEN_TEXT_OPACITY.get(), Tuning.WALL_COLOR.get(), Tuning.WALL_OPACITY.get());
        boolean active = !boxes.isEmpty() || !tokens.isEmpty() || !walls.isEmpty() || !portals.isEmpty();
        dmForegroundCache.bind(gc.getCanvas());
        gc.getCanvas().setVisible(active);
        if (dmForegroundCache.matches(key, active)) {
            return;
        }
        gc.clearRect(0, 0, width, height);
        if (project != null && active) {
            drawForeground(gc, project, width, height, camera, false);
        }
        dmForegroundCache.update(key, active);
    }

    private record DmTextState(TextState text, boolean playerVisible, boolean roomLabel) {
    }

    private record SegmentState(double x1, double y1, double x2, double y2) {
    }

    private record PortalState(SegmentState segment, Color color) {
    }

    private record DmForegroundKey(DmProject project, LightViewKey view, List<DmTextState> boxes,
                                   List<TokenDecorations.TokenDecorationState> tokens, List<SegmentState> walls, List<PortalState> portals,
                                   double grid, double hiddenOpacity, String wallColor, double wallOpacity) {
    }

    private record TextState(double x, double y, double width, double height, String background, String border,
                             List<TextRunState> runs) {
        private static TextState of(DmProject.TextBox box) {
            return new TextState(box.getX(), box.getY(), box.getWidth(), box.getHeight(), box.getBackgroundColor(),
                    box.getBorderColor(), box.getRuns().stream()
                    .map(run -> new TextRunState(run.getText(), run.getFontSize(), run.getColor())).toList());
        }
    }

    public static final class TokenLayerState {
        private TokenLayerKey key;
        private Canvas canvas;
        private long redrawCount;
    }

    private record TokenLayerKey(double width, double height, double x, double y, double zoom,
                                 double pixelsPerCell, boolean playerMode, List<TokenDecorations.TokenState> tokens) {
    }

    public void renderTokenLayer(GraphicsContext gc, TokenLayerState state, DmProject project,
                                 double width, double height, DmProject.CameraState camera, boolean playerMode) {
        List<TokenDecorations.TokenState> tokens = project == null ? List.of() : project.getTokens().stream()
                .filter(token -> !playerMode || token.isPlayerVisible()).map(token -> TokenDecorations.TokenState.of(token, project)).toList();
        TokenLayerKey key = new TokenLayerKey(width, height, camera.getX(), camera.getY(), camera.getZoom(),
                project == null ? 0 : project.getMap().getGrid().getPixelsPerCell(), playerMode, tokens);
        gc.getCanvas().setVisible(!tokens.isEmpty());
        if (state.canvas == gc.getCanvas() && key.equals(state.key)) return;
        gc.clearRect(0, 0, width, height);
        if (project != null && !tokens.isEmpty()) tokenDecorations.drawTokens(gc, project, width, height, camera, playerMode, false);
        state.canvas = gc.getCanvas();
        state.key = key;
        state.redrawCount++;
    }

    private record PlayerTextKey(DmProject project, LightViewKey view, int turns, List<TextState> boxes) {
    }

    private void drawForeground(GraphicsContext gc, DmProject project, double width, double height,
                                DmProject.CameraState camera, boolean playerMode) {
        String who = playerMode ? "player " : "dm ";
        long t = FrameProfiler.start();
        if (project.isTextLayerVisible()) {
            textPass.drawTextBoxes(gc, project, width, height, camera, playerMode);
        }
        if (!playerMode) tokenDecorations.drawTokens(gc, project, width, height, camera, false, true);
        t = FrameProfiler.lap(who + "text", t);
        if (!playerMode && wallLayerVisible) {
            markupPass.drawWalls(gc, project.getWalls(), width, height, camera);
            markupPass.drawInteractables(gc, project.getInteractables(), width, height, camera);
        }
        FrameProfiler.lap(who + "walls", t);
    }

    /**
     * Renders fog on a separate transparent canvas stacked above the map canvas, then pings
     * and (DM only) light tokens and the player viewport rectangle on top.
     */
    public void renderFogLayer(
                               GraphicsContext gc,
                               DmProject project,
                               double width,
                               double height,
                               DmProject.CameraState camera,
                               boolean playerMode,
                               WorldRect playerViewportWorld,
                               String selectedLightId,
                               String hoveredInteractableId
    ) {
        gc.clearRect(0, 0, width, height);
        if (project == null) {
            return;
        }
        String who = playerMode ? "player " : "dm ";
        long t = FrameProfiler.start();
        fogPass.drawFog(gc, project, width, height, camera, playerMode);
        FrameProfiler.lap(who + "fog", t);
        markupPass.drawPings(gc, project, width, height, camera);
        if (!playerMode) {
            markupPass.drawLightTokens(gc, project, width, height, camera, selectedLightId);
            if (wallLayerVisible) {
                markupPass.drawInteractableBadges(gc, project.getInteractables(), width, height, camera, hoveredInteractableId);
            }
            if (playerViewportWorld != null) {
                markupPass.drawViewportRect(gc, playerViewportWorld, width, height, camera);
            }
        }
    }

    /**
     * Draws the time-of-day ambient darkness and tint as an opaque image, for a canvas layer whose blend mode is
     * {@code MULTIPLY}, stacked directly above the bright-core layer (see {@link LightingPass#renderAmbientLight}).
     */
    public void renderAmbientLight(GraphicsContext gc, DmProject project, double width, double height,
                                   DmProject.CameraState camera, boolean playerMode) {
        lightingPass.renderAmbientLight(gc, project, width, height, camera, playerMode);
    }

    /**
     * Draws each enabled light's bright-core highlight, for a canvas layer whose blend mode is {@code ADD}, stacked
     * directly above the base map canvas (see {@link LightingPass#renderBrightCore}).
     */
    public void renderBrightCore(GraphicsContext gc, DmProject project, double width, double height,
                                 DmProject.CameraState camera, boolean playerMode) {
        lightingPass.renderBrightCore(gc, project, width, height, camera, playerMode);
    }

    /** Retains the opaque fog image until the mask, fade, view, or displayed project changes. */
    public void renderFogMaskLayer(GraphicsContext gc, DmProject project, double width, double height,
                                   DmProject.CameraState camera, boolean playerMode) {
        fogPass.renderFogMaskLayer(gc, project, width, height, camera, playerMode);
    }

    /** True while fog cells are still fading; the render loop then keeps a high frame rate. */
    public boolean isFogAnimating() {
        return fogPass.fogAnimating;
    }

    /** Dynamic pings, tokens, badges and viewport affordances are kept above the retained fog image. */
    public void renderFogOverlayLayer(GraphicsContext gc, DmProject project, double width, double height,
                                      DmProject.CameraState camera, boolean playerMode,
                                      WorldRect playerViewportWorld, String selectedLightId,
                                      String hoveredInteractableId) {
        gc.clearRect(0, 0, width, height);
        if (project == null) {
            return;
        }
        markupPass.drawPings(gc, project, width, height, camera);
        if (!playerMode) {
            markupPass.drawLightTokens(gc, project, width, height, camera, selectedLightId);
            if (wallLayerVisible) {
                markupPass.drawInteractableBadges(gc, project.getInteractables(), width, height, camera, hoveredInteractableId);
            }
            if (playerViewportWorld != null) {
                markupPass.drawViewportRect(gc, playerViewportWorld, width, height, camera);
            }
        }
    }

    public void renderWeatherLayer(Canvas particlesCanvas, Canvas flashCanvas, DmProject project, double width,
                                   double height, DmProject.CameraState camera, boolean playerMode) {
        weatherPass.renderWeatherLayer(particlesCanvas, flashCanvas, project, width, height, camera, playerMode);
    }

    protected double weatherSeconds() {
        if (frozenWeatherSeconds != null) {
            return frozenWeatherSeconds;
        }
        return frameWeatherSeconds != null ? frameWeatherSeconds : animatedWeatherSeconds();
    }

    private double animatedWeatherSeconds() {
        return effectSeconds();
    }

    protected double effectSeconds() {
        double seconds = settings.effectAnimationsEnabled() ? System.nanoTime() / 1_000_000_000.0 : 0;
        if (PerformanceMode.isEnabled()) {
            seconds = Math.floor(seconds * PerformanceMode.textureAnimationFps()) / PerformanceMode.textureAnimationFps();
        }
        return seconds;
    }

    private void drawGrid(GraphicsContext gc, DmProject project, double width, double height, DmProject.CameraState camera) {
        double cell = Math.max(5.0, project.getMap().getGrid().getPixelsPerCell());
        gc.setStroke(Color.color(1, 1, 1, Tuning.GRID_OPACITY.get()));
        gc.setLineWidth(1);

        WorldPoint topLeft = screenToWorld(0, 0, width, height, camera);
        WorldPoint bottomRight = screenToWorld(width, height, width, height, camera);

        double startX = Math.floor(topLeft.x / cell) * cell;
        double endX = Math.ceil(bottomRight.x / cell) * cell;
        for (double x = startX; x <= endX; x += cell) {
            double sx = worldToScreenX(x, width, camera);
            gc.strokeLine(sx, 0, sx, height);
        }

        double startY = Math.floor(topLeft.y / cell) * cell;
        double endY = Math.ceil(bottomRight.y / cell) * cell;
        for (double y = startY; y <= endY; y += cell) {
            double sy = worldToScreenY(y, height, camera);
            gc.strokeLine(0, sy, width, sy);
        }
    }

    /** Returns false if some detail tiles were not available yet. */
    private boolean drawLayers(GraphicsContext gc, DmProject project, Path projectFile, double width, double height, DmProject.CameraState camera) {
        boolean complete = true;
        List<DmProject.ImageLayer> sorted = project.getImageLayers().stream()
                .filter(DmProject.ImageLayer::isVisible)
                .sorted((a, b) -> Integer.compare(a.getZIndex(), b.getZIndex()))
                .toList();

        for (DmProject.ImageLayer layer : sorted) {
            ImagePyramidStore.MapImage image = resolveImage(layer.getPath(), projectFile);
            if (image == null) {
                continue;
            }
            double sx = worldToScreenX(layer.getX(), width, camera);
            double sy = worldToScreenY(layer.getY(), height, camera);
            double sw = layer.getWidth() * camera.getZoom();
            double sh = layer.getHeight() * camera.getZoom();

            gc.save();
            double centerX = sx + sw / 2.0;
            double centerY = sy + sh / 2.0;
            gc.translate(centerX, centerY);
            gc.rotate(layer.getRotationDeg());
            // The layer rectangle is the on-screen footprint; at 90/270 degrees the unrotated image is drawn with swapped sides.
            boolean sideways = Math.round(layer.getRotationDeg() / 90.0) % 2 != 0;
            double dw = sideways ? sh : sw;
            double dh = sideways ? sw : sh;
            complete &= image.draw(gc, -dw / 2.0, -dh / 2.0, dw, dh);
            gc.restore();
        }
        return complete;
    }

    /** Smoothstep of {@code t} clamped to [0, 1]. */
    static double smooth(double t) {
        double c = Math.max(0, Math.min(1, t));
        return c * c * (3 - 2 * c);
    }

    /**
     * Resizes an auto-size box to its text: wrapped at {@code maxWidth}, otherwise as wide as the longest line.
     * An empty box is one line of {@code emptyFontSize} high.
     */
    public void fitTextBox(DmProject.TextBox box, double maxWidth, int emptyFontSize) {
        textPass.fitTextBox(box, maxWidth, emptyFontSize);
    }

    /** Parses "#RRGGBB" / "#RRGGBBAA"; unreadable values become transparent. */
    public static Color parseColor(String value) {
        if (value == null || value.isBlank()) {
            return Color.TRANSPARENT;
        }
        try {
            return Color.web(value);
        } catch (IllegalArgumentException ex) {
            return Color.TRANSPARENT;
        }
    }

    record LightViewKey(double width, double height, double cameraX, double cameraY, double zoom, int scale) {
    }

    /** Screen-space radius of the clickable door/window badge drawn at the middle of each interactable (DM only). */
    public static final double INTERACTABLE_BADGE_RADIUS = 12;

    /** A recorded laser pointer position in world coordinates. */
    public record LaserPoint(double x, double y, long millis) {
    }

    /** How long the laser trail stays visible (setting laser.trailMs). */
    public static long laserTrailMillis() {
        return Tuning.LASER_TRAIL_MS.get();
    }

    /** Draws the laser trail (oldest first) and, if {@code dotActive}, the bright dot at the newest point. */
    public void drawLaser(GraphicsContext gc, List<LaserPoint> trail, boolean dotActive, double dotRadius, double width,
                          double height, DmProject.CameraState camera) {
        markupPass.drawLaser(gc, trail, dotActive, dotRadius, width, height, camera);
    }

    /** True if the screen point lies on the draggable title bar drawn above the player viewport rectangle. */
    public boolean isOnViewportTitleBar(WorldRect rect, double screenX, double screenY, double width, double height,
                                        DmProject.CameraState camera) {
        return markupPass.isOnViewportTitleBar(rect, screenX, screenY, width, height, camera);
    }

    /** True if the screen point lies on the zoom reset button in the player viewport's title bar. */
    public boolean isOnViewportResetButton(WorldRect rect, double screenX, double screenY, double width, double height,
                                           DmProject.CameraState camera) {
        return markupPass.isOnViewportResetButton(rect, screenX, screenY, width, height, camera);
    }

    private ImagePyramidStore.MapImage resolveImage(String path, Path projectFile) {
        if (path == null || path.isBlank()) {
            return null;
        }
        try {
            Path resolved = Path.of(path);
            if (!resolved.isAbsolute() && projectFile != null && projectFile.getParent() != null) {
                resolved = projectFile.getParent().resolve(path).normalize();
            }
            if (!Files.exists(resolved)) {
                return null;
            }
            return imageStore.get(resolved);
        } catch (Exception ex) {
            return null;
        }
    }

    public double worldToScreenX(double worldX, double canvasWidth, DmProject.CameraState camera) {
        return (worldX - camera.getX()) * camera.getZoom() + canvasWidth / 2.0;
    }

    public double worldToScreenY(double worldY, double canvasHeight, DmProject.CameraState camera) {
        return (worldY - camera.getY()) * camera.getZoom() + canvasHeight / 2.0;
    }

    public WorldPoint screenToWorld(double screenX, double screenY, double canvasWidth, double canvasHeight, DmProject.CameraState camera) {
        double worldX = (screenX - canvasWidth / 2.0) / camera.getZoom() + camera.getX();
        double worldY = (screenY - canvasHeight / 2.0) / camera.getZoom() + camera.getY();
        return new WorldPoint(worldX, worldY);
    }

    public record WorldPoint(double x, double y) {
    }

    public record WorldRect(double x, double y, double width, double height) {
    }
}
