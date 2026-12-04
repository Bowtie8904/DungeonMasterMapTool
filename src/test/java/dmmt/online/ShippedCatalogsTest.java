package dmmt.online;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.text.TextCatalog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** An app update brings the working catalog folder up to the shipped catalogs without replacing the DM's entries. */
class ShippedCatalogsTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    @TempDir Path temp;

    private static String header(String... order) {
        return "{\r\n \"format\": \"dmmap-daggerheart\",\r\n \"version\": 2,\r\n \"category\": \"items\",\r\n \"label\": \"Items\",\r\n"
                + " \"order\": [" + String.join(",", java.util.Arrays.stream(order).map(stem -> "\"" + stem + "\"").toList()) + "]\r\n}\r\n";
    }

    private static String entry(String id, String name, String text) {
        return "{\r\n \"id\": \"" + id + "\",\r\n \"name\": \"" + name + "\",\r\n \"text\": \"" + text + "\"\r\n}\r\n";
    }

    /** Writes a shipped version (a new extraction: new file times, so the stamp changes). */
    private Path ship(long time, String header, String... files) throws Exception {
        Path shipped = temp.resolve("app").resolve(ShippedCatalogs.SHIPPED_FOLDER);
        if (Files.exists(shipped)) try (var walk = Files.walk(shipped)) {
            for (Path path : walk.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
        }
        Path items = Files.createDirectories(shipped.resolve("items"));
        Files.writeString(items.resolve("_category.json"), header);
        for (int i = 0; i < files.length; i += 2) Files.writeString(items.resolve(files[i] + ".json"), files[i + 1]);
        try (var walk = Files.walk(shipped)) {
            for (Path path : walk.toList()) Files.setLastModifiedTime(path, FileTime.fromMillis(time));
        }
        return shipped;
    }

    @Test
    void firstStartCopiesTheShippedCatalogsAndAnUnchangedInstallationDoesNothing() throws Exception {
        Path shipped = ship(1_000_000, header("torch", "rope"), "torch", entry("torch", "Torch", "Light."), "rope", entry("rope", "Rope", "Fifty feet."));
        Path working = temp.resolve("app").resolve(ShippedCatalogs.DEFAULT_FOLDER);
        ShippedCatalogs.Report report = ShippedCatalogs.update(shipped, working);
        assertEquals(List.of("items/rope.json", "items/torch.json"), report.added());
        assertEquals(List.of("items/_category.json"), report.updated());
        assertEquals(List.of(), report.kept());
        assertEquals(Files.readString(shipped.resolve("items/torch.json")), Files.readString(working.resolve("items/torch.json")));
        assertEquals(2, CatalogFiles.read(working, "items").file().path("entries").size(), "the manifest is not read as a catalog");
        assertEquals(new ShippedCatalogs.Report(List.of(), List.of(), List.of()), ShippedCatalogs.update(shipped, working));
    }

    /**
     * The update replaces what the DM did not change, keeps (and reports) what the DM overwrote, adds new shipped entries,
     * keeps the DM's new entries in the order, and does not bring back an entry the DM deleted.
     */
    @Test
    void anUpdateKeepsEntriesTheDmSavedAndUpdatesTheRest() throws Exception {
        Path shipped = ship(1_000_000, header("torch", "rope", "lamp"), "torch", entry("torch", "Torch", "Light."),
                "rope", entry("rope", "Rope", "Fifty feet."), "lamp", entry("lamp", "Lamp", "Oil."));
        Path working = temp.resolve("app").resolve(ShippedCatalogs.DEFAULT_FOLDER);
        ShippedCatalogs.update(shipped, working);
        // The DM overwrites the torch and saves a new entry in the app, and deletes the lamp by hand.
        CatalogFiles.Entry torch = CatalogFiles.readEntry(working, "items", "torch");
        CatalogFiles.overwriteEntry(working, "items", "torch", torch.revision(), torch.entry().deepCopy().put("text", "My torch."));
        CatalogFiles.createEntry(working, "items", "Torch (custom)", MAPPER.createObjectNode().put("text", "Custom."));
        Files.delete(working.resolve("items/lamp.json"));
        String mine = Files.readString(working.resolve("items/torch.json"));

        // A new version changes torch and rope and adds a lantern.
        ship(2_000_000, header("lantern", "torch", "rope", "lamp"), "torch", entry("torch", "Torch", "Light, improved."),
                "rope", entry("rope", "Rope", "Sixty feet."), "lamp", entry("lamp", "Lamp", "Oil."),
                "lantern", entry("lantern", "Lantern", "Hooded."));
        ShippedCatalogs.Report report = ShippedCatalogs.update(shipped, working);
        assertEquals(List.of("items/lantern.json"), report.added());
        assertEquals(List.of("items/rope.json", "items/_category.json"), report.updated());
        assertEquals(List.of("items/torch.json: kept your version, it differs from the shipped one"), report.kept());
        assertEquals(mine, Files.readString(working.resolve("items/torch.json")), "the DM's overwrite survives the update");
        assertEquals("Sixty feet.", MAPPER.readTree(working.resolve("items/rope.json").toFile()).path("text").asText());
        assertFalse(Files.exists(working.resolve("items/lamp.json")), "a deleted shipped entry is not brought back");
        assertEquals("[\"lantern\",\"torch\",\"rope\",\"lamp\",\"torch-custom\"]",
                MAPPER.readTree(working.resolve("items/_category.json").toFile()).path("order").toString());
        assertTrue(Files.readString(working.resolve(ShippedCatalogs.REPORT)).contains("items/torch.json"));

        // The kept entry stays the DM's on the next version too; once it equals a shipped version it follows updates again.
        Files.writeString(working.resolve("items/torch.json"), entry("torch", "Torch", "Light, improved, again."));
        ship(3_000_000, header("lantern", "torch", "rope", "lamp"), "torch", entry("torch", "Torch", "Light, improved, again."),
                "rope", entry("rope", "Rope", "Sixty feet."), "lamp", entry("lamp", "Lamp", "Oil."),
                "lantern", entry("lantern", "Lantern", "Hooded."));
        assertEquals(List.of(), ShippedCatalogs.update(shipped, working).kept());
        assertFalse(Files.exists(working.resolve(ShippedCatalogs.REPORT)));
        ship(4_000_000, header("lantern", "torch", "rope", "lamp"), "torch", entry("torch", "Torch", "Fourth."),
                "rope", entry("rope", "Rope", "Sixty feet."), "lamp", entry("lamp", "Lamp", "Oil."),
                "lantern", entry("lantern", "Lantern", "Hooded."));
        assertEquals(List.of("items/torch.json"), ShippedCatalogs.update(shipped, working).updated());
    }

    /** A working folder from an older package has no manifest: files that differ are kept (they may be the DM's), the rest added. */
    @Test
    void withoutAManifestDifferingFilesAreKeptAndANewShippedIdThatIsTakenIsNotAdded() throws Exception {
        Path working = Files.createDirectories(temp.resolve("app").resolve(ShippedCatalogs.DEFAULT_FOLDER).resolve("items")).getParent();
        Files.writeString(working.resolve("items/_category.json"), header("torch", "my-lamp"));
        Files.writeString(working.resolve("items/torch.json"), entry("torch", "Torch", "Old or edited."));
        Files.writeString(working.resolve("items/my-lamp.json"), entry("lamp", "My lamp", "Mine."));
        Path shipped = ship(1_000_000, header("torch", "lamp"), "torch", entry("torch", "Torch", "Light."), "lamp", entry("lamp", "Lamp", "Oil."));
        ShippedCatalogs.Report report = ShippedCatalogs.update(shipped, working);
        assertEquals(List.of(), report.added());
        assertEquals(List.of("items/lamp.json: not added, another entry file in items already uses its id \"lamp\"",
                "items/torch.json: kept your version, it differs from the shipped one"), report.kept());
        assertEquals("Old or edited.", MAPPER.readTree(working.resolve("items/torch.json").toFile()).path("text").asText());
        assertFalse(Files.exists(working.resolve("items/lamp.json")));
        ObjectNode header = (ObjectNode) MAPPER.readTree(working.resolve("items/_category.json").toFile());
        assertEquals("[\"torch\",\"lamp\",\"my-lamp\"]", header.path("order").toString());
    }

    @Test
    void aConfiguredFolderIsUsedAsItIsAndAMissingShippedFolderChangesNothing() throws Exception {
        Path settings = temp.resolve("app").resolve("dmmt-settings.ini");
        Files.createDirectories(settings.getParent());
        assertEquals(temp.resolve("app").resolve(ShippedCatalogs.DEFAULT_FOLDER).toAbsolutePath().normalize(),
                ShippedCatalogs.compendiumFolder(settings, ""));
        assertFalse(Files.exists(temp.resolve("app").resolve(ShippedCatalogs.DEFAULT_FOLDER)), "no shipped folder: nothing is created");
        ship(1_000_000, header("torch"), "torch", entry("torch", "Torch", "Light."));
        Path own = temp.resolve("own");
        assertEquals(own.toAbsolutePath().normalize(), ShippedCatalogs.compendiumFolder(settings, own.toString()));
        assertFalse(Files.exists(own));
        Path working = ShippedCatalogs.compendiumFolder(settings, " ");
        assertEquals(temp.resolve("app").resolve(ShippedCatalogs.DEFAULT_FOLDER).toAbsolutePath().normalize(), working);
        assertTrue(Files.isRegularFile(working.resolve("items/torch.json")));
    }

    /** The shared texts file at the root ships and updates like an entry file, and is never read as a catalog. */
    @Test
    void theSharedTextsFileShipsAndUpdatesLikeAnEntryFile() throws Exception {
        String v1 = "{\"format\":\"dmmap-daggerheart-texts\",\"version\":1,\"texts\":{}}\n";
        String v2 = "{\"format\":\"dmmap-daggerheart-texts\",\"version\":1,\"texts\":{} }\n";
        Path shipped = ship(1_000_000, header("torch"), "torch", entry("torch", "Torch", "Light."));
        Files.writeString(shipped.resolve(TextCatalog.FILE), v1);
        Path working = temp.resolve("app").resolve(ShippedCatalogs.DEFAULT_FOLDER);
        assertEquals(List.of("texts.json", "items/torch.json"), ShippedCatalogs.update(shipped, working).added());
        assertEquals(v1, Files.readString(working.resolve(TextCatalog.FILE)));
        assertEquals(List.of("items"), new HostCatalog().snapshot(working).categories(), "texts.json is not a catalog");
        // An unchanged copy takes the new shipped version.
        Files.writeString(shipped.resolve(TextCatalog.FILE), v2);
        Files.setLastModifiedTime(shipped.resolve(TextCatalog.FILE), FileTime.fromMillis(2_000_000));
        assertEquals(List.of("texts.json"), ShippedCatalogs.update(shipped, working).updated());
        assertEquals(v2, Files.readString(working.resolve(TextCatalog.FILE)));
        // A copy the DM edited is kept.
        Files.writeString(working.resolve(TextCatalog.FILE), v1);
        Files.writeString(shipped.resolve(TextCatalog.FILE), v1 + " ");
        Files.setLastModifiedTime(shipped.resolve(TextCatalog.FILE), FileTime.fromMillis(3_000_000));
        assertEquals(List.of("texts.json: kept your version, it differs from the shipped one"), ShippedCatalogs.update(shipped, working).kept());
        assertEquals(v1, Files.readString(working.resolve(TextCatalog.FILE)));
    }
}
