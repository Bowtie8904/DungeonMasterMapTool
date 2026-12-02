package dmmt.online;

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

/**
 * Task G3h on the host: the host-applied watch rules ({@link EffectLifecycle#watch}, produced by
 * {@link HostEffectLifecycle#afterChange}) of the converted Vowkeeper's Panoply against v1's {@link ArmorFeatureRules#normalize},
 * and {@code counterMax} read by {@link PassiveStatFold#counterOverride}. The converted automation comes from
 * {@code g3h-conversions.json}, which the browser writes from the converter output of the real catalog entries.
 */
class G3hHostTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Function<ObjectNode, PassiveStatFold> FOLDS = sheet -> CharacterSheetRules.lifecycleFold(sheet, 0, Set.of());
    private static final JsonNode CONVERTED;

    static {
        try (InputStream in = G3hHostTest.class.getResourceAsStream("/daggerheart/automation-v2/g3h-conversions.json")) {
            CONVERTED = MAPPER.readTree(in);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static ObjectNode json(String text) {
        try {
            return (ObjectNode) MAPPER.readTree(text.replace('\'', '"'));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static ObjectNode sheet() {
        return json("{'name':'Ash','level':1,'proficiency':{'on':1},'traits':[],'hp':{'on':0,'slots':6},'stress':{'on':0,'slots':6},"
                + "'armorTrack':{'on':0,'slots':5},'hope':{'on':2,'slots':6},'features':[],'heritage':[],'loadout':[],'vault':[],"
                + "'activeWeapons':[],'carriedWeapons':[],'carriedArmor':[],'inventory':[],'resources':{},'effects':[],"
                + "'className':'Seraph','subclass':'','ancestry':'Human','community':'Loreborne'}");
    }

    private static final String V1_EQUIP = "{'equipEffect':{'name':'Oathbound','kind':'buff','until':'manual','text':'+2 Evasion',"
            + "'modifiers':[{'stat':'evasion','value':2}]}}";

    private static ObjectNode panoply(boolean v2) {
        ObjectNode armor = json("{'name':'Vowkeeper’s Panoply','instanceId':'armor-1','score':5,'major':11,'severe':27,'tier':3,"
                + "'catalog':{'id':'vowkeepers-panoply','category':'armor'}}");
        armor.set("automation", v2 ? CONVERTED.get("vowkeepers-panoply").deepCopy() : json(V1_EQUIP));
        return armor;
    }

    private static ObjectNode plain() {
        return json("{'name':'Leather Armor','instanceId':'armor-2','score':3,'major':6,'severe':13,'tier':1,'catalog':{'id':'leather-armor','category':'armor'}}");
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
    void equipEffectWatchRulesMatchArmorFeatureRules() {
        for (Slot from : Slot.values()) {
            for (Slot to : Slot.values()) {
                for (boolean held : List.of(false, true)) {
                    ObjectNode v1Before = state(from, false);
                    ObjectNode v2Before = state(from, true);
                    // Settle both previous states as their own saves did (v1 normalizes, v2 runs the watch from no previous sheet).
                    ArmorFeatureRules.normalize(null, v1Before);
                    EffectLifecycle.watch(v2Before, null, "a1", FOLDS);
                    assertEquals(names(v1Before), names(v2Before), from + " first save");
                    ObjectNode v1 = state(to, false);
                    ObjectNode v2 = state(to, true);
                    v1.set("effects", v1Before.get("effects").deepCopy());
                    v2.set("effects", v2Before.get("effects").deepCopy());
                    if (held && names(v1).isEmpty()) {
                        // Another source's effect of the same name keeps v1 from adding one.
                        v1.withArray("effects").add(json("{'id':'x','name':'Oathbound','kind':'buff'}"));
                        v2.withArray("effects").add(json("{'id':'x','name':'Oathbound','kind':'buff'}"));
                    }
                    ArmorFeatureRules.normalize(v1Before, v1);
                    EffectLifecycle.Result result = EffectLifecycle.watch(v2, v2Before, "a1", FOLDS);
                    assertEquals(List.of(), result.problems(), from + " -> " + to);
                    assertEquals(names(v1), names(v2), from + " -> " + to + (held ? " (held)" : ""));
                }
            }
        }
    }

    @Test
    void aCatalogSwitchOfTheWornArmorIsNoEdge() {
        // v1 -> v2 after "Break vow": the stored sheet holds the v1 armor without Oathbound; the refreshed save holds the v2 armor.
        ObjectNode broken = state(Slot.WORN, false);
        ObjectNode refreshed = state(Slot.WORN, true);
        EffectLifecycle.Result result = EffectLifecycle.watch(refreshed, broken, "a1", FOLDS);
        assertEquals(List.of(), result.problems());
        assertEquals(List.of(), names(refreshed), "a broken vow stays broken");
        // v2 -> v1 keeps the effect the v2 rule applied (v1's sameArmor: no change).
        ObjectNode v2 = state(Slot.WORN, true);
        EffectLifecycle.watch(v2, state(Slot.CARRIED, true), "a1", FOLDS);
        assertEquals(List.of("Oathbound"), names(v2));
        ObjectNode back = state(Slot.WORN, false);
        back.set("effects", v2.get("effects").deepCopy());
        EffectLifecycle.watch(back, v2, "a1", FOLDS);
        assertEquals(List.of("Oathbound"), names(back));
        // A row that really is new still enters.
        ObjectNode fresh = state(Slot.WORN, true);
        EffectLifecycle.watch(fresh, state(Slot.NONE, false), "a1", FOLDS);
        assertEquals(List.of("Oathbound"), names(fresh));
    }

    @Test
    void unequippingRemovesOnlyTheArmorsOwnEffect() {
        ObjectNode worn = state(Slot.WORN, true);
        EffectLifecycle.watch(worn, state(Slot.CARRIED, true), "a1", FOLDS);
        worn.withArray("effects").add(json("{'id':'mine','name':'Oathbound','kind':'buff','until':'manual'}"));
        ObjectNode off = state(Slot.CARRIED, true);
        off.set("effects", worn.get("effects").deepCopy());
        EffectLifecycle.watch(off, worn, "a1", FOLDS);
        assertEquals(1, off.path("effects").size());
        assertEquals("mine", off.path("effects").path(0).path("id").asText(), "a player's own Oathbound stays, as in v1");
    }

    @Test
    void afterChangeReturnsTheConsequenceLinesToPost() {
        List<String> reports = new ArrayList<>();
        ObjectNode sheet = surging(true, 7);
        List<String> problems = HostEffectLifecycle.afterChange(sheet, surging(true, 6), "a1", Campaign.builder().id("campaign").build(), reports);
        assertEquals(List.of(), problems);
        assertEquals(List.of("Ash: Wild Surge exceeded 6: the form ends and you mark an additional Stress."), reports);
    }

    @Test
    void theAppliedEffectHasTheBatchShapeAndFoldsItsEvasion() {
        ObjectNode before = state(Slot.CARRIED, true);
        ObjectNode after = state(Slot.WORN, true);
        EffectLifecycle.watch(after, before, "a1", FOLDS);
        JsonNode effect = after.path("effects").path(0);
        assertEquals("Oathbound", effect.path("key").asText());
        assertEquals("manual", effect.path("until").asText());
        assertFalse(effect.has("duration"));
        assertEquals("Vowkeeper’s Panoply", effect.path("source").asText());
        assertEquals("a1", effect.path("sourceActorId").asText());
        assertEquals("armor-1", effect.path("sourceKey").asText());
        assertTrue(effect.path("params").isObject() && effect.path("params").isEmpty());
        assertTrue(effect.path("id").asText().startsWith("watch-"));
        // The stored instance is a runnable v2 effect: its +2 Evasion folds like any applied effect.
        assertEquals(2.0, FOLDS.apply(after).total(List.of("evasion")));
        // Nothing crosses an edge when the armor stays on.
        ObjectNode again = after.deepCopy();
        EffectLifecycle.watch(again, after, "a1", FOLDS);
        assertEquals(List.of("Oathbound"), names(again));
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
        migrated.withArray("effects").add(json("{'id':'old','name':'Oathbound','kind':'buff','source':'Vowkeeper’s Panoply','armorAutomation':'equip'}"));
        ArmorFeatureRules.normalize(state(Slot.WORN, false), migrated);
        assertEquals(List.of("Oathbound"), names(migrated));
    }

    /** A sheet holding the Wild Surge card (v1 or converted) and its effect (v1, or v2 as the G1 batch stores it). */
    private static ObjectNode surging(boolean v2, int pool) {
        ObjectNode sheet = sheet();
        sheet.withObject("/stress").put("on", 1);
        ObjectNode card = sheet.withArray("loadout").addObject().put("name", "Wild Surge").put("instanceId", "card-1").put("domain", "Sage");
        card.putObject("catalog").put("id", "wild-surge").put("category", "domain-cards");
        sheet.withObject("/resources").put("wild-surge", pool);
        if (v2) {
            JsonNode automation = CONVERTED.get("wild-surge");
            card.set("automation", automation.deepCopy());
            JsonNode definition = null;
            for (JsonNode rule : automation.get("rules"))
                if ("action-use".equals(rule.path("id").asText()))
                    for (JsonNode step : rule.get("steps")) if ("applyEffect".equals(step.path("type").asText())) definition = step.get("effect");
            ObjectNode effect = definition.deepCopy();
            effect.put("id", "surge-1").put("until", definition.path("duration").asText()).put("source", "Wild Surge")
                    .put("sourceActorId", "a1").put("sourceKey", "card-1").putObject("params");
            effect.remove("duration");
            sheet.withArray("effects").add(effect);
        } else {
            card.set("automation", json("{'resources':[{'id':'wild-surge','label':'Wild Surge die','initial':0,'max':7,'resetOn':'rest'}]}"));
            sheet.withArray("effects").add(json("{'id':'surge-1','name':'Wild Surge','kind':'buff','until':'rest','tokenResource':'wild-surge',"
                    + "'surgeResource':'wild-surge','source':'Wild Surge'}"));
        }
        return sheet;
    }

    @Test
    void surgeConsequencesMatchFinishForms() {
        for (int pool : List.of(1, 6, 7, 9)) {
            ObjectNode v1 = surging(false, pool);
            ObjectNode v2 = surging(true, pool);
            List<String> v1Lines = ArcanaSageRules.finishForms(v1, json("{'id':1,'ts':1,'actorId':'a1','label':'Spell','total':9,'source':'action,trait:Knowledge'}"));
            EffectLifecycle.Result result = EffectLifecycle.settle(v2, "a1", FOLDS);
            assertEquals(List.of(), result.problems(), "pool " + pool);
            assertEquals(names(v1), names(v2), "pool " + pool);
            assertEquals(v1.path("stress").path("on").asInt(), v2.path("stress").path("on").asInt(), "pool " + pool);
            assertEquals(v1.path("resources").path("wild-surge").asInt(), v2.path("resources").path("wild-surge").asInt(), "pool " + pool);
            assertEquals(v1Lines, result.reports(), "pool " + pool);
        }
    }

    @Test
    void counterMaxRaisesTheNamedSourcesCounterWhileActive() {
        JsonNode devout = CONVERTED.get("seraph-divine-wielder-specialization");
        assertEquals(2, SourceAutomation.of(devout).v2("classes", "Devout").counterMaximum("feat:Sparing Touch", "source"));
        assertEquals(0, SourceAutomation.of(devout).v2("classes", "Devout").counterMaximum("feat:Sparing Touch", "other"));
        ObjectNode sheet = sheet();
        ObjectNode feature = sheet.withArray("features").addObject().put("name", "Devout").put("instanceId", "feat-1");
        feature.set("automation", devout.deepCopy());
        assertEquals(2, FOLDS.apply(sheet).counterOverride("feat:Sparing Touch", "source"));
        assertEquals(0, FOLDS.apply(sheet).counterOverride("feat:Other", "source"));
        // A vault card is not active, so its override does not count (v1 automationSources reads loadout cards only).
        ObjectNode card = sheet();
        ObjectNode vault = card.withArray("vault").addObject().put("name", "Devout").put("instanceId", "card-1").put("domain", "Splendor");
        vault.set("automation", devout.deepCopy());
        assertEquals(0, FOLDS.apply(card).counterOverride("feat:Sparing Touch", "source"));
    }
}
