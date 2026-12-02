package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SourceAutomation;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task R3 on the host: a character saved before R3 (r3-saved-sheet.json, written by web/src/daggerheart/r3-saved-sheets.test.ts)
 * holds v1 copies of sources the maintained catalogs now hold as v2. Hydrating it against the real rewritten catalogs
 * (HostCatalog snapshot refresh, then {@code preferCatalogCopies}) gives every such row the catalog's v2 copy, keeps the
 * saved v1 state the browser migrates (usage, resources, effects) untouched, and keeps the host's stat totals and the
 * browser-derived values unchanged.
 */
class R3SavedSheetsTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String[]> ROWS = List.of(new String[] {"features", "feat"}, new String[] {"heritage", "feat"},
            new String[] {"loadout", "card"}, new String[] {"activeArmor", "armor"}, new String[] {"inventory", "item"});

    private static JsonNode fixture() throws IOException {
        try (InputStream in = R3SavedSheetsTest.class.getResourceAsStream("/daggerheart/automation-v2/r3-saved-sheet.json")) {
            assertNotNull(in, "r3-saved-sheet.json is missing");
            return JSON.readTree(in);
        }
    }

    private static List<JsonNode> rows(JsonNode sheet, String field) {
        JsonNode value = sheet.path(field);
        if (value.isObject()) return List.of(value);
        List<JsonNode> out = new java.util.ArrayList<>();
        value.forEach(out::add);
        return out;
    }

    private static JsonNode hostOutcome(JsonNode sheet) {
        ObjectNode item = JSON.createObjectNode();
        item.set("sheet", sheet);
        item.put("fear", 0);
        return CharacterSheetRulesParityTest.outcome(item);
    }

    @Test
    void aSheetSavedBeforeRowsHadInstanceIdsGetsTheBrowsersIdsSoV2HostReadsWork() throws Exception {
        JsonNode fixture = fixture();
        ObjectNode sheet = (ObjectNode) fixture.get("sheet").deepCopy();
        // The browser assigned these IDs to the rows of an ID-less sheet (automation-state.ts assignInstanceIds).
        List<String> expected = new java.util.ArrayList<>();
        for (String[] row : ROWS) for (JsonNode entry : rows(sheet, row[0])) expected.add(entry.path("instanceId").asText());
        long nextExpected = sheet.path("nextInstanceId").asLong();
        for (String[] row : ROWS) for (JsonNode entry : rows(sheet, row[0])) ((ObjectNode) entry).remove("instanceId");
        sheet.remove("nextInstanceId");
        sheet.remove("automationState");

        HostCatalog.Snapshot snapshot = new HostCatalog().snapshot(Path.of("dmmap-daggerheart"));
        snapshot.refresh(sheet);
        OnlineSessionServer.preferCatalogCopies(sheet, (key, name) -> {
            try {
                return snapshot.automation(key, name, null);
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        });
        assertTrue(dmmt.online.automation.SavedAutomationState.hasUnassignedV2Row(sheet));
        dmmt.online.automation.SavedAutomationState.assignInstanceIds(sheet);
        List<String> actual = new java.util.ArrayList<>();
        for (String[] row : ROWS) for (JsonNode entry : rows(sheet, row[0])) actual.add(entry.path("instanceId").asText());
        assertEquals(expected, actual);
        assertEquals(nextExpected, sheet.path("nextInstanceId").asLong());
        assertFalse(dmmt.online.automation.SavedAutomationState.hasUnassignedV2Row(sheet));
        JsonNode browser = fixture.get("browser");
        assertEquals(browser.get("evasion").intValue(), hostOutcome(sheet).path("derived").path("evasion").intValue());
    }

    @Test
    void aCopycatCardBorrowingAV2CardGetsItsInstanceId() throws Exception {
        HostCatalog.Snapshot snapshot = new HostCatalog().snapshot(Path.of("dmmap-daggerheart"));
        JsonNode fullSurge = snapshot.automation("card:Full Surge", "Full Surge", null);
        assertTrue(SourceAutomation.of(fullSurge).isV2());
        ObjectNode sheet = (ObjectNode) JSON.readTree("""
                {"loadout":[{"name":"Copycat","automation":{"uses":{"max":1,"per":"rest"}},
                  "borrowedCard":{"card":{"name":"Full Surge","automation":%s}}}]}""".formatted(fullSurge));
        assertTrue(dmmt.online.automation.SavedAutomationState.hasUnassignedV2Row(sheet));
        OnlineSessionServer.assignMissingInstanceIds(sheet);
        assertEquals("card-1", sheet.path("loadout").get(0).path("instanceId").asText());
        assertFalse(dmmt.online.automation.SavedAutomationState.hasUnassignedV2Row(sheet));
        // A v1 Copycat borrowing a v1 card needs nothing.
        ObjectNode v1 = (ObjectNode) JSON.readTree("""
                {"loadout":[{"name":"Copycat","automation":{},"borrowedCard":{"card":{"name":"Old","automation":{"uses":{"max":1,"per":"rest"}}}}}]}""");
        assertFalse(dmmt.online.automation.SavedAutomationState.hasUnassignedV2Row(v1));
    }

    @Test
    void neverLinkedRowsFollowTheCatalogForSharedContentButKeepEquipmentOverrides() throws Exception {
        ObjectNode sheet = (ObjectNode) fixture().get("sheet").deepCopy();
        new HostCatalog().snapshot(Path.of("dmmap-daggerheart")).refresh(sheet);
        // Features, heritage and cards follow the compendium (as in the browser): the stored v1 copy is the old catalog copy.
        for (String field : List.of("features", "heritage", "loadout"))
            for (JsonNode entry : rows(sheet, field))
                assertTrue(SourceAutomation.of(entry.get("automation")).isV2(), entry.path("name").asText());
        // A never-linked equipment row whose copy differs is a GM override (R2/G3g rule) and stays v1, running as v1.
        for (String field : List.of("activeArmor", "inventory"))
            for (JsonNode entry : rows(sheet, field))
                assertFalse(SourceAutomation.of(entry.get("automation")).isV2(), entry.path("name").asText());
    }

    @Test
    void aPreR3SheetHydratesToTheV2CatalogCopiesWithItsStateAndTotals() throws Exception {
        JsonNode fixture = fixture();
        ObjectNode sheet = (ObjectNode) fixture.get("sheet").deepCopy();
        for (String[] row : ROWS)
            for (JsonNode entry : rows(sheet, row[0]))
                assertFalse(SourceAutomation.of(entry.get("automation")).isV2(), entry.path("name").asText() + " is saved as v1");
        // The pre-R3 host saved it: CatalogSheets linked every row to its (then v1) catalog entry.
        new HostCatalog().snapshot(V1Catalogs.directory()).refresh(sheet);
        for (String[] row : ROWS)
            for (JsonNode entry : rows(sheet, row[0])) assertTrue(entry.path("catalog").isObject(), entry.path("name").asText());
        JsonNode before = hostOutcome(sheet.deepCopy());

        HostCatalog.Snapshot snapshot = new HostCatalog().snapshot(Path.of("dmmap-daggerheart"));
        snapshot.refresh(sheet);
        OnlineSessionServer.preferCatalogCopies(sheet, (key, name) -> {
            try {
                return snapshot.automation(key, name, null);
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        });

        // Every row of a rewritten source now holds the catalog's v2 copy.
        int v2 = 0;
        for (String[] row : ROWS)
            for (JsonNode entry : rows(sheet, row[0])) {
                String name = entry.path("name").asText();
                JsonNode catalog = snapshot.automation(row[1] + ":" + name, name, null);
                assertNotNull(catalog, name);
                assertTrue(SourceAutomation.of(entry.get("automation")).isV2(), name + " hydrates to v2");
                assertEquals(catalog, entry.get("automation"), name);
                v2++;
            }
        assertEquals(7, v2);

        // The saved v1 state stays as it was; the browser seeds the v2 records from it (task B, r3-saved-sheets.test.ts).
        JsonNode saved = fixture.get("sheet");
        assertEquals(saved.get("usage"), sheet.get("usage"));
        assertEquals(saved.get("resources"), sheet.get("resources"));
        assertEquals(saved.get("effects"), sheet.get("effects"));
        assertEquals(saved.get("automationState"), sheet.get("automationState"));

        // Host stat totals are unchanged by the switch to v2 and match the browser's derived values.
        JsonNode after = hostOutcome(sheet);
        assertEquals(before, after);
        JsonNode browser = fixture.get("browser");
        for (String field : List.of("evasion", "armorScore", "majorThreshold", "severeThreshold"))
            assertEquals(browser.get(field).intValue(), after.path("derived").path(field).intValue(), field);
        assertEquals(browser.get("proficiency").intValue(), after.path("proficiency").intValue());
        List<String> traits = List.of("Agility", "Strength", "Knowledge");
        for (int i = 0; i < traits.size(); i++)
            assertEquals(browser.get("traits").get(i).intValue(), after.path("traits").path(traits.get(i)).intValue(), traits.get(i));
    }
}
