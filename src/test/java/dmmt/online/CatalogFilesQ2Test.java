package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.CatalogSources;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Task Q2, host side of stored copies: the DM's customized copies ({@code variantOf}) are rewritten as v2 once, whole and with a
 * backup of the v1 file ({@link CatalogFiles#convertCopies}); sheet rows linked to them follow the converted copy, while an
 * equipment row's own override of a v2 entry stays whole on v1 (the documented Q2 decision).
 */
class CatalogFilesQ2Test {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    @TempDir Path temp;

    private static final String V1 = "{\"actions\":[{\"id\":\"use\",\"label\":\"Drink\",\"cost\":{\"hope\":1}}]}";
    private static final String V2 = "{\"rules\":[{\"id\":\"action-use\",\"label\":\"Drink\",\"trigger\":{\"type\":\"action\",\"timing\":\"action\","
            + "\"visibility\":\"sheet\"},\"steps\":[{\"type\":\"spend\",\"resource\":{\"track\":\"hope\"},\"amount\":1}]}]}";

    /** A hand-formatted file: a maintained v2 entry, the DM's v1 copy of it and an unrelated v1 entry. */
    private static final String TEXT = "{\n  \"format\": \"dmmap-daggerheart\",\n  \"version\": 1,\n  \"category\": \"items\",\n  \"entries\": [\n"
            + "    {\"id\": \"potion\", \"name\": \"Potion\", \"automation\": " + V2 + "},\n"
            + "    {\n      \"id\": \"red-potion\",\n      \"name\": \"Red Potion\",\n      \"variantOf\": \"potion\",\n      \"automation\": " + V1 + "\n    },\n"
            + "    {\"id\": \"rope\",   \"name\": \"Rope\", \"automation\": " + V1 + "}\n  ]\n}\n";

    private Path write() throws Exception {
        Path path = temp.resolve("items.json");
        Files.writeString(path, TEXT);
        return path;
    }

    private static ArrayNode conversion(String id, String from, String automation) throws Exception {
        ArrayNode list = MAPPER.createArrayNode();
        ObjectNode item = list.addObject().put("id", id);
        item.set("from", MAPPER.readTree(from));
        item.set("automation", MAPPER.readTree(automation));
        return list;
    }

    @Test
    void convertsTheNamedCopiesOnlyAndKeepsTheV1FileAsABackup() throws Exception {
        Path path = write();
        var loaded = CatalogFiles.readCopyable(temp, "items");
        var saved = CatalogFiles.convertCopies(temp, "items", loaded.revision(), conversion("red-potion", V1, V2));
        String after = Files.readString(path);
        JsonNode disk = MAPPER.readTree(after);
        assertEquals(MAPPER.readTree(V2), disk.path("entries").get(1).path("automation"));
        assertEquals("potion", disk.path("entries").get(1).path("variantOf").asText());
        assertEquals(loaded.file().path("entries").get(0), disk.path("entries").get(0));
        assertEquals(loaded.file().path("entries").get(2), disk.path("entries").get(2), "a maintained v1 entry is never rewritten");
        assertTrue(after.startsWith(TEXT.substring(0, TEXT.indexOf("    {\n      \"id\": \"red-potion\""))), after);
        assertTrue(after.endsWith("    {\"id\": \"rope\",   \"name\": \"Rope\", \"automation\": " + V1 + "}\n  ]\n}\n"), after);
        assertEquals(saved.file(), disk);
        assertDoesNotThrow(() -> CatalogFiles.validate((ObjectNode) disk, "items", after.getBytes(java.nio.charset.StandardCharsets.UTF_8)));

        // The v1 file is recoverable, and no catalog index reads the backup (not *.json).
        try (var files = Files.list(temp)) {
            List<Path> backups = files.filter(file -> file.getFileName().toString().endsWith(".bak")).toList();
            assertEquals(1, backups.size());
            assertEquals(TEXT, Files.readString(backups.get(0)));
            assertFalse(backups.get(0).getFileName().toString().endsWith(".json"));
        }

        // Idempotent: the copy is v2 now, so the same request (or a stale one) changes nothing.
        assertEquals(409, assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.convertCopies(temp, "items", loaded.revision(),
                conversion("red-potion", V1, V2))).status());
        assertEquals(409, assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.convertCopies(temp, "items", saved.revision(),
                conversion("red-potion", V1, V2))).status());
        assertEquals(after, Files.readString(path));
    }

    @Test
    void refusesAnythingButAWholeV1CopyWithoutWriting() throws Exception {
        Path path = write();
        String revision = CatalogFiles.readCopyable(temp, "items").revision();
        record Case(int status, ArrayNode conversions) { }
        ArrayNode duplicate = conversion("red-potion", V1, V2);
        duplicate.add(duplicate.get(0).deepCopy());
        ArrayNode invalid = conversion("red-potion", V1, "{\"rules\":[{\"id\":\"x\",\"trigger\":{\"type\":\"nope\"},\"steps\":[]}]}");
        for (Case refused : List.of(
                new Case(400, conversion("rope", V1, V2)),                    // a maintained entry
                new Case(400, conversion("missing", V1, V2)),
                new Case(400, duplicate),
                new Case(400, conversion("red-potion", V1, V1)),              // not a v2 block
                new Case(400, invalid),                                       // fails the v2 validator
                new Case(409, conversion("red-potion", "{\"actions\":[]}", V2)), // the copy changed since
                new Case(400, MAPPER.createArrayNode()))) {
            var rejected = assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.convertCopies(temp, "items", revision, refused.conversions()));
            assertEquals(refused.status(), rejected.status(), rejected.getMessage());
        }
        assertEquals(409, assertThrows(CatalogFiles.Rejected.class,
                () -> CatalogFiles.convertCopies(temp, "items", "stale", conversion("red-potion", V1, V2))).status());
        assertEquals(TEXT, Files.readString(path));
        try (var files = Files.list(temp)) {
            assertEquals(List.of(path), files.toList(), "no backup without a write");
        }
    }

    /** A sheet row linked to the copy (unchanged since it was copied) follows the converted copy; its state stays. */
    @Test
    void linkedRowsOfAConvertedCopyFollowItAndAnOverrideStaysWholeOnV1() throws Exception {
        write();
        ObjectNode before = CatalogFiles.read(temp, "items").file();
        ObjectNode sheet = (ObjectNode) MAPPER.readTree("{\"usage\":{\"item:Red Potion\":{\"used\":1,\"per\":\"longRest\"}},\"inventory\":["
                + "{\"name\":\"Red Potion\",\"type\":\"gear\",\"qty\":2,\"automation\":" + V1 + "},"
                + "{\"name\":\"Rope\",\"type\":\"gear\",\"qty\":1,\"automation\":" + V1 + "}],\"features\":[],\"heritage\":[]}");
        CatalogSheets.refresh(sheet, List.of(before));
        ObjectNode overridden = sheet.deepCopy();
        ((ObjectNode) overridden.path("inventory").get(0)).set("automation",
                MAPPER.readTree("{\"actions\":[{\"id\":\"use\",\"label\":\"Gulp\",\"cost\":{\"hope\":1}}]}"));

        CatalogFiles.convertCopies(temp, "items", CatalogFiles.readCopyable(temp, "items").revision(), conversion("red-potion", V1, V2));
        ObjectNode after = CatalogFiles.read(temp, "items").file();
        CatalogSheets.refresh(sheet, List.of(after));
        JsonNode row = sheet.path("inventory").get(0);
        assertEquals(MAPPER.readTree(V2), row.path("automation"));
        assertEquals(2, row.path("qty").asInt());
        assertEquals(1, sheet.path("usage").path("item:Red Potion").path("used").asInt());
        assertEquals(MAPPER.readTree(V1), sheet.path("inventory").get(1).path("automation"), "a v1 entry's row stays v1");

        // The row's own override of the (now v2) copy is kept whole as v1, on every later refresh too.
        for (int i = 0; i < 2; i++) {
            CatalogSheets.refresh(overridden, List.of(after));
            assertFalse(CatalogSources.isV2(overridden.path("inventory").get(0).path("automation")));
            assertEquals("Gulp", overridden.path("inventory").get(0).path("automation").path("actions").get(0).path("label").asText());
        }
    }
}
