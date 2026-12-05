package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code Effect.lockedHp}, the HP a rest-long effect keeps marked (Test Brew's lock). The browser evaluates the field and the
 * batch carries the whole number; the host stores it on the effect instance, where it raises the healing floor
 * ({@code DeathMoves.hpHealingFloor}, which every clear of HP stops at) and is refused unless it is a whole number from 1 to 1000 on
 * an effect that lasts until rest.
 */
class AutomationBatchLockedHpTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final JsonNode BREW = TestCatalogs.entry("classes", "test-brew-class-brew-path-foundation").path("features").path(0);
    private static final JsonNode LOCK = lockEffect();

    /** Test Brew's effect with {@code lockedHp}. */
    private static JsonNode lockEffect() {
        for (JsonNode step : BREW.path("automation").path("rules").path(0).path("steps"))
            for (JsonNode nested : step.path("then"))
                if ("applyEffect".equals(nested.path("type").asText()) && nested.path("effect").has("lockedHp")) return nested.path("effect");
        throw new AssertionError("no lock effect");
    }

    private static Map<String, ObjectNode> sheets(ObjectNode sheet) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        out.put("pc-1", sheet);
        return out;
    }

    /** A batch of Test Brew that applies its lock effect with {@code changes}; the start sheet it applies to. */
    private static ObjectNode[] scenario(ObjectNode changes) {
        ObjectNode sheet = BatchRequests.character("Brewer", 1, 0, 0, 5);
        sheet.withArray("features").add(BatchRequests.row(BREW, "feat-1"));
        ObjectNode request = BatchRequests.request("pc-1", "feat-1", BREW.path("name").asText(), "feature", "action-use");
        ObjectNode effect = LOCK.deepCopy();
        effect.setAll(changes);
        BatchRequests.applyEffect(request, "pc-1", "effect-1", "feat-1", effect);
        return new ObjectNode[] {request, sheet};
    }

    private static ObjectNode stored(ObjectNode sheet) {
        for (JsonNode effect : sheet.path("effects")) if (LOCK.path("name").asText().equals(effect.path("name").asText())) return (ObjectNode) effect;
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
        // The floor is the permanent HP plus the locked HP, never above the slots.
        assertEquals(2, DeathMoves.hpHealingFloor(sheet));
        sheet.withObject("/hp").put("on", 5);
        assertEquals(3, DeathMoves.clearHp(sheet, 100));
        assertEquals(2, sheet.path("hp").path("on").asInt());
    }

    @Test
    void aLockedHpOfAnEffectThatDoesNotLastUntilRestOrIsNotAWholeNumberIsRefused() throws Exception {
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
