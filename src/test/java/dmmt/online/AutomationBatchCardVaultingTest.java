package dmmt.online;

import dmmt.testkit.Sheets;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The host side of card vaulting ({@code moveCard}). The batches the browser runtime builds for the test catalog's vaulting sources
 * (Test Card Offering vaults a chosen card, Test Vault Swap Card swaps itself with a vault card, Test Self Vault Card vaults itself
 * after a roll, Test Chosen Grants Card grants two chosen permanent benefits and vaults itself for good), pinned by the browser test
 * {@code card-vaulting.test.ts} in {@code card-vaulting-batches.json}, apply on the host and leave the cards where each scenario's
 * {@code expected} says. The chosen grants also leave their slots, totals and recorded effect as {@link #GRANTS} lists them.
 */
class AutomationBatchCardVaultingTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path FIXTURE = Path.of("src/test/resources/daggerheart/automation-v2/card-vaulting-batches.json");
    private static final String GRANTS_CARD = "Test Chosen Grants Card";

    private static JsonNode scenario(int index) throws Exception {
        return MAPPER.readTree(MAPPER.readTree(FIXTURE.toFile()).get(index).toString().replace("ACTOR", "pc-1"));
    }

    private static Map<String, ObjectNode> sheets(ObjectNode sheet) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        out.put("pc-1", sheet);
        return out;
    }

    private static List<String> names(JsonNode cards) {
        List<String> out = new ArrayList<>();
        for (JsonNode card : cards) out.add(card.path("name").asText());
        return out;
    }

    private static List<String> list(JsonNode array) {
        List<String> out = new ArrayList<>();
        for (JsonNode item : array) out.add(item.asText());
        return out;
    }

    private static int status(Runnable run) {
        return assertThrows(AutomationBatch.Rejection.class, run::run).status();
    }

    @Test
    void theCardsEndWhereTheScenarioExpects() throws Exception {
        assertEquals(5, MAPPER.readTree(FIXTURE.toFile()).size());
        for (int i = 0; i < 3; i++) {
            JsonNode scenario = scenario(i);
            ObjectNode sheet = Sheets.copy(scenario.path("start"));
            long revision = sheet.path("compendiumRevision").asLong();
            AutomationBatch.apply(scenario.path("request"), "pc-1", sheets(sheet), 0);
            String name = scenario.path("name").asText();
            assertEquals(list(scenario.path("expected").path("loadout")), names(sheet.path("loadout")), name + ": loadout");
            assertEquals(list(scenario.path("expected").path("vault")), names(sheet.path("vault")), name + ": vault");
            assertEquals(revision + 1, sheet.path("compendiumRevision").asLong(), name + ": the revision of the cards");
            if (scenario.path("expected").has("hopeOn"))
                assertEquals(scenario.path("expected").path("hopeOn").asInt(), sheet.path("hope").path("on").asInt(), name + ": Hope");
        }
    }

    /**
     * What the chosen-grants scenarios (3 and 4 of the fixture, both starting with 6 of 12 HP and Stress slots) leave: the HP and
     * Stress {slots, total}, the {slots, total} each track's grant records, the effect's text and its number of passive rules
     * (the +2 thresholds).
     */
    private record GrantsResult(int[] hp, int[] stress, int[] hpRecord, int[] stressRecord, String text, int rules) { }

    private static final Map<Integer, GrantsResult> GRANTS = Map.of(
            3, new GrantsResult(new int[] {7, 12}, new int[] {7, 12}, new int[] {1, 0}, new int[] {1, 0}, "Test: +1 HP slot, +1 Stress slot.", 0),
            4, new GrantsResult(new int[] {6, 12}, new int[] {7, 12}, new int[] {0, 0}, new int[] {1, 0}, "Test: +1 Stress slot, +2 thresholds.", 1));

    @Test
    void chosenGrantsLeaveTheSlotsTheEffectAndTheCardWhereTheyBelong() throws Exception {
        for (int i = 3; i < 5; i++) {
            for (boolean testing : new boolean[] {false, true}) {
                JsonNode scenario = scenario(i);
                GrantsResult expected = GRANTS.get(i);
                String name = scenario.path("name").asText() + (testing ? " (testing)" : "");
                ObjectNode sheet = Sheets.copy(scenario.path("start"));
                sheet.put("testingCharacter", testing);
                AutomationBatch.apply(scenario.path("request"), "pc-1", sheets(sheet), 0);

                Map<String, int[]> tracks = Map.of("hp", expected.hp(), "stress", expected.stress());
                Map<String, int[]> records = Map.of("hp", expected.hpRecord(), "stress", expected.stressRecord());
                for (String track : List.of("hp", "stress")) {
                    assertEquals(tracks.get(track)[0], sheet.path(track).path("slots").asInt(), name + ": " + track + " slots");
                    assertEquals(tracks.get(track)[1], sheet.path(track).path("total").asInt(), name + ": " + track + " total");
                }
                // A testing character's fixed loadout keeps the card; any other character vaults it.
                assertEquals(testing ? List.of("Alpha", GRANTS_CARD) : List.of("Alpha"), names(sheet.path("loadout")), name + ": loadout");
                assertEquals(testing ? List.of() : List.of(GRANTS_CARD), names(sheet.path("vault")), name + ": vault");
                JsonNode kept = testing ? sheet.path("loadout").path(1) : sheet.path("vault").path(0);
                assertEquals(GRANTS_CARD, kept.path("name").asText(), name);
                assertTrue(kept.path("permanentlyVaulted").asBoolean(), name + ": permanently vaulted");
                // The effect records what edit-mode removal reverses: the slots granted and the totals they raised.
                JsonNode effect = sheet.path("effects").get(0);
                assertEquals("permanent", effect.path("until").asText());
                for (String track : List.of("hp", "stress")) {
                    int slots = 0, total = 0;
                    for (JsonNode grant : effect.path("permanentGrants"))
                        if (track.equals(grant.path("stat").asText())) { slots += grant.path("slots").asInt(); total += grant.path("total").asInt(); }
                    assertEquals(records.get(track)[0], slots, name + ": " + track + " slots recorded");
                    assertEquals(records.get(track)[1], total, name + ": " + track + " total recorded");
                }
                assertEquals(expected.text(), effect.path("text").asText(), name + ": the effect's text");
                assertEquals(expected.rules(), effect.path("automation").path("rules").size(), name + ": the thresholds modifier");
                // Hydrating and saving the sheet again (the host's Vitality migration and save check) adds and changes nothing.
                assertFalse(sheet.has("vitalityBenefits"), name + ": the batch leaves no saved benefits to migrate");
                ObjectNode saved = sheet.deepCopy();
                SpecialCardActions.preserveSave(saved, sheet, testing, true);
                SpecialCardActions.migrateVitality(sheet);
                assertEquals(1, sheet.path("effects").size(), name + ": one effect after hydration");
                assertEquals(sheet.path("effects"), saved.path("effects"), name + ": the save keeps the effect");
            }
        }
    }

    @Test
    void aChangedLoadoutAFixedTestingLoadoutAndAPermanentCardRefuseTheMove() throws Exception {
        JsonNode channel = scenario(0);
        ObjectNode stale = Sheets.copy(channel.path("start"));
        ((ObjectNode) stale.withArray("loadout").get(1)).put("name", "Someone else");
        assertEquals(409, status(() -> AutomationBatch.apply(channel.path("request"), "pc-1", sheets(stale), 0)));

        JsonNode swap = scenario(1);
        ObjectNode fixed = Sheets.copy(swap.path("start"));
        fixed.put("testingCharacter", true);
        assertEquals(409, status(() -> AutomationBatch.apply(swap.path("request"), "pc-1", sheets(fixed), 0)));
        ObjectNode sealed = Sheets.copy(swap.path("start"));
        ((ObjectNode) sealed.withArray("vault").get(1)).put("permanentlyVaulted", true);
        assertEquals(409, status(() -> AutomationBatch.apply(swap.path("request"), "pc-1", sheets(sealed), 0)));

        // A card is moved as the source's own only when it is the row the source lives on.
        JsonNode counter = scenario(2);
        ObjectNode other = Sheets.copy(counter.path("start"));
        ArrayNode loadout = other.withArray("loadout");
        JsonNode first = loadout.get(0);
        loadout.set(0, loadout.get(1));
        loadout.set(1, first);
        assertEquals(409, status(() -> AutomationBatch.apply(counter.path("request"), "pc-1", sheets(other), 0)));
        ObjectNode forged = Sheets.copy(counter.path("start"));
        ObjectNode request = (ObjectNode) counter.path("request").deepCopy();
        ((ObjectNode) request.withArray("operations").get(request.withArray("operations").size() - 1)).put("at", 0).put("card", "Alpha");
        assertEquals(400, status(() -> AutomationBatch.apply(request, "pc-1", sheets(forged), 0)));
        assertFalse(forged.path("vault").size() > 0, "a refused batch changes nothing");
    }

    @Test
    void aBorrowedCardVaultsTheRowItWasBorrowedOn() {
        ObjectNode sheet = MAPPER.createObjectNode();
        ArrayNode loadout = sheet.putArray("loadout");
        loadout.addObject().put("instanceId", "a1").put("name", "Alpha");
        ObjectNode row = loadout.addObject().put("instanceId", "cc1").put("name", "Mimic");
        row.putObject("borrowedCard").put("sourceActorId", "pc-2").putObject("card").put("name", "Test Self Vault Card");
        sheet.putArray("vault");
        sheet.putArray("effects");
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "pc-1").put("rule", "trigger-stop").put("label", "Test Self Vault Card");
        request.putObject("source").put("key", "cc1/borrowed").put("name", "Test Self Vault Card");
        request.putObject("sources").putObject("cc1/borrowed").putNull("expected").put("kind", "borrowed").put("name", "Test Self Vault Card");
        request.putArray("operations").addObject().put("type", "moveCard").put("source", "cc1/borrowed").put("operation", "vault")
                .put("card", "Mimic").put("at", 1).put("own", true);
        AutomationBatch.apply(request, "pc-1", sheets(sheet), 0);
        assertEquals(List.of("Alpha"), names(sheet.path("loadout")));
        assertEquals(List.of("Mimic"), names(sheet.path("vault")));
    }
}
