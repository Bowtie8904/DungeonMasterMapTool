package dmmt.online;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.text.TextCatalog;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Test access to catalog folders: the combined envelope the host serves for a category, read from its folder (or an
 * old single file), and copies of a category into a test's own catalog folder.
 * <p>
 * Production data: only for {@link ProductionDataValidityTest}. Tests use {@link TestCatalogs} (see docs/DEVELOPMENT.md, "Test data").
 */
@Deprecated
public final class LiveCatalogs {
    /** The maintained catalogs. */
    public static final Path LIVE = Path.of("dmmap-daggerheart");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private LiveCatalogs() { }

    private static String category(String name) {
        return name.endsWith(".json") ? name.substring(0, name.length() - 5) : name;
    }

    /** The maintained category's combined envelope ({@code "items"} or {@code "items.json"}). */
    public static ObjectNode read(String category) {
        return read(LIVE, category);
    }

    /** The combined envelope of a category of {@code root}: its folder, else its single file. */
    public static ObjectNode read(Path root, String category) {
        String name = category(category);
        try {
            if (Files.isDirectory(root.resolve(name))) return CatalogFolders.readFolder(root.resolve(name), name).file();
            return (ObjectNode) MAPPER.readTree(root.resolve(name + ".json").toFile());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The categories of {@code root} ({@code "items"}, ...), folders and single files, sorted. */
    public static List<String> categories(Path root) {
        List<String> names = new ArrayList<>();
        try (var files = Files.list(root)) {
            for (Path path : files.toList()) {
                String name = path.getFileName().toString();
                if (CatalogFolders.isCategoryFolder(root, name)) names.add(name);
                else if (name.endsWith(".json") && !TextCatalog.FILE.equals(name) && Files.isRegularFile(path) && !names.contains(category(name))) names.add(category(name));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        names.sort(Comparator.naturalOrder());
        return names;
    }

    /** Copies one category of {@code from} (its folder, else its single file) into {@code to}. */
    public static void copy(Path from, String category, Path to) {
        String name = category(category);
        try {
            Path folder = from.resolve(name);
            if (!Files.isDirectory(folder)) {
                Files.copy(from.resolve(name + ".json"), to.resolve(name + ".json"));
                return;
            }
            Path target = Files.createDirectories(to.resolve(name));
            try (var files = Files.list(folder)) {
                for (Path file : files.toList())
                    if (file.getFileName().toString().endsWith(".json")) Files.copy(file, target.resolve(file.getFileName().toString()));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Writes {@code envelope} as the folder of its category in {@code root} (as the host's conversion of a single file would). */
    public static void write(Path root, String category, ObjectNode envelope) {
        String name = category(category);
        try {
            Path single = root.resolve(name + ".json");
            Files.writeString(single, MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(envelope));
            String problem = CatalogFolders.convertLegacy(root, name);
            if (problem != null) throw new IllegalStateException(problem);
            Files.deleteIfExists(root.resolve(name + ".json" + CatalogFolders.LEGACY_BACKUP));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
