package dmmt.online.text;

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
                Map.of("actor", "Ayla"), true);
        assertEquals(List.of("spent 1 Hope", "Ayla feels better", "Cleared 2 HP"), result);
    }

    /** The same outputs as the 'count wording' tests in texts.test.ts. */
    @Test
    void countWording() {
        assertEquals(List.of("die", "dice", "dice"), List.of(TextTemplates.plural(1, "die", "dice"), TextTemplates.plural(0, "die", "dice"),
                TextTemplates.plural(2, "die", "dice")));
        assertEquals("3 results", TextTemplates.countText(3, "result", "results"));
        // A core track's noun is its texts' "one" form for exactly 1, else the "many" form; an unknown track is its key.
        assertEquals(List.of(noun("armor", 1), noun("armor", 2), noun("armor", 0), noun("gold", 1),
                noun("scars", 2), noun("hope", 3), "favor"), List.of(TextTemplates.trackNoun("armor", 1),
                TextTemplates.trackNoun("armor", 2), TextTemplates.trackNoun("armor", 0), TextTemplates.trackNoun("gold", 1),
                TextTemplates.trackNoun("scars", 2), TextTemplates.trackNoun("hope", 3), TextTemplates.trackNoun("favor", 2)));
        assertEquals(List.of(text("blocked.notEnoughHope"), notEnoughFree("stress"), notEnoughFree("hp"), notEnoughFree("armor"), text("blocked.notEnoughGold")),
                List.of("hope", "stress", "hp", "armor", "gold").stream().map(TextTemplates::notEnoughTrack).toList());
        assertEquals(List.of(text("blocked.noUses.session"), text("blocked.noUses.scene"), text("blocked.noUses.rest"), text("blocked.noUses.rest"),
                        text("blocked.noUses.longRest"), text("blocked.noUses.rest")),
                java.util.stream.Stream.of("session", "scene", "rest", "shortRest", "longRest", "").map(TextTemplates::noUsesLeft).toList());
    }

    private static String text(String key) {
        return TextCatalog.sharedText(key);
    }

    private static String notEnoughFree(String track) {
        return TextCatalog.sharedText("blocked.notEnoughFree", Map.of("resource", noun(track, 2)));
    }

    /** The texts' plural noun of a core track: its "one" form for 1, else its "many" form. */
    private static String noun(String track, long n) {
        return TextCatalog.sharedPlural("track." + track, n, Map.of());
    }

    @Test
    void absentReportLeavesGeneratedLinesUnchanged() {
        List<String> generated = List.of("Used Rally.");
        assertEquals(generated, TextTemplates.applyReport(null, generated, Map.of(), false));
    }
}
