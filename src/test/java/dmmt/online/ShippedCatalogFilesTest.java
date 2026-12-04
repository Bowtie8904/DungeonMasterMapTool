package dmmt.online;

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
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The maintained catalog files are the source of truth (user decision 2026-12-04): the DM edits them in the catalog editor and
 * nothing regenerates them. This is the host side of the guard that replaced {@code rewrite-catalogs --check} (the browser side is
 * web/src/automation-v2/shipped-catalogs.test.ts): every shipped file loads and validates on the host without a warning, holds v2
 * automation sources only, and is already in the format the host writes (an entry PUT), so a save of one entry never changes another
 * file and a save of an unchanged entry rewrites its own bytes.
 */
class ShippedCatalogFilesTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void everyShippedCategoryLoadsAndValidatesOnTheHostWithoutAWarning() throws Exception {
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
            snapshot = new HostCatalog().snapshot(LiveCatalogs.LIVE);
        } finally {
            logger.removeHandler(handler);
        }
        assertEquals(List.of(), warnings);
        assertEquals(CatalogFiles.CATEGORIES, snapshot.categories());
        for (String category : CatalogFiles.CATEGORIES) {
            ObjectNode file = (ObjectNode) snapshot.document(category);
            assertEquals(2, file.path("version").asInt(), category);
            assertDoesNotThrow(() -> CatalogFiles.validate(file.deepCopy(), category), category);
        }
    }

    @Test
    void everyShippedAutomationSourceIsV2() throws Exception {
        int sources = 0;
        for (String category : CatalogFiles.CATEGORIES) {
            JsonNode file = LiveCatalogs.read(category);
            List<String> v1 = new ArrayList<>();
            for (JsonNode entry : file.path("entries")) sources += collect(entry, category + "/" + entry.path("id").asText(), v1);
            assertEquals(List.of(), v1, category);
            // A version-2 envelope rejects any v1 source (the TypeScript loader does the same).
            assertTrue(CatalogSources.validate(file, CatalogSources.Options.NONE).stream().allMatch(source -> "v2".equals(source.kind())), category);
        }
        assertTrue(sources > 1000, "explicit automation sources: " + sources);
    }

    /** Counts the explicit sources of an entry (its own, its features' and spells', depth first) and names the v1 ones. */
    private static int collect(JsonNode source, String where, List<String> v1) {
        int count = 0;
        if (source.has("automation")) {
            count++;
            if (!CatalogSources.isV2(source.get("automation"))) v1.add(where);
        }
        for (String key : List.of("features", "spells"))
            for (JsonNode child : source.path(key)) count += collect(child, where + "/" + child.path("name").asText(), v1);
        return count;
    }

    @Test
    void everyShippedFileIsInTheFormatTheHostWrites() throws Exception {
        List<String> differing = new ArrayList<>();
        int files = 0;
        for (String category : CatalogFiles.CATEGORIES) {
            try (var list = Files.list(LiveCatalogs.LIVE.resolve(category))) {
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
                    files++;
                }
            }
        }
        assertEquals(List.of(), differing);
        assertTrue(files > CatalogFiles.CATEGORIES.size(), "files: " + files);
    }
}
