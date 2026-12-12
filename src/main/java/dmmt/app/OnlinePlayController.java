package dmmt.app;

import dmmt.model.DmProject;
import dmmt.model.Tuning;
import dmmt.fx.Icons;
import dmmt.ui.MapBrowser;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignP;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import dmmt.service.AppSettings;
import dmmt.audio.AudioEngine;
import dmmt.audio.AudioLibraryService;
import dmmt.model.DaggerheartAdversary;
import dmmt.online.ActorTokenResources;
import dmmt.online.Campaign;
import dmmt.online.OnlineSessionController;
import dmmt.online.OnlineSessionServer;
import dmmt.online.ShippedCatalogs;
import dmmt.online.text.TextCatalog;
import dmmt.ui.CompendiumWindow;
import dmmt.ui.Dialogs;
import dmmt.ui.OnlineDialogs;
import dmmt.ui.OnlinePlayPanel;
import dmmt.ui.TagTeamPanelModel;
import dmmt.ui.GroupActionOverlay;
import dmmt.ui.GroupActionPanelModel;
import dmmt.ui.ReactionRollOverlay;
import dmmt.ui.ReactionRollPanelModel;
import dmmt.service.JsonMappers;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Online play from the DM's side: starting the online play panel and its session, the DM chat (docked or popped
 * out), character sheet windows, actor token resources, the paused banner and the fear, countdown and Tag Team Roll overlays.
 * <p>Runs on the JavaFX application thread; session callbacks arrive through {@code Platform.runLater}.
 */
final class OnlinePlayController {
    private final DungeonMasterMapToolApplication app;
    /** Campaign whose DM color was last applied to the effect and measure colors; selecting it again keeps them. */
    private String colorCampaignId;
    final ActorTokenResources.Reader actorResourceReader = new ActorTokenResources.Reader();
    Map<String, ActorTokenResources> actorResourceCache = Map.of();
    String actorResourceCampaignId;
    /** The online play pause key, shown in the paused banner; null until the banner is built. */
    Label onlinePausedHint;
    Stage chatStage;
    final Map<String, CompendiumWindow> characterSheets = new LinkedHashMap<>();
    /** The party inventory window while it is open; null otherwise. */
    CompendiumWindow partyInventory;
    /** The dice presets window while it is open; null otherwise. */
    CompendiumWindow presetsWindow;
    /** The Apply damage window (one at a time; a new roll replaces it). */
    CompendiumWindow applyDamageWindow;

    OnlinePlayController(DungeonMasterMapToolApplication app) {
        this.app = app;
    }

    /**
     * Moves the chat out of the DM controls into a separate window; closing that window docks it again.
     * The same WebView is re-parented: WebKit keeps the page (log, socket, input) alive and renders it in the new scene.
     */
    void popOutChat() {
        if (chatStage != null) {
            chatStage.toFront();
            return;
        }
        Label placeholder = new Label("The chat is open in its own window.");
        placeholder.setWrapText(true);
        placeholder.setPadding(new Insets(8));
        Button dock = new Button("Bring it back");
        dock.setOnAction(event -> chatStage.close());
        app.chatSection.body().getChildren().setAll(new VBox(8, placeholder, dock));

        chatStage = new Stage();
        chatStage.initOwner(app.primaryStage);
        chatStage.setTitle("Chat");
        chatStage.getIcons().setAll(DungeonMasterMapToolApplication.appIcons());
        Scene scene = new Scene(app.chatView, 380, 640);
        scene.getStylesheets().add(Icons.STYLESHEET);
        chatStage.setScene(scene);
        chatStage.setMinWidth(300);
        chatStage.setMinHeight(300);
        chatStage.setOnHidden(event -> {
            chatStage = null;
            scene.setRoot(new Region());
            app.chatSection.body().getChildren().setAll(app.chatView);
            app.chatView.setShown(app.chatSection.railButton().isSelected());
        });
        chatStage.focusedProperty().addListener((observable, was, focused) -> {
            if (focused) app.chatView.markRead();
        });
        chatStage.show();
        app.chatView.setShown(true);
    }

    /** Deletes the whole chat history for everyone, after a confirmation. */
    void clearChat() {
        OnlineSessionServer server = app.onlineController == null || !app.onlineController.running() ? null : app.onlineController.server();
        if (server == null) {
            app.status("Start hosting a campaign before clearing the chat.");
            return;
        }
        javafx.stage.Window owner = chatStage != null && chatStage.isFocused() ? chatStage : app.primaryStage;
        if (!Dialogs.confirmDanger(owner, "Clear chat", "Clear the whole chat?",
                "Every message, roll and whisper is deleted for you and all players. This cannot be undone.", "Clear chat")) return;
        String error = server.dmClearHistory();
        app.status(error == null ? "Chat cleared." : error);
    }

