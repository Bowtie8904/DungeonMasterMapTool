package dmmt.render;

import dmmt.service.Tuning;

/**
 * The user's render preferences that every map view shares: animation rate and switches, fog edge and fade, and the
 * player view's text rotation. A {@link CanvasMapRenderer} reads them from the instance it was built with; the application
 * changes the shared instance through the renderer's static setters.
 */
public final class RenderSettings {
    private static final RenderSettings SHARED = new RenderSettings();

    /** Frame rate of light flicker; the flicker clock advances in steps of 1/fps so it never runs faster than this. */
    private volatile int animationFps = 30;
    /** Global switch for moving effect textures and weather (ui.effectAnimations). */
    private volatile boolean effectAnimationsEnabled = true;
    /** Global light flicker switch (ui.lightFlicker); independent of the per-map effect animations toggle. */
    private volatile boolean lightFlickerEnabled = true;
    /** Width of the soft fog edge in grid tiles (0 = hard edge); applies to every project. */
    private volatile double fogSoftness = CanvasMapRenderer.DEFAULT_FOG_SOFTNESS;
    /** Whether fog fades when it is revealed or hidden; applies to every project. */
    private volatile boolean fogFadeEnabled = true;
    /** Rotation of all text boxes on the player view in 90-degree clockwise steps; the DM view is never rotated. */
    private volatile int textQuarterTurns;

    /** The settings the application's renderers share. */
    public static RenderSettings shared() {
        return SHARED;
    }

    public int animationFps() {
        return animationFps;
    }

    public void setAnimationFps(int fps) {
        animationFps = Math.max(1, fps);
    }

    public boolean effectAnimationsEnabled() {
        return effectAnimationsEnabled;
    }

    public void setEffectAnimationsEnabled(boolean enabled) {
        effectAnimationsEnabled = enabled;
    }

    public boolean lightFlickerEnabled() {
        return lightFlickerEnabled;
    }

    public void setLightFlickerEnabled(boolean enabled) {
        lightFlickerEnabled = enabled;
    }

    /** Light flicker only runs when the global light flicker toggle is on and performance mode is off. */
    public boolean flickerOn() {
        return lightFlickerEnabled && !PerformanceMode.isEnabled();
    }

    public double fogSoftness() {
        return fogSoftness;
    }

    /** Sets the soft fog edge, clamped to [0, setting fog.softness.max]. */
    public void setFogSoftness(double tiles) {
        fogSoftness = Math.max(0, Math.min(Tuning.FOG_SOFTNESS_MAX.get(), tiles));
    }

    public boolean fogFadeEnabled() {
        return fogFadeEnabled;
    }

    public void setFogFadeEnabled(boolean enabled) {
        fogFadeEnabled = enabled;
    }

    public int textQuarterTurns() {
        return textQuarterTurns;
    }

    public void setTextQuarterTurns(int quarterTurns) {
        textQuarterTurns = TextBoxGeometry.normalize(quarterTurns);
    }
}
