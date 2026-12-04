package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.EffectLifecycle;
import dmmt.online.automation.PassiveStatFold;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The host builds a DM effect as a typed v2 instance on existing primitives (shared fixture {@code dm-custom-effects.json}, whose
 * {@code definition} and {@code v2} fields it reads); its uses are effect state that its own rules spend, and the DM-only
 * protections cover the instance.
 */
class DmCustomEffectsV2Test {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Function<ObjectNode, PassiveStatFold> FOLDS = sheet -> CharacterSheetRules.lifecycleFold(sheet, 0, Set.of());
    private static final String FIXTURE_ID = "dm-fixture";

    private static JsonNode fixture() throws Exception {
        try (InputStream in = DmCustomEffectsV2Test.class.getResourceAsStream("/daggerheart/automation-v2/dm-custom-effects.json")) {
            return MAPPER.readTree(in);
        }
    }

    private static ObjectNode sheet() throws Exception {
        return (ObjectNode) MAPPER.readTree(("{'name':'Ash','level':1,'proficiency':{'on':1},'traits':[],'hp':{'on':0,'slots':6,'total':12},"
                + "'stress':{'on':0,'slots':6,'total':12},'armorTrack':{'on':0,'slots':0},'hope':{'on':2,'slots':6},'features':[],'heritage':[],"
                + "'loadout':[],'vault':[],'activeWeapons':[],'carriedWeapons':[],'inventory':[],'resources':{},'effects':[]}").replace('\'', '"'));
    }

    private static ObjectNode fixtureCase(String name) throws Exception {
        for (JsonNode entry : fixture().path("cases")) if (name.equals(entry.path("definition").path("name").asText())) return (ObjectNode) entry;
        throw new IllegalArgumentException(name);
    }

    @Test
    void theHostBuildsTheInstancesOfTheSharedFixture() throws Exception {
        for (JsonNode entry : fixture().path("cases")) {
            String label = entry.path("name").asText();
            if (entry.path("v2").isNull()) {
                // Damage modifiers that differ only in their damage tag are refused visibly.
                assertThrows(IllegalArgumentException.class, () -> DmCustomEffects.create(entry.path("definition"), FIXTURE_ID), label);
            } else {
                ObjectNode created = DmCustomEffects.create(entry.path("definition"), FIXTURE_ID);
                assertEquals(entry.path("v2"), created, label);
                assertTrue(DmCustomEffects.isV2(created), label);
                // Each built v2 instance is valid v2 automation (read through the P4 accessor, as the stat fold does).
                var automation = dmmt.online.automation.SourceAutomation.of(created.path("automation"));
                assertTrue(!automation.isV2() || automation.validate("classes", created.path("name").asText()).valid(), label);
            }
        }
    }

    @Test
    void usesAreReadFromTheUseState() throws Exception {
        ObjectNode sheet = sheet();
        ObjectNode v2 = (ObjectNode) fixtureCase("Blessing").path("v2").deepCopy();
        assertEquals(2, DmCustomEffects.usesRemaining(sheet, v2), "the declared initial uses until one is spent");
        assertEquals(2, DmCustomEffects.usesMax(v2));
        sheet.putObject("automationState").put("version", 1).putObject("sources").putObject("effect:" + FIXTURE_ID)
                .putObject("state").put(DmCustomEffects.USES_STATE, 1);
        assertEquals(1, DmCustomEffects.usesRemaining(sheet, v2));
        assertNull(DmCustomEffects.usesRemaining(sheet, (ObjectNode) fixtureCase("Fortified").path("v2")));
        assertNull(DmCustomEffects.usesMax(fixtureCase("Fortified").path("v2")));
    }

    private static ObjectNode spendUse(ObjectNode sheet, int before) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "hero").put("rule", "option-part-3").put("label", "Blessing");
        request.putObject("source").put("key", "effect:" + FIXTURE_ID).put("name", "Blessing");
        JsonNode saved = sheet.path("automationState").path("sources").path("effect:" + FIXTURE_ID);
        ObjectNode snapshot = request.putObject("sources").putObject("effect:" + FIXTURE_ID).put("kind", "effect").put("name", "Blessing");
        if (saved.isObject()) snapshot.set("expected", saved.deepCopy());
        else snapshot.putNull("expected");
        request.putArray("operations").addObject().put("type", "setState").put("source", "effect:" + FIXTURE_ID)
                .put("state", DmCustomEffects.USES_STATE).put("value", before - 1);
        return request;
    }

    /** A saved player sheet that changes or drops a DM effect is refused (DmEffectProtection), except at its rest expiry. */
    @Test
    void protectionAndRestExpiryCoverV2Instances() throws Exception {
        ObjectNode before = sheet();
        ((ArrayNode) before.path("effects")).add(fixtureCase("Fortified").path("v2").deepCopy());
        ObjectNode edited = before.deepCopy();
        ((ObjectNode) edited.path("effects").get(0).path("automation").path("rules").get(0).path("steps").get(0)).put("amount", 5);
        assertThrows(IllegalArgumentException.class, () -> DmEffectProtection.validate(before, edited, null));
        ObjectNode dropped = before.deepCopy();
        ((ArrayNode) dropped.path("effects")).removeAll();
        assertThrows(IllegalArgumentException.class, () -> DmEffectProtection.validate(before, dropped, null));
        assertDoesNotThrow(() -> DmEffectProtection.validate(before, dropped, "short"), "until: rest ends on a short rest");
    }

    /** Slot grants change the track capacity while the effect is held (reconcileCapacity). */
    @Test
    void slotGrantsReconcileCapacity() throws Exception {
        ObjectNode sheet = sheet();
        ((ArrayNode) sheet.path("effects")).add(fixtureCase("Blessing").path("v2").deepCopy());
        PassiveStatFold fold = FOLDS.apply(sheet);
        DmCustomEffects.reconcileCapacity(sheet, kind -> (int) fold.total(List.of(kind)));
        assertEquals(7, sheet.path("hp").path("slots").asInt());
        assertEquals(1, sheet.path("capacityApplied").path("hp").asInt());
        ((ArrayNode) sheet.path("effects")).removeAll();
        DmCustomEffects.reconcileCapacity(sheet, kind -> (int) FOLDS.apply(sheet).total(List.of(kind)));
        assertEquals(6, sheet.path("hp").path("slots").asInt());
        assertFalse(sheet.has("capacityApplied"));
    }

    /** A host-side lifecycle event never ends a v2 DM effect that has no end of its own; its uses only end through its state. */
    @Test
    void hostLifecycleEventsLeaveDmEffectsWithoutEndsAlone() throws Exception {
        ObjectNode sheet = sheet();
        ((ArrayNode) sheet.path("effects")).add(fixtureCase("Fleeting Blessing").path("v2").deepCopy());
        for (EffectLifecycle.Event event : EffectLifecycle.rollEvents(MAPPER.readTree("{\"source\":\"action,damage,attack\",\"total\":5,\"label\":\"x\"}")))
            EffectLifecycle.end(sheet, "hero", event, FOLDS);
        EffectLifecycle.settle(sheet, "hero", FOLDS);
        assertEquals(1, sheet.path("effects").size());
    }
}
