package dmmt.ui;

import dmmt.log.Log;
import dmmt.service.MapLibraryService;
import dmmt.service.MapLibraryService.Entry;
import dmmt.service.MapTreeFilter;
import dmmt.service.MultiLevelService;
import dmmt.service.RecentMaps;
import dmmt.service.ThumbnailService;
import dmmt.service.Tuning;
import javafx.animation.PauseTransition;
import javafx.css.PseudoClass;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.StackPane;
import javafx.application.Platform;
import javafx.scene.control.TreeCell;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.Clipboard;
import javafx.scene.input.Dragboard;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import javafx.util.Duration;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignA;
import org.kordamp.ikonli.materialdesign2.MaterialDesignF;
import org.kordamp.ikonli.materialdesign2.MaterialDesignL;
import org.kordamp.ikonli.materialdesign2.MaterialDesignM;
import org.kordamp.ikonli.materialdesign2.MaterialDesignR;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Function;

import static dmmt.ui.LibraryDragDrop.*;
import static dmmt.ui.LibraryContextMenu.*;
import static dmmt.ui.RemoteLibrarySource.*;

/**
 * Left sidebar: map actions plus a file-browser style tree of the map library (folders mirror folders on disk). The
 * library is the map folder on this PC or, during a remote editor session, the host's library ({@link LibrarySource}).
 */
public class MapBrowser extends VBox
{
    final LibraryDragDrop dragDrop = new LibraryDragDrop(this);
    final LibraryContextMenu contextMenu = new LibraryContextMenu(this);
    final LocalLibrarySource local = new LocalLibrarySource(this);
    final RemoteLibrarySource remote = new RemoteLibrarySource(this);
    static final Log LOG = Log.of(MapBrowser.class);

    final Label catalogStatus = new Label();

    /** Receives original remote operation/preview failures on the JavaFX application thread. */
    public void setRemoteErrorHandler(Consumer<Throwable> handler)
    {
        remote.setRemoteErrorHandler(handler);
    }

    public void setRemoteLevelsChanged(Runnable changed)
    {
        remote.setRemoteLevelsChanged(changed);
    }

    /**
     * Full remote backend for the same tree, menus, dialogs and action row.
     */
    public void beginRemote(dmmt.remote.RemoteOperations.Connection connection)
    {
        remote.beginRemote(connection);
    }

    /**
     * Called by the application's existing UI pulse; never runs client-side library maintenance.
     */
    public void tickRemote()
    {
        remote.tickRemote();
    }

    public java.util.List<dmmt.remote.RemoteMaps.Level> remoteLevels()
    {
        return remote.remoteLevels();
    }

    public String remoteCurrentLevelId()
    {
        return remote.remoteCurrentLevelId();
    }

    public void remoteOpenLevel(String id)
    {
        remote.remoteOpenLevel(id);
    }

    public void remoteManageCurrentLevels()
    {
        remote.remoteManageCurrentLevels();
    }

    /**
     * Application menu workflows can use the same handle/context/revision guarded dispatch.
     */
    public void remoteWorkflow(String action, java.util.List<Entry> entries, Path destination, String name, com.fasterxml.jackson.databind.JsonNode options)
    {
        remote.remoteWorkflow(action, entries, destination, name, options);
    }

    public void remoteNewMap()
    {
        remote.remoteNewMap();
    }

    public void remoteImportMaps()
    {
        remote.remoteImportMaps();
    }

    public void remoteImportFolder()
    {
        remote.remoteImportFolder();
    }

    public void remoteImportMultiLevelMap()
    {
        remote.remoteImportMultiLevelMap();
    }

    public void remoteExportMaps()
    {
        remote.remoteExportMaps();
    }


    /**
     * Reuse this browser's tree/search without ever interpreting host paths on the client.
     */
    public void beginRemote(java.util.function.Supplier<java.util.concurrent.CompletableFuture<dmmt.remote.RemoteMapCatalog.Listing>> query)
    {
        remote.beginRemote(query);
    }

    public void endRemote()
    {
        remote.endRemote();
    }

    public void remoteContext(java.util.UUID context)
    {
        remote.remoteContext(context);
    }

    void closeLibraryMenu()
    {
        if (openMenu != null)
            openMenu.hide();
        dragDrop.draggedEntries = null;
    }

    void localLibraryAction(Runnable action)
    {
        if (remote.remoteConnection != null)
            action.run();
        else if (!remote.remoteActionUnavailable())
            action.run();
    }

    Path libraryRoot()
    {
        return remote.remoteCatalog == null ? library.getRoot() : remote.remoteRoot == null ? null : remote.remoteRoot.path();
    }

    private Path currentMapFile()
    {
        return remote.remoteCatalog == null ? host.currentMapFile() : remote.remoteCurrent;
    }

    Function<Path, String> apiUrlProvider;
    boolean apiUrlOptionsVisible;

    /**
     * Supplies the map-switch URL; failures are displayed rather than silently copying an invalid URL.
     */
    public void setApiUrlProvider(Function<Path, String> apiUrlProvider)
    {
        this.apiUrlProvider = apiUrlProvider;
    }

    public void setApiUrlOptionsVisible(boolean visible)
    {
        apiUrlOptionsVisible = visible;
    }

