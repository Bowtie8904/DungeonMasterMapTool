package dmmt.online.dice;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Locale;

/**
 * How one die of the physical dice tray looks: body colour, number colour (both {@code #rrggbb}) and surface finish
 * ({@code DieDesign} in {@code web/src/dice3d/types.ts}).
 */
public record DieDesign(String body, String ink, String finish) {
    public static final List<String> FINISHES = List.of("matte", "gloss", "metal", "glass");

    public DieDesign {
        body = colour(body, "body");
        ink = colour(ink, "ink");
        if (finish == null || !FINISHES.contains(finish))
            throw new IllegalArgumentException("A die finish must be matte, gloss, metal or glass.");
    }

    /** A design from its JSON form; an invalid one is refused with {@link IllegalArgumentException}. */
    public static DieDesign parse(JsonNode node) {
        if (node == null || !node.isObject() || !node.path("body").isTextual() || !node.path("ink").isTextual()
                || !node.path("finish").isTextual())
            throw new IllegalArgumentException("A die design needs body, ink and finish.");
        return new DieDesign(node.path("body").asText(), node.path("ink").asText(), node.path("finish").asText());
    }

    private static String colour(String value, String field) {
        if (value == null || !value.matches("#[0-9a-fA-F]{6}"))
            throw new IllegalArgumentException("A die " + field + " colour must be #rrggbb.");
        return value.toLowerCase(Locale.ROOT);
    }
}
