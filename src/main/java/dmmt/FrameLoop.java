package dmmt;

import dmmt.model.DmProject;
import dmmt.render.CanvasMapRenderer;
import dmmt.render.FrameProfiler;
import dmmt.render.OverlayTextures;
import dmmt.render.PerformanceMode;
import dmmt.render.WeatherType;
import dmmt.service.Tuning;
import javafx.animation.AnimationTimer;
import javafx.scene.input.DragEvent;
import javafx.scene.input.InputEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;

/**
 * The render loop of the DM and player views. Frame rates are configurable: the target rate while the DM interacts,
 * the animation rate while lights flicker or effects move, and the idle rate otherwise; performance mode lowers them.
 * Also records user input, which keeps the loop at the target rate for a moment.
 * <p>Runs on the JavaFX application thread; the frame rates are read by the player renderer as well.
 */
final class FrameLoop {
    private static final int DEFAULT_FPS_TARGET = 60;
    private static final int DEFAULT_FPS_ANIMATION = 30;
    private static final int DEFAULT_FPS_IDLE = 10;
    private final DungeonMasterMapToolApplication app;
    volatile int targetFps = DEFAULT_FPS_TARGET;
    volatile int animationFps = DEFAULT_FPS_ANIMATION;
    volatile int idleFps = DEFAULT_FPS_IDLE;
    private long lastFrameNanos;

    FrameLoop(DungeonMasterMapToolApplication app) {
        this.app = app;
    }

    /** Reads the frame rates from the settings. */
    void loadFrameRates() {
        targetFps = clampFps(app.preferences.getInt(DungeonMasterMapToolApplication.PREF_FPS_TARGET, DEFAULT_FPS_TARGET));
        animationFps = clampFps(app.preferences.getInt(DungeonMasterMapToolApplication.PREF_FPS_ANIMATION, DEFAULT_FPS_ANIMATION));
        CanvasMapRenderer.setAnimationFps(animationFps);
        idleFps = clampFps(app.preferences.getInt(DungeonMasterMapToolApplication.PREF_FPS_IDLE, DEFAULT_FPS_IDLE));
    }

    /** Starts rendering both views on every pulse that the frame rate allows. */
    void start() {
        AnimationTimer timer = new AnimationTimer() {
            @Override
            public void handle(long now) {
                boolean viewportScrolling = app.playerViewport.playerViewportScrollVelocity().magnitude() > 0;
                if (!viewportScrolling) {
                    app.playerViewport.viewportScrollNanos = 0;
                }
                // Frame rates are configurable: target while interacting, animation for moving effects, idle otherwise.
                boolean fogFading = app.renderer.isFogAnimating() || app.playerWindow.playerRenderer.isFogAnimating();
                int fps = renderFps(now, fogFading, viewportScrolling);
                // 10% slack so vsync jitter does not push a frame to the next tick.
                long minInterval = (long) (900_000_000L / fps);
                if (now - lastFrameNanos < minInterval) {
                    if (app.dmHoverPending) {
                        app.mapView.renderPointerOverlay();
                    }
                    return;
                }
                lastFrameNanos = now;
                long frameStart = System.nanoTime();
                long section = FrameProfiler.start();
                app.updateWorkspaceLighting();
                app.playerWindow.applyPlayerScale();
                app.playerViewport.updatePlayerViewportDrag(now);
                app.remoteWorkspace.remoteFrameBoundary();
                if (app.playerWindow.frozenPlayerProject != null) {
                    app.playerWindow.playerLightingEngine.update(app.playerWindow.frozenPlayerProject);
                }
                FrameProfiler.lap("light engine", section);
                app.renderDm();
                FrameProfiler.measure("player overhead", () -> app.playerWindow.renderPlayer());
                app.diagnostics.recordFrame(System.nanoTime() - frameStart, now, fps);
            }
        };
        timer.start();
    }

    int renderFps(long now, boolean fogFading, boolean viewportScrolling) {
        boolean animated = hasAnimation(app.state.getProject())
                || (app.playerWindow.frozenPlayerProject != null && hasAnimation(app.playerWindow.frozenPlayerProject));
        boolean recentInput = now - app.lastInputNanos < Tuning.RECENT_INPUT_MS.get() * 1_000_000L
                || app.playerWindow.laserActive || app.pointer.laserToolActive || !app.playerWindow.laserTrail.isEmpty() || !app.playerWindow.remoteLaserTrail.isEmpty()
                || fogFading || app.editorHistory.feedback().active(now) || viewportScrolling;
        return PerformanceMode.isEnabled()
                ? recentInput ? Math.min(PerformanceMode.interactionFps(), targetFps)
                : animated ? PerformanceMode.textureAnimationFps() : Math.min(PerformanceMode.idleFps(), idleFps)
                : recentInput ? targetFps : animated ? Math.min(animationFps, targetFps) : idleFps;
    }

    void recordInteractionInput(InputEvent event) {
        boolean editInput = event instanceof MouseEvent mouse
                && (mouse.getButton() == MouseButton.PRIMARY || mouse.isPrimaryButtonDown())
                || event instanceof KeyEvent key
                && key.getEventType() == KeyEvent.KEY_PRESSED && key.getCode() != KeyCode.ESCAPE
                || event instanceof DragEvent;
        if (app.remoteWorkspace.remoteWorkspaceReplica != null && !app.remoteWorkspace.remoteEditsReady() && editInput) {
            if (!RemoteWorkspaceCoordinator.isRemoteLifecycleControl(event.getTarget())) {
                if (event instanceof MouseEvent mouse
                        && mouse.getEventType() == MouseEvent.MOUSE_PRESSED
                        || event instanceof KeyEvent key
                        && key.getEventType() == KeyEvent.KEY_PRESSED) {
                    app.status("Remote editing is paused: " + app.remoteWorkspace.remoteWorkspaceReplica.status());
                }
                event.consume();
                return;
            }
        }
        if (event instanceof MouseEvent mouse
                && !mouse.isPrimaryButtonDown() && !mouse.isSecondaryButtonDown() && !mouse.isMiddleButtonDown()
                && (mouse.getEventType() == MouseEvent.MOUSE_MOVED
                || mouse.getEventType() == MouseEvent.MOUSE_ENTERED
                || mouse.getEventType() == MouseEvent.MOUSE_EXITED
                || mouse.getEventType() == MouseEvent.MOUSE_ENTERED_TARGET
                || mouse.getEventType() == MouseEvent.MOUSE_EXITED_TARGET)) {
            return;
        }
        app.lastInputNanos = System.nanoTime();
    }

    /** True when the map has flickering lights or moving effect textures and animations are enabled. */
    private static boolean hasAnimation(DmProject candidate) {
        boolean animated = CanvasMapRenderer.effectAnimationsOn();
        boolean flicker = CanvasMapRenderer.flickerOn(candidate);
        if (animated && candidate.getWeather() != null && WeatherType.from(candidate.getWeather().getType()) != WeatherType.NONE) {
            return true;
        }
        return candidate.getOverlays().stream().anyMatch(o -> animated && OverlayTextures.isMoving(o.getTexture())
                || flicker && o.isEmitsLight() && OverlayTextures.lightFlicker(o.getTexture()) > 0)
                || flicker && candidate.effectiveLights().stream().anyMatch(l -> l.isEnabled()
                && l.getFlicker() != null && l.getFlicker().isEnabled() && l.getFlicker().getStrength() > 0);
    }

    static int clampFps(int fps) {
        return Math.max(1, Math.min(Tuning.MAX_FPS.get(), fps));
    }
}
