package dmmt.online;

import java.util.Map;
import dmmt.online.text.TextCatalog;
import dmmt.testkit.Sheets;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.EffectLifecycle;
import dmmt.online.automation.PassiveStatFold;
import dmmt.online.automation.SourceAutomation;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static dmmt.testkit.Json.obj;

/**
 * The host-applied watch rules ({@link EffectLifecycle#watch}, produced by
 * {@link HostEffectLifecycle#afterChange}) of a converted armor with an equip effect ("Test Vow Armor") against v1's {@link ArmorFeatureRules#normalize},
 * and {@code counterMax} read by {@link PassiveStatFold#counterOverride}. The converted automation comes from
 * {@code vowkeeper-watch-rules.json}: fictional automation in the format the converter wrote (frozen; the converter is gone).
 */
class VowkeepersPanoplyWatchRulesTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Function<ObjectNode, PassiveStatFold> FOLDS = sheet -> CharacterSheetRules.lifecycleFold(sheet, 0, Set.of());
    private static final JsonNode CONVERTED;

    static {
        try (InputStream in = VowkeepersPanoplyWatchRulesTest.class.getResourceAsStream("/daggerheart/automation-v2/vowkeeper-watch-rules.json")) {
            CONVERTED = MAPPER.readTree(in);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static ObjectNode sheet() {
        return Sheets.character().track("armorTrack", 0, 5).emptyList("carriedArmor").put("className", "Test Class").put("subclass", "")
                .put("ancestry", "Test Ancestry").put("community", "Test Community").build();
    }

    private static final String V1_EQUIP = "{'equipEffect':{'name':'Test Vow','kind':'buff','until':'manual','text':'+2 Evasion',"
            + "'modifiers':[{'stat':'evasion','value':2}]}}";

    private static ObjectNode panoply(boolean v2) {
        ObjectNode armor = obj("{'name':'Test Vow Armor','instanceId':'armor-1','score':5,'major':11,'severe':27,'tier':3,"
                + "'catalog':{'id':'test-vow-armor','category':'armor'}}");
        armor.set("automation", v2 ? CONVERTED.get("test-vow-armor").deepCopy() : obj(V1_EQUIP));
        return armor;
    }

    private static ObjectNode plain() {
        return obj("{'name':'Test Armor','instanceId':'armor-2','score':3,'major':6,'severe':13,'tier':1,'catalog':{'id':'test-armor','category':'armor'}}");
    }

    private static List<String> names(JsonNode sheet) {
        List<String> out = new ArrayList<>();
        for (JsonNode effect : sheet.path("effects")) out.add(effect.path("name").asText());
        return out;
    }

    /** One state of the armor slot: equipped panoply, carried panoply, another armor, or none. */
    private enum Slot { WORN, CARRIED, OTHER, NONE }

    private static ObjectNode state(Slot slot, boolean v2) {
        ObjectNode sheet = sheet();
        switch (slot) {
            case WORN -> sheet.set("activeArmor", panoply(v2));
            case CARRIED -> sheet.withArray("carriedArmor").add(panoply(v2));
            case OTHER -> sheet.set("activeArmor", plain());
            case NONE -> { }
        }
        return sheet;
    }

    @Test
    void aCatalogSwitchOfTheWornArmorIsNoEdge() {
        // v1 -> v2 after "Test break": the stored sheet holds the v1 armor without its effect; the refreshed save holds the v2 armor.
        ObjectNode broken = state(Slot.WORN, false);
        ObjectNode refreshed = state(Slot.WORN, true);
        EffectLifecycle.Result result = EffectLifecycle.watch(refreshed, broken, "a1", FOLDS);
        assertEquals(List.of(), result.problems());
        assertEquals(List.of(), names(refreshed), "a broken vow stays broken");
        // v2 -> v1 keeps the effect the v2 rule applied (v1's sameArmor: no change).
        ObjectNode v2 = state(Slot.WORN, true);
        EffectLifecycle.watch(v2, state(Slot.CARRIED, true), "a1", FOLDS);
        assertEquals(List.of("Test Vow"), names(v2));
        ObjectNode back = state(Slot.WORN, false);
        back.set("effects", v2.get("effects").deepCopy());
        EffectLifecycle.watch(back, v2, "a1", FOLDS);
        assertEquals(List.of("Test Vow"), names(back));
        // A row that really is new still enters.
        ObjectNode fresh = state(Slot.WORN, true);
        EffectLifecycle.watch(fresh, state(Slot.NONE, false), "a1", FOLDS);
        assertEquals(List.of("Test Vow"), names(fresh));
    }

    @Test
    void unequippingRemovesOnlyTheArmorsOwnEffect() {
        ObjectNode worn = state(Slot.WORN, true);
        EffectLifecycle.watch(worn, state(Slot.CARRIED, true), "a1", FOLDS);
        worn.withArray("effects").add(obj("{'id':'mine','name':'Test Vow','kind':'buff','until':'manual'}"));
        ObjectNode off = state(Slot.CARRIED, true);
        off.set("effects", worn.get("effects").deepCopy());
        EffectLifecycle.watch(off, worn, "a1", FOLDS);
        assertEquals(1, off.path("effects").size());
        assertEquals("mine", off.path("effects").path(0).path("id").asText(), "a player's own Test Vow stays, as in v1");
    }

    @Test
    void afterChangeReturnsTheConsequenceLinesToPost() {
        List<String> reports = new ArrayList<>();
        ObjectNode sheet = surging(true, 7);
        List<String> problems = HostEffectLifecycle.afterChange(sheet, surging(true, 6), "a1", Campaign.builder().id("campaign").build(), reports);
        assertEquals(List.of(), problems);
        // The consequence line (the sheet's own text) is posted under the actor's name, in the shared report.otherActor format.
        assertEquals(List.of(TextCatalog.sharedText("report.otherActor", Map.of("actor", "Ash",
                "line", "Test: the surge passed 6; mark a Stress."))), reports);
    }

    @Test
    void theAppliedEffectHasTheBatchShapeAndFoldsItsEvasion() {
        ObjectNode before = state(Slot.CARRIED, true);
        ObjectNode after = state(Slot.WORN, true);
        EffectLifecycle.watch(after, before, "a1", FOLDS);
        JsonNode effect = after.path("effects").path(0);
        assertEquals("Test Vow", effect.path("key").asText());
        assertEquals("manual", effect.path("until").asText());
        assertFalse(effect.has("duration"));
        assertEquals("Test Vow Armor", effect.path("source").asText());
        assertEquals("a1", effect.path("sourceActorId").asText());
        assertEquals("armor-1", effect.path("sourceKey").asText());
        assertTrue(effect.path("params").isObject() && effect.path("params").isEmpty());
        assertTrue(effect.path("id").asText().startsWith("watch-"));
        // The stored instance is a runnable v2 effect: its +2 Evasion folds like any applied effect.
        assertEquals(2.0, FOLDS.apply(after).total(List.of("evasion")));
        // Nothing crosses an edge when the armor stays on.
        ObjectNode again = after.deepCopy();
        EffectLifecycle.watch(again, after, "a1", FOLDS);
        assertEquals(List.of("Test Vow"), names(again));
    }

    @Test
    void afterChangeRunsTheWatchRulesWithTheLifecycle() {
        assertTrue(HostEffectLifecycle.holdsWatchRule(state(Slot.WORN, true), 0));
        assertFalse(HostEffectLifecycle.holdsWatchRule(state(Slot.WORN, false), 0));
        // A v2 armor's equip effect is the watch rule's: v1's normalize neither adds one nor drops one v1 added before.
        ObjectNode v2 = state(Slot.WORN, true);
        ArmorFeatureRules.normalize(null, v2);
        assertEquals(List.of(), names(v2));
        ObjectNode migrated = state(Slot.WORN, true);
        migrated.withArray("effects").add(obj("{'id':'old','name':'Test Vow','kind':'buff','source':'Test Vow Armor','armorAutomation':'equip'}"));
        ArmorFeatureRules.normalize(state(Slot.WORN, false), migrated);
        assertEquals(List.of("Test Vow"), names(migrated));
    }

    /** A sheet holding the test surge card (v1 or converted) and its effect (v1, or v2 as the batch stores it). */
    private static ObjectNode surging(boolean v2, int pool) {
        ObjectNode sheet = sheet();
        sheet.withObject("/stress").put("on", 1);
        ObjectNode card = sheet.withArray("loadout").addObject().put("name", "Test Surge").put("instanceId", "card-1").put("domain", "Sage");
        card.putObject("catalog").put("id", "test-surge").put("category", "domain-cards");
        sheet.withObject("/resources").put("test-surge", pool);
        if (v2) {
            JsonNode automation = CONVERTED.get("test-surge");
            card.set("automation", automation.deepCopy());
            JsonNode definition = null;
            for (JsonNode rule : automation.get("rules"))
                if ("action-use".equals(rule.path("id").asText()))
                    for (JsonNode step : rule.get("steps")) if ("applyEffect".equals(step.path("type").asText())) definition = step.get("effect");
            ObjectNode effect = definition.deepCopy();
            effect.put("id", "surge-1").put("until", definition.path("duration").asText()).put("source", "Test Surge")
                    .put("sourceActorId", "a1").put("sourceKey", "card-1").putObject("params");
            effect.remove("duration");
            sheet.withArray("effects").add(effect);
        } else {
            card.set("automation", obj("{'resources':[{'id':'test-surge','label':'Test Surge die','initial':0,'max':7,'resetOn':'rest'}]}"));
            sheet.withArray("effects").add(obj("{'id':'surge-1','name':'Test Surge','kind':'buff','until':'rest','tokenResource':'test-surge',"
                    + "'surgeResource':'test-surge','source':'Test Surge'}"));
        }
        return sheet;
    }

    @Test
    void counterMaxRaisesTheNamedSourcesCounterWhileActive() {
        JsonNode devout = CONVERTED.get("test-counter-max-feature");
        assertEquals(2, SourceAutomation.of(devout).v2("classes", "Test Counter Feature").counterMaximum("feat:Test Touch", "source"));
        assertEquals(0, SourceAutomation.of(devout).v2("classes", "Test Counter Feature").counterMaximum("feat:Test Touch", "other"));
        ObjectNode sheet = sheet();
        ObjectNode feature = sheet.withArray("features").addObject().put("name", "Test Counter Feature").put("instanceId", "feat-1");
        feature.set("automation", devout.deepCopy());
        assertEquals(2, FOLDS.apply(sheet).counterOverride("feat:Test Touch", "source"));
        assertEquals(0, FOLDS.apply(sheet).counterOverride("feat:Other", "source"));
        // A vault card is not active, so its override does not count (v1 automationSources reads loadout cards only).
        ObjectNode card = sheet();
        ObjectNode vault = card.withArray("vault").addObject().put("name", "Test Counter Feature").put("instanceId", "card-1").put("domain", "Splendor");
        vault.set("automation", devout.deepCopy());
        assertEquals(0, FOLDS.apply(card).counterOverride("feat:Test Touch", "source"));
    }
}
