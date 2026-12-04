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
 * backup of each converted v1 entry file ({@link CatalogFiles#convertCopies}); sheet rows linked to them follow the converted copy, while an
 * equipment row's own override of a v2 entry stays whole on v1 (the documented Q2 decision).
 */
class CatalogFilesQ2Test {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    @TempDir Path temp;

    private static final String V1 = "{\"actions\":[{\"id\":\"use\",\"label\":\"Drink\",\"cost\":{\"hope\":1}}]}";
    private static final String V2 = "{\"rules\":[{\"id\":\"action-use\",\"label\":\"Drink\",\"trigger\":{\"type\":\"action\",\"timing\":\"action\","
            + "\"visibility\":\"sheet\"},\"steps\":[{\"type\":\"spend\",\"resource\":{\"track\":\"hope\"},\"amount\":1}],"
            + "\"texts\":{\"button\":\"Drink\",\"reportTitle\":\"Potion - Drink\"}}]}";

    /** A hand-formatted file: a maintained v2 entry, the DM's v1 copy of it and an unrelated v1 entry. */
    private static final String TEXT = "{\n  \"format\": \"dmmap-daggerheart\",\n  \"version\": 1,\n  \"category\": \"items\",\n  \"entries\": [\n"
            + "    {\"id\": \"potion\", \"name\": \"Potion\", \"automation\": " + V2 + "},\n"
            + "    {\n      \"id\": \"red-potion\",\n      \"name\": \"Red Potion\",\n      \"variantOf\": \"potion\",\n      \"automation\": " + V1 + "\n    },\n"
            + "    {\"id\": \"rope\",   \"name\": \"Rope\", \"automation\": " + V1 + "}\n  ]\n}\n";

    /** Writes the old single file; the first read converts it to the items folder (task C1). Returns the folder. */
    private Path write() throws Exception {
        Files.writeString(temp.resolve("items.json"), TEXT);
        CatalogFiles.read(temp, "items");
        return temp.resolve("items");
    }

    private Path entry(String stem) {
        return temp.resolve("items").resolve(stem + ".json");
    }

    private List<String> names(Path folder) throws Exception {
        try (var files = Files.list(folder)) {
            return files.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }

    private static ArrayNode conversion(String id, String from, String automation) throws Exception {
        ArrayNode list = MAPPER.createArrayNode();
        ObjectNode item = list.addObject().put("id", id);
        item.set("from", MAPPER.readTree(from));
        item.set("automation", MAPPER.readTree(automation));
        return list;
    }

    @Test
    void convertsTheNamedCopiesOnlyAndKeepsTheV1EntryFileAsABackup() throws Exception {
        Path folder = write();
        String copyBefore = Files.readString(entry("red-potion"));
        String potion = Files.readString(entry("potion"));
        String rope = Files.readString(entry("rope"));
        String order = Files.readString(folder.resolve(CatalogFolders.CATEGORY_FILE));
        var loaded = CatalogFiles.readCopyable(temp, "items");
        var result = CatalogFiles.convertCopies(temp, "items", loaded.revision(), conversion("red-potion", V1, V2));
        assertEquals(List.of("red-potion"), result.converted());
        assertEquals(List.of(), result.refused());
        var saved = result.document();
        String after = Files.readString(entry("red-potion"));
        JsonNode copy = MAPPER.readTree(after);
        assertEquals(MAPPER.readTree(V2), copy.path("automation"));
        assertEquals("potion", copy.path("variantOf").asText());
        assertEquals(potion, Files.readString(entry("potion")), "only the converted copy's file is written");
        assertEquals(rope, Files.readString(entry("rope")), "a maintained v1 entry is never rewritten");
        assertEquals(order, Files.readString(folder.resolve(CatalogFolders.CATEGORY_FILE)));
        assertTrue(after.startsWith("{\n  \"id\": \"red-potion\",\n  \"name\": \"Red Potion\",\n"), "the entry file keeps its indentation: " + after);
        assertEquals(LiveCatalogs.read(temp, "items"), saved.file());
        assertEquals(copy, saved.file().path("entries").get(1));
        assertDoesNotThrow(() -> CatalogFiles.validate(saved.file(), "items", saved.bytes()));

        // The v1 copy is recoverable beside its entry file, and no catalog index reads the backups (not *.json).
        assertEquals(copyBefore, Files.readString(entry("red-potion").resolveSibling("red-potion.json" + CatalogFiles.ORIGINAL_BACKUP)));
        JsonNode record = MAPPER.readTree(entry("red-potion").resolveSibling("red-potion.json" + CatalogFiles.COPIES_BACKUP).toFile());
        assertEquals(1, record.path("copies").size());
        assertEquals("red-potion", record.path("copies").get(0).path("id").asText());
        assertEquals(MAPPER.readTree(V1), record.path("copies").get(0).path("automation"));
        assertEquals(List.of("_category.json", "potion.json", "red-potion.json", "red-potion.json.v1-copies.bak",
                "red-potion.json.v1-original.bak", "rope.json"), names(folder), "the entries and the copy's two backups, no staging leftovers");
        assertEquals(3, saved.file().path("entries").size());

        // Idempotent: the copy is v2 now, so the same request (or a stale one) changes nothing.
        assertEquals(409, assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.convertCopies(temp, "items", loaded.revision(),
                conversion("red-potion", V1, V2))).status());
        assertEquals(409, assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.convertCopies(temp, "items", saved.revision(),
                conversion("red-potion", V1, V2))).status());
        assertEquals(after, Files.readString(entry("red-potion")));
    }

    @Test
    void refusesAnythingButAWholeV1CopyWithoutWriting() throws Exception {
        Path folder = write();
        List<String> files = names(folder);
        String copyBefore = Files.readString(entry("red-potion"));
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
        assertEquals(copyBefore, Files.readString(entry("red-potion")));
        assertEquals(files, names(folder), "no backup without a write");
    }

    /**
     * Numbers compare by value: a hand-written {@code 1.0} or {@code 1e0} equals the browser's {@code 1}. A copy that really changed
     * is refused alone; the other copies of the request still convert.
     */
    @Test
    void numbersCompareByValueAndAChangedCopyIsRefusedAlone() throws Exception {
        String written = "{\"actions\":[{\"id\":\"use\",\"label\":\"Drink\",\"cost\":{\"hope\":1.0}}]}";
        String other = "{\"actions\":[{\"id\":\"use\",\"label\":\"Sip\",\"cost\":{\"hope\":1e0}}]}";
        Files.writeString(temp.resolve("items.json"), TEXT.replace("\"variantOf\": \"potion\",\n      \"automation\": " + V1, "\"variantOf\": \"potion\",\n      \"automation\": " + written)
                .replace("    {\"id\": \"rope\",   \"name\": \"Rope\", \"automation\": " + V1 + "}",
                        "    {\"id\": \"blue-potion\", \"name\": \"Blue Potion\", \"variantOf\": \"potion\", \"automation\": " + other + "},\n"
                        + "    {\"id\": \"green-potion\", \"name\": \"Green Potion\", \"variantOf\": \"potion\", \"automation\": " + other + "}"));
        assertTrue(CatalogFiles.sameJson(MAPPER.readTree(written), MAPPER.readTree(V1)));
        assertFalse(CatalogFiles.sameJson(MAPPER.readTree(written), MAPPER.readTree(other)));
        assertFalse(CatalogFiles.sameJson(MAPPER.readTree("\"1\""), MAPPER.readTree("1")));
        String revision = CatalogFiles.readCopyable(temp, "items").revision();
        ArrayNode request = conversion("red-potion", V1, V2);                          // from as the browser sends it: 1
        request.add(conversion("blue-potion", other.replace("1e0", "1"), V2).get(0));   // also equal by value
        request.add(conversion("green-potion", V1, V2).get(0));                        // stale: the label changed
        var result = CatalogFiles.convertCopies(temp, "items", revision, request);
        assertEquals(List.of("red-potion", "blue-potion"), result.converted());
        assertEquals(List.of("green-potion"), result.refused());
        JsonNode disk = LiveCatalogs.read(temp, "items");
        assertEquals(MAPPER.readTree(V2), disk.path("entries").get(1).path("automation"));
        assertEquals(MAPPER.readTree(V2), disk.path("entries").get(2).path("automation"));
        assertTrue(CatalogFiles.sameJson(MAPPER.readTree(other), disk.path("entries").get(3).path("automation")), "the refused copy stays v1");
        assertFalse(Files.exists(entry("green-potion").resolveSibling("green-potion.json" + CatalogFiles.ORIGINAL_BACKUP)));
    }

    /** Backups stay bounded: each entry's original bytes once, and one cumulative record per converted entry. */
    @Test
    void laterConversionsKeepTheOriginalBackupAndAddToTheCopiesRecord() throws Exception {
        Path folder = write();
        String copyBefore = Files.readString(entry("red-potion"));
        CatalogFiles.convertCopies(temp, "items", CatalogFiles.readCopyable(temp, "items").revision(), conversion("red-potion", V1, V2));
        ObjectNode later = copy("purple-potion", "Purple Potion");
        CatalogFiles.createEntry(temp, "items", "Purple Potion", later);
        String purpleBefore = Files.readString(entry("purple-potion"));
        CatalogFiles.convertCopies(temp, "items", CatalogFiles.readCopyable(temp, "items").revision(), conversion("purple-potion", V1, V2));
        assertEquals(copyBefore, Files.readString(folder.resolve("red-potion.json" + CatalogFiles.ORIGINAL_BACKUP)), "never replaced");
        assertEquals(purpleBefore, Files.readString(folder.resolve("purple-potion.json" + CatalogFiles.ORIGINAL_BACKUP)));
        JsonNode record = MAPPER.readTree(folder.resolve("purple-potion.json" + CatalogFiles.COPIES_BACKUP).toFile());
        assertEquals(List.of("purple-potion"),
                java.util.stream.StreamSupport.stream(record.path("copies").spliterator(), false).map(copy -> copy.path("id").asText()).toList());
        assertEquals(9, names(folder).size(), "four entries, _category.json and two backups for each of the two converted copies");
        // An unreadable record is never replaced: the conversion is refused and nothing changes.
        CatalogFiles.createEntry(temp, "items", "Grey Potion", copy("grey-potion", "Grey Potion"));
        Files.writeString(folder.resolve("grey-potion.json" + CatalogFiles.COPIES_BACKUP), "not json");
        String before = Files.readString(entry("grey-potion"));
        assertEquals(409, assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.convertCopies(temp, "items",
                CatalogFiles.readCopyable(temp, "items").revision(), conversion("grey-potion", V1, V2))).status());
        assertEquals(before, Files.readString(entry("grey-potion")));
        assertEquals("not json", Files.readString(folder.resolve("grey-potion.json" + CatalogFiles.COPIES_BACKUP)));
    }

    private static ObjectNode copy(String id, String name) throws Exception {
        ObjectNode copy = MAPPER.createObjectNode().put("id", id).put("name", name).put("variantOf", "potion");
        copy.set("automation", MAPPER.readTree(V1));
        return copy;
    }

    /** A hand edit that lands while a write is staged (after the first recheck) is detected right before the swap and kept. */
    @Test
    void aHandEditDuringTheWriteIsNeverOverwritten() throws Exception {
        Path folder = write();
        Path path = entry("rope");
        String text = Files.readString(path);
        String revision = CampaignStore.sha256(Files.readAllBytes(path));
        String edited = text.replace("Rope", "Hand-edited rope");
        List<String> files = names(folder);
        var rejected = assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.replaceFile(path, revision,
                "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8), "changed", replaced -> {
                    assertEquals(text, new String(replaced, java.nio.charset.StandardCharsets.UTF_8), "the backup gets the replaced bytes");
                    Files.writeString(path, edited);
                }));
        assertEquals(409, rejected.status());
        assertEquals(edited, Files.readString(path));
        assertEquals(files, names(folder), "no staging leftovers");
    }

    /** An entry file edited after the compendium read changes the category revision, so the request is refused before any write. */
    @Test
    void anEntryFileEditedSinceTheReadMakesTheRequestStale() throws Exception {
        Files.writeString(temp.resolve("items.json"), TEXT.replace("    {\"id\": \"rope\",   \"name\": \"Rope\", \"automation\": " + V1 + "}",
                "    {\"id\": \"blue-potion\", \"name\": \"Blue Potion\", \"variantOf\": \"potion\", \"automation\": " + V1 + "}"));
        String revision = CatalogFiles.readCopyable(temp, "items").revision();
        // The edit keeps the copy's automation, so the request's "from" still matches; only the entry file's bytes differ.
        Files.writeString(entry("blue-potion"), Files.readString(entry("blue-potion")).replace("Blue Potion", "Blue Potion "));
        var stale = assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.convertCopies(temp, "items", revision,
                conversion("red-potion", V1, V2)));
        assertEquals(409, stale.status(), "the category revision covers every entry file");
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