    /** Loads the chat page for the current hosting session (new token = new URL), or the placeholder when not hosting or hidden. */
    void syncDmChat() {
        if (app.chatView == null) return;
        String url = null;
        boolean hosting = app.onlineController != null && app.onlineController.running() && app.onlineController.campaign() != null;
        if (hosting && !app.preferences.hiddenControls().contains("online.chat") && app.onlineController.server() != null) {
            try {
                url = app.onlineController.server().dmChatUrl();
            } catch (IllegalStateException notHosting) {
                url = null;
            }
        }
        app.chatView.syncUrl(url);
        if (url == null && chatStage != null && app.preferences.hiddenControls().contains("online.chat")) chatStage.close();
    }

    /**
     * Opens the dice presets page in a map window like the compendium (one at a time); {@code closed} runs when it closes. Its
     * Roll rolls the preset as the DM with the chat's secret-roll toggle ({@code window.dmPresetsHost.roll}).
     */
    void openDicePresets(Runnable closed) {
        if (presetsWindow != null && presetsWindow.isShowing()) {
            presetsWindow.toFront();
            return;
        }
        var server = app.onlineController.server();
        try {
            String url = server.dmPresetsUrl();
            var window = new CompendiumWindow();
            presetsWindow = window;
            window.setPageBridge("dmPresetsHost", new PresetsBridge());
            window.showSheet(app.mapCenter, server, "Dice presets", url, () -> {
                if (presetsWindow == window) presetsWindow = null;
                closed.run();
            });
        } catch (IllegalStateException e) {
            presetsWindow = null;
            closed.run();
            app.status(e.getMessage());
        }
    }

    /**
     * Apply damage from the party strip's button: no roll card to record on (no {@code id}/{@code ts}), so 0 damage the DM
     * sets in the window.
     */
    static final String MANUAL_DAMAGE_REQUEST =
            "{\"roller\":\"DM\",\"title\":\"No damage roll\",\"damage\":0,\"type\":\"physical\"}";

    /**
     * Opens the Apply damage page for one player damage roll ({@code request} from the DM chat page) in a dialog-sized map
     * window; the page closes it through {@code window.dmDamageHost.done()} after applying or cancelling.
     */
    void openApplyDamage(String request) {
        if (app.onlineController == null || !app.onlineController.running()) {
            app.status("Start hosting a campaign before applying damage.");
            return;
        }
        if (applyDamageWindow != null) applyDamageWindow.close();
        var server = app.onlineController.server();
        try {
            String url = server.dmApplyDamageUrl(withSelectedTokens(request));
            var window = new CompendiumWindow();
            applyDamageWindow = window;
            window.setPreferredSize(600, 680);
            window.setPageBridge("dmDamageHost", new ApplyDamageBridge(window));
            window.showSheet(app.mapCenter, server, "Apply damage", url, () -> {
                if (applyDamageWindow == window) applyDamageWindow = null;
            });
        } catch (IllegalStateException e) {
            applyDamageWindow = null;
            app.status(e.getMessage());
        }
    }

    /**
     * The Apply damage request with the tokens selected on the DM map right now ({@code selected}: the single selection and
     * the group's tokens), which the window preselects when they are adversaries that can take damage.
     */
    String withSelectedTokens(String request) {
        Set<String> selected = new LinkedHashSet<>();
        if (app.state.getSelectedTokenId() != null) selected.add(app.state.getSelectedTokenId());
        for (String key : app.state.getGroupKeys()) {
            if (key.startsWith("token:")) selected.add(GroupSelection.keyId(key));
        }
        return withSelectedTokens(request, selected);
    }

    static String withSelectedTokens(String request, java.util.Collection<String> selected) {
        try {
            var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
            JsonNode parsed = mapper.readTree(request);
            if (!(parsed instanceof com.fasterxml.jackson.databind.node.ObjectNode object)) return request;
            var array = object.putArray("selected");
            selected.forEach(array::add);
            return mapper.writeValueAsString(object);
        } catch (java.io.IOException e) {
            return request;
        }
    }

    /** JS to Java for the Apply damage window ({@code window.dmDamageHost}). */
    public static final class ApplyDamageBridge {
        private final CompendiumWindow window;

        ApplyDamageBridge(CompendiumWindow window) { this.window = window; }

        /** Applied or cancelled: closes the window. */
        public void done() {
            javafx.application.Platform.runLater(window::close);
        }
    }

    void closeDicePresets() {
        if (presetsWindow != null) presetsWindow.requestClose();
    }

    /** Closes the dice presets window when hosting stopped or moved to another session (or its button was hidden). */
    void syncDicePresets(OnlineSessionServer server) {
        if (presetsWindow != null) presetsWindow.syncSession(server);
    }

