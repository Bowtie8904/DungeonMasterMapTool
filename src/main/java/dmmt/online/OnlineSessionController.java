package dmmt.online;

import dmmt.log.Log;
import dmmt.log.Timings;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.audio.AudioEngine;
import dmmt.audio.AudioLibraryService;
import dmmt.model.DmProject;
import dmmt.model.TokenConditionIcons;
import dmmt.model.Tuning;
import dmmt.service.JsonMappers;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.util.Duration;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/** Application-side owner of the optional Online Play session: starts the host and publishes the map state. */
public final class OnlineSessionController implements OnlineSessionServer.Host {
    private static final Log LOG = Log.of(OnlineSessionController.class);
    private static final ObjectMapper MAPPER = JsonMappers.MAPPER;
    public record PlayerMap(DmProject project, Path projectFile, String mapId, String levelId,
                            String mapName, boolean showGrid) {
        public String key() {
            return mapId + "/" + levelId;
        }
    }

    /** What the controller needs from the running application; all calls happen on the JavaFX thread. */
    public interface App {
        DmProject project();

        /** The physical dice of the table for the DM view and the player screen (throws, streamed frames, table off); host threads. */
        default void diceTray(JsonNode message) { }

        /** Whether the DM view or the player screen shows the dice, so a player page streams their motion. */
        default boolean dmDiceWanted() { return false; }

        /** Whether the DM app simulates the dice itself and reports the faces it reads (see OnlineSessionServer.Host#dmDiceReady); any thread. */
        default boolean dmDiceReady() { return false; }

        Path projectFile();

        /** Stable id of the open map (manifest id for multilevel maps, otherwise the project id). */
        String mapId();

        /** Stable id of the open level (the project id for single-level maps). */
        String levelId();

        String mapName();

        /** Whether the DM's player-grid toggle is on; browsers only draw the grid when it is. */
        boolean showGrid();

        /** The default map for online players without an explicit location; normally the open DM map. */
        default PlayerMap playerMap() {
            return new PlayerMap(project(), projectFile(), mapId(), levelId(), mapName(), showGrid());
        }

        /** Every map online players are on, including {@link #playerMap()}. */
        default List<PlayerMap> playerMaps() {
            return List.of(playerMap());
        }

        /** Player id to {@link PlayerMap#key()} for players placed on a map other than the default one. */
        default Map<String, String> playerMapAssignments() {
            return Map.of();
        }

        /** Applies an already validated move with undo history. */
        void applyMove(String tokenId, double x, double y);
        void applyRotation(String tokenId, double rotationDeg);
        void togglePortal(DmProject.Interactable portal);

        /** Switches a map light (not one carried by a token) on or off. */
        default void toggleLight(DmProject.LightSource light) {
            light.setEnabled(!light.isEnabled());
        }

        void applyOverlay(String id, DmProject.OverlayShape shape);

        private void requireOpenMap(DmProject target) {
            if (target != project()) {
                throw new IllegalStateException("Player map actions require a separate map handler");
            }
        }

        /** Applies a validated player action to {@code target}, which is the open map or a map players are on. */
        default void applyPlayerMove(DmProject target, String tokenId, double x, double y) {
            requireOpenMap(target);
            applyMove(tokenId, x, y);
        }
        default void applyPlayerRotation(DmProject target, String tokenId, double rotationDeg) {
            requireOpenMap(target);
            applyRotation(tokenId, rotationDeg);
        }
        default void togglePlayerPortal(DmProject target, DmProject.Interactable portal) {
            requireOpenMap(target);
            togglePortal(portal);
        }
        default void togglePlayerLight(DmProject target, DmProject.LightSource light) {
            requireOpenMap(target);
            toggleLight(light);
        }
        default void applyPlayerOverlay(DmProject target, String id, DmProject.OverlayShape shape) {
            requireOpenMap(target);
            applyOverlay(id, shape);
        }

        /** A map players are on was changed outside the DM editor (no-op for the open map). */
        default void playerStateChanged(DmProject changed) { }
        default void beforeStop() throws IOException { }

        void measurementsChanged();

        void status(String text);

        /** The DM's audio engine, or {@code null} when audio is off or mirrors another machine. */
        AudioEngine audioEngine();

        AudioLibraryService audioLibrary();

        /** Something about the session changed (roster, running state, messages). */
        void changed();
        default void actorResourcesChanged() { }
        /** The open Tag Team Rolls changed ({@code teams}: their wire shape); runs on the JavaFX thread. */
        default void tagTeamsChanged(JsonNode teams) { }
        /** The open Group Action Rolls changed ({@code groups}: their wire shape with the hidden Difficulty); runs on the JavaFX thread. */
        default void groupActionsChanged(JsonNode groups) { }
        /** The open Reaction Roll changed ({@code reactions}: their wire shape with the hidden Difficulty); runs on the JavaFX thread. */
        default void reactionRollsChanged(JsonNode reactions) { }
        default void actorLightSettingsChanged(String campaignId, String actorId, Campaign.ActorLightSettings settings) { }
        default void equipmentLightRevealChanged(DmProject project, String lightId) { }

        /**
         * Sets an adversary token's marked HP and defeat on the open map (Apply damage and its Undo on the DM chat page), as
         * one undo step of the DM editor; runs on the JavaFX thread.
         */
        default void setAdversaryHp(String tokenId, int markedHp, int markedStress, boolean dead) {
            project().getTokens().stream().filter(t -> tokenId.equals(t.getId())).findFirst().ifPresent(token -> {
                var state = token.getAdversaryState() == null
                        ? new dmmt.model.DaggerheartAdversary.CombatState(0, 0, 0, false) : token.getAdversaryState();
                state.setMarkedHp(markedHp);
                state.setMarkedStress(markedStress);
                state.setDead(dead);
                token.setAdversaryState(state);
            });
        }
    }

    private final Path root;
    private final CampaignStore store;
    private final App app;
    private final OnlineStateBuilder builder = new OnlineStateBuilder();
    private final Deque<JsonNode> chatTail = new ArrayDeque<>();
    private OnlineSessionServer server;
    private AssetRegistry assets;
    private Campaign campaign;
    private Timeline timer;
    /** Measures how long work posted to the JavaFX thread waits, as player map commands do (see {@link #startQueueProbe}). */
    private java.util.concurrent.ScheduledExecutorService queueProbe;
    private int weatherSeed;
    private OnlineAudioSync audioSync;
    private boolean audioStreaming = Tuning.ONLINE_AUDIO_STREAMING.get();
    private Boolean audioPublishedEnabled;
    private final Map<String, SheetSnapshot> sheetSnapshots = new HashMap<>();
    private final AtomicBoolean resourceRefreshPending = new AtomicBoolean();

    private record SheetSnapshot(String json, JsonNode sheet) { }

    public OnlineSessionController(Path root, App app) {
        this.root = root;
        this.store = new CampaignStore(root);
        this.app = app;
    }

