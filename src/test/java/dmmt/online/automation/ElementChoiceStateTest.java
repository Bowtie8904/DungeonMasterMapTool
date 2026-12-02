package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task I3: the rewritten Elementalist (v1 {@code elementChoice}) on the host. Its choice is the optional enum state
 * {@code element}: the host reads it as an optional value (absent until chosen, as v1's sheet {@code element}), accepts a state
 * write of one of the elements from the source's own batch, refuses any other value, and the catalog validates.
 */
class ElementChoiceStateTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final HostActor.Stats STATS = new HostActor.Stats() {
        @Override public double proficiency() { return 1; }
        @Override public double spellcast() { return 0; }
        @Override public double evasion() { return 10; }
        @Override public double armorScore() { return 0; }
        @Override public double majorThreshold() { return 0; }
        @Override public double severeThreshold() { return 0; }
        @Override public double trait(String name) { return 0; }
    };

    private static JsonNode elementalist() throws Exception {
        for (JsonNode entry : MAPPER.readTree(Path.of("dmmap-daggerheart", "classes.json").toFile()).path("entries"))
            if ("sorcerer-elemental-origin-foundation".equals(entry.path("id").asText()))
                for (JsonNode feature : entry.path("features"))
                    if ("Elementalist".equals(feature.path("name").asText())) return feature.path("automation");
        throw new AssertionError("The Elementalist feature is missing");
    }

    /** The sheet with the rewritten Elementalist plus a probe feature whose Proficiency reads the choice. */
    private static ObjectNode sheet(String saved) throws Exception {
        ObjectNode sheet = (ObjectNode) MAPPER.readTree("""
                {"name": "Hero", "level": 1, "hp": {"slots": 6, "on": 0}, "stress": {"slots": 6, "on": 0}, "hope": {"slots": 6, "on": 2},
                 "armorTrack": {"slots": 0, "on": 0}, "proficiency": {"on": 1}, "traits": [], "heritage": [], "loadout": [], "vault": [],
                 "inventory": [], "effects": [], "features": [],
                 "automationState": {"version": 1, "sources": {"feat-1": {"source": {"kind": "feature", "name": "Elementalist"}""" + saved + "}}}}");
        ObjectNode feature = sheet.withArray("features").addObject().put("name", "Elementalist").put("instanceId", "feat-1");
        // The probe reads the state through the source's own declarations: present(...) is true once a choice is saved.
        ObjectNode automation = elementalist().deepCopy();
        automation.withArray("rules").addObject().put("id", "probe").set("trigger", MAPPER.createObjectNode().put("type", "passive"));
        ((ObjectNode) automation.withArray("rules").get(automation.withArray("rules").size() - 1)).putArray("steps").addObject()
                .put("type", "modify").put("stat", "proficiency")
                .putObject("value").put("expr", "present(state.element) ? 2 : 0");
        feature.set("automation", automation);
        return sheet;
    }

    @Test
    void theRewrittenCatalogEntryIsAV2SourceWithTheOptionalEnumState() throws Exception {
        JsonNode automation = elementalist();
        assertTrue(automation.has("rules"));
        JsonNode state = automation.path("rules").get(0).path("steps").get(0);
        assertEquals("element", state.path("id").asText());
        assertTrue(state.path("optional").asBoolean());
        assertEquals("[\"Air\",\"Earth\",\"Fire\",\"Lightning\",\"Water\"]", state.path("valueType").path("enum").toString());
        assertEquals("{\"state\":\"element\",\"label\":\"Element\",\"once\":true}",
                automation.path("presentation").path("stateFields").get(0).toString());
    }

    @Test
    void readsTheChoiceAsAnOptionalEnum() throws Exception {
        // total() is the v2 modifiers' sum: 0 while no element is saved, 2 once one is.
        assertEquals(0, new PassiveStatFold(sheet(""), 0, Set.of(), STATS).total(List.of("proficiency")));
        assertEquals(2, new PassiveStatFold(sheet(", \"state\": {\"element\": \"Fire\"}"), 0, Set.of(), STATS).total(List.of("proficiency")));
    }

    @Test
    void acceptsAStateWriteOfAnElementOnly() throws Exception {
        PassiveStatFold fold = new PassiveStatFold(sheet(""), 0, Set.of(), STATS);
        assertDoesNotThrow(() -> fold.stateWrite("feat-1", "feat-1", "element", false, TextNode.valueOf("Water")));
        assertThrows(IllegalArgumentException.class, () -> fold.stateWrite("feat-1", "feat-1", "element", false, TextNode.valueOf("Plasma")));
        assertDoesNotThrow(() -> fold.stateWrite("feat-1", "feat-1", "element", true, null));
    }
}
