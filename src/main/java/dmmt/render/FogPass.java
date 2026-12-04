package dmmt.render;

import dmmt.model.DmProject;
import dmmt.model.FogMask;
import dmmt.service.FogService;
import dmmt.service.Tuning;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.scene.paint.Color;

import java.util.Arrays;
import java.util.BitSet;

import static dmmt.render.CanvasMapRenderer.*;

/**
 * The fog of war: keeps a world-space fog image in step with the fog mask and live light reveals, fades cells when
 * they are revealed or hidden, and draws the fog onto its retained layer.
 */
final class FogPass {
    private final CanvasMapRenderer renderer;
    final FogLayerCache dmFogCache = new FogLayerCache();
    final FogLayerCache playerFogCache = new FogLayerCache();
    WritableImage fogImage;
    FogMask fogImageMask;
    long fogImageMaskVersion = -1;
    long fogImageLiveVersion = -1;
    int fogImageFactor = 1;
    int fogImageRadius;
    long fogImageGeneration;
    double fogImageOriginX;
    double fogImageOriginY;
    double fogImageCellSize;
    float[] fogShown;
    float[] fogTarget;
    int[] fogPixels;
    long fogLastAdvanceNanos;
    float[] fogFrom;
    float[] fogProgress;

    /** True while fog cells are still fading; the render loop then keeps a high frame rate. */
    boolean fogAnimating;
    BitSet fogPrevRevealed;
    int fogActiveFirst;
    int fogActiveEnd;
    boolean fogLightFade;
    long fogLightChangesSeen;

    FogPass(CanvasMapRenderer renderer) {
        this.renderer = renderer;
    }

    /** Retains the opaque fog image until the mask, fade, view, or displayed project changes. */
    void renderFogMaskLayer(GraphicsContext gc, DmProject project, double width, double height,
                            DmProject.CameraState camera, boolean playerMode) {
        FogMask mask = project == null || project.getFog() == null ? null : project.getFog().getMask();
        boolean enabled = project != null && project.getFog() != null && project.getFog().isEnabled();
        gc.getCanvas().setVisible(enabled);
        if (enabled && mask != null) {
            refreshFogImage(mask);
        }
        double opacity = playerMode ? 1.0 : Tuning.FOG_DM_OPACITY.get();
        FogLayerKey key = new FogLayerKey(enabled, mask == null ? -1 : mask.getVersion(),
                fogImageGeneration, width, height, camera.getX(), camera.getY(), camera.getZoom(),
                opacity, fogDownsample(), fogSoftRadius(fogDownsample()), playerMode);
        FogLayerCache cache = playerMode ? playerFogCache : dmFogCache;
        if (cache.canvas != gc.getCanvas()) {
            cache.canvas = gc.getCanvas();
            cache.valid = false;
        }
        if (cache.matches(project, mask, key)) {
            return;
        }

        gc.clearRect(0, 0, width, height);
        if (project != null) {
            drawFogImage(gc, project, width, height, camera, playerMode);
        }
        cache.update(project, mask, key);
    }

    void drawFog(GraphicsContext gc, DmProject project, double width, double height, DmProject.CameraState camera, boolean playerMode) {
        if (project.getFog() == null || !project.getFog().isEnabled()) {
            return;
        }
        FogMask mask = project.getFog().getMask();
        if (mask == null) {
            gc.save();
            gc.setGlobalAlpha(playerMode ? 1.0 : Tuning.FOG_DM_OPACITY.get());
            gc.setFill(Color.BLACK);
            gc.fillRect(0, 0, width, height);
            gc.restore();
            return;
        }
        refreshFogImage(mask);
        drawFogImage(gc, project, width, height, camera, playerMode);
    }

