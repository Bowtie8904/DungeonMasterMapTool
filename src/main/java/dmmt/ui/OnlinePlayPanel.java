package dmmt.ui;

import dmmt.fx.Icons;
import dmmt.log.Log;
import dmmt.model.DmProject;
import dmmt.model.Tuning;
import dmmt.online.ActorTokenResources;
import dmmt.online.Campaign;
import dmmt.online.CampaignStore;
import dmmt.online.OnlineSessionController;
import dmmt.online.OnlineSessionServer;
import dmmt.online.PasswordHasher;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import javafx.util.Duration;
import org.kordamp.ikonli.materialdesign2.*;

import java.io.IOException;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Sidebar tab for Online Play (3.41): a session header plus sub-tabs for campaigns, players and connected players.
 * The actors live in the {@link PartyDock} at the left edge of the DM map. Not DM control (that is DM Link).
 */
public final class OnlinePlayPanel extends VBox {
    private static final Log LOG = Log.of(OnlinePlayPanel.class);

    /** An adversary on the open map; {@code markerColor} is its DM-only marker color ({@code AdversaryMarkerColors} key) or null. */
    public record MapAdversary(String tokenId, String name, int markedHp, int maxHp, boolean dead, String markerColor) {
        public MapAdversary(String tokenId, String name, int markedHp, int maxHp, boolean dead) {
            this(tokenId, name, markedHp, maxHp, dead, null);
        }
    }

    /** Map-level actions the panel cannot do on its own. */
    public interface Actions {
        void placeActor(Campaign campaign, Campaign.Actor actor);
        void openSheet(Campaign campaign, Campaign.Actor actor);

        /** Opens the hosted campaign's party inventory window. */
        default void openPartyInventory(Campaign campaign) { }

        /** Opens Apply damage without a damage roll, the adversaries selected on the map preselected. */
        default void openApplyDamage() { }

        default void locateOrPlaceActor(Campaign campaign, Campaign.Actor actor) {
            placeActor(campaign, actor);
        }

        default void selectActorToken(Campaign campaign, Campaign.Actor actor) { }

        default List<MapAdversary> mapAdversaries() {
            return List.of();
        }

        default void locateToken(String tokenId) { }

        default void mapAdversariesChanged() { }

        /** Number of actor tokens on the open map that belong to another campaign. */
        int foreignActorTokens(Campaign campaign);

        void removeForeignActorTokens(Campaign campaign);

        default void campaignSelected(Campaign campaign) { }

        default void rosterChanged(List<OnlineSessionServer.RosterEntry> entries) { }

        /** Ids of the actors of the campaign that have a token on the open map. */
        default Set<String> actorsOnMap(Campaign campaign) {
            return Set.of();
        }

        /** Current HP, stress, armor and hope of the actors of the campaign, by actor id. */
        default Map<String, ActorTokenResources> actorResources(Campaign campaign) {
            return Map.of();
        }
    }

    /** Drag payload: the id of an actor of {@link #selectedCampaign()}. */
    public static final DataFormat ACTOR = new DataFormat("application/x-dmmt-actor");
    private static final PseudoClass ACTIVE = PseudoClass.getPseudoClass("open-map");

    private final OnlineSessionController controller;
    private final Actions actions;

    private final Label campaignName = new Label();
    private final Label campaignSystem = new Label();
    private final Region statusDot = new Region();
    private final Label statusText = new Label();
    private final Label linkText = new Label();
    private final Button start = new Button("Start session");
    private final Button stop = new Button("Stop");
    private final Button closeCampaign;
    /** Not part of the layout: pausing uses the pause key or the local API ({@code online.pause}). */
    private final ToggleButton pause = new ToggleButton("Pause");
    /** The campaign's table switch for physical (3D tray) dice. */
    private final CheckBox physicalDice = new CheckBox("Physical dice");
    private final Button copyLink;

    private final TabPane tabs = new TabPane();
    private final Tab playersTab = new Tab("Players");
    private final Tab connectedTab = new Tab("Connected");
    private final TableView<CampaignStore.Summary> campaignTable = new TableView<>();
    private final TableView<Campaign.Player> playerTable = new TableView<>();
    private final TableView<OnlineSessionServer.RosterEntry> rosterTable = new TableView<>();
    private final Label playersHeading = new Label();
    private final Label rosterPlaceholder = new Label();
    private final Timeline rosterTimer;
    private final PartyDock dock;

    private Map<String, OnlineSessionServer.RosterEntry> rosterByPlayer = Map.of();
    private Campaign current;
    private boolean updating;
    /** True while the catalogs are prepared off the JavaFX thread before the session starts. */
    private boolean starting;
    private Consumer<String> campaignMemory;
    private Runnable campaignCloseHandler;
    private String rememberedCampaign = "";

