package dmmt.online;

import dmmt.online.text.TextCatalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.CatalogSources;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The only test that reads the production data ({@code dmmap-daggerheart/}), and only to check that it is valid: every catalog
 * file parses, loads on the host without a warning and passes the catalog and automation validators, holds v2 automation only and
 * is in the format the host writes; {@code texts.json} holds exactly the keys of {@code texts-keys.json} with their allowed
 * placeholders, and the application's classpath copy is that file. It never checks what the entries or texts say, nor how many there
 * are: the catalogs change with every fix, and the tests of the mechanisms use the test catalogs ({@link TestCatalogs}). The browser
 * side is {@code web/src/production-data-validity.test.ts}.
 */
class ProductionDataValidityTest {
    /** The production catalog folder. */
    private static final Path PRODUCTION = Path.of("dmmap-daggerheart");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void everyCategoryLoadsAndValidatesOnTheHostWithoutAWarning() throws Exception {
        List<String> warnings = new ArrayList<>();
        Logger logger = Logger.getLogger("dmmt.online");
        Handler handler = new Handler() {
            @Override public void publish(LogRecord record) { warnings.add(record.getLoggerName() + ": " + record.getMessage()); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        logger.addHandler(handler);
        HostCatalog.Snapshot snapshot;
        try {
            snapshot = new HostCatalog().snapshot(PRODUCTION);
        } finally {
            logger.removeHandler(handler);
        }
        assertEquals(List.of(), warnings);
        assertEquals(CatalogFiles.CATEGORIES, snapshot.categories());
        for (String category : CatalogFiles.CATEGORIES) {
            ObjectNode file = (ObjectNode) snapshot.document(category);
            assertEquals(2, file.path("version").asInt(), category);
            assertDoesNotThrow(() -> CatalogFiles.validate(file.deepCopy(), category), category);
            CatalogFiles.Document document = CatalogFiles.read(PRODUCTION, category);
            assertDoesNotThrow(() -> CatalogFiles.validate(document.file(), category, document.bytes()), category);
        }
    }

    @Test
    void everyAutomationSourceIsV2() throws Exception {
        for (String category : CatalogFiles.CATEGORIES) {
            JsonNode file = CatalogFiles.read(PRODUCTION, category).file();
            List<String> v1 = new ArrayList<>();
            for (JsonNode entry : file.path("entries")) collectV1(entry, category + "/" + entry.path("id").asText(), v1);
            assertEquals(List.of(), v1, category);
            assertTrue(CatalogSources.validate(file, CatalogSources.Options.NONE).stream().allMatch(source -> "v2".equals(source.kind())), category);
        }
    }

    /** Names the v1 automation sources of an entry (its own, its features' and spells', depth first). */
    private static void collectV1(JsonNode source, String where, List<String> v1) {
        if (source.has("automation") && !CatalogSources.isV2(source.get("automation"))) v1.add(where);
        for (String key : List.of("features", "spells"))
            for (JsonNode child : source.path(key)) collectV1(child, where + "/" + child.path("name").asText(), v1);
    }

    @Test
    void everyFileIsInTheFormatTheHostWrites() throws Exception {
        List<String> differing = new ArrayList<>();
        for (String category : CatalogFiles.CATEGORIES) {
            try (var list = Files.list(PRODUCTION.resolve(category))) {
                for (Path path : list.sorted().toList()) {
                    String name = path.getFileName().toString();
                    if (!name.endsWith(".json")) continue;
                    byte[] bytes = Files.readAllBytes(path);
                    String text = new String(bytes, StandardCharsets.UTF_8);
                    String linefeed = text.contains("\r\n") ? "\r\n" : "\n";
                    // _category.json as CatalogFiles.createEntry writes it; an entry file as CatalogFiles.overwriteEntry does.
                    byte[] written = CatalogFolders.CATEGORY_FILE.equals(name)
                            ? CatalogFolders.entryBytes(MAPPER.readTree(bytes), " ", linefeed)
                            : CatalogFiles.entryText(bytes, MAPPER.readTree(bytes));
                    if (!java.util.Arrays.equals(bytes, written)) differing.add(category + "/" + name);
                }
            }
        }
        assertEquals(List.of(), differing);
    }

    /**
     * The application bundles exactly the item icons the catalogs reference (an entry's {@code image} or that of its
     * {@code _editorOriginal} snapshot): every reference resolves to a bundled icon, and no bundled icon is unreferenced.
     */
    @Test
    void theBundledItemIconsAreExactlyTheReferencedOnes() throws Exception {
        Set<String> referenced = new TreeSet<>();
        for (String category : CatalogFiles.CATEGORIES)
            for (JsonNode entry : CatalogFiles.read(PRODUCTION, category).file().path("entries"))
                for (JsonNode image : List.of(entry.path("image"), entry.path(CatalogFiles.EDITOR_ORIGINAL).path("image")))
                    if (!image.asText().isEmpty()) referenced.add(image.asText());
        Set<String> bundled = new TreeSet<>();
        Path root = Path.of("web", "public");
        try (var files = Files.walk(root.resolve("item-icons"))) {
            files.filter(path -> path.toString().endsWith(".svg"))
                    .forEach(path -> bundled.add("/" + root.relativize(path).toString().replace('\\', '/')));
        }
        List<String> missing = referenced.stream().filter(image -> !bundled.contains(image) || ItemArtwork.resource(image) == null).toList();
        assertEquals(List.of(), missing, "referenced by a catalog entry but not bundled");
        List<String> unreferenced = bundled.stream().filter(image -> !referenced.contains(image)).toList();
        assertEquals(List.of(), unreferenced, "bundled but referenced by no catalog entry: bundle only the icons the catalogs use");
    }

    @Test
    void theTextsHoldExactlyTheKnownKeysAndTheApplicationCarriesThem() throws Exception {
        Path file = PRODUCTION.resolve(TextCatalog.FILE);
        assertEquals(List.of(), TextCatalog.problems(MAPPER.readTree(file.toFile()), TextCatalog.KEYS));
        assertDoesNotThrow(() -> TextCatalog.load(PRODUCTION));
        // On the test classpath the test texts shadow the shipped copy (pom.xml testResources); the application's copy is the main
        // resource.
        assertArrayEquals(Files.readAllBytes(file), Files.readAllBytes(Path.of("target", "classes", "daggerheart", TextCatalog.FILE)),
                "the application's copy (pom.xml resources) is the shipped file");
        assertArrayEquals(Files.readAllBytes(TestCatalogs.ROOT.resolve(TextCatalog.FILE)), TextCatalog.shippedBytes(),
                "on the test classpath, the shipped texts are the test texts");
    }
}