    /** JS to Java for the dice presets window ({@code window.dmPresetsHost}); WebKit calls it on the FX thread. */
    public final class PresetsBridge {
        /** Rolls the preset {@code command} with its defaults as the DM; returns an error message for the page, or null. */
        public String roll(Object command) {
            if (app.onlineController == null || !app.onlineController.running()) return "Start hosting a campaign before rolling.";
            return app.onlineController.server().dmRollPreset(String.valueOf(command), adversaryRollsSecret());
        }
    }

    /** The chat's secret-roll toggle, shared with adversary statblock rolls. */
    boolean adversaryRollsSecret() {
        return app.preferences.getBoolean("ui.chat.secretRoll", false);
    }

    boolean characterSheetHasFocus() {
        return characterSheets.values().stream().anyMatch(CompendiumWindow::containsFocus)
                || partyInventory != null && partyInventory.containsFocus();
    }

    /** Opens the hosted campaign's party inventory page in a map window (one at a time), as a DM character sheet. */
    void openPartyInventory(Campaign campaign) {
        if (app.onlineController == null || !app.onlineController.running() || campaign == null
                || !campaign.getId().equals(app.onlineController.campaign().getId())) {
            app.status("Start hosting this campaign before opening its party inventory.");
            return;
        }
        if (!"daggerheart".equalsIgnoreCase(campaign.getSystem())) {
            app.status("The party inventory is available for Daggerheart campaigns.");
            return;
        }
        if (partyInventory != null) {
            partyInventory.toFront();
            return;
        }
        var server = app.onlineController.server();
        try {
            String url = server.dmPartyInventoryUrl();
            var window = new CompendiumWindow();
            partyInventory = window;
            window.showSheet(app.mapCenter, server, TextCatalog.sharedText("party.title"), url, () -> {
                if (partyInventory == window) partyInventory = null;
            });
        } catch (IllegalStateException e) {
            partyInventory = null;
            app.status(e.getMessage());
        }
    }

    void openCharacterSheet(Campaign campaign, Campaign.Actor actor) {
        if (app.onlineController == null || !app.onlineController.running() || campaign == null || actor == null
                || !campaign.getId().equals(app.onlineController.campaign().getId())) {
            app.status("Start hosting this actor's campaign before opening its character sheet.");
            return;
        }
        if (!"daggerheart".equalsIgnoreCase(campaign.getSystem())) {
            app.status("Character sheets are available for Daggerheart campaigns.");
            return;
        }
        var server = app.onlineController.server();
        var existing = characterSheets.get(actor.getId());
        if (existing != null) {
            existing.toFront();
            return;
        }
        try {
            String url = server.dmSheetUrl(actor.getId());
            var window = new CompendiumWindow();
            characterSheets.put(actor.getId(), window);
            window.showSheet(app.mapCenter, server, actor.getName() + " - Character sheet", url, () -> {
                characterSheets.remove(actor.getId());
                // Off the JavaFX thread: the revoke takes the session lock, which a player's request may hold.
                Thread.ofVirtual().name("dm-sheet-revoke").start(() -> server.revokeDmSheet(url));
            });
        } catch (IllegalArgumentException e) {
            app.status(e.getMessage());
        }
    }

    void createOnlinePlay() {
        Path campaigns = AppSettings.resolveConfiguredFolder(app.preferences.getFile(), Tuning.ONLINE_CAMPAIGNS_DIR.get(),
                "dmmap-campaigns");
        app.onlineController = new OnlineSessionController(campaigns, new SessionHost());
        // A player page streams the dice motion only while a view shows the dice and the DM app cannot simulate them itself.
        app.dice.onWantsStreamChanged(wanted -> {
            var server = app.onlineController == null ? null : app.onlineController.server();
            if (server != null) server.setDmDiceWanted(wanted);
        });
        // The DM app's own tray reports the faces it reads, so DM rolls are thrown without a player (DiceThrowService).
        app.dice.onThrowSettled((throwId, faces) -> {
            var server = app.onlineController == null ? null : app.onlineController.server();
            if (server != null) server.dmDiceResult(throwId, faces);
        });
        // With the setting empty, the working catalog folder beside the settings file is brought up to the shipped
        // catalogs once per run (entries the DM saved or edited are kept and reported, never replaced).
        app.onlineController.setCompendiumDirectory(() -> ShippedCatalogs.compendiumFolder(app.preferences.getFile(),
                Tuning.ONLINE_DAGGERHEART_DIR.get()));
        // Starting a session runs this update off the JavaFX thread first, with progress (a fresh install copies every file).
        app.onlineController.setCatalogPreparation(listener -> ShippedCatalogs.compendiumFolder(app.preferences.getFile(),
                Tuning.ONLINE_DAGGERHEART_DIR.get(), listener));
        try {
            app.onlineController.refreshEquipmentLights(app.state.getProject());
        } catch (IOException | IllegalArgumentException ex) {
            app.statusFailure("Could not refresh character lights: " + ex.getMessage(), ex);
        }
        app.onlinePanel = new OnlinePlayPanel(app.onlineController, new PanelActions());
        if (app.prefs.get(AppPreferences.ONLINE_RESTORE_LAST_CAMPAIGN)) {
            app.onlinePanel.restoreCampaign(app.prefs.get(AppPreferences.ONLINE_LAST_CAMPAIGN));
        }
        app.onlinePanel.setCampaignMemory(id -> {
            app.prefs.set(AppPreferences.ONLINE_LAST_CAMPAIGN, id);
            app.prefs.set(AppPreferences.ONLINE_RESTORE_LAST_CAMPAIGN, true);
        });
        app.onlinePanel.setCampaignCloseHandler(() ->
                app.prefs.set(AppPreferences.ONLINE_RESTORE_LAST_CAMPAIGN, false));
        app.onlineScroll = app.onlinePanel;
        // The chat page gets messages and card stock over its own socket (docs/DM_CHAT.md).
    }

