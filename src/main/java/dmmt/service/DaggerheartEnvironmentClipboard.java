package dmmt.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dmmt.model.DaggerheartAdversary;
import dmmt.model.DaggerheartEnvironment;
import dmmt.model.DmProject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Reads a Daggerheart Companion environment export ({@value #FORMAT}, version 1) from the clipboard. The export's
 * {@code state} block (tokens, note) is ignored: an environment's tokens belong to the map it is active on.
 */
public final class DaggerheartEnvironmentClipboard {
    public static final String FORMAT = "daggerheart-companion/environment";
    /** Neutral frame of environment thumbnails; environments are pictures of places, so they are square. */
    public static final String COLOR = "#596372";
    private static final int MAX_JSON_LENGTH = 1_000_000;
    private static final int MAX_FEATURES = 100;
    private static final int MAX_TEXT_LENGTH = 20_000;

    public record Import(DaggerheartEnvironment environment, String name, String imageUrl) {
        public DmProject.TokenDefinition tokenDefinition() {
            return DmProject.TokenDefinition.builder()
                    .id(UUID.randomUUID().toString()).name(name).color(COLOR)
                    .shape(DmProject.TokenShape.SQUARE).environment(environment).build();
        }
    }

    private final ObjectMapper mapper = JsonMappers.create();

    public Import parse(String json) {
        if (json == null || json.length() > MAX_JSON_LENGTH) {
            throw new IllegalArgumentException("The environment clipboard data is empty or too large.");
        }
        try {
            JsonNode root = mapper.readTree(json);
            if (root == null || !FORMAT.equals(text(root, "format"))
                    || root.path("version").asInt(-1) != 1
                    || !"daggerheart".equals(text(root, "system"))) {
                throw new IllegalArgumentException("Clipboard data is not a supported Daggerheart environment export.");
            }
            JsonNode data = root.path("environment");
            if (!data.isObject()) {
                throw new IllegalArgumentException("The environment export is missing its environment data.");
            }
            String name = requiredText(data, "name");
            DaggerheartEnvironment environment = DaggerheartEnvironment.builder()
                    .sourceId(optionalText(data, "sourceId"))
                    .name(name)
                    .tier(boundedInt(data, "tier", 1, 4))
                    .category(optionalText(data, "category"))
                    .description(optionalText(data, "description"))
                    .impulses(optionalText(data, "impulses"))
                    .difficulty(boundedInt(data, "difficulty", 0, 100))
                    .potentialAdversaries(optionalText(data, "potentialAdversaries"))
                    .features(features(data.path("features")))
                    .build();
            JsonNode token = root.path("token");
            String entryName = token.path("name").isTextual() && !token.path("name").asText().isBlank()
                    ? bounded(token.path("name").asText().trim()) : name;
            return new Import(environment, entryName, optionalText(token, "imageUrl"));
        } catch (IOException exception) {
            throw new IllegalArgumentException("The environment clipboard data is not valid JSON.", exception);
        }
    }

    private static List<DaggerheartAdversary.Feature> features(JsonNode node) {
        if (node.isMissingNode() || node.isNull()) return List.of();
        if (!node.isArray() || node.size() > MAX_FEATURES) {
            throw new IllegalArgumentException("The environment export contains an invalid feature list.");
        }
        List<DaggerheartAdversary.Feature> result = new ArrayList<>();
        for (JsonNode feature : node) {
            if (!feature.isObject()) {
                throw new IllegalArgumentException("The environment export contains an invalid feature.");
            }
            result.add(DaggerheartAdversary.Feature.builder()
                    .name(optionalText(feature, "name"))
                    .classification(optionalText(feature, "classification"))
                    .description(optionalText(feature, "description"))
                    .build());
        }
        return result;
    }

    private static int boundedInt(JsonNode node, String field, int min, int max) {
        JsonNode value = node.path(field);
        if (!value.canConvertToInt() || value.asInt() < min || value.asInt() > max) {
            throw new IllegalArgumentException("The environment export has an invalid " + field + " value.");
        }
        return value.asInt();
    }

    private static String requiredText(JsonNode node, String field) {
        String value = optionalText(node, field);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("The environment export is missing " + field + ".");
        }
        return value;
    }

    private static String optionalText(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) return null;
        if (!value.isTextual()) {
            throw new IllegalArgumentException("The environment export has an invalid " + field + " value.");
        }
        return bounded(value.asText());
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isTextual() ? value.asText() : null;
    }

    private static String bounded(String value) {
        if (value.length() > MAX_TEXT_LENGTH) {
            throw new IllegalArgumentException("The environment export contains a text field that is too long.");
        }
        return value;
    }
}
