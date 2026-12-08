package dmmt.online.dice;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Locale;

/**
 * How one die of the physical dice tray looks: body colour, number colour, optional edge colour (all {@code #rrggbb}; without
 * an edge colour the face edges are a dark line) and surface finish ({@code DieDesign} in {@code web/src/dice3d/types.ts}).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record DieDesign(String body, String ink, String finish, String edge) {
    public static final List<String> FINISHES = List.of("matte", "gloss", "metal", "glass");

    public DieDesign {
        body = colour(body, "body");
        ink = colour(ink, "ink");
        edge = edge == null ? null : colour(edge, "edge");
        if (finish == null || !FINISHES.contains(finish))
            throw new IllegalArgumentException("A die finish must be matte, gloss, metal or glass.");
    }

    /** A design without an edge colour. */
    public DieDesign(String body, String ink, String finish) {
        this(body, ink, finish, null);
    }

    /** A design from its JSON form; an invalid one is refused with {@link IllegalArgumentException}. */
    public static DieDesign parse(JsonNode node) {
        if (node == null || !node.isObject() || !node.path("body").isTextual() || !node.path("ink").isTextual()
                || !node.path("finish").isTextual())
            throw new IllegalArgumentException("A die design needs body, ink and finish.");
        JsonNode edge = node.path("edge");
        if (!edge.isMissingNode() && !edge.isNull() && !edge.isTextual())
            throw new IllegalArgumentException("A die edge colour must be #rrggbb.");
        return new DieDesign(node.path("body").asText(), node.path("ink").asText(), node.path("finish").asText(),
                edge.isTextual() ? edge.asText() : null);
    }

    private static String colour(String value, String field) {
        if (value == null || !value.matches("#[0-9a-fA-F]{6}"))
            throw new IllegalArgumentException("A die " + field + " colour must be #rrggbb.");
        return value.toLowerCase(Locale.ROOT);
    }
}