    HBox createOnlinePausedBanner() {
        Label label = new Label("Online game paused — players can't move tokens.");
        label.getStyleClass().add("image-unlock-banner-label");
        onlinePausedHint = new Label();
        onlinePausedHint.getStyleClass().add("tool-chip-hint");
        Button resume = new Button("Resume", Icons.icon(MaterialDesignP.PLAY));
        resume.setOnAction(e -> {
            if (app.onlineController != null) app.onlineController.setPaused(false);
        });
        HBox banner = new HBox(new FontIcon(MaterialDesignP.PAUSE_CIRCLE_OUTLINE), label, onlinePausedHint, resume);
        banner.getStyleClass().addAll("image-unlock-banner", "online-paused-banner");
        banner.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        banner.setVisible(false);
        return banner;
    }

    void updateOnlinePausedBanner() {
        if (app.onlinePausedBanner == null) return;
        boolean paused = app.onlineController != null && app.onlineController.running() && app.onlineController.paused();
        app.onlinePausedBanner.setVisible(paused);
        KeyCode key = onlinePauseKey();
        onlinePausedHint.setText(key == null ? "" : "(" + key.getName() + ")");
    }

    /** Shows the GM's Fear count only while a campaign is actively hosted. */
    void updateFearOverlay() {
        if (app.fearOverlay == null) return;
        boolean hosted = app.onlineController != null && app.onlineController.running() && app.onlineController.campaign() != null;
        app.fearOverlay.setHosted(hosted);
        if (hosted) app.fearOverlay.setFear(app.onlineController.fear());
    }

    /**
     * Shows the running Tag Team Rolls while a campaign is hosted: {@code teams} as the host reported them, or null to read the
     * campaign's (hosting started or stopped).
     */
    void updateTagTeamOverlay(JsonNode teams) {
        if (app.tagTeamOverlay == null) return;
        boolean hosted = app.onlineController != null && app.onlineController.running() && app.onlineController.campaign() != null;
        JsonNode shown = !hosted ? null : teams != null ? teams : JsonMappers.MAPPER.valueToTree(app.onlineController.campaign().getTagTeams());
        app.tagTeamOverlay.setTeams(TagTeamPanelModel.teams(shown));
    }

    /** The DM's Group Action Roll window; its buttons set a supporter's result and end a group action. */
    GroupActionOverlay createGroupActionOverlay() {
        return new GroupActionOverlay(new GroupActionOverlay.Actions() {
            @Override public void mark(String groupId, String actorId, Boolean success) {
                report(app.onlineController == null ? null : app.onlineController.markGroupSupport(groupId, actorId, success));
            }

            @Override public void end(String groupId) {
                report(app.onlineController == null ? null : app.onlineController.endGroupAction(groupId));
            }

            private void report(String error) {
                if (error != null) app.status(error);
            }
        });
    }

    /**
     * Shows the running Group Action Rolls while a campaign is hosted: {@code groups} as the host reported them, or null to read the
     * campaign's (hosting started or stopped).
     */
    void updateGroupActionOverlay(JsonNode groups) {
        if (app.groupActionOverlay == null) return;
        boolean hosted = app.onlineController != null && app.onlineController.running() && app.onlineController.campaign() != null;
        JsonNode shown = !hosted ? null : groups != null ? groups : JsonMappers.MAPPER.valueToTree(app.onlineController.campaign().getGroupActions());
        app.groupActionOverlay.setGroups(GroupActionPanelModel.groups(shown));
    }

