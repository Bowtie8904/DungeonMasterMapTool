package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SavedAutomationState;
import dmmt.online.automation.SourceAutomation;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A character saved with v1 copies of sources the catalogs now hold as v2 (rows named after test catalog entries, saved without
 * instance IDs). Hydrating it against the catalogs (HostCatalog snapshot refresh, then {@code preferCatalogCopies}) gives the
 * shared-content rows (features, heritage, cards) the catalog's v2 copy, keeps a never-linked equipment row whose copy differs as
 * the GM's override, and assigns the instance IDs the browser assigns to an ID-less sheet.
 */
class SavedSheetCatalogRefreshTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    /** The sheet fields of the rows and the instance-ID prefix the browser gives each (automation-state.ts assignInstanceIds). */
    private static final List<String[]> ROWS = List.of(new String[] {"features", "feat"}, new String[] {"heritage", "heritage"},
            new String[] {"loadout", "card"}, new String[] {"activeArmor", "armor"}, new String[] {"inventory", "item"});
    /** A v1 automation copy, as the rows were saved before their sources became v2. */
    private static final String V1 = "{\"uses\":{\"max\":1,\"per\":\"rest\"},\"modifiers\":[{\"stat\":\"evasion\",\"value\":2}]}";

    private static String name(String category, String id) {
        return TestCatalogs.entry(category, id).path("name").asText();
    }

    /** One v1 row per row field, named after a test entry with v2 automation, without instance IDs. */
    private static ObjectNode savedSheet() throws IOException {
        JsonNode feature = TestCatalogs.entry("classes", "test-class").path("features").get(0);
        JsonNode heritage = TestCatalogs.entry("ancestries", "test-other-ancestry").path("features").get(0);
        assertTrue(feature.has("automation") && heritage.has("automation"), "the test feature and heritage are automated");
        return (ObjectNode) JSON.readTree("""
                {"features":[{"source":"Class feature - Test Class","name":%s,"text":"Saved text.","automation":%s}],
                 "heritage":[{"source":"Ancestry - Test Other Ancestry (first)","name":%s,"text":"Saved text.","automation":%s}],
                 "loadout":[{"name":%s,"type":"Ability","level":1,"recall":1,"text":"Saved text.","automation":%s}],
                 "activeArmor":{"name":%s,"score":3,"major":5,"severe":11,"tier":1,"automation":%s},
                 "inventory":[{"name":%s,"note":"Saved note.","qty":1,"automation":%s}]}"""
                .formatted(JSON.writeValueAsString(feature.path("name").asText()), V1, JSON.writeValueAsString(heritage.path("name").asText()), V1,
                        JSON.writeValueAsString(name("domain-cards", "test-pool-card")), V1,
                        JSON.writeValueAsString(name("armor", "test-warded-armor")), V1,
                        JSON.writeValueAsString(name("items", "test-limited-item")), V1));
    }

    private static HostCatalog.Snapshot snapshot() throws IOException {
        return new HostCatalog().snapshot(TestCatalogs.ROOT);
    }

    private static List<JsonNode> rows(JsonNode sheet, String field) {
        JsonNode value = sheet.path(field);
        if (value.isObject()) return List.of(value);
        List<JsonNode> out = new java.util.ArrayList<>();
        value.forEach(out::add);
        return out;
    }

    @Test
    void aSheetSavedBeforeRowsHadInstanceIdsGetsTheBrowsersIdsSoHostReadsWork() throws Exception {
        ObjectNode sheet = savedSheet();
        HostCatalog.Snapshot snapshot = snapshot();
        snapshot.refresh(sheet);
        SheetStore.preferCatalogCopies(sheet, (key, name) -> {
            try {
                return snapshot.automation(key, name, null);
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        });
        assertTrue(SavedAutomationState.hasUnassignedV2Row(sheet));
        SavedAutomationState.assignInstanceIds(sheet);
        // The browser numbers the rows in field order, each with its field's prefix.
        List<String> expected = new java.util.ArrayList<>();
        List<String> actual = new java.util.ArrayList<>();
        int next = 1;
        for (String[] row : ROWS)
            for (JsonNode entry : rows(sheet, row[0])) {
                expected.add(row[1] + "-" + next++);
                actual.add(entry.path("instanceId").asText());
            }
        assertEquals(expected, actual);
        assertEquals(next, sheet.path("nextInstanceId").asLong());
        assertFalse(SavedAutomationState.hasUnassignedV2Row(sheet));
    }

    @Test
    void aCopycatCardBorrowingAnAutomatedCardGetsItsInstanceId() throws Exception {
        String borrowed = name("domain-cards", "test-pool-card");
        JsonNode automation = snapshot().automation("card:" + borrowed, borrowed, null);
        assertTrue(SourceAutomation.of(automation).isV2());
        ObjectNode sheet = (ObjectNode) JSON.readTree("""
                {"loadout":[{"name":"Copycat","automation":{"uses":{"max":1,"per":"rest"}},
                  "borrowedCard":{"card":{"name":%s,"automation":%s}}}]}""".formatted(JSON.writeValueAsString(borrowed), automation));
        assertTrue(SavedAutomationState.hasUnassignedV2Row(sheet));
        SheetStore.assignMissingInstanceIds(sheet);
        assertEquals("card-1", sheet.path("loadout").get(0).path("instanceId").asText());
        assertFalse(SavedAutomationState.hasUnassignedV2Row(sheet));
        // A v1 Copycat borrowing a v1 card needs nothing.
        ObjectNode v1 = (ObjectNode) JSON.readTree("""
                {"loadout":[{"name":"Copycat","automation":{},"borrowedCard":{"card":{"name":"Old","automation":{"uses":{"max":1,"per":"rest"}}}}}]}""");
        assertFalse(SavedAutomationState.hasUnassignedV2Row(v1));
    }

    @Test
    void neverLinkedRowsFollowTheCatalogForSharedContentButKeepEquipmentOverrides() throws Exception {
        ObjectNode sheet = savedSheet();
        snapshot().refresh(sheet);
        // Features, heritage and cards follow the compendium (as in the browser): the stored v1 copy is the old catalog copy.
        for (String field : List.of("features", "heritage", "loadout"))
            for (JsonNode entry : rows(sheet, field))
                assertTrue(SourceAutomation.of(entry.get("automation")).isV2(), entry.path("name").asText());
        // A never-linked equipment row whose copy differs is a GM override and stays v1, running as v1.
        for (String field : List.of("activeArmor", "inventory"))
            for (JsonNode entry : rows(sheet, field))
                assertEquals(JSON.readTree(V1), entry.get("automation"), entry.path("name").asText());
    }
}
