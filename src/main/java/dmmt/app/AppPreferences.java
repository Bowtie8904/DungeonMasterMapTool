package dmmt.app;

import dmmt.model.DmProject;
import dmmt.render.CanvasMapRenderer;
import dmmt.service.AppSettings;
import dmmt.service.FogService;

/**
 * The values the desktop application remembers between runs: the player screen and its calibration, frame rates,
 * fog look, panels and last choices, auto-save and text defaults. Each value is defined once here with its
 * settings-file key, type and the value used while the file has none; callers read and write them only through
 * {@link #get} and {@link #set}.
 * <p>{@link AppSettings} stores the values. The keys, their sections and comments in the settings file are defined
 * there and must not change: users keep their {@code dmmt-settings.ini} across versions. Configurable behaviour with
 * ranges and descriptions lives in {@link dmmt.service.Tuning} instead.
 */
public final class AppPreferences {
    /** One remembered value: its settings-file key and the value used while the file has none. */
    public static final class Pref<T> {
        private final String key;
        private final T fallback;
        private final Reader<T> reader;
        private final Writer<T> writer;

        private Pref(String key, T fallback, Reader<T> reader, Writer<T> writer) {
            this.key = key;
            this.fallback = fallback;
            this.reader = reader;
            this.writer = writer;
        }

        public String key() {
            return key;
        }

        public T fallback() {
            return fallback;
        }
    }

    private interface Reader<T> {
        T read(AppSettings settings, String key, T fallback);
    }

    private interface Writer<T> {
        void write(AppSettings settings, String key, T value);
    }

    public static final Pref<Integer> PLAYER_SCREEN_INDEX = integer("player.screenIndex", 0);
    public static final Pref<Double> TILE_INCHES = decimal("player.tileInches", 1.0);
    public static final Pref<Boolean> PLAYER_SHOW_GRID = flag("player.showGrid", false);

    public static final Pref<Integer> TARGET_FPS = integer("render.targetFps", 60);
    public static final Pref<Integer> ANIMATION_FPS = integer("render.animationFps", 30);
    public static final Pref<Integer> IDLE_FPS = integer("render.idleFps", 10);

    public static final Pref<Integer> FOG_CELLS_PER_GRID = integer("fog.cellsPerGrid", FogService.DEFAULT_CELLS_PER_GRID);
    public static final Pref<Double> FOG_SOFTNESS = decimal("fog.softness", CanvasMapRenderer.DEFAULT_FOG_SOFTNESS);
    public static final Pref<Boolean> FOG_FADE = flag("fog.fadeAnimation", true);
    public static final Pref<Boolean> LIGHT_FLICKER = flag("ui.lightFlicker", true);
    public static final Pref<Boolean> EFFECT_ANIMATIONS = flag("ui.effectAnimations", true);

    public static final Pref<Boolean> SIDEBAR_VISIBLE = flag("ui.sidebarVisible", true);
    public static final Pref<Boolean> PERFORMANCE_MODE = flag("ui.performanceMode", false);
    /** The library tab last shown: {@code maps} or {@code tokens}. */
    public static final Pref<String> LIBRARY_LAST_TAB = text("ui.library.lastTab", "maps");
    public static final Pref<Boolean> PARTY_PINNED = flag("ui.party.pinned", false);
    public static final Pref<Boolean> PARTY_SHOW_DISABLED = flag("ui.party.showDisabled", false);
    /** The folder of the last image or map import; null before the first import. */
    public static final Pref<String> LAST_IMPORT_DIRECTORY = text("import.lastDirectory", null);

    public static final Pref<String> ONLINE_LAST_CAMPAIGN = text("online.lastCampaign", "");
    public static final Pref<Boolean> ONLINE_RESTORE_LAST_CAMPAIGN = flag("online.restoreLastCampaign", true);

    public static final Pref<Boolean> AUTOSAVE_ENABLED = flag("autosave.enabled", true);
    public static final Pref<Integer> AUTOSAVE_MINUTES = integer("autosave.minutes", 2);

    public static final Pref<Integer> TEXT_FONT_SIZE = integer("text.fontSize", DmProject.DEFAULT_TEXT_SIZE);
    public static final Pref<String> TEXT_COLOR = text("text.textColor", DmProject.DEFAULT_TEXT_COLOR);
    public static final Pref<String> TEXT_BACKGROUND = text("text.backgroundColor", DmProject.DEFAULT_TEXT_BACKGROUND);
    public static final Pref<String> TEXT_BORDER = text("text.borderColor", DmProject.TRANSPARENT);
    /** The rotation of text on the player screen in degrees, a multiple of 90. */
    public static final Pref<Integer> TEXT_ROTATION = integer("text.rotation", 0);

    /** The measured diagonal in inches of the monitor with the given index; 0 while it was never calibrated. */
    public static Pref<Double> screenDiagonalInches(int screenIndex) {
        return decimal("player.screenDiagonalInches." + screenIndex, 0.0);
    }

    private final AppSettings settings;

    public AppPreferences(AppSettings settings) {
        this.settings = settings;
    }

    public <T> T get(Pref<T> pref) {
        return pref.reader.read(settings, pref.key, pref.fallback);
    }

    public <T> void set(Pref<T> pref, T value) {
        pref.writer.write(settings, pref.key, value);
    }

    private static Pref<Integer> integer(String key, int fallback) {
        return new Pref<>(key, fallback, AppSettings::getInt, AppSettings::putInt);
    }

    private static Pref<Double> decimal(String key, double fallback) {
        return new Pref<>(key, fallback, AppSettings::getDouble, AppSettings::putDouble);
    }

    private static Pref<Boolean> flag(String key, boolean fallback) {
        return new Pref<>(key, fallback, AppSettings::getBoolean, AppSettings::putBoolean);
    }

    private static Pref<String> text(String key, String fallback) {
        return new Pref<>(key, fallback, AppSettings::get, AppSettings::put);
    }
}
