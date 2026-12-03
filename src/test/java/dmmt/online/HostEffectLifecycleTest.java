package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.EffectLifecycle;
import dmmt.online.automation.PassiveStatFold;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task G3a: the host's effect lifecycle ({@link EffectLifecycle}, produced by {@link HostEffectLifecycle}) on v2 effects as the
 * batch commit stores them, beside v1's host rules for the same fields ({@code ArcanaSageRules.finishForms},
 * {@code WitchEffects.normalize}): both end or keep the same effects and zero the same resources.
 */
class HostEffectLifecycleTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Function<ObjectNode, PassiveStatFold> FOLDS = sheet -> CharacterSheetRules.lifecycleFold(sheet, 0, Set.of());

    private static ObjectNode json(String text) {
        try {
            return (ObjectNode) MAPPER.readTree(text.replace('\'', '"'));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static ObjectNode sheet() {
        return json("{'name':'Ash','level':1,'proficiency':{'on':1},'traits':[],'hp':{'on':0,'slots':6},'stress':{'on':0,'slots':6},"
                + "'armorTrack':{'on':0,'slots':0},'hope':{'on':2,'slots':6},'features':[],'heritage':[],'loadout':[],'vault':[],"
                + "'activeWeapons':[],'carriedWeapons':[],'inventory':[],'resources':{},'effects':[]}");
    }

    /** A v2 effect instance as AutomationBatch stores an applyEffect: the definition without duration, plus instance fields. */
    private static ObjectNode v2Effect(String id, String name, String extra) {
        return json("{'id':'" + id + "','key':'" + name + "','name':'" + name + "','kind':'buff','until':'manual','stacking':'replaceKey',"
                + "'source':'Card','sourceActorId':'a1','sourceKey':'card-1','params':{}" + (extra.isEmpty() ? "" : "," + extra) + "}");
    }

    private static List<String> names(ObjectNode sheet) {
        List<String> out = new ArrayList<>();
        for (JsonNode effect : sheet.path("effects")) out.add(effect.path("name").asText());
        return out;
    }

    private static ObjectNode roll(String tags) {
        return json("{'id':1,'ts':1,'actorId':'a1','label':'Attack','total':9,'source':'" + tags + "'}");
    }

    private static List<String> afterRoll(ObjectNode sheet, ObjectNode roll) {
        List<String> lines = new ArrayList<>();
        for (EffectLifecycle.Event event : EffectLifecycle.rollEvents(roll))
            for (JsonNode effect : EffectLifecycle.end(sheet, "a1", event, FOLDS).ended()) lines.add(effect.path("name").asText() + " ended.");
        return lines;
    }

    @Test
    void attackAndActionEndsMatchFinishForms() {
        for (String tags : List.of("action,attack,trait:Finesse", "action,trait:Presence", "reaction,trait:Agility", "damage,physicaldamage")) {
            ObjectNode v1 = sheet();
            v1.withArray("effects").add(json("{'id':'c','name':'Cloaked','kind':'buff','endOnAttack':true}"));
            v1.withArray("effects").add(json("{'id':'f','name':'Spectral Form','kind':'buff','endOnAction':true}"));
            ObjectNode v2 = sheet();
            v2.withArray("effects").add(v2Effect("c", "Cloaked", "'ends':[{'event':'attack.made'}]"));
            v2.withArray("effects").add(v2Effect("f", "Spectral Form", "'ends':[{'event':'action.used'}]"));
            List<String> v1Lines = ArcanaSageRules.finishForms(v1, roll(tags));
            List<String> v2Lines = afterRoll(v2, roll(tags));
            assertEquals(names(v1), names(v2), tags);
            assertEquals(Set.copyOf(v1Lines), Set.copyOf(v2Lines), tags);
        }
    }

    @Test
    void maintainOnActionKeepsTheEffectWhenItsOwnOptionWasSelected() {
        for (boolean maintained : List.of(true, false)) {
            String tags = "action,trait:Presence" + (maintained ? ",option:effect:avatar:maintain" : "");
            ObjectNode v1 = sheet();
            v1.withArray("effects").add(json("{'id':'avatar','name':'Avatar of Terror','kind':'buff','maintainOnAction':'maintain'}"));
            ObjectNode v2 = sheet();
            v2.withArray("effects").add(v2Effect("avatar", "Avatar of Terror", "'ends':[{'event':'action.used','unlessOption':'maintain'}]"));
            ArcanaSageRules.finishForms(v1, roll(tags));
            afterRoll(v2, roll(tags));
            assertEquals(names(v1), names(v2), tags);
            assertEquals(maintained, !names(v2).isEmpty());
        }
    }

    @Test
    void dealtDamageEndsTheEffectUnlessItsPreservingOptionWasSelected() {
        ObjectNode sheet = sheet();
        sheet.withArray("effects").add(v2Effect("g", "Nights Glamour", "'ends':[{'event':'damage.dealt','unlessOption':'maintain'}]"));
        sheet.withArray("effects").add(v2Effect("i", "Invisible", "'ends':[{'event':'damage.dealt'}]"));
        afterRoll(sheet, roll("damage,physicaldamage,option:effect:g:maintain"));
        assertEquals(List.of("Nights Glamour"), names(sheet));
        afterRoll(sheet, roll("action,attack"));
        assertEquals(List.of("Nights Glamour"), names(sheet));
        afterRoll(sheet, roll("damage,magicdamage"));
        assertEquals(List.of(), names(sheet));
    }

    @Test
    void conditionsReadTheEventAndCountProgress() {
        ObjectNode sheet = sheet();
        sheet.withArray("effects").add(v2Effect("big", "Big Hit", "'ends':[{'event':'damage.dealt','when':{'expr':'event.damage.amount >= 10 && event.damage.type == \\\"magic\\\"'}}]"));
        sheet.withArray("effects").add(v2Effect("two", "Two Attacks", "'ends':[{'event':'attack.made','count':2}]"));
        afterRoll(sheet, roll("damage,magicdamage"));
        assertEquals(List.of("Big Hit", "Two Attacks"), names(sheet), "a total of 9 keeps it");
        afterRoll(sheet, roll("action,attack"));
        assertEquals(1, sheet.path("effects").path(1).path("endProgress").path("0").asInt());
        ObjectNode big = roll("damage,magicdamage");
        big.put("total", 12);
        afterRoll(sheet, big);
        afterRoll(sheet, roll("action,attack"));
        assertEquals(List.of(), names(sheet));
    }

    @Test
    void markedHpMatchesWitchNormalizeAndAProblemKeepsTheEffect() {
        ObjectNode previous = sheet();
        ObjectNode v1 = sheet();
        v1.withObject("/hp").put("on", 2);
        v1.withArray("effects").add(json("{'id':'p','name':'Potion of Vigilance','kind':'buff','endOnMarkedHp':true}"));
        WitchEffects.normalize(v1, previous);
        ObjectNode v2 = sheet();
        v2.withObject("/hp").put("on", 2);
        v2.withArray("effects").add(v2Effect("p", "Potion of Vigilance", VIGILANCE));
        v2.withArray("effects").add(v2Effect("w", "Vital Ward", WARD));
        v2.withArray("effects").add(v2Effect("s", "Reliable", STANCE));
        v2.withArray("effects").add(v2Effect("x", "Broken", "'ends':[{'event':'hp.marked','when':{'expr':'event.marked.missing'}}]"));
        EffectLifecycle.Result result = EffectLifecycle.end(v2, "a1",
                new EffectLifecycle.Event("hp.marked", Map.of("marked", Map.of("count", 2.0, "damage", false, "stress", 0.0)), List.of()), FOLDS);
        assertEquals(List.of(), names(v1));
        assertEquals(List.of("Vital Ward", "Reliable", "Broken"), names(v2));
        assertEquals(1, result.problems().size());
        assertTrue(result.problems().getFirst().startsWith("Broken: end condition 1"), result.problems().toString());
    }

    /** The live v2 Night's Glamour effect (witch-moon-foundation, released by task L2c) and its archived v1 definition. */
    private static ObjectNode glamour(java.nio.file.Path folder, String id) throws Exception {
        JsonNode catalog = MAPPER.readTree(folder.resolve("classes.json").toFile());
        java.util.ArrayDeque<JsonNode> queue = new java.util.ArrayDeque<>(List.of(catalog));
        while (!queue.isEmpty()) {
            JsonNode node = queue.poll();
            if (node.isObject() && "Night's Glamour".equals(node.path("name").asText()) && node.has("kind")) {
                ObjectNode effect = node.deepCopy();
                if (effect.has("duration")) effect.set("until", effect.remove("duration"));
                return effect.put("id", id);
            }
            node.forEach(queue::add);
        }
        throw new AssertionError("Night's Glamour");
    }

    /**
     * Task L2c: the live Night's Glamour is a v2 instance whose hp.marked end names its maintain option. A saved change that marks HP
     * keeps it when Stress rose too and ends it otherwise, as v1's WitchEffects.normalize; the browser's damage application keeps it
     * when the applied option's tag is passed (the option was chosen) and ends it otherwise.
     */
    @Test
    void liveV2NightsGlamourEndsOnMarkedHpLikeV1UnlessMaintained() throws Exception {
        ObjectNode live = glamour(java.nio.file.Path.of("dmmap-daggerheart"), "g");
        assertEquals("maintain", live.path("ends").path(0).path("unlessOption").asText(), live.toString());
        for (boolean stressRose : new boolean[] { true, false }) {
            ObjectNode previous = sheet();
            ObjectNode v1 = sheet();
            v1.withObject("/hp").put("on", 1);
            if (stressRose) v1.withObject("/stress").put("on", 1);
            v1.withArray("effects").add(glamour(V1Catalogs.directory(), "g"));
            WitchEffects.normalize(v1, previous);
            ObjectNode v2 = sheet();
            v2.withObject("/hp").put("on", 1);
            if (stressRose) v2.withObject("/stress").put("on", 1);
            v2.withArray("effects").add(live.deepCopy());
            EffectLifecycle.Result result = EffectLifecycle.end(v2, "a1", new EffectLifecycle.Event("hp.marked",
                    Map.of("marked", Map.of("count", 1.0, "damage", false, "stress", stressRose ? 1.0 : 0.0)), List.of()), FOLDS);
            assertTrue(result.problems().isEmpty(), result.problems().toString());
            assertEquals(names(v1), names(v2), "Stress rose: " + stressRose);
            assertEquals(stressRose ? List.of("Night's Glamour") : List.of(), names(v2));
        }
        for (boolean maintained : new boolean[] { true, false }) {
            ObjectNode v2 = sheet();
            v2.withArray("effects").add(live.deepCopy());
            EffectLifecycle.end(v2, "a1", new EffectLifecycle.Event("hp.marked",
                    Map.of("marked", Map.of("count", 1.0, "damage", true, "stress", 1.0)),
                    maintained ? List.of("option:effect:g:maintain") : List.of()), FOLDS);
            assertEquals(maintained ? List.of("Night's Glamour") : List.of(), names(v2), "maintained: " + maintained);
        }
    }

    /**
     * Task L2c: "Maintain Glamour" pays a Stress that a Stress-clearing option of the same HP-marking damage clears again, so the
     * saved change marks HP without raising Stress. The browser's hpMaintenance receipt (raised by 1) keeps the v2 Night's Glamour
     * on the host's hp.marked, as it keeps the v1 one in WitchEffects.normalize; without the receipt both end.
     */
    @Test
    void liveV2NightsGlamourKeptByItsMaintenanceReceiptWhenStressWasClearedToo() throws Exception {
        for (boolean receipt : new boolean[] { true, false }) {
            ObjectNode v1Previous = sheet();
            v1Previous.withArray("effects").add(glamour(V1Catalogs.directory(), "g"));
            ObjectNode v1 = v1Previous.deepCopy();
            v1.withObject("/hp").put("on", 1);
            if (receipt) ((ObjectNode) v1.path("effects").get(0)).put("hpMaintenance", 1);
            WitchEffects.normalize(v1, v1Previous);
            ObjectNode v2Previous = sheet();
            v2Previous.withArray("effects").add(glamour(java.nio.file.Path.of("dmmap-daggerheart"), "g"));
            ObjectNode v2 = v2Previous.deepCopy();
            v2.withObject("/hp").put("on", 1);
            if (receipt) ((ObjectNode) v2.path("effects").get(0)).put("hpMaintenance", 1);
            HostEffectLifecycle.afterChange(v2, v2Previous, "a1", Campaign.builder().id("campaign").build());
            assertEquals(names(v1), names(v2), "receipt: " + receipt);
            assertEquals(receipt ? List.of("Night's Glamour") : List.of(), names(v2), "receipt: " + receipt);
        }
    }

    @Test
    void tokenPoolsRequiredEffectsAndWhileResourcesSettleLikeWitchNormalize() {
        String feature = "{'name':'Walk Between Worlds','instanceId':'feat-1','automation':{'rules':[{'id':'resources','trigger':{'type':'passive'},"
                + "'steps':[{'type':'resource','id':'walk','label':'Tokens','initial':0,'pool':'walk','while':{'expr':'hasEffect(\\\"Walk\\\")'}}]}]}}";
        String v1Feature = "{'name':'Walk Between Worlds','automation':{'resources':[{'id':'walk','label':'Tokens','initial':0,'whileEffect':'Walk'}]}}";
        // No effect: v1 zeroes the pool, and so does v2.
        ObjectNode v1 = sheet();
        v1.withArray("features").add(json(v1Feature));
        v1.withObject("/resources").put("walk", 2);
        WitchEffects.normalize(v1, v1.deepCopy());
        ObjectNode v2 = sheet();
        v2.withArray("features").add(json(feature));
        v2.withObject("/resources").put("walk", 2);
        EffectLifecycle.Result settled = EffectLifecycle.settle(v2, "a1", FOLDS);
        assertEquals(List.of(), settled.problems());
        assertEquals(v1.path("resources"), v2.path("resources"));
        assertEquals(List.of("walk"), settled.zeroed());

        // The effect keeps the tokens; it ends with its last token, and so does an effect that requires it.
        v1.withObject("/resources").put("walk", 1);
        v1.withArray("effects").add(json("{'id':'w','name':'Walk','kind':'buff','tokenResource':'walk'}"));
        v2.withObject("/resources").put("walk", 1);
        v2.withArray("effects").add(v2Effect("w", "Walk", "'while':{'expr':'resources[\\\"walk\\\"] > 0'},'automation':{'rules':["
                + "{'id':'pool-bindings','trigger':{'type':'passive'},'steps':[{'type':'bindPool','id':'walk','pool':'walk','access':'read'}]}]}"));
        v2.withArray("effects").add(v2Effect("e", "Echo", "'while':{'expr':'hasEffect(\\\"Walk\\\")'}"));
        WitchEffects.normalize(v1, v1.deepCopy());
        settled = EffectLifecycle.settle(v2, "a1", FOLDS);
        assertEquals(List.of(), settled.problems());
        assertEquals(List.of("Walk"), names(v1));
        assertEquals(List.of("Walk", "Echo"), names(v2));
        assertEquals(1, v2.path("resources").path("walk").asInt());
        v1.withObject("/resources").put("walk", 0);
        v2.withObject("/resources").put("walk", 0);
        WitchEffects.normalize(v1, v1.deepCopy());
        settled = EffectLifecycle.settle(v2, "a1", FOLDS);
        assertEquals(List.of(), names(v1));
        assertEquals(List.of(), names(v2));
        assertEquals(List.of("Walk", "Echo"), settled.ended().stream().map(effect -> effect.path("name").asText()).toList());
    }

    /** A batch storing a v2 effect with lifecycle data: it keeps `ends`, `while` and the token condition on the instance. */
    private static ObjectNode batch(String effect) {
        ObjectNode request = json("{'version':1,'actorId':'hero','rule':'action-use','label':'Use','source':{'key':'f-1','name':'Dodge'},"
                + "'sources':{'f-1':{'expected':null,'kind':'feature','name':'Dodge'}},'operations':[{'type':'applyEffect','holder':'hero',"
                + "'id':'e-1','source':'f-1','params':{},'effect':" + effect + "}]}");
        return request;
    }

    private static Map<String, ObjectNode> heroes() {
        ObjectNode hero = sheet();
        hero.withArray("features").add(json("{'instanceId':'f-1','name':'Dodge'}"));
        return new java.util.LinkedHashMap<>(Map.of("hero", hero));
    }

    @Test
    void batchesStoreLifecycleFieldsThatTheHostReads() {
        Map<String, ObjectNode> sheets = heroes();
        AutomationBatch.apply(batch("{'key':'Hidden','name':'Hidden','kind':'buff','duration':'manual','stacking':'replaceKey',"
                + "'ends':[{'event':'action.used','unlessOption':'keep'}],'while':{'expr':'hasEffect(\\\"Shadow\\\")'},"
                + "'onlineCondition':{'id':'hidden','iconId':'cond_invisible'}}"), "hero", sheets, 0);
        JsonNode stored = sheets.get("hero").path("effects").get(0);
        assertEquals("keep", stored.path("ends").get(0).path("unlessOption").asText());
        assertTrue(stored.has("while"));
        // The host shows the token condition of the stored effect, as for a v1 effect.
        assertEquals(List.of("hidden"), OnlineTokenConditions.actorConditions(sheets.get("hero")).stream()
                .map(dmmt.model.DmProject.TokenCondition::getId).toList());
        // Its while condition settles on the host: without the Shadow effect it ends.
        EffectLifecycle.settle(sheets.get("hero"), "hero", FOLDS);
        assertEquals(List.of(), names(sheets.get("hero")));

        AutomationBatch.Rejection rejection = org.junit.jupiter.api.Assertions.assertThrows(AutomationBatch.Rejection.class, () ->
                AutomationBatch.apply(batch("{'key':'Veil','name':'Veil','kind':'buff','duration':'manual','stacking':'replaceKey',"
                        + "'onlineCondition':{'id':'hidden'}}"), "hero", heroes(), 0));
        assertTrue(rejection.getMessage().contains("built-in condition name"), rejection.getMessage());
    }

    /** The converted end conditions of endOnMarkedHp, endOnMarkedHpCount 2 and a Brawler stance (convert-v1.ts). */
    private static final String VIGILANCE = "'ends':[{'event':'hp.marked','when':{'expr':'event.marked.damage || event.marked.stress == 0'}}]";
    private static final String WARD = "'ends':[{'event':'hp.marked','when':{'expr':'event.marked.damage && event.marked.count >= 2'}}]";
    private static final String STANCE = "'ends':[{'event':'hp.marked','when':{'expr':'event.marked.damage && actor.tracks.hp.marked >= actor.tracks.hp.max'}}]";

    /**
     * A saved sheet change that marks HP, through {@link HostEffectLifecycle#afterChange}, beside v1's host rule
     * ({@code WitchEffects.normalize}: an endOnMarkedHp effect ends unless Stress also rose; nothing else ends): a manual
     * mark with and without Stress, the Vital Ward case (the browser already reported the hit's 1 HP; its 1-HP cost is part of
     * the saved +2), a mark of several HP, and the last HP of a stance.
     */
    @Test
    void savedHpMarksMatchV1HostRulesAndNeverEndCountedOrStanceEffects() {
        Campaign campaign = Campaign.builder().id("campaign").build();
        record Change(String name, int hp, int stress) { }
        for (Change change : List.of(new Change("manual mark, Stress also rose", 1, 1), new Change("manual mark", 1, 0),
                new Change("Vital Ward hit and HP cost", 2, 0), new Change("three HP", 3, 0), new Change("last HP", 6, 0))) {
            ObjectNode previous = sheet();
            ObjectNode v1 = sheet();
            v1.withObject("/hp").put("on", change.hp());
            v1.withObject("/stress").put("on", change.stress());
            v1.withArray("effects").add(json("{'id':'p','name':'Potion of Vigilance','kind':'buff','endOnMarkedHp':true}"));
            v1.withArray("effects").add(json("{'id':'w','name':'Vital Ward','kind':'buff','endOnMarkedHpCount':2}"));
            v1.withArray("effects").add(json("{'id':'s','name':'Reliable','kind':'buff','stance':true}"));
            WitchEffects.normalize(v1, previous);
            ObjectNode v2 = sheet();
            v2.withObject("/hp").put("on", change.hp());
            v2.withObject("/stress").put("on", change.stress());
            v2.withArray("effects").add(v2Effect("p", "Potion of Vigilance", VIGILANCE));
            v2.withArray("effects").add(v2Effect("w", "Vital Ward", WARD));
            v2.withArray("effects").add(v2Effect("s", "Reliable", STANCE));
            assertEquals(List.of(), HostEffectLifecycle.afterChange(v2, previous, "a1", campaign), change.name());
            assertEquals(names(v1), names(v2), change.name());
            assertEquals(change.stress() > 0, names(v2).contains("Potion of Vigilance"), change.name());
            assertTrue(names(v2).containsAll(List.of("Vital Ward", "Reliable")), change.name());
        }
    }

    /** Mirrors g3a-lifecycle.test.ts "zeroes only the active sources' shared pools whose while is false". */
    @Test
    void resourceWhileSettlesOnlyActiveSharedPools() {
        ObjectNode sheet = sheet();
        java.util.function.BiFunction<String, String, ObjectNode> card = (pool, condition) -> json("{'name':'" + pool + "','domain':'Sage',"
                + "'level':1,'recall':0,'type':'Spell','text':'','instanceId':'card-" + pool + "','automation':{'rules':[{'id':'pools',"
                + "'trigger':{'type':'passive'},'steps':[{'type':'resource','id':'" + pool + "','label':'Tokens','initial':0,'pool':'" + pool
                + "','while':{'expr':'" + condition + "'}}]}]}}");
        sheet.withArray("loadout").add(card.apply("walk", "hasEffect(\\\"Walk\\\")"));
        sheet.withArray("loadout").add(card.apply("kept", "true"));
        sheet.withArray("vault").add(card.apply("vaulted", "false"));
        sheet.withObject("/resources").put("walk", 2).put("kept", 3).put("vaulted", 4);
        EffectLifecycle.Result result = EffectLifecycle.settle(sheet, "a1", FOLDS);
        assertEquals(List.of(), result.problems());
        assertEquals(List.of("walk"), result.zeroed());
        assertEquals(json("{'walk':0,'kept':3,'vaulted':4}"), sheet.get("resources"));
    }

    @Test
    void sheetChangesFireMarkedHpOnlyWhenMoreHpIsMarked() {
        ObjectNode previous = sheet();
        ObjectNode sheet = sheet();
        sheet.withArray("effects").add(v2Effect("p", "Potion of Vigilance", "'ends':[{'event':'hp.marked'}]"));
        assertTrue(HostEffectLifecycle.holdsLifecycleData(sheet));
        ArrayNode before = sheet.withArray("effects").deepCopy();
        EffectLifecycle.Result unchanged = EffectLifecycle.end(sheet, "a1",
                new EffectLifecycle.Event("damage.after", Map.of(), List.of()), FOLDS);
        assertEquals(List.of(), unchanged.ended());
        assertEquals(before, sheet.get("effects"));
        sheet.withObject("/hp").put("on", 1);
        EffectLifecycle.end(sheet, "a1", new EffectLifecycle.Event("hp.marked", Map.of("marked", Map.of("count", 1.0)), List.of()), FOLDS);
        assertEquals(List.of(), names(sheet));
        assertEquals(0, previous.path("effects").size());
    }
}