    void drawFogImage(GraphicsContext gc, DmProject project, double width, double height,
                      DmProject.CameraState camera, boolean playerMode) {
        if (project.getFog() == null || !project.getFog().isEnabled()) {
            return;
        }
        FogMask mask = project.getFog().getMask();
        gc.save();
        gc.setGlobalAlpha(playerMode ? 1.0 : Tuning.FOG_DM_OPACITY.get());
        gc.setFill(Color.BLACK);
        if (mask == null) {
            gc.fillRect(0, 0, width, height);
            gc.restore();
            return;
        }
        double sx = renderer.worldToScreenX(mask.getOriginX(), width, camera);
        double sy = renderer.worldToScreenY(mask.getOriginY(), height, camera);
        double sw = mask.getWidth() * camera.getZoom();
        double sh = mask.getHeight() * camera.getZoom();
        // Everything outside the mask is always fogged.
        fillClamped(gc, 0, 0, width, sy);
        fillClamped(gc, 0, sy + sh, width, height - (sy + sh));
        fillClamped(gc, 0, sy, sx, sh);
        fillClamped(gc, sx + sw, sy, width - (sx + sw), sh);
        gc.setImageSmoothing(true);
        int factor = fogImageFactor;
        gc.drawImage(fogImage, 0, 0, Math.min(fogImage.getWidth(), (double) mask.getCols() / factor),
                Math.min(fogImage.getHeight(), (double) mask.getRows() / factor), sx, sy, sw, sh);
        gc.restore();
    }

    void fillClamped(GraphicsContext gc, double x, double y, double w, double h) {
        if (w > 0 && h > 0) {
            gc.fillRect(x, y, w, h);
        }
    }

    /** Fog cells merged per fog image pixel; performance mode draws the fog at the lowest fog resolution. */
    static int fogDownsample() {
        return PerformanceMode.isEnabled()
                ? Math.max(1, FogService.getCellsPerGrid() / FogService.minCellsPerGrid())
                : 1;
    }

    /** Soft edge width in fog cells; performance mode (merged cells) always uses hard edges. */
    int fogSoftRadius(int factor) {
        return factor == 1 ? (int) Math.round(renderer.settings.fogSoftness() * FogService.getCellsPerGrid()) : 0;
    }

    /** Rebuilds the world-space fog image only when the mask, live light reveals or the fog detail changed. */
    void refreshFogImage(FogMask mask) {
        long liveVersion = renderer.lightingEngine.getLiveRevealVersion();
        int factor = fogDownsample();
        int radius = fogSoftRadius(factor);
        int cols = mask.getCols();
        int rows = mask.getRows();
        int imgCols = (cols + factor - 1) / factor;
        int imgRows = (rows + factor - 1) / factor;
        boolean sameGeometry = sameFogGeometry(mask, factor, imgCols, imgRows);
        if (sameGeometry
                && fogImageMaskVersion == mask.getVersion()
                && fogImageLiveVersion == liveVersion
                && fogImageRadius == radius) {
            advanceFog(imgCols);
            return;
        }
        if (fogImage == null || (int) fogImage.getWidth() != imgCols || (int) fogImage.getHeight() != imgRows) {
            fogImage = new WritableImage(imgCols, imgRows);
        }
        BitSet revealed = mask.copyBits();
        revealed.or(renderer.lightingEngine.getLiveReveal());
        boolean fadeAllowed = renderer.settings.fogFadeEnabled() && (!PerformanceMode.isEnabled() || PerformanceMode.fogFade());
        long lightChanges = renderer.lightingEngine.getLightRevealChanges();
        fogLightFade = lightChanges != fogLightChangesSeen;
        fogLightChangesSeen = lightChanges;
        if (factor == 1 && sameGeometry && fogImageRadius == radius && fogPrevRevealed != null
                && fogShown != null && fogTarget != null && fogShown.length == cols * rows
                && fogTarget.length == cols * rows) {
            updateFogRegion(revealed, cols, rows, radius, fadeAllowed);
            fogPrevRevealed = revealed;
            fogImageMaskVersion = mask.getVersion();
            fogImageLiveVersion = liveVersion;
            if (fogAnimating) {
                advanceFog(imgCols);
            }
            return;
        }
        boolean fade = retargetFog(revealed, cols, rows, factor, radius, imgCols, imgRows, fadeAllowed && sameGeometry);
        fogPrevRevealed = revealed;
        fogImageMask = mask;
        fogImageMaskVersion = mask.getVersion();
        fogImageLiveVersion = liveVersion;
        fogImageFactor = factor;
        fogImageRadius = radius;
        fogImageOriginX = mask.getOriginX();
        fogImageOriginY = mask.getOriginY();
        fogImageCellSize = mask.getCellSize();
        if (fade) {
            advanceFog(imgCols);
        }
    }

