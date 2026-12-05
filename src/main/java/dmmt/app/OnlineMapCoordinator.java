package dmmt.app;

import dmmt.api.LocalApiServer;
import dmmt.app.editor.EditorState;
import dmmt.lighting.LightingEngine;
import dmmt.model.Tuning;
import dmmt.service.MapLibraryService;
import dmmt.service.ProjectService;
import dmmt.ui.ControlVisibility;
import javafx.stage.Stage;
import dmmt.model.DmProject;
import dmmt.ui.Dialogs;
import dmmt.fx.Icons;
import dmmt.ui.MapBrowser;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.MenuItem;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import dmmt.online.Campaign;
import dmmt.online.OnlineSessionController;
import java.util.Objects;
import java.util.stream.Collectors;
import javafx.geometry.Side;
import javafx.scene.control.CheckBox;
import javafx.scene.control.CustomMenuItem;
import javafx.scene.control.Separator;

/**
 * Online play across several maps: maps the players are on other than the DM's open map (parked maps), pulling
 * players to the open map and returning to theirs, and saving parked maps.
 * <p>Runs on the JavaFX application thread.
 */
final class OnlineMapCoordinator {
    private final EditorState state;
    private final StatusReporter reporter;
    private final ProjectService projectService;
    private final MapSessionController mapSession;
    private final ControlVisibility dmControlVisibility;
    private final Host host;
    /** Maps online players are on other than the open DM map, keyed by {@link OnlinePlayerMap#key()}. */
    final Map<String, ParkedOnlineMap> onlinePlayerMaps = new LinkedHashMap<>();
    /** Player id to map key for players explicitly placed on a map; others use {@link #onlineDefaultMapKey}. */
    final Map<String, String> onlinePlayerLocations = new LinkedHashMap<>();
    /** Map key for players without an explicit location; {@code null} means the open DM map. */
    String onlineDefaultMapKey;
    HBox onlineMapControls;
    Button pullPlayersButton;
    Button returnToPlayersButton;
    long lastOnlineMapSaveNanos = System.nanoTime();

    /** What the online map coordinator needs from the application. */
    interface Host {
        /** The DM window; null before it is shown. */
        Stage stage();

        /** The Online Play session controller, or null before Online Play was opened. */
        OnlineSessionController onlineController();

        /** The id of the empty map the application opened with. */
        String startupProjectId();

        /** The players see the grid. */
        boolean showPlayerGrid();

        MapLibraryService mapLibrary();

        /** The map library sidebar; null before it is built. */
        MapBrowser mapBrowser();

        /** A local API request is running, so failures go to the caller instead of dialogs. */
        boolean apiActionRunning();

        /** Makes {@code project} the open map. */
        void switchProject(DmProject project, Path file);
    }

    OnlineMapCoordinator(EditorState state, StatusReporter reporter, ProjectService projectService,
                         MapSessionController mapSession, ControlVisibility dmControlVisibility, Host host) {
        this.state = state;
        this.reporter = reporter;
        this.projectService = projectService;
        this.mapSession = mapSession;
        this.dmControlVisibility = dmControlVisibility;
        this.host = host;
    }

    record OnlinePlayerMap(DmProject project, MapSessionController.SaveTarget target, String mapId, String levelId,
                                   String mapName, String levelName, boolean showGrid) {
        String key() {
            return mapId + "/" + levelId;
        }

    }

    static final class ParkedOnlineMap {
        final OnlinePlayerMap map;
        final LightingEngine lighting = new LightingEngine();
        boolean dirty = true;

        ParkedOnlineMap(OnlinePlayerMap map) {
            this.map = map;
        }
    }

    OnlinePlayerMap currentOnlineMap() {
        return new OnlinePlayerMap(state.getProject(), mapSession.currentSaveTarget(),
                state.getMultiLevelManifest() != null ? state.getMultiLevelManifest().getId() : state.getProject().getId(),
                state.getCurrentLevelId() != null ? state.getCurrentLevelId() : state.getProject().getId(),
                mapSession.openMapFile() == null ? "Unsaved new map" : MapBrowser.displayName(mapSession.openMapFile()),
                mapSession.currentLevel() == null ? null : mapSession.currentLevel().getName(), host.showPlayerGrid());
    }

