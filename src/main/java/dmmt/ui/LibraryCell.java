package dmmt.ui;

import dmmt.service.MapLibraryService.Entry;
import dmmt.service.Tuning;
import javafx.animation.PauseTransition;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.StackPane;
import javafx.application.Platform;
import javafx.scene.control.TreeCell;
import javafx.scene.control.TreeItem;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.ContextMenuEvent;
import javafx.scene.input.DragEvent;
import javafx.scene.input.Dragboard;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.HBox;
import javafx.util.Duration;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignF;
import org.kordamp.ikonli.materialdesign2.MaterialDesignL;
import org.kordamp.ikonli.materialdesign2.MaterialDesignM;

import static dmmt.ui.MapBrowser.*;

/**
 * A row of the map library tree: the map's thumbnail, name, level count and open-map and player-location badges, or a
 * folder; it opens maps on double-click and starts and accepts drags.
 */
final class LibraryCell extends TreeCell<Entry>
{
    private final MapBrowser browser;
    private final FontIcon icon = new FontIcon();
    private final FontIcon placeholder = new FontIcon(MaterialDesignM.MAP_OUTLINE);
    private final ImageView thumbnailView = new ImageView();
    private final FontIcon multiLevelBadge = new FontIcon(MaterialDesignL.LAYERS_TRIPLE);
    private final FontIcon dropBadge = new FontIcon(MaterialDesignL.LAYERS_PLUS);
    private final StackPane thumbnailBox = new StackPane(placeholder, thumbnailView, multiLevelBadge, dropBadge);
    private final PauseTransition autoExpand = new PauseTransition(Duration.millis(Tuning.LIBRARY_AUTO_EXPAND_MS.get()));
    private TreeItem<Entry> observedItem;
    private final javafx.beans.value.ChangeListener<Boolean> expandedListener =
            (observable, oldValue, newValue) -> updateFolderIcon();

    LibraryCell(MapBrowser browser)
    {
        this.browser = browser;
        configureThumbnail();
        addEventFilter(MouseEvent.MOUSE_PRESSED, event -> {
            if (event.getButton() == MouseButton.SECONDARY && getTreeItem() != null
                    && browser.tree.getSelectionModel().getSelectedItems().contains(getTreeItem()))
            {
                browser.tree.requestFocus();
                event.consume();
            }
        });
        setOnMouseClicked(event -> {
            Entry entry = getItem();
            if (entry != null && entry.isMap() && event.getButton() == MouseButton.PRIMARY
                    && event.getClickCount() == 2)
            {
                browser.commands.openMap(entry.mapFile());
                event.consume();
            }
        });
        setOnContextMenuRequested(this::showContextMenu);
        installDragHandlers();
    }

    private void configureThumbnail()
    {
        thumbnailBox.getStyleClass().add("thumbnail-box");
        thumbnailBox.setMinSize(THUMB_WIDTH, THUMB_HEIGHT);
        thumbnailBox.setPrefSize(THUMB_WIDTH, THUMB_HEIGHT);
        thumbnailBox.setMaxSize(THUMB_WIDTH, THUMB_HEIGHT);
        placeholder.getStyleClass().add("map-icon");
        multiLevelBadge.getStyleClass().add("multilevel-badge");
        StackPane.setAlignment(multiLevelBadge, javafx.geometry.Pos.BOTTOM_RIGHT);
        multiLevelBadge.setVisible(false);
        dropBadge.getStyleClass().add("merge-drop-badge");
        dropBadge.setVisible(false);
        thumbnailView.setFitWidth(THUMB_WIDTH);
        thumbnailView.setFitHeight(THUMB_HEIGHT);
        thumbnailView.setPreserveRatio(true);
        thumbnailView.setSmooth(true);
    }

