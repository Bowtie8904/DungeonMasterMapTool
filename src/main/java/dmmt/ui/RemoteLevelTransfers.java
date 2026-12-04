package dmmt.ui;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.remote.RemoteMaps;
import dmmt.remote.RemoteOperations;
import dmmt.service.MapLibraryService;
import dmmt.service.MapLibraryService.Entry;
import dmmt.service.MultiLevelService;
import javafx.application.Platform;
import javafx.stage.Window;
import org.kordamp.ikonli.materialdesign2.MaterialDesignL;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Level edits of host maps during a remote editor session: combining host maps into a multilevel map and managing the
 * levels of one. The level dialog works on a projection of the host library; local level files the user adds are
 * uploaded before the guarded command is sent.
 */
final class RemoteLevelTransfers {
    private final RemoteLibrarySource source;
    private final MapBrowser browser;

    RemoteLevelTransfers(RemoteLibrarySource source, MapBrowser browser) {
        this.source = source;
        this.browser = browser;
    }

    /** Lets the user pick local level files to add to a host map. */
    static List<Path> pickLocalLevels(Window owner) {
        var chooser = new javafx.stage.FileChooser();
        chooser.setTitle("Add local map levels to the host");
        chooser.getExtensionFilters().add(new javafx.stage.FileChooser.ExtensionFilter("Maps", "*.dd2vtt", "*.uvtt"));
        var files = chooser.showOpenMultipleDialog(owner);
        return files == null ? List.of() : files.stream().map(java.io.File::toPath).toList();
    }

    /** A library whose scan is the given host tree projection, for the level dialog's map picker. */
    private static MapLibraryService projectedLibrary(Entry projection) {
        return new MapLibraryService(projection.path(), new dmmt.service.ProjectService())
        {
            @Override
            public Entry scan()
            {
                return projection;
            }
        };
    }

    /**
     * Combines the dragged host maps, and the map they were dropped on, into one multilevel map: into the first
     * multilevel map among them, or into a new one named by the user.
     */
    void combineRemote(List<Entry> dragged, Path destination)
    {
        var guard = source.remoteListing;
        long generation = source.catalogGeneration;
        var selected = new ArrayList<Entry>(dragged);
        if (destination != null && source.remoteEntries.get(destination) != null)
            selected.addFirst(source.remoteEntries.get(destination));
        Entry target = selected.stream().filter(Entry::isMultiLevel).findFirst().orElse(null);
        var rows = new ArrayList<LevelListDialog.Row>();
        combinedLevelRows(selected, target, guard, rows).whenComplete((ignored, failure) -> Platform.runLater(() -> {
            if (generation != source.catalogGeneration)
                return;
            if (failure != null)
            {
                source.reportRemoteFailure("Could not combine host maps.", failure);
                return;
            }
            String name = null;
            if (target == null)
            {
                var requested = Dialogs.askText(browser.window(), "New multilevel map", "Name of the combined map",
                                                MaterialDesignL.LAYERS_PLUS, "Continue", selected.getFirst().name() + " multilevel", MapLocationDialog::nameProblem);
                if (requested.isEmpty())
                    return;
                name = requested.get();
            }
            var projectedLibrary = projectedLibrary(source.remoteRoot);
            String finalName = name;
            LevelListDialog.show(browser.window(), projectedLibrary, "Combine host maps", "Arrange the combined levels",
                                 MaterialDesignL.LAYERS_PLUS, "Combine", rows, target != null, RemoteLevelTransfers::pickLocalLevels)
                           .ifPresent(result -> {
                               var options = source.remoteMapper.createObjectNode();
                               var uploads = combinePlan(result, selected, options);
                               uploadLevels(source.remoteConnection, uploads, generation,
                                            () -> source.sendRemote("merge", selected, null, finalName, options, guard));
                           });
        }));
    }

    /** Collects the dialog rows of the maps to combine; the levels of multilevel maps are read from the host. */
    private CompletableFuture<Void> combinedLevelRows(List<Entry> selected, Entry target, RemoteMaps.Listing guard,
                                                      List<LevelListDialog.Row> rows)
    {
        CompletableFuture<Void> metadata = CompletableFuture.completedFuture(null);
        for (Entry entry : selected)
        {
            if (!entry.isMultiLevel())
            {
                metadata = metadata.thenRun(() -> rows.add(new LevelListDialog.Row(
                        new MultiLevelService.LibraryMap(entry.path(), entry.mapFile()), entry.name(), "Host map")));
            }
            else
            {
                var command = new RemoteMaps.Command(guard.context(), guard.revision(),
                                                     List.of(source.remoteIds.get(entry.path())), null, null, null);
                metadata = metadata.thenCompose(ignored -> source.remoteConnection.query("maps", "levels", source.remoteMapper.valueToTree(command))
                                                                                  .thenAccept(value -> {
                                                                                      for (var level : value.path("levels"))
                                                                                          rows.add(new LevelListDialog.Row(
                                                                                                  entry == target ? new MultiLevelService.Existing(level.path("id").asText())
                                                                                                                  : new MultiLevelService.ForeignLevel(entry.mapFile(), level.path("id").asText()),
                                                                                                  level.path("name").asText(), entry.name()));
                                                                                  }));
            }
        }
        return metadata;
    }