    static boolean sameOnlineMap(OnlinePlayerMap map, Path file, MapSessionController.LevelContext level, DmProject next) {
        if (map.target() == null) return file == null && map.project().getId().equals(next.getId());
        Path wanted = level == null ? file : level.manifestFile();
        Path existing = map.target().manifest() == null ? map.target().file() : map.target().manifest();
        if (wanted == null || !wanted.toAbsolutePath().normalize().equals(existing.toAbsolutePath().normalize())) return false;
        return level == null ? map.target().manifest() == null
                : Objects.equals(map.target().levelId(), level.levelId());
    }

    boolean onlineHosted() {
        return host.onlineController() != null && host.onlineController().running();
    }

    String liveOnlineMapKey() {
        return currentOnlineMap().key();
    }

    List<Campaign.Player> onlineCampaignPlayers() {
        var campaign = host.onlineController() == null ? null : host.onlineController().campaign();
        return campaign == null || campaign.getPlayers() == null ? List.of() : campaign.getPlayers();
    }

    String validOnlineMapKey(String key, String live) {
        return key != null && (key.equals(live) || onlinePlayerMaps.containsKey(key)) ? key : null;
    }

    /** The map key a player is on; {@code null} resolves the default location for players without one. */
    String onlineMapKeyOf(String playerId, String live) {
        String key = playerId == null ? null : validOnlineMapKey(onlinePlayerLocations.get(playerId), live);
        if (key == null) key = validOnlineMapKey(onlineDefaultMapKey, live);
        return key == null ? live : key;
    }

    boolean onlineMapOccupied(String key, String live) {
        List<Campaign.Player> players = onlineCampaignPlayers();
        if (players.isEmpty()) return key.equals(onlineMapKeyOf(null, live));
        return players.stream().anyMatch(player -> key.equals(onlineMapKeyOf(player.getId(), live)));
    }

    String onlinePlayerNamesOn(String key, String live) {
        return onlineCampaignPlayers().stream()
                .filter(player -> key.equals(onlineMapKeyOf(player.getId(), live)))
                .map(player -> player.getName() == null || player.getName().isBlank() ? player.getId() : player.getName())
                .collect(Collectors.joining(", "));
    }

    static String onlineMapLabel(OnlinePlayerMap map) {
        return map.levelName() == null || map.levelName().isBlank() ? map.mapName() : map.mapName() + " - " + map.levelName();
    }

    ParkedOnlineMap parkedOnlineMap(DmProject candidate) {
        if (candidate == null) return null;
        for (ParkedOnlineMap entry : onlinePlayerMaps.values()) {
            if (entry.map.project() == candidate) return entry;
        }
        return null;
    }

    ParkedOnlineMap parkedOnlineMap(Path file, MapSessionController.LevelContext level, DmProject next) {
        for (ParkedOnlineMap entry : onlinePlayerMaps.values()) {
            if (sameOnlineMap(entry.map, file, level, next)) return entry;
        }
        return null;
    }

    static OnlineSessionController.PlayerMap toControllerMap(OnlinePlayerMap map) {
        return new OnlineSessionController.PlayerMap(map.project(),
                map.target() == null ? null : map.target().file(), map.mapId(), map.levelId(),
                map.mapName(), map.showGrid());
    }

    void clearOnlinePlayerMaps() {
        onlinePlayerMaps.clear();
        onlinePlayerLocations.clear();
        onlineDefaultMapKey = null;
    }

