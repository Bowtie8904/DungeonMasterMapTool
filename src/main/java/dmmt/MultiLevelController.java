package dmmt;

import dmmt.model.DmProject;
import dmmt.model.MultiLevelManifest;
import dmmt.service.MapLibraryService;
import dmmt.service.MultiLevelService;
import dmmt.ui.Dialogs;
import dmmt.ui.Icons;
import dmmt.ui.LevelListDialog;
import dmmt.ui.LevelPreviewCache;
import dmmt.ui.MapBrowser;
import dmmt.ui.MapLocationDialog;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Tooltip;
import javafx.scene.control.Label;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignA;
import org.kordamp.ikonli.materialdesign2.MaterialDesignL;
import org.kordamp.ikonli.materialdesign2.MaterialDesignP;
import javafx.scene.image.Image;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.stage.FileChooser;
import javafx.util.Duration;
import dmmt.render.ImagePyramidStore;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import javafx.scene.control.ListCell;
import javafx.stage.Window;
import javafx.util.StringConverter;

/**
 * Multilevel maps: the level switcher, stepping between levels, importing, merging, dissolving and managing levels,
 * and dropping maps onto maps.
 * <p>Runs on the JavaFX application thread; level changes run in the background through {@code runLevelChange}.
 */
final class MultiLevelController {
    private final DungeonMasterMapToolApplication app;
    HBox levelSwitcher;
    ComboBox<MultiLevelManifest.Level> levelSelector;
    Button levelDownButton;
    Button levelUpButton;
    Label levelPositionLabel;
    boolean syncingLevelSelector;
    final LevelPreviewCache levelPreviews;

    MultiLevelController(DungeonMasterMapToolApplication app) {
        this.app = app;
        this.levelPreviews = new LevelPreviewCache(app.projectService);
    }

