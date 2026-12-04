package dmmt;

import dmmt.api.LocalApiServer;
import dmmt.model.DmProject;
import dmmt.model.MultiLevelManifest;
import dmmt.remote.RemoteSaves;
import dmmt.remote.RemoteSaveLink;
import dmmt.service.FogService;
import dmmt.service.MapLibraryService;
import dmmt.service.MultiLevelService;
import dmmt.service.ProjectService;
import dmmt.service.Tuning;
import dmmt.ui.Dialogs;
import dmmt.ui.Icons;
import dmmt.ui.MapBrowser;
import dmmt.ui.MapLocationDialog;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.Button;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.RadioMenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.ToggleGroup;
import org.kordamp.ikonli.materialdesign2.MaterialDesignA;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignM;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import dmmt.render.ImagePyramidBuilder;
import dmmt.render.ImagePyramidStore;
import dmmt.service.AdjacentLevelPrefetch;
import dmmt.service.WorkScheduler;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import dmmt.ui.RemoteDirectoryWindow;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.MenuButton;
import javafx.scene.control.ProgressIndicator;

/**
 * The open map's session: new, open, save (local and remote), autosave, unsaved-change tracking, switching maps
 * and levels, adding image layers and prefetching adjacent levels.
 * <p>Runs on the JavaFX application thread; file work goes through {@code runInBackground}, which sets
 * {@code EditorState#isIoBusy()} while it runs.
 */
final class MapSessionController {
    private final DungeonMasterMapToolApplication app;
    AdjacentLevelPrefetch<ImagePyramidStore.PreparedImages> adjacentPrefetch;
    long prefetchGeneration;
    final ArrayDeque<Path> pendingImageAdds = new ArrayDeque<>();
    Future<?> imageAddTask;
    long imageAddGeneration;
    String savedFingerprint;
    long lastAutoSaveNanos = System.nanoTime();

    MapSessionController(DungeonMasterMapToolApplication app) {
        this.app = app;
    }

    DmProject freshProject() {
        DmProject fresh = DmProject.builder().build();
        fresh.getMap().setSourceType("custom");
        return fresh;
    }

    boolean hasContent(DmProject candidate) {
        return !candidate.getImageLayers().isEmpty()
                || !candidate.getWalls().isEmpty()
                || !candidate.getLighting().getLights().isEmpty()
                || !candidate.getOverlays().isEmpty()
                || !candidate.getTextBoxes().isEmpty()
                || !candidate.getTokens().isEmpty()
                || (candidate.getMap().getImagePath() != null && !candidate.getMap().getImagePath().isBlank());
    }

    /**
     * Runs {@code next} once the current map may be left: saved maps are saved automatically, unsaved new maps
     * with content ask whether to save them into the library first.
     */
    void leaveCurrentMap(Runnable next) {
        if (app.state.getProjectFile() != null) {
            saveCurrentThen(next);
            return;
        }
        if (!hasContent(app.state.getProject())) {
            next.run();
            return;
        }
        switch (Dialogs.askSaveChanges(app.primaryStage, "Save the new map first?",
                "This map has not been saved yet. Save it to your map library before leaving it?")) {
            case SAVE -> saveNewMap(next);
            case DISCARD -> next.run();
            case CANCEL -> {
            }
        }
    }

    void handleNewMap() {
        if (app.remoteWorkspace.remoteWorkspaceReplica != null) {
            app.mapBrowser.remoteNewMap();
            return;
        }
        leaveCurrentMap(() -> {
            app.switchProject(freshProject(), null);
            app.status("New empty map. Drop images onto it to build it, then save with Ctrl+S.");
        });
    }

    void handleNewMapIn(Path folder) {
        if (app.remoteWorkspace.remoteWorkspaceReplica != null) {
            app.mapBrowser.remoteNewMap();
            return;
        }
        String folderName = folder.equals(app.mapLibrary.getRoot()) ? "Library" : folder.getFileName().toString();
        Optional<String> name = Dialogs.askText(app.primaryStage, "New map", "Create an empty map in \"" + folderName + "\"",
                MaterialDesignM.MAP_PLUS, "Create", "New map", text -> {
                    try {
                        app.mapLibrary.newMapFile(folder, text);
                        return null;
                    } catch (IOException ex) {
                        return ex.getMessage();
                    }
                });
        if (name.isEmpty()) {
            return;
        }
        leaveCurrentMap(() -> app.background.run("Creating map...", "Could not create the map: ", () -> {
            Path file = app.mapLibrary.newMapFile(folder, name.get());
            DmProject fresh = freshProject();
            new FogService().ensureMask(fresh);
            app.projectService.save(file, fresh);
            return new LoadedProject(fresh, file);
        }, loaded -> {
            app.switchProject(loaded.project(), loaded.file());
            app.mapBrowser.refresh();
            app.mapBrowser.select(loaded.file());
            app.status("Created " + MapBrowser.displayName(loaded.file()) + ". Drop images onto it to build the map.");
        }));
    }

