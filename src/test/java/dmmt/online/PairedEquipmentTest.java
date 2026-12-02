package dmmt.online;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PairedEquipmentTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private List<ObjectNode> files() throws Exception {
        return List.of((ObjectNode) MAPPER.readTree(Path.of("dmmap-daggerheart", "items.json").toFile()),
                (ObjectNode) MAPPER.readTree(Path.of("dmmap-daggerheart", "weapons.json").toFile()));
    }

    private ObjectNode hero(int count) throws Exception {
        ObjectNode sheet = (ObjectNode) MAPPER.readTree("""
                {"inventory":[{"name":"Torch","type":"gear","qty":0}],"activeWeapons":[],"carriedWeapons":[]}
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
        assertEquals("1d4", weapon.path("damage").asText());
        assertEquals("Presence", weapon.path("trait").asText());
        assertEquals("Secondary", weapon.path("slot").asText());
        assertEquals("phys", weapon.path("damageType").asText());
        assertEquals("torch", weapon.path("automation").path("tokenLight").asText());
    }

    @Test
    void theV1LightBackfillNeverWritesIntoAV2WeaponRow() throws Exception {
        ObjectNode sheet = (ObjectNode) MAPPER.readTree("""
                {"inventory":[{"name":"Torch","type":"gear","qty":1}],"activeWeapons":[],
                 "carriedWeapons":[{"name":"Torch","automation":{"rules":[{"id":"x","trigger":{"type":"passive"},
                   "steps":[{"type":"tokenLight","preset":"torch"}]}]}}]}
                """);
        CatalogSheets.refresh(sheet, files());
        var automation = sheet.path("carriedWeapons").get(0).path("automation");
        if (automation.has("rules")) {
            assertFalse(automation.has("tokenLight"));
            assertFalse(automation.has("tokenLightSettings"));
        }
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
        ObjectNode sheet = hero(0).put("className", "Warrior");
        sheet.putArray("traits");
        for (String category : List.of("items", "weapons")) {
            ObjectNode before = sheet.deepCopy();
            var file = files().stream().filter(candidate -> category.equals(candidate.path("category").asText())).findFirst().orElseThrow();
            CompendiumEntries.add(sheet, category, CompendiumEntries.entry(file, "torch"));
            CatalogSheets.refresh(sheet, files(), before);
        }
        assertEquals(2, sheet.path("inventory").get(0).path("qty").asInt());
        assertEquals(2, sheet.path("carriedWeapons").size());
    }
}
