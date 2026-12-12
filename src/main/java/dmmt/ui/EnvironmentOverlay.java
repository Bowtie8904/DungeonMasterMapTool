package dmmt.ui;

import dmmt.fx.Icons;
import dmmt.model.DmProject;
import dmmt.service.TokenLibraryService;
import javafx.beans.value.ObservableDoubleValue;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Popup;
import javafx.stage.Window;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignO;
import org.kordamp.ikonli.materialdesign2.MaterialDesignS;
import org.kordamp.ikonli.materialdesign2.MaterialDesignT;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * The DM-only environment of the shown map while a campaign is hosted: a pill next to the level switcher (same frame)
 * with the name and Difficulty, a button that shows the compact statblock below it, and a button that picks another
 * environment from the Encounter library.
 */
public final class EnvironmentOverlay extends VBox {
    /** The app side of the overlay. */
    public interface Host {
        /** The Environments of the Encounter library. */
        List<DmProject.TokenDefinition> environments();

        /** Makes {@code environmentId} the shown map's environment; null clears it. */
        void choose(String environmentId);

        /** Opens the full statblock of {@code environment} in its own window. */
        void openFull(DmProject.TokenDefinition environment);

        /** What the compact statblock's buttons do for {@code environment}. */
        EnvironmentStatblock.Actions actions(DmProject.TokenDefinition environment);
    }

    private static final String NONE = "No environment";

    private final Host host;
    private final HBox pill = new HBox(6);
    private final Label name = new Label(NONE);
    private final Label difficulty = new Label();
    private final ToggleButton statblockToggle = new ToggleButton();
    private final Button change;
    private final VBox panel = new VBox();
    private final VBox content = new VBox(9);
    private final ScrollPane scroll = new ScrollPane(content);
    private DmProject.TokenDefinition shown;

    public EnvironmentOverlay(Host host) {
        super(6);
        this.host = host;
        setId("environmentOverlay");
        setPickOnBounds(false);
        setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        setAlignment(Pos.TOP_LEFT);
        managedProperty().bind(visibleProperty());

        FontIcon icon = Icons.icon(MaterialDesignT.TERRAIN);
        icon.getStyleClass().add("level-switcher-icon");
        name.getStyleClass().add("environment-name");
        name.setMinWidth(0);
        name.setMaxWidth(220);
        difficulty.getStyleClass().add("level-position");
        difficulty.managedProperty().bind(difficulty.visibleProperty());
        // The pill's icon, name and Difficulty are one toggle that opens the statblock; the swap button sits beside it.
        HBox face = new HBox(6, icon, name, difficulty);
        face.setAlignment(Pos.CENTER_LEFT);
        statblockToggle.setGraphic(face);
        statblockToggle.getStyleClass().add("environment-pill-toggle");
        Icons.tooltip(statblockToggle, "Show or hide the environment's statblock");
        statblockToggle.selectedProperty().addListener((obs, was, open) -> showPanel(open));
        statblockToggle.setOnAction(event -> {
            if (shown != null && shown.getEnvironment() != null) return;
            // Without an environment there is no statblock: the face picks one instead.
            statblockToggle.setSelected(false);
            showPicker();
        });
        change = Icons.button(MaterialDesignS.SWAP_HORIZONTAL, "Change the map's environment", this::showPicker);
        pill.getChildren().addAll(statblockToggle, change);
        pill.setAlignment(Pos.CENTER_LEFT);
        pill.getStyleClass().addAll("level-switcher", "environment-switcher");
        pill.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);

