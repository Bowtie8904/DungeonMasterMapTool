package dmmt.app;

import dmmt.log.Log;
import dmmt.model.DmProject;
import dmmt.model.MultiLevelManifest;
import dmmt.model.Tuning;
import dmmt.remote.RemoteHostingController;
import dmmt.remote.RemoteConnectionController;
import dmmt.ui.RemoteSessionPanel;
import dmmt.service.BatchImportService;
import dmmt.service.DuplicateCheckService;
import dmmt.service.MapExportService;
import dmmt.service.MapLibraryService;
import dmmt.service.MapTagService;
import dmmt.service.MultiLevelService;
import dmmt.service.RecentMaps;
import dmmt.ui.Dialogs;
import dmmt.ui.DuplicateMapsDialog;
import dmmt.fx.Icons;
import dmmt.ui.MapBrowser;
import dmmt.ui.MapBrowserHost;
import dmmt.ui.MapLocationDialog;
import dmmt.ui.BusyWork;
import dmmt.ui.MapTagsDialog;
import dmmt.ui.ProgressRelay;
import javafx.application.Platform;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Tooltip;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import org.kordamp.ikonli.materialdesign2.MaterialDesignA;
import org.kordamp.ikonli.materialdesign2.MaterialDesignE;
import org.kordamp.ikonli.materialdesign2.MaterialDesignF;
import org.kordamp.ikonli.materialdesign2.MaterialDesignL;
import org.kordamp.ikonli.materialdesign2.MaterialDesignM;
import org.kordamp.ikonli.materialdesign2.MaterialDesignS;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import dmmt.render.ImagePyramidStore;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import dmmt.ui.PartyDock;
import dmmt.ui.TokenBrowser;
import java.util.concurrent.CompletableFuture;
import javafx.stage.Window;

/**
 * The map library sidebar and its actions: the map and token browsers, the browser host, importing dd2vtt maps
 * (single, folder and batch, with duplicate checks), exporting, rotating and tagging maps, and the remembered
 * import directory.
 * <p>Runs on the JavaFX application thread; imports and exports run in the background.
 */
final class LibraryActions {
    private static final Log LOG = Log.of(LibraryActions.class);
    private final DungeonMasterMapToolApplication app;
    VBox librarySidebar;
    ToggleButton tokenBrowserToggle;
    ToggleButton encounterBrowserToggle;
    ToggleButton mapBrowserToggle;

    LibraryActions(DungeonMasterMapToolApplication app) {
        this.app = app;
    }