    private Supplier<Path> compendiumDirectory = () -> null;

    public void setCompendiumDirectory(Supplier<Path> supplier) {
        this.compendiumDirectory = supplier;
    }

    @Override
    public Path compendiumDirectory() {
        return compendiumDirectory.get();
    }

    private Consumer<ShippedCatalogs.Listener> catalogPreparation = listener -> { };

    /** What {@link #prepareCatalogs} runs: brings the catalog folder up to date, reporting progress (see ShippedCatalogs). */
    public void setCatalogPreparation(Consumer<ShippedCatalogs.Listener> preparation) {
        this.catalogPreparation = preparation;
    }

    /**
     * Brings the catalog folder up to date before {@link #start}; call it off the JavaFX thread (the first start of a fresh
     * install copies every catalog file). Later {@link #compendiumDirectory()} reads in the same run return at once.
     */
    public void prepareCatalogs(ShippedCatalogs.Listener listener) {
        catalogPreparation.accept(listener);
    }

    public CampaignStore store() {
        return store;
    }

    public Campaign campaign() {
        return campaign;
    }

    public boolean running() {
        return server != null && server.isRunning();
    }

    public boolean paused() {
        return server != null && server.isPaused();
    }

    public OnlineSessionServer server() {
        return server;
    }

    public String mapKey() {
        return app.mapId() + "/" + app.levelId();
    }

    public synchronized void start(Campaign selected) throws IOException {
        if (running()) {
            return;
        }
        campaign = selected;
        sheetSnapshots.clear();
        audioPublishedEnabled = null;
        audioSync = null;
        weatherSeed = new SecureRandom().nextInt();
        assets = new AssetRegistry(root.resolve(".cache"), Tuning.ONLINE_MAX_IMAGE_EDGE.get(), store);
        OnlineSessionServer.Config config = new OnlineSessionServer.Config(Tuning.ONLINE_PORT.get(),
                Tuning.ONLINE_SESSION_NAME.get(), Tuning.ONLINE_MAX_PLAYERS.get(),
                Tuning.ONLINE_MAX_MESSAGE_BYTES.get(), Tuning.ONLINE_CHANGE_LOG_SIZE.get(),
                Tuning.ONLINE_MAX_DICE.get(), Tuning.ONLINE_LOGIN_MAX_FAILURES.get(),
                Tuning.ONLINE_LOGIN_LOCKOUT_SECONDS.get());
        server = new OnlineSessionServer(config, campaign, store, assets, this);
        server.start();
        server.setDmDiceWanted(app.dmDiceWanted());
        publishNow();
        skipTicks = 0;
        timer = new Timeline(new KeyFrame(Duration.millis(TICK_MS), e -> {
            if (skipTicks > 0) {
                skipTicks--;
                return;
            }
            long started = System.nanoTime();
            publishNow();
            publishAudio();
            skipTicks = backoffTicks((System.nanoTime() - started) / 1_000_000L);
        }));
        timer.setCycleCount(Timeline.INDEFINITE);
        timer.play();
        startQueueProbe();
        app.status("Online session started for campaign '" + campaign.getName() + "' on port " + server.port() + ".");
        app.changed();
    }