    void copyApiUrl(Path mapFile)
    {
        if (remote.remoteActionUnavailable())
            return;
        try
        {
            String url = apiUrlProvider.apply(mapFile);
            if (url == null || url.isBlank())
            {
                throw new IllegalStateException("The local API URL is not available.");
            }
            ClipboardContent content = new ClipboardContent();
            content.putString(url);
            if (!Clipboard.getSystemClipboard().setContent(content))
            {
                throw new IllegalStateException("Could not write to the clipboard.");
            }
        }
        catch (RuntimeException ex)
        {
            LOG.warn("Could not copy API URL for {}", mapFile, ex);
            Dialogs.error(window(), "Could not copy API URL", ex.getMessage());
        }
    }

    /**
     * Callbacks into the application.
     */
    public interface Host
    {
        void newMap();

        void newMapIn(Path folder);

        void importMap(Path suggestedFolder);

        void importMapFolder(Path suggestedFolder);

        void saveMap();

        void rotateMap(boolean clockwise);

        void openMap(Path mapFile);

        /**
         * The open map: the {@code .dmmap} file, or the {@code .dmlevels} manifest of an open multilevel map.
         */
        Path currentMapFile();

        /**
         * Name of the open level of a multilevel map, {@code null} for ordinary maps.
         */
        default String currentLevelName()
        {
            return null;
        }

        /**
         * Where online players currently are; several entries when the DM split them across maps or levels.
         */
        default java.util.List<PlayerLocation> playerLocations() { return java.util.List.of(); }

        /**
         * Imports several dd2vtt files as the levels of one multilevel map.
         */
        void importMultiLevelMap(Path suggestedFolder);

        /**
         * Merges library maps into a new multilevel map (the maps are moved into it).
         */
        void mergeIntoMultiLevelMap(java.util.List<Entry> maps);

        /**
         * Opens the level dialog of a multilevel map.
         */
        void manageLevels(Path manifestFile);

        /**
         * Exports the maps into one {@code .dmmpack} archive chosen by the user.
         */
        void exportMaps(java.util.List<Entry> maps);

        /**
         * Edits one map's tags, or adds tags to every selected map.
         */
        void manageTags(java.util.List<Entry> maps);

        /**
         * Maps were dropped onto another map ({@code dragged} never contains {@code target}): ordinary maps only
         * create a multilevel map; otherwise everything is added to / merged into the target if it is a multilevel
         * map, else into the first dragged multilevel map. The host shows the level dialog first.
         */
        void dropMapOnMap(java.util.List<Entry> dragged, Entry target);

        /**
         * Splits a multilevel map into separate maps (after a confirmation).
         */
        void dissolveMultiLevel(Path manifestFile);

        /**
         * Runs a library operation in the background. The host saves the open map first if it lives under
         * {@code affectedPath} and fixes up its own references afterwards. {@code onDone} runs on the FX thread.
         */
        void runLibraryOperation(String busyMessage, Path affectedPath, LibraryOperation operation,
                                 Consumer<MapLibraryService.Result> onDone);
    }

    @FunctionalInterface
    public interface LibraryOperation
    {
        MapLibraryService.Result run() throws IOException;
    }

    /**
     * A loaded thumbnail (or {@code null} image if the map has none), the file stamp it was loaded for and, for multilevel maps, the number of levels.
     */
    record Thumbnail(Image image, long stamp, int levels)
    {
    }

    private static final double THUMB_WIDTH = 48;
    private static final double THUMB_HEIGHT = 32;
    private static final double RECENT_CELL_HEIGHT = 26;
    private static final int RECENT_VISIBLE_ROWS = 5;
    private static final PseudoClass OPEN_MAP = PseudoClass.getPseudoClass("open-map");
    private static final PseudoClass DROP_TARGET = PseudoClass.getPseudoClass("drop-target");
    private static final PseudoClass MERGE_TARGET = PseudoClass.getPseudoClass("merge-target");

    /**
     * A map (or manifest) online players are on, with the level name for multilevel maps and the players' names
     * when only some of them are there.
     */
    public record PlayerLocation(Path file, String levelName, String playerNames)
    {
    }

    private Label playerMapBadge(Path file)
    {
        if (remote.remoteCatalog != null || file == null) return null;
        Path wanted = file.toAbsolutePath().normalize();
        var parts = new java.util.ArrayList<String>();
        boolean found = false;
        for (PlayerLocation location : host.playerLocations())
        {
            if (location.file() == null || !location.file().toAbsolutePath().normalize().equals(wanted)) continue;
            found = true;
            String part = location.levelName() == null ? "" : location.levelName();
            if (location.playerNames() != null && !location.playerNames().isBlank())
                part = part.isEmpty() ? location.playerNames() : part + " (" + location.playerNames() + ")";
            if (!part.isEmpty()) parts.add(part);
        }
        if (!found) return null;
        String description = "Players are here" + (parts.isEmpty() ? "" : " - " + String.join(", ", parts));
        Label badge = new Label("", Icons.icon(MaterialDesignA.ACCOUNT_GROUP));
        badge.getStyleClass().add("player-map-badge");
        badge.setMinWidth(Region.USE_PREF_SIZE);
        badge.setTooltip(new Tooltip(description));
        badge.setAccessibleText(description);
        return badge;
    }

