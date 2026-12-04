package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Task TX4: feature rows are read by their structured origin, never by their shown source text; rows stored before it get the
 * origin their source text named when the sheet loads (FeatureOrigins.fillLegacy, mirrored by feature-origin.ts).
 */
class FeatureOriginsTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void storedSourceTextsNameTheirOrigins() throws Exception {
        String[][] cases = {
                {"Hope feature", "{\"kind\":\"hope\"}"},
                {"Class feature - Ranger", "{\"kind\":\"class\",\"name\":\"Ranger\"}"},
                {"Subclass specialization - Wayfinder", "{\"kind\":\"subclass\",\"name\":\"Wayfinder\",\"stage\":\"specialization\"}"},
                {"Ancestry - Human (second)", "{\"kind\":\"ancestry\",\"name\":\"Human\",\"slot\":\"second\"}"},
                {"Ancestry - Human", "{\"kind\":\"ancestry\",\"name\":\"Human\"}"},
                {"Community - Wildborne", "{\"kind\":\"community\",\"name\":\"Wildborne\"}"},
                {"Transformation - Vampire", "{\"kind\":\"transformation\",\"name\":\"Vampire\"}"},
                {"Creation - Bonus", "{\"kind\":\"creation\",\"name\":\"Bonus\"}"},
                {"Multiclass Bard - class feature", "{\"kind\":\"multiclass\",\"name\":\"Bard\"}"},
                {"Multiclass Bard - Wordsmith foundation", "{\"kind\":\"multiclass\",\"name\":\"Bard\",\"subclass\":\"Wordsmith\",\"stage\":\"foundation\"}"},
                {"Multiclass Bard foundation - Wordsmith", "{\"kind\":\"multiclass\",\"name\":\"Bard\",\"subclass\":\"Wordsmith\",\"stage\":\"foundation\"}"},
        };
        for (String[] item : cases) assertEquals(MAPPER.readTree(item[1]), FeatureOrigins.legacy(item[0]), item[0]);
        assertNull(FeatureOrigins.legacy("My own notes"));
        ObjectNode sheet = (ObjectNode) MAPPER.readTree("""
                {"features":[{"source":"Class feature - Ranger","name":"A"},{"source":"Kept","origin":{"kind":"class","name":"Druid"},"name":"B"},
                {"source":"Handwritten","name":"C"}],"heritage":[{"source":"Community - Wildborne","name":"D"}]}""");
        FeatureOrigins.fillLegacy(sheet);
        assertEquals("Ranger", sheet.path("features").get(0).path("origin").path("name").asText());
        assertEquals("Druid", sheet.path("features").get(1).path("origin").path("name").asText());
        assertEquals(false, sheet.path("features").get(2).has("origin"));
        assertEquals("community", sheet.path("heritage").get(0).path("origin").path("kind").asText());
    }

    @Test
    void anAncestryReplacementFindsTheAncestryRowsByTheirOriginsWhateverTheirShownSource() throws Exception {
        JsonNode entries = MAPPER.readTree("""
                [{"name":"Elf","features":[{"name":"Quick Reactions","text":""},{"name":"Celestial Trance","text":""}]},
                 {"name":"Orc","features":[{"name":"Sturdy","text":""},{"name":"Tusks","text":""}]}]""");
        ObjectNode sheet = (ObjectNode) MAPPER.readTree("""
                {"ancestry":"Elf","heritage":[
                 {"source":"Abstammung: Elf (1)","origin":{"kind":"ancestry","name":"Elf","slot":"first"},"name":"Quick Reactions","text":""},
                 {"source":"Abstammung: Elf (2)","origin":{"kind":"ancestry","name":"Elf","slot":"second"},"name":"Celestial Trance","text":""},
                 {"source":"Ancestry - but a community","origin":{"kind":"community","name":"Wildborne"},"name":"Lightfoot","text":""}]}""");
        AncestryReplacement.apply(sheet, entries, "Orc", "Tusks");
        List<String> rows = new ArrayList<>();
        for (JsonNode row : sheet.path("heritage")) rows.add(row.path("name").asText() + "/" + row.path("origin").path("kind").asText());
        assertEquals(List.of("Lightfoot/community", "Tusks/ancestry"), rows);
        assertEquals("second", sheet.path("heritage").get(1).path("origin").path("slot").asText());
    }
}
