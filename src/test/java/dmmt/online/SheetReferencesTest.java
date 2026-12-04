package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SheetReferencesTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    @TempDir Path temp;

    @Test
    void storesReferencesAndResolvesCurrentContentWithoutLosingOverridesOrState() throws Exception {
        ObjectNode classes = (ObjectNode) MAPPER.readTree("""
                {"category":"classes","entries":[{"id":"bard","name":"Bard","kind":"class","features":[
                {"name":"Gift","text":"Original feature","automation":{"marker":"old"}}]}]}
                """);
        ObjectNode cards = (ObjectNode) MAPPER.readTree("""
                {"category":"domain-cards","entries":[{"id":"book","name":"Book","text":"Original card",
                "spells":[{"name":"Spark","text":"Original spell"}],"automation":{"marker":"old"}}]}
                """);
        ObjectNode sheet = (ObjectNode) MAPPER.readTree("""
                {"className":"Bard","hp":{"on":2,"slots":6},"usage":{"feat:Gift":{"used":1}},
                 "features":[{"source":"Class feature - Bard","name":"Gift","text":"Original feature","automation":{"marker":"old"}},
                             {"source":"Custom","name":"Custom","text":"Keep custom"}],
                 "heritage":[],
                 "loadout":[{"name":"Book","text":"Original card","spells":[{"name":"Spark","text":"Original spell"}],
                              "automation":{"marker":"old"}}],"vault":[]}
                """);
        CatalogSheets.refresh(sheet, List.of(classes, cards));
        CampaignStore store = new CampaignStore(temp);
        Campaign campaign = store.create("References");
        store.saveSheet(campaign.getId(), "hero", sheet.toString());
        Path disk = temp.resolve(campaign.getId()).resolve("sheets").resolve("hero.json");
        String saved = Files.readString(disk);
        assertTrue(saved.contains("\n"));
        assertFalse(saved.contains("Original feature"));
        assertFalse(saved.contains("Original card"));
        assertFalse(saved.contains("Original spell"));
        assertFalse(saved.contains("\"marker\""));
        assertTrue(saved.contains("Keep custom"));

        ((ObjectNode) classes.path("entries").get(0).path("features").get(0)).put("text", "Updated feature")
                .withObject("/automation").put("marker", "new");
        ObjectNode card = (ObjectNode) cards.path("entries").get(0);
        card.put("text", "Updated card");
        ((ObjectNode) card.path("spells").get(0)).put("text", "Updated spell");
        card.withObject("/automation").put("marker", "new");
        ObjectNode restored = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "hero"));
        SheetReferences.resolve(restored, List.of(classes, cards));
        CatalogSheets.refresh(restored, List.of(classes, cards));
        assertEquals("Updated feature", restored.path("features").get(0).path("text").asText());
        assertEquals("new", restored.path("features").get(0).path("automation").path("marker").asText());
        assertEquals("Updated card", restored.path("loadout").get(0).path("text").asText());
        assertEquals("Updated spell", restored.path("loadout").get(0).path("spells").get(0).path("text").asText());
        assertEquals(2, restored.path("hp").path("on").asInt());
        assertEquals(1, restored.path("usage").path("feat:Gift").path("used").asInt());
        assertFalse(restored.toString().contains("_storedFields"));

        ((ObjectNode) restored.path("features").get(0)).put("text", "My override");
        store.saveSheets(campaign.getId(), Map.of("hero", restored));
        ObjectNode overridden = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "hero"));
        assertEquals("My override", overridden.path("features").get(0).path("text").asText());
        assertFalse(overridden.toString().contains("Updated feature"));
        SheetReferences.resolve(overridden, List.of(classes, cards));
        CatalogSheets.refresh(overridden, List.of(classes, cards));
        assertEquals("My override", overridden.path("features").get(0).path("text").asText());
        assertThrows(SheetReferences.MissingReference.class,
                () -> SheetReferences.resolve((ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "hero")), List.of()));
    }

    @Test
    void nestedAutomationOverridesKeepTheirOriginalMergeBaseline() throws Exception {
        ObjectNode file = (ObjectNode) MAPPER.readTree("""
                {"category":"domain-cards","entries":[{"id":"one","name":"One","text":"Rules",
                 "automation":{"first":1,"second":2}}]}
                """);
        ObjectNode sheet = (ObjectNode) MAPPER.readTree("""
                {"loadout":[{"name":"One","text":"Rules","automation":{"first":1,"second":2}}]}
                """);
        CatalogSheets.refresh(sheet, List.of(file));
        ((ObjectNode) sheet.path("loadout").get(0).path("automation")).put("first", 99);
        SheetReferences.compact(sheet);
        ((ObjectNode) file.path("entries").get(0).path("automation")).put("first", 3).put("second", 4);
        SheetReferences.resolve(sheet, List.of(file));
        CatalogSheets.refresh(sheet, List.of(file));
        assertEquals(99, sheet.path("loadout").get(0).path("automation").path("first").asInt());
        assertEquals(4, sheet.path("loadout").get(0).path("automation").path("second").asInt());
    }

    @Test
    void missingCatalogEntryIsReportedWithoutChangingStoredSheet() throws Exception {
        ObjectNode sheet = (ObjectNode) MAPPER.readTree("""
                {"features":[{"name":"Gift","source":"Class feature - Bard","catalog":{"category":"classes",
                 "id":"bard","featureId":"missing","values":{},"_storedFields":["text"]}}]}
                """);
        ObjectNode classes = (ObjectNode) MAPPER.readTree("""
                {"category":"classes","entries":[{"id":"other","features":[]}]}
                """);
        String before = sheet.toString();
        var error = assertThrows(SheetReferences.MissingReference.class,
                () -> SheetReferences.resolve(sheet, List.of(classes)));
        assertTrue(error.getMessage().contains("classes/bard"));
        assertEquals(before, sheet.toString());
        // No catalog folder at all: the entry cannot be found either.
        assertThrows(SheetReferences.MissingReference.class, () -> SheetReferences.resolve(sheet, List.of()));
        assertEquals(before, sheet.toString());
    }

    @Test
    void removedLearnedFeatureLeavesTheCharacterWithItsSavedState() throws Exception {
        // Saved with two learned features of the Bard; the GM then removed "Gift" from the entry in the catalog editor.
        ObjectNode sheet = (ObjectNode) MAPPER.readTree("""
                {"className":"Bard","hp":{"on":2,"slots":6},
                 "usage":{"feat:Gift":{"used":1,"per":"rest"},"feat:Gift:roll":{"used":1,"per":"rest"},"feat:Song":{"used":1,"per":"rest"}},
                 "resources":{"Gift/notes":2,"Song/notes":1},
                 "automationState":{"version":1,"sources":{"feat-1":{"source":{"kind":"feature","name":"Gift"}},
                   "feat-1/training:x":{"source":{"kind":"training","name":"X"}},
                   "feat-2":{"source":{"kind":"feature","name":"Song"}}}},
                 "features":[
                  {"name":"Gift","instanceId":"feat-1","source":"Class feature - Bard","catalog":{"category":"classes",
                   "id":"bard","featureId":"gift-id","values":{},"_storedFields":["text"]}},
                  {"name":"Song","instanceId":"feat-2","source":"Class feature - Bard","catalog":{"category":"classes",
                   "id":"bard","featureId":"song-id","values":{},"_storedFields":["text"]}},
                  {"name":"Custom","source":"Custom","text":"Keep custom"}],
                 "heritage":[],"loadout":[],"vault":[]}
                """);
        ObjectNode classes = (ObjectNode) MAPPER.readTree("""
                {"category":"classes","entries":[{"id":"bard","name":"Bard","kind":"class","features":[
                 {"name":"Song","text":"Sing.","_catalogFeatureId":"song-id"}]}]}
                """);
        var removed = SheetReferences.resolve(sheet, List.of(classes));
        assertEquals(1, removed.size());
        assertEquals("Gift", removed.get(0).feature());
        assertEquals("Bard", removed.get(0).entryName());
        assertEquals(List.of("Song", "Custom"), names(sheet));
        assertEquals("Sing.", sheet.path("features").get(0).path("text").asText());
        assertFalse(sheet.path("usage").has("feat:Gift"));
        assertFalse(sheet.path("usage").has("feat:Gift:roll"));
        assertTrue(sheet.path("usage").has("feat:Song"));
        assertFalse(sheet.path("resources").has("Gift/notes"));
        assertTrue(sheet.path("resources").has("Song/notes"));
        JsonNode sources = sheet.path("automationState").path("sources");
        assertFalse(sources.has("feat-1"));
        assertFalse(sources.has("feat-1/training:x"));
        assertTrue(sources.has("feat-2"));
        assertEquals(2, sheet.path("hp").path("on").asInt());
        // The catalog refresh that follows keeps the rest as it is and finds nothing more to remove.
        List<RemovedFeatures.Removed> more = new java.util.ArrayList<>();
        CatalogSheets.refresh(sheet, List.of(classes), null, more);
        assertEquals(List.of(), more);
        assertEquals(List.of("Song", "Custom"), names(sheet));
    }

    @Test
    void removedLearnedFeatureStoredInFullLeavesTheCharacterOnRefresh() throws Exception {
        // A learned row whose text was changed by hand is stored whole (no compact reference): the refresh drops it too.
        ObjectNode sheet = (ObjectNode) MAPPER.readTree("""
                {"usage":{"feat:Gift":{"used":1,"per":"rest"}},
                 "features":[{"name":"Gift","instanceId":"feat-1","text":"My words","source":"Class feature - Bard",
                   "origin":{"kind":"class","name":"Bard"},
                   "catalog":{"category":"classes","id":"bard","featureId":"gift-id","values":{"name":"Gift","text":"Rules"}}}],
                 "heritage":[]}
                """);
        ObjectNode classes = (ObjectNode) MAPPER.readTree("""
                {"category":"classes","entries":[{"id":"bard","name":"Bard","kind":"class","features":[]}]}
                """);
        assertEquals(List.of(), SheetReferences.resolve(sheet, List.of(classes)));
        List<RemovedFeatures.Removed> removed = new java.util.ArrayList<>();
        CatalogSheets.refresh(sheet, List.of(classes), null, removed);
        assertEquals(1, removed.size());
        assertEquals(List.of(), names(sheet));
        assertFalse(sheet.path("usage").has("feat:Gift"));
    }

    private static List<String> names(ObjectNode sheet) {
        List<String> out = new java.util.ArrayList<>();
        sheet.path("features").forEach(row -> out.add(row.path("name").asText()));
        return out;
    }
}