    void saveOnlinePlayerMap(ParkedOnlineMap entry) throws IOException {
        if (!entry.dirty) return;
        OnlinePlayerMap map = entry.map;
        MapSessionController.SaveTarget target = map.target();
        if (target == null && map.project().getId().equals(host.startupProjectId())
                && !mapSession.hasContent(map.project()) && map.project().getInteractables().isEmpty()) {
            return;
        }
        if (target == null) throw new IOException("The players' map has not been saved. Return to it and save it first.");
        if (!Files.isRegularFile(target.file()) || target.manifest() != null && !Files.isRegularFile(target.manifest())) {
            throw new IOException("The players' map no longer exists at " + target.displayName() + ".");
        }
        DmProject snapshot = projectService.copy(map.project());
        if (target.manifest() == null) projectService.save(target.file(), snapshot);
        else host.mapLibrary().multiLevels().saveInactiveLevel(target.manifest(), target.levelId(), snapshot);
        entry.dirty = false;
        lastOnlineMapSaveNanos = System.nanoTime();
    }

    /** Saves every changed map online players are on but the DM is not; reports the first failure after trying all. */
    void saveOnlinePlayerMap() throws IOException {
        IOException failure = null;
        for (ParkedOnlineMap entry : List.copyOf(onlinePlayerMaps.values())) {
            try {
                saveOnlinePlayerMap(entry);
            } catch (IOException ex) {
                if (failure == null) failure = ex;
            }
        }
        if (failure != null) throw failure;
    }

    /** Saves and drops parked maps no player is on and forgets stale locations; nothing is dropped if a save fails. */
    void pruneOnlinePlayerMaps() throws IOException {
        String live = liveOnlineMapKey();
        List<ParkedOnlineMap> unused = new ArrayList<>();
        for (ParkedOnlineMap entry : onlinePlayerMaps.values()) {
            if (!onlineMapOccupied(entry.map.key(), live)) unused.add(entry);
        }
        for (ParkedOnlineMap entry : unused) saveOnlinePlayerMap(entry);
        for (ParkedOnlineMap entry : unused) onlinePlayerMaps.remove(entry.map.key());
        onlinePlayerLocations.values().removeIf(key -> validOnlineMapKey(key, live) == null);
        if (live.equals(onlineDefaultMapKey) || validOnlineMapKey(onlineDefaultMapKey, live) == null) {
            onlineDefaultMapKey = null;
        }
        List<Campaign.Player> players = onlineCampaignPlayers();
        if (onlineDefaultMapKey != null && !players.isEmpty() && players.stream()
                .noneMatch(player -> onlineDefaultMapKey.equals(onlineMapKeyOf(player.getId(), live)))) {
            onlineDefaultMapKey = null;
        }
    }

    void reportOnlineMapFailure(String header, Throwable failure) {
        reporter.statusFailure(header + ": " + failure.getMessage(), failure);
        if (!host.apiActionRunning() && host.stage() != null && host.stage().isShowing()) {
            Dialogs.error(host.stage(), header, failure.getMessage());
        }
    }

    /** Pulls every online player to the open map and level. */
    void pullOnlinePlayers() {
        pullOnlinePlayers(null);
    }

    /** Pulls the given players (all when {@code null}) to the open map and level; others stay where they are. */
    void pullOnlinePlayers(Set<String> selected) {
        if (!onlineHosted() || state.getProject() == null) return;
        if (state.isIoBusy()) {
            reporter.status("Wait for the current map operation before pulling players.");
            return;
        }
        try {
            String live = liveOnlineMapKey();
            List<Campaign.Player> players = onlineCampaignPlayers();
            boolean all = selected == null
                    || players.stream().allMatch(player -> selected.contains(player.getId()));
            Map<String, String> previousLocations = new LinkedHashMap<>(onlinePlayerLocations);
            String previousDefault = onlineDefaultMapKey;
            if (all) {
                onlinePlayerLocations.clear();
                onlineDefaultMapKey = null;
            } else {
                Map<String, String> pinned = new LinkedHashMap<>();
                for (var player : players) {
                    pinned.put(player.getId(), selected.contains(player.getId())
                            ? live : onlineMapKeyOf(player.getId(), live));
                }
                onlinePlayerLocations.clear();
                onlinePlayerLocations.putAll(pinned);
            }
            try {
                pruneOnlinePlayerMaps();
            } catch (IOException | RuntimeException failure) {
                onlinePlayerLocations.clear();
                onlinePlayerLocations.putAll(previousLocations);
                onlineDefaultMapKey = previousDefault;
                throw failure;
            }
            host.onlineController().publishNow();
            updateOnlineMapControls();
            if (host.mapBrowser() != null) host.mapBrowser().updateCurrentMap();
            reporter.status(all ? "Players moved to the current map and level."
                    : "Selected players moved to the current map and level.");
        } catch (IOException | RuntimeException ex) {
            reportOnlineMapFailure("Could not pull players", ex);
            if (host.apiActionRunning()) {
                throw new LocalApiServer.ApiException(500, "Could not pull players: " + ex.getMessage());
            }
        }
    }

