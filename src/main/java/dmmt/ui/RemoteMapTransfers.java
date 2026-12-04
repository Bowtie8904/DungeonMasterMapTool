package dmmt.ui;

import dmmt.service.MapLibraryService;
import dmmt.service.MapLibraryService.Entry;
import dmmt.service.MultiLevelService;
import javafx.application.Platform;
import org.kordamp.ikonli.materialdesign2.MaterialDesignF;
import org.kordamp.ikonli.materialdesign2.MaterialDesignL;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

/**
 * Imports and exports of the host library during a remote editor session: local map files are checked against the
 * host's duplicates, uploaded and imported there by a guarded command; exported map packs are downloaded to this PC.
 */
final class RemoteMapTransfers {
    private final RemoteLibrarySource source;
    private final MapBrowser browser;

    RemoteMapTransfers(RemoteLibrarySource source, MapBrowser browser) {
        this.source = source;
        this.browser = browser;
    }

    static String remoteImportFailures(com.fasterxml.jackson.databind.JsonNode report) {
        if (report == null || !report.path("failures").isArray() || report.path("failures").isEmpty()) return null;
        int imported = Math.max(0, report.path("imported").asInt());
        int total = Math.max(imported, report.path("total").asInt());
        var message = new StringBuilder("Imported ").append(imported).append(" of ").append(total)
                .append(" maps on the host.\n\nThe following sources were not imported:\n");
        for (var failure : report.path("failures")) {
            String source = failure.path("source").asText("Unknown source");
            String reason = failure.path("reason").asText("The host could not import this source.");
            message.append('\n').append(source).append(": ").append(reason);
        }
        return message.toString();
    }

    static java.util.List<Path> prepareRemoteLevelImport(LevelListDialog.Result edited,
                                                         com.fasterxml.jackson.databind.node.ObjectNode options) {
        if (edited.plan().size() < 2 || edited.plan().size() > 512)
            throw new IllegalArgumentException("Import between 2 and 512 levels.");
        var sources = new java.util.ArrayList<Path>();
        var plan = options.putArray("plan");
        var names = options.putArray("levelNames");
        for (var item : edited.plan()) {
            var row = plan.addObject().put("name", item.name());
            if (item.source() instanceof MultiLevelService.Dd2vtt imported) {
                row.put("source", sources.size());
                sources.add(imported.file());
                names.add(item.name());
            } else if (item.source() instanceof MultiLevelService.Empty) row.put("source", -1);
            else throw new IllegalArgumentException("An initial import must use local source files or empty levels.");
        }
        return java.util.List.copyOf(sources);
    }

    void preflightRemoteImport(java.util.List<Path> sources, dmmt.remote.RemoteMaps.Listing guard, long generation,
                               java.util.function.BiConsumer<java.util.List<Path>, com.fasterxml.jackson.databind.JsonNode> accepted) {
        preflightRemoteImport(sources, guard, generation, false, accepted);
    }

    void preflightRemoteImport(java.util.List<Path> sources, dmmt.remote.RemoteMaps.Listing guard, long generation,
                               boolean keepEmptyLevels, java.util.function.BiConsumer<java.util.List<Path>, com.fasterxml.jackson.databind.JsonNode> accepted) {
        if (sources.isEmpty()) {
            source.remoteCommandPending = false;
            browser.catalogStatus.setText("No supported map files were found.");
            return;
        }
        var options = source.remoteMapper.createObjectNode();
        options.set("names", source.remoteMapper.valueToTree(sources.stream().map(p -> p.getFileName().toString()).toList()));
        var command = new dmmt.remote.RemoteMaps.Command(guard.context(), guard.revision(), java.util.List.of(), null, null, options);
        source.remoteConnection.query("maps", "importPreflight", source.remoteMapper.valueToTree(command)).whenComplete((report, failure) -> {
            if (generation != source.catalogGeneration) return;
            if (failure != null) {
                source.remoteCommandPending = false;
                source.reportRemoteFailure("Could not check host duplicate maps.", failure);
                return;
            }
            var names = new HashSet<String>();
            report.path("duplicates").forEach(n -> names.add(n.asText()));
            var duplicates = sources.stream().filter(p -> names.contains(p.getFileName().toString())).toList();
            java.util.Set<Path> approved = Set.of();
            String behavior = report.path("behavior").asText("ask");
            if ("always".equals(behavior)) approved = Set.copyOf(duplicates);
            else if (!"never".equals(behavior) && !duplicates.isEmpty()) {
                var decision = DuplicateMapsDialog.show(browser.window(), duplicates);
                if (decision.isEmpty()) { source.remoteCommandPending = false; browser.catalogStatus.setText(""); return; }
                approved = decision.get().accepted();
            }
            var chosen = approved;
            var filtered = sources.stream().filter(p -> !duplicates.contains(p) || chosen.contains(p)).toList();
            if (filtered.isEmpty() && !keepEmptyLevels) {
                source.remoteCommandPending = false;
                browser.catalogStatus.setText("Nothing to import: every selected map is already in the host library.");
                return;
            }
            var prepared = report.deepCopy();
            ((com.fasterxml.jackson.databind.node.ObjectNode) prepared).set("duplicateAccepted",
                    source.remoteMapper.valueToTree(chosen.stream().map(p -> p.getFileName().toString()).toList()));
            accepted.accept(filtered, prepared);
        });
    }

