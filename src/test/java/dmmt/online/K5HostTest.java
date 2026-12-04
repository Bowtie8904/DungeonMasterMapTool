package dmmt.online;

import dmmt.online.automation.TestTexts;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.EffectLifecycle;
import dmmt.online.automation.PassiveStatFold;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Task K5 on the host: the host-applied watch rules of the converted Beacon of Despair, Reinforced and Last Bastion
 * ({@link EffectLifecycle#watch}) against v1's {@link ArmorFeatureRules#normalize}, over every pair of armor states and Armor
 * track values. The converted automation comes from {@code k5-conversions.json}, which the browser writes from the converter
 * output of the real catalog entries.
 */
class K5HostTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Function<ObjectNode, PassiveStatFold> FOLDS = sheet -> CharacterSheetRules.lifecycleFold(sheet, 0, Set.of());
    private static final JsonNode CONVERTED;
    private static int SLOTS = 4;

    static {
        try (InputStream in = K5HostTest.class.getResourceAsStream("/daggerheart/automation-v2/k5-conversions.json")) {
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

    /** The v1 definitions of the three effects, as the catalog holds them (Last Bastion's mitigation is not converted yet). */
    private static ObjectNode v1(String feature) {
        return switch (feature) {
            case "Beacon of Despair" -> json("{'armorHalfEffect':{'name':'Beacon of Despair','kind':'debuff','until':'manual','text':'x'}}");
            case "Reinforced" -> json("{'armorFullHeldEffect':{'name':'Reinforced','kind':'buff','until':'manual','text':'x',"
                    + "'modifiers':[{'stat':'thresholds','value':2,'armorFull':true}]}}");
            default -> json("{'armorFullEffect':{'name':'Last Bastion','kind':'buff','until':'scene','text':'x'}}");
        };
    }

    private static ObjectNode armor(String feature, boolean v2) {
        ObjectNode armor = json("{'name':'" + feature + " Armor','instanceId':'armor-1','score':5,'major':11,'severe':27,'tier':3,"
                + "'catalog':{'id':'k5-armor','category':'armor'}}");
        // Task TX2b: the pinned conversion carries no names, so its rules get their required texts here.
        armor.set("automation", v2 ? TestTexts.filled(CONVERTED.get(feature), feature + " Armor") : v1(feature));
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

    private enum Slot { WORN, CARRIED, OTHER, NONE }

    private static ObjectNode state(String feature, Slot slot, int on, boolean v2) {
        ObjectNode sheet = json("{'name':'Ash','level':1,'proficiency':{'on':1},'traits':[],'hp':{'on':0,'slots':6},'stress':{'on':0,'slots':6},"
                + "'armorTrack':{'on':" + on + ",'slots':" + SLOTS + "},'hope':{'on':2,'slots':6},'features':[],'heritage':[],'loadout':[],'vault':[],"
                + "'activeWeapons':[],'carriedWeapons':[],'carriedArmor':[],'inventory':[],'resources':{},'effects':[],"
                + "'className':'Seraph','subclass':'','ancestry':'Human','community':'Loreborne'}");
        switch (slot) {
            case WORN -> sheet.set("activeArmor", armor(feature, v2));
            case CARRIED -> sheet.withArray("carriedArmor").add(armor(feature, v2));
            case OTHER -> sheet.set("activeArmor", plain());
            case NONE -> { }
        }
        return sheet;
    }

    /** An effect as the comparison reads it: its name, kind and lifetime (v1 and v2 store different ids and automation). */
    private static List<String> contents(JsonNode sheet) {
        List<String> out = new ArrayList<>();
        for (JsonNode effect : sheet.path("effects"))
            out.add(effect.path("name").asText() + "/" + effect.path("kind").asText() + "/" + effect.path("until").asText());
        return out;
    }

    private static void stripIds(ObjectNode sheet) {
        if (sheet.path("activeArmor") instanceof ObjectNode active) active.remove("instanceId");
        for (JsonNode armor : sheet.path("carriedArmor")) ((ObjectNode) armor).remove("instanceId");
    }

    private static void compare(String feature, boolean upgrade, Slot from, int fromOn, Slot to, int toOn) {
        String at = feature + (upgrade ? " (upgrade) " : " ") + SLOTS + " slots " + from + "/" + fromOn + " -> " + to + "/" + toOn;
        ObjectNode v1Before = state(feature, from, fromOn, false);
        ObjectNode v2Before = state(feature, from, fromOn, true);
        ArmorFeatureRules.normalize(null, v1Before);
        if (upgrade) {
            v2Before.set("effects", v1Before.get("effects").deepCopy());
            stripIds(v2Before);
        } else {
            ArmorFeatureRules.normalize(null, v2Before);
            EffectLifecycle.watch(v2Before, null, "a1", FOLDS);
            assertEquals(contents(v1Before), contents(v2Before), at + " first save");
        }
        ObjectNode v1 = state(feature, to, toOn, false);
        ObjectNode v2 = state(feature, to, toOn, true);
        v1.set("effects", v1Before.get("effects").deepCopy());
        v2.set("effects", v2Before.get("effects").deepCopy());
        ArmorFeatureRules.normalize(v1Before, v1);
        ArmorFeatureRules.normalize(v2Before, v2);
        EffectLifecycle.Result result = EffectLifecycle.watch(v2, v2Before, "a1", FOLDS);
        assertEquals(List.of(), result.problems(), at);
        assertEquals(contents(v1), contents(v2), at);
        if (feature.equals("Reinforced") && !upgrade)
            assertEquals(to == Slot.WORN && toOn == SLOTS ? 2.0 : 0.0, FOLDS.apply(v2).total(List.of("thresholds")), at);
    }

    @Test
    void lastBastionIsNotRecreatedWhileTheTrackStaysFull() {
        ObjectNode full = state("Last Bastion", Slot.WORN, SLOTS, true);
        EffectLifecycle.watch(full, state("Last Bastion", Slot.WORN, SLOTS - 1, true), "a1", FOLDS);
        assertEquals(List.of("Last Bastion"), names(full));
        ObjectNode ended = full.deepCopy();
        ended.withArray("effects").removeAll();
        EffectLifecycle.watch(ended, full, "a1", FOLDS);
        assertEquals(List.of(), names(ended), "ending the effect while still full does not recreate it, as in v1");
        assertEquals("scene", full.path("effects").path(0).path("until").asText());
    }

    @Test
    void theAppliedEffectHasTheBatchShapeAndHoldsOnlyWhileTheStateHolds() {
        ObjectNode half = state("Reinforced", Slot.WORN, SLOTS, true);
        EffectLifecycle.watch(half, state("Reinforced", Slot.WORN, SLOTS - 1, true), "a1", FOLDS);
        JsonNode effect = half.path("effects").path(0);
        assertEquals("Reinforced", effect.path("key").asText());
        assertEquals("armor-1", effect.path("sourceKey").asText());
        assertTrue(effect.path("id").asText().startsWith("watch-"));
        assertEquals(2.0, FOLDS.apply(half).total(List.of("thresholds")), "the stored instance folds like any applied effect");
        ObjectNode cleared = state("Reinforced", Slot.WORN, SLOTS - 1, true);
        cleared.set("effects", half.get("effects").deepCopy());
        EffectLifecycle.watch(cleared, half, "a1", FOLDS);
        assertEquals(List.of(), names(cleared));
    }

}