    /** Menus only open for a click on a visible button; API commands and hidden controls act directly. */
    boolean canShowOnlineMapMenu(Button button) {
        return !host.apiActionRunning() && button.isVisible() && button.getScene() != null
                && button.getScene().getWindow() != null && button.getScene().getWindow().isShowing();
    }

    void showPullPlayersMenu() {
        if (!onlineHosted() || state.isIoBusy() || state.getProject() == null) return;
        if (!canShowOnlineMapMenu(pullPlayersButton)) {
            pullOnlinePlayers();
            return;
        }
        List<Campaign.Player> players = onlineCampaignPlayers();
        if (players.isEmpty()) {
            pullOnlinePlayers();
            return;
        }
        String live = liveOnlineMapKey();
        Set<String> connected = new HashSet<>();
        for (var entry : host.onlineController().roster()) {
            if (entry.connections() > 0 && entry.playerId() != null) connected.add(entry.playerId());
        }
        ContextMenu menu = new ContextMenu();
        CheckBox selectAll = new CheckBox("Select all");
        List<CheckBox> boxes = new ArrayList<>();
        Button pull = new Button("Pull");
        pull.setDefaultButton(true);
        pull.setDisable(true);
        Runnable sync = () -> {
            long count = boxes.stream().filter(CheckBox::isSelected).count();
            selectAll.setIndeterminate(count > 0 && count < boxes.size());
            selectAll.setSelected(count == boxes.size());
            pull.setDisable(count == 0);
        };
        VBox list = new VBox(4);
        for (var player : players) {
            String key = onlineMapKeyOf(player.getId(), live);
            ParkedOnlineMap parked = onlinePlayerMaps.get(key);
            String where = key.equals(live) || parked == null ? "this map" : onlineMapLabel(parked.map);
            String name = player.getName() == null || player.getName().isBlank() ? player.getId() : player.getName();
            CheckBox box = new CheckBox(name + " (" + where
                    + (connected.contains(player.getId()) ? "" : ", offline") + ")");
            box.setUserData(player.getId());
            box.setOnAction(event -> sync.run());
            boxes.add(box);
            list.getChildren().add(box);
        }
        selectAll.setOnAction(event -> {
            boolean select = selectAll.isSelected();
            boxes.forEach(box -> box.setSelected(select));
            sync.run();
        });
        pull.setOnAction(event -> {
            Set<String> chosen = new HashSet<>();
            for (var box : boxes) if (box.isSelected()) chosen.add((String) box.getUserData());
            menu.hide();
            pullOnlinePlayers(chosen);
        });
        VBox content = new VBox(6, selectAll, new Separator(), list, pull);
        content.setPadding(new Insets(4));
        CustomMenuItem item = new CustomMenuItem(content, false);
        menu.getItems().add(item);
        menu.show(pullPlayersButton, Side.BOTTOM, 0, 0);
    }

    void returnToOnlinePlayers() {
        if (state.isIoBusy() || onlinePlayerMaps.isEmpty()) return;
        returnToOnlinePlayers(onlinePlayerMaps.values().iterator().next());
    }