    final MapLibraryService library;
    final Host host;
    final TreeView<Entry> tree = new TreeView<>();
    final Set<Path> expandedFolders = new HashSet<>();
    private final Label currentMapName = new Label();
    final TextField searchField = new TextField();
    final Label noResults = new Label("No maps or folders found");
    final Map<Path, Thumbnail> thumbnails = new HashMap<>();
    final Set<Path> loadingThumbnails = new HashSet<>();
    final ExecutorService thumbnailLoader = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "map-thumbnails");
        thread.setDaemon(true);
        return thread;
    });
    HBox actions;
    private final RecentMaps recentMaps;
    boolean resetTreeViewport;
    final ListView<Path> recentList = new ListView<>();
    final Button previousMapButton;
    Path previousMap;
    Entry scannedRoot;
    private ContextMenu openMenu;

    public MapBrowser(MapLibraryService library, Host host, RecentMaps recentMaps)
    {
        this.library = library;
        this.host = host;
        this.recentMaps = recentMaps;
        previousMapButton = Icons.button(MaterialDesignA.ARROW_LEFT, "Previous map",
                                         () -> openMap(previousMap));
        previousMapButton.setId("previous-map");
        previousMapButton.setDisable(true);
        getStyleClass().add("sidebar");
        setPrefWidth(270);
        setMinWidth(200);

        Label title = new Label("Maps");
        title.getStyleClass().add("sidebar-title");
        Region titleSpacer = new Region();
        HBox.setHgrow(titleSpacer, Priority.ALWAYS);
        HBox titleRow = new HBox(4, title, titleSpacer,
                                 Icons.button(MaterialDesignF.FOLDER_PLUS_OUTLINE, "New folder in the selected folder",
                                              () -> createFolder(selectedFolder())),
                                 Icons.button(MaterialDesignR.REFRESH, "Reload the library from disk", this::refresh));
        titleRow.getStyleClass().add("toolbar-row");

        HBox actions = new HBox(
                Icons.button(MaterialDesignM.MAP_PLUS, "New empty map (drop images onto it to build a custom map)",
                             () -> {
                                 if (!remote.dispatchRemote("new", java.util.List.of(), selectedFolder()))
                                     localLibraryAction(host::newMap);
                             }),
                Icons.button(MaterialDesignF.FILE_IMPORT_OUTLINE,
                             "Import one or more .dd2vtt or .uvtt maps",
                             () -> importAction("import", selectedFolder())),
                Icons.button(MaterialDesignF.FOLDER_DOWNLOAD_OUTLINE, "Import all maps from a folder",
                             () -> importAction("importFolder", selectedFolder())),
                Icons.button(MaterialDesignL.LAYERS_PLUS,
                             "Import a multilevel map: several .dd2vtt or .uvtt levels (e.g. building floors) as one map",
                             () -> importAction("importMultiLevel", selectedFolder())),
                Icons.button(MaterialDesignC.CONTENT_SAVE_OUTLINE, "Save the open map (Ctrl+S)", host::saveMap));
        actions.getStyleClass().add("toolbar-row");
        this.actions = actions;

        Label caption = new Label("OPEN MAP");
        caption.getStyleClass().add("caption");
        currentMapName.getStyleClass().add("current-map-name");
        currentMapName.setMaxWidth(Double.MAX_VALUE);
        VBox nameBox = new VBox(1, caption, currentMapName);
        HBox.setHgrow(nameBox, Priority.ALWAYS);
        nameBox.setMinWidth(0);
        HBox currentCard = new HBox(4, nameBox,
                                    Icons.button(MaterialDesignR.ROTATE_LEFT, "Rotate the map 90° counter-clockwise",
                                                 () -> host.rotateMap(false)),
                                    Icons.button(MaterialDesignR.ROTATE_RIGHT, "Rotate the map 90° clockwise",
                                                 () -> host.rotateMap(true)));
        currentCard.getStyleClass().add("current-map-card");
        currentCard.setStyle("-fx-alignment: center-left;");

        tree.setShowRoot(true);
        tree.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        tree.setCellFactory(view -> new LibraryCell());
        VBox.setVgrow(tree, Priority.ALWAYS);
        tree.setOnKeyPressed(event -> {
            TreeItem<Entry> item = tree.getSelectionModel().getSelectedItem();
            Entry entry = item == null ? null : item.getValue();
            if (entry == null)
            {
                return;
            }
            boolean single = tree.getSelectionModel().getSelectedItems().size() == 1;
            if (event.getCode() == KeyCode.ENTER && single && entry.isMap())
            {
                openMap(entry.mapFile());
                event.consume();
            }
            else if (event.getCode() == KeyCode.F2 && single && !isRoot(entry))
            {
                rename(entry);
                event.consume();
            }
            else if (event.getCode() == KeyCode.DELETE && !isRoot(entry))
            {
                java.util.List<Entry> maps = selectedMaps();
                if (!maps.isEmpty())
                {
                    deleteMaps(maps);
                }
                else if (single)
                {
                    delete(entry);
                }
                event.consume();
            }
        });

        Label hint = new Label("Double-click to open · drag to move · Ctrl+click to select several · right-click for more");
        hint.getStyleClass().add("muted");
        hint.setWrapText(true);

        HBox searchBox = buildSearchBox();
        noResults.getStyleClass().add("muted");
        noResults.setVisible(false);
        noResults.setManaged(false);

        // Status text is reported through dialogs; the label stays in the scene (state holder) but is never shown.
        catalogStatus.setId("map-catalog-status");
        catalogStatus.setVisible(false);
        catalogStatus.setManaged(false);
        getChildren().addAll(titleRow, actions, currentCard, searchBox, catalogStatus, noResults, tree, hint, buildRecentBox());
        refresh();
    }

    private VBox buildRecentBox()
    {
        Label caption = new Label("RECENT MAPS");
        caption.getStyleClass().add("caption");
        recentList.getStyleClass().add("recent-maps");
        recentList.setFixedCellSize(RECENT_CELL_HEIGHT);
        recentList.setPlaceholder(new Label("No maps opened yet"));
        recentList.setCellFactory(view -> new RecentCell());
        recentList.setOnKeyPressed(event -> {
            Path selected = recentList.getSelectionModel().getSelectedItem();
            if (event.getCode() == KeyCode.ENTER && selected != null)
            {
                openMap(selected);
                event.consume();
            }
        });
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox heading = new HBox(4, caption, spacer, previousMapButton);
        heading.getStyleClass().add("toolbar-row");
        heading.setStyle("-fx-alignment: center-left;");
        VBox box = new VBox(4, heading, recentList);
        box.getStyleClass().add("recent-maps-box");
        return box;
    }

    void updateRecentList()
    {
        if (remote.remoteCatalog != null)
        {
            recentList.getItems().setAll(remote.remoteRecents);
            recentList.setPlaceholder(new Label("No host maps opened yet"));
            recentList.refresh();
            previousMap = remote.remoteRecents.stream().filter(p -> !p.equals(remote.remoteCurrent)).findFirst().orElse(null);
            previousMapButton.setDisable(previousMap == null);
            double height = Math.max(1, Math.min(remote.remoteRecents.size(), RECENT_VISIBLE_ROWS)) * RECENT_CELL_HEIGHT + 2;
            recentList.setPrefHeight(height);
            recentList.setMinHeight(height);
            recentList.setMaxHeight(height);
            return;
        }
        recentList.setPlaceholder(new Label("No maps opened yet"));
        recentList.getItems().setAll(recentMaps.existing());
        recentList.refresh();
        int rows = Math.max(1, Math.min(recentList.getItems().size(), RECENT_VISIBLE_ROWS));
        double height = rows * RECENT_CELL_HEIGHT + 2;
        recentList.setPrefHeight(height);
        recentList.setMinHeight(height);
        recentList.setMaxHeight(height);
        previousMap = recentMaps.previous(host.currentMapFile()).orElse(null);
        previousMapButton.setDisable(previousMap == null);
    }

    public Button previousMapButton()
    {
        return previousMapButton;
    }

    /**
     * Adds a control to the row of map actions (new / import / save).
     */
    public void addAction(javafx.scene.Node node)
    {
        actions.getChildren().add(node);
    }

    private HBox buildSearchBox()
    {
        searchField.setPromptText("Search maps and folders");
        searchField.getStyleClass().add("search-field");
        HBox.setHgrow(searchField, Priority.ALWAYS);
        Button clear = Icons.button(MaterialDesignC.CLOSE_CIRCLE_OUTLINE, "Clear the search (Esc)", this::clearSearch);
        clear.visibleProperty().bind(searchField.textProperty().isNotEmpty());
        clear.managedProperty().bind(clear.visibleProperty());
        searchField.textProperty().addListener((observable, oldValue, newValue) -> rebuildTree());
        searchField.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ESCAPE)
            {
                clearSearch();
                event.consume();
            }
        });
        HBox box = new HBox(4, Icons.icon(MaterialDesignM.MAGNIFY), searchField, clear);
        box.getStyleClass().addAll("toolbar-row", "search-row");
        box.setStyle("-fx-alignment: center-left;");
        return box;
    }

    private void clearSearch()
    {
        searchField.clear();
        tree.requestFocus();
    }

    // ---- Public API ----

    public void refresh()
    {
        if (remote.remoteCatalog != null)
        {
            remote.forceRemoteRefresh = true;
            remote.retryRemotePreviews |= !remote.remotePreviewRetryAfter.isEmpty();
            remote.remotePreviewRetryAfter.clear();
            remote.remotePollingFailures.clear();
            remote.refreshRemote();
            return;
        }
        try
        {
            scannedRoot = library.scan();
        }
        catch (IOException exception)
        {
            Dialogs.error(window(), "Could not read the map library", exception.getMessage());
            return;
        }
        invalidateThumbnails();
        rebuildTree();
    }

    /**
     * Rebuilds the tree from the last scan, applying the current search filter.
     */
    void rebuildTree()
    {
        if (scannedRoot == null)
        {
            return;
        }
        Path selected = selectedPath();
        boolean filtering = MapTreeFilter.isActive(searchField.getText());
        Entry root = MapTreeFilter.filter(scannedRoot, searchField.getText());
        TreeItem<Entry> rootItem = build(root, filtering);
        rootItem.setExpanded(true);
        tree.setRoot(rootItem);
        boolean empty = filtering && root.children().isEmpty();
        noResults.setVisible(empty);
        noResults.setManaged(empty);
        if (selected != null)
        {
            select(selected);
        }
        updateCurrentMap();
        if (resetTreeViewport && remote.remoteCatalog != null && rootItem.getChildren().size() > 0)
        {
            resetTreeViewport = false;
            // The virtual flow keeps a stale viewport/scroll bar from before the host tree existed; rebuild it after layout.
            Platform.runLater(() -> {
                tree.requestLayout();
                Platform.runLater(() -> {
                    tree.layout();
                    boolean scrollable = tree.lookupAll(".scroll-bar").stream().anyMatch(n ->
                            n instanceof javafx.scene.control.ScrollBar bar
                                    && bar.getOrientation() == javafx.geometry.Orientation.VERTICAL && bar.isVisible());
                    // Without a scroll bar everything fits, so any scroll offset is stale and hides the top rows.
                    if (!scrollable)
                    {
                        tree.scrollTo(0);
                        tree.refresh();
                    }
                });
            });
        }
    }

    /**
     * Drops cached thumbnails whose file changed on disk (e.g. after a save) so they are reloaded.
     */
    public void invalidateThumbnails()
    {
        if (remote.remoteCatalog != null)
            return;
        thumbnails.entrySet().removeIf(entry -> stamp(entry.getKey()) != entry.getValue().stamp());
        tree.refresh();
    }

    /**
     * Selects (and reveals) a folder, map package or map file.
     */
    public void select(Path path)
    {
        if (path == null || tree.getRoot() == null)
        {
            return;
        }
        Path normalized = path.toAbsolutePath().normalize();
        TreeItem<Entry> item = findItem(tree.getRoot(), normalized);
        if (item == null)
        {
            return;
        }
        for (TreeItem<Entry> parent = item.getParent(); parent != null; parent = parent.getParent())
        {
            parent.setExpanded(true);
        }
        tree.getSelectionModel().clearSelection();
        tree.getSelectionModel().select(item);
        int row = tree.getRow(item);
        if (row >= 0)
        {
            tree.scrollTo(Math.max(0, row - 3));
        }
    }

    public void updateCurrentMap()
    {
        if (remote.remoteCatalog != null)
        {
            currentMapName.getStyleClass().remove("unsaved");
            currentMapName.setText(remote.remoteCurrentLabel);
            updateRecentList();
            tree.refresh();
            return;
        }
        Path current = host.currentMapFile();
        currentMapName.getStyleClass().remove("unsaved");
        if (current == null)
        {
            currentMapName.setText("Unsaved new map");
            currentMapName.getStyleClass().add("unsaved");
        }
        else
        {
            String level = host.currentLevelName();
            currentMapName.setText(displayName(current) + (level == null ? "" : " · " + level));
            recentMaps.record(current);
        }
        updateRecentList();
        tree.refresh();
    }

    /**
     * The folder new maps should go to by default: the selected folder, or the folder of the selected map.
     */
    public Path selectedFolder()
    {
        TreeItem<Entry> item = tree.getSelectionModel().getSelectedItem();
        if (item == null || item.getValue() == null)
        {
            return libraryRoot();
        }
        Entry entry = item.getValue();
        return entry.isFolder() ? entry.path() : entry.containingFolder();
    }

    public static String displayName(Path mapFile)
    {
        String stem = MapLibraryService.stripExtension(mapFile.getFileName().toString());
        return stem;
    }

    // ---- Tree building ----

    /**
     * While filtering, all folders are expanded and the user's own expand/collapse state is left untouched.
     */
    private TreeItem<Entry> build(Entry entry, boolean filtering)
    {
        TreeItem<Entry> item = new TreeItem<>(entry);
        if (entry.isFolder())
        {
            Path key = entry.path().toAbsolutePath().normalize();
            if (filtering)
            {
                item.setExpanded(true);
            }
            else
            {
                item.setExpanded(expandedFolders.contains(key));
                item.expandedProperty().addListener((observable, oldValue, newValue) -> {
                    if (newValue)
                    {
                        expandedFolders.add(key);
                    }
                    else
                    {
                        expandedFolders.remove(key);
                    }
                });
            }
            for (Entry child : entry.children())
            {
                item.getChildren().add(build(child, filtering));
            }
        }
        return item;
    }

    // ---- Thumbnails ----

    /**
     * Modification stamp of what the thumbnail is derived from (thumbnail file if present, else the map file).
     */
    static long stamp(Path mapFile)
    {
        try
        {
            Path file = ThumbnailService.thumbnailFile(mapFile);
            if (MultiLevelService.isMultiLevelFile(mapFile))
            {
                // Level names/order live in the manifest, the picture in the thumbnail: either may change.
                long manifest = Files.getLastModifiedTime(mapFile).toMillis();
                return Files.isRegularFile(file) ? Math.max(manifest, Files.getLastModifiedTime(file).toMillis()) : manifest;
            }
            if (ThumbnailService.isPackage(mapFile) && Files.isRegularFile(file))
            {
                return Files.getLastModifiedTime(file).toMillis();
            }
            return Files.getLastModifiedTime(mapFile).toMillis();
        }
        catch (IOException exception)
        {
            return -1;
        }
    }

    /**
     * Number of levels of a multilevel map (once its thumbnail was loaded), else 0.
     */
    private int levelCount(Path mapFile)
    {
        Thumbnail cached = thumbnails.get(mapFile.toAbsolutePath().normalize());
        return cached == null ? 0 : cached.levels();
    }

    /**
     * The cached thumbnail, or {@code null} while it is loading (a background load is started) or missing.
     */
    private Image thumbnailFor(Path mapFile)
    {
        if (remote.remoteConnection != null)
            return remote.remoteThumbnail(mapFile);
        if (remote.remoteCatalog != null)
            return null;
        Path key = mapFile.toAbsolutePath().normalize();
        Thumbnail cached = thumbnails.get(key);
        if (cached != null)
        {
            return cached.image();
        }
        if (loadingThumbnails.add(key))
        {
            long generation = remote.catalogGeneration;
            thumbnailLoader.execute(() -> {
                if (generation != remote.catalogGeneration)
                    return;
                Image image = null;
                int levels = 0;
                try
                {
                    byte[] png = library.loadOrCreateThumbnail(key);
                    if (png != null)
                    {
                        image = new Image(new ByteArrayInputStream(png));
                    }
                }
                catch (IOException | RuntimeException ignored)
                {
                    // No thumbnail: the placeholder stays.
                }
                if (MultiLevelService.isMultiLevelFile(key))
                {
                    try
                    {
                        levels = library.multiLevels().loadManifest(key).getLevels().size();
                    }
                    catch (IOException | RuntimeException ignored)
                    {
                        // the tooltip just has no level count
                    }
                }
                Image loaded = image;
                int levelCount = levels;
                long stamp = stamp(key);
                Platform.runLater(() -> {
                    if (generation != remote.catalogGeneration)
                        return;
                    loadingThumbnails.remove(key);
                    thumbnails.put(key, new Thumbnail(loaded, stamp, levelCount));
                    tree.refresh();
                    recentList.refresh();
                });
            });
        }
        return null;
    }

    /**
     * Tooltip with the map name and a larger preview of its thumbnail (when loaded).
     */
    public static Tooltip previewTooltip(String text, Image image)
    {
        Tooltip tooltip = Icons.tooltip(text);
        tooltip.setMaxWidth(420);
        if (image != null)
        {
            ImageView large = new ImageView(image);
            large.setPreserveRatio(true);
            large.setSmooth(true);
            large.setFitWidth(Math.min(256, image.getWidth()));
            large.setFitHeight(Math.min(256, image.getHeight()));
            tooltip.setGraphic(large);
            tooltip.setContentDisplay(ContentDisplay.TOP);
        }
        return tooltip;
    }

    static TreeItem<Entry> findItem(TreeItem<Entry> item, Path path)
    {
        Entry entry = item.getValue();
        if (entry != null && (entry.path().toAbsolutePath().normalize().equals(path)
                || (entry.mapFile() != null && entry.mapFile().toAbsolutePath().normalize().equals(path))))
        {
            return item;
        }
        for (TreeItem<Entry> child : item.getChildren())
        {
            TreeItem<Entry> found = findItem(child, path);
            if (found != null)
            {
                return found;
            }
        }
        return null;
    }

    private Path selectedPath()
    {
        TreeItem<Entry> item = tree.getSelectionModel().getSelectedItem();
        return item == null || item.getValue() == null ? null : item.getValue().path();
    }

    /**
     * All selected maps in tree order, or none if the selection includes a folder.
     */
    java.util.List<Entry> selectedMaps()
    {
        java.util.List<Entry> maps = new java.util.ArrayList<>();
        for (TreeItem<Entry> item : tree.getSelectionModel().getSelectedItems())
        {
            if (item == null || item.getValue() == null || !item.getValue().isMap())
            {
                return java.util.List.of();
            }
            maps.add(item.getValue());
        }
        return java.util.List.copyOf(maps);
    }

    boolean isRoot(Entry entry)
    {
        return entry.path().toAbsolutePath().normalize().equals(libraryRoot());
    }

    private boolean isOpenMap(Entry entry)
    {
        Path current = currentMapFile();
        return entry.isMap() && current != null
                && entry.mapFile().toAbsolutePath().normalize().equals(current.toAbsolutePath().normalize());
    }

    Window window()
    {
        return getScene() == null ? null : getScene().getWindow();
    }

    // ---- Actions ----

    /** The library the actions go to: the host's while a remote editor connection is open, else the one on this PC. */
    private LibrarySource source()
    {
        return remote.remoteConnection != null ? remote : local;
    }

    void createFolder(Path parent)
    {
        if (remote.remoteActionUnavailable())
            return;
        Object snapshot = source().snapshot();
        Optional<String> name = Dialogs.askText(window(), "New folder",
                                                "Create a folder in \"" + folderLabel(parent) + "\"", MaterialDesignF.FOLDER_PLUS_OUTLINE, "Create", "",
                                                MapLocationDialog::nameProblem);
        if (name.isEmpty())
        {
            return;
        }
        source().createFolder(parent, name.get(), snapshot);
    }

    void rename(Entry entry)
    {
        if (remote.remoteActionUnavailable())
            return;
        Object snapshot = source().snapshot();
        String kind = entry.isFolder() ? "folder" : "map";
        Optional<String> name = Dialogs.askText(window(), "Rename " + kind, "Rename \"" + entry.name() + "\"",
                                                MaterialDesignR.RENAME_BOX, "Rename", entry.name(), MapLocationDialog::nameProblem);
        if (name.isEmpty() || name.get().equals(entry.name()))
        {
            return;
        }
        source().rename(entry, name.get(), snapshot);
    }

    void copyMaps(java.util.List<Entry> maps)
    {
        if (remote.remoteActionUnavailable())
            return;
        source().copy(maps);
    }

    void deleteMaps(java.util.List<Entry> maps)
    {
        if (remote.remoteActionUnavailable())
            return;
        Object snapshot = source().snapshot();
        if (maps.size() == 1)
        {
            delete(maps.get(0));
            return;
        }
        String names = String.join("\n", maps.stream().map(Entry::name).toList());
        boolean confirmed = Dialogs.confirmDanger(window(), "Delete maps", "Delete " + maps.size() + " maps?",
                                                  "These maps and all of their images and saved state will be permanently deleted from disk:\n\n"
                                                          + names + "\n\nThis cannot be undone.", "Delete");
        if (!confirmed)
        {
            return;
        }
        source().deleteMaps(maps, snapshot);
    }

    Path affectedOpenMap(java.util.List<Entry> maps)
    {
        return maps.stream().filter(this::isOpenMap).map(Entry::path).findFirst().orElse(null);
    }

    void showBatchFailures(String action, java.util.List<String> failures)
    {
        if (!failures.isEmpty())
        {
            Dialogs.error(window(), failures.size() + (failures.size() == 1 ? " map was" : " maps were")
                    + " not " + action, String.join("\n", failures));
        }
    }

    void delete(Entry entry)
    {
        if (remote.remoteActionUnavailable())
            return;
        Object snapshot = source().snapshot();
        String message;
        if (entry.isMap())
        {
            message = "The map \"" + entry.name() + "\" and all of its images and saved state will be permanently "
                    + "deleted from disk.";
        }
        else
        {
            int maps = MapLibraryService.countMaps(entry);
            message = "The folder \"" + entry.name() + "\" " + (maps == 0 ? "(empty) "
                                                                          : "and the " + maps + (maps == 1 ? " map" : " maps") + " inside it ")
                    + "will be permanently deleted from disk.";
        }
        boolean confirmed = Dialogs.confirmDanger(window(), "Delete " + (entry.isMap() ? "map" : "folder"),
                                                  "Delete \"" + entry.name() + "\"?", message + "\n\nThis cannot be undone.", "Delete");
        if (!confirmed)
        {
            return;
        }
        source().delete(entry, snapshot);
    }

    void move(Entry entry, Path targetFolder)
    {
        if (remote.remoteActionUnavailable())
            return;
        source().move(entry, targetFolder);
    }

    void openMap(Path path)
    {
        if (remote.remoteActionUnavailable())
            return;
        source().open(path);
    }

    void importAction(String action, Path destination)
    {
        if (remote.remoteActionUnavailable())
            return;
        source().importMaps(action, destination);
    }

    void exportAction(java.util.List<Entry> maps)
    {
        source().export(maps);
    }

    void manageLevelsAction(Entry entry)
    {
        source().manageLevels(entry);
    }

    void remapExpanded(Path oldFolder, Path newFolder)
    {
        Path oldNormalized = oldFolder.toAbsolutePath().normalize();
        Path newNormalized = newFolder.toAbsolutePath().normalize();
        Set<Path> updated = new HashSet<>();
        for (Path path : expandedFolders)
        {
            updated.add(path.startsWith(oldNormalized) ? newNormalized.resolve(oldNormalized.relativize(path)) : path);
        }
        expandedFolders.clear();
        expandedFolders.addAll(updated);
    }

    String folderLabel(Path folder)
    {
        return source().folderLabel(folder);
    }

    // ---- Drag & drop ----

    private final class RecentCell extends ListCell<Path>
    {
        RecentCell()
        {
            setOnMouseClicked(event -> {
                if (getItem() != null && event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2)
                {
                    openMap(getItem());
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
            String name = remote.remoteEntries.containsKey(path) ? remote.remoteEntries.get(path).name() : displayName(path);
            setText(name);
            setGraphic(playerMapBadge(path));
            setContentDisplay(ContentDisplay.RIGHT);
            Path current = currentMapFile();
            boolean open = current != null && current.toAbsolutePath().normalize().equals(path);
            setTooltip(previewTooltip(name + (open ? " (open)" : "") + "\nDouble-click to open",
                                      thumbnailFor(path)));
            pseudoClassStateChanged(OPEN_MAP, open);
        }
    }

    private final class LibraryCell extends TreeCell<Entry>
    {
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

        LibraryCell()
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
            addEventFilter(MouseEvent.MOUSE_PRESSED, event -> {
                if (event.getButton() == MouseButton.SECONDARY && getTreeItem() != null
                        && tree.getSelectionModel().getSelectedItems().contains(getTreeItem()))
                {
                    tree.requestFocus();
                    event.consume();
                }
            });
            setOnMouseClicked(event -> {
                Entry entry = getItem();
                if (entry != null && entry.isMap() && event.getButton() == MouseButton.PRIMARY
                        && event.getClickCount() == 2)
                {
                    openMap(entry.mapFile());
                    event.consume();
                }
            });
            setOnContextMenuRequested(event -> {
                if (openMenu != null)
                {
                    openMenu.hide();
                }
                if (getTreeItem() != null && !tree.getSelectionModel().getSelectedItems().contains(getTreeItem()))
                {
                    tree.getSelectionModel().clearSelection();
                    tree.getSelectionModel().select(getTreeItem());
                }
                else if (isEmpty())
                {
                    tree.getSelectionModel().clearSelection();
                }
                openMenu = contextMenu.buildMenu(isEmpty() ? null : getItem());
                openMenu.show(this, event.getScreenX(), event.getScreenY());
                event.consume();
            });

            setOnDragDetected(event -> {
                Entry entry = getItem();
                if (!dragDrop.canStartLibraryDrag(entry, event.getButton()))
                {
                    return;
                }
                dragDrop.draggedEntries = dragDrop.draggedSelection(getTreeItem());
                if (dragDrop.draggedEntries.isEmpty())
                {
                    return;
                }
                Dragboard dragboard = startDragAndDrop(TransferMode.MOVE);
                ClipboardContent content = new ClipboardContent();
                content.putString(entry.path().toString());
                dragboard.setContent(content);
                if (dragDrop.draggedEntries.size() > 1)
                {
                    Label count = new Label(dragDrop.draggedEntries.size() + " items");
                    count.setStyle("-fx-background-color: #3d3424; -fx-text-fill: white; -fx-padding: 4 10;"
                                           + " -fx-background-radius: 10;");
                    dragboard.setDragView(count.snapshot(null, null));
                }
                else
                {
                    dragboard.setDragView(snapshot(null, null));
                }
                event.consume();
            });
            setOnDragOver(event -> {
                if (dragDrop.draggedEntries != null && dragDrop.dropAction(dragDrop.draggedEntries, isEmpty() ? null : getItem()) != null)
                {
                    event.acceptTransferModes(TransferMode.MOVE);
                }
                event.consume();
            });
            setOnDragEntered(event -> {
                DropAction action = dragDrop.draggedEntries == null ? null : dragDrop.dropAction(dragDrop.draggedEntries, isEmpty() ? null : getItem());
                if (action == DropAction.MOVE)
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
                    dropBadge.setIconCode(action == DropAction.MERGE_MULTILEVEL ? MaterialDesignC.CALL_MERGE
                                                                                : MaterialDesignL.LAYERS_PLUS);
                    dropBadge.setVisible(true);
                    setText(getItem().name() + "  —  " + dropHint(action, dragDrop.draggedEntries, getItem()));
                }
            });
            setOnDragExited(event -> {
                pseudoClassStateChanged(DROP_TARGET, false);
                clearMergeMark();
                autoExpand.stop();
            });
            setOnDragDropped(event -> {
                boolean success = false;
                if (dragDrop.draggedEntries != null)
                {
                    java.util.List<Entry> dragged = dragDrop.draggedEntries;
                    Entry targetEntry = isEmpty() ? null : getItem();
                    DropAction action = dragDrop.dropAction(dragged, targetEntry);
                    if (action == DropAction.MOVE)
                    {
                        dragDrop.moveAll(dragged, dragDrop.dropFolder(targetEntry));
                        success = true;
                    }
                    else if (action != null)
                    {
                        clearMergeMark();
                        java.util.List<Entry> others = othersThan(dragged, targetEntry);
                        // After the drag gesture has finished: the host opens a modal dialog.
                        Platform.runLater(() -> {
                            if (!remote.dispatchRemote("drop", others, targetEntry.path()))
                                host.dropMapOnMap(others, targetEntry);
                        });
                        success = true;
                    }
                }
                event.setDropCompleted(success);
                event.consume();
            });
            setOnDragDone(event -> dragDrop.draggedEntries = null);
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
                pseudoClassStateChanged(OPEN_MAP, isOpenMap(entry));
                Image image = thumbnailFor(entry.mapFile());
                thumbnailView.setImage(image);
                placeholder.setVisible(image == null);
                boolean multiLevel = entry.isMultiLevel();
                multiLevelBadge.setVisible(multiLevel);
                String kind = "";
                if (multiLevel)
                {
                    int levels = levelCount(entry.mapFile());
                    kind = "\nMultilevel map" + (levels > 0 ? " · " + levels + (levels == 1 ? " level" : " levels") : "");
                }
                setTooltip(previewTooltip(entry.name() + (isOpenMap(entry) ? " (open)" : "") + kind
                                                  + "\nDouble-click to open", image));
                Label playerBadge = playerMapBadge(entry.mapFile());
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
            if (isRoot(item.getValue()))
            {
                icon.setIconCode(MaterialDesignF.FOLDER_HOME_OUTLINE);
            }
            else
            {
                icon.setIconCode(item.isExpanded() ? MaterialDesignF.FOLDER_OPEN_OUTLINE : MaterialDesignF.FOLDER_OUTLINE);
            }
        }
    }
}
