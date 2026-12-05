package dmmt.ui;

import dmmt.fx.Icons;
import dmmt.service.RecentMaps;
import javafx.scene.control.Button;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.kordamp.ikonli.materialdesign2.MaterialDesignA;

import java.nio.file.Path;

import static dmmt.ui.MapBrowser.OPEN_MAP;

/**
 * The recent maps list below the map browser's tree, with the previous-map button: the maps recently opened on this PC,
 * or the host's recent maps during a remote editor session.
 */
final class RecentMapsList {
    private static final double CELL_HEIGHT = 26;
    private static final int VISIBLE_ROWS = 5;

    private final MapBrowser browser;
    private final RecentMaps recentMaps;
    final ListView<Path> list = new ListView<>();
    final Button previousButton;
    Path previousMap;

    RecentMapsList(MapBrowser browser, RecentMaps recentMaps)
    {
        this.browser = browser;
        this.recentMaps = recentMaps;
        previousButton = Icons.button(MaterialDesignA.ARROW_LEFT, "Previous map",
                                      () -> browser.commands.openMap(previousMap));
        previousButton.setId("previous-map");
        previousButton.setDisable(true);
    }

    /** Remembers the open map of this PC as the most recent one. */
    void record(Path current)
    {
        recentMaps.record(current);
    }

    VBox build()
    {
        Label caption = new Label("RECENT MAPS");
        caption.getStyleClass().add("caption");
        list.getStyleClass().add("recent-maps");
        list.setFixedCellSize(CELL_HEIGHT);
        list.setPlaceholder(new Label("No maps opened yet"));
        list.setCellFactory(view -> new RecentCell());
        list.setOnKeyPressed(event -> {
            Path selected = list.getSelectionModel().getSelectedItem();
            if (event.getCode() == KeyCode.ENTER && selected != null)
            {
                browser.commands.openMap(selected);
                event.consume();
            }
        });
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox heading = new HBox(4, caption, spacer, previousButton);
        heading.getStyleClass().add("toolbar-row");
        heading.setStyle("-fx-alignment: center-left;");
        VBox box = new VBox(4, heading, list);
        box.getStyleClass().add("recent-maps-box");
        return box;
    }

    void update()
    {
        RemoteLibrarySource remote = browser.remote;
        if (remote.remoteCatalog != null)
        {
            list.getItems().setAll(remote.remoteRecents);
            list.setPlaceholder(new Label("No host maps opened yet"));
            list.refresh();
            previousMap = remote.remoteRecents.stream().filter(p -> !p.equals(remote.remoteCurrent)).findFirst().orElse(null);
            previousButton.setDisable(previousMap == null);
            double height = Math.max(1, Math.min(remote.remoteRecents.size(), VISIBLE_ROWS)) * CELL_HEIGHT + 2;
            list.setPrefHeight(height);
            list.setMinHeight(height);
            list.setMaxHeight(height);
            return;
        }
        list.setPlaceholder(new Label("No maps opened yet"));
        list.getItems().setAll(recentMaps.existing());
        list.refresh();
        int rows = Math.max(1, Math.min(list.getItems().size(), VISIBLE_ROWS));
        double height = rows * CELL_HEIGHT + 2;
        list.setPrefHeight(height);
        list.setMinHeight(height);
        list.setMaxHeight(height);
        previousMap = recentMaps.previous(browser.host.currentMapFile()).orElse(null);
        previousButton.setDisable(previousMap == null);
    }

    private final class RecentCell extends ListCell<Path>
    {
        RecentCell()
        {
            setOnMouseClicked(event -> {
                if (getItem() != null && event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2)
                {
                    browser.commands.openMap(getItem());
                    event.consume();
                }
            });
        }

        @Override
        protected void updateItem(Path path, boolean empty)
        {
            super.updateItem(path, empty);
            setGraphic(null);
            if (empty || path == null)
            {
                setText(null);
                setTooltip(null);
                pseudoClassStateChanged(OPEN_MAP, false);
                return;
            }
            var remoteEntries = browser.remote.remoteEntries;
            String name = remoteEntries.containsKey(path) ? remoteEntries.get(path).name() : MapBrowser.displayName(path);
            setText(name);
            setGraphic(browser.playerMapBadge(path));
            setContentDisplay(ContentDisplay.RIGHT);
            Path current = browser.currentMapFile();
            boolean open = current != null && current.toAbsolutePath().normalize().equals(path);
            setTooltip(MapBrowser.previewTooltip(name + (open ? " (open)" : "") + "\nDouble-click to open",
                                                 browser.thumbnails.thumbnailFor(path)));
            pseudoClassStateChanged(OPEN_MAP, open);
        }
    }
}