    /** Whether the fog image still has the mask's geometry at fog detail {@code factor}. */
    private boolean sameFogGeometry(FogMask mask, int factor, int imgCols, int imgRows) {
        return fogImage != null
                && fogImageMask == mask
                && fogImageFactor == factor
                && (int) fogImage.getWidth() == imgCols
                && (int) fogImage.getHeight() == imgRows
                && fogImageOriginX == mask.getOriginX()
                && fogImageOriginY == mask.getOriginY()
                && fogImageCellSize == mask.getCellSize();
    }

    /**
     * Computes the whole fog target for {@code revealed}. With {@code fadeAllowed} and a shown fog of the same size the
     * shown fog fades towards it (returns true); otherwise it shows the target at once and uploads the whole image.
     */
    private boolean retargetFog(BitSet revealed, int cols, int rows, int factor, int radius, int imgCols, int imgRows,
                                boolean fadeAllowed) {
        float[] target = factor == 1
                ? FogShading.fogOpacity(revealed, cols, rows, radius)
                : FogShading.downsampledOpacity(revealed, cols, rows, factor);
        boolean fade = fadeAllowed && fogShown != null && fogTarget != null
                && fogShown.length == target.length && fogTarget.length == target.length;
        if (fade) {
            FogShading.retarget(fogShown, fogTarget, target, fogFrom, fogProgress);
            fogTarget = target;
            // Keep the clock of a running fade, otherwise a target that changes every frame never advances.
            if (!fogAnimating) {
                fogLastAdvanceNanos = System.nanoTime();
            }
            fogAnimating = true;
            fogActiveFirst = 0;
            fogActiveEnd = target.length;
        } else {
            fogTarget = target;
            fogShown = target.clone();
            fogFrom = target.clone();
            fogProgress = new float[target.length];
            Arrays.fill(fogProgress, 1f);
            fogAnimating = false;
            uploadFogRows(imgCols, 0, imgRows - 1);
        }
        return fade;
    }

    /**
     * Moves the shown fog towards the target by the time elapsed since the last call (idempotent within a frame).
     * Reveal and hide use their own fade times (fog.revealSeconds / fog.hideSeconds); changes caused by lights use
     * fog.lightFadeSeconds so moving lights do not trail behind.
     */
    void advanceFog(int cols) {
        if (fogShown == null || fogTarget == null || !fogAnimating) {
            return;
        }
        long now = System.nanoTime();
        double seconds = Math.min(Tuning.FOG_FADE_MAX_STEP.get(), (now - fogLastAdvanceNanos) / 1_000_000_000.0);
        if (seconds <= 0) {
            return;
        }
        fogLastAdvanceNanos = now;
        double revealSeconds = fogLightFade ? Tuning.FOG_LIGHT_FADE_SECONDS.get() : Tuning.FOG_REVEAL_SECONDS.get();
        double hideSeconds = fogLightFade ? Tuning.FOG_LIGHT_FADE_SECONDS.get() : Tuning.FOG_HIDE_SECONDS.get();
        boolean smooth = "smooth".equals(Tuning.FOG_FADE_EASING.get());
        int[] changed = FogShading.advance(fogShown, fogTarget, fogFrom, fogProgress,
                (float) (seconds / revealSeconds), (float) (seconds / hideSeconds), smooth, fogActiveFirst, fogActiveEnd);
        if (changed == null) {
            fogAnimating = false;
            return;
        }
        uploadFogRows(cols, changed[0] / cols, changed[1] / cols);
        fogAnimating = !FogShading.reached(fogShown, fogTarget, fogActiveFirst, fogActiveEnd);
    }

