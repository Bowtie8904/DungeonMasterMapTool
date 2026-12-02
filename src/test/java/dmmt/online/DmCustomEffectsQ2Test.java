package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Task Q2: saved v1 DM effect instances convert on the host ({@link DmCustomEffects#migrateStored}) exactly where the browser's
 * {@code convertV1DmEffect} would (shared fixture {@code q2-stored-dm-effects.json}), keep their ID and remaining uses, and every
 * other instance stays v1 unchanged. The migration is idempotent.
 */
class DmCustomEffectsQ2Test {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode fixture() throws Exception {
        try (InputStream in = DmCustomEffectsQ2Test.class.getResourceAsStream("/daggerheart/automation-v2/q2-stored-dm-effects.json")) {
            return MAPPER.readTree(in);
        }
    }

    private static ObjectNode sheetWith(JsonNode... effects) {
        ObjectNode sheet = MAPPER.createObjectNode().put("name", "Ash");
        ArrayNode list = sheet.putArray("effects");
        for (JsonNode effect : effects) list.add(effect.deepCopy());
        return sheet;
    }

    @Test
    void savedV1InstancesConvertWhereTheBrowserConverterDoesAndOtherwiseStayV1() throws Exception {
        for (JsonNode entry : fixture().path("cases")) {
            String label = entry.path("name").asText();
            JsonNode v1 = entry.path("v1");
            ObjectNode own = MAPPER.createObjectNode().put("id", "own").put("name", "Own effect").put("kind", "buff");
            ObjectNode sheet = sheetWith(v1, own);
            int converted = DmCustomEffects.migrateStored(sheet);
            if (entry.path("staysV1").asBoolean()) {
                assertNotNull(DmCustomEffects.storedV1Blocker(v1), label);
                assertEquals(0, converted, label);
                assertEquals(v1, sheet.path("effects").get(0), label + ": unchanged");
            } else {
                assertNull(DmCustomEffects.storedV1Blocker(v1), label);
                assertEquals(1, converted, label);
                assertEquals(entry.path("v2"), sheet.path("effects").get(0), label);
                assertTrue(DmCustomEffects.isV2(sheet.path("effects").get(0)), label);
                assertEquals(v1.path("dmUsesRemaining").isMissingNode() ? null : v1.path("dmUsesRemaining").asInt(),
                        DmCustomEffects.usesRemaining(sheet, sheet.path("effects").get(0)), label + ": remaining uses kept");
                var automation = dmmt.online.automation.SourceAutomation.of(sheet.path("effects").get(0).path("automation"));
                assertTrue(automation.validate("classes", v1.path("name").asText()).valid(), label);
            }
            assertEquals(own, sheet.path("effects").get(1), label + ": an effect that is not DM-managed is never touched");
            ObjectNode again = sheet.deepCopy();
            assertEquals(0, DmCustomEffects.migrateStored(again), label + ": idempotent");
            assertEquals(sheet, again, label);
        }
    }

    /** The host protection compares the hydrated (converted) copy with the saved one, also converted: the same instance. */
    @Test
    void theProtectionAcceptsASaveOfTheStaleV1Copy() throws Exception {
        JsonNode v1 = fixture().path("cases").get(1).path("v1");
        ObjectNode previous = sheetWith(v1);
        DmCustomEffects.migrateStored(previous);
        ObjectNode saved = sheetWith(v1);
        DmCustomEffects.migrateStored(saved);
        assertDoesNotThrow(() -> DmEffectProtection.validate(previous, saved, null));
        ObjectNode tampered = saved.deepCopy();
        ((ObjectNode) tampered.path("effects").get(0)).put("text", "Changed");
        assertThrows(IllegalArgumentException.class, () -> DmEffectProtection.validate(previous, tampered, null));
    }

    @Test
    void theDmDialogsInstancesConvertExactlyAsCreateBuildsThem() throws Exception {
        ObjectNode definition = MAPPER.createObjectNode().put("name", "Rally").put("kind", "buff").put("until", "scene").put("uses", 2);
        definition.putArray("parts").addObject().put("type", "option").put("target", "action").put("value", 1);
        definition.withArray("parts").addObject().put("type", "option").put("target", "attack").put("value", 0).put("dice", "1d4");
        definition.withArray("parts").addObject().put("type", "action").put("target", "stress").put("operation", "clear")
                .put("label", "Breathe").put("value", 1).put("stressCost", 0).put("hopeCost", 1);
        definition.withArray("parts").addObject().put("type", "stat").put("target", "stressSlots").put("value", 1);
        ObjectNode v1 = DmCustomEffects.createV1(definition);
        ObjectNode sheet = sheetWith(v1);
        assertEquals(1, DmCustomEffects.migrateStored(sheet));
        assertEquals(DmCustomEffects.toV2(v1), sheet.path("effects").get(0));
        assertEquals(v1.path("id"), sheet.path("effects").get(0).path("id"));
    }
}