    public OnlinePlayPanel(OnlineSessionController controller, Actions actions) {
        this.controller = controller;
        this.actions = actions;
        getStyleClass().add("online-panel");
        setId("online-panel");
        setSpacing(10);


        copyLink = Icons.button(MaterialDesignC.CONTENT_COPY, "Copy the invite link", this::copyInviteLink);
        start.setGraphic(Icons.icon(MaterialDesignP.PLAY));
        start.getStyleClass().add("primary");
        start.setDefaultButton(false);
        start.setOnAction(e -> startSession());
        stop.setGraphic(Icons.icon(MaterialDesignS.STOP));
        stop.setOnAction(e -> controller.stop());
        closeCampaign = Icons.button(MaterialDesignC.CLOSE, "Close campaign (hides the party list; stop the session first)",
                this::closeCampaign);
        pause.setOnAction(e -> controller.setPaused(pause.isSelected()));
        physicalDice.setTooltip(new Tooltip("Players' dice roll in 3D over the map; off: rolls appear at once."));
        physicalDice.setOnAction(e -> setPhysicalDice(physicalDice.isSelected()));

        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        tabs.getStyleClass().add("online-tabs");
        Tab campaignsTab = new Tab("Campaigns", campaignsPage());
        playersTab.setContent(playersPage());
        connectedTab.setContent(connectedPage());
        tabs.getTabs().addAll(campaignsTab, playersTab, connectedTab);
        VBox.setVgrow(tabs, Priority.ALWAYS);

        dock = new PartyDock(controller, actions, () -> current, this::refresh);

        getChildren().addAll(header(), tabs);

        rosterTimer = new Timeline(new KeyFrame(Duration.seconds(2), e -> refreshRoster()));
        rosterTimer.setCycleCount(Timeline.INDEFINITE);
        refresh();
    }

    /** Ids of controls that can be hidden or driven through the local API. */
    public Map<String, Node> controls() {
        return Map.of("online.start", start, "online.stop", stop, "online.pause", pause,
                "online.copyLink", copyLink);
    }

    /** The party list; the application places it above the library tabs while a campaign is selected. */
    public PartyDock partyDock() {
        return dock;
    }

    /** Called when character resources or the actors on the map changed, so the dock can redraw its rows. */
    public void actorResourcesChanged() {
        dock.refreshStats();
    }

    /** Re-selects a campaign remembered from an earlier run. Ignored while a session runs or the campaign is gone. */
    public void restoreCampaign(String id) {
        if (id == null || id.isBlank() || controller.running()) return;
        try {
            Campaign loaded = store().load(id);
            if (loaded != null) {
                current = loaded;
                refresh();
            }
        } catch (IOException | RuntimeException ex) {
            LOG.warn("Could not restore the last selected Online Play campaign {}", id, ex);
        }
    }

    /** Reports each newly selected campaign id; closing a campaign does not erase the remembered id. */
    public void setCampaignMemory(Consumer<String> remember) {
        campaignMemory = remember;
        rememberedCampaign = current == null ? "" : current.getId();
    }

    /** Sets the callback that disables automatic restoration after closing the selected campaign. */
    public void setCampaignCloseHandler(Runnable handler) {
        campaignCloseHandler = handler;
    }

    Button closeCampaignButton() {
        return closeCampaign;
    }

    public Campaign selectedCampaign() {
        return current;
    }

    public java.util.concurrent.CompletableFuture<OnlineSessionServer.MoveResult> setTokenCondition(
            String tokenId, String type, String name, String conditionId, String iconId, boolean enabled) {
        return controller.setTokenCondition(tokenId, type, name, conditionId, iconId, enabled);
    }

    public Menu tokenControlMenu(String mapId, DmProject.TokenInstance token) {
        Menu menu = new Menu("Player movement control");
        Campaign selected = controller.running() ? controller.campaign() : current;
        if (selected == null || selected.getPlayers().isEmpty()) {
            MenuItem hint = new MenuItem(selected == null
                    ? "Select a campaign in Online Play first" : "Add players in Online Play first");
            hint.setDisable(true);
            menu.getItems().add(hint);
            return menu;
        }
        for (Campaign.Player player : selected.getPlayers()) {
            CheckMenuItem item = new CheckMenuItem(player.getName());
            item.setSelected(dmmt.online.OnlineStateBuilder.controllers(token, null, selected, mapId)
                    .contains(player.getId()));
            item.setOnAction(event -> {
                boolean enabled = item.isSelected();
                try {
                    controller.setTokenControl(selected, mapId, token.getId(), player.getId(), enabled);
                } catch (IOException | IllegalArgumentException ex) {
                    item.setSelected(!enabled);
                    Dialogs.error(window(), "Could not save token control", ex.getMessage());
                }
            });
            menu.getItems().add(item);
        }
        return menu;
    }

    /** The actor of the open campaign that an {@link #ACTOR} drag refers to, or {@code null}. */
    public Campaign.Actor actorForDrop(String actorId) {
        return current == null ? null : current.actor(actorId);
    }

