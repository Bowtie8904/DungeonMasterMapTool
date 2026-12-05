package dmmt.ui;

import dmmt.service.MapLibraryService;
import dmmt.service.MapLibraryService.Entry;
import javafx.scene.control.TreeItem;
import javafx.scene.input.MouseButton;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;

import static dmmt.ui.MapBrowser.*;

/**
 * Dragging maps and folders in the library tree: which drags may start, what a drop onto a folder or a map does
 * (move or merge into a multilevel map), the drop hint, and applying a drop.
 */
final class LibraryDragDrop {
    private final MapBrowser browser;
    /**
     * What dropping a dragged library entry onto a cell does.
     */
    enum DropAction
    {
        MOVE,
        CREATE_MULTILEVEL,
        ADD_TO_MULTILEVEL,
        MERGE_MULTILEVEL
    }

    java.util.List<Entry> draggedEntries;

    LibraryDragDrop(MapBrowser browser) {
        this.browser = browser;
    }

    boolean canStartLibraryDrag(Entry entry, MouseButton button)
    {
        return (browser.remote.remoteCatalog == null || browser.remote.remoteConnection != null)
                && entry != null && !browser.isRoot(entry) && button == MouseButton.PRIMARY;
    }

    Path dropFolder(Entry target)
    {
        if (target == null)
        {
            return browser.libraryRoot();
        }
        return target.isFolder() ? target.path() : target.containingFolder();
    }

    boolean canDrop(Entry dragged, Path targetFolder)
    {
        Path target = targetFolder.toAbsolutePath().normalize();
        if (target.equals(dragged.containingFolder().toAbsolutePath().normalize()))
        {
            return false;
        }
        return !dragged.isFolder() || !target.startsWith(dragged.path().toAbsolutePath().normalize());
    }

    /**
     * Dropping maps onto another map merges them; anything else dropped somewhere moves it to that folder.
     */
    DropAction dropAction(java.util.List<Entry> dragged, Entry target)
    {
        if (dragged == null || dragged.isEmpty())
        {
            return null;
        }
        boolean onlyMaps = dragged.stream().allMatch(Entry::isMap);
        if (target != null && target.isMap() && onlyMaps)
        {
            java.util.List<Entry> others = othersThan(dragged, target);
            if (others.isEmpty())
            {
                return null;
            }
            boolean anyMulti = others.stream().anyMatch(Entry::isMultiLevel);
            if (!anyMulti && !target.isMultiLevel())
            {
                return DropAction.CREATE_MULTILEVEL;
            }
            return anyMulti && (target.isMultiLevel() || others.stream().filter(Entry::isMultiLevel).count() > 1)
                   ? DropAction.MERGE_MULTILEVEL : DropAction.ADD_TO_MULTILEVEL;
        }
        Path folder = dropFolder(target);
        return dragged.stream().anyMatch(entry -> canDrop(entry, folder)) ? DropAction.MOVE : null;
    }

    /**
     * The dragged maps without {@code target}.
     */
    static java.util.List<Entry> othersThan(java.util.List<Entry> dragged, Entry target)
    {
        if (target == null || target.mapFile() == null)
        {
            return dragged;
        }
        Path targetFile = target.mapFile().toAbsolutePath().normalize();
        return dragged.stream()
                      .filter(entry -> entry.mapFile() == null || !entry.mapFile().toAbsolutePath().normalize().equals(targetFile))
                      .toList();
    }

    static String dropHint(DropAction action, java.util.List<Entry> dragged, Entry target)
    {
        int count = othersThan(dragged, target).size();
        String maps = count > 1 ? " (" + count + " maps)" : "";
        return switch (action)
        {
            case CREATE_MULTILEVEL -> "Create a multilevel map" + maps;
            case ADD_TO_MULTILEVEL -> "Add to the multilevel map" + maps;
            case MERGE_MULTILEVEL -> "Merge into a multilevel map" + maps;
            case MOVE -> null;
        };
    }

