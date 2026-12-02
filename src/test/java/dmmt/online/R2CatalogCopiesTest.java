package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Task R2, the P4 carried items on stored versus catalog copies: a catalog version switch replaces a row's automation as a
 * whole instead of merging v1 overrides into a v2 block, and the catalog copy of an indexed source is the one both the
 * sheet-scope reads (totals) and the action-scope reads see.
 */
class R2CatalogCopiesTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static ObjectNode json(String text) {
        try {
            return (ObjectNode) JSON.readTree(text);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static final String V2 = """
            {"rules":[{"id":"evasion","trigger":{"type":"passive"},"steps":[{"type":"modify","stat":"evasion","value":1}]}]}""";

    private static ObjectNode weapons(String automation) {
        return json("""
                {"format":"dmmap-daggerheart","version":1,"category":"weapons","entries":[
                 {"id":"blade","name":"Blade","weapon":{"trait":"Agility","range":"Melee","damage":{"dice":"d8","type":"physical"},
                  "burden":"One-Handed","slot":"primary"},"automation":%s}]}""".formatted(automation));
    }

    @Test
    void aCatalogVersionSwitchNeverMergesOverridesIntoAHybrid() {
        // An unchanged row takes the catalog's v2 copy as a whole.
        ObjectNode plain = json("""
                {"activeWeapons":[{"name":"Blade","automation":{"modifiers":[{"stat":"evasion","value":1}]},
                  "catalog":{"category":"weapons","id":"blade","values":{"name":"Blade",
                    "automation":{"modifiers":[{"stat":"evasion","value":1}]}}}}]}""");
        CatalogSheets.refresh(plain, List.of(weapons(V2)));
        assertEquals(json(V2), plain.path("activeWeapons").get(0).get("automation"));
        // A row customized on top of the previous v1 values is kept whole (no v1 fields merged into the v2 block; G3g).
        ObjectNode sheet = json("""
                {"activeWeapons":[{"name":"Blade","automation":{"modifiers":[{"stat":"evasion","value":1}],"custom":true},
                  "catalog":{"category":"weapons","id":"blade","values":{"name":"Blade",
                    "automation":{"modifiers":[{"stat":"evasion","value":1}]}}}}]}""");
        CatalogSheets.refresh(sheet, List.of(weapons(V2)));
        assertEquals(json("{\"modifiers\":[{\"stat\":\"evasion\",\"value\":1}],\"custom\":true}"), sheet.path("activeWeapons").get(0).get("automation"));

        // Two v1 copies still merge field by field, keeping the row's own override (unchanged v1 behaviour).
        ObjectNode v1 = json("""
                {"activeWeapons":[{"name":"Blade","automation":{"modifiers":[{"stat":"evasion","value":1}],"custom":true},
                  "catalog":{"category":"weapons","id":"blade","values":{"name":"Blade",
                    "automation":{"modifiers":[{"stat":"evasion","value":1}]}}}}]}""");
        CatalogSheets.refresh(v1, List.of(weapons("{\"modifiers\":[{\"stat\":\"evasion\",\"value\":2}]}")));
        assertEquals(json("{\"modifiers\":[{\"stat\":\"evasion\",\"value\":2}],\"custom\":true}"),
                v1.path("activeWeapons").get(0).get("automation"));

        // Back from v2 to v1: the v1 catalog copy replaces the stored v2 block.
        ObjectNode back = json("""
                {"activeWeapons":[{"name":"Blade","automation":%s,
                  "catalog":{"category":"weapons","id":"blade","values":{"name":"Blade","automation":%s}}}]}""".formatted(V2, V2));
        CatalogSheets.refresh(back, List.of(weapons("{\"modifiers\":[{\"stat\":\"evasion\",\"value\":2}]}")));
        assertEquals(json("{\"modifiers\":[{\"stat\":\"evasion\",\"value\":2}]}"), back.path("activeWeapons").get(0).get("automation"));
    }

    @Test
    void unlinkedRowsTakeTheCatalogCopyWheneverEitherCopyIsV2() {
        ObjectNode sheet = json("""
                {"features":[{"name":"Mixed","automation":{"modifiers":[{"stat":"proficiency","value":1}]}},
                             {"name":"Legacy","automation":{"modifiers":[{"stat":"proficiency","value":1}]}},
                             {"name":"Unknown","automation":{"modifiers":[{"stat":"proficiency","value":1}]}}],
                 "inventory":[{"name":"Mixed","custom":true,"qty":1,"automation":{"modifiers":[]}}],
                 "activeArmor":{"name":"Plate","automation":%s}}""".formatted(V2));
        Map<String, JsonNode> catalog = Map.of(
                "feat:Mixed", json(V2),
                "feat:Legacy", json("{\"modifiers\":[{\"stat\":\"proficiency\",\"value\":2}]}"),
                "item:Mixed", json(V2),
                "armor:Plate", json("{\"modifiers\":[]}"));
        OnlineSessionServer.preferCatalogCopies(sheet, (key, name) -> catalog.get(key));
        assertEquals(json(V2), sheet.path("features").get(0).get("automation"), "a catalog v2 copy wins over a stored v1 copy");
        assertEquals(json("{\"modifiers\":[{\"stat\":\"proficiency\",\"value\":1}]}"), sheet.path("features").get(1).get("automation"),
                "two v1 copies keep the pre-R2 rule (v1 totals do not change)");
        assertEquals(json("{\"modifiers\":[{\"stat\":\"proficiency\",\"value\":1}]}"), sheet.path("features").get(2).get("automation"),
                "a name the catalog does not index keeps the stored copy");
        assertEquals(json("{\"modifiers\":[]}"), sheet.path("inventory").get(0).get("automation"), "custom rows keep their automation");
        assertEquals(json("{\"modifiers\":[]}"), sheet.path("activeArmor").get("automation"), "a catalog v1 copy wins over a stored v2 copy");
    }

    @Test
    void deathSourcesKeepThePreR2CatalogOnlyRule() {
        ObjectNode sheet = json("""
                {"features":[{"name":"Hand Added","automation":{"deathMove":{"kind":"bonus","bonus":1}}},
                             {"name":"Migrated","automation":{"deathMove":{"kind":"bonus","bonus":1}}},
                             {"name":"Catalog Only","automation":{}}]}""");
        Map<String, JsonNode> catalog = Map.<String, JsonNode>of("Migrated", json(V2), "Catalog Only", json("{\"deathMove\":{\"kind\":\"bonus\",\"bonus\":2}}"));
        // With a compendium folder only the catalog copy counts, by name: a hand-added row's stored deathMove does not, a
        // catalog v2 copy (no deathMove: not converted) wins over the stored v1 copy.
        List<String> names = OnlineSessionServer.deathSources(sheet, catalog::get).stream().map(DeathMoves.Source::name).toList();
        assertEquals(List.of("Catalog Only"), names);
        // Without a folder the stored copies are read.
        assertEquals(List.of("Hand Added", "Migrated"),
                OnlineSessionServer.deathSources(sheet, null).stream().map(DeathMoves.Source::name).toList());
    }

    @Test
    void totalsAndActionsReadTheSameCatalogCopyAfterHydration() {
        // A feature migrated to v2 in the catalog: before hydration the stored v1 copy would give +1 Proficiency to totals
        // while actions read the catalog's v2 copy (+2); after it both read the catalog copy.
        ObjectNode sheet = json("""
                {"name":"Ari","level":1,"proficiency":{"on":1},"traits":[],"hp":{"on":0,"slots":6},"stress":{"on":0,"slots":6},
                 "hope":{"on":2,"slots":6},"armorTrack":{"on":0,"slots":0},
                 "features":[{"name":"Drill","instanceId":"i-drill","automation":{"modifiers":[{"stat":"proficiency","value":1}]}}]}""");
        assertEquals(2, CharacterSheetRules.proficiencyTotal(sheet, 0, Set.of()));
        JsonNode v2 = json("""
                {"rules":[{"id":"p","trigger":{"type":"passive"},"steps":[{"type":"modify","stat":"proficiency","value":2}]}]}""");
        OnlineSessionServer.preferCatalogCopies(sheet, (key, name) -> "feat:Drill".equals(key) ? v2 : null);
        assertEquals(v2, sheet.path("features").get(0).get("automation"));
        assertEquals(3, CharacterSheetRules.proficiencyTotal(sheet, 0, Set.of()));
        assertFalse(sheet.path("features").get(0).path("automation").has("modifiers"));
    }
}