    VBox createLibrarySidebar() {
        app.mapBrowser = new MapBrowser(app.mapLibrary, createBrowserHost(), new RecentMaps(app.preferences));
        app.mapBrowser.addAction(app.autoSave.createAutoSaveMenu());
        app.tokenBrowser = new TokenBrowser(app.tokenLibrary, app.tokenEditing::tokenDefinitionChanged);
        app.encounterBrowser = new TokenBrowser(app.tokenLibrary, app.tokenEditing::tokenDefinitionChanged,
                TokenBrowser.Mode.ENCOUNTER, app.encounter.browserHooks());
        mapBrowserToggle = new ToggleButton("Maps");
        mapBrowserToggle.setGraphic(Icons.icon(MaterialDesignM.MAP_OUTLINE));
        tokenBrowserToggle = new ToggleButton("Tokens");
        tokenBrowserToggle.setGraphic(Icons.icon(MaterialDesignA.ACCOUNT_CIRCLE_OUTLINE));
        encounterBrowserToggle = new ToggleButton("Encounter");
        encounterBrowserToggle.setGraphic(Icons.icon(MaterialDesignS.SWORD_CROSS));
        app.sidebarTabs.sessionToggle = new ToggleButton("DM Link");
        app.sidebarTabs.sessionToggle.setGraphic(Icons.icon(MaterialDesignL.LAN_CONNECT));
        app.sidebarTabs.sessionToggle.getProperties().put("remote.lifecycle", true);
        createSessionPanel();
        app.sidebarTabs.onlineToggle = new ToggleButton("Online Play");
        app.sidebarTabs.onlineToggle.setGraphic(Icons.icon(MaterialDesignE.EARTH));
        app.onlinePlay.createOnlinePlay();
        ToggleGroup libraryTabs = new ToggleGroup();
        mapBrowserToggle.setToggleGroup(libraryTabs);
        tokenBrowserToggle.setToggleGroup(libraryTabs);
        encounterBrowserToggle.setToggleGroup(libraryTabs);
        app.sidebarTabs.sessionToggle.setToggleGroup(libraryTabs);
        app.sidebarTabs.onlineToggle.setToggleGroup(libraryTabs);
        mapBrowserToggle.setSelected(true);
        List<ToggleButton> allTabs = List.of(mapBrowserToggle, tokenBrowserToggle, encounterBrowserToggle,
                app.sidebarTabs.sessionToggle, app.sidebarTabs.onlineToggle);
        HBox tabs = new HBox();
        tabs.getChildren().addAll(allTabs);
        mapBrowserToggle.setTooltip(new Tooltip("Maps: the map library"));
        tokenBrowserToggle.setTooltip(new Tooltip("Tokens: image tokens"));
        encounterBrowserToggle.setTooltip(new Tooltip("Encounter: adversaries and environments"));
        app.sidebarTabs.sessionToggle.setTooltip(new Tooltip("DM Link: let another DM control this app over the LAN"));
        app.sidebarTabs.onlineToggle.setTooltip(new Tooltip("Online Play: campaigns, players and the browser session"));
        for (ToggleButton tab : allTabs) tab.setMinWidth(Region.USE_PREF_SIZE);
        // Five tabs do not fit with labels: only the selected tab shows its label and takes the free width.
        Runnable labelSelected = () -> {
            for (ToggleButton tab : allTabs) {
                boolean selected = tab.isSelected();
                tab.setContentDisplay(selected ? ContentDisplay.LEFT : ContentDisplay.GRAPHIC_ONLY);
                tab.getStyleClass().remove("library-icon-tab");
                if (!selected) tab.getStyleClass().add("library-icon-tab");
                tab.setMaxWidth(selected ? Double.MAX_VALUE : Region.USE_PREF_SIZE);
                HBox.setHgrow(tab, selected ? Priority.ALWAYS : Priority.NEVER);
            }
        };
        labelSelected.run();
        libraryTabs.selectedToggleProperty().addListener((obs, was, selected) -> labelSelected.run());
        tabs.getStyleClass().add("library-tabs");
        librarySidebar = new VBox(tabs, app.mapBrowser);
        librarySidebar.setPrefWidth(290);
        VBox.setVgrow(app.mapBrowser, Priority.ALWAYS);
        VBox.setVgrow(app.tokenBrowser, Priority.ALWAYS);
        VBox.setVgrow(app.encounterBrowser, Priority.ALWAYS);
        VBox.setVgrow(app.sessionScroll, Priority.ALWAYS);
        VBox.setVgrow(app.onlineScroll, Priority.ALWAYS);
        libraryTabs.selectedToggleProperty().addListener((obs, was, selected) -> {
            if (selected == null) {
                libraryTabs.selectToggle(mapBrowserToggle);
                return;
            }
            if (selected == mapBrowserToggle || selected == tokenBrowserToggle || selected == encounterBrowserToggle) {
                app.prefs.set(AppPreferences.LIBRARY_LAST_TAB, selected == tokenBrowserToggle ? "tokens"
                        : selected == encounterBrowserToggle ? "encounter" : "maps");
            }
            if (selected == app.sidebarTabs.onlineToggle) app.onlinePanel.show();
            librarySidebar.getChildren().set(1, selected == tokenBrowserToggle ? app.tokenBrowser
                    : selected == encounterBrowserToggle ? app.encounterBrowser
                    : selected == app.sidebarTabs.sessionToggle ? app.sessionScroll
                    : selected == app.sidebarTabs.onlineToggle ? app.onlineScroll : app.mapBrowser);
        });
        String lastTab = app.prefs.get(AppPreferences.LIBRARY_LAST_TAB);
        libraryTabs.selectToggle("tokens".equalsIgnoreCase(lastTab) ? tokenBrowserToggle
                : "encounter".equalsIgnoreCase(lastTab) ? encounterBrowserToggle : mapBrowserToggle);
        registerSidebarControls();
        app.leftColumn = new VBox(librarySidebar);
        app.leftColumn.getStyleClass().add("left-column");
        app.leftColumn.setPrefWidth(290);
        VBox.setVgrow(librarySidebar, Priority.ALWAYS);
        app.controls.applySectionVisibility();
        return librarySidebar;
    }

