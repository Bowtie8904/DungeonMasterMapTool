package dmmt.ui;

import dmmt.service.MapLibraryService;
import dmmt.service.MapLibraryService.Entry;

import java.nio.file.Path;
import java.util.function.Consumer;

/**
 * Callbacks of the {@link MapBrowser} into the application: map creation, import and export, opening maps, the open
 * map's state and background library operations.
 */
public interface MapBrowserHost
{
    void newMap();

    void newMapIn(Path folder);

    void importMap(Path suggestedFolder);

    void importMapFolder(Path suggestedFolder);

    void saveMap();

    void rotateMap(boolean clockwise);

    void openMap(Path mapFile);

    /**
     * The open map: the {@code .dmmap} file, or the {@code .dmlevels} manifest of an open multilevel map.
     */
    Path currentMapFile();

    /**
     * Name of the open level of a multilevel map, {@code null} for ordinary maps.
     */
    default String currentLevelName()
    {
        return null;
    }

    /**
     * Where online players currently are; several entries when the DM split them across maps or levels.
     */
    default java.util.List<MapBrowser.PlayerLocation> playerLocations() { return java.util.List.of(); }

    /**
     * Imports several dd2vtt files as the levels of one multilevel map.
     */
    void importMultiLevelMap(Path suggestedFolder);

    /**
     * Merges library maps into a new multilevel map (the maps are moved into it).
     */
    void mergeIntoMultiLevelMap(java.util.List<Entry> maps);

    /**
     * Opens the level dialog of a multilevel map.
     */
    void manageLevels(Path manifestFile);

    /**
     * Exports the maps into one {@code .dmmpack} archive chosen by the user.
     */
    void exportMaps(java.util.List<Entry> maps);

    /**
     * Edits one map's tags, or adds tags to every selected map.
     */
    void manageTags(java.util.List<Entry> maps);

    /**
     * Maps were dropped onto another map ({@code dragged} never contains {@code target}): ordinary maps only
     * create a multilevel map; otherwise everything is added to / merged into the target if it is a multilevel
     * map, else into the first dragged multilevel map. The host shows the level dialog first.
     */
    void dropMapOnMap(java.util.List<Entry> dragged, Entry target);

    /**
     * Splits a multilevel map into separate maps (after a confirmation).
     */
    void dissolveMultiLevel(Path manifestFile);

    /**
     * Runs a library operation in the background. The host saves the open map first if it lives under
     * {@code affectedPath} and fixes up its own references afterwards. {@code onDone} runs on the FX thread.
     */
    void runLibraryOperation(String busyMessage, Path affectedPath, MapBrowser.LibraryOperation operation,
                             Consumer<MapLibraryService.Result> onDone);
}
