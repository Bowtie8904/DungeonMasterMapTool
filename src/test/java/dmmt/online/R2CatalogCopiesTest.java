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
 * Stored versus catalog copies: a catalog version switch replaces a row's automation as a whole instead of merging overrides
 * into a v2 block, and the catalog copy of an indexed source is the one both the sheet-scope reads (totals) and the
 * action-scope reads see.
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
    void unlinkedRowsTakeTheCatalogCopyWhenItDiffers() {
        String other = V2.replace("\"value\":1", "\"value\":2");
        ObjectNode sheet = json("""
                {"features":[{"name":"Stale","automation":%s},
                             {"name":"Current","automation":%s},
                             {"name":"Unknown","automation":%s}],
                 "inventory":[{"name":"Stale","custom":true,"qty":1,"automation":%s}]}""".formatted(V2, V2, V2, V2));
        Map<String, JsonNode> catalog = Map.of("feat:Stale", json(other), "feat:Current", json(V2), "item:Stale", json(other));
        OnlineSessionServer.preferCatalogCopies(sheet, (key, name) -> catalog.get(key));
        assertEquals(json(other), sheet.path("features").get(0).get("automation"), "the catalog copy wins over a stale stored copy");
        assertEquals(json(V2), sheet.path("features").get(1).get("automation"));
        assertEquals(json(V2), sheet.path("features").get(2).get("automation"), "a name the catalog does not index keeps the stored copy");
        assertEquals(json(V2), sheet.path("inventory").get(0).get("automation"), "custom rows keep their automation");
    }

}