    /** The DM Link panel, connected to the remote session coordinator. */
    private void createSessionPanel() {
        app.sessionPanel = new RemoteSessionPanel(new RemoteSessionPanel.Actions() {
            @Override public RemoteHostingController host() { return app.remoteSession.remoteHostingController; }
            @Override public RemoteConnectionController client() { return app.remoteSession.remoteConnectionController; }
            @Override public CompletableFuture<RemoteHostingController.Details> start(
                    RemoteHostingController.Configuration configuration) {
                return app.remoteSession.startRemoteHosting(configuration);
            }
            @Override public void connect(RemoteConnectionController.Configuration configuration, String code) {
                app.remoteSession.connectRemoteSession(configuration, code);
            }
            @Override public void disconnect() { app.remoteSession.disconnectRemoteSession(); }
        }, app.remoteSession.defaultRemoteSessionStorage(), app.remoteSession.remoteSessionWorker());
        app.sessionScroll = new ScrollPane(app.sessionPanel);
        app.sessionScroll.setFitToWidth(true);
        app.sessionScroll.getStyleClass().add("session-scroll");
        app.sessionScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
    }

    /**
     * Registers the sidebar tabs, online play controls and rail buttons for visibility settings, and places the party
     * dock with its remembered pin and filter.
     */
    private void registerSidebarControls() {
        app.dmControlVisibility.register("tokens.browser", tokenBrowserToggle);
        app.dmControlVisibility.register("encounter.browser", encounterBrowserToggle);
        app.dmControlVisibility.register("session.browser", app.sidebarTabs.sessionToggle);
        app.dmControlVisibility.register("online.browser", app.sidebarTabs.onlineToggle);
        app.dmControlVisibility.register("online.chat", app.chatSection.railButton());
        app.dmControlVisibility.register("online.presets", app.controls.presetsButton);
        app.dmControlVisibility.register("online.measure", app.controls.dmSections.get("measure").railButton());
        app.dmControlVisibility.register("online.compendium", app.controls.compendiumButton);
        app.dmControlVisibility.register("online.files", app.controls.filesSection.railButton());
        app.dmControlVisibility.register("online.customEffects", app.controls.customEffectsButton);
        app.handoutsPanel.controls().forEach((id, node) -> app.dmControlVisibility.register(id, node));
        app.onlinePanel.controls().forEach((id, node) -> app.dmControlVisibility.register(id, node));
        app.dmControlVisibility.register("online.party", app.onlinePanel.partyDock().openToggle());
        app.dmControlVisibility.register("online.party.showDisabled", app.onlinePanel.partyDock().showDisabledToggle());
        if (app.fearOverlay != null) app.fearOverlay.controls().forEach((id, node) -> app.dmControlVisibility.register(id, node));
        app.tokenBrowser.controls().forEach((id, node) -> app.dmControlVisibility.register(id, node));
        app.encounterBrowser.controls().forEach((id, node) -> app.dmControlVisibility.register(id, node));
        PartyDock partyDock = app.onlinePanel.partyDock();
        partyDock.pinnedProperty().set(app.prefs.get(AppPreferences.PARTY_PINNED));
        partyDock.showDisabledProperty().set(app.prefs.get(AppPreferences.PARTY_SHOW_DISABLED));
        partyDock.pinnedProperty().addListener((obs, oldValue, value) ->
                app.prefs.set(AppPreferences.PARTY_PINNED, value));
        partyDock.showDisabledProperty().addListener((obs, oldValue, value) ->
                app.prefs.set(AppPreferences.PARTY_SHOW_DISABLED, value));
        app.controls.placePartyDock(partyDock);
    }

