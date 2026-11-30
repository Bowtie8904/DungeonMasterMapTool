package dmmt.ui;

import dmmt.model.DmProject;
import dmmt.online.ActorTokenResources;
import dmmt.online.Campaign;
import dmmt.online.OnlineSessionController;
import dmmt.render.TokenArt;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.DoubleProperty;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.geometry.Side;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.SnapshotParameters;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.RadioMenuItem;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.control.TreeCell;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.DataFormat;
import javafx.scene.input.Dragboard;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.ArcType;
import javafx.scene.shape.Circle;
import javafx.stage.FileChooser;
import javafx.stage.Window;
import javafx.util.Duration;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignA;
import org.kordamp.ikonli.materialdesign2.MaterialDesignB;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignD;
import org.kordamp.ikonli.materialdesign2.MaterialDesignE;
import org.kordamp.ikonli.materialdesign2.MaterialDesignF;
import org.kordamp.ikonli.materialdesign2.MaterialDesignI;
import org.kordamp.ikonli.materialdesign2.MaterialDesignM;
import org.kordamp.ikonli.materialdesign2.MaterialDesignP;
import org.kordamp.ikonli.materialdesign2.MaterialDesignR;
import org.kordamp.ikonli.materialdesign2.MaterialDesignS;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Party list of the selected Online Play campaign, shown above the library tabs. It shows the enabled actors with their owner,
 * presence, map state and resources, and is the single place to place, open, organise and edit actors. Disabled actors
 * are listed only while {@link #showDisabledProperty()} is on.
 */
public final class PartyDock extends VBox {
    private static final DataFormat ACTOR_FOLDER = new DataFormat("application/x-dmmt-actor-folder");
    private static final PseudoClass DROP_TARGET = PseudoClass.getPseudoClass("drop-target");
    private static final double ACTOR_ROW = 46;
    private static final double FOLDER_ROW = 30;
    private static final double AVATAR = 38;
    private static final double CHIP_AVATAR = 38;
    private static final double CHIP_WIDTH = 82;
    private static final double CHIP_HEIGHT = 90;
    private static final double PILL_WIDTH = 58;
    private static final double MIN_TREE_HEIGHT = 60;
    private static final Color RING = Color.web("#e8a33d");
    private static final Color RING_IDLE = Color.web("#5b6270");
    private static final Color SURFACE = Color.web("#1d2025");

    /** A node of the actor tree: a folder ({@code actor == null}) or an actor. */
    private record ActorItem(String folder, Campaign.Actor actor) {
        String name() {
            if (actor != null) return actor.getName();
            int slash = folder.lastIndexOf('/');
            return slash < 0 ? folder : folder.substring(slash + 1);
        }
    }

    public enum Density {
        ROWS, CHIPS;

        public static Density fromSetting(String value) {
            return "chips".equalsIgnoreCase(value) ? CHIPS : ROWS;
        }

        public String settingValue() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private final OnlineSessionController controller;
    private final OnlinePlayPanel.Actions actions;
    private final Supplier<Campaign> campaigns;
    private final Runnable changed;

    private final BooleanProperty collapsed = new SimpleBooleanProperty(false);
    private final BooleanProperty showDisabled = new SimpleBooleanProperty(false);
    private final DoubleProperty userHeight = new SimpleDoubleProperty(0);
    private final ObjectProperty<Density> density = new SimpleObjectProperty<>(Density.ROWS);
    private final BooleanProperty partyAvailable = new SimpleBooleanProperty(false);

    private final ToggleButton collapseToggle = new ToggleButton("PARTY");
    private final Label count = new Label();
    private final Button addActor;
    private final ToggleButton searchToggle;
    private final ToggleButton disabledToggle;
    private final FontIcon disabledIcon = Icons.icon(MaterialDesignE.EYE_OFF_OUTLINE);
    private final Label hiddenCount = new Label();
    private final Button more;
    private final TextField search = new TextField();
    private final TreeView<ActorItem> tree = new TreeView<>();
    private final FlowPane chips = new FlowPane(6, 6);
    private final ScrollPane chipScroll = new ScrollPane(chips);
    private final StackPane treeStack = new StackPane();
    private final HBox header = new HBox(4);
    private final VBox mapAdversarySection = new VBox(4);
    private final VBox mapAdversaryRows = new VBox(2);
    private final ScrollPane mapAdversaryScroll = new ScrollPane(mapAdversaryRows);
    private final Label mapAdversaryCount = new Label();
    private final Label emptyText = new Label();
    private final Hyperlink emptyAction = new Hyperlink();
    private final VBox empty = new VBox(2, emptyText, emptyAction);
    private final HBox foreignBox = new HBox(6);
    private final Label foreignLabel = new Label();
    private final StackPane grip = new StackPane(new Region());
    private final VBox body = new VBox(4);
    private final Timeline mapPoll;

    private final Set<String> collapsedFolders = new HashSet<>();
    private Set<String> onlinePlayers = Set.of();
    private boolean hosting;
    private Set<String> onMap = Set.of();
    private Map<String, ActorTokenResources> resources = Map.of();
    private List<OnlinePlayPanel.MapAdversary> mapAdversaries = List.of();
    private List<Campaign.Actor> shortcutActors = List.of();
    private String shownCampaign;
    private Runnable emptyActionHandler = () -> { };
    private boolean updating;
    private double dragStartY;
    private double dragStartHeight;

    public PartyDock(OnlineSessionController controller, OnlinePlayPanel.Actions actions,
                     Supplier<Campaign> campaigns, Runnable changed) {
        this.controller = controller;
        this.actions = actions;
        this.campaigns = campaigns;
        this.changed = changed;
        getStyleClass().add("party-dock");
        setId("party-dock");

        collapseToggle.getStyleClass().add("party-collapse");
        collapseToggle.setFocusTraversable(false);
        collapseToggle.setGraphic(Icons.icon(MaterialDesignC.CHEVRON_DOWN));
        collapseToggle.selectedProperty().bindBidirectional(collapsed);
        Icons.tooltip(collapseToggle, "Collapse or expand the party list");
        collapsed.addListener((obs, was, now) -> collapseToggle.setGraphic(Icons.icon(now
                ? MaterialDesignC.CHEVRON_RIGHT : MaterialDesignC.CHEVRON_DOWN)));
        count.getStyleClass().add("party-badge");
        count.managedProperty().bind(count.visibleProperty());
        count.setTooltip(new Tooltip("Press 1–9 to locate or place the first nine listed actors."));

        addActor = headerButton(Icons.button(MaterialDesignP.PLUS, "New actor", () -> addActor("")));
        more = headerButton(Icons.button(MaterialDesignD.DOTS_VERTICAL, "More party actions", this::showMoreMenu));
        searchToggle = headerToggle(Icons.toggle(MaterialDesignM.MAGNIFY, "Search actors or owners"));
        searchToggle.selectedProperty().addListener((obs, was, now) -> {
            if (now) {
                Platform.runLater(search::requestFocus);
            } else {
                search.clear();
            }
        });

        hiddenCount.getStyleClass().add("party-count-badge");
        hiddenCount.setMouseTransparent(true);
        hiddenCount.visibleProperty().bind(hiddenCount.textProperty().isNotEmpty());
        StackPane.setAlignment(hiddenCount, Pos.TOP_RIGHT);
        disabledToggle = headerToggle(Icons.toggle(MaterialDesignE.EYE_OFF_OUTLINE, "Show disabled actors"));
        disabledToggle.setGraphic(new StackPane(disabledIcon, hiddenCount));
        disabledToggle.selectedProperty().bindBidirectional(showDisabled);
        showDisabled.addListener((obs, was, now) -> {
            disabledIcon.setIconCode(now ? MaterialDesignE.EYE_OUTLINE : MaterialDesignE.EYE_OFF_OUTLINE);
            rebuild();
        });

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        header.getChildren().setAll(collapseToggle, count, spacer, addActor, searchToggle, disabledToggle, more);
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("party-header");
        header.visibleProperty().bind(partyAvailable);
        header.managedProperty().bind(header.visibleProperty());

        search.setPromptText("Search actors or owners");
        search.getStyleClass().add("online-search");
        search.managedProperty().bind(search.visibleProperty());
        search.visibleProperty().bind(searchToggle.selectedProperty());
        search.textProperty().addListener((obs, was, now) -> {
            if (!updating) rebuild();
        });
        search.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                searchToggle.setSelected(false);
                e.consume();
            }
        });

        tree.setShowRoot(false);
        tree.getStyleClass().add("party-tree");
        tree.setMinHeight(0);
        tree.setCellFactory(t -> new ActorCell());
        tree.setContextMenu(menu(
                OnlinePlayPanel.item("New actor…", MaterialDesignP.PLUS, () -> addActor("")),
                OnlinePlayPanel.item("New testing character…", MaterialDesignP.PLUS, () -> addActor("", true)),
                OnlinePlayPanel.item("New folder…", MaterialDesignF.FOLDER_PLUS_OUTLINE, () -> addFolder(""))));
        tree.setOnKeyPressed(e -> {
            TreeItem<ActorItem> selected = tree.getSelectionModel().getSelectedItem();
            if (selected == null || selected.getValue() == null) return;
            ActorItem item = selected.getValue();
            if (e.getCode() == KeyCode.F2) {
                if (item.actor() != null) renameActor(item.actor());
                else renameFolder(item.folder());
            } else if (e.getCode() == KeyCode.DELETE) {
                if (item.actor() != null) removeActor(item.actor());
                else deleteFolder(item.folder());
            } else {
                return;
            }
            e.consume();
        });

        empty.getStyleClass().add("party-empty");
        emptyText.getStyleClass().add("online-hint");
        emptyText.setWrapText(true);
        emptyAction.setOnAction(e -> emptyActionHandler.run());
        empty.managedProperty().bind(empty.visibleProperty());
        empty.setVisible(false);
        chips.getStyleClass().add("party-chips");
        chips.setPrefWrapLength(260);
        chips.widthProperty().addListener((obs, was, now) -> updateHeight());
        chipScroll.setFitToWidth(true);
        chipScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        chipScroll.setMinHeight(0);
        chipScroll.getStyleClass().add("party-chip-scroll");
        treeStack.getChildren().setAll(tree, chipScroll, empty);
        StackPane.setAlignment(empty, Pos.TOP_LEFT);
        treeStack.setMinHeight(0);
        VBox.setVgrow(treeStack, Priority.ALWAYS);

        foreignLabel.setWrapText(true);
        foreignLabel.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(foreignLabel, Priority.ALWAYS);
        Hyperlink cleanup = new Hyperlink("Remove");
        cleanup.setOnAction(e -> {
            Campaign campaign = campaigns.get();
            if (campaign != null) {
                actions.removeForeignActorTokens(campaign);
                changed.run();
            }
        });
        foreignBox.getChildren().setAll(Icons.icon(MaterialDesignA.ALERT_CIRCLE_OUTLINE), foreignLabel, cleanup);
        foreignBox.setAlignment(Pos.CENTER_LEFT);
        foreignBox.getStyleClass().add("online-warning");
        foreignBox.managedProperty().bind(foreignBox.visibleProperty());
        foreignBox.setVisible(false);

        grip.getStyleClass().add("party-grip");
        grip.getChildren().getFirst().getStyleClass().add("party-grip-handle");
        grip.setCursor(Cursor.V_RESIZE);
        grip.managedProperty().bind(grip.visibleProperty());
        grip.setOnMousePressed(e -> {
            dragStartY = e.getScreenY();
            dragStartHeight = treeStack.getHeight();
        });
        grip.setOnMouseDragged(e -> {
            userHeight.set(Math.max(MIN_TREE_HEIGHT, dragStartHeight + e.getScreenY() - dragStartY));
            updateHeight();
        });
        grip.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) {
                userHeight.set(0);
                updateHeight();
            }
        });

        body.getChildren().addAll(search, treeStack, foreignBox, grip);
        body.managedProperty().bind(body.visibleProperty());
        body.visibleProperty().bind(partyAvailable.and(collapsed.not()));
        VBox.setVgrow(body, Priority.ALWAYS);
        Label mapHeading = new Label("ON THIS MAP");
        mapHeading.getStyleClass().add("party-map-heading");
        mapAdversaryCount.getStyleClass().add("party-badge");
        HBox mapAdversaryHeader = new HBox(5, mapHeading, mapAdversaryCount);
        mapAdversaryHeader.setAlignment(Pos.CENTER_LEFT);
        mapAdversarySection.getStyleClass().add("party-map-adversaries");
        mapAdversaryScroll.setFitToWidth(true);
        mapAdversaryScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        mapAdversaryScroll.setMinHeight(0);
        mapAdversaryScroll.setPrefHeight(105);
        mapAdversaryScroll.setMaxHeight(120);
        mapAdversaryScroll.getStyleClass().add("party-map-adversary-scroll");
        mapAdversarySection.getChildren().addAll(mapAdversaryHeader, mapAdversaryScroll);
        mapAdversarySection.setManaged(false);
        mapAdversarySection.setVisible(false);
        mapAdversarySection.setMaxHeight(150);
        getChildren().addAll(header, body, mapAdversarySection);

        mapPoll = new Timeline(new KeyFrame(Duration.seconds(1), e -> pollMap()));
        mapPoll.setCycleCount(Timeline.INDEFINITE);
        sceneProperty().addListener((obs, was, now) -> updatePolling());
        density.addListener((obs, was, now) -> {
            updateDensity();
            rebuild();
        });
        userHeight.addListener((obs, was, now) -> updateHeight());
        refresh();
    }

    // ---------------------------------------------------------------- state

    /** Whether only the header row is shown. Persisted by the application. */
    public BooleanProperty collapsedProperty() {
        return collapsed;
    }

    /** Whether disabled actors are listed too. Persisted by the application. */
    public BooleanProperty showDisabledProperty() {
        return showDisabled;
    }

    /** Height of the list area in pixels chosen with the grip, or 0 to fit the content. */
    public DoubleProperty userHeightProperty() {
        return userHeight;
    }

    public ObjectProperty<Density> densityProperty() {
        return density;
    }

    public boolean hasMapAdversaries() {
        return !mapAdversaries.isEmpty();
    }

    int mapAdversaryCount() {
        return mapAdversaries.size();
    }

    Button mapAdversaryButton(int index) {
        return (Button) mapAdversaryRows.getChildren().get(index);
    }

    int chipCount() {
        return chips.getChildren().size();
    }

    public boolean containsFocus(Node node) {
        for (Node current = node; current != null; current = current.getParent()) {
            if (current == this) return true;
        }
        return false;
    }

    public boolean activateNumberShortcut(int number) {
        Campaign campaign = campaigns.get();
        if (campaign == null || number < 1 || number > 9 || number > shortcutActors.size()) return false;
        Campaign.Actor actor = shortcutActors.get(number - 1);
        select(tree.getRoot(), "a:" + actor.getId()).ifPresent(item -> {
            for (TreeItem<ActorItem> parent = item.getParent(); parent != null; parent = parent.getParent()) {
                parent.setExpanded(true);
            }
            tree.scrollTo(tree.getRow(item));
        });
        actions.selectActorToken(campaign, actor);
        actions.locateOrPlaceActor(campaign, actor);
        return true;
    }

    public static int shortcutNumber(KeyCode code) {
        return switch (code) {
            case DIGIT1, NUMPAD1 -> 1;
            case DIGIT2, NUMPAD2 -> 2;
            case DIGIT3, NUMPAD3 -> 3;
            case DIGIT4, NUMPAD4 -> 4;
            case DIGIT5, NUMPAD5 -> 5;
            case DIGIT6, NUMPAD6 -> 6;
            case DIGIT7, NUMPAD7 -> 7;
            case DIGIT8, NUMPAD8 -> 8;
            case DIGIT9, NUMPAD9 -> 9;
            default -> 0;
        };
    }

    public ToggleButton collapseToggle() {
        return collapseToggle;
    }

    public ToggleButton showDisabledToggle() {
        return disabledToggle;
    }

    /** Rebuilds the list from the selected campaign; called whenever the campaign or its actors may have changed. */
    public void refresh() {
        Campaign campaign = campaigns.get();
        String id = campaign == null ? null : campaign.getId();
        updating = true;
        try {
            if (!Objects.equals(id, shownCampaign)) {
                shownCampaign = id;
                collapsedFolders.clear();
                searchToggle.setSelected(false);
                search.clear();
            }
        } finally {
            updating = false;
        }
        partyAvailable.set(campaign != null);
        resources = campaign == null ? Map.of() : actions.actorResources(campaign);
        onMap = campaign == null ? Set.of() : actions.actorsOnMap(campaign);
        refreshMapAdversaries(true);
        addActor.setDisable(campaign == null);
        more.setDisable(campaign == null);
        searchToggle.setDisable(campaign == null);
        int foreign = campaign == null ? 0 : actions.foreignActorTokens(campaign);
        foreignLabel.setText(foreign + " actor token(s) on this map belong to another campaign.");
        foreignBox.setVisible(foreign > 0);
        rebuild();
    }

    /** Players that are connected now; {@code hosting} is false while no session runs. */
    public void setPresence(boolean hosting, Set<String> online) {
        Set<String> copy = Set.copyOf(online);
        if (this.hosting == hosting && onlinePlayers.equals(copy)) return;
        this.hosting = hosting;
        onlinePlayers = copy;
        tree.refresh();
        rebuildChips();
    }

    /** Re-reads character resources and map state without rebuilding the tree. */
    public void refreshStats() {
        Campaign campaign = campaigns.get();
        resources = campaign == null ? Map.of() : actions.actorResources(campaign);
        onMap = campaign == null ? Set.of() : actions.actorsOnMap(campaign);
        refreshMapAdversaries(true);
        tree.refresh();
        rebuildChips();
    }

    /** Names of the listed actors in display order; for tests. */
    List<String> listedActorNames() {
        List<String> names = new ArrayList<>();
        collectNames(tree.getRoot(), names);
        return names;
    }

    List<String> listedFolderPaths() {
        List<String> folders = new ArrayList<>();
        collectFolders(tree.getRoot(), folders);
        return folders;
    }

    String countText() {
        return count.getText();
    }

    String hiddenCountText() {
        return hiddenCount.getText();
    }

    String emptyMessage() {
        return empty.isVisible() ? emptyText.getText() : "";
    }

    private static void collectNames(TreeItem<ActorItem> parent, List<String> names) {
        if (parent == null) return;
        for (TreeItem<ActorItem> child : parent.getChildren()) {
            if (child.getValue().actor() != null) names.add(child.getValue().actor().getName());
            collectNames(child, names);
        }
    }

    private static void collectFolders(TreeItem<ActorItem> parent, List<String> folders) {
        if (parent == null) return;
        for (TreeItem<ActorItem> child : parent.getChildren()) {
            if (child.getValue().actor() == null && !child.getValue().folder().isEmpty()) {
                folders.add(child.getValue().folder());
            }
            collectFolders(child, folders);
        }
    }

    private void updatePolling() {
        boolean active = getScene() != null;
        if (active) mapPoll.play();
        else mapPoll.stop();
    }

    private void pollMap() {
        refreshMapAdversaries(true);
        Campaign campaign = campaigns.get();
        if (campaign == null || !isVisible() || collapsed.get()) return;
        Set<String> now = actions.actorsOnMap(campaign);
        if (!now.equals(onMap)) {
            onMap = now;
            tree.refresh();
            rebuildChips();
        }
    }

    private void refreshMapAdversaries(boolean notify) {
        List<OnlinePlayPanel.MapAdversary> next = actions.mapAdversaries().stream()
                .sorted(Comparator.comparing((OnlinePlayPanel.MapAdversary item) ->
                                Objects.requireNonNullElse(item.name(), ""), String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(OnlinePlayPanel.MapAdversary::tokenId))
                .toList();
        if (mapAdversaries.equals(next)) return;
        mapAdversaries = next;
        updateMapAdversaryRows();
        if (notify) actions.mapAdversariesChanged();
    }

    private void updateMapAdversaryRows() {
        mapAdversaryCount.setText(Integer.toString(mapAdversaries.size()));
        mapAdversaryRows.getChildren().clear();
        for (OnlinePlayPanel.MapAdversary adversary : mapAdversaries) {
            Label name = new Label(Objects.requireNonNullElse(adversary.name(), "Adversary"));
            name.getStyleClass().add("party-map-adversary-name");
            name.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(name, Priority.ALWAYS);
            Label hp = new Label(adversary.dead() ? "DEFEATED"
                    : adversary.markedHp() + "/" + adversary.maxHp() + " HP");
            hp.getStyleClass().add("party-map-adversary-hp");
            HBox row = new HBox(6, name, hp);
            row.setAlignment(Pos.CENTER_LEFT);
            Button locate = new Button();
            locate.setGraphic(row);
            locate.setMaxWidth(Double.MAX_VALUE);
            locate.getStyleClass().add("party-map-adversary-row");
            locate.setAccessibleText("Locate " + name.getText());
            locate.setTooltip(new Tooltip("Select and center " + name.getText() + " on the map"));
            locate.setOnAction(e -> actions.locateToken(adversary.tokenId()));
            mapAdversaryRows.getChildren().add(locate);
        }
        boolean visible = !mapAdversaries.isEmpty();
        mapAdversarySection.setVisible(visible);
        mapAdversarySection.setManaged(visible);
    }

    // ---------------------------------------------------------------- tree

    private void rebuild() {
        Campaign campaign = campaigns.get();
        String selectedKey = Optional.ofNullable(tree.getSelectionModel().getSelectedItem())
                .map(TreeItem::getValue).map(PartyDock::key).orElse(null);
        TreeItem<ActorItem> root = new TreeItem<>(new ActorItem("", null));
        root.setExpanded(true);
        tree.setRoot(root);

        boolean show = showDisabled.get();
        List<Campaign.Actor> all = campaign == null ? List.of() : campaign.getActors();
        long disabled = all.stream().filter(Campaign.Actor::isDisabled).count();
        List<Campaign.Actor> listed = new ArrayList<>(all.stream().filter(a -> show || !a.isDisabled()).toList());
        listed.sort(Comparator.comparing(a -> Objects.requireNonNullElse(a.getName(), ""), String.CASE_INSENSITIVE_ORDER));
        count.setText(String.valueOf(listed.size()));
        count.setVisible(campaign != null && !listed.isEmpty());
        hiddenCount.setText(!show && disabled > 0 ? String.valueOf(disabled) : "");
        String query = search.getText() == null ? "" : search.getText().trim().toLowerCase(Locale.ROOT);
        shortcutActors = listed.stream().filter(actor -> query.isEmpty() || matches(campaign, actor, query)).toList();

        TreeSet<String> folders = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        TreeSet<String> foldersWithActors = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        TreeSet<String> foldersWithListed = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        if (campaign != null) {
            for (String f : campaign.getActorFolders()) addWithParents(folders, OnlinePlayPanel.normalize(f));
            for (Campaign.Actor a : all) {
                addWithParents(folders, OnlinePlayPanel.normalize(a.getFolder()));
                addWithParents(foldersWithActors, OnlinePlayPanel.normalize(a.getFolder()));
            }
            for (Campaign.Actor a : listed) addWithParents(foldersWithListed, OnlinePlayPanel.normalize(a.getFolder()));
        }
        folders.remove("");
        // A folder that only holds hidden disabled actors would look empty, so it is hidden with them.
        Set<String> hiddenFolders = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (String folder : folders) {
            if (foldersWithActors.contains(folder) && !foldersWithListed.contains(folder)) hiddenFolders.add(folder);
        }

        Map<String, TreeItem<ActorItem>> folderItems = new HashMap<>();
        folderItems.put("", root);
        for (String folder : folders) {
            if (hidden(folder, hiddenFolders)) continue;
            TreeItem<ActorItem> item = new TreeItem<>(new ActorItem(folder, null));
            item.setExpanded(!query.isEmpty() || !collapsedFolders.contains(folder));
            item.expandedProperty().addListener((obs, was, now) -> {
                if (!search.getText().isBlank()) return;
                if (now) collapsedFolders.remove(folder);
                else collapsedFolders.add(folder);
                updateHeight();
            });
            folderItems.put(folder, item);
        }
        for (String folder : folders) {
            TreeItem<ActorItem> item = folderItems.get(folder);
            if (item != null) folderItems.get(OnlinePlayPanel.parentOf(folder)).getChildren().add(item);
        }
        for (Campaign.Actor actor : listed) {
            if (!query.isEmpty() && !matches(campaign, actor, query)) continue;
            String folder = OnlinePlayPanel.normalize(actor.getFolder());
            folderItems.getOrDefault(folder, root).getChildren().add(new TreeItem<>(new ActorItem(folder, actor)));
        }
        if (!query.isEmpty()) prune(root);

        boolean nothingAtAll = all.isEmpty() && (campaign == null || campaign.getActorFolders().isEmpty());
        if (campaign == null) {
            showEmpty("No campaign selected.", null, null);
        } else if (nothingAtAll) {
            showEmpty("No actors yet.", "Add the first actor", () -> addActor(""));
        } else if (listed.isEmpty() && !all.isEmpty()) {
            showEmpty(all.size() == 1 ? "Your only actor is disabled." : "All " + all.size() + " actors are disabled.",
                    "Show disabled actors", () -> showDisabled.set(true));
        } else if (!query.isEmpty() && root.getChildren().isEmpty()) {
            showEmpty("No actors match “" + search.getText().trim() + "”.", null, null);
        } else {
            empty.setVisible(false);
        }
        if (selectedKey != null) select(root, selectedKey);
        rebuildChips();
        updateDensity();
        updateHeight();
    }

    private void showEmpty(String text, String action, Runnable handler) {
        emptyText.setText(text);
        emptyAction.setText(action == null ? "" : action);
        emptyAction.setVisible(action != null);
        emptyAction.setManaged(action != null);
        emptyActionHandler = handler == null ? () -> { } : handler;
        empty.setVisible(true);
    }

    private static boolean hidden(String folder, Set<String> hiddenFolders) {
        for (String f = folder; !f.isEmpty(); f = OnlinePlayPanel.parentOf(f)) {
            if (hiddenFolders.contains(f)) return true;
        }
        return false;
    }

    private void updateHeight() {
        double rows = density.get() == Density.ROWS
                ? tree.getRoot() == null ? 0 : rowsHeight(tree.getRoot())
                : chipRowsHeight();
        boolean none = shortcutActors.isEmpty();
        grip.setVisible(!none);
        double auto = rows + 8;
        double height = userHeight.get() > 0 ? Math.max(MIN_TREE_HEIGHT, userHeight.get()) : auto;
        tree.setPrefHeight(density.get() == Density.ROWS && !none ? height : 0);
        chipScroll.setPrefHeight(density.get() == Density.CHIPS && !none ? height : 0);
    }

    private double chipRowsHeight() {
        if (shortcutActors.isEmpty()) return 0;
        double width = getWidth() > 0 ? getWidth() - 18 : 260;
        int columns = Math.max(1, (int) ((width + 6) / (CHIP_WIDTH + 6)));
        int rows = (shortcutActors.size() + columns - 1) / columns;
        return rows * CHIP_HEIGHT + Math.max(0, rows - 1) * 6;
    }

    private void updateDensity() {
        boolean rows = density.get() == Density.ROWS;
        getStyleClass().removeAll("party-dock-chips");
        if (!rows) getStyleClass().add("party-dock-chips");
        tree.setVisible(rows && !shortcutActors.isEmpty());
        tree.setManaged(tree.isVisible());
        chipScroll.setVisible(!rows && !shortcutActors.isEmpty());
        chipScroll.setManaged(chipScroll.isVisible());
    }

    private void rebuildChips() {
        chips.getChildren().clear();
        Campaign campaign = campaigns.get();
        if (campaign == null) return;
        for (int i = 0; i < shortcutActors.size(); i++) {
            Campaign.Actor actor = shortcutActors.get(i);
            chips.getChildren().add(createChip(campaign, actor, i + 1));
        }
        updateHeight();
    }

    private Node createChip(Campaign campaign, Campaign.Actor actor, int shortcut) {
        Canvas portrait = new Canvas(CHIP_AVATAR, CHIP_AVATAR);
        drawAvatar(portrait, actor, !actor.isDisabled() && onMap.contains(actor.getId()));
        Canvas hpRing = new Canvas(CHIP_AVATAR + 10, CHIP_AVATAR + 10);
        drawHpRing(hpRing, resources.get(actor.getId()));
        StackPane avatar = new StackPane(hpRing, portrait);
        avatar.getStyleClass().add("party-chip-avatar");

        Campaign.Player owner = campaign.player(actor.getOwnerId());
        Circle ownerDot = new Circle(4);
        Color ownerColor = ownerColor(owner);
        boolean online = owner != null && hosting && onlinePlayers.contains(owner.getId());
        ownerDot.setFill(online ? ownerColor : Color.TRANSPARENT);
        ownerDot.setStroke(ownerColor);
        ownerDot.setStrokeWidth(1.5);
        StackPane.setAlignment(ownerDot, Pos.TOP_RIGHT);
        StackPane.setMargin(ownerDot, new javafx.geometry.Insets(1, 1, 0, 0));
        avatar.getChildren().add(ownerDot);

        Label name = new Label(actor.getName());
        name.getStyleClass().add("party-chip-name");
        name.setMaxWidth(CHIP_WIDTH - 8);
        name.setWrapText(true);
        VBox chip = new VBox(2, avatar, name);
        chip.setAlignment(Pos.TOP_CENTER);
        chip.getStyleClass().add("party-chip");
        chip.setMinSize(CHIP_WIDTH, CHIP_HEIGHT);
        chip.setPrefSize(CHIP_WIDTH, CHIP_HEIGHT);
        chip.setMaxSize(CHIP_WIDTH, CHIP_HEIGHT);
        chip.setOpacity(actor.isDisabled() ? 0.62 : 1);
        String ownerName = owner == null ? "Unassigned" : owner.getName();
        String folder = OnlinePlayPanel.normalize(actor.getFolder());
        ActorTokenResources values = resources.get(actor.getId());
        String stats = values == null ? "" : "\nHP: " + values.hp() + "/" + values.maxHp();
        Tooltip.install(chip, new Tooltip(shortcut <= 9 ? "Press " + shortcut + " to locate or place"
                + stats + "\nOwner: " + ownerName + (folder.isEmpty() ? "" : "\nFolder: " + folder)
                : ownerName + stats));
        chip.setAccessibleText(actor.getName() + ", " + ownerName + ", shortcut " + shortcut);
        chip.setOnContextMenuRequested(event -> {
            actorMenu(actor).show(chip, event.getScreenX(), event.getScreenY());
            event.consume();
        });
        chip.setOnMouseClicked(event -> {
            if (event.getButton() != MouseButton.PRIMARY) return;
            actions.selectActorToken(campaign, actor);
            if (event.getClickCount() == 2) actions.openSheet(campaign, actor);
            event.consume();
        });
        chip.setOnDragDetected(event -> {
            ClipboardContent content = new ClipboardContent();
            content.put(OnlinePlayPanel.ACTOR, actor.getId());
            Dragboard board = chip.startDragAndDrop(TransferMode.COPY_OR_MOVE);
            board.setContent(content);
            SnapshotParameters params = new SnapshotParameters();
            params.setFill(Color.TRANSPARENT);
            board.setDragView(portrait.snapshot(params, null), CHIP_AVATAR / 2, CHIP_AVATAR / 2);
            event.consume();
        });
        return chip;
    }

    private void drawHpRing(Canvas canvas, ActorTokenResources values) {
        GraphicsContext gc = canvas.getGraphicsContext2D();
        double size = canvas.getWidth();
        double inset = 2;
        double diameter = size - inset * 2;
        gc.clearRect(0, 0, size, size);
        gc.setLineWidth(3);
        gc.setStroke(Color.web("#454a52"));
        gc.strokeOval(inset, inset, diameter, diameter);
        if (values != null && values.maxHp() > 0) {
            double remaining = Math.max(0, values.maxHp() - values.hp());
            gc.setStroke(Color.web("#67c587"));
            gc.strokeArc(inset, inset, diameter, diameter, 90, -360 * remaining / values.maxHp(), ArcType.OPEN);
        }
    }

    private static double rowsHeight(TreeItem<ActorItem> parent) {
        double height = 0;
        for (TreeItem<ActorItem> child : parent.getChildren()) {
            height += child.getValue().actor() != null ? ACTOR_ROW : FOLDER_ROW;
            if (child.isExpanded()) height += rowsHeight(child);
        }
        return height;
    }

    private static boolean matches(Campaign campaign, Campaign.Actor actor, String query) {
        if (actor.getName() != null && actor.getName().toLowerCase(Locale.ROOT).contains(query)) return true;
        Campaign.Player owner = campaign.player(actor.getOwnerId());
        return owner != null && owner.getName().toLowerCase(Locale.ROOT).contains(query);
    }

    private static boolean prune(TreeItem<ActorItem> item) {
        item.getChildren().removeIf(child -> child.getValue().actor() == null && !prune(child));
        return !item.getChildren().isEmpty();
    }

    private Optional<TreeItem<ActorItem>> select(TreeItem<ActorItem> item, String key) {
        for (TreeItem<ActorItem> child : item.getChildren()) {
            if (key.equals(key(child.getValue()))) {
                tree.getSelectionModel().select(child);
                return Optional.of(child);
            }
            Optional<TreeItem<ActorItem>> found = select(child, key);
            if (found.isPresent()) return found;
        }
        return Optional.empty();
    }

    private static String key(ActorItem item) {
        return item.actor() != null ? "a:" + item.actor().getId() : "f:" + item.folder();
    }

    private static void addWithParents(Set<String> folders, String folder) {
        while (!folder.isEmpty()) {
            folders.add(folder);
            folder = OnlinePlayPanel.parentOf(folder);
        }
    }

    // ---------------------------------------------------------------- menus and actions

    private void showMoreMenu() {
        ToggleGroup densityGroup = new ToggleGroup();
        RadioMenuItem rows = new RadioMenuItem("Rows");
        RadioMenuItem chips = new RadioMenuItem("Chips");
        rows.setToggleGroup(densityGroup);
        chips.setToggleGroup(densityGroup);
        rows.setSelected(density.get() == Density.ROWS);
        chips.setSelected(density.get() == Density.CHIPS);
        rows.setOnAction(e -> density.set(Density.ROWS));
        chips.setOnAction(e -> density.set(Density.CHIPS));
        Menu densityMenu = new Menu("Density");
        densityMenu.getItems().addAll(rows, chips);
        ContextMenu menu = menu(
                OnlinePlayPanel.item("New testing character…", MaterialDesignP.PLUS, () -> addActor("", true)),
                OnlinePlayPanel.item("New folder…", MaterialDesignF.FOLDER_PLUS_OUTLINE, () -> addFolder("")),
                new SeparatorMenuItem(), densityMenu);
        menu.show(more, Side.BOTTOM, 0, 0);
    }

    private static Color ownerColor(Campaign.Player owner) {
        if (owner != null && owner.getColor() != null) {
            try {
                return Color.web(owner.getColor());
            } catch (IllegalArgumentException ignored) {
                // Keep a neutral owner indicator for malformed colours.
            }
        }
        return Color.web("#6b7280");
    }

    private void drawAvatar(Canvas canvas, Campaign.Actor actor, boolean placed) {
        Campaign current = campaigns.get();
        GraphicsContext gc = canvas.getGraphicsContext2D();
        double size = canvas.getWidth();
        gc.clearRect(0, 0, size, size);
        DmProject.TokenDefinition definition = DmProject.TokenDefinition.builder()
                .id("actor:" + actor.getId()).name(actor.getName()).build();
        if (actor.getArtwork() != null && current != null) {
            definition.setImage(controller.store().artworkPath(current.getId(), actor.getArtwork()).toUri().toString());
        }
        if (actor.getTokenArtwork() != null) {
            definition.setBorder(false);
            definition.setColor(actor.getTokenArtwork().getColor());
        }
        try {
            TokenArt.draw(gc, definition, size / 2, size / 2, size - 8);
        } catch (RuntimeException ex) {
            definition.setImage(null);
            TokenArt.draw(gc, definition, size / 2, size / 2, size - 8);
        }
        gc.setLineWidth(2);
        gc.setStroke(placed ? RING : RING_IDLE);
        gc.setLineDashes(placed ? new double[0] : new double[]{3.5, 2.5});
        gc.strokeOval(2, 2, size - 4, size - 4);
        gc.setLineDashes(new double[0]);
        if (placed) {
            gc.setFill(RING);
            gc.fillOval(size - 12, size - 12, 10, 10);
            gc.setStroke(SURFACE);
            gc.setLineWidth(1.5);
            gc.strokeOval(size - 12, size - 12, 10, 10);
        }
    }

    private ContextMenu actorMenu(Campaign.Actor actor) {
        Campaign current = campaigns.get();
        Menu owner = new Menu("Owner");
        owner.setGraphic(Icons.icon(MaterialDesignA.ACCOUNT_CIRCLE_OUTLINE));
        ToggleGroup group = new ToggleGroup();
        RadioMenuItem none = new RadioMenuItem("Unassigned");
        none.setToggleGroup(group);
        none.setSelected(actor.getOwnerId() == null || current.player(actor.getOwnerId()) == null);
        none.setOnAction(e -> setOwner(actor, null));
        owner.getItems().add(none);
        if (!current.getPlayers().isEmpty()) owner.getItems().add(new SeparatorMenuItem());
        for (Campaign.Player player : current.getPlayers()) {
            RadioMenuItem choice = new RadioMenuItem(player.getName());
            choice.setToggleGroup(group);
            choice.setSelected(player.getId().equals(actor.getOwnerId()));
            choice.setOnAction(e -> setOwner(actor, player.getId()));
            owner.getItems().add(choice);
        }
        MenuItem removeArt = OnlinePlayPanel.item("Remove artwork", MaterialDesignI.IMAGE_OFF_OUTLINE, () -> {
            actor.setArtwork(null);
            persist();
        });
        removeArt.setDisable(actor.getArtwork() == null);
        return menu(OnlinePlayPanel.item("Place at view centre", MaterialDesignM.MAP_MARKER_RADIUS_OUTLINE,
                        () -> actions.placeActor(current, actor)),
                OnlinePlayPanel.item("Open character sheet", MaterialDesignB.BOOK_OPEN_VARIANT,
                        () -> actions.openSheet(current, actor)),
                OnlinePlayPanel.item(actor.isDisabled() ? "Enable actor" : "Disable actor",
                        MaterialDesignA.ACCOUNT_CIRCLE_OUTLINE, () -> {
                    actor.setDisabled(!actor.isDisabled());
                    try {
                        controller.campaignEdited(current);
                    } catch (IOException ex) {
                        actor.setDisabled(!actor.isDisabled());
                        Dialogs.error(window(), "Could not save the campaign", ex.getMessage());
                    }
                    changed.run();
                }),
                owner,
                new SeparatorMenuItem(),
                OnlinePlayPanel.item("Change artwork…", MaterialDesignI.IMAGE_PLUS, () -> chooseArtwork(actor)),
                removeArt,
                new SeparatorMenuItem(),
                OnlinePlayPanel.item("Rename…", MaterialDesignR.RENAME_BOX, () -> renameActor(actor)),
                OnlinePlayPanel.item("Remove…", MaterialDesignD.DELETE_OUTLINE, () -> removeActor(actor)));
    }

    private ContextMenu folderMenu(String folder) {
        return menu(OnlinePlayPanel.item("New actor here…", MaterialDesignP.PLUS, () -> addActor(folder)),
                OnlinePlayPanel.item("New testing character here…", MaterialDesignP.PLUS, () -> addActor(folder, true)),
                OnlinePlayPanel.item("New folder…", MaterialDesignF.FOLDER_PLUS_OUTLINE, () -> addFolder(folder)),
                new SeparatorMenuItem(),
                OnlinePlayPanel.item("Rename…", MaterialDesignR.RENAME_BOX, () -> renameFolder(folder)),
                OnlinePlayPanel.item("Delete folder…", MaterialDesignD.DELETE_OUTLINE, () -> deleteFolder(folder)));
    }

    private static Function<String, String> required(String what) {
        return name -> name == null || name.isBlank() ? "Enter " + what + "." : null;
    }

    private void addActor(String folder) {
        addActor(folder, false);
    }

    private void addActor(String folder, boolean testing) {
        Campaign current = campaigns.get();
        if (current == null) return;
        Dialogs.askText(window(), testing ? "New testing character" : "New actor",
                testing ? "Testing only: unrestricted character, never a normal actor"
                        : folder.isEmpty() ? "Add an actor" : "Add an actor to " + folder,
                MaterialDesignP.PLUS, "Add actor", "", required("a name")).ifPresent(name -> {
            Campaign.Actor actor = Campaign.Actor.builder().name(name).testingCharacter(testing)
                    .folder(folder.isEmpty() ? null : folder).build();
            current.getActors().add(actor);
            if (!folder.isEmpty()) collapsedFolders.remove(folder);
            persist();
            select(tree.getRoot(), "a:" + actor.getId()).ifPresent(item -> tree.scrollTo(tree.getRow(item)));
        });
    }

    private void renameActor(Campaign.Actor actor) {
        Campaign current = campaigns.get();
        Dialogs.askText(window(), "Rename actor", "Rename " + actor.getName(), MaterialDesignR.RENAME_BOX,
                "Rename", actor.getName(), required("a name")).ifPresent(name -> {
            try {
                controller.renameActor(current, actor, name);
            } catch (IOException | IllegalArgumentException ex) {
                Dialogs.error(window(), "Could not rename the actor", ex.getMessage());
            }
            changed.run();
        });
    }

    private void removeActor(Campaign.Actor actor) {
        if (!Dialogs.confirmDanger(window(), "Remove actor", "Remove " + actor.getName() + "?",
                "Tokens of this actor stay on maps but show as an unknown actor.", "Remove")) {
            return;
        }
        campaigns.get().getActors().remove(actor);
        persist();
    }

    private void setOwner(Campaign.Actor actor, String playerId) {
        actor.setOwnerId(playerId);
        persist();
    }

    private void chooseArtwork(Campaign.Actor actor) {
        Campaign current = campaigns.get();
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Artwork for " + actor.getName());
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Images", "*.png", "*.jpg", "*.jpeg", "*.gif"));
        java.io.File file = chooser.showOpenDialog(window());
        if (file == null) return;
        try {
            actor.setArtwork(controller.store().storeArtwork(current.getId(), Files.readAllBytes(file.toPath())));
            persist();
        } catch (IOException | RuntimeException ex) {
            Dialogs.error(window(), "Could not use this image", ex.getMessage());
        }
    }

    private Function<String, String> folderNameProblem(String parent, String except) {
        return name -> {
            if (name == null || name.isBlank()) return "Enter a folder name.";
            if (name.contains("/") || name.contains("\\")) return "Folder names cannot contain slashes.";
            String path = OnlinePlayPanel.join(parent, name.trim());
            return !path.equalsIgnoreCase(except) && folderExists(path) ? "This folder already exists." : null;
        };
    }

    private boolean folderExists(String path) {
        Campaign current = campaigns.get();
        return current.getActorFolders().stream().anyMatch(f -> OnlinePlayPanel.normalize(f).equalsIgnoreCase(path))
                || current.getActors().stream().anyMatch(a -> {
                    String f = OnlinePlayPanel.normalize(a.getFolder());
                    return f.equalsIgnoreCase(path)
                            || f.toLowerCase(Locale.ROOT).startsWith(path.toLowerCase(Locale.ROOT) + "/");
                });
    }

    private void addFolder(String parent) {
        Campaign current = campaigns.get();
        if (current == null) return;
        Dialogs.askText(window(), "New folder", parent.isEmpty() ? "Create a folder" : "Create a folder in " + parent,
                MaterialDesignF.FOLDER_PLUS_OUTLINE, "Create", "", folderNameProblem(parent, null)).ifPresent(name -> {
            current.getActorFolders().add(OnlinePlayPanel.join(parent, name));
            if (!parent.isEmpty()) collapsedFolders.remove(parent);
            persist();
        });
    }

    private void renameFolder(String folder) {
        String parent = OnlinePlayPanel.parentOf(folder);
        String name = new ActorItem(folder, null).name();
        Dialogs.askText(window(), "Rename folder", "Rename " + name, MaterialDesignR.RENAME_BOX, "Rename", name,
                folderNameProblem(parent, folder)).ifPresent(newName -> {
            moveFolder(folder, OnlinePlayPanel.join(parent, newName));
            persist();
        });
    }

    private void deleteFolder(String folder) {
        Campaign current = campaigns.get();
        String parent = OnlinePlayPanel.parentOf(folder);
        if (!Dialogs.confirmDanger(window(), "Delete folder", "Delete folder " + new ActorItem(folder, null).name() + "?",
                "Its actors and sub-folders move to " + (parent.isEmpty() ? "the top level" : parent) + ".", "Delete")) {
            return;
        }
        String prefix = folder + "/";
        current.getActorFolders().removeIf(f -> OnlinePlayPanel.normalize(f).equals(folder));
        for (int i = 0; i < current.getActorFolders().size(); i++) {
            String f = OnlinePlayPanel.normalize(current.getActorFolders().get(i));
            if (f.startsWith(prefix)) {
                current.getActorFolders().set(i, OnlinePlayPanel.join(parent, f.substring(prefix.length())));
            }
        }
        for (Campaign.Actor actor : current.getActors()) {
            String f = OnlinePlayPanel.normalize(actor.getFolder());
            if (f.equals(folder)) actor.setFolder(parent.isEmpty() ? null : parent);
            else if (f.startsWith(prefix)) actor.setFolder(OnlinePlayPanel.join(parent, f.substring(prefix.length())));
        }
        persist();
    }

    /** Moves (renames) a folder with its sub-folders and actors. */
    private void moveFolder(String from, String to) {
        Campaign current = campaigns.get();
        if (from.equals(to)) return;
        String prefix = from + "/";
        List<String> folders = new ArrayList<>();
        for (String f : current.getActorFolders()) {
            String n = OnlinePlayPanel.normalize(f);
            folders.add(n.equals(from) ? to : n.startsWith(prefix) ? to + "/" + n.substring(prefix.length()) : n);
        }
        if (folders.stream().noneMatch(to::equals)) folders.add(to);
        current.setActorFolders(new ArrayList<>(new LinkedHashSet<>(folders)));
        for (Campaign.Actor actor : current.getActors()) {
            String f = OnlinePlayPanel.normalize(actor.getFolder());
            if (f.equals(from)) actor.setFolder(to);
            else if (f.startsWith(prefix)) actor.setFolder(to + "/" + f.substring(prefix.length()));
        }
        if (collapsedFolders.remove(from)) collapsedFolders.add(to);
    }

    private void moveActor(Campaign.Actor actor, String folder) {
        if (OnlinePlayPanel.normalize(actor.getFolder()).equals(folder)) return;
        actor.setFolder(folder.isEmpty() ? null : folder);
        if (!folder.isEmpty()) collapsedFolders.remove(folder);
        persist();
    }

    private void persist() {
        Campaign current = campaigns.get();
        if (current == null) return;
        try {
            controller.campaignEdited(current);
        } catch (IOException ex) {
            Dialogs.error(window(), "Could not save the campaign", ex.getMessage());
        }
        changed.run();
    }

    private Window window() {
        return getScene() == null ? null : getScene().getWindow();
    }

    private static ContextMenu menu(MenuItem... items) {
        return new ContextMenu(items);
    }

    private static Button headerButton(Button button) {
        button.getStyleClass().add("party-header-button");
        return button;
    }

    private static ToggleButton headerToggle(ToggleButton button) {
        button.getStyleClass().add("party-header-button");
        return button;
    }

    // ---------------------------------------------------------------- row widgets

    /** Value bar with a centred {@code value/max} label, drawn like the HP and Stress bars on map tokens. */
    private static final class StatPill extends StackPane {
        private final Region fill = new Region();
        private final Label text = new Label();
        private final Tooltip tooltip = Icons.tooltip("");
        private final String name;

        StatPill(String colorClass, String name) {
            this.name = name;
            getStyleClass().addAll("party-pill", colorClass);
            fill.getStyleClass().add("party-pill-fill");
            text.getStyleClass().add("party-pill-text");
            setMinSize(PILL_WIDTH, 14);
            setPrefSize(PILL_WIDTH, 14);
            setMaxSize(PILL_WIDTH, 14);
            StackPane.setAlignment(fill, Pos.CENTER_LEFT);
            getChildren().addAll(fill, text);
            Tooltip.install(this, tooltip);
        }

        void set(int value, int max) {
            double width = max <= 0 ? 0 : PILL_WIDTH * Math.min(1, Math.max(0, (double) value / max));
            fill.setMinWidth(width);
            fill.setPrefWidth(width);
            fill.setMaxWidth(width);
            text.setText(value + "/" + max);
            tooltip.setText(name + ": " + value + " of " + max);
        }
    }

    /** Small icon with a number, used for armor and hope. */
    private static final class Counter extends HBox {
        private final Label value = new Label();
        private final Tooltip tooltip = Icons.tooltip("");
        private final String name;

        Counter(org.kordamp.ikonli.Ikon ikon, String name, String styleClass) {
            super(2);
            this.name = name;
            getStyleClass().addAll("party-counter", styleClass);
            setAlignment(Pos.CENTER_LEFT);
            getChildren().addAll(Icons.icon(ikon, 12, "party-counter-icon"), value);
            Tooltip.install(this, tooltip);
        }

        void set(int number) {
            value.setText(String.valueOf(number));
            tooltip.setText(name + ": " + number);
        }
    }

    // ---------------------------------------------------------------- actor tree cell

    private final class ActorCell extends TreeCell<ActorItem> {
        private final Canvas avatar = new Canvas(AVATAR, AVATAR);
        private final Label name = new Label();
        private final Label disabledTag = tag("DISABLED");
        private final Label testingTag = tag("TESTING");
        private final Circle ownerDot = new Circle(4);
        private final Label ownerName = new Label();
        private final HBox ownerChip = new HBox(4, ownerDot, ownerName);
        private final HBox line1 = new HBox(6, name, disabledTag, testingTag, ownerChip);
        private final HBox line2 = new HBox(5);
        private final VBox text = new VBox(3, line1, line2);
        private final HBox row = new HBox(8, avatar, text);
        private final StatPill hp = new StatPill("party-pill-hp", "HP marked");
        private final StatPill stress = new StatPill("party-pill-stress", "Stress marked");
        private final Counter armor = new Counter(MaterialDesignS.SHIELD_OUTLINE, "Armor slots left", "party-armor");
        private final Counter hope = new Counter(MaterialDesignD.DIAMOND_OUTLINE, "Hope", "party-hope");
        private final Label note = new Label();
        private final HBox hoverActions;
        private final StackPane root;
        private final BooleanProperty actorRow = new SimpleBooleanProperty();
        private final DoubleProperty indent = new SimpleDoubleProperty();

        ActorCell() {
            getStyleClass().add("party-cell");
            name.getStyleClass().add("party-name");
            name.setMinWidth(0);
            name.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(name, Priority.ALWAYS);
            ownerName.getStyleClass().add("party-owner");
            ownerName.setMaxWidth(84);
            ownerChip.setAlignment(Pos.CENTER_LEFT);
            ownerChip.setMinWidth(Region.USE_PREF_SIZE);
            line1.setAlignment(Pos.CENTER_LEFT);
            line2.setAlignment(Pos.CENTER_LEFT);
            note.getStyleClass().add("party-note");
            text.setMinWidth(0);
            HBox.setHgrow(text, Priority.ALWAYS);
            row.setAlignment(Pos.CENTER_LEFT);

            Button place = Icons.button(MaterialDesignM.MAP_MARKER_RADIUS_OUTLINE, "Locate or place actor", () -> {
                if (getItem() != null && getItem().actor() != null) {
                    actions.locateOrPlaceActor(campaigns.get(), getItem().actor());
                }
            });
            Button sheet = Icons.button(MaterialDesignB.BOOK_OPEN_VARIANT, "Open character sheet", () -> {
                if (getItem() != null && getItem().actor() != null) {
                    actions.openSheet(campaigns.get(), getItem().actor());
                }
            });
            place.getStyleClass().addAll("party-row-button", "party-row-place");
            sheet.getStyleClass().add("party-row-button");
            hoverActions = new HBox(2, place, sheet);
            hoverActions.setAlignment(Pos.CENTER_RIGHT);
            hoverActions.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
            hoverActions.visibleProperty().bind(hoverProperty().and(actorRow));
            root = new StackPane(row, hoverActions);
            StackPane.setAlignment(hoverActions, Pos.TOP_RIGHT);
            root.setMinWidth(0);
            root.prefWidthProperty().bind(widthProperty().subtract(indent));
            root.maxWidthProperty().bind(root.prefWidthProperty());

            setOnDragDetected(e -> {
                ActorItem item = getItem();
                if (item == null || campaigns.get() == null) return;
                ClipboardContent content = new ClipboardContent();
                Dragboard board;
                if (item.actor() != null) {
                    board = startDragAndDrop(TransferMode.COPY_OR_MOVE);
                    content.put(OnlinePlayPanel.ACTOR, item.actor().getId());
                    SnapshotParameters params = new SnapshotParameters();
                    params.setFill(Color.TRANSPARENT);
                    board.setDragView(avatar.snapshot(params, null), AVATAR / 2, AVATAR / 2);
                } else {
                    board = startDragAndDrop(TransferMode.MOVE);
                    content.put(ACTOR_FOLDER, item.folder());
                }
                board.setContent(content);
                e.consume();
            });
            setOnDragOver(e -> {
                if (acceptsDrop(e.getDragboard())) e.acceptTransferModes(TransferMode.MOVE);
                e.consume();
            });
            setOnDragEntered(e -> pseudoClassStateChanged(DROP_TARGET,
                    getItem() != null && acceptsDrop(e.getDragboard())));
            setOnDragExited(e -> pseudoClassStateChanged(DROP_TARGET, false));
            setOnDragDropped(e -> {
                boolean done = false;
                if (acceptsDrop(e.getDragboard())) {
                    Campaign current = campaigns.get();
                    String target = targetFolder();
                    Dragboard board = e.getDragboard();
                    if (board.hasContent(OnlinePlayPanel.ACTOR)) {
                        Campaign.Actor actor = current.actor((String) board.getContent(OnlinePlayPanel.ACTOR));
                        if (actor != null) {
                            moveActor(actor, target);
                            done = true;
                        }
                    } else if (board.hasContent(ACTOR_FOLDER)) {
                        String folder = (String) board.getContent(ACTOR_FOLDER);
                        moveFolder(folder, OnlinePlayPanel.join(target, new ActorItem(folder, null).name()));
                        if (!target.isEmpty()) collapsedFolders.remove(target);
                        persist();
                        done = true;
                    }
                }
                e.setDropCompleted(done);
                e.consume();
            });
            setOnMouseClicked(e -> {
                if (e.getButton() != MouseButton.PRIMARY || getItem() == null || getItem().actor() == null) return;
                Campaign campaign = campaigns.get();
                if (campaign != null) actions.selectActorToken(campaign, getItem().actor());
                if (e.getClickCount() == 2) {
                    actions.openSheet(campaign, getItem().actor());
                    e.consume();
                }
            });
        }

        private Label tag(String text) {
            Label label = new Label(text);
            label.getStyleClass().add("party-tag");
            label.managedProperty().bind(label.visibleProperty());
            return label;
        }

        @Override protected double computePrefHeight(double width) {
            ActorItem item = getItem();
            if (isEmpty() || item == null) return super.computePrefHeight(width);
            return item.actor() != null ? ACTOR_ROW : FOLDER_ROW;
        }

        /** Folder a drop on this cell lands in: the folder itself, or the root for actors and empty cells. */
        private String targetFolder() {
            ActorItem item = getItem();
            return item == null ? "" : item.folder();
        }

        private boolean acceptsDrop(Dragboard board) {
            Campaign current = campaigns.get();
            if (current == null) return false;
            String target = targetFolder();
            if (board.hasContent(OnlinePlayPanel.ACTOR)) {
                Campaign.Actor actor = current.actor((String) board.getContent(OnlinePlayPanel.ACTOR));
                return actor != null && !OnlinePlayPanel.normalize(actor.getFolder()).equals(target);
            }
            if (board.hasContent(ACTOR_FOLDER)) {
                String folder = (String) board.getContent(ACTOR_FOLDER);
                String moved = OnlinePlayPanel.join(target, new ActorItem(folder, null).name());
                return !folder.equals(target) && !target.startsWith(folder + "/")
                        && !OnlinePlayPanel.parentOf(folder).equals(target) && !folderExists(moved);
            }
            return false;
        }

        @Override protected void updateItem(ActorItem item, boolean empty) {
            super.updateItem(item, empty);
            pseudoClassStateChanged(DROP_TARGET, false);
            actorRow.set(false);
            if (empty || item == null) {
                setText(null);
                setGraphic(null);
                setContextMenu(null);
                return;
            }
            if (item.actor() == null) {
                setText(item.name());
                setGraphic(Icons.icon(getTreeItem() != null && getTreeItem().isExpanded()
                        ? MaterialDesignF.FOLDER_OPEN_OUTLINE : MaterialDesignF.FOLDER_OUTLINE));
                setContextMenu(folderMenu(item.folder()));
                return;
            }
            Campaign current = campaigns.get();
            Campaign.Actor actor = item.actor();
            setText(null);
            actorRow.set(true);
            int level = getTreeView() == null || getTreeItem() == null ? 1 : getTreeView().getTreeItemLevel(getTreeItem());
            indent.set(Math.max(0, level - 1) * 10 + 36);

            name.setText(actor.getName());
            int shortcut = shortcutActors.indexOf(actor) + 1;
            Tooltip.install(avatar, new Tooltip(shortcut > 0 && shortcut <= 9
                    ? actor.getName() + " · Press " + shortcut + " to locate or place"
                    : actor.getName()));
            disabledTag.setVisible(actor.isDisabled());
            testingTag.setVisible(actor.isTestingCharacter());
            Campaign.Player owner = current == null ? null : current.player(actor.getOwnerId());
            ownerName.setText(owner == null ? "Unassigned" : owner.getName());
            ownerChip.getStyleClass().remove("unassigned");
            if (owner == null) ownerChip.getStyleClass().add("unassigned");
            styleOwnerDot(owner);

            boolean placed = !actor.isDisabled() && onMap.contains(actor.getId());
            drawAvatar(actor, placed);
            Tooltip.install(avatar, null);
            row.setOpacity(actor.isDisabled() ? 0.62 : 1);
            fillStats(current, actor, owner);
            setGraphic(root);
            setContextMenu(actorMenu(actor));
        }

        private void styleOwnerDot(Campaign.Player owner) {
            Color color = ownerColor(owner);
            boolean online = owner != null && hosting && onlinePlayers.contains(owner.getId());
            ownerDot.setFill(online ? color : Color.TRANSPARENT);
            ownerDot.setStroke(color);
            ownerDot.setStrokeWidth(1.5);
        }

        private void fillStats(Campaign current, Campaign.Actor actor, Campaign.Player owner) {
            ActorTokenResources values = actor.isDisabled() ? null : resources.get(actor.getId());
            if (values != null) {
                hp.set(values.hp(), values.maxHp());
                stress.set(values.stress(), values.maxStress());
                List<Node> nodes = new ArrayList<>(List.of(hp, stress));
                if (values.armor() != null) {
                    armor.set(values.armor());
                    nodes.add(armor);
                }
                if (values.hope() != null) {
                    hope.set(values.hope());
                    nodes.add(hope);
                }
                line2.getChildren().setAll(nodes);
                return;
            }
            if (actor.isDisabled()) {
                note.setText("Right-click to enable");
            } else if (current != null && !"daggerheart".equalsIgnoreCase(current.getSystem())) {
                note.setText("");
            } else if (owner == null && !actor.isTestingCharacter()) {
                note.setText("Assign an owner to track resources");
            } else {
                note.setText("No character sheet yet");
            }
            line2.getChildren().setAll(note.getText().isEmpty() ? List.of() : List.of(note));
        }

        private void drawAvatar(Campaign.Actor actor, boolean placed) {
            PartyDock.this.drawAvatar(avatar, actor, placed);
        }
    }
}
