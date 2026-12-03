package dmmt.online;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TextTemplatesTest {
    @Test
    void sharedConformanceCasesMatchTheBrowserFormatter() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/dmmt/text-template-cases.json")) {
            for (JsonNode c : new ObjectMapper().readTree(in)) {
                Map<String, Object> vars = new HashMap<>();
                c.path("vars").fields().forEachRemaining(e -> vars.put(e.getKey(), e.getValue().isNumber() ? e.getValue().numberValue() : e.getValue().asText()));
                assertEquals(c.path("expected").asText(), TextTemplates.format(c.path("template").asText(), vars), c.path("template").asText());
            }
        }
    }

    @Test
    void diagnosticsNameUnknownPlaceholdersAndFields() throws Exception {
        JsonNode doc = new ObjectMapper().readTree("{\"entries\":[{\"name\":\"A\",\"automation\":{\"actions\":[{\"texts\":{\"button\":\"{nope}\",\"bogus\":\"x\",\"report\":[\"{effects}\"],\"roll\":\"{effects}\"}}]}}]}");
        List<String> problems = TextTemplates.diagnostics("f.json", doc);
        assertEquals(3, problems.size(), problems.toString());
    }

    @Test
    void reportKeepsCostFirstAndInsertsGeneratedEffects() {
        List<String> result = TextTemplates.applyReport(List.of("{actor} feels better", "{effects}", "  "), List.of("spent 1 Hope", "Cleared 2 HP"),
                Map.of("actor", "Ayla"), "spent 1 Hope");
        assertEquals(List.of("spent 1 Hope", "Ayla feels better", "Cleared 2 HP"), result);
    }

    /** Task TX0: the same outputs as the 'count wording' tests in texts.test.ts. */
    @Test
    void countWording() {
        assertEquals(List.of("die", "dice", "dice"), List.of(TextTemplates.plural(1, "die", "dice"), TextTemplates.plural(0, "die", "dice"),
                TextTemplates.plural(2, "die", "dice")));
        assertEquals("3 results", TextTemplates.countText(3, "result", "results"));
        assertEquals(List.of("Armor Slot", "Armor Slots", "Armor Slots", "gold coin", "Scars", "Hope", "favor"), List.of(TextTemplates.trackNoun("armor", 1),
                TextTemplates.trackNoun("armor", 2), TextTemplates.trackNoun("armor", 0), TextTemplates.trackNoun("gold", 1),
                TextTemplates.trackNoun("scars", 2), TextTemplates.trackNoun("hope", 3), TextTemplates.trackNoun("favor", 2)));
        assertEquals(List.of("Not enough Hope", "Not enough free Stress", "Not enough free HP", "Not enough free Armor Slots", "Not enough gold"),
                List.of("hope", "stress", "hp", "armor", "gold").stream().map(TextTemplates::notEnoughTrack).toList());
        assertEquals(List.of("No uses left this session", "No uses left this scene", "No uses left until a rest", "No uses left until a rest",
                        "No uses left until a long rest", "No uses left until a rest"),
                java.util.stream.Stream.of("session", "scene", "rest", "shortRest", "longRest", "").map(TextTemplates::noUsesLeft).toList());
    }

    @Test
    void absentReportLeavesGeneratedLinesUnchanged() {
        List<String> generated = List.of("Used Rally.");
        assertEquals(generated, TextTemplates.applyReport(null, generated, Map.of(), null));
    }
}
