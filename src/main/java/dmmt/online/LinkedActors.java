package dmmt.online;

import dmmt.service.JsonMappers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Task K7: host-linked actor data, the browser half of acting on another character's sheet (schema reference, "Host-linked
 * actors (K7)"). Every client holds a copy of each party member's identity, level, core tracks and effects, which the host
 * sends on joining and after every change of a sheet (`sheetChanged`), so a v2 workflow can target another character and stage
 * its change without a host request before the action or a roll. The batch applies such a change to the live sheet in its own
 * transaction and refuses it (409) when the copy the browser staged from is stale.
 */
final class LinkedActors {
    private static final ObjectMapper MAPPER = JsonMappers.MAPPER;

    private LinkedActors() { }

    /**
     * Task K8: whether a saved sheet holds character data (its HP track). A sheet that only an effect started (an anyActor target
     * without a sheet, as v1's host stored it) has none and gets no copy.
     */
    static boolean hasCharacter(JsonNode sheet) {
        return sheet != null && sheet.isObject() && sheet.path("hp").isObject();
    }

    /** The copy of an active party member with a saved sheet that clients turn into a v2 actor snapshot. */
    static ObjectNode snapshot(String id, String name, JsonNode sheet) {
        ObjectNode out = MAPPER.createObjectNode().put("id", id).put("name", name).put("level", Math.max(1, sheet.path("level").asInt(1)));
        for (String field : new String[] {"hp", "stress", "hope", "armorTrack"}) {
            JsonNode track = sheet.path(field);
            out.putObject(field).put("on", Math.max(0, track.path("on").asInt())).put("slots", Math.max(0, track.path("slots").asInt()));
        }
        out.put("permanentHp", Math.max(0, sheet.path("permanentHp").asInt()));
        int locked = 0;
        ArrayNode effects = out.putArray("effects");
        for (JsonNode effect : sheet.path("effects")) {
            if (!effect.isObject()) continue;
            locked += Math.max(0, effect.path("lockedHp").asInt());
            // A DM-managed effect (a secret curse) stays private: no automation reads another character's DM effects.
            if (effect.path("dmManaged").asBoolean()) continue;
            String key = effect.path("key").asText("");
            ObjectNode copy = effects.addObject().put("id", effect.path("id").asText(""))
                    .put("key", key.isEmpty() ? effect.path("name").asText("") : key);
            String source = effect.path("sourceKey").isTextual() ? effect.path("sourceKey").asText() : effect.path("source").asText(null);
            if (source != null) copy.put("source", source);
            if (effect.path("sourceActorId").isTextual()) copy.put("sourceActorId", effect.path("sourceActorId").asText());
            if (effect.path("group").isTextual() && !effect.path("group").asText().isEmpty()) copy.put("group", effect.path("group").asText());
            if ("permanent".equals(effect.path("until").asText())) copy.put("protected", true);
        }
        out.put("lockedHp", locked);
        return out;
    }

    /** A {@code linkedActors} message: the given copies, the IDs of actors no longer linked and whether it replaces every copy. */
    static ObjectNode message(Iterable<ObjectNode> actors, Iterable<String> removed, boolean full) {
        ObjectNode message = MAPPER.createObjectNode().put("type", "linkedActors").put("full", full);
        ArrayNode list = message.putArray("actors");
        actors.forEach(list::add);
        ArrayNode gone = message.putArray("removed");
        removed.forEach(gone::add);
        return message;
    }
}
