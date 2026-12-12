package dmmt.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Behaviour and look values that a DM may want to change (zoom limits, pick tolerances, fog fade times, light
 * presets, cache sizes, ...). Each value is defined exactly once here with its settings-file key, built-in default,
 * allowed range and a short comment; {@code AppSettings} writes them to the settings file and loads them back through
 * {@link #apply(Function)}. Code reads the current value with {@code Tuning.NAME.get()}.
 * <p>
 * Numbers outside their range are clamped; values that cannot be parsed fall back to the default.
 * Every key is explained in {@code docs/SETTINGS.md}.
 */
public final class Tuning {
    private Tuning() {
    }

    // Section titles of the settings file; titles that match an existing AppSettings section are merged into it.
    public static final String WINDOW = "Window and panels";
    public static final String PLAYER = "Player screen";
    public static final String DM_VIEW = "DM view navigation";
    public static final String INPUT = "Mouse and selection";
    public static final String PING = "Ping and laser pointer";
    public static final String EDITING = "Editing, brush and effects";
    public static final String TEXT = "Text defaults";
    public static final String FOG = "Fog and lighting";
    public static final String LIGHTS = "Lights";
    public static final String TIME_OF_DAY = "Time of day";
    public static final String WEATHER = "Weather";
    public static final String AUDIO = "Audio";
    public static final String FRAME_RATES = "Frame rates";
    public static final String PERFORMANCE_MODE = "Performance mode";
    public static final String AUTOSAVE = "Auto-save";
    public static final String IMPORT = "Import";
    public static final String STORAGE = "Storage and caches";
    public static final String UI = "User interface";
    public static final String LOCAL_API = "Local control API";
    public static final String ONLINE = "Online play";

    private static final Pattern HEX_COLOR = Pattern.compile("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?");
    private static final List<Setting<?>> ALL = new ArrayList<>();

    /** A named choice of a list setting, e.g. {@code Candle=#FFD9A0}. */
    public record Choice<V>(String name, V value) {
    }

    /** How a setting is edited in the settings window. */
    public enum Kind { INTEGER, DECIMAL, BOOLEAN, COLOR, CHOICE, TEXT, LIST }

    /** One configurable value. */
    public static final class Setting<T> {
        private final String key;
        private final String section;
        private final String comment;
        private final String defaultText;
        private final boolean restart;
        private final Function<String, T> parser;
        private final T defaultValue;
        private volatile T value;
        private Kind kind = Kind.TEXT;
        private double min = Double.NaN;
        private double max = Double.NaN;
        private List<String> options = List.of();
        private boolean allowsEmpty;

        private Setting(String section, String key, String defaultText, boolean restart, String comment,
                        Function<String, T> parser) {
            this.section = section;
            this.key = key;
            this.defaultText = defaultText;
            this.restart = restart;
            this.comment = comment;
            this.parser = parser;
            this.defaultValue = parser.apply(defaultText);
            this.value = defaultValue;
            ALL.add(this);
        }

        public T get() {
            return value;
        }

        private Setting<T> allowEmpty() {
            allowsEmpty = true;
            return this;
        }

        public boolean allowsEmpty() {
            return allowsEmpty;
        }

        private Setting<T> meta(Kind kind, double min, double max, String... options) {
            this.kind = kind;
            this.min = min;
            this.max = max;
            this.options = List.of(options);
            return this;
        }

        public Kind kind() {
            return kind;
        }

        /** Lowest allowed number, NaN if the setting is not a number. */
        public double min() {
            return min;
        }

        /** Highest allowed number, NaN if the setting is not a number. */
        public double max() {
            return max;
        }

        /** The allowed values of a {@link Kind#CHOICE} setting. */
        public List<String> options() {
            return options;
        }

        /** True if {@code raw} can be parsed into a value of this setting. */
        public boolean isValid(String raw) {
            try {
                return raw != null && parser.apply(raw.trim()) != null;
            } catch (RuntimeException e) {
                return false;
            }
        }

        public T defaultValue() {
            return defaultValue;
        }

        public String key() {
            return key;
        }

        public String section() {
            return section;
        }

        public String defaultText() {
            return defaultText;
        }

        /** True if the value is only read when the application starts (controls, windows, timers). */
        public boolean requiresRestart() {
            return restart;
        }

        /** Comment written above the entry in the settings file. */
        public String comment() {
            return restart ? comment + " Restart required." : comment;
        }

        void load(String raw) {
            if (raw == null || (raw.isBlank() && !allowsEmpty)) {
                value = defaultValue;
                return;
            }
            try {
                T parsed = parser.apply(raw.trim());
                value = parsed == null ? defaultValue : parsed;
            } catch (RuntimeException e) {
                value = defaultValue;
            }
        }
    }

    // ---- factories ----

    private static Setting<Integer> integer(String section, String key, int def, int min, int max, boolean restart, String comment) {
        return new Setting<>(section, key, String.valueOf(def), restart, comment + " (" + min + " to " + max + ")",
                text -> (int) Math.max(min, Math.min(max, Math.round(Double.parseDouble(text))))).meta(Kind.INTEGER, min, max);
    }

    private static Setting<Double> decimal(String section, String key, double def, double min, double max, boolean restart, String comment) {
        return new Setting<>(section, key, num(def), restart, comment + " (" + num(min) + " to " + num(max) + ")",
                text -> {
                    double v = Double.parseDouble(text.replace(',', '.'));
                    if (!Double.isFinite(v)) {
                        throw new IllegalArgumentException(text);
                    }
                    return Math.max(min, Math.min(max, v));
                }).meta(Kind.DECIMAL, min, max);
    }

    private static Setting<Boolean> bool(String section, String key, boolean def, boolean restart, String comment) {
        return new Setting<>(section, key, String.valueOf(def), restart, comment + " (true/false)", text -> {
            if ("true".equalsIgnoreCase(text)) {
                return true;
            }
            if ("false".equalsIgnoreCase(text)) {
                return false;
            }
            throw new IllegalArgumentException(text);
        }).meta(Kind.BOOLEAN, Double.NaN, Double.NaN);
    }

    private static Setting<String> color(String section, String key, String def, boolean restart, String comment) {
        return new Setting<>(section, key, def, restart, comment + " (#RRGGBB)", Tuning::parseColor)
                .meta(Kind.COLOR, Double.NaN, Double.NaN);
    }

    private static Setting<String> choice(String section, String key, String def, boolean restart, String comment, String... options) {
        return new Setting<>(section, key, def, restart, comment + " (" + String.join(" or ", options) + ")", text -> {
            for (String option : options) {
                if (option.equalsIgnoreCase(text)) {
                    return option;
                }
            }
            throw new IllegalArgumentException(text);
        }).meta(Kind.CHOICE, Double.NaN, Double.NaN, options);
    }

    private static Setting<String> text(String section, String key, String def, boolean restart, String comment) {
        return new Setting<>(section, key, def, restart, comment, text -> text)
                .meta(Kind.TEXT, Double.NaN, Double.NaN);
    }

    private static Setting<List<Double>> numbers(String section, String key, String def, double min, double max, boolean restart, String comment) {
        return new Setting<>(section, key, def, restart, comment + " Comma separated, each " + num(min) + " to " + num(max) + ".", text -> {
            List<Double> values = new ArrayList<>();
            for (String part : text.split(",")) {
                if (!part.isBlank()) {
                    values.add(Math.max(min, Math.min(max, Double.parseDouble(part.trim()))));
                }
            }
            if (values.isEmpty()) {
                throw new IllegalArgumentException(text);
            }
            return Collections.unmodifiableList(values);
        }).meta(Kind.LIST, Double.NaN, Double.NaN);
    }

    static String parseColor(String text) {
        String trimmed = text.trim();
        if (!HEX_COLOR.matcher(trimmed).matches()) {
            throw new IllegalArgumentException(text);
        }
        return trimmed.toUpperCase(Locale.ROOT);
    }

    static String num(double value) {
        return value == Math.rint(value) && Math.abs(value) < 1e9 ? String.valueOf((long) value) : String.valueOf(value);
    }

    // ---- Window ----

    public static final Setting<Boolean> API_ENABLED = bool(LOCAL_API, "api.enabled", false, false,
            "Enable the LAN-accessible HTTP API for external control devices and local automation.");
    public static final Setting<Integer> API_PORT = integer(LOCAL_API, "api.port", 7071, 1024, 65535, false,
            "TCP port of the local control API, bound to all IPv4 interfaces.");
    public static final Setting<String> API_COPY_ADDRESS = choice(LOCAL_API, "api.copyAddress", "network", false,
            "Address used in copied API URLs: network uses the LAN IP; local uses 127.0.0.1. Does not restrict network access.",
            "network", "local");
    public static final Setting<Boolean> API_SHOW_URL_OPTIONS = bool(LOCAL_API, "api.showUrlOptions", false, false,
            "Show API and key-image URL copy options in right-click menus.");

    public static final Setting<Integer> ONLINE_PORT = integer(ONLINE, "online.port", 7080, 1024, 65535, false,
            "TCP port of the Online Play web server for players' browsers (only listening while an online session runs).");
    public static final Setting<String> ONLINE_SESSION_NAME = text(ONLINE, "online.sessionName", "Game night", false,
            "Session name shown on the Online Play login page.");
    public static final Setting<Integer> ONLINE_MAX_PLAYERS = integer(ONLINE, "online.maxPlayers", 8, 1, 64, false,
            "Maximum number of players connected at the same time.");
    public static final Setting<Boolean> ONLINE_AUDIO_STREAMING = bool(ONLINE, "online.audioStreaming", true, false,
            "Let players' browsers play the DM's music and sound effects during an online session (the DM can toggle it per session).");
    public static final Setting<Boolean> ONLINE_DICE_DM_VIEW = bool(ONLINE, "online.dice.showOnDmView", true, false,
            "Show the players' physical dice rolling over the DM view (secret dice with their numbers and a gold ring).");
    public static final Setting<Boolean> ONLINE_DICE_PLAYER_SCREEN = bool(ONLINE, "online.dice.showOnPlayerScreen", true, false,
            "Show the physical dice rolling over the player screen (secret dice show ?).");
    public static final Setting<Boolean> ONLINE_DICE_SIMULATE = bool(ONLINE, "online.dice.simulateInDmApp", true, false,
            "Simulate the physical dice in the DM app (uses CPU while dice roll; DM rolls are thrown without players). "
            + "Off: a player's browser streams its dice to the DM app, and DM rolls are thrown only while a player is connected.");
    public static final Setting<Double> ONLINE_DICE_VOLUME = decimal(ONLINE, "online.dice.volume", 0.6, 0, 1, false,
            "Volume of the dice sounds on the DM's computer, independent of the music and sound effects (0 = silent).");
    public static final Setting<Boolean> ONLINE_AUTO_PULL_PLAYERS = bool(ONLINE, "online.autoPullPlayers", false, false,
            "Automatically move online players to the DM's map and level when the DM switches; otherwise wait for Pull players.");
    public static final Setting<Boolean> ONLINE_CHARACTER_LIGHT_CONTROLS = bool(ONLINE, "online.characterLightControls", true, false,
            "Show character light editing in token right-click menus. Hiding the menu does not disable equipped lights or API access.");
    public static final Setting<String> ONLINE_CAMPAIGNS_DIR = text(ONLINE, "online.campaignsDirectory", "", false,
            "Folder holding the Online Play campaigns. Empty uses a dmmap-campaigns folder beside the settings file.");
    public static final Setting<String> ONLINE_DAGGERHEART_DIR = text(ONLINE, "online.daggerheartDirectory", "", false,
            "Folder with the Daggerheart compendium JSON files served to players. Empty uses a dmmap-daggerheart folder beside the settings file.");
    public static final Setting<String> ONLINE_PAUSE_KEY = text(ONLINE, "online.pauseKey", "SPACE", false,
            "Key that pauses and resumes a running online session (JavaFX KeyCode name such as SPACE or F9; empty disables). Ignored while typing.");
    public static final Setting<Integer> ONLINE_MAX_IMAGE_EDGE = integer(ONLINE, "online.maxImageEdge", 4096, 512, 16384, false,
            "Longest edge in pixels of map images served to browsers; larger images are downscaled.");
    public static final Setting<Integer> ONLINE_MAX_MESSAGE_BYTES = integer(ONLINE, "online.maxMessageBytes", 65536, 1024, 4194304, false,
            "Maximum size of one WebSocket message from a browser.");
    public static final Setting<Integer> ONLINE_CHANGE_LOG_SIZE = integer(ONLINE, "online.changeLogSize", 200, 10, 5000, false,
            "Number of recent state changes kept so reconnecting browsers can catch up without a full snapshot.");
    public static final Setting<Integer> ONLINE_MAX_DICE = integer(ONLINE, "online.maxDice", 100, 1, 1000, false,
            "Maximum number of dice in one roll.");
    public static final Setting<Integer> ONLINE_LOGIN_MAX_FAILURES = integer(ONLINE, "online.loginMaxFailures", 5, 1, 100, false,
            "Failed logins per address or player before a temporary lockout.");
    public static final Setting<Integer> ONLINE_LOGIN_LOCKOUT_SECONDS = integer(ONLINE, "online.loginLockoutSeconds", 60, 5, 3600, false,
            "Duration of the login lockout in seconds.");

    public static final Setting<Integer> DM_WINDOW_WIDTH = integer(WINDOW, "window.dmWidth", 1500, 400, 10000, true,
            "Initial width of the main (DM) window in pixels.");
    public static final Setting<Integer> DM_WINDOW_HEIGHT = integer(WINDOW, "window.dmHeight", 920, 300, 10000, true,
            "Initial height of the main (DM) window in pixels.");

    // ---- Player screen ----

    public static final Setting<Boolean> PLAYER_VIEWPORT_EDGE_SCROLL = bool(PLAYER, "player.viewportEdgeScroll.enabled", true, false,
            "Automatically pan the DM view near map edges while dragging the player viewport title bar.");
    public static final Setting<Double> PLAYER_VIEWPORT_EDGE_ZONE = decimal(PLAYER, "player.viewportEdgeScroll.zonePx", 40, 1, 300, false,
            "Width of the player viewport drag edge zone in logical pixels.");
    public static final Setting<Double> PLAYER_VIEWPORT_EDGE_SPEED = decimal(PLAYER, "player.viewportEdgeScroll.maxSpeedPxPerSecond", 600, 1, 3000, false,
            "Maximum DM pan speed during a player viewport drag in logical pixels per second (also caps diagonal speed).");
    public static final Setting<Double> PLAYER_ZOOM_MIN_STEP = decimal(PLAYER, "player.zoom.minStep", -2, -6, 0, true,
            "Lowest value of the player zoom slider as a power of two (-2 = 25 %).");
    public static final Setting<Double> PLAYER_ZOOM_MAX_STEP = decimal(PLAYER, "player.zoom.maxStep", 2, 0, 6, true,
            "Highest value of the player zoom slider as a power of two (2 = 400 %).");
    public static final Setting<Double> PLAYER_ZOOM_WHEEL_FACTOR = decimal(PLAYER, "player.zoom.wheelFactor", 1.1, 1.01, 4, false,
            "Player zoom change per mouse wheel notch with Ctrl held over the DM view.");
    public static final Setting<Double> PLAYER_ZOOM_CURSOR_PULL = decimal(PLAYER, "player.zoom.cursorPull", 0.4, 0, 1, false,
            "How far Ctrl+wheel zoom-in pulls the player view towards the cursor (0 = not at all, 1 = centre on cursor).");
    public static final Setting<Double> PLAYER_ZOOM_MIN = decimal(PLAYER, "player.zoom.min", 0.02, 0.001, 1, false,
            "Absolute lower limit of the calibrated player camera zoom.");
    public static final Setting<Double> PLAYER_ZOOM_MAX = decimal(PLAYER, "player.zoom.max", 48, 1, 1000, false,
            "Absolute upper limit of the calibrated player camera zoom.");
    public static final Setting<Double> PLAYER_TILE_INCHES_MIN = decimal(PLAYER, "player.tileInches.min", 0.25, 0.05, 10, true,
            "Smallest value of the 'Tile size (in)' field.");
    public static final Setting<Double> PLAYER_TILE_INCHES_MAX = decimal(PLAYER, "player.tileInches.max", 3, 0.1, 20, true,
            "Largest value of the 'Tile size (in)' field.");
    public static final Setting<Double> PLAYER_DIAGONAL_MIN = decimal(PLAYER, "player.screenDiagonal.min", 10, 1, 100, true,
            "Smallest value of the 'Screen diagonal (in)' field and of the DPI based estimate.");
    public static final Setting<Double> PLAYER_DIAGONAL_MAX = decimal(PLAYER, "player.screenDiagonal.max", 120, 10, 1000, true,
            "Largest value of the 'Screen diagonal (in)' field and of the DPI based estimate.");
    public static final Setting<Double> PLAYER_DIAGONAL_FALLBACK = decimal(PLAYER, "player.screenDiagonal.fallback", 27, 1, 1000, false,
            "Screen diagonal in inches used when the field has no value.");

    // ---- DM view ----

    public static final Setting<Double> DM_ZOOM_MIN = decimal(DM_VIEW, "dm.zoom.min", 0.03, 0.001, 1, false,
            "Furthest the DM view can zoom out.");
    public static final Setting<Double> DM_ZOOM_MAX = decimal(DM_VIEW, "dm.zoom.max", 6, 1, 100, false,
            "Closest the DM view can zoom in.");
    public static final Setting<Double> DM_ZOOM_WHEEL_FACTOR = decimal(DM_VIEW, "dm.zoom.wheelFactor", 1.1, 1.01, 4, false,
            "DM zoom change per mouse wheel notch (zooming out divides by the same factor).");

    // ---- Mouse and selection ----

    public static final Setting<Double> LIGHT_PICK_RADIUS = decimal(INPUT, "input.lightPickRadiusPx", 24, 1, 200, false,
            "Screen distance in pixels within which a click selects, removes or hovers a light.");
    public static final Setting<Double> LAYER_HANDLE_RADIUS = decimal(INPUT, "input.layerHandleRadiusPx", 16, 1, 200, false,
            "Grab distance in pixels of the resize corner of an image layer.");
    public static final Setting<Double> SHAPE_HANDLE_RADIUS = decimal(INPUT, "input.shapeHandleRadiusPx", 12, 1, 200, false,
            "Grab distance in pixels of the resize handle of an effect shape.");
    public static final Setting<Double> TEXT_HANDLE_RADIUS = decimal(INPUT, "input.textHandleRadiusPx", 9, 1, 200, false,
            "Grab distance in pixels of the eight resize handles of a text box.");
    public static final Setting<Double> WALL_PICK_RADIUS = decimal(INPUT, "input.wallPickRadiusPx", 10, 1, 200, false,
            "Click tolerance in pixels for door/window lines and for erasing walls.");
    public static final Setting<Double> SHAPE_PICK_RADIUS = decimal(INPUT, "input.shapePickRadiusPx", 6, 0, 200, false,
            "Extra click tolerance in pixels around freehand, pen and line effects.");
    public static final Setting<Double> MARQUEE_MIN_DRAG = decimal(INPUT, "input.marqueeMinDragPx", 4, 0, 200, false,
            "Mouse movement in pixels before a drag on empty map becomes a selection box.");
    public static final Setting<Double> RIGHT_CLICK_MAX_MOVE = decimal(INPUT, "input.rightClickMaxMovePx", 5, 0, 200, false,
            "Largest mouse movement in pixels for a right-click to still cancel the tool instead of panning.");
    public static final Setting<Integer> DOOR_DEBOUNCE_MS = integer(INPUT, "input.doorDebounceMs", 60, 0, 2000, false,
            "Repeated clicks on the same door within this many milliseconds are ignored (mouse switch bounce).");
    public static final Setting<Integer> RECENT_INPUT_MS = integer(INPUT, "input.recentInputMs", 1000, 0, 60000, false,
            "Milliseconds after interaction during which the target frame rate is kept before dropping to animation or idle. Ordinary mouse hovering does not restart this interval.");

    // ---- Ping and laser ----

    public static final Setting<Integer> PING_DURATION_MS = integer(PING, "ping.durationMs", 1200, 100, 60000, false,
            "How long a ping animation lasts in milliseconds.");
    public static final Setting<Double> PING_START_RADIUS = decimal(PING, "ping.startRadiusPx", 10, 0, 500, false,
            "Radius of the ping ring in screen pixels when it appears.");
    public static final Setting<Double> PING_GROW = decimal(PING, "ping.growPx", 50, 0, 2000, false,
            "How many pixels the ping ring grows over its lifetime.");
    public static final Setting<String> PING_COLOR = color(PING, "ping.color", "#FFE633", false,
            "Colour of the ping ring and centre dot.");
    public static final Setting<Integer> LASER_TRAIL_MS = integer(PING, "laser.trailMs", 500, 0, 10000, false,
            "How long the laser pointer trail stays visible in milliseconds.");
    public static final Setting<Double> LASER_DM_DOT = decimal(PING, "laser.dmDotPx", 6, 1, 100, false,
            "Radius of the laser dot in the DM view in pixels.");
    public static final Setting<Double> LASER_PLAYER_DOT_INCHES = decimal(PING, "laser.playerDotInches", 0.15, 0, 5, false,
            "Radius of the laser dot on the player screen in physical inches.");
    public static final Setting<Double> LASER_PLAYER_DOT_MIN = decimal(PING, "laser.playerDotMinPx", 6, 1, 200, false,
            "Smallest radius of the laser dot on the player screen in pixels.");
    public static final Setting<String> LASER_COLOR = color(PING, "laser.color", "#FF1A1A", false,
            "Colour of the laser pointer dot and trail.");

    // ---- Editing ----

    public static final Setting<Integer> HISTORY_MAX_STEPS = integer(EDITING, "history.maxSteps", 10, 1, 10000, false,
            "Number of undo steps kept.");
    public static final Setting<Double> BRUSH_DEFAULT = decimal(EDITING, "brush.defaultSizeTiles", 1.5, 0.1, 200, true,
            "Brush size in tiles when the application starts.");
    public static final Setting<Double> BRUSH_MIN = decimal(EDITING, "brush.minTiles", 0.2, 0.05, 10, true,
            "Smallest brush size of the brush slider in tiles.");
    public static final Setting<Double> BRUSH_MAX = decimal(EDITING, "brush.maxTiles", 8, 0.5, 200, true,
            "Largest brush size of the brush slider in tiles.");
    public static final Setting<String> EFFECT_DEFAULT_COLOR = color(EDITING, "effects.defaultColor", "#55AA33", true,
            "Colour of new effect shapes until a texture or colour is picked.");
    public static final Setting<Double> EFFECT_DEFAULT_OPACITY = decimal(EDITING, "effects.defaultOpacity", 0.4, 0.1, 1, true,
            "Opacity of new effect shapes until a texture or opacity is picked.");
    public static final Setting<Double> PEN_WIDTH_CELLS = decimal(EDITING, "effects.penWidthCells", 0.06, 0.005, 2, false,
            "Line width of the Pen tool in grid cells.");
    public static final Setting<Double> HIDDEN_SHAPE_OPACITY = decimal(EDITING, "effects.dmHiddenOpacity", 0.35, 0, 1, false,
            "Opacity factor of effects hidden from players, as drawn in the DM view.");
    public static final Setting<Double> EFFECT_SOFT_RESOLUTION = decimal(EDITING, "effects.softResolution", 0.5, 0.1, 1, false,
            "Resolution of soft effects (fire, smoke, ...) relative to the screen; lower is faster and slightly blurrier.");

    // ---- Text ----

    public static final Setting<Integer> ROOM_LABEL_FONT_SIZE = integer(TEXT, "roomLabel.fontSize", 30, 1, 2000, false,
            "Font size of newly created DM-only room labels.");
    public static final Setting<String> ROOM_LABEL_TEXT_COLOR = color(TEXT, "roomLabel.textColor", "#EEEEEE", false,
            "Text colour of newly created DM-only room labels.");
    public static final Setting<String> ROOM_LABEL_BACKGROUND_COLOR = new Setting<>(TEXT, "roomLabel.backgroundColor",
            "#1E1E1E99", false, "Background colour of newly created room labels, including alpha (#RRGGBB or #RRGGBBAA).",
            Tuning::parseColor).meta(Kind.COLOR, Double.NaN, Double.NaN);
    public static final Setting<String> ROOM_LABEL_BORDER_COLOR = new Setting<>(TEXT, "roomLabel.borderColor",
            "#00000000", false, "Border colour of newly created room labels, including alpha (#RRGGBB or #RRGGBBAA).",
            Tuning::parseColor).meta(Kind.COLOR, Double.NaN, Double.NaN);

    public static final Setting<Double> HIDDEN_TEXT_OPACITY = decimal(TEXT, "text.dmHiddenOpacity", 0.85, 0, 1, false,
            "Opacity of text boxes hidden from players, as drawn in the DM view.");
    public static final Setting<Integer> TEXT_MIN_FONT = integer(TEXT, "text.minFontSize", 6, 1, 100, true,
            "Smallest font size of the font size field.");
    public static final Setting<Integer> TEXT_MAX_FONT = integer(TEXT, "text.maxFontSize", 400, 10, 2000, true,
            "Largest font size of the font size field.");
    public static final Setting<Double> TEXT_AUTO_MAX_CELLS = decimal(TEXT, "text.autoMaxWidthCells", 12, 1, 200, false,
            "Widest an auto-sized text box grows before wrapping, in grid cells.");
    public static final Setting<Double> TEXT_MIN_BOX = decimal(TEXT, "text.minBoxSize", 40, 5, 1000, false,
            "Smallest width and height of a text box in map pixels; also the size of a box created by a plain click.");

    // ---- Fog ----

    public static final Setting<Integer> FOG_ACTOR_SIGHT_TILES = integer(FOG, "fog.actorSightTiles", 40, 1, 100, false,
            "Actor token fog sight range in grid tiles; larger ranges can slow wall-heavy maps.");
    public static final Setting<Double> FOG_WINDOW_SIGHT_TILES = decimal(FOG, "fog.portalSight.windowTiles", 3, 0, 100, false,
            "How far player tokens see through an open window into an enclosed room, in grid tiles from the token; 100 is unlimited. "
                    + "A window's right-click menu can override it.");
    public static final Setting<Double> FOG_DOOR_SIGHT_TILES = decimal(FOG, "fog.portalSight.doorTiles", 100, 0, 100, false,
            "How far player tokens see through an open door into an enclosed room, in grid tiles from the token; 100 is unlimited. "
                    + "A door's right-click menu can override it.");
    public static final Setting<Integer> FOG_CELLS_MIN = integer(FOG, "fog.cellsPerGrid.min", 5, 1, 100, true,
            "Lowest fog sharpness (fog cells per tile); also the resolution performance mode draws fog at.");
    public static final Setting<Integer> FOG_CELLS_MAX = integer(FOG, "fog.cellsPerGrid.max", 30, 1, 200, true,
            "Highest fog sharpness (fog cells per tile).");
    public static final Setting<Double> FOG_SOFTNESS_MAX = decimal(FOG, "fog.softness.max", 1, 0, 5, true,
            "Upper limit of the fog softness slider in tiles.");
    public static final Setting<Double> FOG_REVEAL_SECONDS = decimal(FOG, "fog.revealSeconds", 0.5, 0.01, 30, false,
            "Seconds fog needs to fade out completely when it is revealed by a tool.");
    public static final Setting<Double> FOG_HIDE_SECONDS = decimal(FOG, "fog.hideSeconds", 0.5, 0.01, 30, false,
            "Seconds fog needs to fade in completely when it is hidden by a tool.");
    public static final Setting<Double> FOG_LIGHT_FADE_SECONDS = decimal(FOG, "fog.lightFadeSeconds", 0.16, 0.01, 30, false,
            "Fade time in seconds when fog changes because of a light or door (short, so moving lights do not trail).");
    public static final Setting<Double> FOG_FADE_MAX_STEP = decimal(FOG, "fog.fadeMaxStepSeconds", 0.1, 0.01, 2, false,
            "Longest time step one frame may advance a fog fade (prevents jumps after a stall).");
    public static final Setting<String> FOG_FADE_EASING = choice(FOG, "fog.fadeEasing", "linear", false,
            "Shape of the fog fade: constant speed, or slow start and end.", "linear", "smooth");
    public static final Setting<Double> FOG_DM_OPACITY = decimal(FOG, "fog.dmOpacity", 0.58, 0, 1, false,
            "Opacity of fully fogged areas in the DM view (players always see 1).");

    // ---- Lights ----

    public static final Setting<Boolean> INDOOR_DARKNESS = bool(LIGHTS, "lighting.indoorDarkness", true, false,
            "Keep enclosed rooms dark at Day, Dawn and Dusk. Always off in performance mode; Night is unchanged.");
    public static final Setting<Boolean> DAYLIGHT_THROUGH_OPENINGS = bool(LIGHTS, "lighting.daylightThroughOpenings", true, false,
            "Calculate daylight and lightning transmission through open exterior doors/windows. Always off in performance mode.");
    public static final Setting<Double> LIGHT_TINT_MAX = decimal(LIGHTS, "lighting.tint.max", 0.3, 0, 1, true,
            "Upper limit of the light tint slider.");
    public static final Setting<Double> LIGHT_TINT_DEFAULT = decimal(LIGHTS, "lighting.tint.default", 0.02, 0, 1, false,
            "Default light tint strength for new maps and when resetting the slider.");
    public static final Setting<Double> BRIGHT_CORE_MAX = decimal(LIGHTS, "lighting.brightCore.max", 0.5, 0, 1, true,
            "Upper limit of the light bright core slider.");
    public static final Setting<Double> BRIGHT_CORE_DEFAULT = decimal(LIGHTS, "lighting.brightCore.default", 0.15, 0, 1, false,
            "Default bright core strength for new maps and when resetting the slider.");
    public static final Setting<Double> BRIGHT_CORE_RADIUS = decimal(LIGHTS, "lighting.brightCore.radius", 0.3, 0.05, 1, false,
            "Radius of each light's bright core highlight, as a fraction of the light's own range.");
    public static final Setting<Double> DM_DARKNESS_FACTOR = decimal(LIGHTS, "lighting.dmDarknessFactor", 0.65, 0, 1, false,
            "Share of the time-of-day darkness shown in the DM view (players get all of it).");
    public static final Setting<Integer> LIGHT_MAP_SCALE = integer(LIGHTS, "lighting.lightMapScale", 4, 1, 32, false,
            "Light map resolution divisor: the lighting is computed at 1/N of the screen resolution.");
    public static final Setting<Integer> LIGHT_MAP_MAX_PIXELS = integer(LIGHTS, "lighting.lightMapMaxPixels", 20000, 1000, 8000000, false,
            "Pixel budget of one light map: on large screens the divisor is raised until the light map has at most this many pixels.");
    public static final Setting<Integer> SHADOW_RAYS = integer(LIGHTS, "lighting.shadowRays", 96, 8, 1024, true,
            "Rays per light for line of sight and shadows; more gives rounder light circles.");

    public static double defaultLightTint() {
        return Math.min(LIGHT_TINT_DEFAULT.get(), LIGHT_TINT_MAX.get());
    }

    public static double defaultBrightCore() {
        return Math.min(BRIGHT_CORE_DEFAULT.get(), BRIGHT_CORE_MAX.get());
    }

    /** Values of one light preset button. */
    public record LightPresetSettings(Setting<Double> rangeTiles, Setting<String> color, Setting<Double> flicker,
                                      Setting<Double> flickerSpeed) {
    }

    private static final Map<String, LightPresetSettings> LIGHT_PRESETS = new LinkedHashMap<>();

    private static void lightPreset(String id, String label, double range, String color, double flicker, double speed) {
        String p = "lightPreset." + id + ".";
        LIGHT_PRESETS.put(id, new LightPresetSettings(
                decimal(LIGHTS, p + "rangeTiles", range, 0.5, 1000, false, label + " preset: light range in tiles."),
                color(LIGHTS, p + "color", color, false, label + " preset: light colour."),
                decimal(LIGHTS, p + "flicker", flicker, 0, 1, false, label + " preset: flicker depth, 0 = steady."),
                decimal(LIGHTS, p + "flickerSpeed", speed, 0, 20, false, label + " preset: flicker speed, 1 = normal.")));
    }

    static {
        lightPreset("torch", "Torch (Add light)", 6, "#FFB35C", 0.22, 1.4);
        lightPreset("candle", "Candle", 2, "#FFD98A", 0.12, 2.5);
        lightPreset("campfire", "Campfire", 8, "#FF8A3D", 0.35, 1.8);
        lightPreset("magic", "Magic light", 12, "#CFE4FF", 0, 0);
    }

    /** Preset ids: torch, candle, campfire, magic. */
    public static LightPresetSettings lightPreset(String id) {
        LightPresetSettings preset = LIGHT_PRESETS.get(id);
        if (preset == null) {
            throw new IllegalArgumentException("Unknown light preset " + id);
        }
        return preset;
    }

    // The right-click menu of a light has a fixed set of entries; only their values can be changed, so no entry can
    // be added that the code does not know about.
    private static final List<Setting<Double>> LIGHT_MENU_RANGES = new ArrayList<>();
    private static final Map<String, Setting<String>> LIGHT_MENU_COLORS = new LinkedHashMap<>();
    private static final Map<String, Setting<Double>[]> LIGHT_MENU_FLICKER = new LinkedHashMap<>();
    private static final Map<String, Setting<Double>> LIGHT_MENU_BRIGHTNESS = new LinkedHashMap<>();

    @SuppressWarnings("unchecked")
    private static void lightMenuEntries() {
        double[] ranges = {1, 2, 3, 4, 6, 8, 12, 16, 24, 100};
        for (int i = 0; i < ranges.length; i++) {
            LIGHT_MENU_RANGES.add(decimal(LIGHTS, "lightMenu.range" + (i + 1), ranges[i], 0.1, 10000, false,
                    "Range choice " + (i + 1) + " of the Range submenu of a light's right-click menu, in tiles."));
        }
        String[][] colors = {{"warmTorch", "Warm torch", "#FFB35C"}, {"candle", "Candle", "#FFD9A0"},
                {"neutral", "Neutral", "#FFF4E0"}, {"moonlight", "Moonlight", "#A8C8FF"},
                {"arcane", "Arcane", "#C08CFF"}, {"fire", "Fire", "#FF6A3D"},
                {"verdant", "Verdant", "#4DFF8C"}, {"sunbeam", "Sunbeam", "#FFE34D"},
                {"crimson", "Crimson", "#FF3B3B"}, {"frost", "Frost", "#6EF0FF"},
                {"rose", "Rose", "#FF6FCF"}, {"toxic", "Toxic", "#C6FF4D"}};
        for (String[] c : colors) {
            LIGHT_MENU_COLORS.put(c[1], color(LIGHTS, "lightMenu.color." + c[0], c[2], false,
                    "Colour of the '" + c[1] + "' entry of the Color submenu of a light's right-click menu."));
        }
        Object[][] flickers = {{"candle", "Candle", 0.12, 2.5}, {"torch", "Torch", 0.22, 1.4},
                {"strongTorch", "Strong torch", 0.35, 1.8}, {"slowPulse", "Slow pulse", 0.3, 0.35}};
        for (Object[] f : flickers) {
            String p = "lightMenu.flicker." + f[0] + ".";
            LIGHT_MENU_FLICKER.put((String) f[1], new Setting[]{
                    decimal(LIGHTS, p + "depth", (double) f[2], 0.01, 1, false,
                            "Flicker depth of the '" + f[1] + "' entry of the Flicker submenu (the 'Off' entry is fixed)."),
                    decimal(LIGHTS, p + "speed", (double) f[3], 0.05, 20, false,
                            "Flicker speed of the '" + f[1] + "' entry of the Flicker submenu (1 = normal).")});
        }
        Object[][] brightness = {{"dim", "Dim", 0.4}, {"normal", "Normal", 0.75}, {"bright", "Bright", 1.0}};
        for (Object[] b : brightness) {
            LIGHT_MENU_BRIGHTNESS.put((String) b[1], decimal(LIGHTS, "lightMenu.brightness." + b[0], (double) b[2], 0, 1, false,
                    "Brightness of the '" + b[1] + "' entry of the Brightness submenu of a light's right-click menu."));
        }
    }

    static {
        lightMenuEntries();
    }

    /** Range choices (in tiles) of the light right-click menu. */
    public static List<Double> lightMenuRanges() {
        return LIGHT_MENU_RANGES.stream().map(Setting::get).toList();
    }

    /** Colour choices (name and #RRGGBB) of the light right-click menu. */
    public static List<Choice<String>> lightMenuColors() {
        return LIGHT_MENU_COLORS.entrySet().stream().map(e -> new Choice<>(e.getKey(), e.getValue().get())).toList();
    }

    /** Flicker choices (name and depth/speed) of the light right-click menu, starting with the fixed 'Off'. */
    public static List<Choice<double[]>> lightMenuFlicker() {
        List<Choice<double[]>> list = new ArrayList<>();
        list.add(new Choice<>("Off", new double[]{0, 0}));
        LIGHT_MENU_FLICKER.forEach((name, s) -> list.add(new Choice<>(name, new double[]{s[0].get(), s[1].get()})));
        return list;
    }

    /** Brightness choices (name and value 0-1) of the light right-click menu. */
    public static List<Choice<Double>> lightMenuBrightness() {
        return LIGHT_MENU_BRIGHTNESS.entrySet().stream().map(e -> new Choice<>(e.getKey(), e.getValue().get())).toList();
    }
    public static final Setting<Double> LIGHT_DEFAULT_RANGE = decimal(LIGHTS, "light.defaultRange", 300, 1, 100000, false,
            "Range in map pixels of a light whose saved data has no range.");
    public static final Setting<Double> LIGHT_DEFAULT_FLICKER = decimal(LIGHTS, "light.defaultFlicker", 0.18, 0, 1, false,
            "Flicker depth used when a light without saved flicker values gets flicker.");
    public static final Setting<Double> LIGHT_DEFAULT_FLICKER_SPEED = decimal(LIGHTS, "light.defaultFlickerSpeed", 1.5, 0.05, 20, false,
            "Flicker speed used when a light without saved flicker values gets flicker.");

    // ---- Time of day ----

    /** Darkness and ambient colour of one time-of-day preset. */
    public record TimeOfDaySettings(Setting<Double> darkness, Setting<Double> red, Setting<Double> green, Setting<Double> blue) {
    }

    private static final Map<String, TimeOfDaySettings> TIME_PRESETS = new LinkedHashMap<>();

    private static void timeOfDay(String id, String label, double darkness, double red, double green, double blue) {
        String p = "timeOfDay." + id + ".";
        TIME_PRESETS.put(id, new TimeOfDaySettings(
                decimal(TIME_OF_DAY, p + "darkness", darkness, 0, 1, false, label + ": darkness over unlit areas."),
                decimal(TIME_OF_DAY, p + "red", red, 0, 1, false, label + ": red part of the ambient colour."),
                decimal(TIME_OF_DAY, p + "green", green, 0, 1, false, label + ": green part of the ambient colour."),
                decimal(TIME_OF_DAY, p + "blue", blue, 0, 1, false, label + ": blue part of the ambient colour.")));
    }

    static {
        timeOfDay("day", "Day", 0, 0, 0, 0);
        timeOfDay("dawn", "Dawn", 0.50, 1.00, 0.45, 0.25);
        timeOfDay("dusk", "Dusk", 0.70, 0.50, 0.20, 0.50);
        timeOfDay("night", "Night", 1.00, 0.01, 0.02, 0.20);
    }

    /** Preset ids: day, dawn, dusk, night. */
    public static TimeOfDaySettings timeOfDay(String id) {
        TimeOfDaySettings preset = TIME_PRESETS.get(id.toLowerCase(Locale.ROOT));
        if (preset == null) {
            throw new IllegalArgumentException("Unknown time of day " + id);
        }
        return preset;
    }

    // ---- Weather ----

    public static final Setting<Double> WEATHER_DEFAULT_INTENSITY = decimal(WEATHER, "weather.defaultIntensity", 0.4, 0.1, 1, false,
            "Weather intensity of new maps and of a double-click reset of the intensity slider.");
    public static final Setting<Double> WEATHER_LIGHTNING_INTERVAL = decimal(WEATHER, "weather.thunderstorm.defaultIntervalSeconds", 7, 2, 120, false,
            "Default lightning interval in seconds for new maps and slider reset; independent of rain intensity.");
    public static final Setting<Double> WEATHER_FLASH_DURATION = decimal(WEATHER, "weather.thunderstorm.flashDurationSeconds", 0.7, 0.2, 1.5, false,
            "Duration of each lightning burst in seconds, including closely clustered flashes and their lingering fade-out.");
    public static final Setting<Double> WEATHER_FLASH_BRIGHTNESS = decimal(WEATHER, "weather.thunderstorm.flashBrightness", 1, 0, 1, false,
            "Lightning strength lifting ambient darkness; 1 fully lights the map at the flash peak, never revealing fog.");
    public static final Setting<Double> WEATHER_FLASH_OPACITY = decimal(WEATHER, "weather.thunderstorm.flashOpacity", 0.25, 0, 1, false,
            "Peak opacity of the lightning highlight above the map and below fog and text.");
    public static final Setting<String> WEATHER_FLASH_COLOR = color(WEATHER, "weather.thunderstorm.flashColor", "#E8EEFF", false,
            "Colour of the screen-wide lightning highlight.");

    /** Look of one weather type. */
    public record WeatherSettings(Setting<Integer> particles, Setting<String> color, Setting<Double> opacity,
                                  Setting<Boolean> indoors) {
    }

    private static final Map<String, WeatherSettings> WEATHER_TYPES = new LinkedHashMap<>();

    private static void weather(String id, String label, int particles, int maxParticles, String color, double opacity) {
        String p = "weather." + id + ".";
        WEATHER_TYPES.put(id, new WeatherSettings(
                integer(WEATHER, p + "particles", particles, 0, maxParticles, false,
                        label + ": particles at full intensity on a 1920x1080 screen."),
                color(WEATHER, p + "color", color, false, label + ": particle colour."),
                decimal(WEATHER, p + "opacity", opacity, 0, 1, false, label + ": highest particle opacity."),
                bool(WEATHER, p + "indoors", !List.of("rain", "snow", "thunderstorm").contains(id), false,
                        label + ": render inside enclosed rooms."
                                + ("thunderstorm".equals(id) ? " When off, lightning enters only through open exterior doors/windows." : ""))));
    }

    static {
        weather("rain", "Rain", 600, 10000, "#C8D7EB", 0.42);
        weather("snow", "Snow", 610, 10000, "#F5F8FF", 0.5);
        weather("mist", "Mist (particles = fog banks)", 70, 500, "#DBE3ED", 0.15);
        weather("dust", "Dust motes", 500, 10000, "#FFF0CD", 0.48);
        weather("embers", "Embers", 295, 10000, "#FF963C", 0.75);
        weather("thunderstorm", "Thunderstorm rain", 600, 10000, "#C8D7EB", 0.42);
    }

    /** Weather ids: rain, snow, mist, dust, embers, thunderstorm. */
    public static WeatherSettings weather(String id) {
        WeatherSettings settings = WEATHER_TYPES.get(id.toLowerCase(Locale.ROOT));
        if (settings == null) {
            throw new IllegalArgumentException("Unknown weather " + id);
        }
        return settings;
    }

    // ---- Frame rates ----

    public static final Setting<Integer> MAX_FPS = integer(FRAME_RATES, "render.maxFps", 240, 1, 1000, true,
            "Upper limit for all frame rate settings.");

    // ---- Performance mode ----

    public static final Setting<Integer> PERF_INTERACTION_FPS = integer(PERFORMANCE_MODE, "performance.interactionFps", 20, 1, 240, false,
            "Frame rate while interacting with the map in performance mode (never above render.targetFps).");
    public static final Setting<Integer> PERF_IDLE_FPS = integer(PERFORMANCE_MODE, "performance.idleFps", 5, 1, 240, false,
            "Frame rate when nothing moves in performance mode (render.idleFps is used if lower).");
    public static final Setting<Integer> PERF_ANIMATION_FPS = integer(PERFORMANCE_MODE, "performance.animationFps", 10, 1, 240, false,
            "Frame rate of moving effect textures and weather in performance mode.");
    public static final Setting<Integer> PERF_LIGHT_MAP_SCALE = integer(PERFORMANCE_MODE, "performance.lightMapScale", 8, 1, 32, false,
            "Light map resolution divisor in performance mode (see lighting.lightMapScale).");
    public static final Setting<Integer> PERF_LIGHT_MAP_MAX_PIXELS = integer(PERFORMANCE_MODE, "performance.lightMapMaxPixels", 5000, 1000, 8000000, false,
            "Pixel budget of one light map in performance mode (the normal budget is used if lower).");
    public static final Setting<Integer> PERF_MAX_FEATHER_PASSES = integer(PERFORMANCE_MODE, "performance.maxFeatherPasses", 6, 1, 24, false,
            "Most soft-edge passes of effect textures in performance mode.");
    public static final Setting<Integer> PERF_IMAGE_LEVEL_BIAS = integer(PERFORMANCE_MODE, "performance.imageLevelBias", 2, 0, 8, false,
            "How many detail levels coarser map images are drawn in performance mode (each level halves the resolution).");
    public static final Setting<Boolean> PERF_FOG_FADE = bool(PERFORMANCE_MODE, "performance.fogFade", false, false,
            "Keep fading fog in and out while performance mode is on.");

    // ---- Auto-save ----

    public static final Setting<List<Double>> AUTOSAVE_MINUTE_OPTIONS = numbers(AUTOSAVE, "autosave.minuteOptions", "1, 2, 5, 10",
            1, 1440, true, "Interval choices (in minutes) of the auto-save menu.");
    public static final Setting<Integer> AUTOSAVE_CHECK_SECONDS = integer(AUTOSAVE, "autosave.checkSeconds", 10, 1, 600, true,
            "How often in seconds the auto-save timer checks whether a save is due.");

    // ---- Import ----

    public static final Setting<List<String>> IMPORT_AUTO_TAGS = new Setting<>(IMPORT, "import.autoTags",
            "TAVERN, INN, DUNGEON, CAVE, FOREST, CASTLE, VILLAGE, TOWN, CITY, SEWER, TEMPLE, CRYPT, RUINS, CAMP, BRIDGE, HARBOR, SHOP, RIVER, SWAMP",
            false, "Comma-separated automatic tags applied when their full name occurs in an imported filename, "
            + "in addition to existing library tags. Case-insensitive; leave empty to use only library tags. "
            + "Changes affect future imports only.",
            text -> List.copyOf(MapTags.normalize(List.of(text.split(",")))))
            .meta(Kind.LIST, Double.NaN, Double.NaN).allowEmpty();
    public static final Setting<Boolean> IMPORT_AUTO_LABEL_ROOMS = bool(IMPORT, "import.autoLabelRooms", true, false,
            "Create numbered DM-only labels for enclosed rooms when importing dd2vtt/uvtt maps.");
    public static final Setting<Double> DD2VTT_LIGHT_FLICKER = decimal(IMPORT, "import.dd2vtt.lightFlicker", 0.22, 0, 1, false,
            "Flicker depth given to lights imported from dd2vtt/uvtt files (0 = flicker off).");
    public static final Setting<Double> DD2VTT_LIGHT_FLICKER_SPEED = decimal(IMPORT, "import.dd2vtt.lightFlickerSpeed", 1.4, 0.05, 20, false,
            "Flicker speed given to lights imported from dd2vtt/uvtt files.");
    public static final Setting<Boolean> IMPORT_AUTO_MERGE_MULTILEVEL = bool(IMPORT, "import.autoMergeMultiLevel", true, false,
            "Batch imports merge files that look like the levels of one building into a multilevel map (false = every file becomes its own map).");
    public static final Setting<String> IMPORT_DUPLICATE_BEHAVIOR = choice(IMPORT, "import.duplicateBehavior", "ask", false,
            "What to do when an imported file's original file name already exists in the library: ask every time, "
                    + "always import duplicates without asking, or never import duplicates without asking.",
            "ask", "always", "never");

    // ---- Audio ----

    public static final Setting<Boolean> AUDIO_ENABLED = bool(AUDIO, "audio.enabled", true, false,
            "Enable the audio feature (ambient music and sound effects). When off, the status bar transport group, the audio overlay, their API endpoints and the whole audio engine stay unloaded.");
    public static final Setting<String> AUDIO_FOLDER = text(AUDIO, "audio.folder", "dmmap-audio", true,
            "Folder of the audio library (imported music and sound effects). Relative paths start next to the settings file.");
    public static final Setting<Boolean> AUDIO_SHUFFLE = bool(AUDIO, "audio.shuffle", true, false,
            "Play the tracks of a music category in random order (false = alphabetical order).");
    public static final Setting<Double> AUDIO_MUSIC_CROSSFADE_SECONDS = decimal(AUDIO, "audio.musicCrossfadeSeconds", 4, 0, 30, false,
            "Seconds of the preloaded, equal-power music crossfade used for every automatic music transition: the next song, a single-song category repeating and Loop current song (0 = hard cut). Limited to half the ending track; independent of audio.effectLoopCrossfadeSeconds.");
    public static final Setting<Double> AUDIO_EFFECT_FADE_SECONDS = decimal(AUDIO, "audio.effectFadeSeconds", 1.5, 0, 30, false,
            "Seconds a sound effect fades in when it is started and out when it is stopped.");
    public static final Setting<Double> AUDIO_EFFECT_LOOP_CROSSFADE_SECONDS = decimal(AUDIO, "audio.effectLoopCrossfadeSeconds", 0.5, 0, 5, false,
            "Seconds consecutive repetitions of a sound effect overlap to mask restart gaps (0 = no overlap). Limited to half the clip length.");
    public static final Setting<Integer> AUDIO_EFFECT_LOOP_UPDATE_FPS = integer(AUDIO, "audio.effectLoopUpdateFps", 30, 1, 60, true,
            "How often per second active sound effects and pending or running music crossfades are updated, independently of the audio readout. Higher values make blends smoother.");
    public static final Setting<Double> AUDIO_PANIC_FADE_SECONDS = decimal(AUDIO, "audio.panicFadeSeconds", 1, 0, 10, false,
            "Seconds the mute button in the audio overlay needs to fade all audio to silence and back.");
    public static final Setting<Integer> AUDIO_MAX_EFFECTS = integer(AUDIO, "audio.maxEffects", 32, 1, 64, false,
            "Sound effects that may loop at the same time; starting one more stops the oldest. Lower this on slow machines.");
    public static final Setting<Integer> AUDIO_UPDATE_FPS = integer(AUDIO, "audio.updateFps", 4, 1, 60, false,
            "How often per second fades and the now-playing readout are updated. Higher values make fades smoother and cost a little more CPU.");
    public static final Setting<Double> AUDIO_OVERLAY_FADE_SECONDS = decimal(AUDIO, "audio.overlayFadeSeconds", 0.15, 0, 2, false,
            "How long the audio overlay takes to fade in and out when it is opened from the status bar (0 = show it instantly).");
    public static final Setting<Integer> AUDIO_WAVEFORM_FRAME_MS = integer(AUDIO, "audio.waveformFrameMs", 50, 5, 500, false,
            "Length of one analysed frame of the waveform in the cut window. Smaller values show finer detail, detect gaps more precisely and use more memory.");
    public static final Setting<Boolean> AUDIO_CUT_AUTO_THRESHOLD = bool(AUDIO, "audio.cut.autoThreshold", true, false,
            "Derive the silence level of the song detection from each file instead of using the fixed audio.cut.silenceDb.");
    public static final Setting<Double> AUDIO_CUT_DROP_DB = decimal(AUDIO, "audio.cut.dropDb", 26, 6, 60, false,
            "How far below the level of the music the automatic silence threshold sits. Lower values split more eagerly.");
    public static final Setting<Double> AUDIO_SILENCE_DB = decimal(AUDIO, "audio.cut.silenceDb", -45, -90, 0, false,
            "Fixed level below which the cut window treats audio as silence; only used when audio.cut.autoThreshold is off.");
    public static final Setting<Double> AUDIO_CUT_MIN_GAP_DROP_DB = decimal(AUDIO, "audio.cut.minGapDropDb", 18, 0, 60, false,
            "How much quieter than the surrounding music a gap must be to count as the border between two songs. Higher values reject more false positives.");
    public static final Setting<Double> AUDIO_MIN_SILENCE_SECONDS = decimal(AUDIO, "audio.cut.minSilenceSeconds", 1.5, 0.1, 60, false,
            "Seconds of silence that must pass before the cut window treats it as a gap between two songs. A shorter gap still counts when the music runs uninterrupted for a minute either side of it.");
    public static final Setting<Double> AUDIO_MIN_TRACK_SECONDS = decimal(AUDIO, "audio.cut.minTrackSeconds", 20, 1, 3600, false,
            "Shortest detected song the cut window proposes as a clip; shorter sections between two gaps are ignored.");
    public static final Setting<Boolean> AUDIO_CUT_DETECT_CHANGES = bool(AUDIO, "audio.cut.detectChanges", true, false,
            "Also propose a border where the music changes character, so recordings whose songs fade into each other without a gap can be split.");
    public static final Setting<Double> AUDIO_CUT_CHANGE_WINDOW_SECONDS = decimal(AUDIO, "audio.cut.changeWindowSeconds", 45, 5, 300, false,
            "Seconds of audio compared before and after each moment when looking for a change of character, and the closest two such borders can be. Longer windows find only large-scale borders.");
    public static final Setting<Double> AUDIO_CUT_CHANGE_SENSITIVITY = decimal(AUDIO, "audio.cut.changeSensitivity", 5, 0.5, 20, false,
            "How much a change of character must stand out from the rest of the file to become a border. Lower values propose more songs.");
    public static final Setting<Boolean> AUDIO_CUT_DETECT_LOOPS = bool(AUDIO, "audio.cut.detectLoops", true, false,
            "Recognise a recording that is one piece repeated back to back and propose that piece once instead of leaving the whole file as a single clip.");
    public static final Setting<Integer> AUDIO_CUT_EDGE_GRAB_PIXELS = integer(AUDIO, "audio.cut.edgeGrabPixels", 6, 1, 40, false,
            "How close to the border of the highlighted range in the cut window the mouse must be to drag that border instead of starting a new selection.");

    // ---- Storage and caches ----

    public static final Setting<String> WORK_MODE = choice(STORAGE, "work.mode", "session", false,
            "Background work policy: session uses one audio preparation worker; preparation uses two. "
                    + "Image preparation stays single-worker and file copying is limited to two workers.",
            "session", "preparation");
    public static final Setting<String> LIBRARY_FOLDER = text(STORAGE, "library.folder", "dmmap-projects", true,
            "Folder of the map library. Relative paths start next to the settings file.");
    public static final Setting<Integer> CACHE_IMAGE_TILES = integer(STORAGE, "cache.imageTiles", 96, 8, 4096, false,
            "Map image tiles kept in memory (each up to cache.imageTileSize squared pixels).");
    public static final Setting<Integer> CACHE_TILE_QUEUE = integer(STORAGE, "cache.imageTileLoadQueue", 48, 4, 4096, false,
            "Most image tile loads waiting at once; older requests are dropped when panning fast.");
    public static final Setting<Integer> CACHE_RETENTION_DAYS = integer(STORAGE, "cache.retentionDays", 60, 1, 3650, true,
            "Unused image caches on disk are deleted after this many days.");
    public static final Setting<Integer> CACHE_TILE_SIZE = integer(STORAGE, "cache.imageTileSize", 1024, 256, 4096, false,
            "Edge length in pixels of the tiles of large map images. Changing it rebuilds the image caches.");
    public static final Setting<Integer> CACHE_OVERVIEW_SIZE = integer(STORAGE, "cache.overviewMaxSize", 4096, 512, 8192, false,
            "Images up to this many pixels per side are drawn directly; larger ones get a tile pyramid. Changing it rebuilds the image caches.");
    public static final Setting<Double> CACHE_JPEG_QUALITY = decimal(STORAGE, "cache.jpegQuality", 0.92, 0.1, 1, false,
            "JPEG quality of cached image tiles. Changing it rebuilds the image caches.");
    public static final Setting<Integer> CACHE_TEXTURE_TILES = integer(STORAGE, "cache.textureTiles", 128, 8, 4096, false,
            "Generated effect texture tiles (one per texture and colour) kept in memory.");
    public static final Setting<Integer> HANDOUT_RECENT_MAX = integer(STORAGE, "handout.recentMax", 100, 0, 1000, false,
            "Pasted handout images kept in the recent handouts list of the handout window; 0 turns the list off.");

    // ---- User interface ----

    public static final Setting<Integer> TOOLTIP_DELAY_MS = integer(UI, "ui.tooltipDelayMs", 300, 0, 10000, true,
            "Milliseconds the mouse must rest on a control before its tooltip appears.");
    public static final Setting<Integer> TOOLTIP_DURATION_SECONDS = integer(UI, "ui.tooltipDurationSeconds", 12, 1, 600, true,
            "Seconds a tooltip stays visible.");
    public static final Setting<Integer> LIBRARY_AUTO_EXPAND_MS = integer(UI, "ui.libraryAutoExpandMs", 700, 0, 10000, true,
            "Milliseconds a dragged map must hover over a closed folder in the map library before it opens.");
    public static final Setting<String> WALL_COLOR = color(UI, "ui.wallColor", "#FF2A2A", false,
            "Colour of walls in the DM view.");
    public static final Setting<Double> WALL_OPACITY = decimal(UI, "ui.wallOpacity", 0.9, 0, 1, false,
            "Opacity of walls in the DM view.");
    public static final Setting<String> DOOR_OPEN_COLOR = color(UI, "ui.doorOpenColor", "#32CD32", false,
            "Colour of open doors (line and badge) in the DM view.");
    public static final Setting<String> DOOR_CLOSED_COLOR = color(UI, "ui.doorClosedColor", "#E0473C", false,
            "Colour of closed doors (line and badge) in the DM view.");
    public static final Setting<String> WINDOW_OPEN_COLOR = color(UI, "ui.windowOpenColor", "#32CD32", false,
            "Colour of open windows (line and badge) in the DM view.");
    public static final Setting<String> WINDOW_CLOSED_COLOR = color(UI, "ui.windowClosedColor", "#E0473C", false,
            "Colour of closed windows (line and badge) in the DM view.");
    public static final Setting<Double> GRID_OPACITY = decimal(UI, "ui.gridOpacity", 0.08, 0, 1, false,
            "Opacity of the grid lines.");

    // ---- loading ----

    /** Every setting in definition order. */
    public static List<Setting<?>> all() {
        return Collections.unmodifiableList(ALL);
    }

    /** Loads every setting through {@code lookup} (key to raw value, null if missing); missing or invalid values use the default. */
    public static void apply(Function<String, String> lookup) {
        for (Setting<?> setting : ALL) {
            setting.load(lookup.apply(setting.key()));
        }
    }

    /** Restores every built-in default. */
    public static void reset() {
        apply(key -> null);
    }
}
