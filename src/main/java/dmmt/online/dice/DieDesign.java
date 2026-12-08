package dmmt.online.dice;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Locale;

/**
 * How one die of the physical dice tray looks ({@code DieDesign} in {@code web/src/dice3d/types.ts}): body colour, number
 * colour, optional edge colour (all {@code #rrggbb}; without an edge colour the face edges are a dark line), surface finish,
 * and optionally a generated texture (with its pattern colour, strength 0..1 and variation seed) and a number font. Without
 * a texture the body is a solid colour; without a font the numbers are sans-serif. The DM app draws the body colour and its
 * own font, whatever the texture and font.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record DieDesign(String body, String ink, String finish, String edge, String texture, String pattern, Double strength,
                        Integer seed, String font) {
    public static final List<String> FINISHES = List.of("matte", "gloss", "metal", "glass");
    public static final List<String> TEXTURES = List.of("gradient", "marble", "wood", "stone", "nebula", "flakes", "swirl", "scales");
    public static final List<String> FONTS = List.of("serif", "medieval", "roadrage");
    /** Seeds are 0..MAX_SEED. */
    public static final int MAX_SEED = 9999;

    public DieDesign {
        body = colour(body, "body");
        ink = colour(ink, "ink");
        edge = edge == null ? null : colour(edge, "edge");
        pattern = pattern == null ? null : colour(pattern, "pattern");
        if (finish == null || !FINISHES.contains(finish))
            throw new IllegalArgumentException("A die finish must be matte, gloss, metal or glass.");
        if (texture != null && !TEXTURES.contains(texture))
            throw new IllegalArgumentException("A die texture must be one of " + String.join(", ", TEXTURES) + ".");
        if (strength != null && !(strength >= 0 && strength <= 1))
            throw new IllegalArgumentException("A die texture strength must be between 0 and 1.");
        if (seed != null && (seed < 0 || seed > MAX_SEED))
            throw new IllegalArgumentException("A die texture seed must be between 0 and " + MAX_SEED + ".");
        if (font != null && !FONTS.contains(font))
            throw new IllegalArgumentException("A die font must be one of " + String.join(", ", FONTS) + ".");
    }

    /** A design without an edge colour, texture or font. */
    public DieDesign(String body, String ink, String finish) {
        this(body, ink, finish, null);
    }

    /** A design without texture or font. */
    public DieDesign(String body, String ink, String finish, String edge) {
        this(body, ink, finish, edge, null, null, null, null, null);
    }

    /** A design from its JSON form; an invalid one is refused with {@link IllegalArgumentException}. */
    public static DieDesign parse(JsonNode node) {
        if (node == null || !node.isObject() || !node.path("body").isTextual() || !node.path("ink").isTextual()
                || !node.path("finish").isTextual())
            throw new IllegalArgumentException("A die design needs body, ink and finish.");
        JsonNode strength = optional(node, "strength", JsonNode::isNumber, "A die texture strength must be a number.");
        JsonNode seed = optional(node, "seed", JsonNode::isIntegralNumber, "A die texture seed must be a whole number.");
        return new DieDesign(node.path("body").asText(), node.path("ink").asText(), node.path("finish").asText(),
                text(node, "edge", "A die edge colour must be #rrggbb."),
                text(node, "texture", "A die texture must be text."),
                text(node, "pattern", "A die pattern colour must be #rrggbb."),
                strength == null ? null : strength.asDouble(),
                seed == null ? null : seed.canConvertToInt() ? seed.asInt() : -1,
                text(node, "font", "A die font must be text."));
    }

    private static String text(JsonNode node, String field, String error) {
        JsonNode value = optional(node, field, JsonNode::isTextual, error);
        return value == null ? null : value.asText();
    }

    private static JsonNode optional(JsonNode node, String field, java.util.function.Predicate<JsonNode> valid, String error) {
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) return null;
        if (!valid.test(value)) throw new IllegalArgumentException(error);
        return value;
    }

    private static String colour(String value, String field) {
        if (value == null || !value.matches("#[0-9a-fA-F]{6}"))
            throw new IllegalArgumentException("A die " + field + " colour must be #rrggbb.");
        return value.toLowerCase(Locale.ROOT);
    }
}
