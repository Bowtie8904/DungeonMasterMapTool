package dmmt.ui;

import dmmt.service.MapLibraryService;
import dmmt.service.MapLibraryService.Entry;
import org.kordamp.ikonli.materialdesign2.MaterialDesignM;
import javafx.scene.image.Image;
import javafx.application.Platform;
import javafx.scene.control.TreeItem;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static dmmt.ui.MapBrowser.*;

/**
 * The host's library during a remote editor session, and the host library catalog the browser shows without a
 * connection: the catalog polling and tree projection, the guarded map commands (each carries the listing's context and
 * revision), remote thumbnails and the levels of the open host map. Imports and exports go through
 * {@link RemoteMapTransfers}, level edits through {@link RemoteLevelTransfers}.
 */
final class RemoteLibrarySource implements LibrarySource {
    private final MapBrowser browser;
    private final RemoteMapTransfers transfers;
    private final RemoteLevelTransfers levelTransfers;
    dmmt.remote.RemoteOperations.Connection remoteConnection;
    dmmt.remote.RemoteMaps.Listing remoteListing;
    final Map<Path, java.util.UUID> remoteIds = new HashMap<>();
    final Map<Path, Entry> remoteEntries = new HashMap<>();
    final Map<Path, dmmt.remote.RemoteMaps.Node> remoteNodes = new HashMap<>();
    final java.util.List<Path> remoteRecents = new java.util.ArrayList<>();
    boolean remoteCommandPending;
    long nextRemoteRefresh;
    java.util.List<dmmt.remote.RemoteMaps.Level> remoteLevels = java.util.List.of();
    String remoteCurrentLevelId;
    boolean forceRemoteRefresh = true;
    Runnable remoteLevelsChanged = () -> { };
    String remoteLevelsFingerprint = "";

    Consumer<Throwable> remoteErrorHandler = failure ->
            LOG.warn("Remote map browser failed", failure);

    final Map<Path, Long> remotePreviewRetryAfter = new HashMap<>();
    final Map<Path, Object> remotePreviewRequests = new HashMap<>();
    final Map<String, String> remotePollingFailures = new HashMap<>();
    dmmt.remote.RemoteMapCatalog.Listing displayedCatalog;
    java.util.List<dmmt.remote.RemoteMaps.Node> displayedRemoteNodes = java.util.List.of();
    boolean retryRemotePreviews;

    RemoteLibrarySource(MapBrowser browser) {
        this.browser = browser;
        this.transfers = new RemoteMapTransfers(this, browser);
        this.levelTransfers = new RemoteLevelTransfers(this, browser);
    }

    /** Receives original remote operation/preview failures on the JavaFX application thread. */
    void setRemoteErrorHandler(Consumer<Throwable> handler) {
        remoteErrorHandler = java.util.Objects.requireNonNull(handler);
    }

    static void onRemoteUi(Runnable action) {
        if (Platform.isFxApplicationThread())
            action.run();
        else
            Platform.runLater(action);
    }

    void reportRemoteFailure(String status, Throwable failure) {
        if (!Platform.isFxApplicationThread()) {
            Platform.runLater(() -> reportRemoteFailure(status, failure));
            return;
        }
        Throwable cause = failure;
        while ((cause instanceof java.util.concurrent.CompletionException
                || cause instanceof java.util.concurrent.ExecutionException) && cause.getCause() != null)
            cause = cause.getCause();
        browser.catalogStatus.setText(status + " Use Refresh to retry.");
        remoteErrorHandler.accept(cause);
    }