    /**
     * Writes the combine plan into {@code options}: kept levels by id, levels of other multilevel maps and whole maps
     * by their index in {@code selected} (maps picked in the dialog are appended), local files as uploads.
     */
    private List<Map.Entry<ObjectNode, Path>> combinePlan(LevelListDialog.Result result, List<Entry> selected,
                                                          ObjectNode options)
    {
        var plan = options.putArray("plan");
        var uploads = new ArrayList<Map.Entry<ObjectNode, Path>>();
        for (var item : result.plan())
        {
            var row = plan.addObject().put("name", item.name());
            if (item.source() instanceof MultiLevelService.Existing existing)
                row.put("id", existing.levelId());
            else if (item.source() instanceof MultiLevelService.ForeignLevel foreign)
            {
                int index = -1;
                for (int i = 0; i < selected.size(); i++)
                    if (selected.get(i).mapFile().equals(foreign.manifestFile()))
                        index = i;
                row.put("entry", index).put("levelId", foreign.levelId());
            }
            else if (item.source() instanceof MultiLevelService.LibraryMap map)
            {
                Entry mapEntry = source.remoteEntries.get(map.entryPath());
                int index = selected.indexOf(mapEntry);
                if (index < 0)
                {
                    index = selected.size();
                    selected.add(mapEntry);
                }
                row.put("entry", index);
            }
            else if (item.source() instanceof MultiLevelService.Dd2vtt imported) {
                row.put("sourceName", imported.file().getFileName().toString());
                uploads.add(Map.entry(row, imported.file()));
            }
            else
                row.put("empty", true);
        }
        options.set("extractions", source.remoteMapper.valueToTree(result.extractions()));
        return uploads;
    }

    /** Opens the level dialog of a host multilevel map and applies the edited level list on the host. */
    void manageLevels(Entry entry)
    {
        var guard = source.remoteListing;
        var command = new RemoteMaps.Command(guard.context(), guard.revision(),
                                             List.of(source.remoteIds.get(entry.path())), null, null, null);
        source.remoteConnection.query("maps", "levels", source.remoteMapper.valueToTree(command)).whenComplete((value, failure) -> {
            if (source.remoteConnection == null)
                return;
            if (failure != null)
            {
                source.reportRemoteFailure("Could not read host levels.", failure);
                return;
            }
            var rows = new ArrayList<LevelListDialog.Row>();
            for (var level : value.path("levels"))
                rows.add(new LevelListDialog.Row(
                        new MultiLevelService.Existing(level.path("id").asText()), level.path("name").asText(), "Host level"));
            var projectedLibrary = projectedLibrary(source.remoteRoot);
            LevelListDialog.show(browser.window(), projectedLibrary, "Manage host levels", entry.name(), MaterialDesignL.LAYERS_TRIPLE_OUTLINE,
                                 "Apply", rows, true, RemoteLevelTransfers::pickLocalLevels)
                           .ifPresent(result -> applyLevelPlan(entry, result, guard));
        });
    }

    private void applyLevelPlan(Entry entry, LevelListDialog.Result result, RemoteMaps.Listing guard)
    {
        var options = source.remoteMapper.createObjectNode();
        var selected = new ArrayList<Entry>();
        selected.add(entry);
        var uploads = managePlan(result, selected, options);
        if (uploads == null)
            return;
        var connection = source.remoteConnection;
        long generation = source.catalogGeneration;
        uploadLevels(connection, uploads, generation,
                     () -> source.sendRemote("manageLevels", selected, null, null, options, guard));
    }

    /**
     * Writes the level plan of a managed map into {@code options}, like {@link #combinePlan}; returns {@code null}
     * when a map picked in the dialog is no longer in the host listing.
     */
    private List<Map.Entry<ObjectNode, Path>> managePlan(LevelListDialog.Result result, List<Entry> selected,
                                                         ObjectNode options)
    {
        var plan = options.putArray("plan");
        var uploads = new ArrayList<Map.Entry<ObjectNode, Path>>();
        for (var item : result.plan())
        {
            var row = plan.addObject().put("name", item.name());
            if (item.source() instanceof MultiLevelService.Existing existing)
                row.put("id", existing.levelId());
            else if (item.source() instanceof MultiLevelService.LibraryMap map)
            {
                Entry mapEntry = source.remoteEntries.get(map.entryPath());
                if (mapEntry == null)
                {
                    browser.catalogStatus.setText("A selected map changed. Reopen the level dialog.");
                    return null;
                }
                int index = selected.indexOf(mapEntry);
                if (index < 0)
                {
                    index = selected.size();
                    selected.add(mapEntry);
                }
                row.put("entry", index);
            }
            else if (item.source() instanceof MultiLevelService.Dd2vtt imported)
            {
                row.put("sourceName", imported.file().getFileName().toString());
                uploads.add(Map.entry(row, imported.file()));
            }
            else
                row.put("empty", true);
        }
        options.set("extractions", source.remoteMapper.valueToTree(result.extractions()));
        return uploads;
    }

    /** Uploads the local level files one after another, then runs {@code send} unless the browser was detached. */
    private void uploadLevels(RemoteOperations.Connection connection, List<Map.Entry<ObjectNode, Path>> uploads,
                              long generation, Runnable send)
    {
        CompletableFuture<Void> transfer = CompletableFuture.completedFuture(null);
        for (var upload : uploads)
            transfer = transfer.thenCompose(done ->
                    connection.upload(upload.getValue()).thenAccept(asset -> upload.getKey().set("asset", source.remoteMapper.valueToTree(asset))));
        transfer.whenComplete((done, uploadFailure) -> Platform.runLater(() -> {
            if (generation != source.catalogGeneration)
                return;
            if (uploadFailure != null)
                source.reportRemoteFailure("Could not upload map level.", uploadFailure);
            else
                send.run();
        }));
    }
}
