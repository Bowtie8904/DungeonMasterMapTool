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

/** Task CE3: the DM's entry saves (overwrite in place, save as new) and their backups. */
class CatalogEntrySaveTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    @TempDir Path temp;

    /** A v2 items folder with a real maintained entry (alchemy-jug, v2 rules) and a plain one, in the maintained style. */
    private Path items() throws Exception {
        Path folder = Files.createDirectories(temp.resolve("items"));
        Files.writeString(folder.resolve("_category.json"), "{\r\n \"format\": \"dmmap-daggerheart\",\r\n \"version\": 2,\r\n"
                + " \"category\": \"items\",\r\n \"label\": \"Items\",\r\n \"order\": [\r\n  \"alchemy-jug\",\r\n  \"rope\"\r\n ]\r\n}\r\n");
        Files.copy(Path.of("dmmap-daggerheart", "items", "alchemy-jug.json"), folder.resolve("alchemy-jug.json"));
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
        CatalogFiles.Entry opened = CatalogFiles.readEntry(temp, "items", "alchemy-jug");
        assertEquals("items/alchemy-jug.json", opened.file());
        assertEquals(sha(folder.resolve("alchemy-jug.json")), opened.revision());
        ObjectNode edit = opened.entry().deepCopy();
        edit.put("name", "Bottomless Jug");
        ((ObjectNode) edit.at("/automation/rules/0/steps/0")).put("max", 2);
        CatalogFiles.Saved saved = CatalogFiles.overwriteEntry(temp, "items", "alchemy-jug", opened.revision(), edit);
        assertEquals("alchemy-jug", saved.id());
        assertEquals("items/alchemy-jug.json", saved.file());
        String text = Files.readString(folder.resolve("alchemy-jug.json"));
        assertTrue(text.startsWith("{\r\n \"id\": \"alchemy-jug\",\r\n"), text);
        assertEquals(edit, MAPPER.readTree(text));
        assertEquals(sha(folder.resolve("alchemy-jug.json")), saved.revision());
        assertEquals(edit, saved.document().file().path("entries").get(0), "same place in the combined list");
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
        CatalogFiles.Entry opened = CatalogFiles.readEntry(temp, "items", "alchemy-jug");
        String jug = Files.readString(folder.resolve("alchemy-jug.json"));

        // Someone else saved (or edited the file) meanwhile: 409.
        Files.writeString(folder.resolve("alchemy-jug.json"), jug.replace("Alchemy Jug", "Edited Jug"));
        String edited = Files.readString(folder.resolve("alchemy-jug.json"));
        var stale = assertThrows(CatalogFiles.Rejected.class,
                () -> CatalogFiles.overwriteEntry(temp, "items", "alchemy-jug", opened.revision(), opened.entry()));
        assertEquals(409, stale.status());
        assertTrue(stale.getMessage().startsWith("items/alchemy-jug.json changed since you opened it"), stale.getMessage());
        assertEquals(edited, Files.readString(folder.resolve("alchemy-jug.json")));
        String revision = sha(folder.resolve("alchemy-jug.json"));

        assertEquals(404, assertThrows(CatalogFiles.Rejected.class,
                () -> CatalogFiles.overwriteEntry(temp, "items", "missing", revision, opened.entry())).status());
        assertEquals(400, assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.overwriteEntry(temp, "items", "alchemy-jug",
                revision, opened.entry().deepCopy().put("id", "other"))).status());
        var duplicate = assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.overwriteEntry(temp, "items", "alchemy-jug",
                revision, opened.entry().deepCopy().put("name", "Rope")));
        assertEquals(400, duplicate.status());
        assertTrue(duplicate.getMessage().contains("Duplicate name"), duplicate.getMessage());

        // The real validator: an automation error rejects the save with diagnostics pointing into the entry.
        ObjectNode broken = opened.entry().deepCopy();
        ((ObjectNode) broken.at("/automation/rules/0/steps/0")).put("type", "notAStep");
        var invalid = assertThrows(CatalogFiles.Rejected.class,
                () -> CatalogFiles.overwriteEntry(temp, "items", "alchemy-jug", revision, broken));
        assertEquals(400, invalid.status());
        assertNotNull(invalid.diagnostics());
        JsonNode first = invalid.diagnostics().get(0);
        assertEquals("alchemy-jug", first.path("entryId").asText());
        assertTrue(first.path("path").asText().startsWith("/automation/rules/0/steps/0"), invalid.diagnostics().toString());
        assertFalse(first.path("message").asText().isBlank());
        assertEquals(edited, Files.readString(folder.resolve("alchemy-jug.json")));
        assertFalse(Files.exists(temp.resolve(CatalogFiles.BACKUP_FOLDER)), "no backup without a write");
    }

    @Test
    void saveAsNewDerivesTheIdFromTheNameAndAppendsItToTheOrder() throws Exception {
        Path folder = items();
        ObjectNode base = CatalogFiles.readEntry(temp, "items", "alchemy-jug").entry();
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
        assertEquals("[\"alchemy-jug\",\"rope\",\"epee-jug\",\"Lantern\",\"lantern-2\",\"rope-2\",\"entry\",\"nul_\"]", order.toString());
        assertEquals("old-lantern", MAPPER.readTree(folder.resolve("Lantern.json").toFile()).path("id").asText());
        assertEquals(new String(Files.readAllBytes(folder.resolve("rope.json")), StandardCharsets.UTF_8),
                "{\r\n \"id\": \"rope\",\r\n \"name\": \"Rope\",\r\n \"text\": \"Fifty feet.\"\r\n}\r\n");
    }
}