    HBox createLevelSwitcher() {
        FontIcon icon = Icons.icon(MaterialDesignL.LAYERS_TRIPLE_OUTLINE);
        icon.getStyleClass().add("level-switcher-icon");
        levelDownButton = Icons.button(MaterialDesignA.ARROW_DOWN_BOLD, "One level down (Page Down)", () -> stepLevel(-1));
        levelUpButton = Icons.button(MaterialDesignA.ARROW_UP_BOLD, "One level up (Page Up)", () -> stepLevel(1));
        levelSelector = new ComboBox<>();
        levelSelector.setConverter(new StringConverter<>() {
            @Override
            public String toString(MultiLevelManifest.Level level) {
                return level == null ? "" : level.getName();
            }

            @Override
            public MultiLevelManifest.Level fromString(String name) {
                return levelSelector.getItems().stream().filter(level -> level.getName().equals(name))
                        .findFirst().orElse(null);
            }
        });
        levelSelector.getStyleClass().add("level-selector");
        levelSelector.setPrefWidth(190);
        levelSelector.setVisibleRowCount(12);
        Icons.tooltip(levelSelector, "Go to a level (lowest level at the top)");
        levelSelector.setCellFactory(view -> new ListCell<>() {
            @Override
            protected void updateItem(MultiLevelManifest.Level item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.getName());
                if (empty || item == null || app.state.getMultiLevelFile() == null) {
                    setTooltip(null);
                    return;
                }
                Image preview = levelPreviews.get(MultiLevelService.levelFile(app.state.getMultiLevelFile(), item), () -> {
                    if (getItem() == item) {
                        updateItem(item, false);
                    }
                });
                Tooltip tooltip = MapBrowser.previewTooltip(item.getName()
                        + (item.getId().equals(app.state.getCurrentLevelId()) ? " (open)" : ""), preview);
                tooltip.setShowDelay(Duration.millis(250));
                setTooltip(tooltip);
            }
        });
        levelSelector.setButtonCell(new ListCell<>() {
            @Override
            protected void updateItem(MultiLevelManifest.Level item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.getName());
            }
        });
        levelSelector.setOnAction(event -> {
            MultiLevelManifest.Level level = levelSelector.getValue();
            if (!syncingLevelSelector && level != null && !level.getId().equals(app.state.getCurrentLevelId())) {
                switchLevel(level.getId());
            }
        });
        levelPositionLabel = new Label();
        levelPositionLabel.getStyleClass().add("level-position");
        Button manage = Icons.button(MaterialDesignP.PENCIL_OUTLINE, "Manage levels: add, remove, rename, reorder",
                () -> {
                    if (app.remoteWorkspace.remoteWorkspaceReplica != null) {
                        app.mapBrowser.remoteManageCurrentLevels();
                        return;
                    }
                    if (app.state.getMultiLevelFile() != null) {
                        handleManageLevels(app.state.getMultiLevelFile());
                    }
                });
        app.extraApiControls.put("levels.down", levelDownButton);
        app.extraApiControls.put("levels.up", levelUpButton);
        app.extraApiControls.put("levels.manage", manage);
        app.extraApiControls.put("levels.select", levelSelector);
        HBox box = new HBox(6, icon, levelSelector, levelDownButton, levelUpButton, levelPositionLabel, manage);
        box.setAlignment(Pos.CENTER_LEFT);
        box.getStyleClass().add("level-switcher");
        box.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        box.setVisible(false);
        return box;
    }

    /** Shows the level switcher for multilevel maps with at least two levels and syncs it with the open level. */
    void updateLevelSwitcher() {
        if (levelSwitcher == null) {
            return;
        }
        if (app.remoteWorkspace.remoteWorkspaceReplica != null && app.mapBrowser != null) {
            var levels = app.mapBrowser.remoteLevels();
            int index = -1;
            for (int i = 0; i < levels.size(); i++) {
                if (levels.get(i).id().equals(app.mapBrowser.remoteCurrentLevelId())) index = i;
            }
            syncingLevelSelector = true;
            try {
                levelSelector.getItems().setAll(levels.stream().map(level ->
                        MultiLevelManifest.Level.builder().id(level.id()).name(level.name()).build()).toList());
                levelSelector.getSelectionModel().select(index);
            } finally {
                syncingLevelSelector = false;
            }
            levelSwitcher.setVisible(levels.size() >= 2);
            levelDownButton.setDisable(index <= 0);
            levelUpButton.setDisable(index < 0 || index >= levels.size() - 1);
            levelPositionLabel.setText(index < 0 ? "" : (index + 1) + " / " + levels.size());
            return;
        }
        List<MultiLevelManifest.Level> levels = app.state.getMultiLevelManifest() == null ? List.of() : app.state.getMultiLevelManifest().getLevels();
        levelSwitcher.setVisible(app.state.getMultiLevelFile() != null && levels.size() >= 2);
        int index = app.state.getMultiLevelManifest() == null ? -1 : app.state.getMultiLevelManifest().indexOf(app.state.getCurrentLevelId());
        syncingLevelSelector = true;
        try {
            levelSelector.getItems().setAll(levels);
            levelSelector.getSelectionModel().select(index);
        } finally {
            syncingLevelSelector = false;
        }
        levelDownButton.setDisable(index <= 0);
        levelUpButton.setDisable(index < 0 || index >= levels.size() - 1);
        levelPositionLabel.setText(index < 0 ? "" : (index + 1) + " / " + levels.size());
    }

    /** {@code +1} goes one level up, {@code -1} one level down. */
    void stepLevel(int delta) {
        if (app.remoteWorkspace.remoteWorkspaceReplica != null && app.mapBrowser != null) {
            var levels = app.mapBrowser.remoteLevels();
            for (int i = 0; i < levels.size(); i++) {
                if (levels.get(i).id().equals(app.mapBrowser.remoteCurrentLevelId())) {
                    int next = i + delta;
                    if (next >= 0 && next < levels.size()) switchLevel(levels.get(next).id());
                    else app.status(delta > 0 ? "This is the highest level." : "This is the lowest level.");
                    return;
                }
            }
            return;
        }
        if (app.state.getMultiLevelManifest() == null) {
            return;
        }
        List<MultiLevelManifest.Level> levels = app.state.getMultiLevelManifest().getLevels();
        int index = app.state.getMultiLevelManifest().indexOf(app.state.getCurrentLevelId()) + delta;
        if (index < 0 || index >= levels.size()) {
            app.status(delta > 0 ? "This is the highest level." : "This is the lowest level.");
            return;
        }
        switchLevel(levels.get(index).getId());
    }

    void switchLevel(String levelId) {
        if (app.remoteWorkspace.remoteWorkspaceReplica != null) {
            app.mapBrowser.remoteOpenLevel(levelId);
            return;
        }
        if (app.state.getMultiLevelFile() == null) {
            return;
        }
        app.textEditing.commitTextEdit();
        app.mapSession.switchToMap(app.state.getMultiLevelFile(), levelId);
    }

    List<Path> pickDd2vttFiles(Window owner) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Select the levels (DD2VTT)");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Universal VTT", "*.dd2vtt", "*.uvtt"));
        app.library.applyInitialImportDirectory(chooser);
        List<File> selected = chooser.showOpenMultipleDialog(owner);
        if (selected == null || selected.isEmpty()) {
            return List.of();
        }
        app.library.rememberImportDirectory(selected.get(0).toPath().getParent());
        List<Path> filtered = app.library.filterOutDuplicates(owner, selected.stream().map(File::toPath).toList());
        return filtered == null ? List.of() : filtered;
    }

    void handleImportMultiLevel(Path suggestedFolder) {
        if (app.remoteWorkspace.remoteWorkspaceReplica != null) {
            app.mapBrowser.remoteImportMultiLevelMap();
            return;
        }
        List<Path> files = new ArrayList<>(pickDd2vttFiles(app.primaryStage));
        if (files.isEmpty()) {
            return;
        }
        files.sort((a, b) -> MultiLevelService.NATURAL_ORDER.compare(LevelListDialog.stem(a), LevelListDialog.stem(b)));
        List<String> stems = files.stream().map(LevelListDialog::stem).toList();
        List<String> names = MultiLevelService.defaultLevelNames(stems);
        List<LevelListDialog.Row> rows = new ArrayList<>();
        for (int i = 0; i < files.size(); i++) {
            rows.add(new LevelListDialog.Row(new MultiLevelService.Dd2vtt(files.get(i)), names.get(i),
                    "Import " + files.get(i).getFileName()));
        }
        Optional<LevelListDialog.Result> plan = LevelListDialog.show(app.primaryStage, app.mapLibrary,
                "Import multilevel map", "Order the levels — the lowest level is at the top",
                MaterialDesignL.LAYERS_PLUS, "Next", rows, false, this::pickDd2vttFiles);
        if (plan.isEmpty() || plan.get().plan().isEmpty()) {
            return;
        }
        Path folder = suggestedFolder != null ? suggestedFolder : app.mapLibrary.getRoot();
        Optional<MapLocationDialog.Selection> selection = MapLocationDialog.show(app.primaryStage, app.mapLibrary,
                "Import multilevel map", MaterialDesignL.LAYERS_PLUS, "Import",
                unusedMapName(folder, MultiLevelService.commonName(stems)), suggestedFolder);
        if (selection.isEmpty()) {
            return;
        }
        MapLocationDialog.Selection target = selection.get();
        List<MultiLevelService.PlanItem> items = plan.get().plan();
        app.mapSession.leaveCurrentMap(() -> runLevelChange("Creating multilevel map...", "Could not create the multilevel map", true,
                (levels, progress) -> levels.create(target.folder(), target.name(), items, progress),
                result -> "Created the multilevel map " + MapBrowser.displayName(result.manifestFile()) + " with "
                        + items.size() + " levels."));
    }

    void handleMergeIntoMultiLevel(List<MapLibraryService.Entry> maps) {
        handleMergeIntoMultiLevel(maps, null, true);
    }

    /**
     * Creates a multilevel map from library maps; {@code folder} is where it goes ({@code null}: the first map's
     * folder). {@code sortByName} orders the maps by name, else they keep the given order (lowest first).
     */
    void handleMergeIntoMultiLevel(List<MapLibraryService.Entry> maps, Path folder, boolean sortByName) {
        if (maps.isEmpty()) {
            return;
        }
        List<MapLibraryService.Entry> sorted = new ArrayList<>(maps);
        if (sortByName) {
            sorted.sort((a, b) -> MultiLevelService.NATURAL_ORDER.compare(a.name(), b.name()));
        }
        List<String> mapNames = sorted.stream().map(MapLibraryService.Entry::name).toList();
        List<String> names = MultiLevelService.defaultLevelNames(mapNames);
        List<LevelListDialog.Row> rows = new ArrayList<>();
        for (int i = 0; i < sorted.size(); i++) {
            rows.add(LevelListDialog.libraryRow(app.mapLibrary, sorted.get(i), names.get(i)));
        }
        Optional<LevelListDialog.Result> plan = LevelListDialog.show(app.primaryStage, app.mapLibrary,
                "Create multilevel map", "Order the levels — the lowest level is at the top.\n"
                        + "The maps are moved into the new multilevel map.",
                MaterialDesignL.LAYERS_PLUS, "Next", rows, false, this::pickDd2vttFiles);
        if (plan.isEmpty() || plan.get().plan().isEmpty()) {
            return;
        }
        Path targetFolder = folder != null ? folder : sorted.get(0).containingFolder();
        Optional<MapLocationDialog.Selection> selection = MapLocationDialog.show(app.primaryStage, app.mapLibrary,
                "Create multilevel map", MaterialDesignL.LAYERS_PLUS, "Create",
                unusedMapName(targetFolder, MultiLevelService.commonName(mapNames)), targetFolder);
        if (selection.isEmpty()) {
            return;
        }
        MapLocationDialog.Selection target = selection.get();
        List<MultiLevelService.PlanItem> items = plan.get().plan();
        runLevelChange("Creating multilevel map...", "Could not create the multilevel map", false,
                (levels, progress) -> levels.create(target.folder(), target.name(), items, progress),
                result -> "Created the multilevel map " + MapBrowser.displayName(result.manifestFile()) + " with "
                        + items.size() + " levels.");
    }

    void handleManageLevels(Path manifestFile) {
        showLevelDialog(manifestFile, List.of(), "Manage levels",
                MapBrowser.displayName(manifestFile) + " — the lowest level is at the top", "Apply");
    }

    /** Drag and drop of library maps onto another map (see {@link MapBrowser.Host#dropMapOnMap}). */
    void handleDropMapOnMap(List<MapLibraryService.Entry> dragged, MapLibraryService.Entry target) {
        if (dragged.isEmpty()) {
            return;
        }
        boolean anyMulti = target.isMultiLevel() || dragged.stream().anyMatch(MapLibraryService.Entry::isMultiLevel);
        if (!anyMulti) {
            List<MapLibraryService.Entry> maps = new ArrayList<>();
            maps.add(target);
            maps.addAll(dragged);
            handleMergeIntoMultiLevel(maps, target.containingFolder(), false);
            return;
        }
        MapLibraryService.Entry main = target.isMultiLevel() ? target
                : dragged.stream().filter(MapLibraryService.Entry::isMultiLevel).findFirst().orElseThrow();
        List<MapLibraryService.Entry> others = new ArrayList<>();
        if (main != target) {
            others.add(target);
        }
        for (MapLibraryService.Entry entry : dragged) {
            if (entry != main) {
                others.add(entry);
            }
        }
        List<LevelListDialog.Row> rows = new ArrayList<>();
        List<String> removedMaps = new ArrayList<>();
        for (MapLibraryService.Entry other : others) {
            if (!other.isMultiLevel()) {
                rows.add(LevelListDialog.libraryRow(app.mapLibrary, other, other.name()));
                continue;
            }
            MultiLevelManifest manifest;
            try {
                manifest = app.mapLibrary.multiLevels().loadManifest(other.mapFile());
            } catch (IOException | RuntimeException ex) {
                Dialogs.error(app.primaryStage, "Could not read the multilevel map " + other.name(), ex.getMessage());
                return;
            }
            for (MultiLevelManifest.Level level : manifest.getLevels()) {
                rows.add(new LevelListDialog.Row(new MultiLevelService.ForeignLevel(other.mapFile(), level.getId()),
                        level.getName(), "Level of " + other.name()));
            }
            removedMaps.add(other.name());
        }
        String names = others.size() == 1 ? others.get(0).name() : others.size() + " maps";
        String header = "Add " + names + " to " + main.name() + " — the lowest level is at the top.\n"
                + (removedMaps.isEmpty() ? (others.size() == 1 ? "The map is" : "The maps are")
                + " moved into the multilevel map."
                : "Multilevel maps whose levels are all taken (" + String.join(", ", removedMaps)
                + ") are removed afterwards.");
        boolean merge = !removedMaps.isEmpty();
        showLevelDialog(main.mapFile(), rows, merge ? "Merge multilevel maps" : (rows.size() == 1 ? "Add level" : "Add levels"),
                header, merge ? "Merge" : "Add");
    }

    /** The level dialog of a multilevel map, with {@code extraRows} (new levels) appended at the top end. */
    void showLevelDialog(Path manifestFile, List<LevelListDialog.Row> extraRows, String title, String header,
                                 String actionLabel) {
        MultiLevelManifest manifest;
        try {
            manifest = app.mapLibrary.multiLevels().loadManifest(manifestFile);
        } catch (IOException | RuntimeException ex) {
            Dialogs.error(app.primaryStage, "Could not read the multilevel map", ex.getMessage());
            return;
        }
        boolean open = app.state.getMultiLevelFile() != null
                && app.state.getMultiLevelFile().toAbsolutePath().normalize().equals(manifestFile.toAbsolutePath().normalize());
        List<LevelListDialog.Row> rows = new ArrayList<>();
        for (MultiLevelManifest.Level level : manifest.getLevels()) {
            String detail = open && level.getId().equals(app.state.getCurrentLevelId()) ? "Open level" : null;
            rows.add(new LevelListDialog.Row(new MultiLevelService.Existing(level.getId()), level.getName(), detail,
                    MultiLevelService.suggestedMapName(manifestFile, level)));
        }
        rows.addAll(extraRows);
        Optional<LevelListDialog.Result> edited = LevelListDialog.show(app.primaryStage, app.mapLibrary, title, header,
                MaterialDesignL.LAYERS_TRIPLE_OUTLINE, actionLabel, rows, true, this::pickDd2vttFiles);
        if (edited.isEmpty()) {
            return;
        }
        LevelListDialog.Result result = edited.get();
        String name = MapBrowser.displayName(manifestFile);
        runLevelChange("Updating levels...", "Could not change the levels", false,
                (levels, progress) -> levels.apply(manifestFile, result.plan(), result.extractions(), progress),
                applied -> levelChangeMessage(name, applied, result.extractions().size()));
    }

    void handleDissolveMultiLevel(Path manifestFile) {
        MultiLevelManifest manifest;
        try {
            manifest = app.mapLibrary.multiLevels().loadManifest(manifestFile);
        } catch (IOException | RuntimeException ex) {
            Dialogs.error(app.primaryStage, "Could not read the multilevel map", ex.getMessage());
            return;
        }
        String name = MapBrowser.displayName(manifestFile);
        List<String> mapNames = manifest.getLevels().stream()
                .map(level -> MultiLevelService.suggestedMapName(manifestFile, level)).toList();
        if (!Dialogs.confirm(app.primaryStage, "Dissolve multilevel map", "Split " + name + " into separate maps?",
                MaterialDesignL.LAYERS_OFF_OUTLINE, "Every level becomes a separate map next to it:\n\n• "
                        + String.join("\n• ", mapNames) + "\n\nThe multilevel map itself is removed. Nothing is deleted.",
                "Dissolve")) {
            return;
        }
        runLevelChange("Dissolving multilevel map...", "Could not dissolve the multilevel map", false,
                (levels, progress) -> levels.dissolve(manifestFile, progress),
                applied -> "Split " + name + " into " + mapNames.size() + " separate maps.");
    }

    static String levelChangeMessage(String name, MultiLevelService.ApplyResult result, int movedOut) {
        String moved = movedOut == 0 ? "" : " " + movedOut + (movedOut == 1 ? " level was" : " levels were")
                + " moved out as separate maps.";
        if (result.collapsedMap() != null) {
            return name + " has only one level left and is now an ordinary map." + moved;
        }
        if (result.manifestFile() == null) {
            return movedOut > 0 ? "Removed the multilevel map " + name + "." + moved
                    : "Deleted the multilevel map " + name + ".";
        }
        return "Updated the levels of " + name + "." + moved;
    }

    /** {@code name}, or a variation of it that is still free in {@code folder}. */
    String unusedMapName(Path folder, String name) {
        List<String> candidates = new ArrayList<>(List.of(name, name + " (multilevel)"));
        for (int i = 2; i < 100; i++) {
            candidates.add(name + " " + i);
        }
        for (String candidate : candidates) {
            try {
                app.mapLibrary.newMapFile(folder, candidate);
                return candidate;
            } catch (IOException ex) {
                // taken or invalid: try the next one
            }
        }
        return name;
    }

    /** {@code loaded}: the map to open afterwards; {@code fresh}: the open map is gone; else {@code manifest} refreshes the switcher. */
    record LevelPlanOutcome(MultiLevelService.ApplyResult result, MapSessionController.LoadedProject loaded, boolean fresh,
                                    MultiLevelManifest manifest) {
    }

    @FunctionalInterface
    interface LevelWork {
        MultiLevelService.ApplyResult run(MultiLevelService levels, MultiLevelService.Progress progress) throws IOException;
    }

    /**
     * Creates or changes multilevel maps in the background. The open map is saved first and cannot be edited while
     * the change runs. Afterwards it is re-targeted: a map/level that was moved is reopened at its new place (as a
     * level or as an ordinary map), a deleted open level is replaced by the nearest remaining level (or the map the
     * multilevel map collapsed into), and an untouched open level stays open with its undo history.
     *
     * @param openResult open the resulting multilevel map (imports)
     */
    void runLevelChange(String busy, String failureTitle, boolean openResult, LevelWork work,
                                Function<MultiLevelService.ApplyResult, String> doneMessage) {
        if (!openResult && app.onlineController != null && app.onlineController.running()) {
            app.status("Stop Online Play before changing multilevel maps.");
            return;
        }
        if (app.state.isIoBusy()) {
            app.status("Still working on the previous file operation.");
            return;
        }
        Path openFile = app.state.getProjectFile() == null ? null : app.state.getProjectFile().toAbsolutePath().normalize();
        Path openManifest = app.state.getMultiLevelFile() == null ? null : app.state.getMultiLevelFile().toAbsolutePath().normalize();
        MapSessionController.SaveTarget saveTarget = app.mapSession.currentSaveTarget();
        DmProject savedProject = app.state.getProject();
        long version = app.editorHistory.version();
        DmProject snapshot = null;
        if (saveTarget != null && !openResult) {
            try {
                snapshot = app.projectService.copy(app.state.getProject());
            } catch (IOException ex) {
                app.statusFailure("Could not save the open map: " + ex.getMessage(), ex);
                return;
            }
        }
        DmProject toSave = snapshot;
        // The open map may be moved or replaced, so it must not be edited while the change runs.
        ImagePyramidStore.Viewport dm = MapSessionController.imageViewport(app.mapView.dmBaseCanvas);
        ImagePyramidStore.Viewport player = MapSessionController.imageViewport(app.playerWindow.playerBaseCanvas);
        app.mapSession.prefetchGeneration++;
        if (app.mapSession.adjacentPrefetch != null) {
            app.mapSession.adjacentPrefetch.clear();
        }
        levelPreviews.clear();
        app.mapSession.setMapLoading(true, busy);
        app.background.run(busy, failureTitle + ": ", () -> {
            if (toSave != null) {
                app.mapSession.saveTo(saveTarget, toSave);
            }
            return planLevelChange(busy, openResult, work, openFile, openManifest, dm, player);
        }, outcome -> showLevelChange(outcome, toSave, savedProject, version, doneMessage), ex -> {
            app.mapSession.setMapLoading(false, null);
            Dialogs.error(app.primaryStage, failureTitle, ex.getMessage());
            app.mapBrowser.refresh();
        });
    }

    /**
     * Background part of a level change: runs the work and finds what to open afterwards (the new multilevel map, the
     * open map where it moved, the nearest remaining level or collapsed map, a fresh map, or a reloaded manifest).
     */
    private LevelPlanOutcome planLevelChange(String busy, boolean openResult, LevelWork work, Path openFile, Path openManifest,
                                             ImagePyramidStore.Viewport dm, ImagePyramidStore.Viewport player) throws IOException {
        MultiLevelService levels = app.mapLibrary.multiLevels();
        MultiLevelService.Progress progress = (index, total, levelName) -> Platform.runLater(
                () -> app.status(busy.replace("...", "") + " " + index + "/" + total + ": " + levelName + "..."));
        MultiLevelService.ApplyResult result = work.run(levels, progress);
        Path movedTo = openFile == null ? null
                : MapSessionController.movedLocation(new MapLibraryService.Result(result.movedMaps(), null), openFile);
        if (openResult && result.manifestFile() != null) {
            MultiLevelService.LoadedLevel loaded = levels.loadLevelForPreparation(result.manifestFile(), null);
            MapSessionController.LoadedProject ready = app.mapSession.prepareLoadedProject(loaded.project(), loaded.levelFile(),
                    MapSessionController.LevelContext.of(result.manifestFile(), loaded), dm, player);
            levels.activateLevel(result.manifestFile(), loaded);
            return new LevelPlanOutcome(result, ready, false, null);
        }
        if (movedTo != null) {
            return new LevelPlanOutcome(result, loadAnyMap(levels, movedTo, null, dm, player), false, null);
        }
        if (openFile != null && !Files.exists(openFile)) {
            if (openManifest != null && Files.isRegularFile(openManifest)) {
                return new LevelPlanOutcome(result, loadAnyMap(levels, openManifest, null, dm, player), false, null);
            }
            Path collapsed = result.collapsedMap();
            if (openManifest != null && collapsed != null
                    && collapsed.toAbsolutePath().normalize().getParent().equals(openManifest.getParent())) {
                return new LevelPlanOutcome(result, loadAnyMap(levels, collapsed, null, dm, player), false, null);
            }
            return new LevelPlanOutcome(result, null, true, null);
        }
        if (openManifest != null && Files.isRegularFile(openManifest)) {
            return new LevelPlanOutcome(result, null, false, levels.loadManifest(openManifest));
        }
        return new LevelPlanOutcome(result, null, false, null);
    }

    /** Opens what the level change left to open and refreshes the library and the frozen player map's file. */
    private void showLevelChange(LevelPlanOutcome outcome, DmProject toSave, DmProject savedProject, long version,
                                 Function<MultiLevelService.ApplyResult, String> doneMessage) {
        try {
            MultiLevelService.ApplyResult result = outcome.result();
            if (toSave != null && app.state.getProject() == savedProject) {
                app.mapSession.markSaved(toSave, version);
            }
            if (outcome.loaded() != null) {
                ImagePyramidStore.shared().adopt(outcome.loaded().images());
                app.switchProject(outcome.loaded().project(), outcome.loaded().file(), outcome.loaded().level());
            } else if (outcome.fresh()) {
                app.switchProject(app.mapSession.freshProject(), null);
            } else if (outcome.manifest() != null && app.state.getProject() == savedProject) {
                app.state.setMultiLevelManifest(outcome.manifest());
                updateLevelSwitcher();
                app.mapSession.updateWindowTitle();
                app.mapBrowser.updateCurrentMap();
                app.mapSession.scheduleAdjacentPrefetch();
            }
            if (app.playerWindow.frozenPlayerProjectFile != null) {
                Path frozenMoved = MapSessionController.movedLocation(new MapLibraryService.Result(result.movedMaps(), null),
                        app.playerWindow.frozenPlayerProjectFile.toAbsolutePath().normalize());
                if (frozenMoved != null) {
                    app.playerWindow.frozenPlayerProjectFile = frozenMoved;
                }
            }
            app.mapBrowser.refresh();
            app.mapBrowser.invalidateThumbnails();
            Path select = result.manifestFile() != null ? result.manifestFile() : result.collapsedMap();
            if (select == null && !result.movedMaps().isEmpty()) {
                select = result.movedMaps().values().iterator().next();
            }
            if (select != null) {
                app.mapBrowser.select(select);
            }
            app.status(doneMessage.apply(result));
            if (app.remoteMapsHost != null) app.remoteMapsHost.invalidate();
        } finally {
            app.mapSession.setMapLoading(false, null);
        }
    }

    /** Loads {@code file} as whatever it is now: a multilevel map, a level of one, or an ordinary map. */
    MapSessionController.LoadedProject loadAnyMap(MultiLevelService levels, Path file, String levelId,
                                     ImagePyramidStore.Viewport dm, ImagePyramidStore.Viewport player) throws IOException {
        Path manifestFile = file;
        String id = levelId;
        if (!MultiLevelService.isMultiLevelFile(file)) {
            MultiLevelService.LevelRef ref = levels.locateLevel(file);
            if (ref == null) {
                return app.mapSession.prepareLoadedProject(app.projectService.load(file), file, null, dm, player);
            }
            manifestFile = ref.manifestFile();
            id = ref.levelId();
        }
        MultiLevelService.LoadedLevel loaded = levels.loadLevelForPreparation(manifestFile, id);
        MapSessionController.LoadedProject ready = app.mapSession.prepareLoadedProject(loaded.project(), loaded.levelFile(),
                MapSessionController.LevelContext.of(manifestFile, loaded), dm, player);
        levels.activateLevel(manifestFile, loaded);
        return ready;
    }
}
