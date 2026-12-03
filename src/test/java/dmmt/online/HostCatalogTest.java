package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class HostCatalogTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private Path directory;

    @BeforeEach
    void setUp() throws IOException {
        directory = Files.createDirectories(Path.of("target", "host-catalog-tests", UUID.randomUUID().toString()));
    }

    @AfterEach
    void tearDown() throws IOException {
        try (var files = Files.walk(directory)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
        }
    }

    private ObjectNode items() throws IOException {
        return (ObjectNode) MAPPER.readTree("""
                {"format":"dmmap-daggerheart","version":1,"category":"items","entries":[
                 {"id":"torch","name":"Torch","text":"Light","automation":{"marker":"old"}}]}
                """);
    }

    /** Task M5: a catalog with v1 sources names them and the exact migration command for this catalog folder. */
    @Test
    void aCatalogWithVersion1SourcesNamesTheMigrationCommandForItsFolder() throws Exception {
        Files.writeString(directory.resolve("items.json"), items().toString());
        List<String> warnings = new ArrayList<>();
        Logger logger = Logger.getLogger(HostCatalog.class.getName());
        Handler handler = new Handler() {
            @Override public void publish(LogRecord record) { warnings.add(record.getMessage()); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        logger.addHandler(handler);
        try {
            new HostCatalog().snapshot(directory);
        } finally {
            logger.removeHandler(handler);
        }
        String warning = warnings.stream().filter(text -> text.contains("version-1 automation")).findFirst().orElseThrow();
        assertTrue(warning.contains("(Torch)"), warning);
        assertTrue(warning.contains("npm run automation:migrate-data -- \"<data folder>\" --catalogs \""
                + directory.toAbsolutePath().normalize() + "\" --dry-run"), warning);
    }

    @Test
    void warmSnapshotsReuseParsingButDetectSameSizeSameTimestampExternalWrites() throws Exception {
        Path file = directory.resolve("items.json");
        Files.writeString(file, items().toString());
        HostCatalog cache = new HostCatalog();
        HostCatalog.Snapshot first = cache.snapshot(directory);
        String oldRevision = first.revision("items");
        assertEquals(1, cache.diagnostics().parses());
        cache.snapshot(directory);
        assertEquals(1, cache.diagnostics().parses());
        assertEquals(2, cache.diagnostics().fileReads());
        var timestamp = Files.getLastModifiedTime(file);
        Files.writeString(file, Files.readString(file).replace("old", "new"));
        Files.setLastModifiedTime(file, timestamp);
        HostCatalog.Snapshot changed = cache.snapshot(directory);
        assertNotEquals(oldRevision, changed.revision("items"));
        assertEquals("new", changed.automation("item:Torch", "Torch", MAPPER.nullNode()).path("marker").asText());
        assertEquals("old", first.automation("item:Torch", "Torch", MAPPER.nullNode()).path("marker").asText(),
                "An in-flight operation keeps its coherent snapshot.");
        assertEquals(2, cache.diagnostics().parses());
    }

    @Test
    void directCatalogEditsErrorsDeletionAndDirectoryChangesNeverServeStaleMechanics() throws Exception {
        Path file = directory.resolve("items.json");
        Files.writeString(file, items().toString());
        HostCatalog cache = new HostCatalog();
        cache.snapshot(directory);
        ObjectNode edited = items();
        ((ObjectNode) edited.path("entries").get(0)).withObject("/automation").put("marker", "saved");
        Files.writeString(file, edited.toString());
        assertEquals("saved", cache.snapshot(directory).automation("feat:Torch", "Torch", MAPPER.nullNode()).path("marker").asText());
        Files.writeString(file, "{broken");
        HostCatalog.Snapshot broken = cache.snapshot(directory);
        // Task R2 (P4 item 1): an unreadable catalog fails the lookup instead of falling back to the stored copy.
        IOException unreadable = assertThrows(IOException.class, () -> broken.automation("item:Torch", "Torch", MAPPER.nullNode()));
        assertTrue(unreadable.getMessage().startsWith("items.json is not valid JSON"), unreadable.getMessage());
        // An unreadable file that is not a category catalog (notes.json) keeps the pre-R2 rule: the stored copy is used.
        Files.writeString(file, items().toString());
        Files.writeString(directory.resolve("notes.json"), "{broken");
        assertTrue(cache.snapshot(directory).automation("item:Lantern", "Lantern", MAPPER.nullNode()).isNull());
        assertEquals("old", cache.snapshot(directory).automation("item:Torch", "Torch", MAPPER.nullNode()).path("marker").asText());
        Files.delete(directory.resolve("notes.json"));
        Files.writeString(file, "{broken");
        IOException error = assertThrows(IOException.class, () -> broken.refresh(MAPPER.createObjectNode()));
        assertTrue(error.getMessage().startsWith("items.json is not valid JSON at line 1, column "), error.getMessage());
        assertTrue(error.getMessage().endsWith("Fix the file, then reload."), error.getMessage());
        assertThrows(IOException.class, broken::requireReadable);
        Files.writeString(file, "{\"entries\":{}}");
        var envelope = assertThrows(CatalogFiles.Rejected.class, () -> cache.snapshot(directory).refresh(MAPPER.createObjectNode()));
        assertEquals("items.json must be a JSON object with an \"entries\" list.", envelope.getMessage());
        Files.writeString(file, items().toString());
        assertEquals("old", cache.snapshot(directory).automation("item:Torch", "Torch", MAPPER.nullNode()).path("marker").asText());
        Files.delete(file);
        assertNull(cache.snapshot(directory).document("items"));
        assertNull(cache.snapshot(null).card("Torch"));
    }

    @Test
    void invalidDirectEditsStayLoadedAndLogActionableValidationWarnings() throws Exception {
        ObjectNode invalid = items();
        ((ObjectNode) invalid.path("entries").get(0).path("automation")).put("actions", "not a list");
        Files.writeString(directory.resolve("items.json"), invalid.toString());
        Logger logger = Logger.getLogger(HostCatalog.class.getName());
        List<String> warnings = new ArrayList<>();
        Handler handler = new Handler() {
            @Override public void publish(LogRecord record) { warnings.add(record.getMessage()); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        logger.addHandler(handler);
        try {
            HostCatalog.Snapshot snapshot = new HostCatalog().snapshot(directory);
            assertEquals("old", snapshot.automation("item:Torch", "Torch", MAPPER.nullNode()).path("marker").asText());
        } finally {
            logger.removeHandler(handler);
        }
        assertTrue(warnings.contains("Catalog validation warning: items.json entries[0] (id \"torch\", name \"Torch\"): "
                + "automation.actions must be a list."), warnings.toString());
    }

    @Test
    void invalidV2SourcesAreLoggedWithEntryAndFieldPathsWithoutChangingV1Lookups() throws Exception {
        ObjectNode catalog = items();
        ((com.fasterxml.jackson.databind.node.ArrayNode) catalog.path("entries")).addObject().put("id", "lantern").put("name", "Lantern")
                .set("automation", MAPPER.readTree("""
                        {"rules":[{"id":"glow","trigger":{"type":"action"},"steps":[]}]}
                        """));
        Files.writeString(directory.resolve("items.json"), catalog.toString());
        Logger logger = Logger.getLogger(HostCatalog.class.getName());
        List<String> warnings = new ArrayList<>();
        Handler handler = new Handler() {
            @Override public void publish(LogRecord record) { warnings.add(record.getMessage()); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        logger.addHandler(handler);
        try {
            HostCatalog.Snapshot snapshot = new HostCatalog().snapshot(directory);
            assertEquals("old", snapshot.automation("item:Torch", "Torch", MAPPER.nullNode()).path("marker").asText());
            assertEquals(2, snapshot.document("items").path("entries").size());
            // A migrated (v2) catalog source replaces a sheet's stored v1 copy instead of falling back to it.
            assertTrue(snapshot.automation("item:Lantern", "Lantern", MAPPER.readTree("{\"actions\":[]}")).has("rules"));
        } finally {
            logger.removeHandler(handler);
        }
        assertTrue(warnings.contains("Catalog validation warning: items.json entries[1] (id \"lantern\", name \"Lantern\"): "
                + "/entries/1/automation/rules/0/label: User-invoked rules require a label"), warnings.toString());
    }

    @Test
    void validatorFailuresAreLoggedWithTheFileNameAndTheCatalogStillLoads() throws Exception {
        Files.writeString(directory.resolve("items.json"), items().toString());
        Logger logger = Logger.getLogger(HostCatalog.class.getName());
        List<String> warnings = new ArrayList<>();
        Handler handler = new Handler() {
            @Override public void publish(LogRecord record) { warnings.add(record.getMessage()); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        logger.addHandler(handler);
        try {
            for (Throwable failure : List.of(new NullPointerException("validator bug"), new StackOverflowError())) {
                warnings.clear();
                HostCatalog catalog = new HostCatalog((file, category, bytes) -> {
                    if (failure instanceof RuntimeException e) throw e;
                    throw (Error) failure;
                });
                HostCatalog.Snapshot snapshot = catalog.snapshot(directory);
                assertDoesNotThrow(snapshot::requireReadable);
                assertEquals("old", snapshot.automation("item:Torch", "Torch", MAPPER.nullNode()).path("marker").asText());
                assertTrue(warnings.stream().anyMatch(w -> w.startsWith("Catalog validation failed unexpectedly for items.json")),
                        warnings.toString());
            }
        } finally {
            logger.removeHandler(handler);
        }
    }

    @Test
    void indexedLookupsPreservePreferenceNestedSpellsAndCallerIsolation() throws Exception {
        Files.writeString(directory.resolve("ancestries.json"), """
                {"category":"ancestries","entries":[{"name":"Book","automation":{"marker":"ancestry"}},
                 {"features":[{"name":"Nested","automation":{"marker":"nested"}}]}]}
                """);
        Files.writeString(directory.resolve("domain-cards.json"), """
                {"category":"domain-cards","entries":[{"name":"Book","automation":{"marker":"card"},
                 "spells":[{"name":"Spark","automation":{"marker":"spell"}}]}]}
                """);
        HostCatalog.Snapshot snapshot = new HostCatalog().snapshot(directory);
        assertEquals("card", snapshot.automation("card:Book", "Book", MAPPER.nullNode()).path("marker").asText());
        assertEquals("ancestry", snapshot.automation("feat:Book", "Book", MAPPER.nullNode()).path("marker").asText());
        assertEquals("nested", snapshot.automation("Nested").path("marker").asText());
        assertEquals("spell", snapshot.automation("card:Book/Spark", "Spark", MAPPER.nullNode()).path("marker").asText());
        ((ObjectNode) snapshot.card("Book")).put("name", "Changed");
        ((ObjectNode) snapshot.automation("Nested")).put("marker", "Changed");
        assertEquals("Book", snapshot.card("Book").path("name").asText());
        assertEquals("nested", snapshot.automation("Nested").path("marker").asText());
    }

    @Test
    void theLiveV2TempestResolvesItsCastsAndDamageRulesFromTheCard() throws Exception {
        // Since R3 the maintained Tempest is v2: the card holds the three casts and their damage rules, and each spell its own.
        Files.copy(Path.of("dmmap-daggerheart", "domain-cards.json"), directory.resolve("domain-cards.json"));
        HostCatalog.Snapshot snapshot = new HostCatalog().snapshot(directory);
        var card = snapshot.automation("card:Tempest", "Tempest", MAPPER.nullNode());
        assertTrue(card.has("rules"));
        String[] names = {"blizzard", "hurricane", "sandstorm"};
        int[][] dice = {{2, 20, 8}, {3, 10, 10}, {5, 6, 9}};
        for (int i = 0; i < names.length; i++) {
            String on = "source:featureAction:card:Tempest:" + names[i];
            JsonNode trigger = null;
            for (JsonNode rule : card.path("rules")) if (on.equals(rule.path("trigger").path("on").asText())) trigger = rule;
            assertNotNull(trigger, names[i]);
            JsonNode roll = trigger.path("steps").get(0);
            assertEquals(dice[i][0], roll.path("count").asInt());
            assertEquals(dice[i][1], roll.path("sides").asInt());
            assertEquals(dice[i][2], roll.path("bonus").asInt());
        }
        String spell = Character.toUpperCase(names[0].charAt(0)) + names[0].substring(1);
        assertTrue(snapshot.automation("card:Tempest/" + spell, spell, MAPPER.nullNode()).has("rules"));
    }

    @Test
    void tempestSpellsResolveCanonicalDamageAndPreserveLegacyActionSources() throws Exception {
        // The v1 Tempest (R3 rewrote the maintained card as v2).
        Files.copy(V1Catalogs.directory().resolve("domain-cards.json"), directory.resolve("domain-cards.json"));
        HostCatalog.Snapshot snapshot = new HostCatalog().snapshot(directory);
        String[] names = {"Blizzard", "Hurricane", "Sandstorm"};
        String[] dice = {"2d20+8", "3d10+10", "5d6+9"};
        var legacy = snapshot.automation("card:Tempest", "Tempest", MAPPER.nullNode());
        assertEquals(3, legacy.path("actions").size());
        for (int i = 0; i < names.length; i++) {
            var automation = snapshot.automation("card:Tempest/" + names[i], names[i], MAPPER.nullNode());
            var trigger = automation.path("conditionalRollTriggers").get(0);
            assertEquals("card:" + names[i], trigger.path("on").asText());
            assertEquals(dice[i], trigger.path("damage").path("dice").asText());
            assertTrue(trigger.path("successIfKnown").asBoolean());
            assertEquals(dice[i], legacy.path("conditionalRollTriggers").get(i).path("damage").path("dice").asText());
        }
        assertTrue(snapshot.card("Tempest").path("text").asText().startsWith("Choose one of the following tempests"));
    }

    @Test
    void hydrationKeepsIndependentSheetStateAndCatalogDefinitions() throws Exception {
        Files.writeString(directory.resolve("items.json"), items().toString());
        HostCatalog.Snapshot snapshot = new HostCatalog().snapshot(directory);
        ObjectNode first = (ObjectNode) MAPPER.readTree("""
                {"inventory":[{"name":"Torch","note":"Light","qty":2,"automation":{"marker":"old"}}],"resources":{"tokens":3}}
                """);
        ObjectNode second = first.deepCopy();
        snapshot.refresh(first);
        snapshot.refresh(second);
        ((ObjectNode) first.path("inventory").get(0)).withObject("/automation").put("marker", "changed");
        first.withObject("/resources").put("tokens", 0);
        assertEquals("old", second.path("inventory").get(0).path("automation").path("marker").asText());
        assertEquals(3, second.path("resources").path("tokens").asInt());
        assertEquals("old", snapshot.automation("Torch").path("marker").asText());
    }
}
