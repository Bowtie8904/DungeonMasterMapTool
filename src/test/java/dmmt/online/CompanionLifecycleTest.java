package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.CompanionDeclarations;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The host half of the companion lifecycle, on the test companion ({@code test-companion-class-companion-path-foundation}). The
 * batches of its once-per-rest training (gain a Hope, or owner and companion each clear a Stress) apply on the host and leave Hope,
 * Stress and the companion's Stress as the browser's runtime does; the {@code companionStress} track is bounded, needs a companion
 * and locks a companion whose last slot is marked out. The host readers of the companion declaration
 * ({@link CompanionDeclarations}: the shared companion weapon, the rescue damage check) read the v2 sheet.
 */
class CompanionLifecycleTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String SOURCE = "feat-1/training:quiet-moment";

    private static Map<String, ObjectNode> sheets(ObjectNode sheet) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        out.put("pc-1", sheet);
        return out;
    }

    /** A sheet with the test companion feature, owner Hope 2 and Stress {@code stress}, companion Stress 2 of 3, trained in the rest option. */
    private static ObjectNode sheet(int stress) {
        ObjectNode sheet = MAPPER.createObjectNode();
        sheet.put("name", "Test Owner").put("level", 8).put("evasion", 0);
        sheet.putObject("hp").put("slots", 6).put("total", 12).put("on", 0);
        sheet.putObject("stress").put("slots", 6).put("total", 12).put("on", stress);
        sheet.putObject("hope").put("slots", 6).put("total", 6).put("on", 2);
        sheet.putObject("armorTrack").put("slots", 3).put("total", 12).put("on", 0);
        sheet.putObject("proficiency").put("slots", 6).put("total", 6).put("on", 1);
        ArrayNode traits = sheet.putArray("traits");
        for (String trait : List.of("Agility", "Strength", "Finesse", "Instinct", "Presence", "Knowledge"))
            traits.addObject().put("name", trait).put("mod", 0).put("marked", false);
        ((ObjectNode) traits.get(0)).put("mod", 2).put("spellcast", true);
        ObjectNode feature = (ObjectNode) TestCatalogs.entry("classes", "test-companion-class-companion-path-foundation").get("features").get(0);
        sheet.putArray("features").add(feature.put("instanceId", "feat-1"));
        sheet.putArray("effects");
        sheet.put("nextInstanceId", 2);
        ObjectNode companion = sheet.putObject("companion");
        companion.put("name", "Test Pet").put("animal", "Test Animal").put("attack", "Test Bite").put("damageType", "phys")
                .put("evasion", 10).put("damage", "d6").put("range", "Melee").put("bondedAttempted", false);
        companion.putArray("experiences");
        companion.putArray("training").addObject().put("id", "quiet-moment");
        companion.putObject("stress").put("slots", 3).put("total", 6).put("on", 2);
        return sheet;
    }

    /** The browser's batch for one action of the rest option: the shared use plus these resource changes. */
    private static ObjectNode batch(String rule, List<ObjectNode> changes) {
        ObjectNode request = MAPPER.createObjectNode();
        request.put("version", 1).put("actorId", "pc-1").put("rule", rule)
                .put("label", rule.equals("action-hope") ? "Rest Hope" : "Shared Stress clear");
        request.putObject("source").put("key", SOURCE).put("name", "Test Quiet Moment");
        request.putObject("sources").putObject(SOURCE).putNull("expected").put("kind", "training").put("name", "Test Quiet Moment");
        ArrayNode operations = request.putArray("operations");
        operations.addObject().put("type", "use").put("source", SOURCE).put("counter", "source").put("used", 1).put("max", 1).put("per", "rest");
        operations.addAll(changes);
        return request;
    }

    private static ObjectNode change(String track, String operation, int requested, int amount, int before, int after) {
        ObjectNode change = MAPPER.createObjectNode().put("type", "change").put("operation", operation).put("requested", requested)
                .put("amount", amount).put("before", before).put("after", after);
        change.putObject("resource").putObject("resource").put("actor", "pc-1").put("track", track);
        return change;
    }

    private record Scenario(String name, ObjectNode sheet, ObjectNode request, int hope, int stress, int companionStress) { }

    @Test
    void restOptionBatchesLeaveTheSheetAsExpected() {
        List<Scenario> scenarios = List.of(
                new Scenario("both clear a Stress", sheet(2), batch("action-stress", List.of(change("stress", "clear", 1, 1, 2, 1),
                        change("companionStress", "clear", 1, 1, 2, 1))), 2, 1, 1),
                new Scenario("no owner Stress to clear", sheet(0), batch("action-stress", List.of(change("stress", "clear", 1, 0, 0, 0),
                        change("companionStress", "clear", 1, 1, 2, 1))), 2, 0, 1),
                new Scenario("gain a Hope", sheet(0), batch("action-hope", List.of(change("hope", "gain", 1, 1, 2, 3))), 3, 0, 2));
        for (Scenario scenario : scenarios) {
            ObjectNode sheet = scenario.sheet();
            AutomationBatch.apply(scenario.request(), "pc-1", sheets(sheet), 0);
            String name = scenario.name();
            assertEquals(scenario.hope(), sheet.path("hope").path("on").asInt(), name + ": Hope");
            assertEquals(scenario.stress(), sheet.path("stress").path("on").asInt(), name + ": Stress");
            assertEquals(scenario.companionStress(), sheet.path("companion").path("stress").path("on").asInt(), name + ": companion Stress");
            assertEquals(1, sheet.path("automationState").path("sources").path(SOURCE).path("counters").path("source").path("used").asInt(),
                    name + ": the shared rest use");
            assertFalse(sheet.path("companion").path("unavailable").asBoolean(), name + ": clearing never locks the companion out");
        }
    }

    /** A batch with only a change of the companion's Stress on the test sheet (companion Stress 2 of 3). */
    private static ObjectNode companionChange(String operation, int requested, int amount, int before, int after) {
        ObjectNode request = batch("action-stress", List.of());
        request.putArray("operations").add(change("companionStress", operation, requested, amount, before, after));
        return request;
    }

    @Test
    void markingTheLastCompanionStressSlotLocksTheCompanionOut() {
        ObjectNode sheet = sheet(2);
        AutomationBatch.apply(companionChange("mark", 1, 1, 2, 3), "pc-1", sheets(sheet), 0);
        assertEquals(3, sheet.path("companion").path("stress").path("on").asInt());
        assertTrue(sheet.path("companion").path("unavailable").asBoolean());
        assertFalse(CompanionDeclarations.available(sheet));
    }

    @Test
    void companionStressChangesAreBoundedAndNeedACompanion() {
        ObjectNode full = sheet(2);
        ObjectNode before = full.deepCopy();
        // A stale before value or an after beyond the slots rejects the whole batch.
        assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(companionChange("mark", 1, 1, 1, 2), "pc-1", sheets(full), 0));
        assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(companionChange("set", 4, 4, 2, 4), "pc-1", sheets(full), 0));
        assertEquals(before, full);
        ObjectNode none = sheet(2);
        none.remove("companion");
        assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(companionChange("clear", 1, 1, 2, 1), "pc-1", sheets(none), 0));
        ObjectNode undeclared = sheet(2);
        ((ObjectNode) undeclared.path("features").get(0)).remove("automation");
        assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(companionChange("clear", 1, 1, 2, 1), "pc-1", sheets(undeclared), 0));
    }

    @Test
    void theSharedCompanionWeaponAndTheRescueDamageCheckReadAV2Companion() {
        ObjectNode sheet = sheet(2);
        List<JsonNode> weapons = ChatCards.entries(sheet, "weapon");
        assertEquals(1, weapons.stream().filter(weapon -> "companion".equals(weapon.path("generated").asText())).count());
        ObjectNode before = sheet.deepCopy();
        before.withObject("/hp").put("on", 5).put("slots", 6);
        ArrayNode training = before.withObject("/companion").withArray("training");
        training.removeAll();
        training.addObject().put("id", "rescue-bond");
        before.withObject("/companion/stress").put("on", 0);
        ObjectNode next = before.deepCopy();
        next.withObject("/companion").put("bondedAttempted", true).put("unavailable", true);
        next.withObject("/companion/stress").put("on", next.path("companion").path("stress").path("slots").asInt());
        assertDoesNotThrow(() -> BoneValorRules.validateDamage(before, next, 1));
        next.withObject("/hp").put("on", 4);
        assertThrows(IllegalArgumentException.class, () -> BoneValorRules.validateDamage(before, next, 1));
    }
}