    /** The DM's Reaction Roll window; its buttons set a roll's result and end the reaction roll. */
    ReactionRollOverlay createReactionRollOverlay() {
        return new ReactionRollOverlay(new ReactionRollOverlay.Actions() {
            @Override public void mark(String id, String actorId, Boolean success) {
                report(app.onlineController == null ? null : app.onlineController.markReactionRoll(id, actorId, success));
            }

            @Override public void end(String id) {
                report(app.onlineController == null ? null : app.onlineController.endReactionRoll(id));
            }

            private void report(String error) {
                if (error != null) app.status(error);
            }
        });
    }

    /**
     * Shows the open Reaction Roll while a campaign is hosted: {@code reactions} as the host reported them, or null to read the
     * campaign's (hosting started or stopped).
     */
    void updateReactionRollOverlay(JsonNode reactions) {
        if (app.reactionRollOverlay == null) return;
        boolean hosted = app.onlineController != null && app.onlineController.running() && app.onlineController.campaign() != null;
        JsonNode shown = !hosted ? null : reactions != null ? reactions : JsonMappers.MAPPER.valueToTree(app.onlineController.campaign().getReactionRolls());
        app.reactionRollOverlay.setReactions(ReactionRollPanelModel.reactions(shown));
    }

    void updateCountdownOverlay() {
        if (app.countdownOverlay == null) return;
        boolean hosted = app.onlineController != null && app.onlineController.running() && app.onlineController.campaign() != null;
        app.countdownOverlay.setHosted(hosted, app.preferences.hiddenControls().contains("online.countdowns"));
        boolean changed = app.countdownOverlay.setCountdowns(hosted ? app.onlineController.campaign().getCountdowns() : List.of());
        if (changed && app.controlApi != null) {
            app.controlApi.replaceGroup("online.countdowns", app.countdownOverlay.apiControls());
        }
    }

    void createCountdown() {
        if (app.onlineController == null || !app.onlineController.running()) {
            app.status("Online Play: no campaign is being hosted.");
            return;
        }
        OnlineDialogs.createCountdown(app.primaryStage).ifPresent(value ->
                editCountdown(() -> app.onlineController.addCountdown(value.name(), value.initialValue())));
    }

    @FunctionalInterface
    interface CountdownEdit {
        void run() throws IOException;
    }

    void editCountdown(CountdownEdit edit) {
        try {
            edit.run();
        } catch (IOException | IllegalArgumentException | IllegalStateException ex) {
            app.statusFailure("Online Play: could not update countdowns: " + ex.getMessage(), ex);
        }
    }

