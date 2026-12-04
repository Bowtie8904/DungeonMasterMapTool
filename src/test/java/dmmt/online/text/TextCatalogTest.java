package dmmt.online.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The shared texts file; text-catalog.test.ts runs the same fixtures. */
class TextCatalogTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path RESOURCES = Path.of("src", "test", "resources", "daggerheart");

    private static Map<String, TextCatalog.Spec> specs(JsonNode keys) {
        return TextCatalog.specs(keys);
    }

    /** The host's keys are the single key list texts-keys.json (text-catalog.ts imports the same file). */
    @Test
    void theHostReadsItsKeysFromTheKeyList() throws Exception {
        JsonNode list = MAPPER.readTree(Path.of("src", "main", "resources", "daggerheart", "texts-keys.json").toFile());
        assertEquals(list.path("keys").size(), TextCatalog.KEYS.size());
        assertEquals(new TextCatalog.Spec(TextCatalog.Kind.PLURAL, List.of("count")), TextCatalog.KEYS.get("widgets.selectDice.count"));
        assertEquals(new TextCatalog.Spec(TextCatalog.Kind.TEMPLATE, List.of("sum", "perAction", "held", "total")), TextCatalog.KEYS.get("widgets.summon.status"));
    }

    @Test
    void aMalformedKeyListEntryIsAnError() throws Exception {
        for (String entry : List.of("{\"kind\":\"label\",\"placeholders\":[]}", "{\"kind\":\"template\"}", "{\"placeholders\":[]}",
                "{\"kind\":\"template\",\"placeholders\":[1]}"))
            assertThrows(IllegalStateException.class, () -> TextCatalog.specs(MAPPER.readTree("{\"k\":" + entry + "}")), entry);
        assertThrows(IllegalStateException.class, () -> TextCatalog.specs(MAPPER.readTree("[]")));
    }

    @Test
    void theShippedTextsFileIsValid() throws Exception {
        JsonNode file = MAPPER.readTree(Path.of("dmmap-daggerheart", TextCatalog.FILE).toFile());
        assertEquals(List.of(), TextCatalog.problems(file, TextCatalog.KEYS));
        TextCatalog.load(Path.of("dmmap-daggerheart"));
    }

    @Test
    void sharedValidationAndRenderCases() throws Exception {
        JsonNode shared = MAPPER.readTree(RESOURCES.resolve("texts-validation-cases.json").toFile());
        Map<String, TextCatalog.Spec> keys = specs(shared.path("keys"));
        for (JsonNode c : shared.path("cases")) {
            String name = c.path("name").asText();
            List<String> expected = new ArrayList<>();
            c.path("problems").forEach(problem -> expected.add(problem.asText()));
            assertEquals(expected, TextCatalog.problems(c.path("file"), keys), name);
            byte[] bytes = MAPPER.writeValueAsBytes(c.path("file"));
            if (!expected.isEmpty()) {
                TextCatalog.InvalidTexts error = assertThrows(TextCatalog.InvalidTexts.class, () -> TextCatalog.parse(bytes, "x/texts.json", keys));
                assertEquals("The shared texts file x/texts.json is invalid: " + String.join("; ", expected), error.getMessage(), name);
                continue;
            }
            TextCatalog catalog = TextCatalog.parse(bytes, "texts.json", keys);
            for (JsonNode render : c.path("render")) {
                @SuppressWarnings("unchecked")
                Map<String, Object> vars = render.has("vars") ? MAPPER.convertValue(render.path("vars"), Map.class) : Map.of();
                String out = render.has("text") ? catalog.text(render.path("text").asText(), vars)
                        : render.has("plural") ? catalog.plural(render.path("plural").asText(), render.path("n").asLong(), vars)
                        : catalog.join(render.path("join").asText());
                assertEquals(render.path("expect").asText(), out, name);
            }
            assertThrows(IllegalArgumentException.class, () -> catalog.text("nope", Map.of()));
            assertThrows(IllegalArgumentException.class, () -> catalog.join("report.spent"));
        }
    }

    @Test
    void aMissingOrMalformedFileIsAClearError(@TempDir Path folder) throws Exception {
        TextCatalog.InvalidTexts missing = assertThrows(TextCatalog.InvalidTexts.class, () -> TextCatalog.load(folder));
        assertTrue(missing.getMessage().contains(folder.resolve(TextCatalog.FILE).toAbsolutePath().normalize().toString()), missing.getMessage());
        assertTrue(missing.getMessage().contains("is missing"), missing.getMessage());
        Files.writeString(folder.resolve(TextCatalog.FILE), "{not json");
        TextCatalog.InvalidTexts malformed = assertThrows(TextCatalog.InvalidTexts.class, () -> TextCatalog.load(folder));
        assertTrue(malformed.getMessage().contains("is not valid JSON"), malformed.getMessage());
        Files.writeString(folder.resolve(TextCatalog.FILE), "{\"format\":\"dmmap-daggerheart-texts\",\"version\":1,\"texts\":{\"stray\":\"x\"}}");
        TextCatalog.InvalidTexts unknown = assertThrows(TextCatalog.InvalidTexts.class, () -> TextCatalog.load(folder));
        assertTrue(unknown.getMessage().contains("is invalid: unknown text \"stray\"; missing text"), unknown.getMessage());
    }

    @Test
    void aLoadedFileIsCachedUntilItChanges(@TempDir Path folder) throws Exception {
        Files.copy(Path.of("dmmap-daggerheart", TextCatalog.FILE), folder.resolve(TextCatalog.FILE));
        TextCatalog first = TextCatalog.load(folder);
        assertSame(first, TextCatalog.load(folder));
        Files.writeString(folder.resolve(TextCatalog.FILE), Files.readString(Path.of("dmmap-daggerheart", TextCatalog.FILE)) + "  ");
        Files.setLastModifiedTime(folder.resolve(TextCatalog.FILE), java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 5000));
        assertTrue(first != TextCatalog.load(folder));
    }

    /** The classpath copy of the shipped file is the shipped file. */
    @Test
    void theShippedCopyInTheApplicationIsTheShippedFile() throws Exception {
        assertEquals(Files.readString(Path.of("dmmap-daggerheart", TextCatalog.FILE)), new String(TextCatalog.shippedBytes(), java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("Not enough Hope", TextCatalog.shipped().text("blocked.notEnoughHope", Map.of()));
    }

    /**
     * A catalog folder without texts.json gets the shipped one and the host's phrases come
     * from a snapshot read when hosting starts: edits during the session change nothing until the next start, and an invalid file
     * is kept and stops the next start with a clear error.
     */
    @Test
    void aFolderWithoutTextsGetsTheShippedOneAndHostingUsesASnapshot(@TempDir Path folder) throws Exception {
        assertTrue(TextCatalog.ensureFile(folder));
        assertEquals(Files.readString(Path.of("dmmap-daggerheart", TextCatalog.FILE)), Files.readString(folder.resolve(TextCatalog.FILE)));
        assertTrue(!TextCatalog.ensureFile(folder));
        String edited = Files.readString(folder.resolve(TextCatalog.FILE)).replace("\"Not enough Hope\"", "\"Too little Hope\"");
        Files.writeString(folder.resolve(TextCatalog.FILE), edited);
        Files.setLastModifiedTime(folder.resolve(TextCatalog.FILE), java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 10000));
        TextCatalog snapshot = TextCatalog.forHosting(folder);
        try {
            TextCatalog.useHosting(snapshot);
            assertEquals("Too little Hope", TextTemplates.notEnoughTrack("hope"));
            // Edited mid-session (even invalid): the session keeps its snapshot.
            Files.writeString(folder.resolve(TextCatalog.FILE), "{\"format\":\"dmmap-daggerheart-texts\",\"version\":1,\"texts\":{\"stray\":\"x\"}}");
            Files.setLastModifiedTime(folder.resolve(TextCatalog.FILE), java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 20000));
            assertEquals("Too little Hope", TextTemplates.notEnoughTrack("hope"));
            assertSame(snapshot, TextCatalog.current());
            TextCatalog.InvalidTexts invalid = assertThrows(TextCatalog.InvalidTexts.class, () -> TextCatalog.forHosting(folder));
            assertTrue(invalid.getMessage().contains("unknown text \"stray\""), invalid.getMessage());
            assertTrue(!TextCatalog.ensureFile(folder), "an existing file is never replaced");
        } finally {
            TextCatalog.releaseHosting(snapshot);
        }
        assertEquals("Not enough Hope", TextTemplates.notEnoughTrack("hope"), "without hosting, the shipped texts");
    }
}
