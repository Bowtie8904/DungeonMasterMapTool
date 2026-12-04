package dmmt.online;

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
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task J4: the host side of card vaulting ({@code moveCard}). The batches the v2 runtime builds for Channel Raw Power, the Codex swap,
 * Counterspell's vaulting and the Vitality card, pinned by the browser test {@code j4-card-vaulting.test.ts} in
 * {@code j4-card-batches.json}, apply on the host and leave the cards as v1 did. Vitality is compared with v1's
 * {@code SpecialCardActions.apply} (the frozen {@code V1SpecialCardActions}) on the same start sheet (slots, totals, the recorded effect, the vaulted card); the other
 * scenarios carry the result v1's code produced in the browser test.
 */
class AutomationBatchJ4Test {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path FIXTURE = Path.of("src/test/resources/daggerheart/automation-v2/j4-card-batches.json");

    private static JsonNode scenario(int index) throws Exception {
        return MAPPER.readTree(MAPPER.readTree(FIXTURE.toFile()).get(index).toString().replace("ACTOR", "pc-1"));
    }

    private static ObjectNode sheet(JsonNode start) {
        return (ObjectNode) start.deepCopy();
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
    void theCardsEndWhereV1PutThem() throws Exception {
        assertEquals(5, MAPPER.readTree(FIXTURE.toFile()).size());
        for (int i = 0; i < 3; i++) {
            JsonNode scenario = scenario(i);
            ObjectNode sheet = sheet(scenario.path("start"));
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

    @Test
    void vitalityLeavesTheSlotsTheEffectAndTheCardAsV1sActionDid() throws Exception {
        for (int i = 3; i < 5; i++) {
            for (boolean testing : new boolean[] {false, true}) {
                JsonNode scenario = scenario(i);
                String name = scenario.path("name").asText() + (testing ? " (testing)" : "");
                ObjectNode v2 = sheet(scenario.path("start"));
                v2.put("testingCharacter", testing);
                ObjectNode v1 = v2.deepCopy();
                ObjectNode choices = MAPPER.createObjectNode();
                ArrayNode picked = choices.putArray("choices");
                scenario.path("choices").forEach(choice -> picked.add(choice.asText()));
                var actor = Campaign.Actor.builder().id("pc-1").name("Ana").testingCharacter(testing).build();
                Campaign campaign = Campaign.builder().id("campaign").name("Campaign").build();
                V1SpecialCardActions.apply(v1, actor, campaign, "vitality", choices, 50, new Random(1));
                AutomationBatch.apply(scenario.path("request"), "pc-1", sheets(v2), 0);

                for (String track : List.of("hp", "stress")) {
                    assertEquals(v1.path(track).path("slots").asInt(), v2.path(track).path("slots").asInt(), name + ": " + track + " slots");
                    assertEquals(v1.path(track).path("total").asInt(), v2.path(track).path("total").asInt(), name + ": " + track + " total");
                }
                // v1 keeps the card in a testing character's fixed loadout and vaults it otherwise.
                assertEquals(names(v1.path("loadout")), names(v2.path("loadout")), name + ": loadout");
                assertEquals(names(v1.path("vault")), names(v2.path("vault")), name + ": vault");
                // v2 marks the card permanently vaulted (v1 recognized it by the saved benefits).
                JsonNode kept = testing ? v2.path("loadout").path(1) : v2.path("vault").path(0);
                assertEquals("Vitality", kept.path("name").asText(), name);
                assertTrue(kept.path("permanentlyVaulted").asBoolean(), name + ": permanently vaulted");
                // The effect records what edit-mode removal reverses: v1's manual changes and total changes.
                JsonNode legacy = v1.path("effects").get(0);
                JsonNode effect = v2.path("effects").get(0);
                assertEquals("permanent", effect.path("until").asText());
                for (String track : List.of("hp", "stress")) {
                    int slots = 0, total = 0;
                    for (JsonNode grant : effect.path("permanentGrants"))
                        if (track.equals(grant.path("stat").asText())) { slots += grant.path("slots").asInt(); total += grant.path("total").asInt(); }
                    assertEquals(legacy.path("manualChanges").path(track).asInt(0), slots, name + ": " + track + " slots recorded");
                    assertEquals(legacy.path("vitalityTotalChanges").path(track).asInt(0), total, name + ": " + track + " total recorded");
                }
                assertEquals(legacy.path("text").asText(), effect.path("text").asText(), name + ": the effect's text");
                assertEquals(legacy.path("modifiers").size(), effect.path("automation").path("rules").size(), name + ": the thresholds modifier");
                // Hydrating and saving the sheet again (v1's migrateVitality and Vitality save check) adds and changes nothing.
                assertFalse(v2.has("vitalityBenefits"), name + ": the batch leaves no legacy benefits to migrate");
                ObjectNode saved = v2.deepCopy();
                SpecialCardActions.preserveSave(saved, v2, testing, true);
                SpecialCardActions.migrateVitality(v2);
                assertEquals(1, v2.path("effects").size(), name + ": one Vitality effect after hydration");
                assertEquals(v2.path("effects"), saved.path("effects"), name + ": the save keeps the effect");
            }
        }
    }

    @Test
    void aChangedLoadoutAFixedTestingLoadoutAndAPermanentCardRefuseTheMove() throws Exception {
        JsonNode channel = scenario(0);
        ObjectNode stale = sheet(channel.path("start"));
        ((ObjectNode) stale.withArray("loadout").get(1)).put("name", "Someone else");
        assertEquals(409, status(() -> AutomationBatch.apply(channel.path("request"), "pc-1", sheets(stale), 0)));

        JsonNode swap = scenario(1);
        ObjectNode fixed = sheet(swap.path("start"));
        fixed.put("testingCharacter", true);
        assertEquals(409, status(() -> AutomationBatch.apply(swap.path("request"), "pc-1", sheets(fixed), 0)));
        ObjectNode sealed = sheet(swap.path("start"));
        ((ObjectNode) sealed.withArray("vault").get(1)).put("permanentlyVaulted", true);
        assertEquals(409, status(() -> AutomationBatch.apply(swap.path("request"), "pc-1", sheets(sealed), 0)));

        // A card is moved as the source's own only when it is the row the source lives on.
        JsonNode counter = scenario(2);
        ObjectNode other = sheet(counter.path("start"));
        ArrayNode loadout = other.withArray("loadout");
        JsonNode first = loadout.get(0);
        loadout.set(0, loadout.get(1));
        loadout.set(1, first);
        assertEquals(409, status(() -> AutomationBatch.apply(counter.path("request"), "pc-1", sheets(other), 0)));
        ObjectNode forged = sheet(counter.path("start"));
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
        row.putObject("borrowedCard").put("sourceActorId", "pc-2").putObject("card").put("name", "Counterspell");
        sheet.putArray("vault");
        sheet.putArray("effects");
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "pc-1").put("rule", "trigger-stop").put("label", "Counterspell");
        request.putObject("source").put("key", "cc1/borrowed").put("name", "Counterspell");
        request.putObject("sources").putObject("cc1/borrowed").putNull("expected").put("kind", "borrowed").put("name", "Counterspell");
        request.putArray("operations").addObject().put("type", "moveCard").put("source", "cc1/borrowed").put("operation", "vault")
                .put("card", "Mimic").put("at", 1).put("own", true);
        AutomationBatch.apply(request, "pc-1", sheets(sheet), 0);
        assertEquals(List.of("Alpha"), names(sheet.path("loadout")));
        assertEquals(List.of("Mimic"), names(sheet.path("vault")));
    }
}
