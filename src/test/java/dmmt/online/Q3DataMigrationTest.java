package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SourceAutomation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task Q3 on the host: the one-time data migration (web/src/automation-v2/data-migration.ts) rewrites saved characters with
 * the browser's converter and verifies them with the browser engine. This checks the same characters on the host
 * (q3-data-migration.json, written by data-migration.test.ts): hydrated as the host hydrates a saved sheet, against the
 * maintained catalogs plus the DM's converted Customize copy, each migrated character has the same host totals as it had
 * stored, and the same as the browser computed; the host keeps every converted effect instance as the migration wrote it.
 */
class Q3DataMigrationTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static JsonNode fixture() throws IOException {
        try (InputStream in = Q3DataMigrationTest.class.getResourceAsStream("/daggerheart/automation-v2/q3-data-migration.json")) {
            assertNotNull(in, "q3-data-migration.json is missing");
            return JSON.readTree(in);
        }
    }

    /** The maintained catalogs with the DM's converted Customize copy appended to weapons.json, as the migrated data folder holds them. */
    private static HostCatalog.Snapshot catalogs(Path folder, JsonNode copy) throws IOException {
        try (Stream<Path> files = Files.list(Path.of("dmmap-daggerheart"))) {
            for (Path file : (Iterable<Path>) files::iterator) {
                if (!file.getFileName().toString().endsWith(".json")) continue;
                ObjectNode catalog = (ObjectNode) JSON.readTree(file.toFile());
                if ("weapons".equals(catalog.path("category").asText())) catalog.withArray("entries").add(copy.deepCopy());
                Files.writeString(folder.resolve(file.getFileName()), JSON.writeValueAsString(catalog));
            }
        }
        return new HostCatalog().snapshot(folder);
    }

    /** A saved sheet as the host hydrates it (OnlineSessionServer.refreshCatalogSheet). */
    private static ObjectNode hydrate(JsonNode saved, HostCatalog.Snapshot snapshot) throws IOException {
        ObjectNode sheet = (ObjectNode) saved.deepCopy();
        DmCustomEffects.migrateStored(sheet);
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

    private static JsonNode hostOutcome(JsonNode sheet) {
        ObjectNode item = JSON.createObjectNode();
        item.set("sheet", sheet);
        item.put("fear", 0);
        return CharacterSheetRulesParityTest.outcome(item);
    }

    @Test
    void migratedCharactersKeepTheirHostTotalsAndMatchTheBrowser(@TempDir Path folder) throws Exception {
        JsonNode fixture = fixture();
        HostCatalog.Snapshot snapshot = catalogs(folder, fixture.get("weaponCopy"));
        assertTrue(SourceAutomation.of(fixture.get("weaponCopy").get("automation")).isV2());
        int characters = 0;
        for (JsonNode character : fixture.get("characters")) {
            String name = character.get("name").asText();
            JsonNode before = hostOutcome(hydrate(character.get("stored"), snapshot));
            JsonNode after = hostOutcome(hydrate(character.get("migrated"), snapshot));
            assertEquals(before, after, name + ": host totals before and after the migration");
            assertEquals(0, after.path("problems").size(), name + ": " + after.path("problems"));
            JsonNode browser = character.get("browser");
            for (String field : List.of("evasion", "armorScore", "majorThreshold", "severeThreshold"))
                assertEquals(browser.get(field).intValue(), after.path("derived").path(field).intValue(), name + " " + field);
            assertEquals(browser.get("proficiency").intValue(), after.path("proficiency").intValue(), name + " proficiency");
            assertEquals(browser.get("loadoutMax").intValue(), after.path("loadoutMax").intValue(), name + " loadoutMax");
            for (var trait : (Iterable<java.util.Map.Entry<String, JsonNode>>) after.path("traits")::fields)
                assertEquals(browser.get("trait." + trait.getKey()).intValue(), trait.getValue().intValue(), name + " " + trait.getKey());
            characters++;
        }
        assertEquals(3, characters);
    }

    @Test
    void theHostKeepsEveryConvertedEffectInstance(@TempDir Path folder) throws Exception {
        JsonNode fixture = fixture();
        HostCatalog.Snapshot snapshot = catalogs(folder, fixture.get("weaponCopy"));
        int converted = 0;
        for (JsonNode character : fixture.get("characters")) {
            JsonNode migrated = character.get("migrated");
            ObjectNode sheet = hydrate(migrated, snapshot);
            assertEquals(migrated.get("effects"), sheet.get("effects"), character.get("name").asText() + ": effects as migrated");
            for (JsonNode effect : sheet.get("effects")) {
                if (!effect.has("key")) continue;
                converted++;
                if (effect.has("automation"))
                    assertTrue(SourceAutomation.of(effect.get("automation")).isV2(), effect.toString());
            }
        }
        // Aria: Manual override, Vitality, DM effect; Bram: the buff Aria's card gave him; Cora: an applied effect and a token condition.
        assertEquals(6, converted);
        JsonNode aria = fixture.get("characters").get(0).get("migrated");
        assertEquals("Aria", fixture.get("characters").get(0).get("name").asText());
        JsonNode manual = null;
        for (JsonNode effect : aria.get("effects")) if ("manual:armor-slots".equals(effect.path("source").asText())) manual = effect;
        assertNotNull(manual);
        assertFalse(manual.has("modifiers"), "a converted Manual override has no v1 modifiers");
        assertEquals(1, manual.path("manualChanges").path("evasion").intValue());
    }
    /**
     * Task Z3: a Seraph with held v1 Prayer Dice: the host keeps the migrated v2 die effects as migrated, each a valid v2 source with its
     * saved bindings, and the migration leaves the host totals unchanged.
     */
    @Test
    void theHostKeepsMigratedPrayerDiceAsValidV2Dice(@TempDir Path folder) throws Exception {
        JsonNode fixture = fixture();
        HostCatalog.Snapshot snapshot = catalogs(folder, fixture.get("weaponCopy"));
        JsonNode seraph = fixture.get("seraph");
        ObjectNode sheet = hydrate(seraph.get("migrated"), snapshot);
        assertEquals(seraph.get("migrated").get("effects"), sheet.get("effects"));
        assertEquals(hostOutcome(hydrate(seraph.get("stored"), snapshot)), hostOutcome(sheet));
        int dice = 0;
        for (JsonNode effect : sheet.get("effects")) {
            assertEquals("Prayer Dice", effect.path("key").asText(), effect.toString());
            assertTrue(SourceAutomation.of(effect.get("automation")).validate("classes", effect.path("name").asText(),
                    SourceAutomation.paramTypes(effect)).valid(), effect.toString());
            dice++;
        }
        assertEquals(2, dice);
    }
}