    /** Updates target, fade state and pixels only around the cells that changed since the last frame. */
    void updateFogRegion(BitSet revealed, int cols, int rows, int radius, boolean fadeAllowed) {
        BitSet diff = (BitSet) fogPrevRevealed.clone();
        diff.xor(revealed);
        int tileSize = 64;
        int tileCols = (cols + tileSize - 1) / tileSize;
        BitSet tiles = FogShading.dirtyTiles(diff, cols, rows, radius, tileSize);
        if (tiles.isEmpty()) {
            return;
        }
        boolean startedFade = false;
        boolean immediate = false;
        int firstRow = rows;
        int lastRow = -1;
        int minTileCol = tileCols, maxTileCol = -1, minTileRow = rows, maxTileRow = -1;
        for (int tile = tiles.nextSetBit(0); tile >= 0; tile = tiles.nextSetBit(tile + 1)) {
            minTileCol = Math.min(minTileCol, tile % tileCols);
            maxTileCol = Math.max(maxTileCol, tile % tileCols);
            minTileRow = Math.min(minTileRow, tile / tileCols);
            maxTileRow = Math.max(maxTileRow, tile / tileCols);
        }
        int rectangleTiles = (maxTileCol - minTileCol + 1) * (maxTileRow - minTileRow + 1);
        boolean dense = tiles.cardinality() * 4L >= rectangleTiles * 3L;
        for (int tile = tiles.nextSetBit(0); tile >= 0; tile = tiles.nextSetBit(tile + 1)) {
            int c0 = (dense ? minTileCol : tile % tileCols) * tileSize;
            int r0 = (dense ? minTileRow : tile / tileCols) * tileSize;
            int c1 = Math.min(cols - 1, (dense ? maxTileCol + 1 : tile % tileCols + 1) * tileSize - 1);
            int r1 = Math.min(rows - 1, (dense ? maxTileRow + 1 : tile / tileCols + 1) * tileSize - 1);
            float[] values = FogShading.fogOpacityRegion(revealed, cols, rows, radius, c0, r0, c1, r1);
            int w = c1 - c0 + 1;
            for (int r = r0; r <= r1; r++) {
                int base = r * cols;
                for (int c = c0; c <= c1; c++) {
                    int i = base + c;
                    float nv = values[(r - r0) * w + (c - c0)];
                    if (nv == fogTarget[i]) {
                        continue;
                    }
                    firstRow = Math.min(firstRow, r);
                    lastRow = Math.max(lastRow, r);
                    fogTarget[i] = nv;
                    if (fadeAllowed) {
                        fogFrom[i] = fogShown[i];
                        fogProgress[i] = 0f;
                        startedFade = true;
                    } else {
                        fogShown[i] = nv;
                        fogFrom[i] = nv;
                        fogProgress[i] = 1f;
                        immediate = true;
                    }
                }
            }
            if (dense) break;
        }
        if (immediate) {
            uploadFogRows(cols, firstRow, lastRow);
        }
        if (startedFade) {
            // Keep the clock of a running fade, otherwise a target that changes every frame never advances.
            if (!fogAnimating) {
                fogLastAdvanceNanos = System.nanoTime();
                fogActiveFirst = firstRow * cols;
                fogActiveEnd = (lastRow + 1) * cols;
            } else {
                fogActiveFirst = Math.min(fogActiveFirst, firstRow * cols);
                fogActiveEnd = Math.max(fogActiveEnd, (lastRow + 1) * cols);
            }
            fogAnimating = true;
        }
    }

    void uploadFogRows(int cols, int firstRow, int lastRow) {
        int count = (lastRow - firstRow + 1) * cols;
        if (fogPixels == null || fogPixels.length < count) {
            fogPixels = new int[count];
        }
        int base = firstRow * cols;
        for (int i = 0; i < count; i++) {
            fogPixels[i] = FogShading.pixel(fogShown[base + i]);
        }
        fogImage.getPixelWriter().setPixels(0, firstRow, cols, lastRow - firstRow + 1,
                PixelFormat.getIntArgbInstance(), fogPixels, 0, cols);
        fogImageGeneration++;
    }

    record FogLayerKey(boolean enabled, long maskVersion, long imageGeneration,
                       double width, double height, double cameraX, double cameraY,
                       double zoom, double opacity, int downsample, int softness,
                       boolean playerMode) {
    }

    static final class FogLayerCache {
        Canvas canvas;
        DmProject project;
        FogMask mask;
        FogLayerKey key;
        boolean valid;
        long redraws;

        private boolean matches(DmProject candidateProject, FogMask candidateMask, FogLayerKey candidateKey) {
            return valid && project == candidateProject && mask == candidateMask && key.equals(candidateKey);
        }

        private void update(DmProject candidateProject, FogMask candidateMask, FogLayerKey candidateKey) {
            project = candidateProject;
            mask = candidateMask;
            key = candidateKey;
            valid = true;
            redraws++;
        }
    }
}
