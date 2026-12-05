package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.*;

/** The catalog folder layout's naming, order, assembly and the conversion of old single files. */
class CatalogFoldersTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    @TempDir Path temp;

    private static JsonNode fixture() throws Exception {
        try (InputStream in = CatalogFoldersTest.class.getResourceAsStream("/daggerheart/catalog-entry-file-names.json")) {
            assertNotNull(in);
            return MAPPER.readTree(in);
        }
    }

    private static List<String> texts(JsonNode list) {
        return StreamSupport.stream(list.spliterator(), false).map(JsonNode::asText).toList();
    }

    @Test
    void entryFileStemsFollowTheSharedFixture() throws Exception {
        for (JsonNode example : fixture().path("stems")) {
            Set<String> taken = new HashSet<>(Set.of("_category"));
            List<String> stems = texts(example.path("ids")).stream().map(id -> CatalogFolders.stem(id, taken)).toList();
            assertEquals(texts(example.path("stems")), stems, example.path("ids").toString());
        }
    }

    @Test
    void entryOrderFollowsTheSharedFixture() throws Exception {
        for (JsonNode example : fixture().path("order"))
            assertEquals(texts(example.path("expected")), CatalogFolders.order(example.path("order"), texts(example.path("files"))),
                    example.toString());
    }

    /** Ids that differ only in case, Windows device names and unsafe characters each get their own file on this file system. */
    @Test
    void aSingleFileWithCaseCollidingAndUnsafeIdsConvertsLosslesslyInOrder() throws Exception {
        String text = "{\"format\":\"dmmap-daggerheart\",\"version\":2,\"category\":\"items\",\"label\":\"Items\",\"entries\":["
                + "{\"id\":\"torch\",\"name\":\"A\"},{\"id\":\"Torch\",\"name\":\"B\"},{\"id\":\"con\",\"name\":\"C\"},"
                + "{\"id\":\"a.b c\",\"name\":\"D\"},{\"id\":\"_category\",\"name\":\"E\"},{\"id\":\"zz\",\"name\":\"F\",\"n\":2.50}]}";
        Files.writeString(temp.resolve("items.json"), text);
        assertNull(CatalogFolders.convertLegacy(temp, "items"));
        Path folder = temp.resolve("items");
        List<String> files;
        try (var list = Files.list(folder)) {
            files = list.map(path -> path.getFileName().toString()).sorted(String.CASE_INSENSITIVE_ORDER).toList();
        }
        assertEquals(List.of("_category.json", "_category_.json", "a_b_c.json", "con_.json", "Torch-2.json", "torch.json", "zz.json"), files);
        assertEquals(MAPPER.readTree(text), TestCatalogs.read(temp, "items"), "same fields, same entries in the same order");
        assertEquals(text, Files.readString(temp.resolve("items.json" + CatalogFolders.LEGACY_BACKUP)), "the old file is kept");
        assertFalse(Files.exists(temp.resolve("items.json")));
        assertTrue(Files.readString(folder.resolve("zz.json")).contains("2.50"), "an entry keeps its own text");
    }

    @Test
    void theServedBytesAreTheCombinedEnvelopeWithEachEntryFileText() throws Exception {
        Path folder = Files.createDirectories(temp.resolve("weapons"));
        Files.writeString(folder.resolve("_category.json"), "{\"format\":\"dmmap-daggerheart\",\"version\":2,\"category\":\"weapons\",\"label\":\"W\",\"order\":[\"b\",\"a\"]}");
        Files.writeString(folder.resolve("a.json"), "﻿{\r\n \"id\": \"a\",\r\n \"name\": \"A\"\r\n}\r\n");
        Files.writeString(folder.resolve("b.json"), "{\"id\":\"b\",\"name\":\"B\"}");
        Files.writeString(folder.resolve("c.json.v1-original.bak"), "not an entry");
        Files.writeString(folder.resolve(".a.json-123.tmp"), "not an entry");
        CatalogFolders.Assembled assembled = CatalogFolders.readFolder(folder, "weapons");
        String bytes = new String(assembled.bytes(), StandardCharsets.UTF_8);
        assertEquals("{\"format\":\"dmmap-daggerheart\",\"version\":2,\"category\":\"weapons\",\"label\":\"W\",\"entries\":[\n"
                + "{\"id\":\"b\",\"name\":\"B\"},\n{\r\n \"id\": \"a\",\r\n \"name\": \"A\"\r\n}\n]}\n", bytes);
        assertEquals(MAPPER.readTree(bytes), assembled.file());
        assertEquals(CampaignStore.sha256(assembled.bytes()), assembled.revision());
        assertEquals(List.of("b", "a"), assembled.stems());
        // Without _category.json the folder of a maintained category gets the default envelope and name order.
        Files.delete(folder.resolve("_category.json"));
        ObjectNode file = CatalogFolders.readFolder(folder, "weapons").file();
        assertEquals("{\"format\":\"dmmap-daggerheart\",\"version\":2,\"category\":\"weapons\",\"label\":\"Weapons\"}",
                file.deepCopy().without("entries").toString());
        assertEquals("a", file.path("entries").get(0).path("id").asText());
        // An entry file holding more than one value is malformed (it could not be one element of the list).
        Files.writeString(folder.resolve("b.json"), "{\"id\":\"b\"} {\"id\":\"c\"}");
        var error = assertThrows(java.io.IOException.class, () -> CatalogFolders.readFolder(folder, "weapons"));
        assertTrue(error.getMessage().startsWith("weapons/b.json is not valid JSON"), error.getMessage());
    }

    /** Old single files: converted once on the host's first read; when a folder exists too, the folder wins and the file is reported. */
    @Test
    void theHostConvertsAnOldSingleFileOnceAndAFolderWinsOverALaterOne() throws Exception {
        String text = "{\"format\":\"dmmap-daggerheart\",\"version\":1,\"category\":\"items\",\"entries\":[{\"id\":\"torch\",\"name\":\"Torch\"}]}";
        Files.writeString(temp.resolve("items.json"), text);
        List<String> warnings = new ArrayList<>();
        Handler handler = new Handler() {
            @Override public void publish(LogRecord record) { warnings.add(record.getMessage()); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        Logger logger = Logger.getLogger(HostCatalog.class.getName());
        logger.addHandler(handler);
        try {
            HostCatalog cache = new HostCatalog();
            assertEquals(MAPPER.readTree(text), cache.snapshot(temp).document("items"));
            assertTrue(Files.isDirectory(temp.resolve("items")));
            Files.writeString(temp.resolve("items.json"), text.replace("Torch", "Old copy"));
            for (int i = 0; i < 2; i++) assertEquals("Torch", cache.snapshot(temp).document("items").path("entries").get(0).path("name").asText());
            assertEquals(1, warnings.stream().filter(w -> w.contains("items.json is ignored: the folder items is that catalog")).count(), warnings.toString());
            assertTrue(Files.exists(temp.resolve("items.json")), "the reported file is left as it is");
            // A single file that cannot be laid out (an entry without an id) keeps being served as a single file.
            Files.writeString(temp.resolve("homebrew.json"), "{\"category\":\"homebrew\",\"entries\":[{\"name\":\"No id\"}]}");
            assertEquals("No id", cache.snapshot(temp).document("homebrew").path("entries").get(0).path("name").asText());
            assertFalse(Files.exists(temp.resolve("homebrew")));
            assertTrue(warnings.stream().anyMatch(w -> w.contains("homebrew.json is not converted to a folder: entries[0] has no text id")), warnings.toString());
            // A homebrew category converts too; its folder is recognised by its _category.json.
            Files.writeString(temp.resolve("homebrew.json"), "{\"category\":\"homebrew\",\"label\":\"Mine\",\"entries\":[{\"id\":\"x\",\"name\":\"X\"}]}");
            assertEquals("Mine", cache.snapshot(temp).summary("homebrew").path("label").asText());
            assertTrue(Files.isRegularFile(temp.resolve("homebrew").resolve("_category.json")));
        } finally {
            logger.removeHandler(handler);
        }
    }

    /** Every category served from its folder (the test catalogs) is a valid, complete combined envelope. */
    @Test
    void everyCategoryIsServedAsOneCombinedEnvelope() throws Exception {
        Path root = TestCatalogs.copyAll(temp.resolve("catalogs"));
        HostCatalog.Snapshot snapshot = new HostCatalog().snapshot(root);
        assertEquals(CatalogFiles.CATEGORIES, snapshot.categories());
        for (String category : CatalogFiles.CATEGORIES) {
            JsonNode served = MAPPER.readTree(snapshot.bytes(category));
            assertEquals(snapshot.document(category), served, category);
            assertEquals(category, served.path("category").asText());
            assertEquals(2, served.path("version").asInt());
            assertFalse(served.has(CatalogFolders.ORDER));
            assertEquals(CatalogFiles.read(root, category).revision(), snapshot.revision(category), category);
            // Every entry file of the folder is served.
            try (var files = Files.list(root.resolve(category))) {
                long entryFiles = files.filter(path -> path.toString().endsWith(".json") && !path.getFileName().toString().equals("_category.json")).count();
                assertEquals(entryFiles, served.path("entries").size(), category);
            }
        }
    }
}