    public void show() {
        refresh();
    }

    // ---------------------------------------------------------------- layout

    private Node header() {
        Label title = new Label("Online Play");
        title.getStyleClass().add("sidebar-title");
        Label subtitle = new Label("Players join from a web browser with restricted access.");
        subtitle.getStyleClass().add("muted");
        subtitle.setWrapText(true);

        campaignName.getStyleClass().add("current-map-name");
        campaignSystem.getStyleClass().add("muted");
        Region grow = new Region();
        HBox.setHgrow(grow, Priority.ALWAYS);
        HBox nameRow = new HBox(6, campaignName, grow, campaignSystem, closeCampaign);
        nameRow.setAlignment(Pos.CENTER_LEFT);

        statusDot.getStyleClass().add("session-status-dot");
        statusText.getStyleClass().add("online-status-text");
        statusText.setWrapText(true);
        HBox statusRow = new HBox(8, statusDot, statusText);
        statusRow.setAlignment(Pos.CENTER_LEFT);

        linkText.getStyleClass().addAll("muted", "online-link");
        linkText.setMaxWidth(Double.MAX_VALUE);
        linkText.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
        HBox.setHgrow(linkText, Priority.ALWAYS);
        HBox linkRow = new HBox(4, linkText, copyLink);
        linkRow.setAlignment(Pos.CENTER_LEFT);
        linkRow.managedProperty().bind(linkRow.visibleProperty());
        linkRow.visibleProperty().bind(linkText.textProperty().isNotEmpty());

        start.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(start, Priority.ALWAYS);
        HBox buttons = new HBox(6, start, stop);

        VBox card = new VBox(8, nameRow, statusRow, linkRow, buttons, physicalDice);
        card.getStyleClass().addAll("session-card", "online-session-card");
        VBox header = new VBox(6, new VBox(2, title, subtitle), card);
        header.getStyleClass().add("session-panel");
        header.setStyle("-fx-padding: 0;");
        return header;
    }

    private void setPhysicalDice(boolean enabled) {
        if (current == null) return;
        try {
            controller.setPhysicalDice(current, enabled);
        } catch (IOException ex) {
            Dialogs.error(window(), "Could not save the physical dice setting", ex.getMessage());
        }
        refresh();
    }

    private Node campaignsPage() {
        Label heading = heading("All campaigns");
        Button add = Icons.button(MaterialDesignP.PLUS, "New campaign", this::createCampaign);
        HBox bar = toolbar(heading, add);

        TableColumn<CampaignStore.Summary, String> name = column("Name", CampaignStore.Summary::name);
        name.setCellFactory(c -> new TableCell<>() {
            @Override protected void updateItem(String value, boolean empty) {
                super.updateItem(value, empty);
                setText(empty ? null : value);
                CampaignStore.Summary row = empty ? null : getTableRow().getItem();
                pseudoClassStateChanged(ACTIVE, row != null && current != null && row.id().equals(current.getId()));
            }
        });
        TableColumn<CampaignStore.Summary, String> system = column("System", CampaignStore.Summary::system);
        TableColumn<CampaignStore.Summary, String> players = column("Players", s -> String.valueOf(s.players()));
        TableColumn<CampaignStore.Summary, String> actors = column("Actors", s -> String.valueOf(s.actors()));
        numeric(players, actors);
        name.setPrefWidth(110);
        system.setPrefWidth(80);
        campaignTable.getColumns().setAll(List.of(name, system));
        styleTable(campaignTable);

        VBox empty = new VBox(8, new Label("No campaigns yet."),
                linkButton("Create your first campaign", this::createCampaign));
        empty.setAlignment(Pos.CENTER);
        campaignTable.setPlaceholder(empty);

        campaignTable.getSelectionModel().selectedItemProperty().addListener((obs, was, now) -> {
            if (updating || now == null) return;
            if (current != null && now.id().equals(current.getId())) return;
            if (controller.running()) {
                Platform.runLater(this::refresh);
                return;
            }
            openCampaign(now);
        });
        campaignTable.setRowFactory(t -> {
            TableRow<CampaignStore.Summary> row = new TableRow<>();
            row.itemProperty().addListener((obs, was, item) -> row.setContextMenu(item == null
                    ? menu(item("New campaign…", MaterialDesignP.PLUS, this::createCampaign))
                    : campaignMenu(item)));
            row.setContextMenu(menu(item("New campaign…", MaterialDesignP.PLUS, this::createCampaign)));
            return row;
        });
        campaignTable.setOnKeyPressed(e -> {
            CampaignStore.Summary selected = campaignTable.getSelectionModel().getSelectedItem();
            if (selected == null) return;
            if (e.getCode() == KeyCode.F2) renameCampaign(selected);
            else if (e.getCode() == KeyCode.DELETE) deleteCampaign(selected);
            else return;
            e.consume();
        });
        return page(bar, campaignTable, hint("Select a campaign to work on it. Right-click for more."));
    }

