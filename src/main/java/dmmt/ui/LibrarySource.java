package dmmt.ui;

import dmmt.service.MapLibraryService.Entry;

import java.nio.file.Path;
import java.util.List;

/**
 * Where the map browser's library lives and how its actions reach it: the map folder on this PC
 * ({@link LocalLibrarySource}) or the host's library over a remote editor connection ({@link RemoteLibrarySource}). The
 * browser asks the user (names, confirmations) and then hands the action to the source; the source applies it and
 * refreshes the browser when it is done.
 */
interface LibrarySource
{
    /**
     * The library state an action is started from, taken before the browser asks the user anything. The remote source
     * refuses an action whose library changed in the meantime; the local source returns null.
     */
    Object snapshot();

    void createFolder(Path parent, String name, Object snapshot);

    void rename(Entry entry, String name, Object snapshot);

    void copy(List<Entry> maps);

    /** Deletes one map or folder the user confirmed. */
    void delete(Entry entry, Object snapshot);

    /** Deletes several maps the user confirmed. */
    void deleteMaps(List<Entry> maps, Object snapshot);

    void move(Entry entry, Path targetFolder);

    void open(Path map);

    /** Imports maps into {@code destination}; {@code action} is "import", "importFolder" or "importMultiLevel". */
    void importMaps(String action, Path destination);

    void export(List<Entry> maps);

    void manageLevels(Entry entry);

    /** The name of a folder as the browser shows it ("Library" for the root). */
    String folderLabel(Path folder);
}
