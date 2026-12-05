package dmmt.testkit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Golden-file comparison for JSON transcripts. {@link #normalize} replaces values that differ from run to run (generated IDs,
 * clock times, version tokens and dice) with stable placeholders; equal raw values get the same placeholder, so a test still
 * sees which messages refer to the same thing. {@link #assertMatches} compares a transcript with its checked-in file. Run with
 * {@code -Dgolden.update=true} to rewrite the files after an intended change, then review the diff.
 */
public final class GoldenJson {
    private static final Pattern UUID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final JsonMapper PRETTY = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

    /**
     * The fields whose values change between runs.
     *
     * @param time  fields holding clock readings; their numbers become {@code <time>}
     * @param token fields that may hold generated IDs or version tokens; a value of 16 or more characters, or a number of
     *              10 digits or more, becomes {@code <id-N>}. A UUID anywhere in a string always does.
     * @param rolls fields whose value is a dice roll; an object with {@code "type": "roll"} is one too
     * @param dice  fields inside a roll whose values depend on the dice; their scalar values become {@code <die>}
     */
    public record Keys(Set<String> time, Set<String> token, Set<String> rolls, Set<String> dice) { }

    private final Keys keys;
    private final Map<String, String> placeholders = new HashMap<>();

    public GoldenJson(Keys keys) {
        this.keys = keys;
    }

    /** A normalized copy of {@code node}. */
    public JsonNode normalize(JsonNode node) {
        return walk(node.deepCopy(), null, false, false);
    }

    private JsonNode walk(JsonNode node, String key, boolean inRoll, boolean random) {
        if (node instanceof ObjectNode object) {
            boolean roll = inRoll || "roll".equals(object.path("type").asText());
            for (Iterator<Map.Entry<String, JsonNode>> it = object.fields(); it.hasNext();) {
                Map.Entry<String, JsonNode> field = it.next();
                String name = field.getKey();
                boolean childRoll = roll || keys.rolls().contains(name);
                field.setValue(walk(field.getValue(), name, childRoll, random || (roll && keys.dice().contains(name))));
            }
            return object;
        }
        if (node instanceof ArrayNode array) {
            for (int i = 0; i < array.size(); i++) array.set(i, walk(array.get(i), key, inRoll, random));
            return array;
        }
        if (key != null && keys.time().contains(key) && node.isNumber()) return TextNode.valueOf("<time>");
        if (key != null && keys.token().contains(key) && generated(node)) return TextNode.valueOf(placeholder(node.asText()));
        if (random && !node.isNull()) return TextNode.valueOf("<die>");
        if (node.isTextual()) return TextNode.valueOf(replaceUuids(node.asText()));
        return node;
    }

    private static boolean generated(JsonNode node) {
        if (node.isTextual()) return node.asText().length() >= 16;
        return node.isIntegralNumber() && Math.abs(node.asLong()) >= 1_000_000_000L;
    }

    private String replaceUuids(String text) {
        Matcher matcher = UUID.matcher(text);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) matcher.appendReplacement(out, Matcher.quoteReplacement(placeholder(matcher.group())));
        matcher.appendTail(out);
        return out.toString();
    }

    private String placeholder(String raw) {
        return placeholders.computeIfAbsent(raw, ignored -> "<id-" + (placeholders.size() + 1) + ">");
    }

    /** Compares {@code actual} with the golden file, or rewrites the file when {@code golden.update} is set. */
    public static void assertMatches(Path file, JsonNode actual) throws IOException {
        String text = PRETTY.writeValueAsString(actual).replace("\r\n", "\n") + "\n";
        if (Boolean.getBoolean("golden.update")) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, text, StandardCharsets.UTF_8);
            return;
        }
        assertTrue(Files.exists(file), "Missing golden file " + file + "; run with -Dgolden.update=true to create it");
        String expected = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(expected, text, "Messages differ from " + file + " (run with -Dgolden.update=true after an intended change)");
    }
}