    private Node playersPage() {
        Button add = Icons.button(MaterialDesignA.ACCOUNT_PLUS_OUTLINE, "Add player", this::addPlayer);
        HBox bar = toolbar(playersHeading, add);
        add.disableProperty().bind(playersHeading.textProperty().isEqualTo(""));

        TableColumn<Campaign.Player, String> name = column("Username", Campaign.Player::getName);
        TableColumn<Campaign.Player, String> password = column("Credentials",
                p -> hasCredentials(p) ? "Configured" : "Missing");
        password.setCellFactory(c -> new TableCell<>() {
            @Override protected void updateItem(String value, boolean empty) {
                super.updateItem(value, empty);
                setText(empty ? null : value);
                getStyleClass().remove("online-warning-text");
                if (!empty && "Missing".equals(value)) getStyleClass().add("online-warning-text");
            }
        });
        TableColumn<Campaign.Player, String> owned = column("Actors", p -> current == null ? "0"
                : String.valueOf(current.getActors().stream().filter(a -> p.getId().equals(a.getOwnerId())).count()));
        numeric(owned);
        TableColumn<Campaign.Player, String> status = column("Status", this::playerStatus);
        status.setCellFactory(c -> new TableCell<>() {
            @Override protected void updateItem(String value, boolean empty) {
                super.updateItem(value, empty);
                setText(empty ? null : value);
                getStyleClass().remove("online-good-text");
                if (!empty && value != null && value.startsWith("Online")) getStyleClass().add("online-good-text");
            }
        });
        name.setPrefWidth(100);
        status.setPrefWidth(90);
        playerTable.getColumns().setAll(List.of(name, password, owned));
        styleTable(playerTable);
        playerTable.setPlaceholder(new Label("No players yet. Right-click to add one."));
        playerTable.setRowFactory(t -> {
            TableRow<Campaign.Player> row = new TableRow<>();
            row.itemProperty().addListener((obs, was, item) -> row.setContextMenu(item == null
                    ? menu(item("Add player…", MaterialDesignA.ACCOUNT_PLUS_OUTLINE, this::addPlayer))
                    : playerMenu(item)));
            row.setContextMenu(menu(item("Add player…", MaterialDesignA.ACCOUNT_PLUS_OUTLINE, this::addPlayer)));
            row.setOnMouseClicked(e -> {
                if (e.getClickCount() == 2 && row.getItem() != null) setPassword(row.getItem());
            });
            return row;
        });
        playerTable.setOnKeyPressed(e -> {
            Campaign.Player selected = playerTable.getSelectionModel().getSelectedItem();
            if (selected == null) return;
            if (e.getCode() == KeyCode.F2) renamePlayer(selected);
            else if (e.getCode() == KeyCode.DELETE) deletePlayer(selected);
            else return;
            e.consume();
        });
        return page(bar, playerTable, hint("Double-click a player to set the password. Right-click for more."));
    }

    private Node connectedPage() {
        TableColumn<OnlineSessionServer.RosterEntry, String> name = column("Player",
                RosterNames::displayName);
        name.setCellFactory(c -> new TableCell<>() {
            {
                setWrapText(true);
            }

            @Override protected double computePrefHeight(double width) {
                // Table rows ask cells for an unconstrained height, so measure at the column width.
                return super.computePrefHeight(c.getWidth());
            }

            @Override protected void updateItem(String value, boolean empty) {
                super.updateItem(value, empty);
                setText(empty ? null : value);
            }
        });
        TableColumn<OnlineSessionServer.RosterEntry, String> tabsColumn = column("Tabs",
                r -> String.valueOf(r.connections()));
        TableColumn<OnlineSessionServer.RosterEntry, String> ping = column("Ping",
                r -> r.pingMs() < 0 ? "–" : r.pingMs() + " ms");
        numeric(tabsColumn, ping);
        ping.setCellFactory(c -> new TableCell<>() {
            @Override protected void updateItem(String value, boolean empty) {
                super.updateItem(value, empty);
                setText(empty ? null : value);
                getStyleClass().removeAll("ping-good", "ping-ok", "ping-bad");
                OnlineSessionServer.RosterEntry row = empty ? null : getTableRow().getItem();
                if (row != null && row.pingMs() >= 0) {
                    getStyleClass().add(row.pingMs() < 80 ? "ping-good" : row.pingMs() < 200 ? "ping-ok" : "ping-bad");
                }
                setAlignment(Pos.CENTER_RIGHT);
            }
        });
        name.setPrefWidth(130);
        rosterTable.getColumns().setAll(List.of(name, tabsColumn, ping));
        styleTable(rosterTable);
        rosterTable.setFixedCellSize(Region.USE_COMPUTED_SIZE);
        rosterPlaceholder.setWrapText(true);
        rosterPlaceholder.setPadding(new Insets(12));
        rosterTable.setPlaceholder(rosterPlaceholder);
        rosterTable.setRowFactory(t -> {
            TableRow<OnlineSessionServer.RosterEntry> row = new TableRow<>();
            row.itemProperty().addListener((obs, was, item) -> row.setContextMenu(item == null ? null
                    : menu(item("Kick " + item.playerName(), MaterialDesignA.ACCOUNT_REMOVE_OUTLINE,
                            () -> kick(item.playerId(), item.playerName())))));
            return row;
        });
        return page(toolbar(heading("Connected players")), rosterTable,
                hint("Ping is measured every few seconds. Right-click a player to kick them."));
    }