    void reportRemotePollingFailure(String operation, String status, Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null)
            cause = cause.getCause();
        String fingerprint = cause.getClass().getName() + ":" + cause.getMessage();
        if (!fingerprint.equals(remotePollingFailures.put(operation, fingerprint)))
            reportRemoteFailure(status, failure);
    }

    void setRemoteLevelsChanged(Runnable changed) {
        remoteLevelsChanged = java.util.Objects.requireNonNull(changed);
    }

    final com.fasterxml.jackson.databind.ObjectMapper remoteMapper = dmmt.service.JsonMappers.create();

    /**
     * Full remote backend for the same tree, menus, dialogs and action row.
     */
    void beginRemote(dmmt.remote.RemoteOperations.Connection connection)
    {
        long generation = catalogGeneration + 1;
        remoteConnection = java.util.Objects.requireNonNull(connection);
        beginRemote(() -> {
            var request = remoteMapper.createObjectNode().put("refresh", forceRemoteRefresh);
            forceRemoteRefresh = false;
            return connection.query("maps", "list", request)
                                    .thenApply(value -> {
                                        try
                                        {
                                            if (generation != catalogGeneration)
                                                throw new java.util.concurrent.CancellationException("The remote map browser was detached.");
                                            remoteListing = remoteMapper.treeToValue(value, dmmt.remote.RemoteMaps.Listing.class);
                                            return new dmmt.remote.RemoteMapCatalog.Listing(remoteListing.nodes().stream()
                                                                                                         .map(n -> new dmmt.remote.RemoteMapCatalog.Node(n.id(), n.parent(), n.name(), n.kind()))
                                                                                                         .toList(),
                                                                                            remoteListing.current(), remoteListing.currentLabel(), remoteListing.context(), null);
                                        }
                                        catch (IOException failure)
                                        {
                                            throw new java.util.concurrent.CompletionException(failure);
                                        }
                                    });
        });
    }

    /**
     * Called by the application's existing UI pulse; never runs client-side library maintenance.
     */
    void tickRemote()
    {
        if (remoteConnection == null || !remoteConnection.connected() || remoteCommandPending)
            return;
        long now = System.nanoTime();
        if (now >= nextRemoteRefresh)
        {
            nextRemoteRefresh = now + 2_000_000_000L;
            refreshRemote();
        }
    }

    java.util.List<dmmt.remote.RemoteMaps.Level> remoteLevels()
    {
        return remoteLevels;
    }

    String remoteCurrentLevelId()
    {
        return remoteCurrentLevelId;
    }

    void remoteOpenLevel(String id)
    {
        Entry current = remoteEntries.get(remoteCurrent);
        if (current == null || remoteLevels.stream().noneMatch(level -> level.id().equals(id)))
            return;
        remoteWorkflow("openLevel", java.util.List.of(current), null, null, remoteMapper.createObjectNode().put("id", id));
    }

    void remoteManageCurrentLevels()
    {
        Entry current = remoteEntries.get(remoteCurrent);
        if (current != null && current.isMultiLevel())
            browser.commands.manageLevelsAction(current);
    }

    void refreshRemoteLevels()
    {
        Entry current = remoteEntries.get(remoteCurrent);
        if (remoteConnection == null || remoteListing == null || current == null || !current.isMultiLevel())
        {
            remoteLevels = java.util.List.of();
            remoteCurrentLevelId = null;
            notifyRemoteLevels();
            return;
        }
        var guard = remoteListing;
        var identity = remoteCurrent;
        long generation = catalogGeneration;
        var command = new dmmt.remote.RemoteMaps.Command(guard.context(), guard.revision(),
                                                         java.util.List.of(remoteIds.get(identity)), null, null, null);
        remoteConnection.query("maps", "levels", remoteMapper.valueToTree(command)).whenComplete((value, failure) -> onRemoteUi(() -> {
            if (generation != catalogGeneration || !java.util.Objects.equals(identity, remoteCurrent)
                    || remoteListing == null || !guard.context().equals(remoteListing.context()))
                return;
            if (failure != null) {
                reportRemotePollingFailure("levels", "Could not read host levels.", failure);
                return;
            }
            remotePollingFailures.remove("levels");
            var levels = new java.util.ArrayList<dmmt.remote.RemoteMaps.Level>();
            for (var level : value.path("levels"))
                levels.add(new dmmt.remote.RemoteMaps.Level(
                        level.path("id").asText(), level.path("name").asText()));
            remoteLevels = java.util.List.copyOf(levels);
            remoteCurrentLevelId = value.path("currentLevelId").isTextual() ? value.path("currentLevelId").asText() : null;
            notifyRemoteLevels();
        }));
    }

    void notifyRemoteLevels() {
        String fingerprint = remoteLevels.toString() + ":" + remoteCurrentLevelId;
        if (!fingerprint.equals(remoteLevelsFingerprint)) {
            remoteLevelsFingerprint = fingerprint;
            remoteLevelsChanged.run();
        }
    }

    /**
     * Application menu workflows can use the same handle/context/revision guarded dispatch.
     */
    void remoteWorkflow(String action, java.util.List<Entry> entries, Path destination,
                        String name, com.fasterxml.jackson.databind.JsonNode options)
    {
        sendRemote(action, entries, destination, name, options, remoteListing);
    }

    void remoteNewMap() { dispatchRemote("new", java.util.List.of(), browser.selectedFolder()); }

    void remoteImportMaps() { browser.commands.importAction("import", browser.selectedFolder()); }

    void remoteImportFolder() { browser.commands.importAction("importFolder", browser.selectedFolder()); }

    void remoteImportMultiLevelMap() { browser.commands.importAction("importMultiLevel", browser.selectedFolder()); }

    void remoteExportMaps() {
        var maps = browser.selectedMaps();
        Entry current = remoteEntries.get(remoteCurrent);
        if (maps.isEmpty() && current != null) maps = java.util.List.of(current);
        if (!maps.isEmpty()) browser.commands.exportAction(maps);
    }

    java.util.concurrent.CompletableFuture<com.fasterxml.jackson.databind.JsonNode> sendRemote(String action, java.util.List<Entry> selected, Path destination, String name,
                                                                                               com.fasterxml.jackson.databind.JsonNode options, dmmt.remote.RemoteMaps.Listing guard)
    {
        if (remoteConnection == null || guard == null || remoteCommandPending || !remoteConnection.connected())
        {
            var failure = new IllegalStateException("Host map operation unavailable. Check the connection and refresh.");
            reportRemoteFailure("Host map operation unavailable.", failure);
            return java.util.concurrent.CompletableFuture.failedFuture(failure);
        }
        try
        {
            var handles = selected.stream().map(e -> java.util.Objects.requireNonNull(remoteIds.get(e.path())))
                                  .toList();
            java.util.UUID target = destination == null ? null : remoteIds.get(destination);
            if (destination != null && target == null)
                throw new IllegalStateException("The destination changed. Refresh and retry.");
            var command = new dmmt.remote.RemoteMaps.Command(guard.context(), guard.revision(), handles, target, name, options);
            long generation = catalogGeneration;
            remoteCommandPending = true;
            LOG.info("Host map operation {} ({} maps)", action, selected.size());
            browser.catalogStatus.setText("Waiting for host map operation...");
            var work = remoteConnection.command("maps", action, remoteMapper.valueToTree(command));
            work.whenComplete((value, failure) -> onRemoteUi(() -> {
                if (generation != catalogGeneration)
                    return;
                remoteCommandPending = false;
                if (failure != null)
                {
                    reportRemoteFailure("Host map operation failed.", failure);
                }
                else if (action.equals("import") || action.equals("importFolder") || action.equals("importMultiLevel")) {
                    String partial = RemoteMapTransfers.remoteImportFailures(value);
                    if (partial != null) reportRemoteFailure("Some maps were not imported.", new IOException(partial));
                }
                if (failure == null)
                    browser.refresh();
            }));
            return work;
        }

        catch (RuntimeException failure)
        {
            remoteCommandPending = false;
            LOG.warn("Host map operation {} unavailable", action, failure);
            reportRemoteFailure("Host map operation unavailable.", failure);
            return java.util.concurrent.CompletableFuture.failedFuture(failure);
        }
    }

    boolean dispatchRemote(String action, java.util.List<Entry> entries, Path destination)
    {
        if (remoteConnection == null)
            return false;
        if (action.equals("new")) {
            var guard = remoteListing;
            Dialogs.askText(browser.window(), "New map", "Create an empty map in the host library",
                    MaterialDesignM.MAP_PLUS, "Create", "New map", MapLocationDialog::nameProblem)
                    .ifPresent(name -> sendRemote("new", entries, destination, name, null, guard));
            return true;
        }
        if (action.equals("merge") || action.equals("drop"))
        {
            levelTransfers.combineRemote(entries, destination);
            return true;
        }
        if (action.equals("dissolve"))
        {
            var guard = remoteListing;
            if (Dialogs.confirmDanger(browser.window(), "Dissolve multilevel map", "Move every level out as a separate map?",
                                      "The multilevel map will be replaced by its individual levels. This cannot be undone.", "Dissolve"))
                sendRemote(action, entries, destination, null, null, guard);
            return true;
        }
        remoteWorkflow(action, entries, destination, null, null);
        return true;
    }

    void remoteTags(java.util.List<Entry> maps)
    {
        var guard = remoteListing;
        var known = remoteNodes.values().stream().flatMap(node -> node.tags().stream()).distinct().sorted().toList();
        MapTagsDialog.show(browser.window(), maps.getFirst().name(), maps.size(), maps.getFirst().isMultiLevel(),
                           maps.size() == 1 ? maps.getFirst().tags() : java.util.List.of(), known).ifPresent(result ->
                                                                                                                     sendRemote("tags", maps, null, null, remoteMapper.valueToTree(result), guard));
    }

    Image remoteThumbnail(Path mapFile)
    {
        Path key = mapFile.toAbsolutePath().normalize();
        LibraryThumbnails.Thumbnail cached = browser.thumbnails.cache.get(key);
        if (cached != null)
            return cached.image();
        if (remoteListing == null || !remoteIds.containsKey(key)
                || System.nanoTime() < remotePreviewRetryAfter.getOrDefault(key, 0L)
                || remotePreviewRequests.size() >= 3
                || !browser.thumbnails.loading.add(key))
            return null;
        long generation = catalogGeneration;
        var node = remoteNodes.get(key);
        var context = remoteListing.context();
        var connection = remoteConnection;
        Object request = new Object();
        remotePreviewRequests.put(key, request);
        var command = new dmmt.remote.RemoteMaps.Command(remoteListing.context(), remoteListing.revision(),
                                                         java.util.List.of(remoteIds.get(key)), null, null, null);
        java.util.concurrent.CompletableFuture<com.fasterxml.jackson.databind.JsonNode> query;
        try {
            query = connection.query("maps", "preview", remoteMapper.valueToTree(command));
        } catch (RuntimeException failure) {
            query = java.util.concurrent.CompletableFuture.failedFuture(failure);
        }
        query.thenCompose(value -> {
            if (value == null || value.isNull())
                return java.util.concurrent.CompletableFuture.<Path>completedFuture(null);
            try
            {
                return connection.download(remoteMapper.treeToValue(value, dmmt.remote.RemoteAssetStore.AssetDescriptor.class),
                        "Map preview");
            }
            catch (IOException failure)
            {
                return java.util.concurrent.CompletableFuture.<Path>failedFuture(failure);
            }
        }).thenApplyAsync(path -> {
            if (path == null)
                return (Image)null;
            try
            {
                return dmmt.remote.RemoteImages.read(path, true, 256);
            }
            catch (IOException failure)
            {
                throw new java.util.concurrent.CompletionException(failure);
            }
        }, browser.thumbnails.loader).whenComplete((image, failure) -> Platform.runLater(() -> {
            if (generation != catalogGeneration || remotePreviewRequests.get(key) != request)
                return;
            remotePreviewRequests.remove(key);
            browser.thumbnails.loading.remove(key);
            if (remoteListing != null && context.equals(remoteListing.context())
                    && java.util.Objects.equals(node, remoteNodes.get(key)))
            {
                if (failure != null) {
                    remotePreviewRetryAfter.put(key, System.nanoTime() + 30_000_000_000L);
                    Throwable cause = failure;
                    while (cause.getCause() != null)
                        cause = cause.getCause();
                    // A stale revision just means the host library changed; the next listing refresh retries quietly.
                    if (cause instanceof IllegalStateException)
                        remotePreviewRetryAfter.put(key, System.nanoTime() + 2_000_000_000L);
                    else
                        reportRemoteFailure("Could not load a host map preview.", failure);
                    browser.tree.refresh();
                    browser.recent.list.refresh();
                    return;
                }
                remotePreviewRetryAfter.remove(key);
                browser.thumbnails.cache.put(key, new LibraryThumbnails.Thumbnail(image, node == null ? -1 : node.stamp(), node == null ? 0 : node.levels()));
                browser.tree.refresh();
                browser.recent.list.refresh();
            }
        }));
        return null;
    }

    java.util.function.Supplier<java.util.concurrent.CompletableFuture<dmmt.remote.RemoteMapCatalog.Listing>> remoteCatalog;
    java.util.concurrent.CompletableFuture<dmmt.remote.RemoteMapCatalog.Listing> catalogWork;
    Path remoteCurrent;
    String remoteCurrentLabel = "Synchronizing host map";
    Entry remoteRoot;
    java.util.UUID displayedContext;
    java.util.UUID catalogContext;
    volatile long catalogGeneration;
    LocalBrowser retainedBrowser;

    record LocalBrowser(Entry root, String search, Set<Path> expanded, java.util.List<Path> selected,
                        Map<Path, LibraryThumbnails.Thumbnail> thumbnails)
    {
    }

    /**
     * Reuse this browser's tree/search without ever interpreting host paths on the client.
     */
    void beginRemote(java.util.function.Supplier<java.util.concurrent.CompletableFuture<dmmt.remote.RemoteMapCatalog.Listing>> query)
    {
        if (retainedBrowser != null)
            throw new IllegalStateException("The map browser is already remote.");
        var selected = browser.tree.getSelectionModel().getSelectedItems().stream()
                           .filter(item -> item != null && item.getValue() != null).map(item -> item.getValue().path()).toList();
        retainedBrowser = new LocalBrowser(browser.scannedRoot, browser.searchField.getText(), Set.copyOf(browser.expandedFolders),
                                           selected, Map.copyOf(browser.thumbnails.cache));
        remoteCatalog = java.util.Objects.requireNonNull(query);
        catalogGeneration++;
        browser.closeLibraryMenu();
        browser.expandedFolders.clear();
        browser.thumbnails.cache.clear();
        browser.thumbnails.loading.clear();
        remotePreviewRequests.clear();
        remotePreviewRetryAfter.clear();
        remotePollingFailures.clear();
        displayedCatalog = null;
        displayedRemoteNodes = java.util.List.of();
        browser.scannedRoot = remoteRoot = null;
        remoteCurrent = null;
        displayedContext = catalogContext = null;
        browser.searchField.clear();
        browser.tree.setRoot(null);
        browser.resetTreeViewport = true;
        browser.noResults.setVisible(false);
        browser.noResults.setManaged(false);
        browser.recent.list.getItems().clear();
        browser.recent.previousMap = null;
        browser.recent.previousButton.setDisable(true);
        browser.updateCurrentMap();
        browser.refresh();
    }

    void endRemote()
    {
        if (retainedBrowser == null)
            return;
        catalogGeneration++;
        if (catalogWork != null)
            catalogWork.cancel(false);
        catalogWork = null;
        remoteCatalog = null;
        remoteConnection = null;
        remoteListing = null;
        displayedCatalog = null;
        displayedRemoteNodes = java.util.List.of();
        remotePreviewRequests.clear();
        remotePreviewRetryAfter.clear();
        remotePollingFailures.clear();
        retryRemotePreviews = false;
        remoteCommandPending = false;
        remoteIds.clear();
        remoteEntries.clear();
        remoteNodes.clear();
        remoteRecents.clear();
        remoteLevels = java.util.List.of();
        remoteCurrentLevelId = null;
        notifyRemoteLevels();
        remoteRoot = null;
        remoteCurrent = null;
        displayedContext = catalogContext = null;
        remoteCurrentLabel = "Synchronizing host map";
        browser.closeLibraryMenu();
        var local = retainedBrowser;
        retainedBrowser = null;
        browser.scannedRoot = local.root();
        browser.expandedFolders.clear();
        browser.expandedFolders.addAll(local.expanded());
        browser.thumbnails.cache.clear();
        browser.thumbnails.cache.putAll(local.thumbnails());
        browser.thumbnails.loading.clear();
        browser.catalogStatus.setText("");
        browser.searchField.setText(local.search());
        browser.rebuildTree();
        browser.tree.getSelectionModel().clearSelection();
        for (Path selected : local.selected())
        {
            TreeItem<Entry> item = browser.tree.getRoot() == null ? null : findItem(browser.tree.getRoot(), selected.toAbsolutePath().normalize());
            if (item != null)
                browser.tree.getSelectionModel().select(item);
        }
    }

    void refreshRemote()
    {
        if (catalogWork != null)
            return;
        if (displayedCatalog == null && !remotePollingFailures.containsKey("catalog"))
            browser.catalogStatus.setText("Loading host map library...");
        long generation = catalogGeneration;
        try {
            catalogWork = remoteCatalog.get();
        } catch (RuntimeException failure) {
            reportRemotePollingFailure("catalog", "Could not read the host library.", failure);
            return;
        }
        catalogWork.whenComplete((listing, failure) -> Platform.runLater(() -> {
            if (generation != catalogGeneration || remoteCatalog == null)
                return;
            catalogWork = null;
            if (failure != null || listing == null || listing.error() != null)
            {
                reportRemotePollingFailure("catalog", "Could not read the host library.",
                        failure != null ? failure : new IOException(listing == null ? "The host returned no library listing." : listing.error()));
                return;
            }
            remotePollingFailures.remove("catalog");
            var richerNodes = remoteListing == null ? java.util.List.<dmmt.remote.RemoteMaps.Node>of() : remoteListing.nodes();
            boolean treeChanged = displayedCatalog == null || !listing.context().equals(displayedCatalog.context())
                    || !listing.nodes().equals(displayedCatalog.nodes()) || !richerNodes.equals(displayedRemoteNodes);
            if (treeChanged)
                rebuildRemoteTree(listing, richerNodes);
            else
                updateRemoteListing(listing);
        }));
    }

    /** Applies a catalog listing whose tree is unchanged: the recent maps, the open map and its levels. */
    private void updateRemoteListing(dmmt.remote.RemoteMapCatalog.Listing listing)
    {
        boolean currentChanged = displayedCatalog == null || !java.util.Objects.equals(listing.current(), displayedCatalog.current())
                || !java.util.Objects.equals(listing.currentLabel(), displayedCatalog.currentLabel());
        var oldRecents = java.util.List.copyOf(remoteRecents);
        remoteRecents.clear();
        if (remoteListing != null)
            remoteListing.recent().stream().map(id -> remoteIds.entrySet().stream()
                    .filter(entry -> entry.getValue().equals(id)).map(Map.Entry::getKey).findFirst().orElse(null))
                    .filter(java.util.Objects::nonNull).forEach(remoteRecents::add);
        remoteCurrent = listing.current() == null ? null : remoteIds.entrySet().stream()
                .filter(entry -> entry.getValue().equals(listing.current())).map(Map.Entry::getKey).findFirst().orElse(null);
        remoteCurrentLabel = listing.currentLabel();
        displayedCatalog = listing;
        invalidateStaleCatalogContext();
        if (currentChanged)
            browser.updateCurrentMap();
        else if (!oldRecents.equals(remoteRecents))
            browser.updateRecentList();
        if (retryRemotePreviews) {
            retryRemotePreviews = false;
            browser.tree.refresh();
            browser.recent.list.refresh();
        }
        refreshRemoteLevels();
        showIdleStatus();
    }

    /** Projects a changed catalog listing onto the browser's tree and drops previews of maps that changed. */
    private void rebuildRemoteTree(dmmt.remote.RemoteMapCatalog.Listing listing,
                                   java.util.List<dmmt.remote.RemoteMaps.Node> richerNodes)
    {
        var paths = new java.util.HashMap<java.util.UUID, Path>();
        var oldNodes = new HashMap<>(remoteNodes);
        remoteIds.clear();
        remoteEntries.clear();
        remoteNodes.clear();
        var entries = projectCatalog(listing, paths);
        boolean contextChanged = displayedCatalog != null && !listing.context().equals(displayedCatalog.context());
        browser.thumbnails.cache.entrySet().removeIf(item -> contextChanged || !java.util.Objects.equals(oldNodes.get(item.getKey()), remoteNodes.get(item.getKey())));
        remotePreviewRequests.keySet().removeIf(key -> {
            if (!contextChanged && java.util.Objects.equals(oldNodes.get(key), remoteNodes.get(key)))
                return false;
            browser.thumbnails.loading.remove(key);
            return true;
        });
        remotePreviewRetryAfter.keySet().removeIf(key -> contextChanged || !java.util.Objects.equals(oldNodes.get(key), remoteNodes.get(key)));
        remoteRecents.clear();
        if (remoteListing != null)
            remoteListing.recent().stream().map(paths::get).filter(java.util.Objects::nonNull)
                         .forEach(remoteRecents::add);
        remoteRoot = entries.get(listing.nodes().getFirst().id());
        browser.scannedRoot = remoteRoot;
        remoteCurrent = paths.get(listing.current());
        remoteCurrentLabel = listing.currentLabel();
        catalogContext = listing.context();
        displayedCatalog = listing;
        displayedRemoteNodes = java.util.List.copyOf(richerNodes);
        retryRemotePreviews = false;
        invalidateStaleCatalogContext();
        browser.rebuildTree();
        refreshRemoteLevels();
        showIdleStatus();
    }

    /**
     * Builds the tree entries of a catalog listing under synthetic client paths (never host paths) and fills the
     * path lookups; returns the entries by node id and records each node's path in {@code paths}.
     */
    private Map<java.util.UUID, Entry> projectCatalog(dmmt.remote.RemoteMapCatalog.Listing listing,
                                                      Map<java.util.UUID, Path> paths)
    {
        var entries = new java.util.LinkedHashMap<java.util.UUID, Entry>();
        var richer = new HashMap<java.util.UUID, dmmt.remote.RemoteMaps.Node>();
        if (remoteListing != null)
            remoteListing.nodes().forEach(n -> richer.put(n.id(), n));
        for (var node : listing.nodes())
        {
            Path parent = node.parent() == null ? Path.of(".dmmt-remote-library") : paths.get(node.parent());
            String suffix = switch (node.kind())
            {
                case FOLDER -> "";
                case MAP -> ".dmmap";
                case MULTILEVEL -> ".dmlevels";
            };
            Path path = parent.resolve(node.id() + suffix).toAbsolutePath().normalize();
            paths.put(node.id(), path);
            var entry = new Entry(node.kind() == dmmt.remote.RemoteMapCatalog.Kind.FOLDER
                                  ? MapLibraryService.Kind.FOLDER : MapLibraryService.Kind.MAP, node.name(), path,
                                  node.kind() == dmmt.remote.RemoteMapCatalog.Kind.FOLDER ? null : path,
                                  new java.util.ArrayList<>(), richer.containsKey(node.id()) ? richer.get(node.id()).tags() : java.util.List.of());
            entries.put(node.id(), entry);
            remoteIds.put(path, node.id());
            remoteEntries.put(path, entry);
            if (richer.containsKey(node.id()))
                remoteNodes.put(path, richer.get(node.id()));
            if (node.parent() != null)
                entries.get(node.parent()).children().add(entry);
        }
        return entries;
    }

    /** Clears the status line once no command, preview retry or polling failure is outstanding. */
    private void showIdleStatus()
    {
        if (!remoteCommandPending && remotePreviewRetryAfter.isEmpty() && remotePollingFailures.isEmpty())
            browser.catalogStatus.setText(remoteConnection == null ? "Host library is read-only." : "");
    }

    boolean remoteActionUnavailable()
    {
        if (remoteConnection != null)
            return false;
        if (remoteCatalog == null)
            return false;
        browser.catalogStatus.setText("This host library action is not integrated yet. No local file operation was started.");
        return true;
    }

    void remoteContext(java.util.UUID context)
    {
        if (remoteCatalog == null)
            return;
        displayedContext = context;
        if (!java.util.Objects.equals(context, catalogContext))
        {
            remoteLevels = java.util.List.of();
            remoteCurrentLevelId = null;
            notifyRemoteLevels();
        }
        invalidateStaleCatalogContext();
        browser.updateCurrentMap();
    }

    void invalidateStaleCatalogContext()
    {
        if (displayedContext != null && catalogContext != null && !displayedContext.equals(catalogContext))
        {
            remoteCurrent = null;
            remoteCurrentLabel = "Host map changed - refresh library";
        }
    }

    @Override
    public void importMaps(String action, Path destination)
    {
        transfers.importMaps(action, destination);
    }

    @Override
    public void export(java.util.List<Entry> maps)
    {
        transfers.export(maps);
    }

    @Override
    public void manageLevels(Entry entry)
    {
        levelTransfers.manageLevels(entry);
    }

    @Override
    public Object snapshot()
    {
        return remoteListing;
    }

    @Override
    public void createFolder(Path parent, String name, Object snapshot)
    {
        sendRemote("createFolder", java.util.List.of(), parent, name, null, (dmmt.remote.RemoteMaps.Listing) snapshot);
    }

    @Override
    public void rename(Entry entry, String name, Object snapshot)
    {
        sendRemote("rename", java.util.List.of(entry), null, name, null, (dmmt.remote.RemoteMaps.Listing) snapshot);
    }

    @Override
    public void copy(java.util.List<Entry> maps)
    {
        dispatchRemote("copy", maps, null);
    }

    @Override
    public void delete(Entry entry, Object snapshot)
    {
        sendRemote("delete", java.util.List.of(entry), null, null, null, (dmmt.remote.RemoteMaps.Listing) snapshot);
    }

    @Override
    public void deleteMaps(java.util.List<Entry> maps, Object snapshot)
    {
        sendRemote("delete", maps, null, null, null, (dmmt.remote.RemoteMaps.Listing) snapshot);
    }

    @Override
    public void move(Entry entry, Path targetFolder)
    {
        dispatchRemote("move", java.util.List.of(entry), targetFolder);
    }

    @Override
    public void open(Path map)
    {
        Entry entry = remoteEntries.get(map);
        if (entry != null)
            dispatchRemote("open", java.util.List.of(entry), null);
    }

    @Override
    public String folderLabel(Path folder)
    {
        Entry entry = remoteEntries.get(folder);
        return entry == null ? "Library" : entry.name();
    }
}