    MapBrowserHost createBrowserHost() {
        return new MapBrowserHost() {
            @Override
            public void newMap() {
                app.mapSession.handleNewMap();
            }

            @Override
            public void newMapIn(Path folder) {
                app.mapSession.handleNewMapIn(folder);
            }

            @Override
            public void importMap(Path suggestedFolder) {
                handleImportDd2vtt(suggestedFolder);
            }

            @Override
            public void importMapFolder(Path suggestedFolder) {
                handleImportDd2vttFolder(suggestedFolder);
            }

            @Override
            public void saveMap() {
                app.mapSession.handleSave();
            }

            @Override
            public void rotateMap(boolean clockwise) {
                rotateMapInPlace(clockwise);
            }

            @Override
            public void openMap(Path mapFile) {
                app.mapSession.openMapFromLibrary(mapFile);
            }

            @Override
            public Path currentMapFile() {
                return app.mapSession.openMapFile();
            }

            @Override
            public String currentLevelName() {
                MultiLevelManifest.Level level = app.mapSession.currentLevel();
                return level == null ? null : level.getName();
            }

            @Override
            public List<MapBrowser.PlayerLocation> playerLocations() {
                if (!app.onlineMaps.onlineHosted() || app.state.getProject() == null) return List.of();
                OnlineMapCoordinator.OnlinePlayerMap live = app.onlineMaps.currentOnlineMap();
                List<OnlineMapCoordinator.OnlinePlayerMap> maps = new ArrayList<>();
                if (app.onlineMaps.onlineMapOccupied(live.key(), live.key())) maps.add(live);
                for (OnlineMapCoordinator.ParkedOnlineMap entry : app.onlineMaps.onlinePlayerMaps.values()) maps.add(entry.map);
                List<MapBrowser.PlayerLocation> locations = new ArrayList<>();
                for (OnlineMapCoordinator.OnlinePlayerMap map : maps) {
                    if (map.target() == null) continue;
                    Path file = map.target().manifest() == null ? map.target().file() : map.target().manifest();
                    String names = app.onlineMaps.onlinePlayerMaps.isEmpty() ? "" : app.onlineMaps.onlinePlayerNamesOn(map.key(), live.key());
                    locations.add(new MapBrowser.PlayerLocation(file, map.levelName(), names));
                }
                return locations;
            }

            @Override
            public void importMultiLevelMap(Path suggestedFolder) {
                app.multiLevel.handleImportMultiLevel(suggestedFolder);
            }

            @Override
            public void mergeIntoMultiLevelMap(List<MapLibraryService.Entry> maps) {
                app.multiLevel.handleMergeIntoMultiLevel(maps);
            }

            @Override
            public void manageLevels(Path manifestFile) {
                app.multiLevel.handleManageLevels(manifestFile);
            }

            @Override
            public void manageTags(List<MapLibraryService.Entry> maps) {
                handleManageTags(maps);
            }

            @Override
            public void exportMaps(List<MapLibraryService.Entry> maps) {
                handleExportMaps(maps);
            }

            @Override
            public void dropMapOnMap(List<MapLibraryService.Entry> dragged, MapLibraryService.Entry target) {
                app.multiLevel.handleDropMapOnMap(dragged, target);
            }

            @Override
            public void dissolveMultiLevel(Path manifestFile) {
                app.multiLevel.handleDissolveMultiLevel(manifestFile);
            }

            @Override
            public void runLibraryOperation(String busyMessage, Path affectedPath, MapBrowser.LibraryOperation operation,
                                            Consumer<MapLibraryService.Result> onDone) {
                app.mapSession.runLibraryOperation(busyMessage, affectedPath, operation, onDone);
            }
        };
    }