    // ---------------------------------------------------------------- refresh

    public void refresh() {
        updating = true;
        try {
            boolean running = controller.running();
            if (running) current = controller.campaign();
            List<CampaignStore.Summary> all = store().list();
            if (current != null && all.stream().noneMatch(s -> s.id().equals(current.getId()))) current = null;
            actions.campaignSelected(current);
            campaignTable.getItems().setAll(all);
            campaignTable.getSelectionModel().clearSelection();
            if (current != null) {
                all.stream().filter(s -> s.id().equals(current.getId())).findFirst()
                        .ifPresent(s -> campaignTable.getSelectionModel().select(s));
            }
            campaignTable.refresh();

            campaignName.setText(current == null ? "No campaign selected" : current.getName());
            if (current == null) {
                if (!campaignName.getStyleClass().contains("unsaved")) campaignName.getStyleClass().add("unsaved");
            } else {
                campaignName.getStyleClass().remove("unsaved");
            }
            campaignSystem.setText(current == null ? "" : systemOf(current));
            statusDot.getStyleClass().removeAll("live", "busy");
            if (running) statusDot.getStyleClass().add(controller.paused() ? "busy" : "live");
            statusText.setText(statusLine(running));
            linkText.setText(running ? controller.inviteLink() : "");
            start.setDisable(running || starting || current == null);
            stop.setDisable(!running);
            closeCampaign.setVisible(current != null);
            closeCampaign.setManaged(current != null);
            closeCampaign.setDisable(running);
            pause.setDisable(!running);
            pause.setSelected(running && controller.paused());
            physicalDice.setDisable(current == null);
            physicalDice.setSelected(current != null && current.isPhysicalDice());
            copyLink.setDisable(!running);

            playersHeading.setText(current == null ? "" : "Players of " + current.getName());
            playerTable.setPlaceholder(new Label(current == null ? "Select a campaign first."
                    : "No players yet. Right-click to add one."));
            refreshRoster();
            dock.refresh();
            reportCampaign();
            if (running) rosterTimer.play();
            else rosterTimer.stop();
        } finally {
            updating = false;
        }
    }

    private void reportCampaign() {
        String id = current == null ? "" : current.getId();
        if (id.isEmpty() || campaignMemory == null || id.equals(rememberedCampaign)) return;
        rememberedCampaign = id;
        campaignMemory.accept(id);
    }

    private void closeCampaign() {
        if (current == null || controller.running()) return;
        current = null;
        rememberedCampaign = "";
        if (campaignCloseHandler != null) campaignCloseHandler.run();
        refresh();
    }

    public void actorLightSettingsChanged(String campaignId, String actorId, Campaign.ActorLightSettings settings) {
        if (current == null || !current.getId().equals(campaignId)) return;
        var actor = current.actor(actorId);
        if (actor != null) actor.setEquipmentLightSettings(settings);
    }

    private void refreshRoster() {
        boolean running = controller.running() && controller.server() != null;
        List<OnlineSessionServer.RosterEntry> entries = running ? controller.server().roster() : List.of();
        actions.rosterChanged(entries);
        Map<String, OnlineSessionServer.RosterEntry> byPlayer = new HashMap<>();
        entries.forEach(r -> byPlayer.put(r.playerId(), r));
        rosterByPlayer = byPlayer;
        String selectedId = Optional.ofNullable(rosterTable.getSelectionModel().getSelectedItem())
                .map(OnlineSessionServer.RosterEntry::playerId).orElse(null);
        rosterTable.getItems().setAll(entries);
        entries.stream().filter(r -> r.playerId().equals(selectedId)).findFirst()
                .ifPresent(r -> rosterTable.getSelectionModel().select(r));
        rosterPlaceholder.setText(running ? "No players connected yet. Share the invite link."
                : "Start the session to see connected players.");
        connectedTab.setText(running && !entries.isEmpty() ? "Connected (" + entries.size() + ")" : "Connected");
        dock.setPresence(running, byPlayer.keySet());

        String selectedPlayer = Optional.ofNullable(playerTable.getSelectionModel().getSelectedItem())
                .map(Campaign.Player::getId).orElse(null);
        playerTable.getItems().setAll(current == null ? List.of() : current.getPlayers());
        playerTable.getItems().stream().filter(p -> p.getId().equals(selectedPlayer)).findFirst()
                .ifPresent(p -> playerTable.getSelectionModel().select(p));
        playerTable.refresh();
    }

