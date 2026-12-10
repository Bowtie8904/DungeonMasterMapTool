package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Set;

/**
 * The roll options used on a roll ({@code usedOptions}), which its chat card lists between the roll and its buttons: each
 * option's shown name, what it cost the roller and its source description. The roller's client states them; the host only
 * checks their shape and size, since they are a record for the table and change nothing.
 */
final class UsedRollOptions {
    private static final ObjectMapper MAPPER = SessionService.MAPPER;
    static final int MAX_OPTIONS = 24;
    private static final int MAX_COSTS = 6;
    private static final int MAX_NAME = 120;
    private static final int MAX_AMOUNT = 1000;
    private static final Set<String> TRACK_KINDS = Set.of("hope", "stress", "armor");

    private UsedRollOptions() {
    }

    /** The checked {@code usedOptions} of a roll request: null when absent or empty, else the copied list. */
    static ArrayNode parse(JsonNode msg) {
        if (!msg.hasNonNull("usedOptions")) return null;
        JsonNode list = msg.path("usedOptions");
        if (!list.isArray() || list.size() > MAX_OPTIONS) throw new IllegalArgumentException("Invalid used roll options");
        ArrayNode out = MAPPER.createArrayNode();
        for (JsonNode option : list) out.add(option(option));
        return out.isEmpty() ? null : out;
    }

    /** One checked used option: {@code name}, optional {@code costs} and optional {@code rollSource}. */
    static ObjectNode option(JsonNode option) {
        if (!option.isObject()) throw new IllegalArgumentException("Invalid used roll option");
        JsonNode name = option.path("name");
        if (!name.isTextual() || name.asText().isBlank() || name.asText().length() > MAX_NAME)
            throw new IllegalArgumentException("Invalid used roll option name (maximum " + MAX_NAME + " characters)");
        ObjectNode out = MAPPER.createObjectNode().put("name", name.asText());
        if (option.hasNonNull("costs")) {
            JsonNode costs = option.path("costs");
            if (!costs.isArray() || costs.size() > MAX_COSTS) throw new IllegalArgumentException("Invalid used roll option costs");
            if (!costs.isEmpty()) {
                ArrayNode copied = out.putArray("costs");
                for (JsonNode cost : costs) copied.add(cost(cost));
            }
        }
        ObjectNode source = RollResolver.rollSource(option);
        if (source != null) out.set("rollSource", source);
        return out;
    }

    private static ObjectNode cost(JsonNode cost) {
        String kind = cost.path("kind").asText("");
        int amount = count(cost.path("amount"), 1);
        ObjectNode out = MAPPER.createObjectNode().put("kind", kind).put("amount", amount);
        if (TRACK_KINDS.contains(kind)) return out;
        if ("item".equals(kind)) return out.put("left", count(cost.path("left"), 0));
        if ("resource".equals(kind)) {
            JsonNode label = cost.path("label");
            if (!label.isTextual() || label.asText().isBlank() || label.asText().length() > MAX_NAME)
                throw new IllegalArgumentException("Invalid used roll option cost label");
            return out.put("label", label.asText());
        }
        throw new IllegalArgumentException("Invalid used roll option cost kind");
    }

    private static int count(JsonNode value, int min) {
        if (!value.isIntegralNumber() || value.asLong() < min || value.asLong() > MAX_AMOUNT)
            throw new IllegalArgumentException("Invalid used roll option cost amount");
        return value.asInt();
    }
}