    MapLibraryService remoteLocationLibrary() {
        Entry projection = source.remoteRoot;
        return new MapLibraryService(projection.path(), new dmmt.service.ProjectService()) {
            @Override public Entry scanFolders() { return projection; }
            @Override public Path newMapFile(Path folder, String name) throws IOException {
                return folder.resolve(MapLibraryService.cleanName(name) + MapLibraryService.EXTENSION);
            }
            @Override public Path createFolder(Path parent, String name) throws IOException {
                throw new IOException("Create host folders in the map browser, then reopen this location dialog.");
            }
        };
    }

    void finishRemoteImport(String action, Path destination, Path root, java.util.List<Path> sources,
                            dmmt.remote.RemoteMaps.Listing guard, long generation, dmmt.remote.RemoteOperations.Connection connection,
                            com.fasterxml.jackson.databind.JsonNode preflight) {
        var options = source.remoteMapper.createObjectNode();
        options.set("preflight", preflight.path("preflight"));
        options.set("duplicateAccepted", preflight.path("duplicateAccepted"));
        options.put("multiLevel", action.equals("importMultiLevel"));
        options.put("batch", action.equals("importFolder") || sources.size() != 1);
        Path targetFolder = destination;
        if (action.equals("import") && sources.size() == 1
                && !sources.getFirst().getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".dmmpack")) {
            var location = MapLocationDialog.show(browser.window(), remoteLocationLibrary(), "Import map", MaterialDesignF.FILE_IMPORT_OUTLINE,
                    "Import", MapLibraryService.stripExtension(sources.getFirst().getFileName().toString()), targetFolder);
            if (location.isEmpty()) { source.remoteCommandPending = false; browser.catalogStatus.setText(""); return; }
            targetFolder = location.get().folder();
            options.put("name", location.get().name());
        } else if (!action.equals("importMultiLevel")) {
            var location = MapLocationDialog.showFolder(browser.window(), remoteLocationLibrary(), "Import maps",
                    MaterialDesignF.FILE_IMPORT_OUTLINE, "Import", targetFolder);
            if (location.isEmpty()) { source.remoteCommandPending = false; browser.catalogStatus.setText(""); return; }
            targetFolder = location.get();
        }
        java.util.List<Path> transferSources = sources;
        if (action.equals("importMultiLevel")) {
            var edited = editMultiLevelImport(sources, targetFolder, options);
            if (edited == null) return;
            targetFolder = edited.folder();
            transferSources = edited.sources();
        }
        Path acceptedFolder = targetFolder;
        if (action.equals("importMultiLevel") && !transferSources.isEmpty()) {
            var original = transferSources;
            preflightRemoteImport(original, guard, generation, true, (approved, result) -> {
                if (retainApprovedLevels(options, original, approved, result))
                    uploadRemoteImports(action, acceptedFolder, root, approved, options, guard, generation, connection);
            });
        } else uploadRemoteImports(action, acceptedFolder, root, transferSources, options, guard, generation, connection);
    }

    /** The folder and the level source files of a multilevel import after its dialogs. */
    record MultiLevelImport(Path folder, java.util.List<Path> sources) {
    }

    /**
     * Asks for the name and folder of a new multilevel map and lets the user arrange its levels, writing the name and
     * the level plan into {@code options}; {@code null} when the user cancelled.
     */
    private MultiLevelImport editMultiLevelImport(java.util.List<Path> sources, Path targetFolder,
                                                  com.fasterxml.jackson.databind.node.ObjectNode options) {
        var name = MapLocationDialog.show(browser.window(), remoteLocationLibrary(), "Import multilevel map",
                MaterialDesignL.LAYERS_PLUS, "Continue", "Multilevel map", targetFolder);
        if (name.isEmpty()) { source.remoteCommandPending = false; return null; }
        options.put("name", name.get().name());
        Path folder = name.get().folder();
        var names = MultiLevelService.defaultLevelNames(sources.stream()
                .map(p -> MapLibraryService.stripExtension(p.getFileName().toString())).toList());
        var rows = new java.util.ArrayList<LevelListDialog.Row>();
        for (int i = 0; i < sources.size(); i++)
            rows.add(new LevelListDialog.Row(new MultiLevelService.Dd2vtt(sources.get(i)), names.get(i),
                    sources.get(i).getFileName().toString()));
        Entry projection = source.remoteRoot;
        var projectedLibrary = new MapLibraryService(projection.path(), new dmmt.service.ProjectService()) {
            @Override public Entry scan() {
                return new Entry(MapLibraryService.Kind.FOLDER, projection.name(), projection.path(), null, java.util.List.of());
            }
        };
        var edited = LevelListDialog.show(browser.window(), projectedLibrary, "Import multilevel map", name.get().name(),
                MaterialDesignL.LAYERS_PLUS, "Import", rows, false, RemoteLevelTransfers::pickLocalLevels);
        if (edited.isEmpty()) { source.remoteCommandPending = false; browser.catalogStatus.setText(""); return null; }
        var prepared = prepareRemoteLevelImport(edited.get(), options);
        return new MultiLevelImport(folder, prepared);
    }

    /**
     * Drops the levels whose source files the duplicate check rejected from the level plan in {@code options} and
     * renumbers the rest to {@code approved}; false (with a status) when fewer than two levels remain.
     */
    private boolean retainApprovedLevels(com.fasterxml.jackson.databind.node.ObjectNode options, java.util.List<Path> original,
                                         java.util.List<Path> approved, com.fasterxml.jackson.databind.JsonNode result) {
        options.set("preflight", result.path("preflight"));
        options.set("duplicateAccepted", result.path("duplicateAccepted"));
        var retained = source.remoteMapper.createArrayNode();
        var levelNames = source.remoteMapper.createArrayNode();
        for (var level : options.path("plan")) {
            int index = level.path("source").asInt(-1);
            if (index == -1) retained.add(level);
            else {
                int replacement = approved.indexOf(original.get(index));
                if (replacement >= 0) {
                    var row = level.deepCopy();
                    ((com.fasterxml.jackson.databind.node.ObjectNode) row).put("source", replacement);
                    retained.add(row);
                }
            }
        }
        for (Path approvedFile : approved) {
            int index = original.indexOf(approvedFile);
            for (var level : options.path("plan"))
                if (level.path("source").asInt(-1) == index) { levelNames.add(level.path("name").asText()); break; }
        }
        if (retained.size() < 2) {
            source.remoteCommandPending = false;
            browser.catalogStatus.setText("Fewer than two levels remain after duplicate filtering. Reopen the import and choose more levels.");
            return false;
        }
        options.set("plan", retained);
        options.set("levelNames", levelNames);
        return true;
    }

    void uploadRemoteImports(String action, Path acceptedFolder, Path root, java.util.List<Path> sources,
                             com.fasterxml.jackson.databind.node.ObjectNode options, dmmt.remote.RemoteMaps.Listing guard,
                             long generation, dmmt.remote.RemoteOperations.Connection connection) {
            var uploads = options.putArray("sources");
            java.util.concurrent.CompletableFuture<Void> chain = java.util.concurrent.CompletableFuture.completedFuture(null);
            for (Path file : sources)
            {
                chain = chain.thenCompose(ignored -> connection.upload(file).thenAccept(asset -> {
                    var item = uploads.addObject().put("name", file.getFileName().toString());
                    if (root != null && !root.equals(file.getParent()))
                        item.put("relative", root.relativize(file.getParent()).toString().replace('\\', '/'));
                    item.set("asset", source.remoteMapper.valueToTree(asset));
                }));
            }
            chain.whenComplete((ignored, failure) -> Platform.runLater(() -> {
                if (generation != source.catalogGeneration)
                    return;
                source.remoteCommandPending = false;
                if (failure != null)
                    source.reportRemoteFailure("Could not upload maps.", failure);
                else if (!sources.isEmpty() || options.has("plan"))
                    source.sendRemote(action, java.util.List.of(), acceptedFolder, null, options, guard);
                else
                    browser.catalogStatus.setText("No supported map files were found in that folder.");
            }));
    }

    void importMaps(String action, Path destination)
    {
        var guard = source.remoteListing;
        var connection = source.remoteConnection;
        long generation = source.catalogGeneration;
        Path root;
        java.util.List<Path> files;
        if (action.equals("importFolder"))
        {
            var chooser = new javafx.stage.DirectoryChooser();
            chooser.setTitle("Import maps from a local folder to the host");
            var chosen = chooser.showDialog(browser.window());
            if (chosen == null)
                return;
            root = chosen.toPath();
            files = null;
        }
        else
        {
            var chooser = new javafx.stage.FileChooser();
            chooser.setTitle("Import local maps to the host");
            chooser.getExtensionFilters().add(new javafx.stage.FileChooser.ExtensionFilter("Maps", "*.dd2vtt", "*.uvtt", "*.dmmpack"));
            var chosen = chooser.showOpenMultipleDialog(browser.window());
            if (chosen == null || chosen.isEmpty())
                return;
            files = chosen.stream().map(java.io.File::toPath).toList();
            root = null;
        }
        if (source.remoteCommandPending)
            return;
        source.remoteCommandPending = true;
        browser.catalogStatus.setText("Uploading maps to the host...");
        var selected = files;
        java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try
            {
                if (selected != null)
                {
                    if (selected.size() > 512)
                        throw new IOException("Choose at most 512 maps.");
                    return selected;
                }
                try (var walk = Files.walk(root, 25))
                {
                    var found = walk.filter(p -> Files.isRegularFile(p, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                                    .filter(p -> {
                                        String n = p.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
                                        return n.endsWith(".dd2vtt") || n.endsWith(".uvtt") || n.endsWith(".dmmpack");
                                    }).limit(513).toList();
                    if (found.size() > 512)
                        throw new IOException("Choose at most 512 maps.");
                    return found;
                }
            }
            catch (IOException failure)
            {
                throw new java.util.concurrent.CompletionException(failure);
            }
        }, browser.thumbnails.loader).whenComplete((sources, scanFailure) -> Platform.runLater(() -> {
            if (generation != source.catalogGeneration)
                return;
            if (scanFailure != null)
            {
                source.remoteCommandPending = false;
                source.reportRemoteFailure("Could not import maps.", scanFailure);
                return;
            }
            if (action.equals("importMultiLevel")) finishRemoteImport(action, destination, root, sources, guard, generation,
                    connection, source.remoteMapper.createObjectNode());
            else preflightRemoteImport(sources, guard, generation, (approved, preflight) ->
                    finishRemoteImport(action, destination, root, approved, guard, generation, connection, preflight));
        }));
    }

    void export(java.util.List<Entry> maps)
    {
        var guard = source.remoteListing;
        var connection = source.remoteConnection;
        var chooser = new javafx.stage.FileChooser();
        chooser.setTitle("Export host maps to this PC");
        chooser.setInitialFileName(maps.size() == 1 ? maps.getFirst().name() + ".dmmpack" : "maps.dmmpack");
        chooser.getExtensionFilters().add(new javafx.stage.FileChooser.ExtensionFilter("Map pack", "*.dmmpack"));
        var destination = chooser.showSaveDialog(browser.window());
        if (destination == null)
            return;
        source.sendRemote("export", maps, null, null, null, guard).thenCompose(value -> {
            try
            {
                return connection.download(source.remoteMapper.treeToValue(value, dmmt.remote.RemoteAssetStore.AssetDescriptor.class),
                        maps.size() == 1 ? "Map pack: " + maps.getFirst().name() : "Map pack");
            }
            catch (IOException failure)
            {
                return java.util.concurrent.CompletableFuture.<Path>failedFuture(failure);
            }
        }).thenAcceptAsync(file -> {
            try
            {
                Files.copy(file, destination.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            catch (IOException failure)
            {
                throw new java.util.concurrent.CompletionException(failure);
            }
        }, browser.thumbnails.loader).whenComplete((ignored, failure) -> {
            if (failure != null)
                source.reportRemoteFailure("Could not export maps.", failure);
        });
    }
}
