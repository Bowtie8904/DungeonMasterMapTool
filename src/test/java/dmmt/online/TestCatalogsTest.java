package dmmt.online;

import dmmt.online.text.TextCatalog;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The test-owned catalogs and texts stay usable on the host; {@code web/src/test-catalogs.test.ts} checks the same in the browser. */
class TestCatalogsTest {
    private static final String GENERATOR = "node web/scripts/generate-test-texts.mjs";

    @Test
    void everyTestCategoryLoadsAndValidatesOnTheHost() throws Exception {
        HostCatalog.Snapshot snapshot = new HostCatalog().snapshot(TestCatalogs.ROOT);
        assertEquals(CatalogFiles.CATEGORIES, snapshot.categories());
        for (String category : CatalogFiles.CATEGORIES) {
            ObjectNode file = TestCatalogs.read(category);
            assertEquals(2, file.path("version").asInt(), category);
            assertDoesNotThrow(() -> CatalogFiles.validate(file, category), category);
        }
    }

    @Test
    void theTestTextsHoldEveryKeyOfTheKeyList() throws Exception {
        var file = new ObjectMapper().readTree(TestCatalogs.ROOT.resolve(TextCatalog.FILE).toFile());
        assertEquals(List.of(), TextCatalog.problems(file, TextCatalog.KEYS),
                "The test texts do not match texts-keys.json. Run `" + GENERATOR + "` from the project root.");
    }

    @Test
    void theTestTextsAreTheTextsInUse() {
        assertSame(TestCatalogs.texts(), TextCatalog.current());
    }

    @Test
    void entriesAndCopies(@TempDir Path temp) {
        assertEquals("Test Linked Lantern", TestCatalogs.entry("items", "test-linked-lantern").path("name").asText());
        assertThrows(AssertionError.class, () -> TestCatalogs.entry("items", "no-such-entry"));
        Path copy = TestCatalogs.copyAll(temp.resolve("catalogs"));
        assertTrue(Files.isRegularFile(copy.resolve(TextCatalog.FILE)));
        assertEquals(TestCatalogs.read("weapons"), TestCatalogs.read(copy, "weapons"));
        assertSame(TextCatalog.load(copy).getClass(), TextCatalog.class);
    }
}