    /**
     * What a drag starting at {@code item} carries: all selected entries if {@code item} is selected (in tree order,
     * without the library root and without entries inside another selected folder), else just {@code item}.
     */
    java.util.List<Entry> draggedSelection(TreeItem<Entry> item)
    {
        java.util.List<TreeItem<Entry>> selected = new java.util.ArrayList<>(browser.tree.getSelectionModel().getSelectedItems());
        if (!selected.contains(item))
        {
            return item.getValue() == null || browser.isRoot(item.getValue()) ? java.util.List.of() : java.util.List.of(item.getValue());
        }
        selected.removeIf(candidate -> candidate == null || candidate.getValue() == null || browser.isRoot(candidate.getValue()));
        selected.sort(java.util.Comparator.comparingInt(browser.tree::getRow));
        java.util.List<Entry> entries = new java.util.ArrayList<>();
        for (TreeItem<Entry> candidate : selected)
        {
            Path path = candidate.getValue().path().toAbsolutePath().normalize();
            boolean insideSelectedFolder = selected.stream().anyMatch(other -> other != candidate
                    && other.getValue().isFolder()
                    && path.startsWith(other.getValue().path().toAbsolutePath().normalize()));
            if (!insideSelectedFolder)
            {
                entries.add(candidate.getValue());
            }
        }
        return entries;
    }

    /**
     * Moves several entries into {@code targetFolder}; ones that cannot be moved are skipped and listed afterwards.
     */
    void moveAll(java.util.List<Entry> entries, Path targetFolder)
    {
        if (browser.remote.dispatchRemote("move", entries, targetFolder))
            return;
        if (browser.remote.remoteActionUnavailable())
            return;
        java.util.List<Entry> movable = entries.stream().filter(entry -> canDrop(entry, targetFolder)).toList();
        if (movable.size() == 1 && entries.size() == 1)
        {
            browser.commands.move(movable.get(0), targetFolder);
            return;
        }
        java.util.List<String> skipped = new java.util.ArrayList<>();
        for (Entry entry : entries)
        {
            if (!movable.contains(entry) && entry.isFolder()
                    && targetFolder.toAbsolutePath().normalize().startsWith(entry.path().toAbsolutePath().normalize()))
            {
                skipped.add(entry.name() + ": a folder cannot be moved into itself.");
            }
        }
        java.util.List<Path> destinations = new java.util.ArrayList<>();
        // The open map may be among them: the library root makes the host save it first and follow the move.
        browser.host.runLibraryOperation("Moving " + movable.size() + " items…", browser.library.getRoot(), () -> {
            java.util.Map<Path, Path> moved = new java.util.LinkedHashMap<>();
            for (Entry entry : movable)
            {
                try
                {
                    moved.putAll(browser.library.move(entry, targetFolder).movedMaps());
                    destinations.add(targetFolder.resolve(entry.path().getFileName()));
                }
                catch (IOException | RuntimeException ex)
                {
                    skipped.add(entry.name() + ": " + ex.getMessage());
                }
            }
            return new MapLibraryService.Result(moved, null);
        }, result -> {
            for (Entry entry : movable)
            {
                if (entry.isFolder())
                {
                    browser.remapExpanded(entry.path(), targetFolder.resolve(entry.path().getFileName()));
                }
            }
            browser.expandedFolders.add(targetFolder.toAbsolutePath().normalize());
            browser.refresh();
            if (!destinations.isEmpty())
            {
                Entry first = movable.get(0);
                Path firstMap = first.isMap() ? result.movedMaps().get(first.mapFile().toAbsolutePath().normalize()) : null;
                browser.select(firstMap != null ? firstMap : destinations.get(0));
            }
            if (!skipped.isEmpty())
            {
                Dialogs.error(browser.window(), skipped.size() + (skipped.size() == 1 ? " item was" : " items were")
                        + " not moved", String.join("\n", skipped));
            }
        });
    }
}
