package dmmt;

import dmmt.model.DmProject;
import dmmt.service.Tuning;
import dmmt.ui.Icons;
import java.io.IOException;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.MenuButton;
import javafx.scene.control.RadioMenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.HBox;
import org.kordamp.ikonli.materialdesign2.MaterialDesignA;

/**
 * Auto-save of maps that already exist on disk, and of the maps online players are on: the settings menu, the
 * periodic check, saving in the background and the final save on exit.
 * <p>Runs on the JavaFX application thread; saves run through the background runner.
 */
final class AutoSave {
    private final DungeonMasterMapToolApplication app;
    private final MapSessionController session;

    /** When the open map was last auto-saved, or the auto-save settings changed. */
    long lastAutoSaveNanos = System.nanoTime();

    AutoSave(DungeonMasterMapToolApplication app, MapSessionController session) {
        this.app = app;
        this.session = session;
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

    /** Background save of a map that already exists on disk; postponed during drags, skipped while another save runs. */
    void autoSaveIfDirty() {
        if (app.remoteWorkspace.remoteWorkspaceReplica != null) {
            return;
        }
        if (!autoSaveEnabled() || app.state.getProjectFile() == null || app.state.isIoBusy() || app.canvas.interactionInProgress()
                || app.groupSelection.nudgeStartPositions != null || !session.hasUnsavedChanges()) {
            return;
        }
        lastAutoSaveNanos = System.nanoTime();
        MapSessionController.SaveTarget target = session.currentSaveTarget();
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
            session.saveTo(target, snapshot);
            return target;
        }, saved -> {
            if (app.state.getProject() == savedProject) {
                session.adoptCopiedAssetPaths(snapshot);
                session.markSaved(snapshot, version);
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
        if (!autoSaveEnabled() || app.state.isIoBusy() || !session.hasUnsavedChanges()) {
            return;
        }
        try {
            session.saveTo(session.currentSaveTarget(), app.projectService.copy(app.state.getProject()));
        } catch (IOException | RuntimeException ex) {
            app.statusFailure("Auto-save failed: " + ex.getMessage(), ex);
        }
    }
}
