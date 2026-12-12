package dmmt.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class DmProject {
    public enum TokenShape { CIRCLE, SQUARE }

    @Builder.Default
    private String id = UUID.randomUUID().toString();

    /** 2 adds optional actor tokens (Online Play); older builds ignore the extra fields. */
    @Builder.Default
    private int schemaVersion = 2;

    @Builder.Default
    private MapInfo map = MapInfo.builder().build();

    @Builder.Default
    private List<ImageLayer> imageLayers = new ArrayList<>();

    @Builder.Default
    private List<WallSegment> walls = new ArrayList<>();

    @Builder.Default
    private List<Interactable> interactables = new ArrayList<>();

    @Builder.Default
    private ViewState views = ViewState.builder().build();

    @Builder.Default
    private FogState fog = FogState.builder().build();

    @Builder.Default
    private LightingState lighting = LightingState.builder().build();

    @Builder.Default
    private PingSettings pings = PingSettings.builder().build();

    @Builder.Default
    private List<OverlayShape> overlays = new ArrayList<>();

    @Builder.Default
    private List<TextBox> textBoxes = new ArrayList<>();

    @Builder.Default
    private Map<String, TokenDefinition> tokenDefinitions = new TreeMap<>();

    @Builder.Default
    private List<TokenInstance> tokens = new ArrayList<>();

    /**
     * The map's Daggerheart environment (DM only), shared by every level of a multilevel map; {@code null} when it has
     * none. Like a placed adversary, the map keeps its own copy of the statblock, so it works in any campaign and on
     * any computer.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private MapEnvironment environment;

    /** A map's environment: the Encounter library entry it came from, a copy of its statblock and the tokens on it. */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class MapEnvironment {
        public static final int MAX_TOKENS = 999;

        /** Id of the Encounter library entry; library edits refresh the copy while the entry exists. */
        private String libraryId;
        private String name;
        private DaggerheartEnvironment statblock;
        private int tokens;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TokenDefinition {
        private String id;
        private String name;
        private DaggerheartAdversary adversary;
        /** Set on Encounter library environments only; they are never placed on a map. */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private DaggerheartEnvironment environment;
        @Builder.Default
        private String color = "#5599CC";
        @Builder.Default
        private double sizeTiles = 1;
        @Builder.Default
        private TokenShape shape = TokenShape.CIRCLE;
        @Builder.Default
        private boolean border = true;
        /** Immutable runtime artwork references; persistence stores package-relative PNG paths. */
        private String sourceImage;
        private String image;
        @Builder.Default
        private double zoom = 1;
        @Builder.Default
        private double centerX = 0.5;
        @Builder.Default
        private double centerY = 0.5;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TokenInstance {
        private String id;
        private String definitionId;
        /** Center in world coordinates; diameter in grid tiles. */
        private double x;
        private double y;
        @Builder.Default
        private double sizeTiles = 1;
        /**
         * Factor the actor's effects scale this token by (Online Play {@code tokenAppearance.sizeMultiplier}), derived from the
         * character sheet like {@link #conditions}; {@code null} when none. {@link #sizeTiles} stays the DM's own size.
         */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private Double sizeMultiplier;
        private double rotationDeg;
        private boolean playerVisible;
        private boolean nameVisible;
        /** Optional light attached to this instance only (not part of the token definition); {@code null} when absent. */
        private LightSource light;
        /** Equipment-derived light, independent of any manually attached token light. */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private LightSource equipmentLight;
        /** Online Play actor this token represents (id of a campaign actor); {@code null} for ordinary tokens. */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private String actorId;
        /** Campaign owning {@link #actorId}; other campaigns show this token as an unknown actor. */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private String campaignId;
        /** Conditions applied to this token during Online Play. */
        @Builder.Default
        private List<TokenCondition> conditions = new ArrayList<>();
        private DaggerheartAdversary.CombatState adversaryState;
        /**
         * DM-only marker color of an adversary token ({@link AdversaryMarkerColors} key), unique on its map where the palette
         * allows; {@code null} for other tokens.
         */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private String markerColor;

        /** The attached light always sits at the token center, so it follows every move, rotation and undo. */
        public LightSource getLight() {
            if (light != null) {
                light.setX(x);
                light.setY(y);
            }
            return light;
        }

        /** The diameter in tiles the token is drawn and hit-tested with: {@link #sizeTiles} times its effect multiplier. */
        public double effectiveSizeTiles() {
            return sizeMultiplier == null ? sizeTiles : sizeTiles * sizeMultiplier;
        }

        public LightSource getEquipmentLight() {
            if (equipmentLight != null) {
                equipmentLight.setX(x);
                equipmentLight.setY(y);
            }
            return equipmentLight;
        }
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class TokenCondition {
        private String id;
        private String type;
        private String name;
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private String iconId;

        public TokenCondition(String id, String type, String name) {
            this(id, type, name, null);
        }
    }

    /** Lights placed on the map plus the lights attached to tokens, in that order. */
    public List<LightSource> effectiveLights() {
        List<LightSource> free = lighting.getLights();
        if (tokens == null || tokens.stream().noneMatch(t -> t.getLight() != null || t.getEquipmentLight() != null)) {
            return free;
        }
        List<LightSource> all = new ArrayList<>(free);
        for (TokenInstance token : tokens) {
            LightSource attached = token.getLight();
            if (attached != null) {
                all.add(attached);
            }
            if (token.getEquipmentLight() != null) all.add(token.getEquipmentLight());
        }
        return all;
    }

    /** Id of the light attached to the given token instance. */
    public static String tokenLightId(String tokenId) {
        return "token-light-" + tokenId;
    }

    @Builder.Default
    private boolean textLayerVisible = true;

    @Builder.Default
    private WeatherState weather = WeatherState.builder().build();

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class WeatherState {
        /** Lower-case {@code dmmt.render.WeatherType} name; "none" for clear weather. */
        @Builder.Default
        private String type = "none";
        @Builder.Default
        private double intensity = Tuning.WEATHER_DEFAULT_INTENSITY.get();
        @Builder.Default
        private double lightningIntervalSeconds = Tuning.WEATHER_LIGHTNING_INTERVAL.get();
    }

    /** Text settings last used on this map; {@code null} until text has been used here. */
    private TextSettings lastTextSettings;    @Builder.Default
    private List<PingEvent> activePings = new ArrayList<>();

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class MapInfo {
        @Builder.Default
        private String sourceType = "custom";
        private String imagePath;
        /**
         * Name (without extension) of the dd2vtt/uvtt file this map was imported from, used only to detect
         * duplicate imports by original file name; {@code null} for custom maps and for older saves made before
         * this field existed (such maps are never treated as duplicates).
         */
        private String originalFileName;
        @Builder.Default
        private GridSpec grid = GridSpec.builder().build();
        @Builder.Default
        private int rotationQuarterTurns = 0;
        /** {@code null} (older saves) falls back to {@link #defaultImageLayersLocked()}. */
        private Boolean imageLayersLocked;
        /**
         * Tags of this map (or multilevel level), trimmed, uppercase and unique ignoring case; empty for older saves without
         * tags.
         */
        @Builder.Default
        private List<String> tags = new ArrayList<>();

        public List<String> getTags() {
            tags = MapTags.normalize(tags);
            return tags;
        }

        public void setTags(List<String> tags) {
            this.tags = MapTags.normalize(tags);
        }

        public boolean imageLayersLockedOrDefault() {
            return imageLayersLocked != null ? imageLayersLocked : defaultImageLayersLocked();
        }

        /** Imported dd2vtt maps start locked; custom maps start unlocked. */
        public boolean defaultImageLayersLocked() {
            return "dd2vtt".equalsIgnoreCase(sourceType);
        }
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class GridSpec {
        @Builder.Default
        private double pixelsPerCell = 100.0;
        @Builder.Default
        private double cellSizeFeet = 5.0;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ImageLayer {
        private String id;
        private String path;
        @Builder.Default
        private double x = 0;
        @Builder.Default
        private double y = 0;
        @Builder.Default
        private double width = 0;
        @Builder.Default
        private double height = 0;
        @Builder.Default
        private double rotationDeg = 0;
        @Builder.Default
        private int zIndex = 0;
        @Builder.Default
        private boolean visible = true;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class WallSegment {
        private double x1;
        private double y1;
        private double x2;
        private double y2;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Interactable {
        private String id;
        @Builder.Default
        private String type = "door";
        private double x1;
        private double y1;
        private double x2;
        private double y2;
        @Builder.Default
        private String state = "closed";
        private boolean locked;
        @Builder.Default
        private boolean blocksSightWhenClosed = true;
        /**
         * How far tokens see through this portal while it is open, in grid tiles from the token; null uses the door or window
         * default from the settings, {@link PortalSight#UNLIMITED_TILES} or more is unlimited.
         */
        private Double sightTiles;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ViewState {
        @Builder.Default
        private CameraState dmCamera = CameraState.builder().build();
        @Builder.Default
        private CameraState playerCamera = CameraState.builder().build();
        @Builder.Default
        private boolean playerFrozen = false;
        /** Player zoom relative to the calibrated tile size, as a power of two (0 = calibrated). */
        @Builder.Default
        private double playerZoomStep = 0;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CameraState {
        @Builder.Default
        private double x = 0;
        @Builder.Default
        private double y = 0;
        @Builder.Default
        private double zoom = 1.0;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FogState {
        @Builder.Default
        private boolean enabled = true;
        @Builder.Default
        private double maskResolution = 0.5;
        private FogMask mask;
        /** Legacy (pre-mask) rectangle reveals; migrated into {@link #mask} on load. */
        @Builder.Default
        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        private List<RevealedRegion> revealedRegions = new ArrayList<>();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RevealedRegion {
        @Builder.Default
        private String type = "rect";
        private double x;
        private double y;
        private double width;
        private double height;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class LightingState {
        @Builder.Default
        private String timeOfDayPreset = "DAY";
        @Builder.Default
        private List<LightSource> lights = new ArrayList<>();
        /**
         * Strength of the light colour tint over lit areas on this map (0 to the {@code lighting.tint.max}
         * tuning setting); defaults to the configured {@code lighting.tint.default} for new maps.
         */
        @Builder.Default
        private double lightTint = Tuning.defaultLightTint();
        /**
         * Strength of each light's additive bright-core highlight on this map (0 to the
         * {@code lighting.brightCore.max} tuning setting); defaults to the configured
         * {@code lighting.brightCore.default} for new maps.
         */
        @Builder.Default
        private double brightCore = Tuning.defaultBrightCore();
        /**
         * Per time-of-day ambient brightness adjustment for this map, keyed by preset name
         * (e.g. "NIGHT"). Missing entries mean 0 (preset default).
         */
        @Builder.Default
        private Map<String, Double> ambientBrightness = new TreeMap<>();

        /** Ambient brightness adjustment range; 0 means the preset's default darkness. */
        public static final double MIN_BRIGHTNESS = -0.5;
        public static final double MAX_BRIGHTNESS = 1.0;

        /** {@code brightness} limited to the adjustment range; NaN counts as 0. */
        public static double clampBrightness(double brightness) {
            if (Double.isNaN(brightness)) {
                return 0.0;
            }
            return Math.max(MIN_BRIGHTNESS, Math.min(MAX_BRIGHTNESS, brightness));
        }

        public double ambientBrightnessFor(String presetName) {
            if (ambientBrightness == null || presetName == null) {
                return 0.0;
            }
            Double value = ambientBrightness.get(presetName.trim().toUpperCase(Locale.ROOT));
            return value == null ? 0.0 : clampBrightness(value);
        }

        public void putAmbientBrightness(String presetName, double brightness) {
            if (presetName == null) {
                return;
            }
            if (ambientBrightness == null) {
                ambientBrightness = new TreeMap<>();
            }
            String key = presetName.trim().toUpperCase(Locale.ROOT);
            double value = clampBrightness(brightness);
            if (Math.abs(value) < 1e-9) {
                ambientBrightness.remove(key);
            } else {
                ambientBrightness.put(key, value);
            }
        }
    }

    public enum RevealMode {
        /** Fog uncovered by the light stays revealed after the light moves away. */
        PERSISTENT,
        /** Fog is only uncovered while the light currently sees the area. */
        WHILE_LIT,
        /** The light never uncovers fog (e.g. static map lamps). */
        NONE
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class LightSource {
        private String id;
        private double x;
        private double y;
        @Builder.Default
        private double range = Tuning.LIGHT_DEFAULT_RANGE.get();
        @Builder.Default
        private String color = "#FFD9A0";
        @Builder.Default
        private double intensity = 1.0;
        @Builder.Default
        private boolean enabled = true;
        @Builder.Default
        private boolean castsShadows = true;
        @Builder.Default
        private RevealMode revealMode = RevealMode.WHILE_LIT;
        @Builder.Default
        private Flicker flicker = Flicker.builder().build();
        /**
         * Only the Online Play players controlling the token this light is attached to see it (light and fog reveal);
         * the DM and the local player screen always show it. It never reveals the shared fog for good.
         */
        @JsonInclude(JsonInclude.Include.NON_DEFAULT)
        private boolean ownerOnly;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Flicker {
        @Builder.Default
        private boolean enabled = false;
        @Builder.Default
        private double strength = Tuning.LIGHT_DEFAULT_FLICKER.get();
        @Builder.Default
        private double speed = Tuning.LIGHT_DEFAULT_FLICKER_SPEED.get();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PingSettings {
        @Builder.Default
        private String style = "default";
        @Builder.Default
        private boolean persistHistory = false;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PingEvent {
        private double x;
        private double y;
        private long createdAtMillis;
        @Builder.Default
        private long durationMillis = 1200;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class OverlayShape {
        private String id;
        /** Null ownership denotes a DM-created effect, including legacy maps. */
        private String ownerId;
        private String ownerCampaignId;
        /** "circle" (x,y = center, radius), "rect" (x,y = top-left, width, height) or "brush" (points, strokeWidth). */
        private String type;
        private double x;
        private double y;
        private double width;
        private double height;
        private double radius;
        private double strokeWidth;
        /** Flat list of x,y world coordinates for brush strokes. */
        @Builder.Default
        private List<Double> points = new ArrayList<>();
        @Builder.Default
        private String color = "#55AA33";
        @Builder.Default
        private double alpha = 0.4;
        @Builder.Default
        private boolean playerVisible = true;
        /** "none" (flat colour), "smoke", "fire" or "water"; the latter three are animated. */
        @Builder.Default
        private String texture = "none";
        /** Outline around a textured shape; off by default (flat shapes always have their edge line). */
        @Builder.Default
        private boolean border = false;
        /** Whether the effect adds light (in its colour) to the lighting map. */
        @Builder.Default
        private boolean emitsLight = false;
        /**
         * Whether the effect is drawn above tokens (unaffected by light) or below them (lit and darkened with the
         * map). Null means the default of its texture, so maps saved before the flag existed keep working.
         */
        private Boolean aboveTokens;
    }

    public static final String TRANSPARENT = "#00000000";
    public static final int DEFAULT_TEXT_SIZE = 32;
    public static final String DEFAULT_TEXT_COLOR = "#1E1E1E";
    /** Neutral light background that stays readable on both dark and light maps. */
    public static final String DEFAULT_TEXT_BACKGROUND = "#EEEEEE";

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TextBox {
        private String id;
        /** Top-left corner and size in world coordinates. */
        private double x;
        private double y;
        private double width;
        private double height;
        @Builder.Default
        private List<TextRun> runs = new ArrayList<>();
        /** "#RRGGBBAA"; a neutral light gray by default. */
        @Builder.Default
        private String backgroundColor = DEFAULT_TEXT_BACKGROUND;
        @Builder.Default
        private String borderColor = TRANSPARENT;
        /** When set, the box width and height follow its text instead of being fixed. */
        private boolean autoSize;
        /** When false, only the DM sees the box. */
        @Builder.Default
        private boolean playerVisible = true;
        /** Room names are permanently DM-only annotations, not hidden player text. */
        private boolean roomLabel;
        /** Missing metadata on older labels leaves their saved placement unchanged. */
        private boolean roomLabelAnchored;
        private double roomLabelCenterX;
        private double roomLabelCenterY;

        public void recenterRoomLabel() {
            if (roomLabel && roomLabelAnchored) {
                x = roomLabelCenterX - width / 2.0;
                y = roomLabelCenterY - height / 2.0;
            }
        }

        public boolean isPlayerVisible() {
            return !roomLabel && playerVisible;
        }
    }

    /** A stretch of text with one font size and color; line breaks are "\n" inside the text. */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TextRun {
        private String text;
        @Builder.Default
        private int fontSize = DEFAULT_TEXT_SIZE;
        @Builder.Default
        private String color = DEFAULT_TEXT_COLOR;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TextSettings {
        @Builder.Default
        private int fontSize = DEFAULT_TEXT_SIZE;
        @Builder.Default
        private String textColor = DEFAULT_TEXT_COLOR;
        @Builder.Default
        private String backgroundColor = DEFAULT_TEXT_BACKGROUND;
        @Builder.Default
        private String borderColor = TRANSPARENT;
        /** When set, the box width and height follow its text instead of being fixed. */
        private boolean autoSize;
    }
}