    private String statusLine(boolean running) {
        if (!running) return current == null ? "Offline. Select or create a campaign." : "Offline. Nothing is hosted yet.";
        OnlineSessionServer server = controller.server();
        if (controller.paused()) {
            String key = Tuning.ONLINE_PAUSE_KEY.get().trim();
            return key.isEmpty() ? "Paused" : "Paused · press " + keyLabel(key) + " to resume";
        }
        String key = Tuning.ONLINE_PAUSE_KEY.get().trim();
        return "Live" + (server == null ? "" : " on port " + server.port())
                + (key.isEmpty() ? "" : " · " + keyLabel(key) + " pauses");
    }

    private static String keyLabel(String key) {
        try {
            return KeyCode.valueOf(key.toUpperCase(Locale.ROOT)).getName();
        } catch (IllegalArgumentException ex) {
            return key;
        }
    }

    private String playerStatus(Campaign.Player player) {
        if (!controller.running()) return "–";
        OnlineSessionServer.RosterEntry entry = rosterByPlayer.get(player.getId());
        if (entry == null) return "Offline";
        return entry.pingMs() < 0 ? "Online" : "Online · " + entry.pingMs() + " ms";
    }

    // ---------------------------------------------------------------- campaigns

    private ContextMenu campaignMenu(CampaignStore.Summary summary) {
        boolean running = controller.running();
        boolean active = current != null && summary.id().equals(current.getId());
        MenuItem open = item("Open", MaterialDesignF.FOLDER_OPEN_OUTLINE, () -> openCampaign(summary));
        open.setDisable(running || active);
        MenuItem delete = item("Delete…", MaterialDesignD.DELETE_OUTLINE, () -> deleteCampaign(summary));
        delete.setDisable(running && active);
        return menu(open, item("Rename…", MaterialDesignR.RENAME_BOX, () -> renameCampaign(summary)),
                new SeparatorMenuItem(),
                item("New campaign…", MaterialDesignP.PLUS, this::createCampaign),
                new SeparatorMenuItem(), delete);
    }

    private void openCampaign(CampaignStore.Summary summary) {
        if (controller.running()) return;
        try {
            current = store().load(summary.id());
        } catch (IOException ex) {
            Dialogs.error(window(), "Could not open the campaign", ex.getMessage());
            current = null;
        }
        Platform.runLater(this::refresh);
    }

    private Function<String, String> campaignNameProblem(String exceptId) {
        return name -> {
            if (name == null || name.isBlank()) return "Enter a name.";
            boolean taken = store().list().stream()
                    .anyMatch(s -> !s.id().equals(exceptId) && s.name() != null && s.name().equalsIgnoreCase(name.trim()));
            return taken ? "A campaign with this name already exists." : null;
        };
    }

    private void createCampaign() {
        OnlineDialogs.createCampaign(window(), campaignNameProblem(null)).ifPresent(created -> {
            try {
                Campaign campaign = store().create(created.name(), created.system());
                if (!controller.running()) current = campaign;
                refresh();
            } catch (IOException ex) {
                Dialogs.error(window(), "Could not create the campaign", ex.getMessage());
            }
        });
    }

    private void renameCampaign(CampaignStore.Summary summary) {
        Dialogs.askText(window(), "Rename campaign", "Rename " + summary.name(), MaterialDesignR.RENAME_BOX,
                "Rename", summary.name(), campaignNameProblem(summary.id())).ifPresent(name -> {
            try {
                if (current != null && current.getId().equals(summary.id())) {
                    current.setName(name);
                    controller.campaignEdited(current);
                } else {
                    Campaign campaign = store().load(summary.id());
                    campaign.setName(name);
                    store().save(campaign);
                }
            } catch (IOException ex) {
                Dialogs.error(window(), "Could not rename the campaign", ex.getMessage());
            }
            refresh();
        });
    }

    private void deleteCampaign(CampaignStore.Summary summary) {
        boolean active = current != null && summary.id().equals(current.getId());
        if (active && controller.running()) {
            Dialogs.error(window(), "Campaign in use", "Stop the online session before deleting this campaign.");
            return;
        }
        if (!Dialogs.confirmDanger(window(), "Delete campaign", "Delete " + summary.name() + "?",
                "Its players, actors, fog memory and chat history are deleted. Maps are not changed.", "Delete")) {
            return;
        }
        try {
            store().delete(summary.id());
        } catch (IOException ex) {
            Dialogs.error(window(), "Could not delete the campaign", ex.getMessage());
        }
        if (active) current = null;
        refresh();
    }

    // ---------------------------------------------------------------- players