    /** The configured online pause key, or {@code null} when disabled or invalid. */
    static KeyCode onlinePauseKey() {
        String name = Tuning.ONLINE_PAUSE_KEY.get().trim();
        if (name.isEmpty()) return null;
        try {
            return KeyCode.valueOf(name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /** What the online session needs from the editor: the open map, the maps players are on, and player edits. */
    private final class SessionHost implements OnlineSessionController.App {
        @Override public DmProject project() { return app.state.getProject(); }
        @Override public void diceTray(JsonNode message) { app.dice.accept(message); }
        @Override public boolean dmDiceWanted() {
            // Asked when hosting starts: the DM app's own dice physics loads now, a player streams until it is ready.
            app.dice.prepare();
            return app.dice.wantsStream();
        }
        @Override public boolean dmDiceReady() { return app.dice.trayReady(); }
        @Override public Path projectFile() { return app.state.getProjectFile(); }
        @Override public String mapId() {
            return app.state.getMultiLevelManifest() != null ? app.state.getMultiLevelManifest().getId() : app.state.getProject().getId();
        }
        @Override public String levelId() {
            return app.state.getMultiLevelManifest() != null && app.state.getCurrentLevelId() != null ? app.state.getCurrentLevelId() : app.state.getProject().getId();
        }
        @Override public boolean showGrid() { return app.playerWindow.showPlayerGrid; }
        @Override public String mapName() {
            return app.state.getProjectFile() == null ? "" : MapBrowser.displayName(app.state.getMultiLevelFile() != null ? app.state.getMultiLevelFile() : app.state.getProjectFile());
        }
        @Override public OnlineSessionController.PlayerMap playerMap() {
            OnlineMapCoordinator.OnlinePlayerMap live = app.onlineMaps.currentOnlineMap();
            OnlineMapCoordinator.ParkedOnlineMap parked = app.onlineMaps.onlinePlayerMaps.get(app.onlineMaps.onlineMapKeyOf(null, live.key()));
            return OnlineMapCoordinator.toControllerMap(parked == null ? live : parked.map);
        }
        @Override public List<OnlineSessionController.PlayerMap> playerMaps() {
            OnlineMapCoordinator.OnlinePlayerMap live = app.onlineMaps.currentOnlineMap();
            List<OnlineSessionController.PlayerMap> maps = new ArrayList<>();
            if (app.onlineMaps.onlineMapOccupied(live.key(), live.key())) maps.add(OnlineMapCoordinator.toControllerMap(live));
            for (OnlineMapCoordinator.ParkedOnlineMap entry : app.onlineMaps.onlinePlayerMaps.values()) {
                if (!entry.map.key().equals(live.key())) maps.add(OnlineMapCoordinator.toControllerMap(entry.map));
            }
            if (maps.isEmpty()) maps.add(playerMap());
            return maps;
        }
        @Override public Map<String, String> playerMapAssignments() {
            String live = app.onlineMaps.liveOnlineMapKey();
            Map<String, String> assignments = new LinkedHashMap<>();
            app.onlineMaps.onlinePlayerLocations.forEach((playerId, key) -> {
                if (app.onlineMaps.validOnlineMapKey(key, live) != null) assignments.put(playerId, key);
            });
            return assignments;
        }
        @Override public void applyMove(String tokenId, double x, double y) {
            app.tokenEditing.applyPlayerMove(tokenId, x, y);
            app.renderDm();
            app.playerWindow.renderPlayer();
        }
        @Override public void setAdversaryHp(String tokenId, int markedHp, int markedStress, boolean dead) {
            app.tokenEditing.setAdversaryHp(tokenId, markedHp, markedStress, dead);
            app.renderDm();
            app.playerWindow.renderPlayer();
        }
        @Override public void applyRotation(String tokenId, double rotationDeg) {
            app.tokenEditing.changeToken(tokenId, "Rotate player token", token -> token.setRotationDeg(rotationDeg));
            app.renderDm();
            app.playerWindow.renderPlayer();
        }
        @Override public void togglePortal(DmProject.Interactable portal) {
            app.wallEditing.toggleInteractable(portal);
        }
        @Override public void toggleLight(DmProject.LightSource light) {
            app.lightEditing.updateLight(light.getId(), light.isEnabled() ? "Player turned light off" : "Player turned light on",
                    l -> l.setEnabled(!l.isEnabled()));
        }
        @Override public void applyOverlay(String id, DmProject.OverlayShape shape) {
            DmProject.OverlayShape before = app.overlayEditing.cloneOverlayOrNull(app.overlayEditing.findOverlay(id));
            app.overlayEditing.applyOverlayState(id, shape);
            app.overlayEditing.recordOverlayChange("Player drawing", id, before, shape);
            app.renderDm();
            app.playerWindow.renderPlayer();
        }
        private OnlineMapCoordinator.ParkedOnlineMap requireParked(DmProject target) {
            OnlineMapCoordinator.ParkedOnlineMap entry = app.onlineMaps.parkedOnlineMap(target);
            if (entry == null) throw new IllegalStateException("Players are no longer on that map.");
            return entry;
        }
        @Override public void applyPlayerMove(DmProject target, String tokenId, double x, double y) {
            if (target == app.state.getProject()) {
                applyMove(tokenId, x, y);
            } else {
                var token = requireParked(target).map.project().getTokens().stream()
                        .filter(t -> tokenId.equals(t.getId())).findFirst().orElseThrow();
                token.setX(x);
                token.setY(y);
                playerStateChanged(target);
            }
        }
        @Override public void applyPlayerRotation(DmProject target, String tokenId, double rotationDeg) {
            if (target == app.state.getProject()) {
                applyRotation(tokenId, rotationDeg);
            } else {
                var token = requireParked(target).map.project().getTokens().stream()
                        .filter(t -> tokenId.equals(t.getId())).findFirst().orElseThrow();
                token.setRotationDeg(rotationDeg);
                playerStateChanged(target);
            }
        }
        @Override public void togglePlayerLight(DmProject target, DmProject.LightSource light) {
            if (target == app.state.getProject()) {
                toggleLight(light);
            } else {
                requireParked(target);
                light.setEnabled(!light.isEnabled());
                playerStateChanged(target);
            }
        }
        @Override public void togglePlayerPortal(DmProject target, DmProject.Interactable portal) {
            if (target == app.state.getProject()) {
                togglePortal(portal);
            } else {
                requireParked(target);
                portal.setState("open".equalsIgnoreCase(portal.getState()) ? "closed" : "open");
                playerStateChanged(target);
            }
        }
        @Override public void applyPlayerOverlay(DmProject target, String id, DmProject.OverlayShape shape) {
            if (target == app.state.getProject()) {
                applyOverlay(id, shape);
            } else {
                var overlays = requireParked(target).map.project().getOverlays();
                int index = -1;
                for (int i = 0; i < overlays.size(); i++) {
                    if (id.equals(overlays.get(i).getId())) { index = i; break; }
                }
                if (shape == null) {
                    if (index >= 0) overlays.remove(index);
                } else if (index >= 0) {
                    overlays.set(index, app.overlayEditing.cloneOverlay(shape));
                } else {
                    overlays.add(app.overlayEditing.cloneOverlay(shape));
                }
                playerStateChanged(target);
            }
        }
        @Override public void playerStateChanged(DmProject changed) {
            OnlineMapCoordinator.ParkedOnlineMap entry = app.onlineMaps.parkedOnlineMap(changed);
            if (entry != null) {
                entry.dirty = true;
                entry.lighting.update(entry.map.project());
            }
        }
        @Override public void beforeStop() throws IOException {
            if (app.state.isIoBusy()) throw new IOException("Wait for the current file operation.");
            try {
                app.onlineMaps.saveOnlinePlayerMap();
            } catch (IOException | RuntimeException ex) {
                app.onlineMaps.reportOnlineMapFailure("Could not stop Online Play", ex);
                throw ex;
            }
            app.onlineMaps.clearOnlinePlayerMaps();
        }
        @Override public void measurementsChanged() {
            if (app.mapView.dmBaseCanvas != null) app.renderDm();
        }
        @Override public void status(String text) { app.status(text); }
        @Override public void actorResourcesChanged() { refreshActorTokenResources(); }
        @Override public AudioEngine audioEngine() {
            return app.audioControls == null || app.audioControls.engine().isRemote() ? null : app.audioControls.engine();
        }
        @Override public AudioLibraryService audioLibrary() {
            return app.audioControls == null || app.audioControls.engine().isRemote() ? null : app.audioControls.library();
        }
        @Override public void changed() {
            if (app.onlinePanel != null) app.onlinePanel.refresh();
            updateOnlinePausedBanner();
            updateFearOverlay();
            updateTagTeamOverlay(null);
            updateGroupActionOverlay(null);
            updateReactionRollOverlay(null);
            app.controls.applySectionVisibility();
            app.onlineMaps.updateOnlineMapControls();
            if (app.mapBrowser != null) app.mapBrowser.updateCurrentMap();
        }
        @Override public void tagTeamsChanged(JsonNode teams) { updateTagTeamOverlay(teams); }
        @Override public void groupActionsChanged(JsonNode groups) { updateGroupActionOverlay(groups); }
        @Override public void reactionRollsChanged(JsonNode reactions) { updateReactionRollOverlay(reactions); }
        @Override public void actorLightSettingsChanged(String campaignId, String actorId,
                                                       Campaign.ActorLightSettings settings) {
            if (app.onlinePanel != null) app.onlinePanel.actorLightSettingsChanged(campaignId, actorId, settings);
        }
        @Override public void equipmentLightRevealChanged(DmProject changedProject, String lightId) {
            if (changedProject == app.state.getProject()) app.lightingEngine.invalidatePersistentReveal(lightId);
            OnlineMapCoordinator.ParkedOnlineMap parked = app.onlineMaps.parkedOnlineMap(changedProject);
            if (parked != null) parked.lighting.invalidatePersistentReveal(lightId);
        }
    }

    /** What the online play panel asks of the editor: placing and finding actor tokens, sheets and adversaries. */
    private final class PanelActions implements OnlinePlayPanel.Actions {
        @Override public void rosterChanged(List<OnlineSessionServer.RosterEntry> entries) {
            if (app.connectedPlayersOverlay != null) {
                app.connectedPlayersOverlay.update(app.onlineController.running() ? app.onlineController.campaign() : null,
                        entries, app.onlineController.paused());
            }
        }
        @Override public void placeActor(Campaign campaign, Campaign.Actor actor) {
            app.tokenEditing.placeCampaignActor(campaign, actor);
        }
        @Override public void locateOrPlaceActor(Campaign campaign, Campaign.Actor actor) {
            app.tokenEditing.locateOrPlaceCampaignActor(campaign, actor);
        }
        @Override public void selectActorToken(Campaign campaign, Campaign.Actor actor) {
            if (app.state.getProject() == null || campaign == null || actor == null) return;
            app.state.getProject().getTokens().stream()
                    .filter(token -> actor.getId().equals(token.getActorId())
                            && campaign.getId().equals(token.getCampaignId()))
                    .findFirst().ifPresent(token -> {
                        app.groupSelection.clearSingleSelection();
                        app.state.setSelectedTokenId(token.getId());
                        app.renderDm();
                    });
        }
        @Override public void openSheet(Campaign campaign, Campaign.Actor actor) {
            openCharacterSheet(campaign, actor);
        }
        @Override public void openPartyInventory(Campaign campaign) {
            OnlinePlayController.this.openPartyInventory(campaign);
        }
        @Override public void openApplyDamage() {
            OnlinePlayController.this.openApplyDamage(MANUAL_DAMAGE_REQUEST);
        }
        @Override public List<OnlinePlayPanel.MapAdversary> mapAdversaries() {
            if (app.state.getProject() == null) return List.of();
            return app.state.getProject().getTokens().stream().filter(app.tokenEditing::isAdversary)
                    .map(token -> {
                        DmProject.TokenDefinition definition =
                                app.state.getProject().getTokenDefinitions().get(token.getDefinitionId());
                        DaggerheartAdversary adversary = definition.getAdversary();
                        DaggerheartAdversary.CombatState state = token.getAdversaryState();
                        return new OnlinePlayPanel.MapAdversary(token.getId(),
                                Objects.requireNonNullElse(definition.getName(),
                                        Objects.requireNonNullElse(adversary.getName(),
                                                token.getDefinitionId())),
                                state == null ? 0 : state.getMarkedHp(), adversary.getMaxHp(),
                                state != null && state.isDead(), token.getMarkerColor());
                    }).toList();
        }
        @Override public void locateToken(String tokenId) {
            app.tokenEditing.focusTokenOnMap(tokenId);
        }
        @Override public void mapAdversariesChanged() {
            app.controls.updateOnlineSidebarVisibility();
        }
        @Override public int foreignActorTokens(Campaign campaign) {
            return app.state.getProject() == null ? 0 : (int) app.state.getProject().getTokens().stream()
                    .filter(t -> TokenEditing.isForeignActorToken(t, campaign)).count();
        }
        @Override public Set<String> actorsOnMap(Campaign campaign) {
            if (app.state.getProject() == null || campaign == null) return Set.of();
            return app.state.getProject().getTokens().stream()
                    .filter(t -> t.getActorId() != null && campaign.getId().equals(t.getCampaignId()))
                    .map(DmProject.TokenInstance::getActorId)
                    .collect(Collectors.toUnmodifiableSet());
        }
        @Override public Map<String, ActorTokenResources> actorResources(
                Campaign campaign) {
            return campaign != null && campaign.getId().equals(actorResourceCampaignId)
                    ? actorResourceCache : Map.of();
        }
        @Override public void removeForeignActorTokens(Campaign campaign) {
            app.tokenEditing.removeForeignActorTokensOf(campaign);
        }
        @Override public void campaignSelected(Campaign campaign) {
            refreshActorTokenResources(campaign);
            app.controls.updateOnlineSidebarVisibility();
            String id = campaign == null ? null : campaign.getId();
            if (Objects.equals(colorCampaignId, id)) return;
            colorCampaignId = id;
            app.overlayEditing.overlayColor = campaign == null ? Tuning.EFFECT_DEFAULT_COLOR.get() : campaign.getDmColor();
            if (app.overlayControls.colorPicker != null && app.state.getSelectedOverlayId() == null) {
                app.overlayControls.colorPicker.setValue(Color.web(app.overlayEditing.overlayColor));
            }
            if (app.controls.measureColorPicker != null) {
                app.controls.measureColorPicker.setValue(Color.web(campaign == null
                        ? Campaign.DEFAULT_DM_COLOR : campaign.getDmColor()));
            }
        }
    }

    /** Reloads the HP and Stress shown on actor tokens from the selected campaign and tells the online panel. */
    void refreshActorTokenResources() {
        refreshActorTokenResources(app.onlinePanel == null ? null : app.onlinePanel.selectedCampaign());
        if (app.onlinePanel != null) app.onlinePanel.actorResourcesChanged();
    }

    /** Reloads the HP and Stress shown on actor tokens of {@code campaign} and redraws the token foreground. */
    void refreshActorTokenResources(Campaign campaign) {
        try {
            actorResourceCampaignId = campaign == null ? null : campaign.getId();
            actorResourceCache = actorResourceReader.load(campaign, app.onlineController.store());
            app.renderer.setActorResources(actorResourceCampaignId, actorResourceCache);
        } catch (IOException ex) {
            actorResourceCampaignId = campaign == null ? null : campaign.getId();
            actorResourceCache = Map.of();
            app.renderer.setActorResources(null, Map.of());
            app.status("Could not load actor token HP and Stress: " + ex.getMessage());
        }
        if (app.state.getProject() != null && app.mapView.dmForegroundCanvas != null) {
            app.renderer.renderForegroundLayer(app.mapView.dmForegroundCanvas.getGraphicsContext2D(), app.state.getProject(),
                    app.mapView.dmCanvas.getWidth(), app.mapView.dmCanvas.getHeight(), app.state.getProject().getViews().getDmCamera(), false);
        }
    }
}
