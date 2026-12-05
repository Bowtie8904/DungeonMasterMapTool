package dmmt.online;

import dmmt.online.text.TextCatalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Test access to the test-owned catalogs in {@code src/test/resources/test-catalogs}, shared with the browser tests
 * ({@code web/src/test-support/test-catalogs.ts}). The folder has the production catalog folder's format (one folder per category,
 * one file per entry, a {@code texts.json} at the root) but holds small, fictional entries named after the mechanism they exercise
 * ("Test Linked Lantern", "Test Pool Card"). Tests use these instead of the production catalogs, so a fix in the production data
 * never breaks a test. Add an entry there when a test needs a mechanism none of the entries shows; never copy a production entry.
 */
public final class TestCatalogs {
    /** The test catalog folder. */
    public static final Path ROOT = Path.of("src", "test", "resources", "test-catalogs");
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static TextCatalog texts;

    private TestCatalogs() { }

    private static String category(String name) {
        return name.endsWith(".json") ? name.substring(0, name.length() - 5) : name;
    }

    /** A test category's combined envelope as the host serves it ({@code "items"} or {@code "items.json"}); a fresh copy. */
    public static ObjectNode read(String category) {
        return read(ROOT, category);
    }

    /** The combined envelope of a category of {@code root} (a test's own catalog folder): its folder, else its single file. */
    public static ObjectNode read(Path root, String category) {
        String name = category(category);
        try {
            if (Files.isDirectory(root.resolve(name))) return CatalogFolders.readFolder(root.resolve(name), name).file();
            return (ObjectNode) MAPPER.readTree(root.resolve(name + ".json").toFile());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A fresh copy of the entry {@code id} of a test category; fails naming the category when it has none. */
    public static ObjectNode entry(String category, String id) {
        for (JsonNode entry : read(category).path("entries"))
            if (id.equals(entry.path("id").asText())) return (ObjectNode) entry;
        throw new AssertionError("The test catalog " + category(category) + " has no entry \"" + id + "\" (" + ROOT.resolve(category(category)) + ").");
    }

    /** Copies one test category folder into {@code to} (a test's own catalog folder). */
    public static void copy(String category, Path to) {
        copyFolder(ROOT.resolve(category(category)), to.resolve(category(category)));
    }

    /** Copies every test category and the test texts into {@code to}, a catalog folder a test can host or change. */
    public static Path copyAll(Path to) {
        try {
            Files.createDirectories(to);
            try (var entries = Files.list(ROOT)) {
                for (Path path : entries.toList()) {
                    if (Files.isDirectory(path)) copyFolder(path, to.resolve(path.getFileName().toString()));
                    else Files.copy(path, to.resolve(path.getFileName().toString()));
                }
            }
            return to;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void copyFolder(Path from, Path to) {
        try {
            Files.createDirectories(to);
            try (var files = Files.list(from)) {
                for (Path file : files.toList())
                    if (file.getFileName().toString().endsWith(".json")) Files.copy(file, to.resolve(file.getFileName().toString()));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Writes {@code envelope} as the folder of its category in {@code root} (as the host's conversion of a single file would). */
    public static void write(Path root, String category, ObjectNode envelope) {
        String name = category(category);
        try {
            Files.writeString(root.resolve(name + ".json"), MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(envelope));
            String problem = CatalogFolders.convertLegacy(root, name);
            if (problem != null) throw new IllegalStateException(problem);
            Files.deleteIfExists(root.resolve(name + ".json" + CatalogFolders.LEGACY_BACKUP));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The test texts ({@code test-catalogs/texts.json}), the texts in use in every test (see {@code TestTextsExtension}). */
    public static synchronized TextCatalog texts() {
        if (texts == null) {
            try {
                texts = TextCatalog.parse(Files.readAllBytes(ROOT.resolve(TextCatalog.FILE)), ROOT.resolve(TextCatalog.FILE).toString());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return texts;
    }
}
