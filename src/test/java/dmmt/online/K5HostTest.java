package dmmt.online;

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
        armor.set("automation", v2 ? CONVERTED.get(feature).deepCopy() : v1(feature));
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

    /**
     * Every pair of armor states and track values, for even and odd slot counts, in two settings: both states saved as v2 (first
     * save from no previous sheet), and an upgrade, where the stored previous sheet was saved under v1 (v1's effects, no
     * instance IDs on its rows) and the next save is v2. The v2 side runs {@code normalize} then {@code watch}, as the host does.
     */
    @Test
    void watchRulesMatchArmorFeatureRules() {
        try {
            for (int slots : new int[]{4, 5}) {
                SLOTS = slots;
                for (String feature : List.of("Beacon of Despair", "Reinforced", "Last Bastion"))
                    for (boolean upgrade : new boolean[]{false, true})
                        for (Slot from : Slot.values())
                            for (Slot to : Slot.values())
                                for (int fromOn = 0; fromOn <= slots; fromOn++)
                                    for (int toOn = 0; toOn <= slots; toOn++)
                                        compare(feature, upgrade, from, fromOn, to, toOn);
            }
        } finally {
            SLOTS = 4;
        }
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
    void lastBastionEndsWhenAnotherArmorWithAutomationIsEquipped() {
        // The documented difference: v1 ended the effect only when no armor with automation was equipped.
        ObjectNode v1Before = state("Last Bastion", Slot.WORN, SLOTS, false);
        ArmorFeatureRules.normalize(null, v1Before);
        ObjectNode v1 = state("Last Bastion", Slot.NONE, SLOTS, false);
        v1.set("activeArmor", armor("Reinforced", false));
        v1.set("effects", v1Before.get("effects").deepCopy());
        ArmorFeatureRules.normalize(v1Before, v1);
        assertTrue(names(v1).contains("Last Bastion"), "v1 keeps it");
        ObjectNode v2Before = state("Last Bastion", Slot.WORN, SLOTS, true);
        EffectLifecycle.watch(v2Before, null, "a1", FOLDS);
        ObjectNode v2 = state("Last Bastion", Slot.NONE, SLOTS, true);
        ObjectNode other = armor("Reinforced", true);
        other.put("instanceId", "armor-7");
        other.withObject("/catalog").put("id", "k5-other");
        v2.set("activeArmor", other);
        v2.set("effects", v2Before.get("effects").deepCopy());
        ArmorFeatureRules.normalize(v2Before, v2);
        EffectLifecycle.watch(v2, v2Before, "a1", FOLDS);
        assertFalse(names(v2).contains("Last Bastion"), "v2 ends it with its armor");
    }

    @Test
    void anUpgradedRowWithoutAnInstanceIdIsNotAppliedTwice() {
        for (String feature : List.of("Beacon of Despair", "Reinforced")) {
            ObjectNode stored = state(feature, Slot.WORN, SLOTS, false);
            ArmorFeatureRules.normalize(null, stored);
            assertEquals(List.of(feature), names(stored));
            ObjectNode previous = state(feature, Slot.WORN, SLOTS, true);
            previous.set("effects", stored.get("effects").deepCopy());
            stripIds(previous);
            ObjectNode next = state(feature, Slot.WORN, SLOTS, true);
            next.set("effects", stored.get("effects").deepCopy());
            ArmorFeatureRules.normalize(previous, next);
            EffectLifecycle.watch(next, previous, "a1", FOLDS);
            assertEquals(List.of(feature), names(next), feature);
        }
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

    @Test
    void anEffectAppliedByV1SurvivesTheCatalogSwitchAndEndsWithTheState() {
        // v1 added Beacon at half; the entry then became v2: no edge, and v1's normalize keeps the v1 effect while the state holds.
        ObjectNode v1Before = state("Beacon of Despair", Slot.WORN, 2, false);
        ArmorFeatureRules.normalize(null, v1Before);
        assertEquals(List.of("Beacon of Despair"), names(v1Before));
        ObjectNode refreshed = state("Beacon of Despair", Slot.WORN, 2, true);
        refreshed.set("effects", v1Before.get("effects").deepCopy());
        ArmorFeatureRules.normalize(v1Before, refreshed);
        EffectLifecycle.watch(refreshed, v1Before, "a1", FOLDS);
        assertEquals(List.of("Beacon of Despair"), names(refreshed));
        // The state ends: v1's marked removal (kept for a v2 armor only while the state holds) drops the v1 effect.
        ObjectNode cleared = state("Beacon of Despair", Slot.WORN, 1, true);
        cleared.set("effects", refreshed.get("effects").deepCopy());
        ArmorFeatureRules.normalize(refreshed, cleared);
        EffectLifecycle.watch(cleared, refreshed, "a1", FOLDS);
        assertEquals(List.of(), names(cleared));
    }

    @Test
    void anEffectRemovedByHandIsNotAddedAgainWhileTheStateHolds() {
        // The one level-versus-edge difference: v1 re-adds a half/held effect on the next save while its state holds, v2 does not.
        ObjectNode v1Before = state("Beacon of Despair", Slot.WORN, 3, false);
        ArmorFeatureRules.normalize(null, v1Before);
        ObjectNode v1 = state("Beacon of Despair", Slot.WORN, 3, false);
        ArmorFeatureRules.normalize(v1Before, v1);
        assertEquals(List.of("Beacon of Despair"), names(v1), "v1 re-adds it");
        ObjectNode v2Before = state("Beacon of Despair", Slot.WORN, 3, true);
        EffectLifecycle.watch(v2Before, null, "a1", FOLDS);
        v2Before.withArray("effects").removeAll();
        ObjectNode v2 = state("Beacon of Despair", Slot.WORN, 3, true);
        EffectLifecycle.watch(v2, v2Before, "a1", FOLDS);
        assertEquals(List.of(), names(v2), "v2 reacts to the transition only");
    }
}