    /** Selects the row unless it is part of the selection, then opens the library menu for the selection. */
    private void showContextMenu(ContextMenuEvent event)
    {
        if (browser.openMenu != null)
        {
            browser.openMenu.hide();
        }
        if (getTreeItem() != null && !browser.tree.getSelectionModel().getSelectedItems().contains(getTreeItem()))
        {
            browser.tree.getSelectionModel().clearSelection();
            browser.tree.getSelectionModel().select(getTreeItem());
        }
        else if (isEmpty())
        {
            browser.tree.getSelectionModel().clearSelection();
        }
        browser.openMenu = browser.contextMenu.buildMenu(isEmpty() ? null : getItem());
        browser.openMenu.show(this, event.getScreenX(), event.getScreenY());
        event.consume();
    }

    private void installDragHandlers()
    {
        setOnDragDetected(this::startDrag);
        setOnDragOver(event -> {
            if (browser.dragDrop.draggedEntries != null && browser.dragDrop.dropAction(browser.dragDrop.draggedEntries, isEmpty() ? null : getItem()) != null)
            {
                event.acceptTransferModes(TransferMode.MOVE);
            }
            event.consume();
        });
        setOnDragEntered(event -> markDropTarget());
        setOnDragExited(event -> {
            pseudoClassStateChanged(DROP_TARGET, false);
            clearMergeMark();
            autoExpand.stop();
        });
        setOnDragDropped(this::drop);
        setOnDragDone(event -> browser.dragDrop.draggedEntries = null);
    }

    /** Starts dragging the selection this row belongs to; several entries are shown as a count. */
    private void startDrag(MouseEvent event)
    {
        Entry entry = getItem();
        if (!browser.dragDrop.canStartLibraryDrag(entry, event.getButton()))
        {
            return;
        }
        browser.dragDrop.draggedEntries = browser.dragDrop.draggedSelection(getTreeItem());
        if (browser.dragDrop.draggedEntries.isEmpty())
        {
            return;
        }
        Dragboard dragboard = startDragAndDrop(TransferMode.MOVE);
        ClipboardContent content = new ClipboardContent();
        content.putString(entry.path().toString());
        dragboard.setContent(content);
        if (browser.dragDrop.draggedEntries.size() > 1)
        {
            Label count = new Label(browser.dragDrop.draggedEntries.size() + " items");
            count.setStyle("-fx-background-color: #3d3424; -fx-text-fill: white; -fx-padding: 4 10;"
                                   + " -fx-background-radius: 10;");
            dragboard.setDragView(count.snapshot(null, null));
        }
        else
        {
            dragboard.setDragView(snapshot(null, null));
        }
        event.consume();
    }

    /** Marks the row as a move target (expanding a collapsed folder after a pause) or as a merge target. */
    private void markDropTarget()
    {
        LibraryDragDrop.DropAction action = browser.dragDrop.draggedEntries == null ? null : browser.dragDrop.dropAction(browser.dragDrop.draggedEntries, isEmpty() ? null : getItem());
        if (action == LibraryDragDrop.DropAction.MOVE)
        {
            pseudoClassStateChanged(DROP_TARGET, true);
            TreeItem<Entry> item = getTreeItem();
            if (item != null && item.getValue() != null && item.getValue().isFolder() && !item.isExpanded())
            {
                autoExpand.setOnFinished(finished -> item.setExpanded(true));
                autoExpand.playFromStart();
            }
        }
        else if (action != null)
        {
            pseudoClassStateChanged(MERGE_TARGET, true);
            dropBadge.setIconCode(action == LibraryDragDrop.DropAction.MERGE_MULTILEVEL ? MaterialDesignC.CALL_MERGE
                                                                        : MaterialDesignL.LAYERS_PLUS);
            dropBadge.setVisible(true);
            setText(getItem().name() + "  —  " + LibraryDragDrop.dropHint(action, browser.dragDrop.draggedEntries, getItem()));
        }
    }

