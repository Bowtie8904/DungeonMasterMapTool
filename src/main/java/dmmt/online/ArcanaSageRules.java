package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;

/** Additive catalog rules shared by sheet actions and persisted roll reactions. */
final class ArcanaSageRules {
    private ArcanaSageRules() {}

    static int available(JsonNode sheet, String resource) {
        if (List.of("hope", "stress", "hp", "armor").contains(resource)) {
            JsonNode track = sheet.path("armor".equals(resource) ? "armorTrack" : resource);
            return Math.max(0, "hope".equals(resource) ? track.path("on").asInt()
                    : track.path("slots").asInt() - track.path("on").asInt());
        }
        return Math.max(0, sheet.path("resources").path(resource).asInt());
    }
}