    /**
     * Every 100 ms posts an empty task to the JavaFX thread and records how long it waited there ("fx queue delay"): the
     * delay a player's token move or ping sees before the host starts on it. One probe is in flight at a time.
     */
    private void startQueueProbe() {
        var probe = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "online-fx-probe");
            thread.setDaemon(true);
            return thread;
        });
        var inFlight = new java.util.concurrent.atomic.AtomicBoolean();
        probe.scheduleWithFixedDelay(() -> {
            if (!inFlight.compareAndSet(false, true)) return;
            long posted = Timings.start();
            Platform.runLater(() -> {
                Timings.record("fx queue delay", posted);
                inFlight.set(false);
            });
        }, 100, 100, java.util.concurrent.TimeUnit.MILLISECONDS);
        queueProbe = probe;
    }

    public synchronized void stop() {
        if (server != null) {
            try {
                app.beforeStop();
            } catch (IOException ex) {
                app.status("Online Play: could not save the players' map; session remains running: " + ex.getMessage());
                return;
            }
        }
        if (timer != null) {
            timer.stop();
            timer = null;
        }
        if (queueProbe != null) {
            queueProbe.shutdownNow();
            queueProbe = null;
        }
        if (server != null) {
            server.stop();
            server = null;
        }
        sheetSnapshots.clear();
        app.changed();
    }

    public void setPaused(boolean paused) {
        if (server != null) {
            server.setPaused(paused);
            publishNow();
            app.changed();
        }
    }

    /** The DM's table switch for physical (3D tray) dice of {@code c}; the hosted campaign's players get the change at once. */
    public void setPhysicalDice(Campaign c, boolean enabled) throws IOException {
        if (server != null && c == campaign) server.setPhysicalDice(enabled);
        else {
            c.setPhysicalDice(enabled);
            try {
                store.save(c);
            } catch (IOException e) {
                c.setPhysicalDice(!enabled);
                throw e;
            }
        }
    }

    /** Persists the campaign after the DM edited it and refreshes the running session. */
    public void campaignEdited(Campaign edited) throws IOException {
        store.save(edited);
        if (server != null && edited == campaign) {
            server.setCampaign(edited);
            publishNow();
        }
    }

    private Campaign lightCampaign(String campaignId) throws IOException {
        if (running()) {
            if (campaign == null || !campaign.getId().equals(campaignId))
                throw new IllegalArgumentException("The hosted campaign changed; reopen the token menu.");
            return campaign;
        }
        return store.load(campaignId);
    }

    public Campaign.ActorLightSettings actorLightSettings(String campaignId, String actorId) throws IOException {
        var actor = lightCampaign(campaignId).actor(actorId);
        if (actor == null) throw new IllegalArgumentException("This character no longer exists in its campaign.");
        return actor.getEquipmentLightSettings();
    }

    /** Saves the DM's character-wide override, without changing any player-owned sheet or manual token light. */
    public void setActorLightSettings(String campaignId, String actorId, Campaign.ActorLightSettings settings) throws IOException {
        Campaign edited = lightCampaign(campaignId);
        var updates = new ArrayList<EquipmentLightUpdate>();
        synchronized (running() ? server : store) {
            var actor = edited.actor(actorId);
            if (actor == null) throw new IllegalArgumentException("This character no longer exists in its campaign.");
            prepareActorLights(app.project(), edited, actorId, settings, updates);
            for (var players : app.playerMaps())
                if (players.project() != app.project())
                    prepareActorLights(players.project(), edited, actorId, settings, updates);
            var previous = actor.getEquipmentLightSettings();
            actor.setEquipmentLightSettings(settings);
            try {
                store.save(edited);
            } catch (IOException ex) {
                actor.setEquipmentLightSettings(previous);
                throw ex;
            }
        }
        for (var update : updates) {
            var before = update.token().getEquipmentLight();
            if (before != null && update.light() != null && before.getRevealMode() != update.light().getRevealMode())
                app.equipmentLightRevealChanged(update.project(), before.getId());
            update.token().setEquipmentLight(update.light());
        }
        app.actorLightSettingsChanged(campaignId, actorId, settings);
        for (var project : updates.stream().map(EquipmentLightUpdate::project).distinct().toList())
            app.playerStateChanged(project);
        if (running()) publishNow();
        app.changed();
    }

    private record EquipmentLightUpdate(DmProject project, DmProject.TokenInstance token, DmProject.LightSource light) { }

    private void prepareActorLights(DmProject project, Campaign source, String actorId,
                                    Campaign.ActorLightSettings settings, List<EquipmentLightUpdate> updates) throws IOException {
        if (project == null) return;
        JsonNode sheet = sheetSnapshot(source.getId(), actorId);
        for (var token : project.getTokens()) {
            var actor = OnlineStateBuilder.actorOf(token, source);
            if (actor == null || !actorId.equals(actor.getId())) continue;
            var prepared = DmProject.TokenInstance.builder().id(token.getId()).x(token.getX()).y(token.getY()).build();
            ActorEquipmentLights.synchronize(prepared, sheet, project.getMap().getGrid().getPixelsPerCell(), settings);
            updates.add(new EquipmentLightUpdate(project, token, prepared.getEquipmentLight()));
        }
    }

    public void renameActor(Campaign edited, Campaign.Actor actor, String name) throws IOException {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("Enter a name.");
        if (running()) {
            if (edited != campaign) throw new IllegalArgumentException("The hosted campaign changed; reopen the actor menu.");
            server.renameActor(actor.getId(), name);
            publishNow();
        } else {
            String stored = store.loadSheet(edited.getId(), actor.getId());
            ObjectNode sheet = stored == null ? null : (ObjectNode) MAPPER.readTree(stored);
            if (sheet != null) SheetService.setSheetName(sheet, name);
            store.renameActor(edited, actor, name, sheet);
            campaignChanged(edited);
        }
    }

    /** Saves a regular map token's movement grant without changing its reusable definition. */
    public void setTokenControl(Campaign edited, String mapId, String tokenId, String playerId,
                                boolean enabled) throws IOException {
        if (edited == null || edited.player(playerId) == null)
            throw new IllegalArgumentException("Select an existing campaign player.");
        if (running() && edited != campaign)
            throw new IllegalArgumentException("The hosted campaign changed; reopen the token menu.");
        DmProject project = app.project();
        DmProject.TokenInstance token = project == null ? null : project.getTokens().stream()
                .filter(t -> t.getId().equals(tokenId)).findFirst().orElse(null);
        if (token == null || !app.mapId().equals(mapId) || token.getActorId() != null)
            throw new IllegalArgumentException("The map or token changed; reopen the token menu.");
        var previous = edited.getControlledTokens();
        var next = new ArrayList<>(previous);
        next.removeIf(link -> mapId.equals(link.getMapId()) && tokenId.equals(link.getTokenId())
                && playerId.equals(link.getPlayerId()));
        if (enabled)
            next.add(new Campaign.TokenLink(playerId, mapId, tokenId));
        edited.setControlledTokens(next);
        try {
            store.save(edited);
        } catch (IOException ex) {
            edited.setControlledTokens(previous);
            throw ex;
        }
        if (running()) publishNow();
        app.changed();
    }

    /** Fear tokens the GM holds in the hosted campaign; 0 when no session runs. */
    public int fear() {
        return running() && campaign != null ? campaign.getFear() : 0;
    }

    /** Changes the hosted campaign's Fear by {@code delta} (clamped), saves it and shows it to the players. */
    public void adjustFear(int delta) {
        if (!running() || campaign == null) {
            return;
        }
        synchronized (server) {
            int before = campaign.getFear();
            campaign.setFear(before + delta);
            if (campaign.getFear() == before) return;
            try {
                store.save(campaign);
            } catch (IOException ex) {
                campaign.setFear(before);
                app.status("Online Play: could not save the Fear count: " + ex.getMessage());
                return;
            }
        }
        publishNow();
        app.changed();
    }

    /** Ends the current scene: refreshes per-scene uses and removes scene effects on every campaign sheet. */
    public void endScene() {
        if (!running()) return;
        String problem = server.endScene();
        app.status(problem == null ? "Online Play: scene ended." : "Online Play: " + problem);
    }

    /** Starts a new play session: also refreshes per-session uses, effects and session resource pools. */
    public void newSession() {
        if (!running()) return;
        String problem = server.newSession();
        app.status(problem == null ? "Online Play: new session started." : "Online Play: " + problem);
    }

    /** Rolls the GM's Fear for a short or long rest, adds it and announces it in chat. */
    public void restFear(boolean longRest) {
        if (!running()) return;
        String problem = server.restFear(longRest);
        app.status(problem == null ? "Online Play: " + (longRest ? "long" : "short") + " rest Fear rolled." : "Online Play: " + problem);
    }

    public boolean audioStreaming() {
        return audioStreaming;
    }

    public void addCountdown(String name, int initialValue) throws IOException {
        requireCountdownHost();
        synchronized (server) {
            var countdown = new Campaign.Countdown(UUID.randomUUID().toString(), name, initialValue, initialValue);
            var next = new ArrayList<>(campaign.getCountdowns());
            next.add(countdown);
            saveCountdowns(next);
        }
    }

    /** Steps a countdown through the session, which hands out a potion project's potion at 0 (PotionService). */
    public void stepCountdown(String id, int delta) throws IOException {
        requireCountdownHost();
        server.stepCountdown(id, delta);
    }

    /** Deletes a countdown through the session, which ends a potion project it tracks (PotionService). */
    public void deleteCountdown(String id) throws IOException {
        requireCountdownHost();
        server.deleteCountdown(id);
    }

    private void requireCountdownHost() {
        if (!running() || campaign == null) throw new IllegalStateException("No online campaign is being hosted.");
    }

    private void saveCountdowns(List<Campaign.Countdown> next) throws IOException {
        var previous = campaign.getCountdowns();
        campaign.setCountdowns(next);
        try {
            store.save(campaign);
        } catch (IOException ex) {
            campaign.setCountdowns(previous);
            throw ex;
        }
        publishNow();
        app.changed();
    }

    public void setAudioStreaming(boolean enabled) {
        audioStreaming = enabled;
        publishAudio();
        app.changed();
    }

    private void publishAudio() {
        OnlineSessionServer current = server;
        if (current == null) {
            return;
        }
        AudioEngine engine = app.audioEngine();
        AudioLibraryService library = app.audioLibrary();
        boolean enabled = audioStreaming && engine != null && library != null && assets != null;
        try {
            if (!enabled) {
                if (!Boolean.FALSE.equals(audioPublishedEnabled)) {
                    audioPublishedEnabled = false;
                    audioSync = null;
                    current.publishAudio(new ObjectMapper().createObjectNode()
                            .put("enabled", false));
                }
                return;
            }
            if (audioSync == null || !Boolean.TRUE.equals(audioPublishedEnabled)) {
                audioSync = new OnlineAudioSync(engine, library, assets);
                audioPublishedEnabled = true;
            }
            ObjectNode body = audioSync.changeOrResync(System.currentTimeMillis(), 5000);
            if (body != null) {
                body.put("enabled", true);
                current.publishAudio(body);
            }
        } catch (RuntimeException ex) {
            // Audio is optional; a broken library entry must not disturb the map session.
            LOG.warn("Could not publish the audio state to the online session", ex);
        }
    }

    public String inviteLink() {
        if (!running()) {
            return "";
        }
        return "http://" + localAddress() + ":" + server.port() + "/";
    }

    private static String localAddress() {
        try {
            return InetAddress.getLocalHost().getHostAddress();
        } catch (IOException ex) {
            return "localhost";
        }
    }

    private static final int TICK_MS = 250;
    private int skipTicks;

    /** Ticks to skip so the periodic rebuild uses at most ~20% of the UI thread, capped at a 1 s interval. */
    static int backoffTicks(long tickMillis) {
        long idle = tickMillis * 5 - TICK_MS;
        return (int) Math.max(0, Math.min(3, (idle + TICK_MS - 1) / TICK_MS));
    }

    public void publishNow() {
        OnlineSessionServer current = server;
        PlayerMap primary = app.playerMap();
        if (current == null || primary.project() == null || campaign == null) {
            return;
        }
        long begun = Timings.start();
        try {
            var maps = new LinkedHashMap<String, PlayerMap>();
            maps.put(primary.key(), primary);
            for (PlayerMap map : app.playerMaps()) {
                if (map.project() != null) maps.putIfAbsent(map.key(), map);
            }
            var states = new LinkedHashMap<String, ObjectNode>();
            boolean openPublished = false;
            for (PlayerMap map : maps.values()) {
                DmProject project = map.project();
                openPublished |= project == app.project();
                if (ActorTokenArtwork.synchronize(project, campaign, store)) {
                    app.playerStateChanged(project);
                    app.changed();
                }
                var actorSheets = synchronizeActorConditions(project);
                OnlineStateBuilder.Context ctx = new OnlineStateBuilder.Context(map.mapId(), map.levelId(),
                        map.mapName(), map.projectFile(), weatherSeed, current.isPaused(), map.showGrid());
                states.put(map.key(), builder.build(project, ctx, campaign, assets, List.copyOf(chatTail),
                        actorSheets));
            }
            if (!openPublished && app.project() != null) synchronizeActorConditions(app.project());
            Timings.record("fx publish: build " + states.size() + " map state(s)", begun);
            current.publishMaps(states, app.playerMapAssignments(), primary.key(), app.mapId() + "/" + app.levelId());
        } catch (IOException | RuntimeException ex) {
            app.status("Online Play: could not publish the map state: " + ex.getMessage());
        } finally {
            Timings.record("fx publish: total", begun);
        }
    }

    /** The map the given player currently sees, or null when it is no longer available. */
    private PlayerMap playerMapFor(String playerId) {
        OnlineSessionServer current = server;
        String key = current == null ? null : current.mapKeyOf(playerId);
        if (key == null) return null;
        for (PlayerMap map : app.playerMaps()) {
            if (key.equals(map.key())) return map;
        }
        PlayerMap primary = app.playerMap();
        return key.equals(primary.key()) ? primary : null;
    }

    private static boolean sameMap(PlayerMap map, String mapId, String levelId) {
        return map != null && map.mapId().equals(mapId) && map.levelId().equals(levelId);
    }

    public void inheritActorConditions(Campaign source, DmProject.TokenInstance token) throws IOException {
        Campaign.Actor actor = OnlineStateBuilder.actorOf(token, source);
        if (actor == null) return;
        JsonNode sheet = sheetSnapshot(source.getId(), actor.getId());
        if (sheet != null) {
            var conditions = OnlineTokenConditions.actorConditions(sheet);
            if (!Objects.equals(token.getConditions(), conditions)) {
                token.setConditions(conditions);
            }
        }
        ActorEffectMarkers.synchronizeSize(token, sheet);
    }

    public void inheritActorConditions(Campaign source, DmProject.TokenInstance token, double pixelsPerCell) throws IOException {
        inheritActorConditions(source, token);
        var actor = OnlineStateBuilder.actorOf(token, source);
        if (actor != null)
            ActorEquipmentLights.synchronize(token, sheetSnapshot(source.getId(), actor.getId()), pixelsPerCell,
                    actor.getEquipmentLightSettings());
    }

    /** Refreshes derived lights when opening a map, including before Online Play starts. */
    public void refreshEquipmentLights(DmProject project) throws IOException {
        var tokens = project.getTokens().stream().filter(token -> token.getCampaignId() != null && token.getActorId() != null).toList();
        if (tokens.isEmpty()) return;
        var available = store.list().stream().map(CampaignStore.Summary::id).collect(Collectors.toSet());
        var campaigns = new HashMap<String, Campaign>();
        var sheets = new HashMap<String, JsonNode>();
        for (var token : tokens) {
            if (!available.contains(token.getCampaignId())) continue;
            Campaign source = campaigns.get(token.getCampaignId());
            if (source == null) {
                source = store.load(token.getCampaignId());
                campaigns.put(source.getId(), source);
            }
            var actor = source.actor(token.getActorId());
            String key = source.getId() + ":" + token.getActorId();
            if (!sheets.containsKey(key)) {
                String saved = actor == null ? null : store.loadSheet(source.getId(), actor.getId());
                sheets.put(key, saved == null ? null : MAPPER.readTree(saved));
            }
            ActorEquipmentLights.synchronize(token, sheets.get(key), project.getMap().getGrid().getPixelsPerCell(),
                    actor == null ? null : actor.getEquipmentLightSettings());
            ActorEffectMarkers.synchronizeSize(token, sheets.get(key));
        }
    }

    private Map<String, JsonNode> synchronizeActorConditions(DmProject project) throws IOException {
        var sheets = new HashMap<String, JsonNode>();
        for (var token : project.getTokens()) {
            Campaign.Actor actor = OnlineStateBuilder.actorOf(token, campaign);
            if (actor == null) {
                boolean light = ActorEquipmentLights.synchronize(token, null, project.getMap().getGrid().getPixelsPerCell());
                if (ActorEffectMarkers.synchronizeSize(token, null) | light) {
                    app.playerStateChanged(project);
                    app.changed();
                }
                continue;
            }
            if (!sheets.containsKey(actor.getId())) {
                sheets.put(actor.getId(), sheetSnapshot(campaign.getId(), actor.getId()));
            }
            JsonNode sheet = sheets.get(actor.getId());
            boolean light = ActorEquipmentLights.synchronize(token, sheet, project.getMap().getGrid().getPixelsPerCell(),
                    actor.getEquipmentLightSettings());
            if (ActorEffectMarkers.synchronizeSize(token, sheet) | light) {
                app.playerStateChanged(project);
                app.changed();
            }
            if (sheet != null) {
                var conditions = OnlineTokenConditions.actorConditions(sheet);
                if (!Objects.equals(token.getConditions(), conditions)) {
                    token.setConditions(conditions);
                    app.playerStateChanged(project);
                }
            }
        }
        return sheets;
    }

    private JsonNode sheetSnapshot(String campaignId, String actorId) throws IOException {
        String key = campaignId + ":" + actorId;
        long reading = Timings.start();
        // Without the store's lock: the publish tick must not wait behind a player's save.
        String saved = store.readSheetUnlocked(campaignId, actorId);
        Timings.record("fx sheet read", reading);
        if (saved == null) {
            sheetSnapshots.remove(key);
            return null;
        }
        SheetSnapshot previous = sheetSnapshots.get(key);
        if (previous != null && previous.json().equals(saved)) return previous.sheet();
        JsonNode sheet = MAPPER.readTree(saved);
        if (!(sheet instanceof ObjectNode)) throw new IOException("Invalid character sheet for " + actorId);
        sheetSnapshots.put(key, new SheetSnapshot(saved, sheet));
        return sheet;
    }

    @Override
    public CompletableFuture<OnlineSessionServer.MoveResult> mapPing(String playerId, String mapId, String levelId,
                                                                    double x, double y) {
        CompletableFuture<OnlineSessionServer.MoveResult> result = new CompletableFuture<>();
        Platform.runLater(() -> {
            if (result.isDone()) return;
            try {
                PlayerMap map = playerMapFor(playerId);
                if (!running() || paused() || !sameMap(map, mapId, levelId)) {
                    result.complete(OnlineSessionServer.MoveResult.rejected("Map changed or game paused"));
                    return;
                }
                if (!Double.isFinite(x) || !Double.isFinite(y) || map.project() == null
                        || campaign.getPlayers().stream().noneMatch(p -> playerId.equals(p.getId()))) {
                    result.complete(OnlineSessionServer.MoveResult.rejected("Invalid map ping"));
                    return;
                }
                var pings = map.project().getActivePings();
                if (pings.size() >= 256) pings.removeFirst();
                pings.add(DmProject.PingEvent.builder().x(x).y(y).createdAtMillis(System.currentTimeMillis())
                        .durationMillis(Tuning.PING_DURATION_MS.get()).build());
                publishNow();
                result.complete(OnlineSessionServer.MoveResult.accepted());
            } catch (RuntimeException ex) {
                app.status("Online map ping failed: " + ex.getMessage());
                result.complete(OnlineSessionServer.MoveResult.rejected("Map ping failed"));
            }
        });
        return result;
    }

    @Override
    public CompletableFuture<OnlineSessionServer.MoveResult> editDrawing(String playerId, JsonNode command) {
        CompletableFuture<OnlineSessionServer.MoveResult> result = new CompletableFuture<>();
        Platform.runLater(() -> {
            if (result.isDone()) return;
            try {
                PlayerMap map = playerMapFor(playerId);
                if (!running() || paused() || !sameMap(map, command.path("mapId").asText(),
                        command.path("levelId").asText())) {
                    throw new IllegalArgumentException("Map changed or game paused");
                }
                String id = command.path("id").asText("");
                DmProject project = map.project();
                DmProject.OverlayShape shape = OnlineDrawingEdits.prepare(project, campaign.getId(), playerId, command);
                app.applyPlayerOverlay(project, id, shape);
                publishNow();
                result.complete(OnlineSessionServer.MoveResult.accepted());
            } catch (IllegalArgumentException ex) {
                result.complete(OnlineSessionServer.MoveResult.rejected(ex.getMessage()));
            } catch (RuntimeException ex) {
                app.status("Online drawing failed: " + ex.getMessage());
                result.complete(OnlineSessionServer.MoveResult.rejected("Drawing failed"));
            }
        });
        return result;
    }

    @Override
    public CompletableFuture<OnlineSessionServer.MoveResult> togglePortal(String playerId, String id,
                                                                         String mapId, String levelId) {
        CompletableFuture<OnlineSessionServer.MoveResult> result = new CompletableFuture<>();
        Platform.runLater(() -> {
            if (result.isDone()) return;
            try {
                PlayerMap map = playerMapFor(playerId);
                if (!running() || paused() || !sameMap(map, mapId, levelId)) {
                    result.complete(OnlineSessionServer.MoveResult.rejected("Map changed or game paused"));
                    return;
                }
                DmProject project = map.project();
                DmProject.Interactable portal = project == null ? null : project.getInteractables().stream()
                        .filter(p -> id.equals(p.getId())).findFirst().orElse(null);
                if (portal == null || portal.isLocked()) {
                    result.complete(OnlineSessionServer.MoveResult.rejected(portal == null ? "Portal not found" : "locked"));
                    return;
                }
                app.togglePlayerPortal(project, portal);
                publishNow();
                result.complete(OnlineSessionServer.MoveResult.accepted());
            } catch (RuntimeException ex) {
                app.status("Online portal interaction failed: " + ex.getMessage());
                result.complete(OnlineSessionServer.MoveResult.rejected("Portal interaction failed"));
            }
        });
        return result;
    }

    /** A player switches a map light on or off; lights carried by tokens are not player controlled. */
    @Override
    public CompletableFuture<OnlineSessionServer.MoveResult> toggleLight(String playerId, String id,
                                                                        String mapId, String levelId) {
        CompletableFuture<OnlineSessionServer.MoveResult> result = new CompletableFuture<>();
        Platform.runLater(() -> {
            if (result.isDone()) return;
            try {
                PlayerMap map = playerMapFor(playerId);
                if (!running() || paused() || !sameMap(map, mapId, levelId)) {
                    result.complete(OnlineSessionServer.MoveResult.rejected("Map changed or game paused"));
                    return;
                }
                DmProject project = map.project();
                DmProject.LightSource light = project == null ? null : project.getLighting().getLights().stream()
                        .filter(l -> id.equals(l.getId())).findFirst().orElse(null);
                if (light == null) {
                    result.complete(OnlineSessionServer.MoveResult.rejected("Light not found"));
                    return;
                }
                app.togglePlayerLight(project, light);
                publishNow();
                result.complete(OnlineSessionServer.MoveResult.accepted());
            } catch (RuntimeException ex) {
                app.status("Online light interaction failed: " + ex.getMessage());
                result.complete(OnlineSessionServer.MoveResult.rejected("Light interaction failed"));
            }
        });
        return result;
    }

    @Override
    public CompletableFuture<OnlineSessionServer.MoveResult> rotateToken(String playerId, String tokenId,
                                                                         String mapId, String levelId, double rotationDeg) {
        CompletableFuture<OnlineSessionServer.MoveResult> result = new CompletableFuture<>();
        Platform.runLater(() -> {
            if (result.isDone()) return;
            try {
                PlayerMap map = playerMapFor(playerId);
                if (!running() || paused() || !sameMap(map, mapId, levelId)) {
                    result.complete(OnlineSessionServer.MoveResult.rejected("Map changed or game paused"));
                    return;
                }
                DmProject project = map.project();
                DmProject.TokenInstance token = project == null ? null : project.getTokens().stream()
                        .filter(t -> tokenId.equals(t.getId())).findFirst().orElse(null);
                String problem = !Double.isFinite(rotationDeg) ? "Invalid rotation"
                        : MoveValidator.checkControl(campaign, mapId, playerId, token);
                if (problem != null) {
                    result.complete(OnlineSessionServer.MoveResult.rejected(problem));
                    return;
                }
                app.applyPlayerRotation(project, tokenId, (rotationDeg % 360 + 360) % 360);
                publishNow();
                result.complete(OnlineSessionServer.MoveResult.accepted());
            } catch (RuntimeException ex) {
                app.status("Online rotation failed: " + ex.getMessage());
                result.complete(OnlineSessionServer.MoveResult.rejected("Rotation failed"));
            }
        });
        return result;
    }

    @Override
    public CompletableFuture<OnlineSessionServer.MoveResult> moveToken(String playerId, String tokenId, double x, double y) {
        return moveToken(playerId, tokenId, x, y, null);
    }

    private JsonNode actorSheet(DmProject.TokenInstance token) throws IOException {
        Campaign.Actor actor = token == null ? null : OnlineStateBuilder.actorOf(token, campaign);
        return actor == null ? null : sheetSnapshot(campaign.getId(), actor.getId());
    }

    private String movementBlockReason(DmProject.TokenInstance token) throws IOException {
        return movementBlockReason(actorSheet(token));
    }

    private String movementBlockReason(JsonNode sheet) {
        return MoveValidator.movementBlockReason(sheet);
    }

    private boolean phaseMovement(DmProject.TokenInstance token) throws IOException {
        return phaseMovement(actorSheet(token));
    }

    private boolean phaseMovement(JsonNode sheet) {
        return MoveValidator.phaseMovement(sheet);
    }

    @Override
    public CompletableFuture<OnlineSessionServer.MoveResult> moveToken(String playerId, String tokenId, double x, double y,
                                                                      String expectedMapKey) {
        CompletableFuture<OnlineSessionServer.MoveResult> result = new CompletableFuture<>();
        Platform.runLater(() -> {
            if (result.isDone()) return;
            try {
                PlayerMap map = playerMapFor(playerId);
                if (map == null || expectedMapKey != null && !expectedMapKey.equals(map.key())) {
                    result.complete(OnlineSessionServer.MoveResult.rejected("Map changed"));
                    return;
                }
                DmProject project = map.project();
                DmProject.TokenInstance token = project == null ? null : project.getTokens().stream()
                        .filter(t -> tokenId.equals(t.getId())).findFirst().orElse(null);
                // One sheet read serves condition inheritance, the movement block check and phase movement.
                JsonNode sheet = actorSheet(token);
                if (sheet != null) {
                    var conditions = OnlineTokenConditions.actorConditions(sheet);
                    if (!Objects.equals(token.getConditions(), conditions)) {
                        token.setConditions(conditions);
                        app.playerStateChanged(project);
                    }
                }
                String problem = project == null ? "No map open" : movementBlockReason(sheet);
                if (problem == null)
                    problem = MoveValidator.check(project, campaign, map.mapId(), playerId, token, x, y, phaseMovement(sheet));
                if (problem != null) {
                    result.complete(token == null ? OnlineSessionServer.MoveResult.rejected(problem)
                            : OnlineSessionServer.MoveResult.rejected(problem, token.getX(), token.getY()));
                    return;
                }
                app.applyPlayerMove(project, tokenId, x, y);
                result.complete(OnlineSessionServer.MoveResult.accepted());
            } catch (IOException ex) {
                result.complete(OnlineSessionServer.MoveResult.rejected("Could not verify this character's movement effects."));
            } catch (RuntimeException ex) {
                result.complete(OnlineSessionServer.MoveResult.rejected("Move failed"));
            }
        });
        return result;
    }

    @Override
    public CompletableFuture<OnlineSessionServer.MoveResult> setTokenCondition(
            String playerId, String tokenId, String mapId, String levelId, String type, String name,
            String conditionId, String iconId, boolean enabled) {
        CompletableFuture<OnlineSessionServer.MoveResult> result = new CompletableFuture<>();
        Platform.runLater(() -> {
            try {
                result.complete(applyTokenCondition(playerId, tokenId, mapId, levelId, type, name, conditionId, iconId,
                        enabled));
            } catch (IOException ex) {
                result.complete(OnlineSessionServer.MoveResult.rejected("Could not update the actor's condition effect"));
            } catch (RuntimeException ex) {
                result.complete(OnlineSessionServer.MoveResult.rejected("Condition update failed"));
            }
        });
        return result;
    }

    /** Checks a condition change of a player ({@code playerId} null: the DM) and applies it; on the FX thread. */
    private OnlineSessionServer.MoveResult applyTokenCondition(
            String playerId, String tokenId, String mapId, String levelId, String type, String name,
            String conditionId, String iconId, boolean enabled) throws IOException {
        PlayerMap map = playerId == null
                ? new PlayerMap(app.project(), app.projectFile(), app.mapId(), app.levelId(), app.mapName(), app.showGrid())
                : playerMapFor(playerId);
        if (!running() || map == null || map.project() == null || !sameMap(map, mapId, levelId)
                || playerId != null && paused()) {
            return OnlineSessionServer.MoveResult.rejected("Map changed, game paused, or session stopped");
        }
        DmProject project = map.project();
        DmProject.TokenInstance token = project.getTokens().stream()
                .filter(t -> tokenId.equals(t.getId())).findFirst().orElse(null);
        if (token == null) {
            return OnlineSessionServer.MoveResult.rejected("Token not found");
        }
        if (playerId != null) {
            String controlProblem = MoveValidator.checkControl(campaign, mapId, playerId, token);
            if (controlProblem != null) {
                return OnlineSessionServer.MoveResult.rejected(controlProblem);
            }
        }
        var previousConditions = token.getConditions();
        inheritActorConditions(campaign, token);
        if (playerId != null && !Objects.equals(previousConditions, token.getConditions())) {
            app.playerStateChanged(project);
        }
        String resolvedName = name == null ? "" : name.trim();
        String problem = OnlineTokenConditions.validationProblem(type, resolvedName);
        if (problem == null) problem = OnlineTokenConditions.iconValidationProblem(type, iconId);
        if (problem != null) {
            return OnlineSessionServer.MoveResult.rejected(problem);
        }
        String id = "custom".equals(type) ? conditionId : type;
        if (enabled && "custom".equals(type) && (id == null || id.isBlank())) {
            id = "custom-" + UUID.randomUUID();
        }
        if (id == null || id.isBlank()) {
            return OnlineSessionServer.MoveResult.rejected("Condition identifier is required");
        }
        return changeTokenCondition(project, token, type, id, resolvedName, iconId, enabled);
    }

    /** Adds, removes or refreshes the token's condition {@code resolvedId} and publishes the change. */
    private OnlineSessionServer.MoveResult changeTokenCondition(
            DmProject project, DmProject.TokenInstance token, String type, String resolvedId, String resolvedName,
            String iconId, boolean enabled) throws IOException {
        String resolvedIconId = TokenConditionIcons.iconId(type, iconId);
        List<DmProject.TokenCondition> conditions = token.getConditions() == null
                ? new ArrayList<>() : new ArrayList<>(token.getConditions());
        DmProject.TokenCondition existing = conditions.stream()
                .filter(c -> resolvedId.equals(c.getId())).findFirst().orElse(null);
        if (enabled && existing == null) {
            if ("custom".equals(type) && conditions.stream().anyMatch(c -> "custom".equals(c.getType())
                    && c.getName().equalsIgnoreCase(resolvedName))) {
                return OnlineSessionServer.MoveResult.rejected("That custom condition is already active");
            }
            DmProject.TokenCondition added = DmProject.TokenCondition.builder()
                    .id(resolvedId).type(type).name(resolvedName).iconId(resolvedIconId).build();
            updateActorConditionEffect(token, added, true);
            conditions.add(added);
        } else if (!enabled && existing != null) {
            updateActorConditionEffect(token, existing, false);
            conditions.remove(existing);
        } else if (enabled && existing != null && (!existing.getType().equals(type)
                || !existing.getName().equals(resolvedName)
                || !TokenConditionIcons.iconId(existing.getType(), existing.getIconId())
                .equals(resolvedIconId))) {
            return OnlineSessionServer.MoveResult.rejected("Condition changed; refresh the map and try again");
        } else if (enabled && existing != null && "vulnerable".equals(type)) {
            updateActorConditionEffect(token, existing, true);
        } else {
            return OnlineSessionServer.MoveResult.accepted();
        }
        token.setConditions(conditions);
        app.playerStateChanged(project);
        app.changed();
        publishNow();
        return OnlineSessionServer.MoveResult.accepted();
    }

    @Override
    public CompletableFuture<JsonNode> dmDamageTargets(String actorId) {
        return onFxThread(() -> AdversaryDamage.targets(app.project(), campaign == null ? null : campaign.getId(), actorId));
    }

    @Override
    public CompletableFuture<List<AdversaryDamage.HpResult>> dmMarkAdversaryHp(List<AdversaryDamage.HpChange> changes) {
        return onFxThread(() -> {
            DmProject project = app.project();
            List<AdversaryDamage.HpResult> results = new ArrayList<>();
            for (AdversaryDamage.HpChange change : changes) {
                DmProject.TokenInstance token = project == null ? null : project.getTokens().stream()
                        .filter(t -> change.tokenId().equals(t.getId())).findFirst().orElse(null);
                DmProject.TokenDefinition definition = token == null ? null : project.getTokenDefinitions().get(token.getDefinitionId());
                if (definition == null || definition.getAdversary() == null)
                    throw new IllegalArgumentException("That adversary is no longer on the open map.");
                var state = token.getAdversaryState();
                var result = AdversaryDamage.mark(token.getId(),
                        Objects.requireNonNullElse(definition.getName(), definition.getAdversary().getName()),
                        token.getMarkerColor(), state == null ? 0 : state.getMarkedHp(), definition.getAdversary().getMaxHp(),
                        state == null ? 0 : state.getMarkedStress(), definition.getAdversary().getMaxStress(),
                        state != null && state.isDead(), change.hp(), change.stress());
                results.add(result);
            }
            for (var result : results) {
                if (result.afterHp() != result.beforeHp() || result.afterStress() != result.beforeStress()
                        || result.afterDead() != result.beforeDead())
                    app.setAdversaryHp(result.tokenId(), result.afterHp(), result.afterStress(), result.afterDead());
            }
            publishNow();
            return results;
        });
    }

    @Override
    public CompletableFuture<Void> dmRestoreAdversaryHp(String tokenId, int markedHp, int markedStress, boolean dead) {
        return onFxThread(() -> {
            DmProject project = app.project();
            if (project == null || project.getTokens().stream().noneMatch(t -> tokenId.equals(t.getId())))
                throw new IllegalArgumentException("That adversary is no longer on the open map.");
            app.setAdversaryHp(tokenId, markedHp, markedStress, dead);
            publishNow();
            return null;
        });
    }

    /** Runs {@code work} on the JavaFX thread; its exception fails the future. */
    private static <T> CompletableFuture<T> onFxThread(java.util.concurrent.Callable<T> work) {
        CompletableFuture<T> result = new CompletableFuture<>();
        Platform.runLater(() -> {
            try {
                result.complete(work.call());
            } catch (Exception ex) {
                result.completeExceptionally(ex);
            }
        });
        return result;
    }

    public CompletableFuture<OnlineSessionServer.MoveResult> setTokenCondition(
            String tokenId, String type, String name, String conditionId, String iconId, boolean enabled) {
        return setTokenCondition(null, tokenId, app.mapId(), app.levelId(), type, name, conditionId, iconId, enabled);
    }

    private void updateActorConditionEffect(DmProject.TokenInstance token, DmProject.TokenCondition condition,
                                            boolean enabled) throws IOException {
        Campaign.Actor actor = OnlineStateBuilder.actorOf(token, campaign);
        if (actor == null) return;
        String saved = store.loadSheet(campaign.getId(), actor.getId());
        var mapper = new ObjectMapper();
        ObjectNode sheet =
                saved == null ? mapper.createObjectNode() : (ObjectNode) mapper.readTree(saved);
        ArrayNode effects = sheet.has("effects") && sheet.get("effects").isArray()
                ? (ArrayNode) sheet.get("effects") : sheet.putArray("effects");
        boolean found = false;
        for (int i = effects.size() - 1; i >= 0; i--) {
            var effect = effects.get(i);
            if (OnlineTokenConditions.matchesActorEffect(effect, condition.getId())) {
                found = true;
                if (!enabled) effects.remove(i);
                else OnlineTokenConditions.effect((ObjectNode) effect, token.getId(), condition);
            }
        }
        if (enabled && !found) effects.add(OnlineTokenConditions.effect(mapper.createObjectNode(), token.getId(), condition));
        if (found || enabled) {
            store.saveSheet(campaign.getId(), actor.getId(), mapper.writeValueAsString(sheet));
            if (server != null) server.sheetChanged(actor.getId());
        }
    }

    @Override
    public void rosterChanged() {
        Platform.runLater(app::changed);
    }

    @Override
    public void measurementsChanged() {
        Platform.runLater(app::measurementsChanged);
    }

    @Override
    public void campaignChanged(Campaign changed) {
        Platform.runLater(() -> {
            if (app.project() != null) ActorTokenArtwork.synchronize(app.project(), changed, store);
            for (PlayerMap map : app.playerMaps()) {
                DmProject playerProject = map.project();
                if (playerProject != null && playerProject != app.project()
                        && ActorTokenArtwork.synchronize(playerProject, changed, store)) app.playerStateChanged(playerProject);
            }
            app.actorResourcesChanged();
            app.changed();
        });
    }

    @Override
    public void tagTeamsChanged(JsonNode teams) {
        Platform.runLater(() -> app.tagTeamsChanged(teams));
    }

    @Override
    public void groupActionsChanged(JsonNode groups) {
        Platform.runLater(() -> app.groupActionsChanged(groups));
    }

    @Override
    public void reactionRollsChanged(JsonNode reactions) {
        Platform.runLater(() -> app.reactionRollsChanged(reactions));
    }

    @Override
    public void actorSheetChanged(String actorId) {
        if (!resourceRefreshPending.compareAndSet(false, true)) return;
        Platform.runLater(() -> {
            resourceRefreshPending.set(false);
            app.actorResourcesChanged();
        });
    }

    @Override
    public void diceTray(JsonNode message) {
        app.diceTray(message);
    }

    @Override
    public boolean dmDiceReady() {
        return app.dmDiceReady();
    }

    @Override
    public void dmMessage(JsonNode message) {
        Platform.runLater(() -> {
            if ("chatActions".equals(message.path("type").asText())) {
                return;
            }
            if ("chatCleared".equals(message.path("type").asText())) {
                chatTail.clear();
            } else if ("chatDeleted".equals(message.path("type").asText())) {
                chatTail.removeIf(m -> m.path("id").asLong() == message.path("id").asLong()
                        && m.path("ts").asLong() == message.path("ts").asLong());
            } else if ("chatUpdate".equals(message.path("type").asText())) {
                JsonNode updated = message.path("message");
                var entries = new ArrayList<>(chatTail);
                for (int i = 0; i < entries.size(); i++) {
                    if (entries.get(i).path("id").equals(updated.path("id")) && entries.get(i).path("ts").equals(updated.path("ts")))
                        entries.set(i, updated.deepCopy());
                }
                chatTail.clear();
                chatTail.addAll(entries);
            } else if ("rollUpdate".equals(message.path("type").asText())) {
                for (JsonNode entry : chatTail) {
                    if (!(entry instanceof ObjectNode roll) || !"roll".equals(entry.path("type").asText())
                            || entry.path("id").asLong() != message.path("id").asLong()
                            || entry.path("ts").asLong() != message.path("ts").asLong()) continue;
                    if (message.has("outcome")) roll.set("outcome", message.get("outcome"));
                    else roll.remove("outcome");
                    if (message.has("featureUses")) roll.set("featureUses", message.get("featureUses"));
                    if (message.has("rewardClaimed")) roll.set("rewardClaimed", message.get("rewardClaimed"));
                    for (String field : List.of("total", "expression", "rolls", "breakdown"))
                        if (message.has(field)) roll.set(field, message.get(field));
                    break;
                }
            } else {
                chatTail.addLast(ChatService.playerView(message));
            }
            while (chatTail.size() > 50) {
                chatTail.removeFirst();
            }
            app.changed();
        });
    }

    /** Sends a DM message, public or whispered to {@code toPlayerId}. */
    public void sendChat(String text, String toPlayerId) {
        OnlineSessionServer current = server;
        if (current != null) {
            current.dmChat(text, toPlayerId);
        }
    }

    public void sendReactionPrompt(String trait) {
        OnlineSessionServer current = server;
        if (current != null) current.dmReactionPrompt(trait);
    }

    /**
     * Sends a reaction prompt judged against the hidden {@code difficulty} (null: the DM judges each roll); returns an error
     * message or {@code null}.
     */
    public String sendReactionPrompt(String trait, Integer difficulty) {
        OnlineSessionServer current = server;
        return current == null ? "No online session is running." : current.dmReactionStart(trait, difficulty);
    }

    /** Ends a Reaction Roll: its prompt records no more rolls; returns an error message or {@code null}. */
    public String endReactionRoll(String id) {
        OnlineSessionServer current = server;
        return current == null ? "No online session is running." : current.dmReactionEnd(id);
    }

    /** Sets a reaction roll's result ({@code success} null: judged by the Difficulty again); returns an error message or {@code null}. */
    public String markReactionRoll(String id, String actorId, Boolean success) {
        OnlineSessionServer current = server;
        return current == null ? "No online session is running." : current.dmReactionMark(id, actorId, success);
    }

    /** Ends a Group Action Roll without a lead roll; returns an error message or {@code null}. */
    public String endGroupAction(String groupId) {
        OnlineSessionServer current = server;
        return current == null ? "No online session is running." : current.dmGroupActionEnd(groupId);
    }

    /** Sets a supporter's result ({@code success} null: judged by the Difficulty again); returns an error message or {@code null}. */
    public String markGroupSupport(String groupId, String actorId, Boolean success) {
        OnlineSessionServer current = server;
        return current == null ? "No online session is running." : current.dmGroupActionMark(groupId, actorId, success);
    }

    /** Links an adversary feature in the chat; returns an error message or {@code null}. */
    public String shareAdversaryFeature(String adversary, String name, String classification, String text) {
        OnlineSessionServer current = server;
        return current == null ? "Start an online session to link features in the chat."
                : current.dmShareAdversaryFeature(adversary, name, classification, text);
    }

    /** Posts a DM gold transfer offer; returns an error message or {@code null}. */
    public String offerGold(int amount, String toPlayerId) {
        OnlineSessionServer current = server;
        return current == null ? "No online session is running." : current.dmOfferGold(amount, toPlayerId);
    }

    /** Rolls dice as the DM; returns an error message or {@code null}. */
    public String rollDice(String expression, String toPlayerId, boolean secret) {
        return rollDice(expression, toPlayerId, secret, null);
    }

    /** {@link #rollDice(String, String, boolean)} for an adversary statblock's damage roll ({@code damage} may be null). */
    public String rollDice(String expression, String toPlayerId, boolean secret, AdversaryDamageRoll damage) {
        OnlineSessionServer current = server;
        return current == null ? "No online session is running." : current.dmRoll(expression, toPlayerId, secret, damage);
    }

    public String deleteChatMessage(long id, long timestamp) {
        OnlineSessionServer current = server;
        return current == null ? "No online session is running." : current.dmDeleteMessage(id, timestamp);
    }

    public List<OnlineSessionServer.RosterEntry> roster() {
        OnlineSessionServer current = server;
        return current == null ? List.of() : current.roster();
    }

    public List<JsonNode> recentMessages() {
        return List.copyOf(chatTail);
    }
}