    void returnToOnlinePlayers(ParkedOnlineMap entry) {
        if (state.isIoBusy() || !onlinePlayerMaps.containsValue(entry)) return;
        MapSessionController.SaveTarget target = entry.map.target();
        if (target == null) {
            mapSession.leaveCurrentMap(() -> host.switchProject(entry.map.project(), null));
        } else {
            mapSession.switchToMap(target.manifest() == null ? target.file() : target.manifest(), target.levelId());
        }
    }

    void showReturnToPlayersMenu() {
        if (state.isIoBusy() || onlinePlayerMaps.isEmpty()) return;
        if (onlinePlayerMaps.size() == 1 || !canShowOnlineMapMenu(returnToPlayersButton)) {
            returnToOnlinePlayers();
            return;
        }
        String live = liveOnlineMapKey();
        ContextMenu menu = new ContextMenu();
        for (ParkedOnlineMap entry : onlinePlayerMaps.values()) {
            String names = onlinePlayerNamesOn(entry.map.key(), live);
            MenuItem item = new MenuItem(onlineMapLabel(entry.map) + (names.isEmpty() ? "" : " (" + names + ")"));
            item.setOnAction(event -> returnToOnlinePlayers(entry));
            menu.getItems().add(item);
        }
        menu.show(returnToPlayersButton, Side.BOTTOM, 0, 0);
    }

    void updateOnlineMapControls() {
        if (onlineMapControls == null) return;
        boolean hosted = onlineHosted();
        onlineMapControls.setVisible(hosted);
        onlineMapControls.setManaged(hosted);
        pullPlayersButton.setDisable(!hosted || onlinePlayerMaps.isEmpty() || state.isIoBusy());
        returnToPlayersButton.setDisable(!hosted || onlinePlayerMaps.isEmpty() || state.isIoBusy());
    }

    HBox createOnlineMapControls() {
        pullPlayersButton = new Button("Pull players");
        Icons.tooltip(pullPlayersButton, "Choose online players to pull to this map and level");
        pullPlayersButton.setOnAction(event -> showPullPlayersMenu());
        returnToPlayersButton = new Button("Return to players' map");
        Icons.tooltip(returnToPlayersButton, "Return to a map and level online players are on");
        returnToPlayersButton.setOnAction(event -> showReturnToPlayersMenu());
        dmControlVisibility.register("online.pullPlayers", pullPlayersButton);
        dmControlVisibility.register("online.returnToPlayers", returnToPlayersButton);
        HBox controls = new HBox(6, pullPlayersButton, returnToPlayersButton);
        controls.getStyleClass().add("level-switcher");
        controls.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        return controls;
    }

    void prepareOnlineMapSwitch(DmProject next, Path file, MapSessionController.LevelContext level) throws IOException {
        if (onlineHosted() && state.getProject() != null && next != state.getProject()) {
            OnlinePlayerMap live = currentOnlineMap();
            String previousDefault = onlineDefaultMapKey;
            boolean parkedHere = false;
            try {
                if (!onlinePlayerMaps.containsKey(live.key()) && onlineMapOccupied(live.key(), live.key())) {
                    ParkedOnlineMap entry = new ParkedOnlineMap(live);
                    entry.lighting.acceptCommittedState(live.project());
                    onlinePlayerMaps.put(live.key(), entry);
                    parkedHere = true;
                    if (onlineDefaultMapKey == null) onlineDefaultMapKey = live.key();
                }
                ParkedOnlineMap returning = parkedOnlineMap(file, level, next);
                if (returning != null && returning.map.target() != null) saveOnlinePlayerMap(returning);
                if (Tuning.ONLINE_AUTO_PULL_PLAYERS.get()) {
                    for (ParkedOnlineMap entry : List.copyOf(onlinePlayerMaps.values())) {
                        if (entry != returning) saveOnlinePlayerMap(entry);
                    }
                }
            } catch (IOException | RuntimeException failure) {
                if (parkedHere) onlinePlayerMaps.remove(live.key());
                onlineDefaultMapKey = previousDefault;
                throw failure;
            }
        }
    }
}