    /** Moves the dragged entries into this row's folder, or drops the dragged maps onto this map. */
    private void drop(DragEvent event)
    {
        boolean success = false;
        if (browser.dragDrop.draggedEntries != null)
        {
            java.util.List<Entry> dragged = browser.dragDrop.draggedEntries;
            Entry targetEntry = isEmpty() ? null : getItem();
            LibraryDragDrop.DropAction action = browser.dragDrop.dropAction(dragged, targetEntry);
            if (action == LibraryDragDrop.DropAction.MOVE)
            {
                browser.dragDrop.moveAll(dragged, browser.dragDrop.dropFolder(targetEntry));
                success = true;
            }
            else if (action != null)
            {
                clearMergeMark();
                java.util.List<Entry> others = LibraryDragDrop.othersThan(dragged, targetEntry);
                // After the drag gesture has finished: the host opens a modal dialog.
                Platform.runLater(() -> {
                    if (!browser.remote.dispatchRemote("drop", others, targetEntry.path()))
                        browser.host.dropMapOnMap(others, targetEntry);
                });
                success = true;
            }
        }
        event.setDropCompleted(success);
        event.consume();
    }

    private void clearMergeMark()
    {
        pseudoClassStateChanged(MERGE_TARGET, false);
        if (dropBadge.isVisible())
        {
            dropBadge.setVisible(false);
            if (getItem() != null)
            {
                setText(getItem().name());
            }
        }
    }

    @Override
    protected void updateItem(Entry entry, boolean empty)
    {
        super.updateItem(entry, empty);
        if (observedItem != null)
        {
            observedItem.expandedProperty().removeListener(expandedListener);
            observedItem = null;
        }
        pseudoClassStateChanged(OPEN_MAP, false);
        pseudoClassStateChanged(DROP_TARGET, false);
        pseudoClassStateChanged(MERGE_TARGET, false);
        dropBadge.setVisible(false);
        icon.getStyleClass().removeAll("folder-icon", "map-icon");
        if (empty || entry == null)
        {
            setText(null);
            setGraphic(null);
            setTooltip(null);
            return;
        }
        setText(entry.name());
        if (entry.isFolder())
        {
            icon.getStyleClass().add("folder-icon");
            observedItem = getTreeItem();
            if (observedItem != null)
            {
                observedItem.expandedProperty().addListener(expandedListener);
            }
            updateFolderIcon();
            setTooltip(null);
        }
        else
        {
            pseudoClassStateChanged(OPEN_MAP, browser.isOpenMap(entry));
            Image image = browser.thumbnails.thumbnailFor(entry.mapFile());
            thumbnailView.setImage(image);
            placeholder.setVisible(image == null);
            boolean multiLevel = entry.isMultiLevel();
            multiLevelBadge.setVisible(multiLevel);
            String kind = "";
            if (multiLevel)
            {
                int levels = browser.thumbnails.levelCount(entry.mapFile());
                kind = "\nMultilevel map" + (levels > 0 ? " · " + levels + (levels == 1 ? " level" : " levels") : "");
            }
            setTooltip(previewTooltip(entry.name() + (browser.isOpenMap(entry) ? " (open)" : "") + kind
                                              + "\nDouble-click to open", image));
            Label playerBadge = browser.playerMapBadge(entry.mapFile());
            if (playerBadge == null) {
                setGraphic(thumbnailBox);
            } else {
                HBox graphic = new HBox(6, thumbnailBox, playerBadge);
                graphic.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
                setGraphic(graphic);
            }
            return;
        }
        setGraphic(icon);
    }

    private void updateFolderIcon()
    {
        TreeItem<Entry> item = getTreeItem();
        if (item == null || item.getValue() == null || !item.getValue().isFolder())
        {
            return;
        }
        if (browser.isRoot(item.getValue()))
        {
            icon.setIconCode(MaterialDesignF.FOLDER_HOME_OUTLINE);
        }
        else
        {
            icon.setIconCode(item.isExpanded() ? MaterialDesignF.FOLDER_OPEN_OUTLINE : MaterialDesignF.FOLDER_OUTLINE);
        }
    }
}