    private ContextMenu playerMenu(Campaign.Player player) {
        boolean online = rosterByPlayer.containsKey(player.getId());
        MenuItem kick = item("Kick", MaterialDesignA.ACCOUNT_REMOVE_OUTLINE, () -> kick(player.getId(), player.getName()));
        kick.setDisable(!online);
        return menu(item("Set password…", MaterialDesignL.LOCK_OUTLINE, () -> setPassword(player)),
                item("Rename…", MaterialDesignR.RENAME_BOX, () -> renamePlayer(player)),
                kick, new SeparatorMenuItem(),
                item("Add player…", MaterialDesignA.ACCOUNT_PLUS_OUTLINE, this::addPlayer),
                new SeparatorMenuItem(),
                item("Delete…", MaterialDesignD.DELETE_OUTLINE, () -> deletePlayer(player)));
    }

    static Function<String, String> playerNameProblem(Campaign campaign, String exceptId) {
        return name -> {
            if (name == null || name.isBlank()) return "Enter a username.";
            boolean taken = campaign.getPlayers().stream()
                    .anyMatch(p -> !p.getId().equals(exceptId) && p.getName().equalsIgnoreCase(name.trim()));
            return taken ? "A player with this username already exists." : null;
        };
    }

    private void addPlayer() {
        if (current == null) return;
        OnlineDialogs.addPlayer(window(), playerNameProblem(current, null)).ifPresent(created -> {
            current.getPlayers().add(Campaign.Player.builder().name(created.name())
                    .passwordHash(PasswordHasher.hash(created.password())).build());
            persist();
        });
    }

    private void setPassword(Campaign.Player player) {
        OnlineDialogs.setPassword(window(), player.getName()).ifPresent(password -> {
            player.setPasswordHash(PasswordHasher.hash(password));
            signOut(player.getId(), "Your password was changed by the DM");
            persist();
        });
    }

    private void renamePlayer(Campaign.Player player) {
        Dialogs.askText(window(), "Rename player", "Rename " + player.getName(), MaterialDesignR.RENAME_BOX,
                "Rename", player.getName(), playerNameProblem(current, player.getId())).ifPresent(name -> {
            if (name.equals(player.getName())) return;
            player.setName(name);
            signOut(player.getId(), "Your username was changed by the DM");
            persist();
        });
    }

    private void deletePlayer(Campaign.Player player) {
        if (!Dialogs.confirmDanger(window(), "Delete player", "Delete " + player.getName() + "?",
                "Their actors become unassigned and they are signed out.", "Delete")) {
            return;
        }
        current.getPlayers().remove(player);
        current.getActors().forEach(a -> {
            if (player.getId().equals(a.getOwnerId())) a.setOwnerId(null);
        });
        current.getControlledTokens().removeIf(l -> player.getId().equals(l.getPlayerId()));
        signOut(player.getId(), "Removed by the DM");
        persist();
    }

    private void kick(String playerId, String name) {
        if (controller.server() == null) return;
        if (Dialogs.confirmDanger(window(), "Kick player", "Kick " + name + "?",
                "All of their browser tabs are disconnected. They can sign in again.", "Kick")) {
            controller.server().kick(playerId, "Removed by the DM");
            refreshRoster();
        }
    }

    private void signOut(String playerId, String reason) {
        if (controller.running() && controller.server() != null) controller.server().kick(playerId, reason);
    }

    private static boolean hasCredentials(Campaign.Player player) {
        return player.getPasswordHash() != null && !player.getPasswordHash().isBlank();
    }

    // ---------------------------------------------------------------- helpers

    private CampaignStore store() {
        return controller.store();
    }

    private Window window() {
        return getScene() == null ? null : getScene().getWindow();
    }

    private void persist() {
        if (current == null) return;
        try {
            controller.campaignEdited(current);
        } catch (IOException ex) {
            Dialogs.error(window(), "Could not save the campaign", ex.getMessage());
        }
        refresh();
    }

    private void copyInviteLink() {
        if (!controller.running()) return;
        ClipboardContent content = new ClipboardContent();
        content.putString(controller.inviteLink());
        Clipboard.getSystemClipboard().setContent(content);
    }

    /**
     * Starts hosting {@code current}. The catalog folder is brought up to the shipped catalogs first on a worker thread (on a
     * fresh install that copies every catalog file), with a progress dialog, so the window stays responsive; the server then
     * starts on the JavaFX thread.
     */
    private void startSession() {
        if (current == null || starting || controller.running()) return;
        Campaign selected = current;
        starting = true;
        refresh();
        RemoteBusyDialog busy = new RemoteBusyDialog(window());
        Runnable finished = busy.begin("Starting the online session", "Preparing the Daggerheart catalogs...");
        CatalogProgress progress = new CatalogProgress(busy);
        Thread worker = new Thread(() -> {
            try {
                controller.prepareCatalogs(progress);
            } catch (RuntimeException ex) {
                LOG.warn("Could not prepare the catalogs before hosting", ex);
            }
            Platform.runLater(() -> {
                finished.run();
                starting = false;
                try {
                    if (current == selected) controller.start(selected);
                } catch (IOException | RuntimeException ex) {
                    Dialogs.error(window(), "Could not start the online session", ex.getMessage());
                }
                refresh();
            });
        }, "online-catalog-prepare");
        worker.setDaemon(true);
        worker.start();
    }

