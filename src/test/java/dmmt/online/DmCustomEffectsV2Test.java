package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.EffectLifecycle;
import dmmt.online.automation.PassiveStatFold;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Task K6 ({@code dm-custom-effect}): the host builds a DM effect as a typed v2 instance on existing primitives, the same JSON the
 * browser's converter builds from the v1 instance (shared fixture {@code dm-custom-effects.json}); its uses are effect state that
 * its own rules spend and the effect lifecycle ends at 0, while the DM-only protections stay those of v1.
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

    /** The instance with its random ID (also named in its option group) replaced by the fixture's. */
    private static JsonNode normalized(ObjectNode effect) throws Exception {
        return MAPPER.readTree(effect.toString().replace(effect.path("id").asText(), FIXTURE_ID));
    }

    private static ObjectNode sheet() throws Exception {
        return (ObjectNode) MAPPER.readTree(("{'name':'Ash','level':1,'proficiency':{'on':1},'traits':[],'hp':{'on':0,'slots':6,'total':12},"
                + "'stress':{'on':0,'slots':6,'total':12},'armorTrack':{'on':0,'slots':0},'hope':{'on':2,'slots':6},'features':[],'heritage':[],"
                + "'loadout':[],'vault':[],'activeWeapons':[],'carriedWeapons':[],'inventory':[],'resources':{},'effects':[]}").replace('\'', '"'));
    }

    private static ObjectNode fixtureCase(String name) throws Exception {
        for (JsonNode entry : fixture().path("cases")) if (name.equals(entry.path("v1").path("name").asText())) return (ObjectNode) entry;
        throw new IllegalArgumentException(name);
    }

    @Test
    void theHostBuildsTheV1AndV2InstancesOfTheSharedFixture() throws Exception {
        for (JsonNode entry : fixture().path("cases")) {
            String label = entry.path("name").asText();
            ObjectNode v1 = DmCustomEffects.createV1(entry.path("definition"));
            assertEquals(entry.path("v1"), normalized(v1), label);
            ObjectNode created = DmCustomEffects.create(entry.path("definition"));
            if (entry.path("v2").isNull()) {
                assertEquals(entry.path("v2Blocker").asText(), DmCustomEffects.v2Blocker(v1), label);
                assertEquals(entry.path("v1"), normalized(created), label + ": stays a v1 instance");
                assertThrows(IllegalArgumentException.class, () -> DmCustomEffects.toV2(v1));
            } else {
                assertNull(DmCustomEffects.v2Blocker(v1), label);
                assertEquals(entry.path("v2"), normalized(created), label);
                assertEquals(entry.path("v2"), DmCustomEffects.toV2((ObjectNode) entry.path("v1")), label + ": from the stored v1 instance");
                assertTrue(DmCustomEffects.isV2(created), label);
                // Each built v2 instance is valid v2 automation (read through the P4 accessor, as the stat fold does).
                var automation = dmmt.online.automation.SourceAutomation.of(created.path("automation"));
                assertTrue(!automation.isV2() || automation.validate("classes", created.path("name").asText()).valid(), label);
            }
        }
    }

    /** The shared roll-matching table is v1's host rule (the browser test runs the v2 dm-use-on-roll rule on the same table). */
    @Test
    void theRollMatchingTableIsTheHostsV1Rule() throws Exception {
        JsonNode table = fixture().path("rollMatching");
        assertTrue(table.size() > 10);
        for (JsonNode row : table) {
            ObjectNode sheet = MAPPER.createObjectNode();
            sheet.putArray("effects").addObject().put("id", FIXTURE_ID).put("dmManaged", true).put("dmUsesRemaining", 1)
                    .put("dmConsumeOnRoll", row.path("consumeOn").asText());
            List<String> tags = new java.util.ArrayList<>();
            row.path("tags").forEach(tag -> tags.add(tag.asText()));
            assertEquals(row.path("spends").asBoolean(),
                    DmCustomEffects.matchingRolls(sheet, tags, row.path("duality").asBoolean()).contains(FIXTURE_ID), row.toString());
        }
    }

    @Test
    void usesAreReadFromV1FieldsOrTheV2UseState() throws Exception {
        ObjectNode sheet = sheet();
        ObjectNode v1 = (ObjectNode) fixtureCase("Blessing").path("v1").deepCopy();
        ObjectNode v2 = (ObjectNode) fixtureCase("Blessing").path("v2").deepCopy();
        assertEquals(2, DmCustomEffects.usesRemaining(sheet, v1));
        assertEquals(2, DmCustomEffects.usesMax(v1));
        assertEquals(2, DmCustomEffects.usesRemaining(sheet, v2), "the declared initial uses until one is spent");
        assertEquals(2, DmCustomEffects.usesMax(v2));
        sheet.putObject("automationState").put("version", 1).putObject("sources").putObject("effect:" + FIXTURE_ID)
                .putObject("state").put(DmCustomEffects.USES_STATE, 1);
        assertEquals(1, DmCustomEffects.usesRemaining(sheet, v2));
        assertNull(DmCustomEffects.usesRemaining(sheet, (ObjectNode) fixtureCase("Fortified").path("v2")));
        assertNull(DmCustomEffects.usesMax(fixtureCase("Fortified").path("v1")));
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

    /**
     * v1's host spent a use of the selected option and removed the effect with its last use ({@code DmCustomEffects.consume}). v2:
     * the option's batch writes the use state (the protected instance itself is unchanged, so DmEffectProtection accepts it), and
     * the host's effect lifecycle ends the effect once no use is left; a player batch still cannot remove it.
     */
    @Test
    void spendingTheLastUseEndsTheEffectOnTheHostLikeV1() throws Exception {
        ObjectNode v1Sheet = sheet();
        ((ArrayNode) v1Sheet.path("effects")).add(fixtureCase("Blessing").path("v1").deepCopy());
        ObjectNode v2Sheet = sheet();
        ((ArrayNode) v2Sheet.path("effects")).add(fixtureCase("Blessing").path("v2").deepCopy());
        Map<String, ObjectNode> sheets = new LinkedHashMap<>();
        sheets.put("hero", v2Sheet);
        for (int before = 2; before >= 1; before--) {
            DmCustomEffects.consume(v1Sheet, Set.of(FIXTURE_ID));
            AutomationBatch.apply(spendUse(v2Sheet, before), "hero", sheets, 0);
            EffectLifecycle.Result settled = EffectLifecycle.settle(v2Sheet, "hero", FOLDS);
            assertTrue(settled.problems().isEmpty(), settled.problems().toString());
            assertEquals(v1Sheet.path("effects").size(), v2Sheet.path("effects").size(), "uses left: " + (before - 1));
            if (before == 2) assertEquals(1, DmCustomEffects.usesRemaining(v2Sheet, v2Sheet.path("effects").get(0)));
        }
        assertTrue(v2Sheet.path("effects").isEmpty());

        ObjectNode kept = sheet();
        ((ArrayNode) kept.path("effects")).add(fixtureCase("Blessing").path("v2").deepCopy());
        ObjectNode remove = spendUse(kept, 2);
        remove.putArray("operations").addObject().put("type", "removeEffect").put("holder", "hero").put("id", FIXTURE_ID)
                .put("key", "Blessing").put("reason", "removed");
        Map<String, ObjectNode> keptSheets = new LinkedHashMap<>();
        keptSheets.put("hero", kept);
        assertEquals(403, assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(remove, "hero", keptSheets, 0)).status());
        ObjectNode changed = spendUse(kept, 2);
        ObjectNode apply = changed.putArray("operations").addObject().put("type", "applyEffect").put("holder", "hero").put("id", "own")
                .put("source", "effect:" + FIXTURE_ID);
        apply.putObject("effect").put("key", "Blessing").put("name", "Blessing").put("kind", "buff").put("duration", "manual").put("stacking", "replaceKey");
        apply.putObject("params");
        assertEquals(403, assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(changed, "hero", keptSheets, 0)).status(),
                "a rule cannot replace the protected effect");
    }

    /** A saved player sheet that changes or drops a v2 DM effect is refused as for v1 (DmEffectProtection), except at its rest expiry. */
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

    /** v1's hpSlots/stressSlots modifiers and v2 slot grants change the track capacity alike (reconcileCapacity). */
    @Test
    void slotGrantsReconcileCapacityLikeV1Modifiers() throws Exception {
        for (String version : List.of("v1", "v2")) {
            ObjectNode sheet = sheet();
            ((ArrayNode) sheet.path("effects")).add(fixtureCase("Blessing").path(version).deepCopy());
            PassiveStatFold fold = FOLDS.apply(sheet);
            DmCustomEffects.reconcileCapacity(sheet, kind -> (int) fold.total(List.of(kind)));
            assertEquals(7, sheet.path("hp").path("slots").asInt(), version);
            assertEquals(1, sheet.path("capacityApplied").path("hp").asInt(), version);
            ((ArrayNode) sheet.path("effects")).removeAll();
            DmCustomEffects.reconcileCapacity(sheet, kind -> (int) FOLDS.apply(sheet).total(List.of(kind)));
            assertEquals(6, sheet.path("hp").path("slots").asInt(), version);
            assertFalse(sheet.has("capacityApplied"), version);
        }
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
