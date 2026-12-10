package dmmt.online;

import dmmt.testkit.Sheets;
import dmmt.online.automation.TestTexts;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SourceAutomation;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static dmmt.testkit.Json.obj;

/**
 * Per-roll claims of after-roll rules, the host check of the trigger audience and scope, and the sheet-derived roll
 * identity. Claims are kept in the roll's `featureUses` (once per roll, exclusive groups, repeatable triggers, the
 * once-per-effect claim of an actor-wide group); a repeated, duplicate or stale batch is rejected and changes nothing.
 */
class AutomationBatchClaimsTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static ObjectNode roll(String actorId) {
        return obj("""
                {"id":7,"ts":70,"type":"roll","kind":"duality","actorId":"%s","fromId":"p1","expression":"1d12+1d12+2",
                 "rolls":[9,4],"total":15,"outcome":"hope","source":"attack,action","weapon":"Blade",
                 "breakdown":[{"label":"Hope die","expression":"1d12","rolls":[9],"total":9},
                              {"label":"Fear die","expression":"1d12","rolls":[4],"total":4},
                              {"label":"Modifier","expression":"2","rolls":[],"total":2}]}""".formatted(actorId));
    }

    private static SourceAutomation.V2 rules(String... rules) {
        return SourceAutomation.of(TestTexts.filled(obj("{\"rules\":[" + String.join(",", rules) + "]}"), "Trick")).v2("classes", "Trick");
    }

    private static String rule(String id, String triggerExtra, String steps) {
        return "{\"id\":\"" + id + "\",\"label\":\"Trick\",\"trigger\":{\"type\":\"roll\",\"phase\":\"after\",\"on\":\"any\","
                + "\"activation\":\"optional\"" + triggerExtra + "},\"steps\":" + steps + "}";
    }

    private static final String SPEND = "[{\"type\":\"spend\",\"resource\":{\"track\":\"hope\"},\"amount\":1}]";

    private static ObjectNode request(String actor, String source, String ruleId, JsonNode roll) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", actor).put("rule", ruleId).put("label", "Trick");
        request.putObject("source").put("key", source).put("name", "Trick");
        request.putObject("sources").putObject(source).putNull("expected").put("kind", "feature").put("name", "Trick");
        request.putArray("operations").add(obj("{\"type\":\"spend\",\"resource\":{\"resource\":{\"actor\":\"" + actor
                + "\",\"track\":\"hope\"}},\"amount\":1,\"before\":3,\"after\":2}"));
        ObjectNode reference = request.putObject("roll").put("id", 7).put("ts", 70);
        reference.set("rolls", roll.path("rolls").deepCopy());
        reference.set("total", roll.path("total").deepCopy());
        return request;
    }

    private static ObjectNode sheet() {
        return Sheets.blank().feature("f1", "Trick").feature("f2", "Trick").track("hope", 3, 6).build();
    }

    private static ObjectNode identity(String slot, String source) {
        ObjectNode weapon = MAPPER.createObjectNode().put("name", "Blade").put("range", "Melee").put("damageType", "phy").put("own", true);
        if (slot != null) weapon.put("slot", slot);
        if (source != null) weapon.put("source", source);
        ObjectNode out = MAPPER.createObjectNode();
        out.set("weapon", weapon);
        return out;
    }

    /** Applies the batch to a copy of `posted` and returns the changed roll; the caller's roll is never changed. */
    private static ObjectNode apply(ObjectNode request, String actor, ObjectNode posted, SourceAutomation.V2 rules, JsonNode identity) {
        Map<String, ObjectNode> sheets = new java.util.LinkedHashMap<>();
        sheets.put(actor, sheet());
        return AutomationBatch.apply(request, actor, sheets, 0, new AutomationBatch.PostedRoll(posted.deepCopy(), rules, 100, new Random(1),
                posted.path("actorId").asText(), identity)).postedRoll();
    }

    private static int status(Runnable action) {
        return assertThrows(AutomationBatch.Rejection.class, action::run).status();
    }

    @Test
    void claimsARuleOncePerRollAndRejectsARepeatedOrDuplicateBatchUnchanged() {
        SourceAutomation.V2 once = rules(rule("r", "", SPEND));
        ObjectNode posted = roll("hero");
        ObjectNode claimed = apply(request("hero", "f1", "r", posted), "hero", posted, once, identity("primary", null));
        assertEquals("[\"hero:v2:f1:r\"]", claimed.path("featureUses").toString());
        // The stored roll now carries the claim; a repeat (or a duplicate delivery of the same request) is rejected.
        assertEquals(409, status(() -> apply(request("hero", "f1", "r", claimed), "hero", claimed, once, identity("primary", null))));
        // Claims are per source/rule: another rule of the source, and the same rule of another source, are still free.
        SourceAutomation.V2 two = rules(rule("r", "", SPEND), rule("s", "", SPEND));
        assertEquals("[\"hero:v2:f1:r\",\"hero:v2:f1:s\"]",
                apply(request("hero", "f1", "s", claimed), "hero", claimed, two, identity(null, null)).path("featureUses").toString());
        assertEquals("[\"hero:v2:f1:r\",\"hero:v2:f2:r\"]",
                apply(request("hero", "f2", "r", claimed), "hero", claimed, once, identity(null, null)).path("featureUses").toString());
        // Leftover version-1 claims (`actor:key:id`) on the same roll are kept and never collide with these claims.
        ObjectNode mixed = roll("hero");
        mixed.putArray("featureUses").add("hero:feat:Trick:r");
        assertEquals("[\"hero:feat:Trick:r\",\"hero:v2:f1:r\"]",
                apply(request("hero", "f1", "r", mixed), "hero", mixed, once, identity(null, null)).path("featureUses").toString());
    }

    @Test
    void repeatableRulesTakeNoClaimAndGroupsAreExclusive() {
        SourceAutomation.V2 repeatable = rules(rule("r", ",\"repeatable\":true", SPEND));
        ObjectNode posted = roll("hero");
        ObjectNode first = apply(request("hero", "f1", "r", posted), "hero", posted, repeatable, identity(null, null));
        assertFalse(first.has("featureUses") && first.path("featureUses").size() > 0);
        apply(request("hero", "f1", "r", first), "hero", first, repeatable, identity(null, null));

        SourceAutomation.V2 group = rules(rule("hope", ",\"group\":\"brace\"", SPEND), rule("fear", ",\"group\":\"brace\"", SPEND));
        ObjectNode grouped = apply(request("hero", "f1", "hope", posted), "hero", posted, group, identity(null, null));
        assertEquals("[\"hero:v2:f1:hope\",\"hero:v2:f1:group:brace\"]", grouped.path("featureUses").toString());
        var error = assertThrows(AutomationBatch.Rejection.class,
                () -> apply(request("hero", "f1", "fear", grouped), "hero", grouped, group, identity(null, null)));
        assertEquals("Another choice from this feature was already used on that roll.", error.getMessage());
        // A source-scoped group of another source is independent; an actor-scoped group spans the character's sources.
        apply(request("hero", "f2", "fear", grouped), "hero", grouped, group, identity(null, null));
        SourceAutomation.V2 actorGroup = rules(rule("hope", ",\"group\":\"Contacts\",\"groupScope\":\"actor\"", SPEND));
        ObjectNode effectClaim = apply(request("hero", "f1", "hope", posted), "hero", posted, actorGroup, identity(null, null));
        assertEquals("[\"hero:v2:f1:hope\",\"hero:v2:group:Contacts\"]", effectClaim.path("featureUses").toString());
        assertEquals(409, status(() -> apply(request("hero", "f2", "hope", effectClaim), "hero", effectClaim, actorGroup, identity(null, null))));
    }

    @Test
    void checksTheAudienceAgainstTheRollingCharacter() {
        String ally = ",\"audience\":\"ally\"";
        ObjectNode heroRoll = roll("hero");
        SourceAutomation.V2 allyRule = rules(rule("r", ally, SPEND));
        assertEquals("[\"friend:v2:f1:r\"]",
                apply(request("friend", "f1", "r", heroRoll), "friend", heroRoll, allyRule, identity(null, null)).path("featureUses").toString());
        assertEquals(403, status(() -> apply(request("hero", "f1", "r", heroRoll), "hero", heroRoll, allyRule, identity(null, null))));
        SourceAutomation.V2 anyRule = rules(rule("r", ",\"audience\":\"any\"", SPEND));
        apply(request("hero", "f1", "r", heroRoll), "hero", heroRoll, anyRule, identity(null, null));
        apply(request("friend", "f1", "r", heroRoll), "friend", heroRoll, anyRule, identity(null, null));
        assertEquals(403, status(() -> apply(request("friend", "f1", "r", heroRoll), "friend", heroRoll, rules(rule("r", "", SPEND)), identity(null, null))));
        // An ally rule can change another character's roll in chat (Support Tank rerolls the ally's Hope die).
        SourceAutomation.V2 reroll = rules(rule("r", ally, "[{\"type\":\"dualityDice\",\"operation\":\"reroll\",\"die\":\"hope\"}]"));
        ObjectNode request = request("friend", "f1", "r", heroRoll);
        request.putArray("operations").add(obj("{\"type\":\"dualityDice\",\"source\":\"f1\",\"operation\":\"reroll\",\"die\":\"hope\"}"));
        ObjectNode changed = apply(request, "friend", heroRoll, reroll, identity(null, null));
        assertTrue(changed.path("breakdown").get(0).has("notes"));
    }

    @Test
    void checksTheTriggerWeaponClassifiersAgainstTheRollIdentity() {
        ObjectNode posted = roll("hero");
        SourceAutomation.V2 arrows = rules(rule("r", ",\"weaponClassifiers\":[\"arrows\",\"bolts\"]", SPEND));
        ObjectNode bow = identity("primary", null);
        bow.with("weapon").putArray("classifiers").add("ammunition").add("arrows");
        apply(request("hero", "f1", "r", posted), "hero", posted, arrows, bow);
        // Classifiers never imply each other: ammunition alone is no arrow; a weapon without classifiers matches nothing.
        ObjectNode sling = identity("primary", null);
        sling.with("weapon").putArray("classifiers").add("ammunition");
        assertEquals(403, status(() -> apply(request("hero", "f1", "r", posted), "hero", posted, arrows, sling)));
        assertEquals(403, status(() -> apply(request("hero", "f1", "r", posted), "hero", posted, arrows, identity("primary", null))));
    }

    @Test
    void derivesTheWeaponClassifiersOfTheRollIdentity() {
        ObjectNode sheet = MAPPER.createObjectNode();
        ObjectNode bow = sheet.putArray("activeWeapons").addObject().put("name", "Bow").put("slot", "Primary").put("range", "Far")
                .put("damageType", "phys").put("instanceId", "w1");
        bow.putArray("classifiers").add("arrows").add("ammunition");
        assertEquals("[\"arrows\",\"ammunition\"]",
                RollIdentity.derive(sheet, obj("{\"weapon\":\"Bow\",\"source\":\"damage\"}"), Set.of()).path("weapon").path("classifiers").toString());
        // Spell damage names no own weapon slot, and so carries no classifiers.
        assertFalse(RollIdentity.derive(sheet, obj("{\"weapon\":\"Bow\",\"source\":\"damage,spelldamage\"}"), Set.of())
                .path("weapon").has("classifiers"));
    }

    @Test
    void checksTheTriggerScopeAgainstTheRollIdentity() {
        ObjectNode posted = roll("hero");
        for (String[] scope : new String[][] {{"anyWeapon", "primary"}, {"primaryWeapon", "primary"}, {"secondaryWeapon", "secondary"}}) {
            SourceAutomation.V2 scoped = rules(rule("r", ",\"scope\":\"" + scope[0] + "\"", SPEND));
            apply(request("hero", "f1", "r", posted), "hero", posted, scoped, identity(scope[1], null));
            assertEquals(403, status(() -> apply(request("hero", "f1", "r", posted), "hero", posted, scoped, identity(null, null))), scope[0]);
        }
        assertEquals(403, status(() -> apply(request("hero", "f1", "r", posted), "hero", posted,
                rules(rule("r", ",\"scope\":\"secondaryWeapon\"", SPEND)), identity("primary", null))));
        SourceAutomation.V2 source = rules(rule("r", ",\"scope\":\"sourceWeapon\"", SPEND));
        apply(request("hero", "f1", "r", posted), "hero", posted, source, identity("primary", "f1"));
        assertEquals(403, status(() -> apply(request("hero", "f1", "r", posted), "hero", posted, source, identity("primary", "f2"))));
        // An ally's weapon is never the source weapon of the holder's own source.
        SourceAutomation.V2 allySource = rules(rule("r", ",\"audience\":\"ally\",\"scope\":\"sourceWeapon\"", SPEND));
        assertEquals(403, status(() -> apply(request("friend", "f1", "r", posted), "friend", posted, allySource, identity("primary", "f1"))));
    }

    @Test
    void derivesTheThrownRollIdentityFromActiveOrCarriedThrowableWeapons() {
        ObjectNode sheet = MAPPER.createObjectNode();
        sheet.putArray("activeWeapons").addObject().put("name", "Knife").put("slot", "Primary").put("range", "Melee")
                .put("damageType", "phys").put("instanceId", "w1").put("throwable", true);
        // The throw's attack: the weapon is still equipped; a thrown attack reports Very Close range.
        assertEquals(obj("{\"weapon\":{\"name\":\"Knife\",\"range\":\"Very Close\",\"damageType\":\"phys\",\"own\":true,\"slot\":\"primary\",\"source\":\"w1\"}}"),
                RollIdentity.derive(sheet, obj("{\"weapon\":\"Knife\",\"source\":\"attack,trait:Finesse,action,thrown\"}"), Set.of()));
        // Its damage, after the throw moved the weapon to carried equipment.
        sheet.set("carriedWeapons", sheet.remove("activeWeapons"));
        sheet.putArray("activeWeapons");
        assertEquals(obj("{\"weapon\":{\"name\":\"Knife\",\"range\":\"Very Close\",\"damageType\":\"phys\",\"own\":true,\"slot\":\"primary\",\"source\":\"w1\"}}"),
                RollIdentity.derive(sheet, obj("{\"weapon\":\"Knife\",\"source\":\"damage,thrown\"}"), Set.of()));
        // An unthrown roll, or a carried weapon without the flag, is not found among carried weapons.
        assertFalse(RollIdentity.derive(sheet, obj("{\"weapon\":\"Knife\",\"source\":\"damage\"}"), Set.of()).path("weapon").path("own").asBoolean());
        ((ObjectNode) sheet.path("carriedWeapons").get(0)).remove("throwable");
        assertFalse(RollIdentity.derive(sheet, obj("{\"weapon\":\"Knife\",\"source\":\"damage,thrown\"}"), Set.of()).path("weapon").path("own").asBoolean());
    }

    @Test
    void derivesTheRollIdentityFromTheRollersSheet() {
        ObjectNode sheet = MAPPER.createObjectNode();
        ArrayNode weapons = sheet.putArray("activeWeapons");
        weapons.addObject().put("name", "Blade").put("slot", "Primary").put("range", "Melee").put("damageType", "phy").put("instanceId", "w1")
                .set("automation", obj("{\"rules\":[{\"id\":\"thrown\",\"trigger\":{\"type\":\"passive\"},\"steps\":[{\"type\":\"weaponProfile\","
                        + "\"label\":\"Thrown\",\"trait\":\"Finesse\",\"range\":\"Close\",\"damageType\":\"magic\",\"damage\":{\"count\":1,\"sides\":6}}]}]}"));
        weapons.addObject().put("name", "Dagger").put("slot", "Secondary").put("range", "Melee").put("damageType", "phy").put("instanceId", "w2");
        sheet.putObject("companion").put("name", "Rook").put("attack", "Bite").put("range", "Melee").put("damageType", "phy");
        sheet.putArray("loadout").addObject().put("name", "Book of Ava").put("domain", "Codex").putObject("catalog").put("id", "book-of-ava");
        ((ObjectNode) sheet.path("loadout").get(0)).putArray("spells").addObject().put("name", "Power Push");

        assertEquals(obj("{\"weapon\":{\"name\":\"Blade\",\"range\":\"Melee\",\"damageType\":\"phy\",\"own\":true,\"slot\":\"primary\",\"source\":\"w1\"}}"),
                RollIdentity.derive(sheet, obj("{\"weapon\":\"Blade\",\"source\":\"attack,action\"}"), Set.of()));
        assertEquals(obj("{\"weapon\":{\"name\":\"Blade\",\"range\":\"Close\",\"damageType\":\"magic\",\"own\":true,\"slot\":\"primary\",\"source\":\"w1\"}}"),
                RollIdentity.derive(sheet, obj("{\"weapon\":\"Blade\",\"source\":\"attack,action,weaponProfile:Thrown\"}"), Set.of()));
        assertEquals("secondary", RollIdentity.derive(sheet, obj("{\"weapon\":\"Dagger\",\"source\":\"damage\"}"), Set.of()).path("weapon").path("slot").asText());
        assertEquals(obj("{\"weapon\":{\"name\":\"Rook: Bite\",\"range\":\"Melee\",\"damageType\":\"phy\",\"own\":false}}"),
                RollIdentity.derive(sheet, obj("{\"weapon\":\"Rook: Bite\",\"source\":\"attack,companion\"}"), Set.of()));
        assertEquals(obj("{\"weapon\":{\"name\":\"Power Push\",\"range\":\"\",\"damageType\":\"phys\",\"own\":false},\"spellCard\":{\"id\":\"book-of-ava\",\"domain\":\"Codex\"}}"),
                RollIdentity.derive(sheet, obj("{\"weapon\":\"Power Push\",\"source\":\"damage,spelldamage,card:Power Push\"}"), Set.of()));
        // An own weapon on a spell damage roll has no slot, as RollMeta has no weapon there.
        assertFalse(RollIdentity.derive(sheet, obj("{\"weapon\":\"Blade\",\"source\":\"damage,spelldamage\"}"), Set.of()).path("weapon").has("slot"));
        assertEquals(obj("{}"), RollIdentity.derive(sheet, obj("{\"source\":\"action\"}"), Set.of()));
        // A generated weapon on the sheet reports its own range and damage type but is not own (browser `selectedWeapon`).
        ((ArrayNode) sheet.path("activeWeapons")).addObject().put("name", "Claws").put("slot", "Primary").put("range", "Melee")
                .put("damageType", "magic").put("generated", "feature");
        assertEquals(obj("{\"weapon\":{\"name\":\"Claws\",\"range\":\"Melee\",\"damageType\":\"magic\",\"own\":false}}"),
                RollIdentity.derive(sheet, obj("{\"weapon\":\"Claws\",\"source\":\"attack,action\"}"), Set.of()));
        // A Copycat borrowed card counts only while its source actor is enabled (`copiedCardAvailable`).
        ObjectNode copycat = ((ArrayNode) sheet.path("loadout")).addObject().put("name", "Copycat").put("domain", "Midnight");
        copycat.putObject("catalog").put("id", "copycat");
        ObjectNode borrowed = copycat.putObject("borrowedCard").put("sourceActorId", "lender");
        borrowed.putObject("card").put("name", "Rally").put("domain", "Valor").putObject("catalog").put("id", "rally");
        JsonNode rally = obj("{\"source\":\"spellcast,action,card:Copycat/Rally\"}");
        assertEquals("{\"id\":\"rally\",\"domain\":\"Valor\"}", RollIdentity.derive(sheet, rally, Set.of()).path("spellCard").toString());
        assertFalse(RollIdentity.derive(sheet, rally, Set.of("lender")).has("spellCard"));
    }

    /**
     * An effect without a key (a leftover version-1 effect); the runtime reads its name as the key (dispatch.ts), so a removal
     * or a `replaceKey` replacement of a same-named keyless effect names the effect by its name, and the host applies it rather
     * than rejecting it as changed. Intended: replaceKey replaces a keyless effect by name.
     */
    @Test
    void removesAKeylessEffectByItsNameAsTheRuntimeKeysIt() {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "hero").put("rule", "act").put("label", "Trick");
        request.putObject("source").put("key", "f1").put("name", "Trick");
        request.putObject("sources").putObject("f1").putNull("expected").put("kind", "feature").put("name", "Trick");
        request.putArray("operations").addObject().put("type", "removeEffect").put("holder", "hero").put("id", "e1").put("key", "Rally")
                .put("reason", "replaced");
        java.util.function.Function<String, Map<String, ObjectNode>> sheets = name -> {
            ObjectNode sheet = sheet();
            sheet.putArray("effects").addObject().put("id", "e1").put("name", name).put("kind", "buff").put("until", "manual");
            Map<String, ObjectNode> map = new java.util.LinkedHashMap<>();
            map.put("hero", sheet);
            return map;
        };
        Map<String, ObjectNode> replaced = sheets.apply("Rally");
        AutomationBatch.apply(request, "hero", replaced, 0);
        assertEquals(0, replaced.get("hero").path("effects").size());
        Map<String, ObjectNode> other = sheets.apply("Other");
        assertEquals(409, status(() -> AutomationBatch.apply(request, "hero", other, 0)));
        assertEquals(1, other.get("hero").path("effects").size());
    }

    /** Multi-run batches carry several runs: each after-roll run claims the roll by its own source and rule, into one featureUses list. */
    @Test
    void claimsEachAfterRollRunOfAMultiRunBatch() {
        SourceAutomation.V2 rules = rules(rule("hope", ",\"group\":\"g\"", SPEND), rule("fear", ",\"group\":\"g\"", SPEND), rule("other", "", SPEND),
                "{\"id\":\"act\",\"label\":\"Act\",\"trigger\":{\"type\":\"action\"},\"steps\":" + SPEND + "}");
        java.util.function.BiFunction<String, String[], ObjectNode> batch = (first, rest) -> {
            ObjectNode request = request("hero", "f1", first, roll("hero"));
            ArrayNode operations = request.putArray("operations");
            ArrayNode runs = request.putArray("runs");
            int hope = 3;
            for (String id : java.util.stream.Stream.concat(java.util.stream.Stream.of(first), java.util.Arrays.stream(rest)).toList()) {
                operations.add(obj("{\"type\":\"spend\",\"resource\":{\"resource\":{\"actor\":\"hero\",\"track\":\"hope\"}},\"amount\":1,\"before\":"
                        + hope + ",\"after\":" + (hope - 1) + "}"));
                hope--;
                runs.addObject().put("source", "f1").put("rule", id).put("operations", 1);
            }
            return request;
        };
        ObjectNode posted = roll("hero");
        // A workflow run that is not an after-roll rule claims nothing; the after-roll runs each claim the roll.
        assertEquals("[\"hero:v2:f1:hope\",\"hero:v2:f1:group:g\",\"hero:v2:f1:other\"]",
                apply(batch.apply("act", new String[] {"hope", "other"}), "hero", posted, rules, identity(null, null)).path("featureUses").toString());
        // Two runs of one batch that share a claim group (or the same rule) reject the whole batch.
        assertEquals(409, status(() -> apply(batch.apply("hope", new String[] {"fear"}), "hero", posted, rules, identity(null, null))));
        assertEquals(409, status(() -> apply(batch.apply("other", new String[] {"other"}), "hero", posted, rules, identity(null, null))));
        // A batch with an after-roll run must name the roll, even when its first (workflow) run is an action.
        ObjectNode unnamed = batch.apply("act", new String[] {"other"});
        unnamed.remove("roll");
        Map<String, ObjectNode> sheets = new java.util.LinkedHashMap<>();
        sheets.put("hero", sheet());
        assertEquals(400, status(() -> AutomationBatch.apply(unnamed, "hero", sheets, 0, null, Set.of(), (card, spell) -> false, key -> rules)));
    }

    @Test
    void rejectsAnAfterRollRuleBatchThatDoesNotNameItsRoll() {
        SourceAutomation.V2 rules = rules(rule("r", "", SPEND),
                "{\"id\":\"act\",\"label\":\"Act\",\"trigger\":{\"type\":\"action\"},\"steps\":" + SPEND + "}");
        ObjectNode unnamed = request("hero", "f1", "r", roll("hero"));
        unnamed.remove("roll");
        Map<String, ObjectNode> sheets = new java.util.LinkedHashMap<>();
        sheets.put("hero", sheet());
        var error = assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(unnamed, "hero", sheets, 0, null, Set.of(), (card, spell) -> false, key -> rules));
        assertEquals(400, error.status());
        assertEquals("An after-roll rule must name the roll in chat it reacts to.", error.getMessage());
        assertEquals(3, sheets.get("hero").path("hope").path("on").asInt());
        // An action rule's batch needs no roll.
        ObjectNode action = request("hero", "f1", "act", roll("hero"));
        action.remove("roll");
        AutomationBatch.apply(action, "hero", sheets, 0, null, Set.of(), (card, spell) -> false, key -> rules);
    }

    @Test
    void appendsTheUsedOptionsOfAnAfterRollBatchToTheRollInChat() {
        SourceAutomation.V2 repeatable = rules(rule("r", ",\"repeatable\":true", SPEND));
        ObjectNode posted = roll("hero");
        posted.putArray("usedOptions").addObject().put("name", "Heartseeker Arrow");
        ObjectNode request = request("hero", "f1", "r", posted);
        request.putArray("usedOptions").add(obj("""
                {"name":"Trick","costs":[{"kind":"hope","amount":1}],"rollSource":{"name":"Trick","text":"Rules","source":"Class"}}"""));
        ObjectNode used = apply(request, "hero", posted, repeatable, identity(null, null));
        assertEquals("[{\"name\":\"Heartseeker Arrow\"},{\"name\":\"Trick\",\"costs\":[{\"kind\":\"hope\",\"amount\":1}],"
                + "\"rollSource\":{\"name\":\"Trick\",\"text\":\"Rules\",\"source\":\"Class\"}}]", used.path("usedOptions").toString());
        // An unknown cost kind, or used options without the roll they were used on, reject the batch.
        ObjectNode unknown = request("hero", "f1", "r", posted);
        unknown.putArray("usedOptions").add(obj("{\"name\":\"Trick\",\"costs\":[{\"kind\":\"gold\",\"amount\":1}]}"));
        assertEquals(400, status(() -> apply(unknown, "hero", posted, repeatable, identity(null, null))));
        ObjectNode unnamed = request("hero", "f1", "r", posted);
        unnamed.putArray("usedOptions").add(obj("{\"name\":\" \"}"));
        assertEquals(400, status(() -> apply(unnamed, "hero", posted, repeatable, identity(null, null))));
    }
}
