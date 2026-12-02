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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task Q1 on the host: the browser converts, on load, v1 automation stored on sheet rows that no catalog names, and saves the
 * converted copy (q1-stored-copies.json, written by web/src/daggerheart/stored-copies.test.ts). The host has no converter; this
 * checks that it then reads the same v2 copy the browser runs: hydration against the real catalogs keeps every converted row,
 * the action-scope lookup finds no catalog copy for any of them (so it reads the stored copy), and the host's totals for the
 * converted sheet equal those for the stored v1 sheet and the browser's derived values.
 */
class Q1StoredCopiesTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String[]> ROWS = List.of(new String[] {"features", "feat"}, new String[] {"heritage", "feat"},
            new String[] {"loadout", "card"}, new String[] {"activeArmor", "armor"}, new String[] {"inventory", "item"});

    private static JsonNode fixture() throws IOException {
        try (InputStream in = Q1StoredCopiesTest.class.getResourceAsStream("/daggerheart/automation-v2/q1-stored-copies.json")) {
            assertNotNull(in, "q1-stored-copies.json is missing");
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

    private static ObjectNode hydrate(ObjectNode sheet, HostCatalog.Snapshot snapshot) throws IOException {
        snapshot.refresh(sheet);
        OnlineSessionServer.preferCatalogCopies(sheet, (key, name) -> {
            try {
                return snapshot.automation(key, name, null);
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        });
        OnlineSessionServer.assignMissingInstanceIds(sheet);
        return sheet;
    }

    @Test
    void theHostKeepsAndReadsTheConvertedStoredCopies() throws Exception {
        JsonNode fixture = fixture();
        HostCatalog.Snapshot snapshot = new HostCatalog().snapshot(Path.of("dmmap-daggerheart"));
        JsonNode converted = fixture.get("converted");
        ObjectNode sheet = hydrate((ObjectNode) converted.deepCopy(), snapshot);
        int v2 = 0;
        for (String[] row : ROWS)
            for (JsonNode entry : rows(sheet, row[0])) {
                String name = entry.path("name").asText();
                assertNull(snapshot.automation(row[1] + ":" + name, name, null), name + " is named by no catalog");
                assertFalse(entry.has("catalog"), name + " stays unlinked");
                if (!entry.has("automation")) continue;
                assertTrue(SourceAutomation.of(entry.get("automation")).isV2(), name + " is stored as v2");
                v2++;
            }
        assertEquals(5, v2);
        for (String field : List.of("features", "heritage", "loadout", "activeArmor", "inventory"))
            assertEquals(converted.get(field), sheet.get(field), field + " is kept exactly as the browser converted it");
        // Grimoire spells are read by card and spell name: no catalog names them either.
        for (JsonNode card : sheet.path("loadout"))
            for (JsonNode spell : card.path("spells")) {
                String key = "card:" + card.path("name").asText() + "/" + spell.path("name").asText();
                assertNull(snapshot.automation(key, spell.path("name").asText(), null), key);
            }
    }

    @Test
    void theStoredV1SheetIsLeftAsSavedByTheHost() throws Exception {
        JsonNode fixture = fixture();
        HostCatalog.Snapshot snapshot = new HostCatalog().snapshot(Path.of("dmmap-daggerheart"));
        ObjectNode sheet = hydrate((ObjectNode) fixture.get("stored").deepCopy(), snapshot);
        for (String[] row : ROWS)
            for (JsonNode entry : rows(sheet, row[0]))
                if (entry.has("automation"))
                    assertFalse(SourceAutomation.of(entry.get("automation")).isV2(), entry.path("name").asText());
    }

    @Test
    void hostTotalsAreUnchangedByTheConversionAndMatchTheBrowser() throws Exception {
        JsonNode fixture = fixture();
        HostCatalog.Snapshot snapshot = new HostCatalog().snapshot(Path.of("dmmap-daggerheart"));
        JsonNode before = hostOutcome(hydrate((ObjectNode) fixture.get("stored").deepCopy(), snapshot));
        JsonNode after = hostOutcome(hydrate((ObjectNode) fixture.get("converted").deepCopy(), snapshot));
        assertEquals(before.path("derived"), after.path("derived"));
        assertEquals(before.path("proficiency"), after.path("proficiency"));
        assertEquals(before.path("traits"), after.path("traits"));
        JsonNode browser = fixture.get("browser");
        for (String field : List.of("evasion", "armorScore", "majorThreshold", "severeThreshold"))
            assertEquals(browser.get(field).intValue(), after.path("derived").path(field).intValue(), field);
        assertEquals(browser.get("proficiency").intValue(), after.path("proficiency").intValue());
        List<String> traits = List.of("Agility", "Strength", "Knowledge");
        for (int i = 0; i < traits.size(); i++)
            assertEquals(browser.get("traits").get(i).intValue(), after.path("traits").path(traits.get(i)).intValue(), traits.get(i));
    }
}