    void rotateMapInPlace(boolean clockwise) {
        if (clockwise) {
            app.editorHistory.execute("Rotate map right",
                    () -> app.rotationService.rotateClockwise(app.state.getProject()),
                    () -> app.rotationService.rotateCounterClockwise(app.state.getProject()));
            app.status("Rotated map 90° clockwise.");
        } else {
            app.editorHistory.execute("Rotate map left",
                    () -> app.rotationService.rotateCounterClockwise(app.state.getProject()),
                    () -> app.rotationService.rotateClockwise(app.state.getProject()));
            app.status("Rotated map 90° counter-clockwise.");
        }
    }

    record TagDialogData(List<String> tags, List<String> known) {
    }

    void handleManageTags(List<MapLibraryService.Entry> maps) {
        MapTagService tags = new MapTagService(app.mapLibrary, app.projectService);
        app.background.run("Loading tags...", "Could not read map tags: ", () ->
                new TagDialogData(maps.size() == 1 ? tags.readTags(maps.getFirst().mapFile()) : List.of(),
                        tags.knownTags()), data -> {
            Optional<MapTagsDialog.Result> edited = MapTagsDialog.show(app.primaryStage, maps.getFirst().name(),
                    maps.size(), maps.getFirst().isMultiLevel(), data.tags(), data.known());
            if (edited.isEmpty() || (edited.get().additions().isEmpty() && edited.get().removals().isEmpty())) {
                return;
            }
            MapTagsDialog.Result changes = edited.get();
            Path openFile = app.state.getProjectFile();
            DmProject openProject = app.state.getProject();
            Path affected = openFile == null ? null : maps.stream()
                    .filter(map -> openFile.toAbsolutePath().normalize().startsWith(map.path().toAbsolutePath().normalize()))
                    .map(MapLibraryService.Entry::path).findFirst().orElse(null);
            List<String> liveTags = new ArrayList<>();
            app.mapSession.runLibraryOperation("Updating tags...", affected, () -> {
                tags.updateTags(maps.stream().map(MapLibraryService.Entry::mapFile).toList(),
                        changes.additions(), changes.removals());
                if (affected != null) {
                    liveTags.addAll(tags.readTags(openFile));
                }
                return new MapLibraryService.Result(Map.of(), null);
            }, result -> {
                if (affected != null && app.state.getProject() == openProject) {
                    boolean clean = !app.mapSession.hasUnsavedChanges();
                    app.state.getProject().getMap().setTags(new ArrayList<>(liveTags));
                    if (clean) {
                        app.mapSession.savedFingerprint = app.mapSession.fingerprintOrNull(app.state.getProject());
                    }
                }
                app.mapBrowser.refresh();
                app.status("Updated tags for " + (maps.size() == 1 ? maps.getFirst().name() : maps.size() + " maps") + ".");
            });
        });
    }

