package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.CatalogSources;
import dmmt.online.text.TextCatalog;
import dmmt.service.JsonMappers;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A brewed potion's rules, description and generated automation (Potioncraft Kit). */
class PotionRecipeTest {
    private static PotionRecipe recipe(String delivery, int... counts) {
        return new PotionRecipe(counts[0], counts[1], counts[2], counts[3], counts[4], counts[5], delivery);
    }

    @Test
    void theCountdownIsHalfTheIngredientsRoundedUpAndContactOrGasDoubleTheHalfBeforeRounding() {
        assertEquals(1, recipe("ingest", 1, 0, 0, 0, 0, 0).countdown());
        assertEquals(1, recipe("ingest", 2, 0, 0, 0, 0, 0).countdown());
        assertEquals(2, recipe("ingest", 2, 0, 0, 0, 1, 0).countdown());
        assertEquals(3, recipe("gas", 1, 1, 0, 0, 0, 1).countdown(), "3 / 2 = 1.5, doubled = 3");
        assertEquals(2, recipe("contact", 1, 1, 0, 0, 0, 0).countdown());
        assertEquals(13, recipe("ingest", 2, 0, 0, 0, 1, 0).difficulty());
    }

    @Test
    void eachBolsterDoublesAgainAndInvertsDoNotStack() {
        PotionRecipe twice = recipe("ingest", 1, 1, 1, 1, 2, 0);
        assertEquals(8, twice.hitPoints());
        assertEquals(8, twice.stress());
        assertEquals(8, twice.damageBonus());
        assertEquals(4, twice.rollBonus());
        assertEquals(recipe("gas", 1, 0, 0, 0, 0, 1).effectsKey(), recipe("gas", 1, 0, 0, 0, 0, 2).effectsKey());
        // Same effects from another recipe: Heal ×2 and Heal + Bolster both clear 4 Hit Points.
        assertEquals(recipe("ingest", 2, 0, 0, 0, 0, 0).effectsKey(), recipe("ingest", 1, 0, 0, 0, 1, 0).effectsKey());
        assertNotEquals(recipe("ingest", 2, 0, 0, 0, 0, 0).effectsKey(), recipe("contact", 2, 0, 0, 0, 0, 0).effectsKey());
        assertFalse(recipe("ingest", 0, 0, 0, 0, 1, 1).hasEffect());
    }

    @Test
    void parsesOnlyKnownKindsAndDeliveries() {
        ObjectNode node = JsonMappers.MAPPER.createObjectNode().put("delivery", "gas");
        node.putObject("counts").put("heal", 2).put("invert", 1);
        PotionRecipe parsed = PotionRecipe.parse(node);
        assertEquals(recipe("gas", 2, 0, 0, 0, 0, 1), parsed);
        assertEquals(node, parsed.toJson());
        ObjectNode unknown = node.deepCopy();
        ((ObjectNode) unknown.path("counts")).put("venom", 1);
        assertThrows(IllegalArgumentException.class, () -> PotionRecipe.parse(unknown));
        assertThrows(IllegalArgumentException.class, () -> PotionRecipe.parse(node.deepCopy().put("delivery", "smoke")));
    }

    @Test
    void describesWhatThePotionDoes() {
        String heal = TextCatalog.sharedText("potion.clause.heal.self", Map.of("amount", 8));
        assertEquals(TextCatalog.sharedText("potion.lead.ingest", Map.of("effects", heal)), recipe("ingest", 2, 0, 0, 0, 1, 0).description());
        String damage = TextCatalog.sharedText("potion.clause.heal.harmful.other", Map.of("amount", 2));
        String stress = TextCatalog.sharedText("potion.clause.soothe.harmful.other", Map.of("amount", 2));
        assertEquals(TextCatalog.sharedText("potion.lead.gas", Map.of("effects", damage + TextCatalog.sharedJoin("potion.effectsLastJoin") + stress)),
                recipe("gas", 1, 1, 0, 0, 0, 1).description());
    }

    @Test
    void everyRecipeOfUpToThreeIngredientsGeneratesValidAutomation() {
        List<int[]> recipes = new ArrayList<>();
        collect(new int[6], 0, 3, recipes);
        int checked = 0;
        for (String delivery : PotionRecipe.DELIVERIES)
            for (int[] counts : recipes) {
                PotionRecipe potion = recipe(delivery, counts);
                if (!potion.hasEffect()) continue;
                ObjectNode row = potion.inventoryRow("Test Brew");
                ObjectNode catalog = JsonMappers.MAPPER.createObjectNode().put("format", "dmmap-daggerheart").put("version", 2)
                        .put("category", "consumables").put("label", "Fixtures");
                catalog.putArray("entries").addObject().put("id", "test-brew").put("name", "Test Brew").set("automation", row.get("automation"));
                assertDoesNotThrow(() -> CatalogSources.validate(catalog, CatalogSources.Options.NONE),
                        () -> delivery + " " + potion + ": " + row.get("automation"));
                checked++;
            }
        assertTrue(checked > 100, "checked " + checked);
    }

    @Test
    void anInvertedHealPostsDirectDamageEveryPlayerCanTake() {
        JsonNode steps = recipe("gas", 1, 0, 0, 0, 1, 1).automation("Mist").path("rules").path(0).path("steps");
        assertEquals("requestRoll", steps.path(0).path("type").asText());
        assertEquals("Finesse", steps.path(0).path("trait").asText());
        JsonNode damage = steps.path(steps.size() - 2);
        assertEquals("requestChatRoll", damage.path("type").asText());
        assertEquals(4, damage.path("count").asInt(), "2d8 per Heal, doubled by Bolster");
        assertTrue(damage.path("takeDamage").asBoolean() && damage.path("direct").asBoolean());
        assertEquals("consumeItem", steps.path(steps.size() - 1).path("type").asText());
    }

    /** Every distribution of at most `left` ingredients over the kinds from `kind` on. */
    private static void collect(int[] counts, int kind, int left, List<int[]> out) {
        if (kind == counts.length) {
            out.add(counts.clone());
            return;
        }
        for (int n = 0; n <= left; n++) {
            counts[kind] = n;
            collect(counts, kind + 1, left - n, out);
        }
        counts[kind] = 0;
    }
}
