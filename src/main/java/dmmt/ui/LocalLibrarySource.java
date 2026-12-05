package dmmt.ui;

import dmmt.service.MapLibraryService;
import dmmt.service.MapLibraryService.Entry;
import javafx.scene.control.TreeItem;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static dmmt.ui.MapBrowser.LOG;

/**
 * The map folder on this PC: actions run as library operations of the browser's host (which saves and closes an open map
 * they touch) through {@link MapLibraryService}, then refresh the tree and select what they created.
 */
final class LocalLibrarySource implements LibrarySource
{
    private final MapBrowser browser;

    LocalLibrarySource(MapBrowser browser)
    {
        this.browser = browser;
    }

    @Override
    public Object snapshot()
    {
        return null;
    }

    @Override
    public void createFolder(Path parent, String name, Object snapshot)
    {
        Path[] created = new Path[1];
        LOG.info("Creating map folder '{}' in {}", name, parent);
        browser.host.runLibraryOperation("Creating folder…", null, () -> {
            created[0] = browser.library.createFolder(parent, name);
            return new MapLibraryService.Result(Map.of(), null);
        }, result -> {
            browser.expandedFolders.add(parent.toAbsolutePath().normalize());
            browser.refresh();
            browser.select(created[0]);
        });
    }

    @Override
    public void rename(Entry entry, String name, Object snapshot)
    {
        LOG.info("Renaming {} to '{}'", entry.path(), name);
        browser.host.runLibraryOperation("Renaming…", entry.path(), () -> browser.library.rename(entry, name), result -> {
            Path renamed = entry.containingFolder().resolve(name.trim());
            if (entry.isFolder())
            {
                browser.remapExpanded(entry.path(), renamed);
            }
            browser.refresh();
            Path newMapFile = result.movedMaps().get(entry.mapFile());
            browser.select(entry.isMap() && newMapFile != null ? newMapFile : renamed);
        });
    }

    @Override
    public void copy(List<Entry> maps)
    {
        List<Path> created = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        LOG.info("Duplicating {} maps", maps.size());
        browser.host.runLibraryOperation("Copying " + maps.size() + " maps…", browser.affectedOpenMap(maps), () -> {
            for (Entry map : maps)
            {
                try
                {
                    created.add(browser.library.copy(map).createdMap());
                }
                catch (IOException exception)
                {
                    LOG.warn("Could not duplicate map {}", map.path(), exception);
                    failures.add(map.name() + ": " + exception.getMessage());
                }
            }
            return new MapLibraryService.Result(Map.of(), null);
        }, result -> {
            browser.refresh();
            browser.tree.getSelectionModel().clearSelection();
            for (Path path : created)
            {
                TreeItem<Entry> item = browser.findItem(browser.tree.getRoot(), path.toAbsolutePath().normalize());
                if (item != null)
                {
                    browser.tree.getSelectionModel().select(item);
                }
            }
            browser.showBatchFailures("duplicated", failures);
        });
    }

    @Override
    public void delete(Entry entry, Object snapshot)
    {
        LOG.info("Deleting {} {}", entry.isMap() ? "map" : "folder", entry.path());
        browser.host.runLibraryOperation("Deleting…", entry.path(), () -> {
            browser.library.delete(entry);
            return new MapLibraryService.Result(Map.of(), null);
        }, result -> browser.refresh());
    }

    @Override
    public void deleteMaps(List<Entry> maps, Object snapshot)
    {
        List<String> failures = new ArrayList<>();
        LOG.info("Deleting {} maps", maps.size());
        browser.host.runLibraryOperation("Deleting " + maps.size() + " maps…", browser.affectedOpenMap(maps), () -> {
            for (Entry map : maps)
            {
                try
                {
                    browser.library.delete(map);
                }
                catch (IOException exception)
                {
                    LOG.warn("Could not delete map {}", map.path(), exception);
                    failures.add(map.name() + ": " + exception.getMessage());
                }
            }
            return new MapLibraryService.Result(Map.of(), null);
        }, result -> {
            browser.refresh();
            browser.showBatchFailures("deleted", failures);
        });
    }

    @Override
    public void move(Entry entry, Path targetFolder)
    {
        LOG.info("Moving {} to {}", entry.path(), targetFolder);
        browser.host.runLibraryOperation("Moving…", entry.path(), () -> browser.library.move(entry, targetFolder), result -> {
            Path destination = targetFolder.resolve(entry.path().getFileName());
            if (entry.isFolder())
            {
                browser.remapExpanded(entry.path(), destination);
            }
            browser.expandedFolders.add(targetFolder.toAbsolutePath().normalize());
            browser.refresh();
            Path newMapFile = entry.isMap() ? result.movedMaps().get(entry.mapFile()) : null;
            browser.select(newMapFile != null ? newMapFile : destination);
        });
    }

    @Override
    public void open(Path map)
    {
        browser.host.openMap(map);
    }

    @Override
    public void importMaps(String action, Path destination)
    {
        switch (action)
        {
            case "importFolder" -> browser.host.importMapFolder(destination);
            case "importMultiLevel" -> browser.host.importMultiLevelMap(destination);
            default -> browser.host.importMap(destination);
        }
    }

    @Override
    public void export(List<Entry> maps)
    {
        LOG.info("Exporting {} maps", maps.size());
        browser.host.exportMaps(maps);
    }

    @Override
    public void manageLevels(Entry entry)
    {
        browser.host.manageLevels(entry.mapFile());
    }

    @Override
    public String folderLabel(Path folder)
    {
        return folder.toAbsolutePath().normalize().equals(browser.library.getRoot()) ? "Library"
                                                                                    : folder.getFileName().toString();
    }
}
