package dmmt.online;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * G3e: the host commit of the converted v1 {@code toggleEffect}, {@code endEffect}, {@code giveFear} and {@code removeFear}.
 * They need no host code of their own: the browser's runtime emits {@code applyEffect}, {@code removeEffect} and
 * {@code changeFear} operations, which the G1 batch applies atomically and validates against the saved sheets and the
 * campaign's Fear, exactly as v1's feature action host applied them (DM-managed effects never end through a player).
 */
class AutomationBatchEffectToggleAndFearTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static ObjectNode sheet() {
        ObjectNode sheet = MAPPER.createObjectNode();
        sheet.putArray("features").addObject().put("instanceId", "f1").put("name", "Phantom Retreat");
        sheet.putObject("hope").put("on", 3).put("slots", 6);
        sheet.putArray("effects");
        return sheet;
    }

    private static Map<String, ObjectNode> sheets(ObjectNode sheet) {
        Map<String, ObjectNode> sheets = new LinkedHashMap<>();
        sheets.put("hero", sheet);
        return sheets;
    }

    private static ObjectNode request(String rule) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "hero").put("rule", rule).put("label", "Phantom Retreat");
        request.putObject("source").put("key", "f1").put("name", "Phantom Retreat");
        request.putObject("sources").putObject("f1").putNull("expected").put("kind", "feature").put("name", "Phantom Retreat");
        request.putArray("operations");
        return request;
    }

    private static void spend(ObjectNode request, int before) {
        request.withArray("operations").addObject().put("type", "spend").put("amount", 1).put("before", before).put("after", before - 1)
                .putObject("resource").putObject("resource").put("actor", "hero").put("track", "hope");
    }

    private static void apply(ObjectNode request, String id) {
        ObjectNode op = request.withArray("operations").addObject().put("type", "applyEffect").put("holder", "hero").put("id", id).put("source", "f1");
        op.putObject("effect").put("key", "Phantom Retreat").put("name", "Phantom Retreat").put("kind", "buff").put("duration", "rest")
                .put("stacking", "replaceKey");
        op.putObject("params");
    }

    private static void remove(ObjectNode request, String id) {
        request.withArray("operations").addObject().put("type", "removeEffect").put("holder", "hero").put("id", id)
                .put("key", "Phantom Retreat").put("reason", "removed");
    }

    private static void fear(ObjectNode request, String operation, int before, int after) {
        request.withArray("operations").addObject().put("type", "changeFear").put("operation", operation)
                .put("requested", 1).put("before", before).put("after", after);
    }

    private static int status(Runnable run) {
        return assertThrows(AutomationBatch.Rejection.class, run::run).status();
    }

    /** Using Phantom Retreat twice: the first batch starts the effect, the second ends it, and each pays the Hope cost. */
    @Test
    void aToggleStartsThenEndsTheEffectAndPaysEachTime() {
        ObjectNode hero = sheet();
        ObjectNode start = request("action-use");
        spend(start, 3);
        apply(start, "e1");
        AutomationBatch.apply(start, "hero", sheets(hero), 0);
        assertEquals(1, hero.path("effects").size());
        assertEquals("rest", hero.path("effects").get(0).path("until").asText());
        assertEquals("f1", hero.path("effects").get(0).path("sourceKey").asText());
        assertEquals(2, hero.path("hope").path("on").asInt());

        ObjectNode end = request("action-use");
        spend(end, 2);
        remove(end, "e1");
        AutomationBatch.apply(end, "hero", sheets(hero), 0);
        assertEquals(0, hero.path("effects").size());
        assertEquals(1, hero.path("hope").path("on").asInt());
    }

    /** A toggle (or an endEffect) never ends a DM-managed effect of the same name: the removal is refused (the host runs a batch on copies, so a rejection saves nothing). */
    @Test
    void aPlayerBatchCannotEndADmManagedEffect() {
        ObjectNode hero = sheet();
        ((ArrayNode) hero.path("effects")).addObject().put("id", "dm1").put("name", "Phantom Retreat").put("kind", "buff")
                .put("until", "manual").put("dmManaged", true);
        ObjectNode end = request("action-use");
        spend(end, 3);
        remove(end, "dm1");
        assertEquals(403, status(() -> AutomationBatch.apply(end, "hero", sheets(hero), 0)));
        assertEquals(1, hero.path("effects").size(), "the managed effect is still on the sheet");
    }

    /** The effect another run already removed: the batch is stale and applies nothing (v1's host answered the same way). */
    @Test
    void aStaleEndOfAnEffectAlreadyGoneConflicts() {
        ObjectNode hero = sheet();
        ObjectNode end = request("action-use");
        spend(end, 3);
        remove(end, "gone");
        assertEquals(409, status(() -> AutomationBatch.apply(end, "hero", sheets(hero), 0)));
    }

    /** v1's host gave the GM 1 Fear and removed 1 Fear (never below 0); the batch moves the campaign's Fear the same way. */
    @Test
    void givesAndRemovesFearAgainstTheCampaignFear() {
        ObjectNode give = request("trigger-damage");
        fear(give, "gain", 4, 5);
        AutomationBatch.Result given = AutomationBatch.apply(give, "hero", sheets(sheet()), 4);
        assertEquals(5, given.fear());
        assertTrue(given.fearChanged());

        ObjectNode takeAway = request("trigger-use");
        spend(takeAway, 3);
        fear(takeAway, "clear", 5, 4);
        AutomationBatch.Result removed = AutomationBatch.apply(takeAway, "hero", sheets(sheet()), 5);
        assertEquals(4, removed.fear());

        // The host caps the gain at its Fear maximum, as v1's saveFearReward did.
        ObjectNode capped = request("trigger-damage");
        fear(capped, "gain", 12, 12);
        assertEquals(12, AutomationBatch.apply(capped, "hero", sheets(sheet()), 12).fear());
    }

    /**
     * Task I5: Fear that changed since the browser read it applies to the live pool, as v1's host did; removing Fear the pool no
     * longer holds rejects the whole batch and its payment (v1: "There is no GM Fear to remove.").
     */
    @Test
    void fearChangesApplyToTheLivePoolAndRemovingMissingFearRejectsTheBatch() {
        ObjectNode takeAway = request("trigger-use");
        spend(takeAway, 3);
        fear(takeAway, "clear", 5, 4);
        assertEquals(2, AutomationBatch.apply(takeAway, "hero", sheets(sheet()), 3).fear());
        ObjectNode give = request("trigger-use");
        fear(give, "gain", 4, 5);
        assertEquals(8, AutomationBatch.apply(give, "hero", sheets(sheet()), 7).fear());
        assertEquals(409, status(() -> AutomationBatch.apply(takeAway, "hero", sheets(sheet()), 0)));
        // A result the host cannot reproduce is refused too.
        ObjectNode wrong = request("trigger-damage");
        fear(wrong, "gain", 4, 6);
        assertEquals(400, status(() -> AutomationBatch.apply(wrong, "hero", sheets(sheet()), 4)));
        assertFalse(AutomationBatch.apply(request("trigger-use"), "hero", sheets(sheet()), 4).fearChanged());
    }
}
