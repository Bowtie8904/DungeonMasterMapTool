package dmmt.testkit;

import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.service.JsonMappers;

/**
 * JSON helpers for tests. Text may use single quotes instead of double quotes ({@code {'hp':{'on':1}}}), which keeps Java string
 * literals readable; standard JSON parses unchanged. Inside a single-quoted string, write a double quote as {@code \"} (a
 * {@code \'} is a plain single quote). Parse errors fail the test with an {@link AssertionError}.
 */
public final class Json {
    /** The application's shared mapper, for reading and writing in tests. */
    public static final ObjectMapper MAPPER = JsonMappers.MAPPER;

    private static final ObjectMapper LENIENT = JsonMapper.builder()
            .enable(JsonReadFeature.ALLOW_SINGLE_QUOTES, JsonReadFeature.ALLOW_BACKSLASH_ESCAPING_ANY_CHARACTER).build();

    private Json() {
    }

    /** Any JSON value. */
    public static JsonNode json(String text) {
        try {
            return LENIENT.readTree(text);
        } catch (Exception e) {
            throw new AssertionError("Invalid test JSON: " + text, e);
        }
    }

    /** A JSON object. */
    public static ObjectNode obj(String text) {
        JsonNode node = json(text);
        if (!(node instanceof ObjectNode object)) throw new AssertionError("Not a JSON object: " + text);
        return object;
    }

    /** A JSON array. */
    public static ArrayNode array(String text) {
        JsonNode node = json(text);
        if (!(node instanceof ArrayNode array)) throw new AssertionError("Not a JSON array: " + text);
        return array;
    }

    /** A new empty object. */
    public static ObjectNode obj() {
        return MAPPER.createObjectNode();
    }
}
