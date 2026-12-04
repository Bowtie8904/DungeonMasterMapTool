package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * An item and a weapon linked by {@code pairedWeapon} / {@code pairedItem}: every owned unit of the item has one weapon row. The
 * test catalogs' "Test Linked Lantern" item and weapon are such a pair, the weapon with a tokenLight rule.
 */
class PairedEquipmentTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String ID = "test-linked-lantern";

    /** The test items and weapons catalogs. */
    private List<ObjectNode> files() throws Exception {
        return List.of(TestCatalogs.read("items"), TestCatalogs.read("weapons"));
    }

    /** The linked weapon entry of the weapons file of {@code files}. */
    private static ObjectNode torch(List<ObjectNode> files) {
        for (JsonNode entry : files.get(1).path("entries"))
            if (ID.equals(entry.path("id").asText())) return (ObjectNode) entry;
        throw new AssertionError("Missing linked weapon " + ID);
    }

    private ObjectNode hero(int count) throws Exception {
        ObjectNode sheet = (ObjectNode) MAPPER.readTree("""
                {"inventory":[{"name":"Test Linked Lantern","type":"gear","qty":0}],"activeWeapons":[],"carriedWeapons":[]}
                """);
        ((ObjectNode) sheet.path("inventory").get(0)).put("qty", count);
        CatalogSheets.refresh(sheet, files());
        return sheet;
    }

    @Test
    void legacyLoadsRepairEveryUnitAndRemainIdempotent() throws Exception {
        ObjectNode sheet = hero(3);
        CatalogSheets.refresh(sheet, files());
        CatalogSheets.refresh(sheet, files());
        assertEquals(3, sheet.path("carriedWeapons").size());
        assertEquals(3, sheet.path("inventory").get(0).path("qty").asInt());
        var weapon = sheet.path("carriedWeapons").get(0);
        // The row takes the linked weapon entry's statistics.
        JsonNode stats = torch(files()).path("weapon");
        assertEquals(stats.path("damage").path("dice").asText(), weapon.path("damage").asText());
        assertEquals(stats.path("trait").asText(), weapon.path("trait").asText());
        assertEquals("Secondary", weapon.path("slot").asText());
        assertEquals("phys", weapon.path("damageType").asText());
        assertEquals(torch(files()).path("automation"), weapon.path("automation"));
    }

    /** A catalog weapon still holding the leftover version-1 light keys never writes them into a weapon row with rules. */
    @Test
    void aLegacyCatalogLightNeverWritesIntoAnAutomatedWeaponRow() throws Exception {
        List<ObjectNode> files = files();
        torch(files).set("automation", MAPPER.readTree("{\"tokenLight\":\"torch\",\"tokenLightSettings\":{\"rangeTiles\":6}}"));
        ObjectNode sheet = (ObjectNode) MAPPER.readTree("""
                {"inventory":[{"name":"Test Linked Lantern","type":"gear","qty":1}],"activeWeapons":[],
                 "carriedWeapons":[{"name":"Test Linked Lantern","automation":{"rules":[{"id":"x","trigger":{"type":"passive"},
                   "steps":[{"type":"tokenLight","preset":"torch"}]}]}}]}
                """);
        CatalogSheets.refresh(sheet, files);
        var automation = sheet.path("carriedWeapons").get(0).path("automation");
        if (automation.has("rules")) {
            assertFalse(automation.has("tokenLight"));
            assertFalse(automation.has("tokenLightSettings"));
        }
    }

    /** The files with the linked weapon holding the torch automation of the fixture shared with paired-equipment.test.ts. */
    private List<ObjectNode> sharedTorchFiles() throws Exception {
        List<ObjectNode> files = files();
        JsonNode automation = MAPPER.readTree(Path.of("src", "test", "resources", "daggerheart", "automation-v2", "paired-torch-v2.json").toFile())
                .path("automation");
        torch(files).set("automation", automation.deepCopy());
        return files;
    }

    @Test
    void aCatalogWeaponCarriesItsAutomationAndNeverTheLegacyLightKeys() throws Exception {
        List<ObjectNode> files = sharedTorchFiles();
        JsonNode expected = torch(files).path("automation");
        ObjectNode sheet = (ObjectNode) MAPPER.readTree("""
                {"inventory":[{"name":"Test Linked Lantern","type":"gear","qty":3}],"activeWeapons":[],"carriedWeapons":[]}
                """);
        CatalogSheets.refresh(sheet, files);
        CatalogSheets.refresh(sheet, files);
        assertEquals(3, sheet.path("carriedWeapons").size());
        for (JsonNode weapon : sheet.path("carriedWeapons")) {
            assertEquals(expected, weapon.path("automation"));
            assertFalse(weapon.path("automation").has("tokenLight"));
        }
    }

    @Test
    void legacyLightRowsHoldingOnlyTheCatalogLightAreRepairedAndExplicitOverridesStay() throws Exception {
        List<ObjectNode> files = sharedTorchFiles();
        JsonNode expected = torch(files).path("automation");
        ObjectNode sheet = (ObjectNode) MAPPER.readTree("""
                {"inventory":[{"name":"Test Linked Lantern","type":"gear","qty":4}],
                 "activeWeapons":[{"name":"Test Linked Lantern"},{"name":"Test Linked Lantern","automation":{"tokenLight":"torch","tokenLightSettings":
                    {"rangeTiles":6,"color":"#FFB35C","brightness":1,"flicker":0.22,"flickerSpeed":1.4,"castsShadows":true,"revealMode":"WHILE_LIT"}}}],
                 "carriedWeapons":[{"name":"Test Linked Lantern","automation":{"tokenLight":"torch","tokenLightSettings":{"rangeTiles":12}}},
                                   {"name":"Test Linked Lantern","automation":{"tokenLight":"torch","notes":"kept"}}]}
                """);
        CatalogSheets.refresh(sheet, files);
        assertEquals(expected, sheet.path("activeWeapons").get(0).path("automation"));
        assertEquals(expected, sheet.path("activeWeapons").get(1).path("automation"));
        assertEquals(12, sheet.path("carriedWeapons").get(0).path("automation").path("tokenLightSettings").path("rangeTiles").asInt());
        assertFalse(sheet.path("carriedWeapons").get(0).path("automation").has("rules"));
        assertEquals("kept", sheet.path("carriedWeapons").get(1).path("automation").path("notes").asText());
        assertEquals(4, sheet.path("inventory").get(0).path("qty").asInt());
    }

    @Test
    void aRowWithRulesIsLeftUntouchedAndNonObjectAutomationIsReplaced() throws Exception {
        List<ObjectNode> files = sharedTorchFiles();
        JsonNode expected = torch(files).path("automation");
        String own = "{\"rules\":[{\"id\":\"mine\",\"trigger\":{\"type\":\"passive\"},\"steps\":[]}]}";
        ObjectNode sheet = (ObjectNode) MAPPER.readTree("""
                {"inventory":[{"name":"Test Linked Lantern","type":"gear","qty":3}],"activeWeapons":[],
                 "carriedWeapons":[{"name":"Test Linked Lantern","automation":%s},{"name":"Test Linked Lantern","automation":"x"},{"name":"Test Linked Lantern","automation":[1]}]}
                """.formatted(own));
        CatalogSheets.refresh(sheet, files);
        assertEquals(MAPPER.readTree(own), sheet.path("carriedWeapons").get(0).path("automation"));
        assertEquals(expected, sheet.path("carriedWeapons").get(1).path("automation"));
        assertEquals(expected, sheet.path("carriedWeapons").get(2).path("automation"));
    }

    @Test
    void aCatalogWeaponWithoutATokenLightStepKeepsLegacyLightRows() throws Exception {
        List<ObjectNode> files = sharedTorchFiles();
        torch(files).set("automation", MAPPER.readTree("{\"rules\":[{\"id\":\"other\",\"trigger\":{\"type\":\"passive\"},\"steps\":[]}]}"));
        JsonNode other = torch(files).path("automation");
        ObjectNode sheet = (ObjectNode) MAPPER.readTree("""
                {"inventory":[{"name":"Test Linked Lantern","type":"gear","qty":2}],"activeWeapons":[],
                 "carriedWeapons":[{"name":"Test Linked Lantern","automation":{"tokenLight":"torch"}},{"name":"Test Linked Lantern"}]}
                """);
        CatalogSheets.refresh(sheet, files);
        assertEquals("torch", sheet.path("carriedWeapons").get(0).path("automation").path("tokenLight").asText());
        assertFalse(sheet.path("carriedWeapons").get(0).path("automation").has("rules"));
        assertEquals(other, sheet.path("carriedWeapons").get(1).path("automation"));
    }

    @Test
    void deletingFromEitherSurfaceDoesNotResurrectInventory() throws Exception {
        ObjectNode sheet = hero(3), before = sheet.deepCopy();
        sheet.withArray("carriedWeapons").remove(0);
        CatalogSheets.refresh(sheet, files(), before);
        assertEquals(2, sheet.path("inventory").get(0).path("qty").asInt());
        before = sheet.deepCopy();
        sheet.withArray("inventory").removeAll();
        CatalogSheets.refresh(sheet, files(), before);
        CatalogSheets.refresh(sheet, files());
        assertTrue(sheet.path("carriedWeapons").isEmpty());
        assertTrue(sheet.path("inventory").isEmpty());
    }

    @Test
    void transferringWeaponsOrLootMovesTheOtherSurfaceExactlyOnce() throws Exception {
        for (String category : List.of("weapon", "item")) {
            ObjectNode source = hero(3), target = hero(0);
            ObjectNode beforeSource = source.deepCopy(), beforeTarget = target.deepCopy();
            var entry = "weapon".equals(category) ? source.path("carriedWeapons").get(0) : source.path("inventory").get(0);
            ChatCards.transfer(source, target, category, entry, 2);
            CatalogSheets.refresh(source, files(), beforeSource);
            CatalogSheets.refresh(target, files(), beforeTarget);
            assertEquals(1, source.path("inventory").get(0).path("qty").asInt());
            assertEquals(1, source.path("carriedWeapons").size());
            assertEquals(2, target.path("inventory").get(0).path("qty").asInt());
            assertEquals(2, target.path("carriedWeapons").size());
        }
    }

    @Test
    void zeroQuantityRemovesActiveLightWeaponButKeepsTheStepperRow() throws Exception {
        ObjectNode sheet = hero(1);
        sheet.withArray("activeWeapons").add(sheet.withArray("carriedWeapons").remove(0));
        ObjectNode before = sheet.deepCopy();
        ((ObjectNode) sheet.path("inventory").get(0)).put("qty", 0);
        CatalogSheets.refresh(sheet, files(), before);
        assertTrue(sheet.path("activeWeapons").isEmpty());
        assertEquals(0, sheet.path("inventory").get(0).path("qty").asInt());
    }

    @Test
    void hostCompendiumGrantsFromEitherCatalogAddOnePairedUnit() throws Exception {
        ObjectNode sheet = hero(0).put("className", "Test Class");
        sheet.putArray("traits");
        for (String category : List.of("items", "weapons")) {
            ObjectNode before = sheet.deepCopy();
            var file = files().stream().filter(candidate -> category.equals(candidate.path("category").asText())).findFirst().orElseThrow();
            CompendiumEntries.add(sheet, category, CompendiumEntries.entry(file, ID));
            CatalogSheets.refresh(sheet, files(), before);
        }
        assertEquals(2, sheet.path("inventory").get(0).path("qty").asInt());
        assertEquals(2, sheet.path("carriedWeapons").size());
    }
}