        Label title = StatblockParts.caption("Environment");
        title.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(title, Priority.ALWAYS);
        Button full = Icons.button(MaterialDesignO.OPEN_IN_NEW, "Open the full statblock", () -> {
            if (shown != null) host.openFull(shown);
        });
        Button close = Icons.button(MaterialDesignC.CLOSE, "Close the statblock",
                () -> statblockToggle.setSelected(false));
        HBox header = new HBox(2, title, full, close);
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("environment-panel-header");
        content.getStyleClass().addAll("adversary-content", "environment-panel-content");
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.getStyleClass().add("environment-panel-scroll");
        scroll.setMinHeight(0);
        scroll.prefViewportHeightProperty().bind(content.heightProperty());
        VBox.setVgrow(scroll, Priority.ALWAYS);
        panel.getChildren().addAll(header, scroll);
        panel.getStyleClass().add("environment-panel");
        panel.setPrefWidth(380);
        panel.setMinWidth(380);
        panel.setMaxWidth(380);
        panel.setVisible(false);
        panel.managedProperty().bind(panel.visibleProperty());
        getChildren().addAll(pill, panel);
        setVisible(false);
    }

    /** Caps the statblock panel's height, for example to the map area below the pill. */
    public void bindMaxPanelHeight(ObservableDoubleValue height) {
        panel.maxHeightProperty().bind(height);
    }

    /** The overlay's buttons for the control API and the visibility settings. */
    public Map<String, Node> controls() {
        return Map.of("encounter.mapEnvironment.statblock", statblockToggle, "encounter.mapEnvironment.change", change);
    }

    /**
     * Shows {@code environment} (null when the map has none) while a campaign is hosted and the overlay is not hidden.
     * An open statblock is rebuilt, so token counts and library edits show at once.
     */
    public void show(DmProject.TokenDefinition environment, boolean visible) {
        setVisible(visible);
        shown = visible ? environment : null;
        boolean any = shown != null && shown.getEnvironment() != null;
        name.setText(any ? TokenLibraryService.adversaryName(shown) : NONE);
        name.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("empty"), !any);
        difficulty.setText(any ? "DC " + shown.getEnvironment().getDifficulty() : "");
        difficulty.setVisible(any);
        if (!any) statblockToggle.setSelected(false);
        if (statblockToggle.isSelected()) rebuild();
    }

    private void showPanel(boolean open) {
        panel.setVisible(open && shown != null);
        if (open) rebuild();
    }

    private void rebuild() {
        if (shown == null || shown.getEnvironment() == null) return;
        double position = scroll.getVvalue();
        content.getChildren().clear();
        EnvironmentStatblock.compact(content, shown.getEnvironment(), TokenLibraryService.adversaryName(shown),
                host.actions(shown), this::window);
        scroll.setVvalue(position);
    }

    private Window window() {
        return getScene() == null ? null : getScene().getWindow();
    }

    /** A searchable list of the library's environments, with "None" first, below the pill. */
    private void showPicker() {
        Popup popup = new Popup();
        popup.setAutoHide(true);
        popup.setHideOnEscape(true);
        TextField search = new TextField();
        search.setPromptText("Search environments");
        ListView<DmProject.TokenDefinition> list = new ListView<>();
        list.getStyleClass().add("environment-picker-list");
        list.setPrefHeight(260);
        list.setPrefWidth(280);
        DmProject.TokenDefinition none = DmProject.TokenDefinition.builder().id("").name("None").build();
        List<DmProject.TokenDefinition> all = host.environments().stream()
                .sorted(Comparator.comparing(TokenLibraryService::adversaryName, String.CASE_INSENSITIVE_ORDER)).toList();
        Runnable filter = () -> {
            String query = search.getText() == null ? "" : search.getText().trim().toLowerCase(Locale.ROOT);
            list.getItems().setAll(none);
            all.stream().filter(e -> query.isEmpty()
                    || TokenLibraryService.adversaryName(e).toLowerCase(Locale.ROOT).contains(query)).forEach(list.getItems()::add);
            list.getSelectionModel().select(list.getItems().size() > 1 && !query.isEmpty() ? 1 : 0);
        };
        list.setCellFactory(view -> new ListCell<>() {
            @Override
            protected void updateItem(DmProject.TokenDefinition item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    return;
                }
                if (item.getEnvironment() == null) {
                    setText("None");
                    return;
                }
                var environment = item.getEnvironment();
                setText(TokenLibraryService.adversaryName(item) + "  ·  Tier " + environment.getTier()
                        + (environment.getCategory() == null ? "" : " · " + environment.getCategory())
                        + " · DC " + environment.getDifficulty()
                        + (shown != null && Objects.equals(shown.getId(), item.getId()) ? "  (current)" : ""));
            }
        });
        Runnable pick = () -> {
            DmProject.TokenDefinition chosen = list.getSelectionModel().getSelectedItem();
            if (chosen == null) return;
            popup.hide();
            host.choose(chosen.getEnvironment() == null ? null : chosen.getId());
        };
        list.setOnMouseClicked(event -> {
            if (list.getSelectionModel().getSelectedItem() != null) pick.run();
        });
        list.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ENTER) pick.run();
        });
        search.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ENTER) pick.run();
            else if (event.getCode() == KeyCode.DOWN) list.requestFocus();
        });
        search.textProperty().addListener((obs, was, now) -> filter.run());
        filter.run();
        VBox box = new VBox(4, search, list);
        box.getStyleClass().add("environment-picker");
        if (getScene() != null) box.getStylesheets().addAll(getScene().getStylesheets());
        popup.getContent().add(box);
        var bounds = pill.localToScreen(pill.getBoundsInLocal());
        if (bounds == null) return;
        popup.show(pill, bounds.getMinX(), bounds.getMaxY() + 4);
        search.requestFocus();
    }

    /** The pill, for placing and tests. */
    public HBox pill() {
        return pill;
    }

    /** Whether the compact statblock is open. */
    public boolean statblockOpen() {
        return panel.isVisible();
    }

    /** Opens or closes the compact statblock. */
    public void setStatblockOpen(boolean open) {
        statblockToggle.setSelected(open);
    }
}
