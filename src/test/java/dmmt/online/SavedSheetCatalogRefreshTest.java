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
 * A character saved with v1 copies of sources (r3-saved-sheet.json, written by web/src/daggerheart/r3-saved-sheets.test.ts)
 * holds v1 copies of sources the maintained catalogs now hold as v2. Hydrating it against the real rewritten catalogs
 * (HostCatalog snapshot refresh, then {@code preferCatalogCopies}) gives every such row the catalog's v2 copy, keeps the
 * saved v1 state the browser migrates (usage, resources, effects) untouched, and keeps the host's stat totals and the
 * browser-derived values unchanged.
 */
class SavedSheetCatalogRefreshTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String[]> ROWS = List.of(new String[] {"features", "feat"}, new String[] {"heritage", "feat"},
            new String[] {"loadout", "card"}, new String[] {"activeArmor", "armor"}, new String[] {"inventory", "item"});

    private static JsonNode fixture() throws IOException {
        try (InputStream in = SavedSheetCatalogRefreshTest.class.getResourceAsStream("/daggerheart/automation-v2/r3-saved-sheet.json")) {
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
        // A never-linked equipment row whose copy differs is a GM override and stays v1, running as v1.
        for (String field : List.of("activeArmor", "inventory"))
            for (JsonNode entry : rows(sheet, field))
                assertFalse(SourceAutomation.of(entry.get("automation")).isV2(), entry.path("name").asText());
    }

}