    void handleExportMaps(List<MapLibraryService.Entry> maps) {
        if (app.remoteWorkspace.remoteWorkspaceReplica != null) {
            app.mapBrowser.remoteExportMaps();
            return;
        }
        if (maps.isEmpty()) {
            return;
        }
        FileChooser chooser = new FileChooser();
        chooser.setTitle(maps.size() == 1 ? "Export map" : "Export " + maps.size() + " maps");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("DMMT map pack", "*" + MapExportService.EXTENSION));
        chooser.setInitialFileName((maps.size() == 1 ? maps.getFirst().name() : "Maps") + MapExportService.EXTENSION);
        applyInitialImportDirectory(chooser);
        File chosen = chooser.showSaveDialog(app.primaryStage);
        if (chosen == null) {
            return;
        }
        Path target = chosen.toPath();
        if (!MapExportService.isPackFile(target)) {
            target = target.resolveSibling(target.getFileName() + MapExportService.EXTENSION);
        }
        rememberImportDirectory(target.getParent());
        Path exportTarget = target;
        Path openFile = app.state.getProjectFile();
        Path affected = openFile == null ? null : maps.stream()
                .filter(map -> openFile.toAbsolutePath().normalize().startsWith(map.path().toAbsolutePath().normalize()))
                .map(MapLibraryService.Entry::path).findFirst().orElse(null);
        MapExportService exporter = new MapExportService(app.mapLibrary);
        ProgressRelay progress = ProgressRelay.onFx(app::statusProgress);
        app.mapSession.runLibraryOperation("Exporting maps...", affected, () -> {
            exporter.export(maps, exportTarget, (index, total, name) ->
                    progress.step(index, total, "Exporting " + index + "/" + total + ": " + name + "..."));
            return new MapLibraryService.Result(Map.of(), null);
        }, result -> app.status("Exported " + (maps.size() == 1 ? maps.getFirst().name() : maps.size() + " maps")
                + " to " + exportTarget.getFileName() + "."));
    }

    void handleImportDd2vtt(Path suggestedFolder) {
        if (app.remoteWorkspace.remoteWorkspaceReplica != null) {
            app.mapBrowser.remoteImportMaps();
            return;
        }
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Select maps to import");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Maps (Universal VTT, exported)",
                "*.dd2vtt", "*.uvtt", "*" + MapExportService.EXTENSION));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Universal VTT", "*.dd2vtt", "*.uvtt"));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Exported maps", "*" + MapExportService.EXTENSION));
        applyInitialImportDirectory(chooser);
        List<File> selected = chooser.showOpenMultipleDialog(app.primaryStage);
        if (selected == null || selected.isEmpty()) {
            return;
        }
        rememberImportDirectory(selected.get(0).toPath().getParent());
        List<Path> sources = filterOutDuplicates(app.primaryStage, selected.stream().map(File::toPath).toList());
        if (sources == null) {
            return;
        }
        if (sources.isEmpty()) {
            app.status("Nothing to import: every selected file is already in the library.");
            return;
        }
        if (sources.size() > 1 || MapExportService.isPackFile(sources.get(0))) {
            importBatch(sources, suggestedFolder);
            return;
        }
        Path sourcePath = sources.get(0);
        String sourceName = sourcePath.getFileName().toString();

        Optional<MapLocationDialog.Selection> selection = MapLocationDialog.show(app.primaryStage, app.mapLibrary,
                "Import map", MaterialDesignF.FILE_IMPORT_OUTLINE, "Import",
                MapLibraryService.stripExtension(sourceName), suggestedFolder);
        if (selection.isEmpty()) {
            return;
        }
        MapLocationDialog.Selection target = selection.get();
        app.mapSession.leaveCurrentMap(() -> {
            if (app.state.isIoBusy()) {
                app.status("Still working on the previous file operation.");
                return;
            }
            ImagePyramidStore.Viewport dm = MapSessionController.imageViewport(app.mapView.dmBaseCanvas);
            ImagePyramidStore.Viewport player = MapSessionController.imageViewport(app.playerWindow.playerBaseCanvas);
            app.mapSession.setMapLoading(true, "Importing " + sourceName + "...");
            app.background.run("Importing " + sourceName + "...", "Import failed: ", () -> {
                Path targetPath = app.mapLibrary.newMapFile(target.folder(), target.name());
                Path projectDir = targetPath.getParent();
                Files.createDirectories(projectDir);
                try {
                    DmProject imported = app.dd2vttImportService.importToProject(sourcePath, projectDir);
                    new MapTagService(app.mapLibrary, app.projectService).applyKnownTags(imported, sourcePath);
                    app.projectService.save(targetPath, imported);
                    return app.mapSession.prepareLoadedProject(imported, targetPath, null, dm, player);
                } catch (IOException | RuntimeException ex) {
                    try {
                        MapLibraryService.deleteRecursive(projectDir);
                    } catch (IOException cleanup) {
                        LOG.warn("Could not remove the partly imported map folder {}", projectDir, cleanup);
                    }
                    throw ex;
                }
            }, loaded -> {
                try {
                    ImagePyramidStore.shared().adopt(loaded.images());
                    app.switchProject(loaded.project(), loaded.file());
                    app.mapBrowser.refresh();
                    app.mapBrowser.select(loaded.file());
                    app.status("Imported " + sourceName + " as " + MapBrowser.displayName(loaded.file()) + ".");
                } finally {
                    app.mapSession.setMapLoading(false, null);
                }
            }, ex -> app.mapSession.setMapLoading(false, null));
        });
    }

    /**
     * Compares {@code sources} against the library's original file names (see {@link DuplicateCheckService}) and,
     * if any match, applies {@code import.duplicateBehavior}: {@code always}/{@code never} silently keep/drop every
     * duplicate, {@code ask} (default) shows {@link DuplicateMapsDialog} to decide which of them to still import.
     * Returns the filtered list (non-duplicates are always kept), or {@code null} if the user cancelled the whole
     * import.
     */
    List<Path> filterOutDuplicates(Window owner, List<Path> sources) {
        if (app.duplicateCheckService == null || sources.isEmpty()) {
            return sources;
        }
        List<Path> duplicates;
        DuplicateCheckService checker = app.duplicateCheckService;
        try {
            // Scanning a large library takes a while; the window waits with a busy card instead of freezing.
            duplicates = BusyWork.await(owner, "Checking for duplicates", "Scanning the map library...",
                    progress -> checker.findDuplicates(sources));
        } catch (RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            return sources;
        }
        if (duplicates.isEmpty()) {
            return sources;
        }
        String behavior = Tuning.IMPORT_DUPLICATE_BEHAVIOR.get();
        if ("always".equalsIgnoreCase(behavior)) {
            return sources;
        }
        if ("never".equalsIgnoreCase(behavior)) {
            Set<Path> duplicateSet = new HashSet<>(duplicates);
            return sources.stream().filter(source -> !duplicateSet.contains(source)).toList();
        }
        Optional<DuplicateMapsDialog.Result> decision = DuplicateMapsDialog.show(owner, duplicates);
        if (decision.isEmpty()) {
            return null;
        }
        Set<Path> accepted = decision.get().accepted();
        List<Path> filtered = new ArrayList<>();
        for (Path source : sources) {
            if (!duplicates.contains(source) || accepted.contains(source)) {
                filtered.add(source);
            }
        }
        return filtered;
    }

    void handleImportDd2vttFolder(Path suggestedFolder) {
        if (app.remoteWorkspace.remoteWorkspaceReplica != null) {
            app.mapBrowser.remoteImportFolder();
            return;
        }
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle("Select a folder with maps to import");
        applyInitialImportDirectory(chooser);
        File folder = chooser.showDialog(app.primaryStage);
        if (folder == null) {
            return;
        }
        rememberImportDirectory(folder.toPath());
        List<Path> maps;
        try {
            maps = BusyWork.await(app.primaryStage, "Finding maps", "Scanning " + folder.getName() + " for maps...",
                    progress -> BatchImportService.findMaps(folder.toPath()));
        } catch (RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            app.statusFailure("Could not read the folder: " + ex.getMessage(), ex);
            return;
        }
        if (maps.isEmpty()) {
            Dialogs.error(app.primaryStage, "No maps found", "The folder \"" + folder.getName()
                    + "\" (including its sub-folders) contains no .dd2vtt, .uvtt or .dmmpack files.");
            return;
        }
        List<Path> filtered = filterOutDuplicates(app.primaryStage, maps);
        if (filtered == null) {
            return;
        }
        if (filtered.isEmpty()) {
            app.status("Nothing to import: every map found is already in the library.");
            return;
        }
        importBatch(filtered, suggestedFolder, folder.toPath());
    }

    void importBatch(List<Path> sources, Path suggestedFolder) {
        importBatch(sources, suggestedFolder, null);
    }

    /**
     * {@code sourceRoot} is the chosen folder for a folder import (its sub-folder structure is re-created in the
     * library, empty sub-folders are skipped), or {@code null} for a flat multi-file selection.
     */
    void importBatch(List<Path> sources, Path suggestedFolder, Path sourceRoot) {
        Optional<Path> target = MapLocationDialog.showFolder(app.primaryStage, app.mapLibrary,
                "Import " + sources.size() + " maps", MaterialDesignF.FILE_IMPORT_OUTLINE, "Import", suggestedFolder);
        if (target.isEmpty()) {
            return;
        }
        BatchImportService batch = new BatchImportService(app.mapLibrary, app.projectService, app.dd2vttImportService);
        ProgressRelay progress = ProgressRelay.onFx(app::statusProgress);
        app.background.run("Importing " + sources.size() + " maps...", "Import failed: ", () -> batch.importAll(
                sources, target.get(), sourceRoot,
                (index, total, name) -> progress.step(index, total, "Importing " + index + "/" + total + ": " + name + "...")),
                result -> {
                    app.mapBrowser.refresh();
                    if (!result.imported().isEmpty()) {
                        app.mapBrowser.select(result.imported().get(0));
                    }
                    int multiLevel = (int) result.imported().stream().filter(MultiLevelService::isMultiLevelFile).count();
                    int failed = result.failures().size();
                    int importedFiles = result.imported().size();
                    app.status("Imported " + importedFiles + (failed == 0 ? " maps" : " of " + result.total() + " files")
                            + (multiLevel == 0 ? "." : " (" + multiLevel + (multiLevel == 1 ? " multilevel map" : " multilevel maps")
                            + " from files numbered like levels)."));
                    if (!result.failures().isEmpty()) {
                        StringBuilder text = new StringBuilder();
                        for (BatchImportService.Failure failure : result.failures()) {
                            text.append(failure.source().getFileName()).append(": ").append(failure.reason()).append('\n');
                        }
                        Dialogs.error(app.primaryStage, result.failures().size() + " maps could not be imported",
                                text.toString().trim());
                    }
                });
    }

    void applyInitialImportDirectory(FileChooser chooser) {
        lastImportDirectory().ifPresent(chooser::setInitialDirectory);
    }

    void applyInitialImportDirectory(DirectoryChooser chooser) {
        lastImportDirectory().ifPresent(chooser::setInitialDirectory);
    }

    Optional<File> lastImportDirectory() {
        String lastImportDirectory = app.prefs.get(AppPreferences.LAST_IMPORT_DIRECTORY);
        if (lastImportDirectory == null || lastImportDirectory.isBlank()) {
            return Optional.empty();
        }
        File dir = Path.of(lastImportDirectory).toFile();
        return dir.exists() && dir.isDirectory() ? Optional.of(dir) : Optional.empty();
    }

    void rememberImportDirectory(Path directory) {
        if (directory == null) {
            return;
        }
        app.prefs.set(AppPreferences.LAST_IMPORT_DIRECTORY, directory.toAbsolutePath().normalize().toString());
    }

    boolean isImageFile(File file) {
        String name = file.getName().toLowerCase(Locale.ROOT);
        return name.endsWith(".png") || name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".webp");
    }
}
