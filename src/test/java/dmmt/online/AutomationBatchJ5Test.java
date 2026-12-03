package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task J5: {@code Effect.lockedHp}, the HP a rest-long effect keeps marked (Blood Hunter's Volatile Toxins). The browser evaluates
 * the field and the batch carries the whole number; the host stores it on the effect instance as v1 stored it, where it raises the
 * healing floor ({@code DeathMoves.hpHealingFloor}, which every clear of HP stops at) and is refused unless it is a whole number from
 * 1 to 1000 on an effect that lasts until rest.
 */
class AutomationBatchJ5Test {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path FIXTURE = Path.of("src/test/resources/daggerheart/automation-v2/j1-transform-batches.json");

    private static Map<String, ObjectNode> sheets(ObjectNode sheet) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        out.put("pc-1", sheet);
        return out;
    }

    /** A batch that applies the effect of the J1 fixture's request, replaced by a Volatile Toxins definition; the start sheet it applies to. */
    private static ObjectNode[] scenario(ObjectNode changes) throws Exception {
        JsonNode first = MAPPER.readTree(MAPPER.readTree(FIXTURE.toFile()).toString().replace("ACTOR", "pc-1")).get(0);
        ObjectNode request = (ObjectNode) first.path("request").deepCopy();
        ObjectNode sheet = (ObjectNode) first.path("start").deepCopy();
        sheet.withObject("/hp").put("on", 0);
        ObjectNode effect = null;
        for (JsonNode op : request.path("operations")) if ("applyEffect".equals(op.path("type").asText())) effect = (ObjectNode) op.path("effect");
        assertTrue(effect != null);
        effect.removeAll();
        effect.put("key", "Volatile Toxins").put("name", "Volatile Toxins").put("kind", "debuff").put("duration", "rest")
                .put("stacking", "replaceKey").put("text", "This marked HP cannot be cleared until your next rest.").put("lockedHp", 1);
        effect.setAll(changes);
        return new ObjectNode[] {request, sheet};
    }

    private static ObjectNode stored(ObjectNode sheet) {
        for (JsonNode effect : sheet.path("effects")) if ("Volatile Toxins".equals(effect.path("name").asText())) return (ObjectNode) effect;
        return null;
    }

    @Test
    void aBatchStoresTheLockedHpOfAnEffectAndTheHostsHealingFloorStopsAtIt() throws Exception {
        ObjectNode[] made = scenario(MAPPER.createObjectNode());
        ObjectNode sheet = made[1];
        sheet.withObject("/hp").put("on", 1);
        sheet.put("permanentHp", 1);
        AutomationBatch.apply(made[0], "pc-1", sheets(sheet), 0);
        ObjectNode lock = stored(sheet);
        assertTrue(lock != null, "the lock effect is stored");
        assertEquals(1, lock.path("lockedHp").asInt());
        assertEquals("rest", lock.path("until").asText());
        assertEquals("pc-1", lock.path("sourceActorId").asText());
        // v1 stored the same field on its effect: the floor is the permanent HP plus the locked HP, never above the slots.
        assertEquals(2, DeathMoves.hpHealingFloor(sheet));
        sheet.withObject("/hp").put("on", 5);
        assertEquals(3, DeathMoves.clearHp(sheet, 100));
        assertEquals(2, sheet.path("hp").path("on").asInt());
    }

    @Test
    void theHostReadsTheSheetOfAV2BrewAsItReadsV1sEffects() throws Exception {
        JsonNode fixture = MAPPER.readTree(Path.of("src/test/resources/daggerheart/automation-v2/j5-mutagens-sheets.json").toFile());
        JsonNode expected = fixture.path("expected");
        for (String version : new String[] {"v1", "v2"}) {
            JsonNode sheet = fixture.path(version);
            // v2: the trait effect keeps the rules of its definition and reads the params it saved, validated with them.
            for (String trait : new String[] {"Agility", "Strength", "Finesse", "Instinct", "Presence", "Knowledge"})
                assertEquals(expected.path("traits").path(trait).asInt(), CharacterSheetRules.traitTotal(sheet, trait, 0, Set.of()), version + " " + trait);
            BrowserStatRules rules = CharacterSheetRules.browserRules(sheet, 0, Set.of());
            assertEquals(expected.path("evasion").asDouble(), rules.evasion(), version + " evasion");
            assertEquals(expected.path("major").asDouble(), rules.majorThreshold(), version + " major");
            assertEquals(expected.path("severe").asDouble(), rules.severeThreshold(), version + " severe");
            assertEquals(expected.path("floor").asInt(), DeathMoves.hpHealingFloor(sheet), version + " healing floor");
            assertEquals(expected.path("hpOn").asInt(), sheet.path("hp").path("on").asInt(), version + " marked HP");
        }
    }

    @Test
    void aLockedHpOfAnEffectThatDoesNotLastUntilRestOrIsNotAWholeNumberIsRefused() throws Exception {
        MAPPER.readTree("{}");
        for (String change : new String[] {"{\"duration\":\"manual\"}", "{\"duration\":\"scene\"}", "{\"lockedHp\":0}", "{\"lockedHp\":1001}",
                "{\"lockedHp\":1.5}", "{\"lockedHp\":\"1\"}", "{\"lockedHp\":{\"expr\":\"1\"}}"}) {
            ObjectNode[] made = scenario((ObjectNode) MAPPER.readTree(change));
            ObjectNode before = made[1].deepCopy();
            AutomationBatch.Rejection rejection = assertThrows(AutomationBatch.Rejection.class,
                    () -> AutomationBatch.apply(made[0], "pc-1", sheets(made[1].deepCopy()), 0), change);
            assertEquals(400, rejection.status(), change);
            assertEquals(before, made[1], change);
        }
    }
}
