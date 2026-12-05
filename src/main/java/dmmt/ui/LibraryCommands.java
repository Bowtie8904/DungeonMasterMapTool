package dmmt.ui;

import dmmt.service.MapLibraryService;
import dmmt.service.MapLibraryService.Entry;
import org.kordamp.ikonli.materialdesign2.MaterialDesignF;
import org.kordamp.ikonli.materialdesign2.MaterialDesignR;

import java.nio.file.Path;
import java.util.Optional;

/**
 * The map browser's library commands: they ask for names and confirmations and hand the change to the library the
 * browser shows ({@link LocalLibrarySource} or {@link RemoteLibrarySource}).
 */
final class LibraryCommands
{
    private final MapBrowser browser;

    LibraryCommands(MapBrowser browser)
    {
        this.browser = browser;
    }

    /** The library the actions go to: the host's while a remote editor connection is open, else the one on this PC. */
    private LibrarySource source()
    {
        return browser.remote.remoteConnection != null ? browser.remote : browser.local;
    }

    void createFolder(Path parent)
    {
        if (browser.remote.remoteActionUnavailable())
            return;
        Object snapshot = source().snapshot();
        Optional<String> name = Dialogs.askText(browser.window(), "New folder",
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
        if (browser.remote.remoteActionUnavailable())
            return;
        Object snapshot = source().snapshot();
        String kind = entry.isFolder() ? "folder" : "map";
        Optional<String> name = Dialogs.askText(browser.window(), "Rename " + kind, "Rename \"" + entry.name() + "\"",
                                                MaterialDesignR.RENAME_BOX, "Rename", entry.name(), MapLocationDialog::nameProblem);
        if (name.isEmpty() || name.get().equals(entry.name()))
        {
            return;
        }
        source().rename(entry, name.get(), snapshot);
    }

    void copyMaps(java.util.List<Entry> maps)
    {
        if (browser.remote.remoteActionUnavailable())
            return;
        source().copy(maps);
    }

    void deleteMaps(java.util.List<Entry> maps)
    {
        if (browser.remote.remoteActionUnavailable())
            return;
        Object snapshot = source().snapshot();
        if (maps.size() == 1)
        {
            delete(maps.get(0));
            return;
        }
        String names = String.join("\n", maps.stream().map(Entry::name).toList());
        boolean confirmed = Dialogs.confirmDanger(browser.window(), "Delete maps", "Delete " + maps.size() + " maps?",
                                                  "These maps and all of their images and saved state will be permanently deleted from disk:\n\n"
                                                          + names + "\n\nThis cannot be undone.", "Delete");
        if (!confirmed)
        {
            return;
        }
        source().deleteMaps(maps, snapshot);
    }

    void delete(Entry entry)
    {
        if (browser.remote.remoteActionUnavailable())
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
        boolean confirmed = Dialogs.confirmDanger(browser.window(), "Delete " + (entry.isMap() ? "map" : "folder"),
                                                  "Delete \"" + entry.name() + "\"?", message + "\n\nThis cannot be undone.", "Delete");
        if (!confirmed)
        {
            return;
        }
        source().delete(entry, snapshot);
    }

    void move(Entry entry, Path targetFolder)
    {
        if (browser.remote.remoteActionUnavailable())
            return;
        source().move(entry, targetFolder);
    }

    void openMap(Path path)
    {
        if (browser.remote.remoteActionUnavailable())
            return;
        source().open(path);
    }

    void importAction(String action, Path destination)
    {
        if (browser.remote.remoteActionUnavailable())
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

    String folderLabel(Path folder)
    {
        return source().folderLabel(folder);
    }
}
