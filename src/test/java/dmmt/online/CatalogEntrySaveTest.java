package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The DM's entry saves (overwrite in place, save as new) and their backups. */
class CatalogEntrySaveTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    @TempDir Path temp;

    /** The test weapon the snapshot tests rename. */
    private static final String BLADE = "test-blade";

    /** A v2 items folder with a test entry with v2 rules (test-limited-item, a use counter) and a plain one, in the maintained style. */
    private Path items() throws Exception {
        Path folder = Files.createDirectories(temp.resolve("items"));
        Files.writeString(folder.resolve("_category.json"), "{\r\n \"format\": \"dmmap-daggerheart\",\r\n \"version\": 2,\r\n"
                + " \"category\": \"items\",\r\n \"label\": \"Items\",\r\n \"order\": [\r\n  \"test-limited-item\",\r\n  \"rope\"\r\n ]\r\n}\r\n");
        // In the maintained style (CRLF) whatever the checkout's line endings.
        String limited = Files.readString(TestCatalogs.ROOT.resolve("items").resolve("test-limited-item.json"));
        Files.writeString(folder.resolve("test-limited-item.json"), limited.replace("\r\n", "\n").replace("\n", "\r\n"));
        Files.writeString(folder.resolve("rope.json"), "{\r\n \"id\": \"rope\",\r\n \"name\": \"Rope\",\r\n \"text\": \"Fifty feet.\"\r\n}\r\n");
        return folder;
    }

    private static String sha(Path file) throws Exception {
        return CampaignStore.sha256(Files.readAllBytes(file));
    }

    @Test
    void overwriteReplacesTheEntryInItsOwnFileKeepingIdFileNameAndStyle() throws Exception {
        Path folder = items();
        String rope = Files.readString(folder.resolve("rope.json"));
        String header = Files.readString(folder.resolve("_category.json"));
        CatalogFiles.Entry opened = CatalogFiles.readEntry(temp, "items", "test-limited-item");
        assertEquals("items/test-limited-item.json", opened.file());
        assertEquals(sha(folder.resolve("test-limited-item.json")), opened.revision());
        ObjectNode edit = opened.entry().deepCopy();
        edit.put("name", "Bottomless Jug");
        ((ObjectNode) edit.at("/automation/rules/0/steps/0")).put("max", 2);
        CatalogFiles.Saved saved = CatalogFiles.overwriteEntry(temp, "items", "test-limited-item", opened.revision(), edit);
        assertEquals("test-limited-item", saved.id());
        assertEquals("items/test-limited-item.json", saved.file());
        String text = Files.readString(folder.resolve("test-limited-item.json"));
        assertTrue(text.startsWith("{\r\n \"id\": \"test-limited-item\",\r\n"), text);
        // The rename records the entry as it was, so sheets still using the old name follow it (CatalogSheets).
        ObjectNode written = edit.deepCopy();
        written.set(CatalogFiles.EDITOR_ORIGINAL, opened.entry());
        assertEquals(written, MAPPER.readTree(text));
        assertEquals(sha(folder.resolve("test-limited-item.json")), saved.revision());
        assertEquals(written, saved.document().file().path("entries").get(0), "same place in the combined list");
        assertEquals(rope, Files.readString(folder.resolve("rope.json")), "other entries are untouched");
        assertEquals(header, Files.readString(folder.resolve("_category.json")), "the order is untouched");
        try (var files = Files.list(folder)) {
            assertEquals(3, files.count(), "no staging leftovers and no backup inside the category folder");
        }
    }

    /** The backup holds the exact replaced bytes, is never read as an entry, and copying it back restores the entry. */
    @Test
    void everyOverwriteBacksUpTheReplacedFileAndTheBackupRestoresIt() throws Exception {
        Path folder = items();
        byte[] before = Files.readAllBytes(folder.resolve("rope.json"));
        ObjectNode first = CatalogFiles.readEntry(temp, "items", "rope").entry().deepCopy().put("text", "Sixty feet.");
        CatalogFiles.Saved saved = CatalogFiles.overwriteEntry(temp, "items", "rope", CampaignStore.sha256(before), first);
        assertNotNull(saved.backup());
        assertTrue(saved.backup().matches("\\.entry-backups/items/rope/\\d{8}T\\d{6}\\.\\d{3}Z\\.json"), saved.backup());
        Path backup = temp.resolve(saved.backup());
        assertArrayEquals(before, Files.readAllBytes(backup));
        assertEquals(2, CatalogFiles.read(temp, "items").file().path("entries").size(), "backups are not entries");

        // Restore: copy the backup over the entry file (the documented way); the host reads it like any direct edit.
        Files.copy(backup, folder.resolve("rope.json"), StandardCopyOption.REPLACE_EXISTING);
        assertEquals("Fifty feet.", CatalogFiles.readEntry(temp, "items", "rope").entry().path("text").asText());

        // Saving the same text again writes nothing and makes no backup.
        CatalogFiles.Entry current = CatalogFiles.readEntry(temp, "items", "rope");
        CatalogFiles.Saved same = CatalogFiles.overwriteEntry(temp, "items", "rope", current.revision(), current.entry());
        assertNull(same.backup());
        assertEquals(current.revision(), same.revision());

        // Only the newest backups are kept.
        Path backups = backup.getParent();
        for (int i = 0; i < CatalogFiles.MAX_ENTRY_BACKUPS + 3; i++) {
            CatalogFiles.Entry entry = CatalogFiles.readEntry(temp, "items", "rope");
            CatalogFiles.overwriteEntry(temp, "items", "rope", entry.revision(), entry.entry().deepCopy().put("text", "Version " + i));
        }
        try (var files = Files.list(backups)) {
            List<String> names = files.map(path -> path.getFileName().toString()).sorted().toList();
            assertEquals(CatalogFiles.MAX_ENTRY_BACKUPS, names.size(), names.toString());
        }
        List<String> texts = new java.util.ArrayList<>();
        try (var files = Files.list(backups)) {
            for (Path file : files.sorted().toList()) texts.add(MAPPER.readTree(file.toFile()).path("text").asText());
        }
        assertEquals("Version " + (CatalogFiles.MAX_ENTRY_BACKUPS + 1), texts.get(texts.size() - 1), "the newest backup is the previous version");
    }

    @Test
    void staleUnknownRenamedAndInvalidOverwritesAreRefusedWithoutWriting() throws Exception {
        Path folder = items();
        CatalogFiles.Entry opened = CatalogFiles.readEntry(temp, "items", "test-limited-item");
        String jug = Files.readString(folder.resolve("test-limited-item.json"));

        // Someone else saved (or edited the file) meanwhile: 409.
        Files.writeString(folder.resolve("test-limited-item.json"), jug.replace(opened.entry().path("name").asText(), "Edited Jug"));
        String edited = Files.readString(folder.resolve("test-limited-item.json"));
        var stale = assertThrows(CatalogFiles.Rejected.class,
                () -> CatalogFiles.overwriteEntry(temp, "items", "test-limited-item", opened.revision(), opened.entry()));
        assertEquals(409, stale.status());
        assertTrue(stale.getMessage().startsWith("items/test-limited-item.json changed since you opened it"), stale.getMessage());
        assertEquals(edited, Files.readString(folder.resolve("test-limited-item.json")));
        String revision = sha(folder.resolve("test-limited-item.json"));

        assertEquals(404, assertThrows(CatalogFiles.Rejected.class,
                () -> CatalogFiles.overwriteEntry(temp, "items", "missing", revision, opened.entry())).status());
        assertEquals(400, assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.overwriteEntry(temp, "items", "test-limited-item",
                revision, opened.entry().deepCopy().put("id", "other"))).status());
        var duplicate = assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.overwriteEntry(temp, "items", "test-limited-item",
                revision, opened.entry().deepCopy().put("name", "Rope")));
        assertEquals(400, duplicate.status());
        assertTrue(duplicate.getMessage().contains("Duplicate name"), duplicate.getMessage());

        // The real validator: an automation error rejects the save with diagnostics pointing into the entry.
        ObjectNode broken = opened.entry().deepCopy();
        ((ObjectNode) broken.at("/automation/rules/0/steps/0")).put("type", "notAStep");
        var invalid = assertThrows(CatalogFiles.Rejected.class,
                () -> CatalogFiles.overwriteEntry(temp, "items", "test-limited-item", revision, broken));
        assertEquals(400, invalid.status());
        assertNotNull(invalid.diagnostics());
        JsonNode first = invalid.diagnostics().get(0);
        assertEquals("test-limited-item", first.path("entryId").asText());
        assertTrue(first.path("path").asText().startsWith("/automation/rules/0/steps/0"), invalid.diagnostics().toString());
        assertFalse(first.path("message").asText().isBlank());
        assertEquals(edited, Files.readString(folder.resolve("test-limited-item.json")));
        assertFalse(Files.exists(temp.resolve(CatalogFiles.BACKUP_FOLDER)), "no backup without a write");
    }

    @Test
    void saveAsNewDerivesTheIdFromTheNameAndAppendsItToTheOrder() throws Exception {
        Path folder = items();
        ObjectNode base = CatalogFiles.readEntry(temp, "items", "test-limited-item").entry();
        CatalogFiles.Saved saved = CatalogFiles.createEntry(temp, "items", "Épée Jug", base);
        assertEquals("epee-jug", saved.id());
        assertEquals("Épée Jug", MAPPER.readTree(folder.resolve("epee-jug.json").toFile()).path("name").asText());
        assertEquals(base.path("automation"), MAPPER.readTree(folder.resolve("epee-jug.json").toFile()).path("automation"));
        // A name whose id is taken (case-insensitively, by an id or a file name) gets -2; nothing existing is replaced.
        Files.writeString(folder.resolve("Lantern.json"), "{\r\n \"id\": \"old-lantern\",\r\n \"name\": \"Old lantern\"\r\n}\r\n");
        assertEquals("lantern-2", CatalogFiles.createEntry(temp, "items", "Lantern", base).id());
        assertEquals("rope-2", CatalogFiles.createEntry(temp, "items", "Rope?", base).id());
        assertEquals("entry", CatalogFiles.createEntry(temp, "items", "!!!", base).id());
        assertEquals("nul_", CatalogFiles.createEntry(temp, "items", "Nul", base).id());
        JsonNode order = MAPPER.readTree(folder.resolve("_category.json").toFile()).path("order");
        assertEquals("[\"test-limited-item\",\"rope\",\"epee-jug\",\"Lantern\",\"lantern-2\",\"rope-2\",\"entry\",\"nul_\"]", order.toString());
        assertEquals("old-lantern", MAPPER.readTree(folder.resolve("Lantern.json").toFile()).path("id").asText());
        assertEquals(new String(Files.readAllBytes(folder.resolve("rope.json")), StandardCharsets.UTF_8),
                "{\r\n \"id\": \"rope\",\r\n \"name\": \"Rope\",\r\n \"text\": \"Fifty feet.\"\r\n}\r\n");
    }

    /** Copies the test weapons into the temporary catalog folder. */
    private void copyWeapons() {
        TestCatalogs.copy("weapons", temp);
    }

    /** Renames the test blade with a save, which records its earlier version ({@code _editorOriginal}); returns the earlier entry. */
    private JsonNode renameBlade() throws Exception {
        CatalogFiles.Entry opened = CatalogFiles.readEntry(temp, "weapons", BLADE);
        CatalogFiles.overwriteEntry(temp, "weapons", BLADE, opened.revision(), opened.entry().deepCopy().put("name", "Renamed Test Blade"));
        JsonNode snapshot = CatalogFiles.readEntry(temp, "weapons", BLADE).entry().get(CatalogFiles.EDITOR_ORIGINAL);
        assertEquals(opened.entry(), snapshot);
        return snapshot;
    }

    private long backups() throws Exception {
        Path folder = temp.resolve(CatalogFiles.BACKUP_FOLDER);
        if (!Files.exists(folder)) return 0;
        try (var files = Files.walk(folder)) {
            return files.filter(Files::isRegularFile).count();
        }
    }

    /**
     * An entry carrying an {@code _editorOriginal} snapshot keeps it on every save: a save without edits (whether or not the request
     * carries the hidden snapshot) writes nothing, and an edit keeps the snapshot as it was.
     */
    @Test
    void overwriteKeepsTheEditorOriginalSnapshotAndANoEditSaveWritesNothing() throws Exception {
        copyWeapons();
        JsonNode snapshot = renameBlade();
        long backups = backups();
        int snapshots = 0;
        for (JsonNode listed : CatalogFiles.read(temp, "weapons").file().path("entries")) {
            if (!listed.has(CatalogFiles.EDITOR_ORIGINAL)) continue;
            snapshots++;
            String id = listed.path("id").asText();
            Path path = temp.resolve("weapons").resolve(id + ".json");
            byte[] bytes = Files.readAllBytes(path);
            CatalogFiles.Entry opened = CatalogFiles.readEntry(temp, "weapons", id);
            ObjectNode withoutSnapshot = opened.entry().deepCopy();
            withoutSnapshot.remove(CatalogFiles.EDITOR_ORIGINAL);
            for (ObjectNode request : List.of(opened.entry().deepCopy(), withoutSnapshot)) {
                CatalogFiles.Saved same = CatalogFiles.overwriteEntry(temp, "weapons", id, opened.revision(), request);
                assertNull(same.backup(), id);
                assertEquals(opened.revision(), same.revision(), id);
                assertArrayEquals(bytes, Files.readAllBytes(path), id);
            }
        }
        assertEquals(1, snapshots, "the renamed entry is the only one with a snapshot");
        assertEquals(backups, backups(), "no save wrote");

        // An edit keeps the snapshot, and a stale snapshot in the request is ignored.
        CatalogFiles.Entry opened = CatalogFiles.readEntry(temp, "weapons", BLADE);
        ObjectNode edit = opened.entry().deepCopy().put("tier", opened.entry().path("tier").asInt() + 1);
        edit.putObject(CatalogFiles.EDITOR_ORIGINAL).put("name", "Stale");
        CatalogFiles.overwriteEntry(temp, "weapons", BLADE, opened.revision(), edit);
        JsonNode saved = CatalogFiles.readEntry(temp, "weapons", BLADE).entry();
        assertEquals(edit.path("tier"), saved.path("tier"));
        assertEquals(snapshot, saved.get(CatalogFiles.EDITOR_ORIGINAL));
    }

    /** A save that renames an entry records its earlier version, so sheets still using the old name follow the rename. */
    @Test
    void renamingSaveRecordsTheEarlierEntrySoRowsNamedAfterTheOldNameRelink() throws Exception {
        copyWeapons();
        CatalogFiles.Entry opened = CatalogFiles.readEntry(temp, "weapons", BLADE);
        assertFalse(opened.entry().has(CatalogFiles.EDITOR_ORIGINAL));
        ObjectNode before = opened.entry().deepCopy();

        // An edit that keeps the name adds no snapshot.
        ObjectNode retexted = before.deepCopy().put("tier", before.path("tier").asInt() + 1);
        CatalogFiles.overwriteEntry(temp, "weapons", BLADE, opened.revision(), retexted);
        CatalogFiles.Entry edited = CatalogFiles.readEntry(temp, "weapons", BLADE);
        assertFalse(edited.entry().has(CatalogFiles.EDITOR_ORIGINAL));

        ObjectNode renamed = edited.entry().deepCopy().put("name", "Renamed Test Blade");
        ((ObjectNode) renamed.path("weapon").path("damage")).put("bonus", 1);
        CatalogFiles.overwriteEntry(temp, "weapons", BLADE, edited.revision(), renamed);
        CatalogFiles.Entry saved = CatalogFiles.readEntry(temp, "weapons", BLADE);
        assertEquals("Renamed Test Blade", saved.entry().path("name").asText());
        assertEquals(edited.entry(), saved.entry().get(CatalogFiles.EDITOR_ORIGINAL), "the entry as it was before the rename");
        String text = Files.readString(temp.resolve("weapons/" + BLADE + ".json"));
        assertTrue(text.contains("\r\n \"_editorOriginal\": {\r\n  \"id\": \"" + BLADE + "\",\r\n"), text);

        // A later save keeps the first snapshot, and one without edits writes nothing.
        CatalogFiles.Saved same = CatalogFiles.overwriteEntry(temp, "weapons", BLADE, saved.revision(), renamed);
        assertNull(same.backup());
        assertEquals(saved.revision(), same.revision());

        // A sheet row (and a stored copy elsewhere) still named after the old name relinks to the renamed entry.
        ObjectNode sheet = MAPPER.createObjectNode();
        ObjectNode row = CatalogSheets.values(sheet, edited.entry(), "weapons");
        sheet.putArray("activeWeapons").add(row);
        ObjectNode carried = CatalogSheets.values(sheet, edited.entry(), "weapons");
        sheet.putArray("carriedWeapons").add(carried);
        CatalogSheets.refresh(sheet, List.of(CatalogFiles.read(temp, "weapons").file()));
        for (JsonNode relinked : List.of(row, carried)) {
            assertEquals("Renamed Test Blade", relinked.path("name").asText());
            assertEquals(renamed.path("weapon").path("damage").path("dice").asText() + "+1", relinked.path("damage").asText());
            assertEquals(BLADE, relinked.path("catalog").path("id").asText());
            assertEquals("weapons", relinked.path("catalog").path("category").asText());
        }
    }
}