    /** Forwards catalog update progress to the busy dialog, at most one pending JavaFX update at a time. */
    private static final class CatalogProgress implements dmmt.online.ShippedCatalogs.Listener {
        private final RemoteBusyDialog busy;
        private final java.util.concurrent.atomic.AtomicLong latest = new java.util.concurrent.atomic.AtomicLong(-1);

        CatalogProgress(RemoteBusyDialog busy) {
            this.busy = busy;
        }

        @Override
        public void progress(int done, int total) {
            long packed = ((long) done << 32) | (total & 0xffffffffL);
            if (latest.getAndSet(packed) != -1) return;
            Platform.runLater(() -> {
                long value = latest.getAndSet(-1);
                int shownDone = (int) (value >>> 32);
                int shownTotal = (int) value;
                busy.progress(shownTotal <= 0 ? -1 : (double) shownDone / shownTotal,
                        shownDone + " of " + shownTotal + " catalog files");
            });
        }
    }

    private static String systemOf(Campaign campaign) {
        return campaign.getSystem() == null || campaign.getSystem().isBlank() ? Campaign.DEFAULT_SYSTEM : campaign.getSystem();
    }

    static String normalize(String folder) {
        if (folder == null) return "";
        String trimmed = folder.replace('\\', '/').trim();
        while (trimmed.startsWith("/")) trimmed = trimmed.substring(1);
        while (trimmed.endsWith("/")) trimmed = trimmed.substring(0, trimmed.length() - 1);
        return trimmed;
    }

    static String parentOf(String folder) {
        int slash = folder.lastIndexOf('/');
        return slash < 0 ? "" : folder.substring(0, slash);
    }

    static String join(String parent, String name) {
        return parent == null || parent.isEmpty() ? name : parent + "/" + name;
    }

    private static Label heading(String text) {
        Label label = new Label(text);
        label.getStyleClass().add("online-heading");
        return label;
    }

    private static HBox toolbar(Label heading, Node... buttons) {
        heading.getStyleClass().add("online-heading");
        heading.setMaxWidth(Double.MAX_VALUE);
        heading.setTextOverrun(OverrunStyle.ELLIPSIS);
        HBox.setHgrow(heading, Priority.ALWAYS);
        HBox bar = new HBox(2, heading);
        bar.getChildren().addAll(buttons);
        bar.getStyleClass().add("toolbar-row");
        bar.setAlignment(Pos.CENTER_LEFT);
        return bar;
    }

    private static Label hint(String text) {
        Label label = new Label(text);
        label.getStyleClass().addAll("muted", "online-hint");
        label.setWrapText(true);
        return label;
    }

    private static Hyperlink linkButton(String text, Runnable action) {
        Hyperlink link = new Hyperlink(text);
        link.setOnAction(e -> action.run());
        return link;
    }

    private static VBox page(Node... children) {
        VBox page = new VBox(8, children);
        page.getStyleClass().add("online-page");
        page.setPadding(new Insets(8, 0, 0, 0));
        for (Node child : children) {
            if (child instanceof TableView<?> || child instanceof TreeView<?> || child instanceof StackPane) {
                VBox.setVgrow(child, Priority.ALWAYS);
            }
        }
        return page;
    }

    private static <S> TableColumn<S, String> column(String title, Function<S, String> value) {
        TableColumn<S, String> column = new TableColumn<>(title);
        column.setCellValueFactory(c -> new javafx.beans.property.ReadOnlyStringWrapper(
                c.getValue() == null ? "" : Objects.requireNonNullElse(value.apply(c.getValue()), "")));
        column.setReorderable(false);
        column.setStyle("-fx-alignment: CENTER-LEFT;");
        return column;
    }

    @SafeVarargs
    private static <S> void numeric(TableColumn<S, String>... columns) {
        for (TableColumn<S, String> column : columns) {
            column.setPrefWidth(52);
            column.setMinWidth(44);
            column.setStyle("-fx-alignment: CENTER-RIGHT;");
        }
    }

    private static void styleTable(TableView<?> table) {
        table.getStyleClass().add("online-table");
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.getSelectionModel().setSelectionMode(SelectionMode.SINGLE);
        table.setFixedCellSize(28);
    }

    static MenuItem item(String text, org.kordamp.ikonli.Ikon icon, Runnable action) {
        MenuItem item = new MenuItem(text, Icons.icon(icon));
        item.setOnAction(e -> action.run());
        return item;
    }

    private static ContextMenu menu(MenuItem... items) {
        return new ContextMenu(items);
    }
}
