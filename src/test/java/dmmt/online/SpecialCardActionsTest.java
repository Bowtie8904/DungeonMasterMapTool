package dmmt.online;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SpecialCardActionsTest {
    private final ObjectMapper mapper = new ObjectMapper();

    /** A testing character's used Vitality (the card stays in its fixed loadout): a save that drops the benefits keeps them. */
    @Test
    void testingVitalityBenefitsCannotBeErasedBySaves() throws Exception {
        ObjectNode sheet = (ObjectNode) mapper.readTree("""
                {"loadout":[{"name":"Vitality"}],"hp":{"slots":7,"total":7},"stress":{"slots":7,"total":7},
                 "vitalityBenefits":["hp","stress"]}
                """);
        SpecialCardActions.migrateVitality(sheet);
        var incoming = sheet.deepCopy();
        incoming.remove("vitalityBenefits");
        SpecialCardActions.preserveSave(incoming, sheet, true);
        assertEquals(sheet.path("vitalityBenefits"), incoming.path("vitalityBenefits"));
    }

    @Test
    void vitalityPermanentChoicesCannotBeChangedBySheetSaves() throws Exception {
        ObjectNode previous = (ObjectNode) mapper.readTree("""
                {"vitalityBenefits":["hp","thresholds"],"loadout":[],"vault":[{"name":"Vitality","text":"Original"}]}
                """);
        ObjectNode incoming = (ObjectNode) mapper.readTree("""
                {"vitalityBenefits":[],"loadout":[],"vault":[{"name":"Vitality","text":"Original"}]}
                """);
        SpecialCardActions.migrateVitality(previous);
        incoming.set("effects", previous.path("effects").deepCopy());
        SpecialCardActions.preserveSave(incoming, previous, false);
        assertEquals(previous.path("vitalityBenefits"), incoming.path("vitalityBenefits"));
        incoming.putArray("vitalityBenefits").add("hp").add("stress");
        incoming.putArray("effects");
        SpecialCardActions.preserveSave(incoming, mapper.createObjectNode(), false);
        assertFalse(incoming.has("vitalityBenefits"), "Ordinary saves cannot grant permanent benefits.");
    }

    @Test
    void legacyVitalityMigratesWithoutRegrantingAndRemovalIsExplicitVersionedAndIrreversible() throws Exception {
        ObjectNode previous = (ObjectNode) mapper.readTree("""
                {"vitalityBenefits":["hp","thresholds"],"loadout":[],"vault":[{"name":"Vitality"}],
                 "hp":{"slots":7,"total":12,"on":7},"stress":{"slots":6,"total":12,"on":1}}
                """);
        SpecialCardActions.migrateVitality(previous);
        SpecialCardActions.migrateVitality(previous);
        assertEquals(7, previous.path("hp").path("slots").asInt());
        assertEquals(1, previous.path("effects").size());
        assertEquals("buff", previous.path("effects").get(0).path("kind").asText());
        // The permanent effect instance (its +2 thresholds a passive modify), as the browser's migrateVitality writes it.
        assertEquals("permanent", previous.path("effects").get(0).path("until").asText());
        assertEquals(2, previous.path("effects").get(0).path("automation").path("rules").get(0).path("steps").get(0).path("value").asInt());
        var stale = previous.deepCopy();
        var incoming = previous.deepCopy();
        incoming.putArray("effects");
        incoming.withObject("/hp").put("slots", 6);
        incoming.put("vitalityEffectRemoved", true);
        assertThrows(IllegalArgumentException.class, () -> SpecialCardActions.preserveSave(incoming, previous, false, true));
        incoming.putObject("vitalityRemoval").put("editMode", true).put("effectId", "vitality-permanent");
        var unversioned = incoming.deepCopy();
        assertThrows(IllegalArgumentException.class, () -> SpecialCardActions.preserveSave(unversioned, previous, false, false));
        var noEdit = incoming.deepCopy();
        noEdit.withObject("/vitalityRemoval").put("editMode", false);
        assertThrows(IllegalArgumentException.class, () -> SpecialCardActions.preserveSave(noEdit, previous, false, true));
        SpecialCardActions.preserveSave(incoming, previous, false, true);
        assertTrue(incoming.path("vitalityEffectRemoved").asBoolean());
        assertEquals(6, incoming.path("hp").path("on").asInt());
        assertFalse(incoming.has("vitalityRemoval"));
        assertEquals(previous.path("vitalityBenefits"), incoming.path("vitalityBenefits"));
        assertThrows(IllegalArgumentException.class, () -> SpecialCardActions.preserveSave(stale, incoming, false, true));
        SpecialCardActions.migrateVitality(incoming);
        assertTrue(incoming.path("effects").isEmpty());
    }

    /**
     * The host records the browser's Vitality instance (vitality-migration.json, pinned by vitality.test.ts), and its
     * +2 thresholds apply on the host as in the browser.
     */
    @Test
    void migrateVitalityWritesTheBrowsersInstanceAndItsThresholdsApply() throws Exception {
        var cases = mapper.readTree(java.nio.file.Path.of("src/test/resources/daggerheart/automation-v2/vitality-migration.json").toFile());
        assertTrue(cases.size() > 0);
        for (var item : cases) {
            String name = item.path("name").asText();
            ObjectNode sheet = (ObjectNode) mapper.readTree("""
                    {"name":"Hero","level":1,"evasion":10,"proficiency":{"on":1},"traits":[],"loadout":[],"effects":[],
                     "activeArmor":{"name":"Leather","instanceId":"armor-1","score":3,"major":6,"severe":13}}""");
            sheet.setAll((ObjectNode) item.path("sheet").deepCopy());
            var before = CharacterSheetRules.browserRules(sheet, 0, java.util.Set.of());
            double major = before.majorThreshold(), severe = before.severeThreshold();
            SpecialCardActions.migrateVitality(sheet);
            assertEquals(mapper.createArrayNode().add(item.path("effect")), sheet.path("effects"), name);
            var after = CharacterSheetRules.browserRules(sheet, 0, java.util.Set.of());
            assertEquals(item.path("thresholds").asInt(), after.majorThreshold() - major, name);
            assertEquals(item.path("thresholds").asInt(), after.severeThreshold() - severe, name);
        }
    }

    /**
     * Vitality granted one HP and one Stress slot to a sheet with 6 HP slots and an HP total of 6, 7 or 12 (Stress 6 of 12): the
     * HP total grew only from 6, and its record says so. Removal takes back the slots and only the total actually added.
     */
    @Test
    void removingNewGrantReversesOnlyCapacityActuallyAdded() throws Exception {
        for (int total : new int[]{6, 7, 12}) {
            ObjectNode previous = (ObjectNode) mapper.readTree("""
                    {"hp":{"slots":7,"total":%d,"on":6},"stress":{"slots":7,"total":12,"on":0},"vitalityBenefits":["hp","stress"],
                     "effects":[{"id":"vitality-permanent","key":"Vitality","name":"Vitality","kind":"buff","until":"permanent",
                       "stacking":"stack","source":"Vitality","vitality":true,
                       "permanentGrants":[{"stat":"hp","slots":1,"total":%d},{"stat":"stress","slots":1,"total":0}]}]}
                    """.formatted(Math.max(7, total), total == 6 ? 1 : 0));
            var incoming = previous.deepCopy();
            incoming.putArray("effects");
            incoming.withObject("/hp").put("slots", 6).put("total", total);
            incoming.withObject("/stress").put("slots", 6);
            incoming.putObject("vitalityRemoval").put("editMode", true).put("effectId", "vitality-permanent");
            SpecialCardActions.preserveSave(incoming, previous, true, true);
            assertEquals(total, incoming.path("hp").path("total").asInt());
            assertEquals(6, incoming.path("stress").path("slots").asInt());
        }
    }
}
