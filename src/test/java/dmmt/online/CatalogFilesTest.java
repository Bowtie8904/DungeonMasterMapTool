package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CatalogFilesTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    @TempDir Path temp;

    private ObjectNode file(String entries) throws Exception {
        ObjectNode file = (ObjectNode) MAPPER.readTree("""
                {"format":"dmmap-daggerheart","version":1,"category":"items","label":"Items","extension":{"keep":true},"entries":[]}
                """);
        file.set("entries", MAPPER.readTree(entries));
        return file;
    }

    private static ObjectNode copyOf(String variantOf, String id, String name) {
        return MAPPER.createObjectNode().put("id", id).put("name", name).put("variantOf", variantOf);
    }

    @Test
    void acceptsAllMaintainedCatalogsIncludingNestedAutomationAndSubclassStages() throws Exception {
        for (String category : CatalogFiles.CATEGORIES)
            assertDoesNotThrow(() -> CatalogFiles.validate(CatalogFiles.read(Path.of("dmmap-daggerheart"), category).file(), category), category);
    }

    @Test
    void validatesOptionalClassBackgroundFieldsAndPreservesExistingClassContracts() throws Exception {
        ObjectNode catalog = file("""
                [{"id":"class","name":"Example","kind":"class","domains":["Sage"],"startingHp":6,"startingEvasion":10}]
                """);
        catalog.put("category", "classes");
        ObjectNode entry = (ObjectNode) catalog.path("entries").get(0);
        assertDoesNotThrow(() -> CatalogFiles.validate(catalog, "classes"));
        entry.putArray("backgroundFields").add("Patron").add("Age").add("patron");
        assertDoesNotThrow(() -> CatalogFiles.validate(catalog, "classes"));
        for (String invalid : List.of("null", "\"Patron\"", "[42]", "[\"\"]", "[\"  \"]")) {
            entry.set("backgroundFields", MAPPER.readTree(invalid));
            var rejected = assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.validate(catalog, "classes"));
            assertEquals(400, rejected.status());
            assertEquals("classes.json entries[0] (id \"class\", name \"Example\"): "
                    + "backgroundFields must be a list of non-empty text labels.", rejected.getMessage());
        }
    }

    @Test
    void rejectsInvalidEquippedLightSettingsWithAnActionableCatalogError() throws Exception {
        var catalog = file("""
                [{"id":"torch","name":"Torch","automation":{"tokenLight":"torch","tokenLightSettings":{"rangeTiles":6}}}]
                """);
        assertDoesNotThrow(() -> CatalogFiles.validate(catalog, "items"));
        var settings = (ObjectNode) catalog.path("entries").get(0).path("automation").path("tokenLightSettings");
        settings.put("rangeTiles", -1);
        var rejected = assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.validate(catalog, "items"));
        assertEquals(400, rejected.status());
        assertTrue(rejected.getMessage().startsWith("items.json entries[0] (id \"torch\", name \"Torch\"): automation: "),
                rejected.getMessage());
        assertTrue(rejected.getMessage().contains("tokenLightSettings.rangeTiles"));
    }

    @Test
    void validationAndReadErrorsNameTheFileEntryAndField() throws Exception {
        ObjectNode items = file("""
                [{"id":"one","name":"One"},{"id":"two","name":"Two","automation":{"actions":"not a list"}}]
                """);
        assertEquals("items.json entries[1] (id \"two\", name \"Two\"): automation.actions must be a list.",
                assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.validate(items, "items")).getMessage());
        ((ObjectNode) items.path("entries").get(1)).remove("automation");
        ((ObjectNode) items.path("entries").get(1)).put("id", "one");
        assertEquals("items.json entries[1] (id \"one\", name \"Two\"): Duplicate id; entry IDs must be unique within the file.",
                assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.validate(items, "items")).getMessage());
        ((ObjectNode) items.path("entries").get(1)).remove("name");
        assertEquals("items.json entries[1] (id \"one\"): name must be nonblank text.",
                assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.validate(items, "items")).getMessage());
        assertEquals("armor.json: expected \"format\": \"dmmap-daggerheart\", \"version\": 1 or 2 and \"category\": \"armor\".",
                assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.validate(items, "armor")).getMessage());

        ObjectNode weapons = file("""
                [{"id":"blade","name":"Blade","weapon":{"slot":"primary","trait":"Agility","range":"Melee","burden":"One-Handed",
                  "damage":{"type":"physical","bonus":0}}}]
                """);
        weapons.put("category", "weapons");
        assertEquals("weapons.json entries[0] (id \"blade\", name \"Blade\"): weapon.damage.dice must be nonblank text.",
                assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.validate(weapons, "weapons")).getMessage());

        var missing = assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.read(temp, "items"));
        assertEquals(404, missing.status());
        assertTrue(missing.getMessage().startsWith("The items catalog is missing."), missing.getMessage());
        // An old single file that is not valid JSON is not converted and is reported as before.
        Files.writeString(temp.resolve("items.json"), "{\n  \"entries\": [\n    {\"id\": \"one\",}\n  ]\n}\n");
        var malformed = assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.read(temp, "items"));
        assertEquals(400, malformed.status());
        assertTrue(malformed.getMessage().startsWith("items.json is not valid JSON at line 3, column "), malformed.getMessage());
        Files.writeString(temp.resolve("items.json"), "[]");
        assertEquals("items.json must be a JSON object with an \"entries\" list.",
                assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.read(temp, "items")).getMessage());
        // A malformed entry file names itself.
        Files.writeString(temp.resolve("items.json"), file("[{\"id\":\"one\",\"name\":\"One\"}]").toString());
        CatalogFiles.read(temp, "items");
        Files.writeString(temp.resolve("items").resolve("one.json"), "{\n \"id\": \"one\",\n}\n");
        var entry = assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.read(temp, "items"));
        assertEquals(400, entry.status());
        assertTrue(entry.getMessage().startsWith("items/one.json is not valid JSON at line 3, column "), entry.getMessage());
    }

    @Test
    void savesCustomizedCopiesAsNewEntriesWithoutRewritingExistingEntries() throws Exception {
        ObjectNode original = file("""
                [{"id":"one","name":"One","text":"Old","extra":{"keep":42}},{"id":"two","name":"Two","text":"Untouched"}]
                """);
        Files.writeString(temp.resolve("items.json"), original.toString());
        var loaded = CatalogFiles.readCopyable(temp, "items");
        Path folder = temp.resolve("items");
        String one = Files.readString(folder.resolve("one.json"));
        String two = Files.readString(folder.resolve("two.json"));
        ObjectNode copy = copyOf("one", "client-id", "Client name").put("text", "Copy");
        copy.putObject("_editorOriginal").put("name", "Stale snapshot");
        var saved = CatalogFiles.createEntry(temp, "items", "  One (custom) ", copy);
        assertEquals("one-custom", saved.id(), "the id comes from the name, not from the request");
        assertEquals("items/one-custom.json", saved.file());
        ObjectNode disk = LiveCatalogs.read(temp, "items");
        assertEquals(original.path("entries").get(0), disk.path("entries").get(0));
        assertEquals(original.path("entries").get(1), disk.path("entries").get(1));
        assertEquals(original.path("extension"), disk.path("extension"));
        assertEquals("one-custom", disk.path("entries").get(2).path("id").asText());
        assertEquals("One (custom)", disk.path("entries").get(2).path("name").asText(), "the name is trimmed");
        assertEquals("one", disk.path("entries").get(2).path("variantOf").asText());
        assertFalse(disk.path("entries").get(2).has("_editorOriginal"));
        assertNotEquals(loaded.revision(), saved.document().revision());
        assertEquals(saved.document().file(), disk);
        assertEquals(CampaignStore.sha256(Files.readAllBytes(folder.resolve("one-custom.json"))), saved.revision());
        assertEquals(one, Files.readString(folder.resolve("one.json")), "existing entry files are never rewritten");
        assertEquals(two, Files.readString(folder.resolve("two.json")));
        assertEquals(MAPPER.readTree(Files.readString(folder.resolve("one-custom.json"))), disk.path("entries").get(2));

        for (String taken : List.of("one (CUSTOM)", " two ")) {
            var duplicate = assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.createEntry(temp, "items", taken, copyOf("one", "x", "X")));
            assertEquals(409, duplicate.status());
            assertTrue(duplicate.getMessage().endsWith("already exists in the items catalog. Choose another name."), duplicate.getMessage());
        }
        for (String blank : java.util.Arrays.asList("", "   ", null)) {
            var missing = assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.createEntry(temp, "items", blank, copyOf("one", "x", "X")));
            assertEquals(400, missing.status());
            assertEquals("Enter a name for the new entry.", missing.getMessage());
        }
        assertEquals(400, assertThrows(CatalogFiles.Rejected.class,
                () -> CatalogFiles.createEntry(temp, "items", "x".repeat(101), copyOf("one", "x", "X"))).status());
        var rejected = assertThrows(CatalogFiles.Rejected.class,
                () -> CatalogFiles.createEntry(temp, "items", "New", copyOf("missing", "new", "New")));
        assertEquals(400, rejected.status());
        assertEquals("A customized copy must name an existing items entry ID in variantOf.", rejected.getMessage());
        // An entry without variantOf is a plain new entry (the entry editor's Save as new).
        assertEquals("new", CatalogFiles.createEntry(temp, "items", "New", MAPPER.createObjectNode().put("text", "Plain")).id());
        assertEquals(List.of("one", "two", "one-custom", "new"), stems(folder));
    }

    @Test
    void onlyCopyableCatalogsAreServedForCustomizeCopy() throws Exception {
        ObjectNode classes = (ObjectNode) MAPPER.readTree("""
                {"format":"dmmap-daggerheart","version":1,"category":"classes","entries":[
                 {"id":"bard","name":"Bard","kind":"class","domains":["Grace"],"startingHp":5,"startingEvasion":10}]}
                """);
        Files.writeString(temp.resolve("classes.json"), classes.toString());
        var document = CatalogFiles.read(temp, "classes");
        var rejected = assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.readCopyable(temp, "classes"));
        assertEquals(404, rejected.status());
        assertTrue(rejected.getMessage().contains("Edit the classes entry files directly"), rejected.getMessage());
        assertNotNull(document.revision());
        assertEquals(404, assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.createEntry(temp, "../items", "X",
                copyOf("bard", "bard-copy", "Bard Copy"))).status());
        assertEquals(404, assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.readCopyable(temp, "../items")).status());
        assertEquals(classes, LiveCatalogs.read(temp, "classes"));
    }

    /**
     * A copy is one new entry file in the style of the folder (one-space JSON, the folder's line breaks) and one more stem at the
     * end of {@code _category.json}'s order; nothing else is written. A copy whose id collides case-insensitively with an existing
     * file, or is a Windows device name, gets a deterministic distinct file name.
     */
    @Test
    void addingACopyWritesOneNewEntryFileAndAppendsItsStemToTheOrder() throws Exception {
        String head = "{\r\n \"format\": \"dmmap-daggerheart\",\r\n \"version\": 1,\r\n \"category\": \"items\",\r\n \"entries\": [\r\n";
        String first = "  {\r\n   \"id\": \"one\",\r\n   \"name\": \"One\",\r\n   \"tags\": [\"a\", \"b\"],\r\n   \"empty\": {}\r\n  }";
        String tail = "\r\n ]\r\n}\r\n";
        Files.writeString(temp.resolve("items.json"), head + first + tail);
        var loaded = CatalogFiles.read(temp, "items");
        Path folder = temp.resolve("items");
        assertEquals("{\r\n \"id\": \"one\",\r\n \"name\": \"One\",\r\n \"tags\": [\"a\", \"b\"],\r\n \"empty\": {}\r\n}\r\n",
                Files.readString(folder.resolve("one.json")), "the converted entry keeps its own text at column 0");
        ObjectNode added = copyOf("one", "two", "Two");
        added.putObject("extra").putArray("list").add(1);
        CatalogFiles.createEntry(temp, "items", "Two", added);
        String after = Files.readString(folder.resolve("two.json"));
        assertTrue(after.startsWith("{\r\n \"id\": \"two\",\r\n \"name\": \"Two\",\r\n"), after);
        assertTrue(after.endsWith("}\r\n"), after);
        assertEquals(List.of("one", "two"), stems(folder));
        // Task CE3: the id comes from the name with the C1 file-name rules (collisions get -2, device names a trailing _).
        CatalogFiles.createEntry(temp, "items", "Two!", copyOf("one", "ignored", "Ignored"));
        var device = CatalogFiles.createEntry(temp, "items", "Con", copyOf("one", "ignored", "Ignored")).document();
        assertEquals(List.of("one", "two", "two-2", "con_"), stems(folder));
        assertEquals(List.of("one", "two", "two-2", "con_"), java.util.stream.StreamSupport.stream(device.file().path("entries").spliterator(), false)
                .map(entry -> entry.path("id").asText()).toList());
        try (var files = Files.list(folder)) {
            assertEquals(5, files.count(), "four entry files and _category.json, no staging leftovers");
        }
    }

    private static List<String> stems(Path folder) throws Exception {
        return java.util.stream.StreamSupport.stream(MAPPER.readTree(folder.resolve(CatalogFolders.CATEGORY_FILE).toFile())
                .path("order").spliterator(), false).map(JsonNode::asText).toList();
    }

    @Test
    void rejectsInvalidAutomationAndInvalidNumbersWithoutWriting() throws Exception {
        ObjectNode original = file("[{\"id\":\"one\",\"name\":\"One\"}]");
        Files.writeString(temp.resolve("items.json"), original.toString());
        var loaded = CatalogFiles.read(temp, "items");
        ObjectNode invalid = copyOf("one", "new", "New");
        invalid.putObject("automation").putObject("uses").put("max", -1).put("per", "never");
        var uses = assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.createEntry(temp, "items", "New", invalid));
        assertEquals("items.json entries[1] (id \"new\", name \"New\"): automation.uses.max must be a whole number between 1 and 1000.",
                uses.getMessage());
        invalid.remove("automation");
        invalid.putObject("automation").put("actions", "not a list");
        assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.createEntry(temp, "items", "New", invalid));
        assertEquals(original, LiveCatalogs.read(temp, "items"));
        assertFalse(Files.exists(temp.resolve("items").resolve("new.json")));
    }

    @Test
    void namedResourceKeysAndUnknownExtensionFieldsAreNotMistakenForRuleBlocks() throws Exception {
        ObjectNode file = file("""
                [{"id":"one","name":"One","extension":{"features":42,"uses":"notes"},
                  "automation":{"resources":[{"id":"actions","label":"Action points","initial":2}],
                  "actions":[{"id":"use","label":"Use","cost":{"actions":1,"uses":2},"steps":[]}]}}]
                """);
        assertDoesNotThrow(() -> CatalogFiles.validate(file, "items"));
    }

    @Test
    void refreshesRulesAndNamesWithoutResettingStateOrOverwritingManualEquipmentChanges() throws Exception {
        ObjectNode before = file("""
                [{"id":"mask","name":"Mask","text":"Old rules","automation":{"uses":{"max":1,"per":"longRest"}}}]
                """);
        ObjectNode sheet = (ObjectNode) MAPPER.readTree("""
                {"className":"Bard","evasion":12,"hp":{"slots":7,"on":4},"stress":{"on":3},"hope":{"on":2},
                 "usage":{"item:Mask":{"used":1,"per":"longRest"}},"resources":{"favor":2},
                 "inventory":[{"name":"Mask","note":"Old rules","type":"gear","qty":3,
                   "automation":{"uses":{"max":1,"per":"longRest"}}},
                   {"name":"Mask","note":"My custom item","type":"gear","qty":1,"custom":true}],
                 "features":[],"heritage":[],"notes":"Keep my notes"}
                """);
        CatalogSheets.refresh(sheet, List.of(before));
        ObjectNode after = before.deepCopy();
        ObjectNode entry = (ObjectNode) after.path("entries").get(0);
        entry.put("name", "New Mask").put("text", "New rules");
        entry.putObject("automation").putObject("uses").put("max", 2).put("per", "longRest");
        CatalogSheets.refresh(sheet, List.of(after));
        assertEquals("New Mask", sheet.path("inventory").get(0).path("name").asText());
        assertEquals("New rules", sheet.path("inventory").get(0).path("note").asText());
        assertEquals(2, sheet.path("inventory").get(0).path("automation").path("uses").path("max").asInt());
        assertEquals(3, sheet.path("inventory").get(0).path("qty").asInt());
        assertEquals("My custom item", sheet.path("inventory").get(1).path("note").asText());
        assertEquals(1, sheet.path("usage").path("item:New Mask").path("used").asInt());
        assertEquals(4, sheet.path("hp").path("on").asInt());
        assertEquals(7, sheet.path("hp").path("slots").asInt());
        assertEquals(12, sheet.path("evasion").asInt());
        assertEquals(2, sheet.path("resources").path("favor").asInt());
        ((ObjectNode) sheet.path("inventory").get(0)).put("note", "Manual override");
        entry.put("text", "Third rules");
        CatalogSheets.refresh(sheet, List.of(after));
        assertEquals("Manual override", sheet.path("inventory").get(0).path("note").asText());
    }

    @Test
    void legacySheetsRefreshAfterRestartAndArmorOverridesRemainIndependent() throws Exception {
        ObjectNode catalog = (ObjectNode) MAPPER.readTree("""
                {"category":"armor","entries":[{"id":"a","name":"New Armor","tier":1,
                "armor":{"score":4,"major":7,"severe":15},
                "_editorOriginal":{"id":"a","name":"Armor","tier":1,"armor":{"score":3,"major":5,"severe":12}}}]}
                """);
        ObjectNode sheet = (ObjectNode) MAPPER.readTree("""
                {"activeArmor":{"name":"Armor","tier":1,"score":3,"major":99,"severe":12},
                "armorTrack":{"on":2,"slots":3},"carriedArmor":[]}
                """);
        CatalogSheets.refresh(sheet, List.of(catalog));
        assertEquals("New Armor", sheet.path("activeArmor").path("name").asText());
        assertEquals(4, sheet.path("activeArmor").path("score").asInt());
        assertEquals(99, sheet.path("activeArmor").path("major").asInt());
        assertEquals(15, sheet.path("activeArmor").path("severe").asInt());
        assertEquals(2, sheet.path("armorTrack").path("on").asInt());
    }

    @Test
    void legacyEditorFeatureIdentitiesKeepLearnedFeaturesLinkedAfterRenamingAndReordering() throws Exception {
        ObjectNode original = (ObjectNode) MAPPER.readTree("""
                {"format":"dmmap-daggerheart","version":1,"category":"classes","label":"Classes","entries":[
                 {"id":"sub","name":"Ranger: Example","kind":"subclass","parent":"Ranger","stage":"foundation",
                  "features":[{"name":"First","text":"Old","automation":{"uses":{"max":1,"per":"longRest"}}},
                              {"name":"Second","text":"Second rules"}]}]}
                """);
        ObjectNode sheet = (ObjectNode) MAPPER.readTree("""
                {"className":"Ranger","subclass":"Example","evasion":13,"hp":{"on":3,"slots":7},
                "features":[{"name":"First","text":"Old","source":"Subclass foundation - Example",
                  "automation":{"uses":{"max":1,"per":"longRest"}}}],
                "usage":{"feat:First":{"used":1,"per":"longRest"}},"heritage":[]}
                """);
        CatalogSheets.refresh(sheet, List.of(original));

        // Shape written by the removed in-app editor: hidden feature identities plus an _editorOriginal snapshot.
        JsonNode before = original.path("entries").get(0);
        String firstId = CatalogFiles.featureId(before, before.path("features").get(0), "features", 0);
        String secondId = CatalogFiles.featureId(before, before.path("features").get(1), "features", 1);
        ObjectNode edited = original.deepCopy();
        ObjectNode entry = (ObjectNode) edited.path("entries").get(0);
        ObjectNode snapshot = entry.deepCopy();
        ((ObjectNode) snapshot.path("features").get(0)).put("_catalogFeatureId", firstId);
        ((ObjectNode) snapshot.path("features").get(1)).put("_catalogFeatureId", secondId);
        ObjectNode first = ((ObjectNode) entry.path("features").get(0)).deepCopy()
                .put("_catalogFeatureId", firstId).put("name", "Renamed").put("text", "New text");
        first.putObject("automation").putObject("uses").put("max", 2).put("per", "longRest");
        ObjectNode second = ((ObjectNode) entry.path("features").get(1)).deepCopy().put("_catalogFeatureId", secondId);
        entry.put("name", "Ranger: Example Plus");
        entry.putArray("features").add(second).add(first);
        entry.set("_editorOriginal", snapshot);
        assertDoesNotThrow(() -> CatalogFiles.validate(edited, "classes"));

        CatalogSheets.refresh(sheet, List.of(edited));
        assertEquals("Renamed", sheet.path("features").get(0).path("name").asText());
        assertEquals("New text", sheet.path("features").get(0).path("text").asText());
        assertEquals(2, sheet.path("features").get(0).path("automation").path("uses").path("max").asInt());
        assertEquals(1, sheet.path("usage").path("feat:Renamed").path("used").asInt());
        assertEquals(13, sheet.path("evasion").asInt());
        assertEquals(3, sheet.path("hp").path("on").asInt());
        assertEquals("Example Plus", sheet.path("subclass").asText());
        CatalogSheets.refresh(sheet, List.of(edited));
        assertEquals("Subclass foundation - Example Plus", sheet.path("features").get(0).path("source").asText());
        ObjectNode unlinked = (ObjectNode) MAPPER.readTree("""
                {"className":"Ranger","subclass":"Example","features":[
                  {"name":"First","text":"Old","source":"Subclass foundation - Example","automation":{"uses":{"max":1,"per":"longRest"}}}]}
                """);
        CatalogSheets.refresh(unlinked, List.of(edited));
        assertEquals("Renamed", unlinked.path("features").get(0).path("name").asText());
    }
    @Test
    void validatesMixedV1V2EnvelopesWithFileEntryAndFieldDiagnostics() throws Exception {
        ObjectNode mixed = file("""
                [{"id":"one","name":"One","automation":{"modifiers":[{"stat":"evasion","value":1}]}},
                 {"id":"two","name":"Two","automation":{"rules":[{"id":"use","label":"Use","trigger":{"type":"action"},
                   "steps":[{"type":"spend","resource":{"track":"hope"},"amount":1}],"texts":{"button":"Use","reportTitle":"Two - Use"}}]}}]
                """);
        assertDoesNotThrow(() -> CatalogFiles.validate(mixed, "items"));

        ((ObjectNode) mixed.path("entries").get(1).path("automation").path("rules").get(0)).remove("label");
        assertEquals("items.json entries[1] (id \"two\", name \"Two\"): /entries/1/automation/rules/0/label: "
                        + "User-invoked rules require a label",
                assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.validate(mixed, "items")).getMessage());

        ObjectNode step = (ObjectNode) mixed.path("entries").get(1).path("automation").path("rules").get(0).path("steps").get(0);
        ((ObjectNode) mixed.path("entries").get(1).path("automation").path("rules").get(0)).put("label", "Use");
        step.put("amount", "1").put("cost", 2);
        assertEquals(String.join("\n",
                        "items.json entries[1] (id \"two\", name \"Two\"): /entries/1/automation/rules/0/steps/0/cost: Unknown field",
                        "items.json entries[1] (id \"two\", name \"Two\"): /entries/1/automation/rules/0/steps/0/amount: must be number",
                        "items.json entries[1] (id \"two\", name \"Two\"): /entries/1/automation/rules/0/steps/0/amount: must be object"),
                assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.validate(mixed, "items")).getMessage());

        mixed.put("version", 2);
        step.put("amount", 1).remove("cost");
        assertEquals("items.json entries[0] (id \"one\", name \"One\"): /entries/0/automation: Version-2 catalogs cannot contain a "
                        + "version-1 automation source; migrate this source or keep the catalog envelope at version 1",
                assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.validate(mixed, "items")).getMessage());
        ((ObjectNode) mixed.path("entries").get(0)).remove("automation");
        assertDoesNotThrow(() -> CatalogFiles.validate(mixed, "items"));

        mixed.put("version", 2).putArray("templates").addObject().put("id", "t").putObject("parameters");
        assertEquals("items.json: /templates/0/steps: Required field is missing",
                assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.validate(mixed, "items")).getMessage());
    }

    @Test
    void versionOneEnvelopesKeepTheirPreviousHostChecksOutsideV2Sources() throws Exception {
        // Known, intended difference from TypeScript: the host does not reject "templates" in a version-1 envelope
        // (TS v1-ambiguous), nor a string version, nameless features, long names, reserved keys in editor snapshots or
        // duplicate keys outside v2 sources. Only the explicit v2 source ("two") gets the v2 checks.
        String text = """
                {"format":"dmmap-daggerheart","version":"1","category":"items","templates":"opaque","entries":[
                 {"id":"one","name":"One","features":[{"text":"nameless"},{"name":"   "}],"meta":{"k":1,"k":2},
                  "automation":{"modifiers":[{"stat":"evasion","value":1}]}},
                 {"id":"two","name":"Two","automation":{"rules":[]}}]}
                """;
        ObjectNode file = (ObjectNode) MAPPER.readTree(text);
        ((ObjectNode) file.path("entries").get(0)).put("name", "x".repeat(300));
        ((ObjectNode) file.path("entries").get(0)).putObject("_editorOriginal").put("constructor", 1);
        assertDoesNotThrow(() -> CatalogFiles.validate(file, "items", text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));

        file.put("version", 2).remove("templates");
        ((ObjectNode) file.path("entries").get(0)).remove(List.of("automation", "_editorOriginal"));
        var rejected = assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.validate(file, "items"));
        assertTrue(rejected.getMessage().startsWith("items.json entries[0] (id \"one\", name \"" + "x".repeat(300) + "\"): "
                + "/entries/0/name: must NOT have more than 240 characters"), rejected.getMessage());
    }

    @Test
    void acceptsVersionTwoFixturesAndRejectsDuplicateKeysInFileText() throws Exception {
        ObjectNode classes = (ObjectNode) MAPPER.readTree(getClass().getResourceAsStream("/daggerheart/automation-v2/v2-core.json"));
        assertDoesNotThrow(() -> CatalogFiles.validate(classes, "classes"));
        ObjectNode legacyClasses = (ObjectNode) MAPPER.readTree(getClass().getResourceAsStream("/daggerheart/automation-v2/v1-core.json"));
        assertDoesNotThrow(() -> CatalogFiles.validate(legacyClasses, "classes"));

        String text = """
                {"format":"dmmap-daggerheart","version":1,"category":"items","entries":[
                 {"id":"one","name":"One","automation":{"rules":[],"rules":[]}}]}
                """;
        ObjectNode parsed = (ObjectNode) MAPPER.readTree(text);
        assertDoesNotThrow(() -> CatalogFiles.validate(parsed, "items"));
        var duplicate = assertThrows(CatalogFiles.Rejected.class,
                () -> CatalogFiles.validate(parsed, "items", ("\uFEFF" + text).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertEquals(400, duplicate.status());
        assertTrue(duplicate.getMessage().startsWith("items.json entries[0] (id \"one\", name \"One\"): /entries/0/automation/rules: "
                + "Duplicate JSON key \"rules\" at character "), duplicate.getMessage());
    }

    @Test
    void maintainedCatalogFilesValidateAsMixedEnvelopesFromTheirText() throws Exception {
        for (String category : CatalogFiles.CATEGORIES) {
            CatalogFiles.Document document = CatalogFiles.read(Path.of("dmmap-daggerheart"), category);
            assertDoesNotThrow(() -> CatalogFiles.validate(document.file(), category, document.bytes()), category);
        }
    }
}
