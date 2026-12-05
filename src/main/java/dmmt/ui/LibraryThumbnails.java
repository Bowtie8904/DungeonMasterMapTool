package dmmt.ui;

import dmmt.service.MultiLevelService;
import dmmt.service.ThumbnailService;
import javafx.application.Platform;
import javafx.scene.image.Image;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The map browser's thumbnail cache. Thumbnails of the library on this PC are loaded (or created) in the background and
 * reloaded when their file changes; during a remote editor session they are host previews ({@link RemoteLibrarySource}).
 */
final class LibraryThumbnails {
    /**
     * A loaded thumbnail (or {@code null} image if the map has none), the file stamp it was loaded for and, for multilevel maps, the number of levels.
     */
    record Thumbnail(Image image, long stamp, int levels)
    {
    }

    private final MapBrowser browser;
    final Map<Path, Thumbnail> cache = new HashMap<>();
    final Set<Path> loading = new HashSet<>();
    /** Background thread for thumbnail loads and other library file work of the browser. */
    final ExecutorService loader = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "map-thumbnails");
        thread.setDaemon(true);
        return thread;
    });

    LibraryThumbnails(MapBrowser browser)
    {
        this.browser = browser;
    }

    /**
     * Drops cached thumbnails whose file changed on disk (e.g. after a save) so they are reloaded.
     */
    void invalidate()
    {
        if (browser.remote.remoteCatalog != null)
            return;
        cache.entrySet().removeIf(entry -> stamp(entry.getKey()) != entry.getValue().stamp());
        browser.tree.refresh();
    }

    /**
     * Modification stamp of what the thumbnail is derived from (thumbnail file if present, else the map file).
     */
    static long stamp(Path mapFile)
    {
        try
        {
            Path file = ThumbnailService.thumbnailFile(mapFile);
            if (MultiLevelService.isMultiLevelFile(mapFile))
            {
                // Level names/order live in the manifest, the picture in the thumbnail: either may change.
                long manifest = Files.getLastModifiedTime(mapFile).toMillis();
                return Files.isRegularFile(file) ? Math.max(manifest, Files.getLastModifiedTime(file).toMillis()) : manifest;
            }
            if (ThumbnailService.isPackage(mapFile) && Files.isRegularFile(file))
            {
                return Files.getLastModifiedTime(file).toMillis();
            }
            return Files.getLastModifiedTime(mapFile).toMillis();
        }
        catch (IOException exception)
        {
            return -1;
        }
    }

    /**
     * Number of levels of a multilevel map (once its thumbnail was loaded), else 0.
     */
    int levelCount(Path mapFile)
    {
        Thumbnail cached = cache.get(mapFile.toAbsolutePath().normalize());
        return cached == null ? 0 : cached.levels();
    }

    /**
     * The cached thumbnail, or {@code null} while it is loading (a background load is started) or missing.
     */
    Image thumbnailFor(Path mapFile)
    {
        if (browser.remote.remoteConnection != null)
            return browser.remote.remoteThumbnail(mapFile);
        if (browser.remote.remoteCatalog != null)
            return null;
        Path key = mapFile.toAbsolutePath().normalize();
        Thumbnail cached = cache.get(key);
        if (cached != null)
        {
            return cached.image();
        }
        if (loading.add(key))
        {
            long generation = browser.remote.catalogGeneration;
            loader.execute(() -> load(key, generation));
        }
        return null;
    }

    /** Loads one local thumbnail on the loader thread and stores it on the FX thread unless the browser went remote. */
    private void load(Path key, long generation)
    {
        if (generation != browser.remote.catalogGeneration)
            return;
        Image image = null;
        int levels = 0;
        try
        {
            byte[] png = browser.library.loadOrCreateThumbnail(key);
            if (png != null)
            {
                image = new Image(new ByteArrayInputStream(png));
            }
        }
        catch (IOException | RuntimeException ignored)
        {
            // No thumbnail: the placeholder stays.
        }
        if (MultiLevelService.isMultiLevelFile(key))
        {
            try
            {
                levels = browser.library.multiLevels().loadManifest(key).getLevels().size();
            }
            catch (IOException | RuntimeException ignored)
            {
                // the tooltip just has no level count
            }
        }
        Image loaded = image;
        int levelCount = levels;
        long stamp = stamp(key);
        Platform.runLater(() -> {
            if (generation != browser.remote.catalogGeneration)
                return;
            loading.remove(key);
            cache.put(key, new Thumbnail(loaded, stamp, levelCount));
            browser.tree.refresh();
            browser.recent.list.refresh();
        });
    }
}
