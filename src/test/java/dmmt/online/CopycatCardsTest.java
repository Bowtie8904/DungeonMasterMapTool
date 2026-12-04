package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CopycatCardsTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    /** A card that borrows: its automation has a borrowCard step in an action rule. */
    private static final String BORROWING_AUTOMATION = """
            {"rules":[{"id":"use","trigger":{"type":"action"},"steps":[{"type":"borrowCard","prompt":"Choose","maxLevel":8,"as":"copied"}]}]}""";

    private ObjectNode borrower() throws Exception {
        return (ObjectNode) JSON.readTree("""
                {"traits":[{"name":"Presence","mod":2,"spellcast":true}],"loadout":[{"name":"Copycat","automation":%s,
                "borrowedCard":{"sourceActorId":"source","card":{"name":"Test Card","automation":{"modifiers":[{"stat":"traits","value":1}]}}}}],
                "vault":[],"effects":[],"resources":{"Copycat/Test Card/tokens":3},"usage":{"card:Copycat":{"used":1,"per":"longRest"},
                "card:Copycat/Test Card":{"used":1,"per":"longRest"}}}
                """.formatted(BORROWING_AUTOMATION));
    }

    @Test
    void canonicalCatalogPoolsEffectsAndNestedRollSourcesAreNamespaced() throws Exception {
        ObjectNode catalog = (ObjectNode) JSON.readTree("""
                {"name":"Test Card","cardType":"Grimoire","level":3,"domain":"Codex",
                 "automation":{"resources":[{"id":"tokens","initial":2}],
                 "actions":[{"id":"use","cost":{"tokens":1},"steps":[{"op":"effect","effect":{"name":"Bonus","group":"buffs"}}]}],
                 "rollTriggers":[{"id":"roll","on":"featureAction:card:Test Card:use"}]},
                 "spells":[{"name":"Spell","automation":{"rollTriggers":[{"id":"cast","on":"card:Test Card/Spell"}]}}]}
                """);
        ObjectNode copy = CopycatCards.prepare(catalog, borrower());
        assertEquals("Grimoire", copy.path("type").asText());
        assertEquals("Presence", copy.path("spellcast").asText());
        // Leftover version-1 resource IDs are not renamed (a borrowed automation source runs scoped by its pool scope).
        assertEquals("tokens", copy.path("automation").path("resources").get(0).path("id").asText());
        assertEquals("Copycat/Test Card: Bonus", copy.path("automation").path("actions").get(0).path("steps").get(0).path("effect").path("name").asText());
        assertEquals("featureAction:card:Copycat/Test Card:use", copy.path("automation").path("rollTriggers").get(0).path("on").asText());
        assertEquals("card:Copycat/Test Card/Spell", copy.path("spells").get(0).path("automation").path("rollTriggers").get(0).path("on").asText());
        assertEquals("tokens", catalog.path("automation").path("resources").get(0).path("id").asText());
    }

    @Test
    void sourceSelectorsAreNamespacedWithTheBorrowedCard() throws Exception {
        ObjectNode catalog = (ObjectNode) JSON.readTree("""
                {"name":"Test Card","cardType":"Ability","level":3,"domain":"Codex","automation":{"rules":[
                 {"id":"a","trigger":{"type":"roll","phase":"after","on":"source:option:card:Test Card:sig"},"steps":[]},
                 {"id":"b","trigger":{"type":"roll","phase":"after","on":"source:card:Test Card"},"steps":[]},
                 {"id":"c","trigger":{"type":"roll","phase":"after","on":"source:featureAction:card:Test Card:use"},"steps":[]}]}}
                """);
        ObjectNode copy = CopycatCards.prepare(catalog, borrower());
        assertEquals("source:option:card:Copycat/Test Card:sig", copy.path("automation").path("rules").get(0).path("trigger").path("on").asText());
        assertEquals("source:card:Copycat/Test Card", copy.path("automation").path("rules").get(1).path("trigger").path("on").asText());
        assertEquals("source:featureAction:card:Copycat/Test Card:use", copy.path("automation").path("rules").get(2).path("trigger").path("on").asText());
    }

    @Test
    void eitherRestClearsBorrowedAutomationAndPoolsButShortRestKeepsCopycatLongRestUse() throws Exception {
        for (String rest : new String[]{"shortRestsInRow", "longRestRevision"}) {
            ObjectNode sheet = borrower();
            ObjectNode previous = sheet.deepCopy();
            sheet.put(rest, 1);
            ObjectNode source = JSON.createObjectNode();
            source.putArray("loadout").addObject().put("name", "Test Card");
            CopycatCards.synchronize(new LinkedHashMap<>(Map.of("borrower", sheet, "source", source)), Map.of("borrower", previous));
            assertFalse(sheet.path("loadout").get(0).has("borrowedCard"));
            assertFalse(sheet.path("resources").has("Copycat/Test Card/tokens"));
            assertFalse(sheet.path("usage").has("card:Copycat/Test Card"));
            assertTrue(sheet.path("usage").has("card:Copycat"));
        }
    }

    @Test
    void sourceVaultingEndsCopyAndBorrowerOwnedAllyEffectsWithoutTouchingOtherCasters() throws Exception {
        ObjectNode sheet = borrower();
        ObjectNode source = JSON.createObjectNode();
        source.putArray("loadout");
        source.putArray("vault").addObject().put("name", "Test Card");
        ObjectNode ally = JSON.createObjectNode();
        ally.putArray("effects").addObject().put("id", "copied").put("sourceActorId", "borrower").put("sourceKey", "card:Copycat/Test Card");
        ally.withArray("effects").addObject().put("id", "other").put("sourceActorId", "other").put("sourceKey", "card:Test Card");
        Map<String, ObjectNode> party = new LinkedHashMap<>(Map.of("borrower", sheet, "source", source, "ally", ally));
        CopycatCards.synchronize(party, Map.of());
        assertFalse(sheet.path("loadout").get(0).has("borrowedCard"));
        assertEquals(1, ally.path("effects").size());
        assertEquals("other", ally.path("effects").get(0).path("id").asText());
    }

    @Test
    void sheetSavesCannotForgeChangeOrRemoveAnActiveBorrowedCard() throws Exception {
        ObjectNode previous = borrower();
        ObjectNode saved = previous.deepCopy();
        ((ObjectNode) saved.path("loadout").get(0)).putObject("borrowedCard").put("sourceActorId", "forged")
                .putObject("card").put("name", "Forged Card");
        CopycatCards.preserveSave(saved, previous);
        assertEquals(previous.path("loadout"), saved.path("loadout"));
        saved.putArray("loadout").addObject().put("name", "Copycat").set("automation", JSON.readTree(BORROWING_AUTOMATION));
        CopycatCards.preserveSave(saved, previous);
        assertEquals(previous.path("loadout"), saved.path("loadout"));
        assertEquals(1, saved.path("loadout").size());
    }

    /** Only a card whose automation has a borrowCard step keeps a borrowed card; its name does not matter. */
    @Test
    void onlyACardWithABorrowCardStepKeepsABorrowedCard() throws Exception {
        ObjectNode previous = borrower();
        ((ObjectNode) previous.path("loadout").get(0)).put("name", "Mimic");
        ObjectNode saved = previous.deepCopy();
        CopycatCards.preserveSave(saved, previous);
        assertTrue(saved.path("loadout").get(0).path("borrowedCard").isObject());
        ((ObjectNode) saved.path("loadout").get(0)).remove("automation");
        CopycatCards.preserveSave(saved, previous);
        assertFalse(saved.path("loadout").get(0).has("borrowedCard"));
    }

    /** An effect's group is an ID, so its namespace is an ID too ("Copycat/<card>/<group>" would fail validation). */
    @Test
    void anEffectGroupIsNamespacedAsAnId() throws Exception {
        ObjectNode v2 = (ObjectNode) JSON.readTree("""
                {"name":"Stance Card","cardType":"Ability","level":3,"domain":"Codex","automation":{"rules":[
                 {"id":"use","label":"Use","trigger":{"type":"action"},"steps":[
                  {"type":"applyEffect","effect":{"key":"Stance","name":"Stance","kind":"buff","duration":"rest","stacking":"stack","group":"stance"}}]},
                 {"id":"state","trigger":{"type":"passive"},"steps":[{"type":"state","id":"stance","valueType":"boolean","initial":false}]}]}}
                """);
        JsonNode steps = CopycatCards.prepare(v2, borrower()).path("automation").path("rules");
        JsonNode effect = steps.get(0).path("steps").get(0).path("effect");
        assertEquals("Copycat/Stance Card: Stance", effect.path("name").asText());
        assertEquals("Copycat_Stance_Card_stance", effect.path("group").asText());
        assertTrue(effect.path("group").asText().matches("[A-Za-z0-9_-]{1,128}"));
        // Only the effect's own field is rewritten: a state that shares the group's text keeps its ID.
        assertEquals("stance", steps.get(1).path("steps").get(0).path("id").asText());
        assertEquals(128, CopycatCards.borrowedGroup("Copycat/X", "g".repeat(200)).length());
    }

    /**
     * Every effect group of a borrowed v2 card is namespaced the same way wherever an Effect appears (an applied effect, a
     * mode's effect, a linked grant's effect, an effect's own nested rules), while a mode group and a state ID, which belong to the
     * borrowed source's own saved record, keep their names (no maintained card uses effect groups or modes; this card is synthetic).
     */
    @Test
    void everyEffectGroupOfABorrowedCardIsNamespacedConsistentlyAndModeGroupsStay() throws Exception {
        ObjectNode catalog = (ObjectNode) JSON.readTree("""
                {"name":"Stances","cardType":"Ability","level":3,"domain":"Codex","automation":{"rules":[
                 {"id":"enter","label":"Enter","trigger":{"type":"action"},"steps":[
                  {"type":"setMode","group":"stance","mode":"calm","effect":{"key":"Calm","name":"Calm","kind":"buff","duration":"rest","stacking":"stack","group":"stance",
                   "automation":{"rules":[{"id":"inner","trigger":{"type":"action"},"steps":[
                    {"type":"applyEffect","effect":{"key":"Inner","name":"Inner","kind":"buff","duration":"scene","stacking":"stack","group":"inner"}}]}]}}},
                  {"type":"applyEffect","effect":{"key":"Aura","name":"Aura","kind":"buff","duration":"rest","stacking":"stack","group":"stance",
                   "linked":{"to":"party","effect":{"key":"Shared","name":"Shared","kind":"buff","duration":"rest","stacking":"stack","group":"stance"}}}}]},
                 {"id":"leave","label":"Leave","trigger":{"type":"action"},"steps":[{"type":"clearMode","group":"stance"}]}]}}
                """);
        JsonNode rules = CopycatCards.prepare(catalog, borrower()).path("automation").path("rules");
        String stance = "Copycat_Stances_stance";
        JsonNode set = rules.get(0).path("steps").get(0);
        assertEquals("stance", set.path("group").asText());
        assertEquals("stance", rules.get(1).path("steps").get(0).path("group").asText());
        assertEquals(stance, set.path("effect").path("group").asText());
        assertEquals("Copycat_Stances_inner", set.path("effect").path("automation").path("rules").get(0).path("steps").get(0)
                .path("effect").path("group").asText());
        JsonNode aura = rules.get(0).path("steps").get(1).path("effect");
        assertEquals(stance, aura.path("group").asText());
        assertEquals(stance, aura.path("linked").path("effect").path("group").asText());
    }

    /** Ending a borrowed v2 card also removes its saved state, effects and spells' state, and nothing of another row. */
    @Test
    void clearingABorrowedCardRemovesItsSavedStateAndEffects() throws Exception {
        ObjectNode sheet = (ObjectNode) JSON.readTree("""
                {"loadout":[{"name":"Copycat","instanceId":"c1","borrowedCard":{"sourceActorId":"s","card":{"name":"Flight","automation":{"rules":[]}}}}],
                 "effects":[{"id":"e1","name":"Copycat/Flight: Flying","sourceKey":"c1/borrowed"},{"id":"e2","name":"Other","sourceKey":"c1"},
                            {"id":"e3","name":"Elsewhere","sourceKey":"c10/borrowed"},{"id":"e4","name":"Unprefixed","sourceKey":"c1/borrowed/spell:Lift"}],
                 "resources":{"Copycat/Flight/flight":2,"other":1},"usage":{"card:Copycat":{"used":1,"per":"longRest"}},
                 "automationState":{"version":1,"sources":{"c1":{"source":{"kind":"card","name":"Copycat"}},
                   "c1/borrowed":{"source":{"kind":"borrowed","name":"Flight"}},"c1/borrowed/spell:Lift":{"source":{"kind":"spell","name":"Lift"}},
                   "c10/borrowed":{"source":{"kind":"borrowed","name":"Other"}}}}}
                """);
        assertTrue(CopycatCards.clear(sheet, (ObjectNode) sheet.path("loadout").get(0)));
        assertFalse(sheet.path("loadout").get(0).has("borrowedCard"));
        assertEquals(List.of("e2", "e3"), java.util.stream.StreamSupport.stream(sheet.path("effects").spliterator(), false).map(e -> e.path("id").asText()).toList());
        assertEquals(List.of("c1", "c10/borrowed"), java.util.stream.StreamSupport.stream(
                java.util.Spliterators.spliteratorUnknownSize(sheet.path("automationState").path("sources").fieldNames(), 0), false).toList());
        assertFalse(sheet.path("resources").has("Copycat/Flight/flight"));
        assertTrue(sheet.path("usage").has("card:Copycat"));
    }
}