    void openMapFromLibrary(Path file) {
        Path open = openMapFile();
        if (open != null && file.toAbsolutePath().normalize().equals(open.toAbsolutePath().normalize())) {
            app.status("That map is already open.");
            return;
        }
        if (app.localApi.routes.isActionRunning()) {
            app.textEditing.commitTextEdit();
            if (app.state.getProjectFile() == null && hasContent(app.state.getProject())) {
                throw new LocalApiServer.ApiException(409, "Save the new map before switching via the API.");
            }
        }
        if (app.state.getProjectFile() == null && hasContent(app.state.getProject())) {
            switch (Dialogs.askSaveChanges(app.primaryStage, "Save the new map first?",
                    "This map has not been saved yet. Save it to your map library before opening another one?")) {
                case SAVE -> saveNewMap(() -> switchToMap(file));
                case DISCARD -> switchToMap(file);
                case CANCEL -> {
                }
            }
            return;
        }
        switchToMap(file);
        if (app.localApi.routes.isActionRunning() && !app.state.isIoBusy()) {
            throw new LocalApiServer.ApiException(500, "Map switch could not be started; see the DM status bar.");
        }
    }

    void handleSave() {
        app.groupSelection.finishNudge();
        if (app.remoteWorkspace.remoteWorkspaceReplica != null) {
            app.textEditing.commitTextEdit();
            if (app.remoteSaveLink == null) {
                app.status("The host save service is unavailable.");
            } else if (app.remoteWorkspace.remoteWorkspaceReplica.accepted() == null) {
                app.status("Wait for the host map to synchronize before saving.");
            } else if (app.remoteSaveQueued || app.remoteSaveLink.busy()) {
                app.status("A host save is already pending; wait for its acknowledgement.");
            } else {
                app.remoteSaveQueued = true;
                app.remoteSaveContext = app.remoteWorkspace.remoteWorkspaceReplica.accepted().contextId();
                app.status("Waiting for completed edits to be accepted before saving on host A.");
                app.remoteWorkspace.flushReplicaCommit();
                flushRemoteSave();
            }
            return;
        }
        if (app.state.getProjectFile() == null) {
            saveNewMap(null);
        } else {
            saveCurrentThen(null);
        }
    }

    void flushRemoteSave() {
        if (!app.remoteSaveQueued || app.remoteSaveLink == null || !app.remoteWorkspace.remoteEditsReady()
                || app.remoteWorkspace.remoteWorkspaceGestureInProgress() || app.remoteWorkspace.remoteEditLabel != null) return;
        app.remoteSaveQueued = false;
        if (app.remoteSaveContext != null && !app.remoteSaveContext.equals(app.remoteWorkspace.remoteWorkspaceReplica.accepted().contextId())) {
            app.status("The host switched maps. The queued save was cancelled.");
            return;
        }
        app.remoteSaveLink.save(app.remoteWorkspace.remoteWorkspaceReplica.accepted(), this::chooseRemoteSaveDestination);
    }

