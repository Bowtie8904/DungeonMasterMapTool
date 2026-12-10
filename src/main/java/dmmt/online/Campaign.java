package dmmt.online;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.model.DmProject;
import dmmt.online.dice.DiceDesigns;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** A campaign: players, actors and control links; independent of projects and maps. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class Campaign {
    public static final String DEFAULT_SYSTEM = "Daggerheart";
    /** Game systems offered when creating a campaign. */
    public static final List<String> SYSTEMS = List.of(DEFAULT_SYSTEM);
    public static final String DEFAULT_DM_COLOR = "#e53935";
    public static final List<String> PLAYER_COLORS = List.of(
            "#2979ff", "#00c853", "#ffd600", "#ff9100", "#aa00ff", "#00e5ff", "#ff4081", "#ffffff");

    /** Most Fear tokens the GM can hold; the browser overlay and DM overlay both show at most this many. */
    public static final int MAX_FEAR = 12;

    @Builder.Default
    private int schemaVersion = 1;
    @Builder.Default
    private String id = UUID.randomUUID().toString();
    private String name;
    /** Game system label; informational for now ({@link #DEFAULT_SYSTEM} is the only supported one). */
    @Builder.Default
    private String system = DEFAULT_SYSTEM;
    @Builder.Default
    private List<Player> players = new ArrayList<>();
    @Builder.Default
    private List<Actor> actors = new ArrayList<>();
    /** Actor folder paths ("a/b"), kept so empty folders survive. */
    @Builder.Default
    private List<String> actorFolders = new ArrayList<>();
    /** Individual regular tokens (companions, summons) a player may move besides their actors. */
    @Builder.Default
    private List<TokenLink> controlledTokens = new ArrayList<>();

    /** Fear tokens the GM currently holds, 0 to {@link #MAX_FEAR}; missing in older files means 0. */
    private int fear;

    @Builder.Default
    private String dmDomainCardView = "card";

    @Builder.Default
    private String dmColor = DEFAULT_DM_COLOR;

    /** The DM's table switch for the physical (3D tray) dice; on unless the DM turned it off. */
    @Builder.Default
    private boolean physicalDice = true;

    @Builder.Default
    private List<Countdown> countdowns = new ArrayList<>();

    /**
     * The open Tag Team Rolls of the session, in their wire shape (map state key {@code tagTeams}, {@code TagTeamService}); a new
     * session and the end of a scene clear them.
     */
    @Builder.Default
    private List<ObjectNode> tagTeams = new ArrayList<>();

    /**
     * The open Group Action Rolls of the session, with their hidden Difficulty ({@code GroupActionService}; map state key
     * {@code groupActions} without it); a new session and the end of a scene clear them.
     */
    @Builder.Default
    private List<ObjectNode> groupActions = new ArrayList<>();

    /**
     * The open Reaction Roll the DM asked for (at most one), with its hidden Difficulty and the rolls recorded for it
     * ({@code ReactionRollService}; map state key {@code reactionRolls} without the Difficulty); a new session and the end of a
     * scene clear it.
     */
    @Builder.Default
    private List<ObjectNode> reactionRolls = new ArrayList<>();

    /**
     * The potions being brewed ({@code PotionService}): each linked to the countdown that tracks it
     * ({@code {countdownId, actorId, name, recipe, difficulty, kit}}), published as the map state key {@code potionProjects}.
     * The project ends when its countdown reaches 0 (the potion is handed out) or is deleted.
     */
    @Builder.Default
    private List<ObjectNode> potionProjects = new ArrayList<>();

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Countdown(String id, String name, int initialValue, int value) {
        public Countdown {
            if (!CampaignStore.safeId(id)) throw new IllegalArgumentException("Invalid countdown id.");
            if (name == null || name.isBlank() || name.trim().length() > 100
                    || name.codePoints().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("Countdown name must be 1-100 characters without control characters.");
            }
            if (initialValue < 0 || value < 0 || value > initialValue) {
                throw new IllegalArgumentException("Countdown values must be between 0 and the initial value.");
            }
            name = name.trim();
        }

        public Countdown step(int delta) {
            if (delta != -1 && delta != 1) throw new IllegalArgumentException("Step must be -1 or 1.");
            return new Countdown(id, name, initialValue, (int) Math.max(0, Math.min(initialValue, (long) value + delta)));
        }
    }

    public void setFear(int fear) {
        this.fear = Math.max(0, Math.min(MAX_FEAR, fear));
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Player {
        @Builder.Default
        private String id = UUID.randomUUID().toString();
        private String name;
        /** Retained for old campaign round-tripping; chat names are derived from enabled actors. */
        @Builder.Default
        private String chatIdentity = "";
        @Builder.Default
        private String domainCardView = "card";
        /** The player's dice on the physical dice tray; null until they choose (then {@link DiceDesigns#DEFAULT}). */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private DiceDesigns diceDesigns;
        /**
         * The player's browser settings ("dmmt." keys of the browser's local storage), kept here so they survive the
         * session URL changing (a new tunnel address is a new origin with empty storage). See {@link BrowserSettings}.
         */
        @Builder.Default
        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        private Map<String, String> browserSettings = new TreeMap<>();
        private String color;
        /** {@code argon2id$m$t$p$saltB64$hashB64}; absent until configured, even empty passwords are hashed. */
        private String passwordHash;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Actor {
        @Builder.Default
        private String id = UUID.randomUUID().toString();
        private String name;
        private String ownerId;
        /** Disabled actors remain assigned but do not participate in player actions or automation. */
        private boolean disabled;
        /** DM-created testing actor; never granted by browser sheet data. */
        private boolean testingCharacter;
        /** sha256 hex of the re-encoded PNG in {@code artwork/}; {@code null} when none. */
        private String artwork;
        private ActorArtwork tokenArtwork;
        /** DM-owned character light override; independent of the player's inventory and individual map tokens. */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private ActorLightSettings equipmentLightSettings;
        /** Folder path ("a/b") in the DM's actor tree; empty or {@code null} for the root. */
        private String folder;
    }

    /** {@code ownerOnly} is {@code null} in overrides saved before it existed: the equipped weapon's value then holds. */
    public record ActorLightSettings(double rangeTiles, String color, double brightness, boolean enabled,
                                    boolean castsShadows, DmProject.RevealMode revealMode,
                                    double flicker, double flickerSpeed, Boolean ownerOnly) {
        public ActorLightSettings(double rangeTiles, String color, double brightness, boolean enabled,
                                  boolean castsShadows, DmProject.RevealMode revealMode, double flicker, double flickerSpeed) {
            this(rangeTiles, color, brightness, enabled, castsShadows, revealMode, flicker, flickerSpeed, false);
        }

        public ActorLightSettings {
            if (!Double.isFinite(rangeTiles) || rangeTiles < 0.1 || rangeTiles > 10000)
                throw new IllegalArgumentException("Light radius must be between 0.1 and 10000 tiles.");
            if (color == null || !color.matches("#[0-9a-fA-F]{6}"))
                throw new IllegalArgumentException("Light color must use #RRGGBB.");
            if (!Double.isFinite(brightness) || brightness < 0 || brightness > 1)
                throw new IllegalArgumentException("Light brightness must be between 0 and 1.");
            if (revealMode == null) throw new IllegalArgumentException("Choose a light fog reveal mode.");
            if (!Double.isFinite(flicker) || flicker < 0 || flicker > 1)
                throw new IllegalArgumentException("Light flicker must be between 0 and 1.");
            if (!Double.isFinite(flickerSpeed) || flickerSpeed < 0.05 || flickerSpeed > 20)
                throw new IllegalArgumentException("Light flicker speed must be between 0.05 and 20.");
        }

        public static ActorLightSettings from(DmProject.LightSource light, double pixelsPerCell) {
            var animation = light.getFlicker();
            return new ActorLightSettings(light.getRange() / pixelsPerCell, light.getColor(), light.getIntensity(),
                    light.isEnabled(), light.isCastsShadows(),
                    light.getRevealMode() == null ? DmProject.RevealMode.WHILE_LIT : light.getRevealMode(),
                    animation != null && animation.isEnabled() ? animation.getStrength() : 0,
                    animation == null ? 1.5 : Math.max(0.05, animation.getSpeed()), light.isOwnerOnly());
        }

        public void applyTo(DmProject.LightSource light, double pixelsPerCell) {
            light.setRange(rangeTiles * pixelsPerCell);
            light.setColor(color);
            light.setIntensity(brightness);
            light.setEnabled(enabled);
            light.setCastsShadows(castsShadows);
            light.setRevealMode(revealMode);
            if (ownerOnly != null) light.setOwnerOnly(ownerOnly);
            light.setFlicker(DmProject.Flicker.builder().enabled(flicker > 0)
                    .strength(flicker).speed(flickerSpeed).build());
        }
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ActorArtwork {
        private String source;
        private String color;
        @Builder.Default
        private double sizeTiles = 1;
        @Builder.Default
        private double zoom = 1;
        @Builder.Default
        private double centerX = .5;
        @Builder.Default
        private double centerY = .5;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class TokenLink {
        private String playerId;
        private String mapId;
        private String tokenId;
    }

    public Player player(String playerId) {
        return playerId == null ? null : players.stream().filter(p -> playerId.equals(p.getId())).findFirst().orElse(null);
    }

    /** The actor of that id; never one with the party inventory's reserved sheet id ({@code party-inventory}). */
    public Actor actor(String actorId) {
        return actorId == null || PartyInventory.is(actorId) ? null : actors.stream().filter(a -> actorId.equals(a.getId())).findFirst().orElse(null);
    }

    public boolean ensureAccountColors() {
        boolean changed = false;
        if (dmColor == null || dmColor.isBlank()) {
            dmColor = DEFAULT_DM_COLOR;
            changed = true;
        }
        for (Player player : players) {
            if (player.getColor() != null && !player.getColor().isBlank()) continue;
            String next = PLAYER_COLORS.stream().min(Comparator.comparingLong(color ->
                    players.stream().filter(p -> color.equalsIgnoreCase(p.getColor())).count()
                            + (color.equalsIgnoreCase(dmColor) ? 1 : 0))).orElseThrow();
            player.setColor(next);
            changed = true;
        }
        return changed;
    }
}