    RemoteSaveLink.Destination chooseRemoteSaveDestination(RemoteSaves.Target target) {
        var dialog = new Dialog<RemoteSaveLink.Destination>();
        dialog.initOwner(app.primaryStage);
        dialog.setTitle("Save map on host A");
        var name = new TextField("New map");
        name.setId("remote-save-name");
        var folder = new TextField(target.libraryFolder());
        folder.setId("remote-save-folder");
        var browse = new Button("Browse host");
        browse.setOnAction(event -> RemoteDirectoryWindow.show(dialog.getDialogPane().getScene().getWindow(),
                query -> app.remoteSession.remoteConnectionController == null
                        ? CompletableFuture.failedFuture(new IOException("Host folder browsing is unavailable."))
                        : app.remoteSession.remoteConnectionController.directories(query),
                selected -> { if (dialog.isShowing()) folder.setText(selected); }));
        dialog.getDialogPane().setContent(new VBox(10,
                new Label("Name and destination in A's map library. Nothing is saved on this PC."),
                new Label("Map name"), name, new Label("Host library folder"), new HBox(8, folder, browse)));
        var save = new ButtonType("Save on host", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(save, ButtonType.CANCEL);
        dialog.getDialogPane().lookupButton(save).disableProperty().bind(
                name.textProperty().isEmpty().or(folder.textProperty().isEmpty()));
        dialog.setResultConverter(button -> button == save
                ? new RemoteSaveLink.Destination(name.getText().strip(), folder.getText().strip()) : null);
        return dialog.showAndWait().orElse(null);
    }

    CompletableFuture<String> saveRemoteSnapshot(RemoteSaves.Request request) {
        var completion = new CompletableFuture<String>();
        if (app.state.isIoBusy() || app.stopping || app.remoteWorkspace.remoteWorkspaceReplica != null) {
            return CompletableFuture.failedFuture(new IOException("The host cannot start a save now."));
        }
        SaveTarget existing = currentSaveTarget();
        DmProject savedProject = app.state.getProject();
        long version = app.editorHistory.version();
        DmProject snapshot;
        try {
            snapshot = app.projectService.copy(app.state.getProject());
        } catch (IOException failure) {
            app.statusFailure("Save failed: " + failure.getMessage(), failure);
            return CompletableFuture.failedFuture(failure);
        }
        var library = app.mapLibrary;
        var service = app.projectService;
        var originalLayerPaths = new HashMap<String, String>();
        for (var layer : snapshot.getImageLayers()) originalLayerPaths.put(layer.getId(), layer.getPath());
        String originalMapPath = snapshot.getMap() == null ? null : snapshot.getMap().getImagePath();
        app.background.run("Saving remote request on host...", "Save failed: ", () -> {
            SaveTarget destination = existing;
            if (destination == null) {
                Path folder = Path.of(request.folder());
                if (!folder.isAbsolute() || !Files.isDirectory(folder)) {
                    throw new IOException("Choose an existing absolute host map-library folder.");
                }
                destination = new SaveTarget(library.newMapFile(folder, request.name()), null, null);
            }
            saveTo(destination, snapshot, library, service);
            return destination;
        }, saved -> {
            try {
                if (app.state.getProject() == savedProject) {
                    if (existing == null) app.state.setProjectFile(saved.file());
                    for (var layer : snapshot.getImageLayers()) {
                        var live = app.imageLayers.findLayerById(layer.getId());
                        if (live != null && Objects.equals(live.getPath(), originalLayerPaths.get(layer.getId()))) {
                            live.setPath(layer.getPath());
                        }
                    }
                    if (app.state.getProject().getMap() != null && snapshot.getMap() != null
                            && Objects.equals(app.state.getProject().getMap().getImagePath(), originalMapPath)) {
                        app.state.getProject().getMap().setImagePath(snapshot.getMap().getImagePath());
                    }
                    app.remoteWorkspace.requestRemoteWorkspaceCommit();
                    markSaved(snapshot, version);
                    updateWindowTitle();
                }
                if (app.mapBrowser != null) {
                    if (existing == null) {
                        app.mapBrowser.refresh();
                        app.mapBrowser.select(saved.file());
                    } else {
                        app.mapBrowser.invalidateThumbnails();
                    }
                }
                String message = "Saved " + saved.displayName() + " on host A."
                        + (app.state.getProject() == savedProject && app.editorHistory.version() != version ? " Newer edits remain unsaved." : "");
                app.status(message);
                completion.complete(message);
            } catch (RuntimeException failure) {
                System.getLogger(getClass().getName()).log(System.Logger.Level.ERROR,
                        "Map persisted but host save reconciliation failed.", failure);
                app.status("Map persisted, but host reconciliation failed; inspect the saved map before retrying.");
                completion.completeExceptionally(failure);
            }
        }, completion::completeExceptionally);
        return completion;
    }

    void saveCurrentThen(Runnable next) {
        SaveTarget target = currentSaveTarget();
        DmProject savedProject = app.state.getProject();
        DmProject snapshot;
        long version = app.editorHistory.version();
        try {
            snapshot = app.projectService.copy(app.state.getProject());
        } catch (IOException ex) {
            app.statusFailure("Save failed: " + ex.getMessage(), ex);
            return;
        }
        app.background.run("Saving...", "Save failed: ", () -> {
            saveTo(target, snapshot);
            return target;
        }, saved -> {
            if (app.state.getProject() == savedProject) {
                adoptCopiedAssetPaths(snapshot);
                markSaved(snapshot, version);
            }
            app.mapBrowser.invalidateThumbnails();
            app.status("Saved " + saved.displayName() + ".");
            if (next != null) {
                next.run();
            }
        });
    }

    /** Where the open map is saved: a plain map file, or a level of a multilevel map. */
    record SaveTarget(Path file, Path manifest, String levelId) {
        String displayName() {
            return MapBrowser.displayName(manifest != null ? manifest : file);
        }
    }

    SaveTarget currentSaveTarget() {
        return app.state.getProjectFile() == null ? null : new SaveTarget(app.state.getProjectFile(), app.state.getMultiLevelFile(), app.state.getCurrentLevelId());
    }

    /** Blocking save (background thread); a level also stores the shared settings of its multilevel map. */
    void saveTo(SaveTarget target, DmProject snapshot) throws IOException {
        saveTo(target, snapshot, app.mapLibrary, app.projectService);
    }

    static void saveTo(SaveTarget target, DmProject snapshot,
                               MapLibraryService library, ProjectService service) throws IOException {
        if (target.manifest() != null) {
            library.multiLevels().saveLevel(target.manifest(), target.levelId(), snapshot);
        } else {
            service.save(target.file(), snapshot);
        }
    }

    /** The open map as the library knows it: the multilevel map's manifest, else the map file. */
    Path openMapFile() {
        return app.state.getMultiLevelFile() != null ? app.state.getMultiLevelFile() : app.state.getProjectFile();
    }

    MultiLevelManifest.Level currentLevel() {
        return app.state.getMultiLevelManifest() == null ? null : app.state.getMultiLevelManifest().findLevel(app.state.getCurrentLevelId());
    }

    String fingerprintOrNull(DmProject candidate) {
        try {
            return app.projectService.fingerprint(candidate);
        } catch (IOException | RuntimeException ex) {
            return null;
        }
    }

    /** Records the just-saved state; edits made while the save ran keep the map dirty. */
    void markSaved(DmProject snapshot, long versionAtSnapshot) {
        if (app.remoteMapsHost != null) app.remoteMapsHost.invalidate();
        savedFingerprint = fingerprintOrNull(app.editorHistory.version() == versionAtSnapshot ? app.state.getProject() : snapshot);
    }

    boolean autoSaveEnabled() {
        return app.preferences.getBoolean(DungeonMasterMapToolApplication.PREF_AUTOSAVE_ENABLED, true);
    }

    int autoSaveMinutes() {
        return app.preferences.getInt(DungeonMasterMapToolApplication.PREF_AUTOSAVE_MINUTES, 2);
    }

    HBox createAutoSaveMenu() {
        CheckMenuItem enabled = new CheckMenuItem("Auto-save");
        enabled.setSelected(autoSaveEnabled());
        enabled.selectedProperty().addListener((obs, was, on) -> {
            app.preferences.putBoolean(DungeonMasterMapToolApplication.PREF_AUTOSAVE_ENABLED, on);
            lastAutoSaveNanos = System.nanoTime();
        });
        MenuButton button = new MenuButton();
        button.setGraphic(Icons.icon(MaterialDesignA.AUTORENEW));
        Icons.tooltip(button, "Auto-save settings: saves maps that are already on disk in the background");
        button.getItems().add(enabled);
        button.getItems().add(new SeparatorMenuItem());
        ToggleGroup group = new ToggleGroup();
        int[] minuteOptions = Tuning.AUTOSAVE_MINUTE_OPTIONS.get().stream()
                .mapToInt(v -> (int) Math.round(v)).distinct().toArray();
        for (int minutes : minuteOptions) {
            RadioMenuItem item = new RadioMenuItem("Every " + minutes + (minutes == 1 ? " minute" : " minutes"));
            item.setToggleGroup(group);
            item.setSelected(minutes == autoSaveMinutes());
            item.setOnAction(e -> {
                app.preferences.putInt(DungeonMasterMapToolApplication.PREF_AUTOSAVE_MINUTES, minutes);
                lastAutoSaveNanos = System.nanoTime();
            });
            button.getItems().add(item);
        }
        return new HBox(button);
    }

    void autoSaveTick() {
        long intervalNanos = autoSaveMinutes() * 60_000_000_000L;
        if (app.onlineMaps.onlinePlayerMaps.values().stream().anyMatch(entry -> entry.dirty && entry.map.target() != null)
                && !app.state.isIoBusy() && System.nanoTime() - app.onlineMaps.lastOnlineMapSaveNanos >= intervalNanos) {
            app.onlineMaps.lastOnlineMapSaveNanos = System.nanoTime();
            for (OnlineMapCoordinator.ParkedOnlineMap entry : List.copyOf(app.onlineMaps.onlinePlayerMaps.values())) {
                if (entry.map.target() == null) continue;
                try {
                    app.onlineMaps.saveOnlinePlayerMap(entry);
                } catch (IOException | RuntimeException ex) {
                    app.statusFailure("Could not save the players' map: " + ex.getMessage(), ex);
                }
            }
        }
        if (System.nanoTime() - lastAutoSaveNanos >= intervalNanos) {
            autoSaveIfDirty();
        }
    }

    boolean hasUnsavedChanges() {
        if (app.state.getProjectFile() == null || app.state.getProject() == null) {
            return false;
        }
        String current = fingerprintOrNull(app.state.getProject());
        return current != null && !current.equals(savedFingerprint);
    }

    /** Background save of a map that already exists on disk; postponed during drags, skipped while another save runs. */
    void autoSaveIfDirty() {
        if (app.remoteWorkspace.remoteWorkspaceReplica != null) {
            return;
        }
        if (!autoSaveEnabled() || app.state.getProjectFile() == null || app.state.isIoBusy() || app.canvas.interactionInProgress()
                || app.groupSelection.nudgeStartPositions != null || !hasUnsavedChanges()) {
            return;
        }
        lastAutoSaveNanos = System.nanoTime();
        SaveTarget target = currentSaveTarget();
        DmProject savedProject = app.state.getProject();
        long version = app.editorHistory.version();
        DmProject snapshot;
        try {
            snapshot = app.projectService.copy(app.state.getProject());
        } catch (IOException ex) {
            app.statusFailure("Auto-save failed: " + ex.getMessage(), ex);
            return;
        }
        app.background.run("Auto-saving...", "Auto-save failed: ", () -> {
            saveTo(target, snapshot);
            return target;
        }, saved -> {
            if (app.state.getProject() == savedProject) {
                adoptCopiedAssetPaths(snapshot);
                markSaved(snapshot, version);
            }
            app.mapBrowser.invalidateThumbnails();
            app.status("Auto-saved " + LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")));
        });
    }

    /** The app is about to exit, so the save has to finish before the window closes. */
    void saveOnExit() {
        if (app.remoteWorkspace.remoteWorkspaceReplica != null) {
            return;
        }
        if (!autoSaveEnabled() || app.state.isIoBusy() || !hasUnsavedChanges()) {
            return;
        }
        try {
            saveTo(currentSaveTarget(), app.projectService.copy(app.state.getProject()));
        } catch (IOException | RuntimeException ex) {
            app.statusFailure("Auto-save failed: " + ex.getMessage(), ex);
        }
    }

    /** Saving a new map asks for a name and a folder inside the map library. */
    void saveNewMap(Runnable next) {
        Optional<MapLocationDialog.Selection> selection = MapLocationDialog.show(app.primaryStage, app.mapLibrary, "Save map",
                MaterialDesignC.CONTENT_SAVE_OUTLINE, "Save", "New map", app.mapBrowser.selectedFolder());
        if (selection.isEmpty()) {
            return;
        }
        Path target;
        DmProject snapshot;
        try {
            target = app.mapLibrary.newMapFile(selection.get().folder(), selection.get().name());
            snapshot = app.projectService.copy(app.state.getProject());
        } catch (IOException ex) {
            Dialogs.error(app.primaryStage, "Could not save the map", ex.getMessage());
            return;
        }
        DmProject savedProject = app.state.getProject();
        long version = app.editorHistory.version();
        app.background.run("Saving...", "Save failed: ", () -> {
            app.projectService.save(target, snapshot);
            return target;
        }, saved -> {
            if (app.state.getProject() == savedProject) {
                app.state.setProjectFile(saved);
                adoptCopiedAssetPaths(snapshot);
                markSaved(snapshot, version);
                updateWindowTitle();
            }
            app.mapBrowser.refresh();
            app.mapBrowser.select(saved);
            app.status("Saved " + MapBrowser.displayName(saved) + " to the map library.");
            if (next != null) {
                next.run();
            }
        });
    }

    record LibraryOutcome(MapLibraryService.Result result, Path openMapMovedTo, DmProject reloadedOpenMap,
                                  Path manifestMovedTo) {
    }

    /**
     * Runs a map library operation (move, rename, copy, delete, ...). If it touches the open map, the map is saved
     * first and its file reference is updated afterwards.
     */
    void runLibraryOperation(String busyMessage, Path affectedPath, MapBrowser.LibraryOperation operation,
                                     Consumer<MapLibraryService.Result> onDone) {
        if (app.onlineController != null && app.onlineController.running()) {
            app.status("Stop Online Play before changing the map library.");
            return;
        }
        Path openFile = app.state.getProjectFile() == null ? null : app.state.getProjectFile().toAbsolutePath().normalize();
        Path openManifest = app.state.getMultiLevelFile() == null ? null : app.state.getMultiLevelFile().toAbsolutePath().normalize();
        SaveTarget saveTarget = currentSaveTarget();
        boolean touchesOpenMap = openFile != null && affectedPath != null
                && openFile.startsWith(affectedPath.toAbsolutePath().normalize());
        DmProject savedProject = app.state.getProject();
        long version = app.editorHistory.version();
        DmProject snapshot = null;
        if (touchesOpenMap) {
            try {
                snapshot = app.projectService.copy(app.state.getProject());
            } catch (IOException ex) {
                app.statusFailure("Could not save the open map: " + ex.getMessage(), ex);
                return;
            }
        }
        DmProject toSave = snapshot;
        if (touchesOpenMap && adjacentPrefetch != null) {
            prefetchGeneration++;
            adjacentPrefetch.clear();
        }
        app.background.run(busyMessage, "Library operation failed: ", () -> {
            if (toSave != null) {
                saveTo(saveTarget, toSave);
            }
            MapLibraryService.Result result = operation.run();
            Path movedTo = touchesOpenMap ? movedLocation(result, openFile) : null;
            DmProject reloaded = movedTo != null ? app.projectService.load(movedTo) : null;
            Path manifestMovedTo = touchesOpenMap && openManifest != null ? movedLocation(result, openManifest) : null;
            return new LibraryOutcome(result, movedTo, reloaded, manifestMovedTo);
        }, outcome -> {
            if (touchesOpenMap && app.state.getProject() == savedProject) {
                if (toSave != null) {
                    markSaved(toSave, version);
                }
                if (outcome.openMapMovedTo() != null) {
                    app.state.setProjectFile(outcome.openMapMovedTo());
                    if (outcome.manifestMovedTo() != null) {
                        app.state.setMultiLevelFile(outcome.manifestMovedTo());
                    }
                    adoptCopiedAssetPaths(outcome.reloadedOpenMap());
                } else if (!Files.exists(openFile)) {
                    app.switchProject(freshProject(), null);
                    app.status("The open map was deleted.");
                }
            }
            if (app.playerWindow.frozenPlayerProjectFile != null) {
                Path frozenMoved = movedLocation(outcome.result(), app.playerWindow.frozenPlayerProjectFile.toAbsolutePath().normalize());
                if (frozenMoved != null) {
                    app.playerWindow.frozenPlayerProjectFile = frozenMoved;
                }
            }
            onDone.accept(outcome.result());
            if (app.remoteMapsHost != null) app.remoteMapsHost.invalidate();
            app.mapBrowser.updateCurrentMap();
            updateWindowTitle();
            if (touchesOpenMap) {
                scheduleAdjacentPrefetch();
            }
            if (app.statusBarView.statusLabel.getText().equals(busyMessage)) {
                app.status("Done.");
            }
        }, ex -> {
            Dialogs.error(app.primaryStage, "That did not work", ex.getMessage());
            app.mapBrowser.refresh();
            if (touchesOpenMap) {
                scheduleAdjacentPrefetch();
            }
        });
    }

    static Path movedLocation(MapLibraryService.Result result, Path file) {
        for (Map.Entry<Path, Path> entry : result.movedMaps().entrySet()) {
            if (entry.getKey().toAbsolutePath().normalize().equals(file)) {
                return entry.getValue();
            }
        }
        return null;
    }

    void updateWindowTitle() {
        if (app.primaryStage != null) {
            String name;
            if (app.state.getProjectFile() == null) {
                name = "Unsaved new map";
            } else if (app.state.getMultiLevelFile() != null) {
                MultiLevelManifest.Level level = currentLevel();
                name = MapBrowser.displayName(app.state.getMultiLevelFile()) + (level == null ? "" : " — " + level.getName());
            } else {
                name = MapBrowser.displayName(app.state.getProjectFile());
            }
            app.primaryStage.setTitle("Dungeon Master Map Tool — " + name);
        }
    }

    /** After a save the snapshot points at the copies inside the project folder; the live project should too. */
    void adoptCopiedAssetPaths(DmProject saved) {
        if (saved == null) {
            return;
        }
        for (DmProject.ImageLayer savedLayer : saved.getImageLayers()) {
            DmProject.ImageLayer live = app.imageLayers.findLayerById(savedLayer.getId());
            if (live != null) {
                live.setPath(savedLayer.getPath());
            }
        }
        if (saved.getMap() != null && saved.getMap().getImagePath() != null) {
            app.state.getProject().getMap().setImagePath(saved.getMap().getImagePath());
        }
        app.remoteWorkspace.requestRemoteWorkspaceCommit();
    }

    record LoadedProject(DmProject project, Path file, LevelContext level,
                                 ImagePyramidStore.PreparedImages images) {
        LoadedProject(DmProject project, Path file) {
            this(project, file, null, null);
        }

        LoadedProject(DmProject project, Path file, LevelContext level) {
            this(project, file, level, null);
        }
    }

    LoadedProject prepareLoadedProject(DmProject loaded, Path file, LevelContext level,
                                               ImagePyramidStore.Viewport dm, ImagePyramidStore.Viewport player)
            throws IOException {
        if (app.onlineController != null) app.onlineController.refreshEquipmentLights(loaded);
        centerUnsetCameras(loaded);
        ImagePyramidStore.PreparedImages images = ImagePyramidStore.shared().prepareProject(
                loaded, file, dm, player, false, () -> false);
        return new LoadedProject(loaded, file, level, images);
    }

    /** The multilevel map a loaded level belongs to. */
    record LevelContext(Path manifestFile, MultiLevelManifest manifest, String levelId) {
        static LevelContext of(Path manifestFile, MultiLevelService.LoadedLevel loaded) {
            return new LevelContext(manifestFile.toAbsolutePath().normalize(), loaded.manifest(), loaded.level().getId());
        }
    }

    void addImageLayerFromFile(Path imagePath) {
        if (pendingImageAdds.size() >= 128) {
            app.status("Too many queued images. Wait for the current images to finish.");
            return;
        }
        pendingImageAdds.addLast(imagePath);
        startNextImageAdd();
    }

    void cancelImageAdds() {
        imageAddGeneration++;
        pendingImageAdds.clear();
        if (imageAddTask != null) {
            imageAddTask.cancel(true);
            imageAddTask = null;
        }
    }

    void startNextImageAdd() {
        if (imageAddTask != null || pendingImageAdds.isEmpty()) {
            return;
        }
        Path imagePath = pendingImageAdds.removeFirst();
        DmProject destination = app.state.getProject();
        long generation = imageAddGeneration;
        try {
            imageAddTask = WorkScheduler.shared().submit(WorkScheduler.Kind.IMAGE, true, () -> {
                try {
                    int[] size = ImagePyramidBuilder.requireDimensions(imagePath);
                    Platform.runLater(() -> {
                        if (generation == imageAddGeneration && app.state.getProject() == destination) {
                            imageAddTask = null;
                            applyImageLayer(imagePath, size);
                            startNextImageAdd();
                        }
                    });
                } catch (IOException | RuntimeException ex) {
                    Platform.runLater(() -> {
                        if (generation == imageAddGeneration) {
                            imageAddTask = null;
                            app.statusFailure("Could not add image: " + ex.getMessage(), ex);
                            startNextImageAdd();
                        }
                    });
                }
                return null;
            });
        } catch (RejectedExecutionException ex) {
            app.statusFailure("Could not queue image: " + ex.getMessage(), ex);
            pendingImageAdds.clear();
        }
    }

    void applyImageLayer(Path imagePath, int[] size) {
        if (app.state.getProject() == null) {
            app.state.setProject(DmProject.builder().build());
        }
        app.state.getProject().getMap().setSourceType("custom");
        if (app.imageLayers.isImageLayerLocked()) {
            app.imageLayers.setImageLayerLocked(false);
        }
        DmProject.ImageLayer layer = DmProject.ImageLayer.builder()
                .id("layer-" + UUID.randomUUID())
                .path(imagePath.toAbsolutePath().toString())
                .x(0)
                .y(0)
                .width(size[0])
                .height(size[1])
                .zIndex(app.state.getProject().getImageLayers().size())
                .build();
        app.state.getProject().getImageLayers().add(layer);
        app.groupSelection.clearGroup();
        app.state.setSelectedLayer(layer);
        app.state.setSelectedLight(null);
        app.editorHistory.execute(
                "Add image layer",
                () -> {
                    if (app.imageLayers.findLayerById(layer.getId()) == null) {
                        app.state.getProject().getImageLayers().add(ImageLayerEditing.cloneLayer(layer));
                    }
                },
                () -> app.state.getProject().getImageLayers().removeIf(l -> l.getId().equals(layer.getId()))
        );
        app.status("Added image layer: " + imagePath.getFileName());
    }

    void chooseImageLayers(Stage stage) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Add image layer");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Images", "*.png", "*.jpg", "*.jpeg", "*.webp"));
        app.library.applyInitialImportDirectory(chooser);
        List<File> files = chooser.showOpenMultipleDialog(stage);
        if (files == null || files.isEmpty()) {
            return;
        }
        app.library.rememberImportDirectory(files.get(0).toPath().getParent());
        for (File file : files) {
            addImageLayerFromFile(file.toPath());
        }
    }

    void switchToMap(Path file) {
        switchToMap(file, null);
    }

    /**
     * Saves the open map and opens {@code file}. For a multilevel map {@code levelId} picks the level ({@code null}:
     * the level opened last, else the lowest one).
     */
    void switchToMap(Path file, String levelId) {
        switchToMapAsync(file, levelId);
    }

    CompletableFuture<Void> switchToMapAsync(Path file, String levelId) {
        var completion = new CompletableFuture<Void>();
        if (app.remoteWorkspace.remoteWorkspaceReplica != null) {
            return CompletableFuture.failedFuture(new IOException("Use the host map browser to switch remote maps."));
        }
        Path target = file.toAbsolutePath().normalize();
        boolean multiLevel = MultiLevelService.isMultiLevelFile(target);
        if (multiLevel) {
            if (app.state.getMultiLevelFile() != null && target.equals(app.state.getMultiLevelFile().toAbsolutePath().normalize())
                    && (levelId == null || levelId.equals(app.state.getCurrentLevelId()))) {
                app.status("That level is already open.");
                return CompletableFuture.completedFuture(null);
            }
        } else if (app.state.getProjectFile() != null && target.equals(app.state.getProjectFile().toAbsolutePath().normalize())) {
            app.status("That map is already open.");
            return CompletableFuture.completedFuture(null);
        }
        SaveTarget current = currentSaveTarget();
        DmProject snapshot;
        try {
            snapshot = current == null ? null : app.projectService.copy(app.state.getProject());
        } catch (IOException ex) {
            app.statusFailure("Could not switch map: " + ex.getMessage(), ex);
            return CompletableFuture.failedFuture(ex);
        }
        if (app.state.isIoBusy()) {
            app.status("Still working on the previous file operation.");
            app.multiLevel.updateLevelSwitcher();
            return CompletableFuture.failedFuture(new IOException("The host is finishing another file operation."));
        }
        boolean sameMultiLevel = multiLevel && app.state.getMultiLevelFile() != null
                && target.equals(app.state.getMultiLevelFile().toAbsolutePath().normalize());
        MultiLevelManifest.Level wanted = sameMultiLevel ? app.state.getMultiLevelManifest().findLevel(levelId) : null;
        ImagePyramidStore.PreparedImages prefetched = adjacentPrefetch != null && wanted != null
                ? adjacentPrefetch.take(MultiLevelService.levelFile(target, wanted)) : null;
        prefetchGeneration++;
        if (adjacentPrefetch != null) {
            adjacentPrefetch.clear();
        }
        app.multiLevel.levelPreviews.clear();
        ImagePyramidStore.Viewport dmViewport = imageViewport(app.dmBaseCanvas);
        ImagePyramidStore.Viewport playerViewport = imageViewport(app.playerWindow.playerBaseCanvas);
        String loadingName = wanted != null ? wanted.getName() : MapBrowser.displayName(file);
        setMapLoading(true, "Loading " + loadingName + "...");
        app.background.run(sameMultiLevel ? "Switching level..." : "Loading map...", "Could not switch map: ", () -> {
            if (snapshot != null) {
                saveTo(current, snapshot);
            }
            if (multiLevel) {
                MultiLevelService.LoadedLevel loaded = app.mapLibrary.multiLevels().loadLevelForPreparation(target, levelId);
                centerUnsetCameras(loaded.project());
                ImagePyramidStore.PreparedImages images = prefetched != null
                        && prefetched.matches(loaded.project(), loaded.levelFile(), dmViewport, playerViewport)
                        ? prefetched : ImagePyramidStore.shared().prepareProject(loaded.project(), loaded.levelFile(),
                        dmViewport, playerViewport, false, () -> false);
                return new LoadedProject(loaded.project(), loaded.levelFile(), LevelContext.of(target, loaded), images);
            }
            DmProject loaded = app.projectService.load(file);
            centerUnsetCameras(loaded);
            ImagePyramidStore.PreparedImages images = ImagePyramidStore.shared().prepareProject(loaded, file,
                    dmViewport, playerViewport, false, () -> false);
            return new LoadedProject(loaded, file, null, images);
        }, loaded -> {
            try {
                app.onlineMaps.prepareOnlineMapSwitch(loaded.project(), loaded.file(), loaded.level());
                if (loaded.level() != null) {
                    LevelContext context = loaded.level();
                    var level = context.manifest().findLevel(context.levelId());
                    app.mapLibrary.multiLevels().activateLevel(context.manifestFile(),
                            new MultiLevelService.LoadedLevel(context.manifest(), level, loaded.file(), loaded.project()));
                }
                ImagePyramidStore.shared().adopt(loaded.images());
                app.switchProject(loaded.project(), loaded.file(), loaded.level());
                String frozenNote = app.playerWindow.frozenPlayerProject != null
                        ? ". Player view is still frozen on the previous " + (sameMultiLevel ? "level." : "map.") : ".";
                if (sameMultiLevel) {
                    MultiLevelManifest.Level level = currentLevel();
                    app.status("Switched to " + (level == null ? "level" : level.getName()) + frozenNote);
                } else {
                    app.status("Switched to " + MapBrowser.displayName(file) + frozenNote);
                }
                if (multiLevel) {
                    app.mapBrowser.invalidateThumbnails();
                }
                completion.complete(null);
            } catch (IOException | RuntimeException failure) {
                OnlineMapCoordinator.ParkedOnlineMap failedParked = app.onlineMaps.parkedOnlineMap(app.state.getProject());
                if (failedParked != null) app.onlineMaps.onlinePlayerMaps.remove(failedParked.map.key());
                completion.completeExceptionally(failure);
                app.onlineMaps.reportOnlineMapFailure("Could not display the map", failure);
            } finally {
                setMapLoading(false, null);
            }
        }, ex -> {
            setMapLoading(false, null);
            app.multiLevel.updateLevelSwitcher();
            scheduleAdjacentPrefetch();
            completion.completeExceptionally(ex);
        });
        return completion;
    }

    static ImagePyramidStore.Viewport imageViewport(Canvas canvas) {
        if (canvas == null) {
            return null;
        }
        var window = canvas.getScene() == null ? null : canvas.getScene().getWindow();
        double scale = window == null ? 1 : Math.max(window.getOutputScaleX(), window.getOutputScaleY());
        return new ImagePyramidStore.Viewport(canvas.getWidth(), canvas.getHeight(), Math.max(1, scale));
    }

    void scheduleAdjacentPrefetch() {
        long generation = ++prefetchGeneration;
        if (adjacentPrefetch != null) {
            adjacentPrefetch.close();
            adjacentPrefetch = null;
        }
        if (app.stopping || app.state.getMultiLevelFile() == null || app.state.getMultiLevelManifest() == null) {
            return;
        }
        Path manifestFile = app.state.getMultiLevelFile();
        List<MultiLevelManifest.Level> levels = List.copyOf(app.state.getMultiLevelManifest().getLevels());
        DmProject expectedProject = app.state.getProject();
        ImagePyramidStore.Viewport dm = imageViewport(app.dmBaseCanvas);
        ImagePyramidStore.Viewport player = imageViewport(app.playerWindow.playerBaseCanvas);
        adjacentPrefetch = new AdjacentLevelPrefetch<>((file, cancelled) -> {
            String id = levels.stream().filter(level -> MultiLevelService.levelFile(manifestFile, level).equals(file))
                    .map(MultiLevelManifest.Level::getId).findFirst().orElseThrow();
            DmProject floor = app.mapLibrary.multiLevels().loadLevelForPreparation(manifestFile, id).project();
            centerUnsetCameras(floor);
            return ImagePyramidStore.shared().prepareProject(floor, file, dm, player, true, cancelled);
        }, (file, failure) -> Platform.runLater(() -> {
            if (generation == prefetchGeneration && app.state.getProject() == expectedProject) {
                app.statusFailure("Could not prepare adjacent level " + MapBrowser.displayName(file) + ": " + failure.getMessage(), failure);
            }
        }));
        adjacentPrefetch.update(AdjacentLevelPrefetch.adjacentFiles(app.state.getMultiLevelFile(), app.state.getMultiLevelManifest(), app.state.getCurrentLevelId()));
    }

    /** Cameras still at the origin have never been positioned, so start them at the middle of the map. */
    void centerUnsetCameras(DmProject target) {
        double[] bounds = new FogService().contentBounds(target);
        double centerX = (bounds[0] + bounds[2]) / 2.0;
        double centerY = (bounds[1] + bounds[3]) / 2.0;
        for (DmProject.CameraState camera : List.of(target.getViews().getDmCamera(), target.getViews().getPlayerCamera())) {
            if (camera.getX() == 0 && camera.getY() == 0) {
                camera.setX(centerX);
                camera.setY(centerY);
            }
        }
    }

    /** Shows or hides a spinner over the DM canvas while a map is being switched. */
    void setMapLoading(boolean loading, String message) {
        if (app.loadingOverlay == null) {
            ProgressIndicator spinner = new ProgressIndicator();
            spinner.setPrefSize(56, 56);
            Label label = new Label();
            label.setStyle("-fx-text-fill: white; -fx-font-size: 14px;");
            VBox box = new VBox(12, spinner, label);
            box.setAlignment(Pos.CENTER);
            app.loadingOverlay = new StackPane(box);
            app.loadingOverlay.setStyle("-fx-background-color: rgba(0, 0, 0, 0.55);");
            app.loadingOverlay.setVisible(false);
            app.loadingOverlay.setUserData(label);
            app.mapCenter.getChildren().add(app.loadingOverlay);
        }
        if (loading) {
            ((Label) app.loadingOverlay.getUserData()).setText(message);
        }
        app.loadingOverlay.setVisible(loading);
        app.loadingOverlay.toFront();
    }
}
