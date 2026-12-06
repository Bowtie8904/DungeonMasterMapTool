package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.service.JsonMappers;

import java.security.SecureRandom;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The pure rules of a Group Action Roll ({@link GroupActionService}): the roll tags that link a support or lead roll to its group
 * action, the supporters' roll slots and results, and the public copy of a group action (wire shape, map state key
 * {@code groupActions}).
 *
 * <p>A group action: {@code {id, createdTs, trait, judged, difficulty?, leader?: {actorId, name}, supporters: [{actorId, name, roll,
 * success?, marked?}]}}. {@code trait} is the trait the DM requested for every roll of it.
 * {@code difficulty} is the DM's hidden Difficulty; it never leaves the host and the DM's window ({@link #publicCopy}).
 */
final class GroupActionRules {
    private static final ObjectMapper MAPPER = JsonMappers.MAPPER;
    static final List<String> TRAITS = List.of("Strength", "Agility", "Finesse", "Instinct", "Presence", "Knowledge");
    /** A support roll's tag: {@code groupSupport:<group id>} on a reaction roll. */
    private static final Pattern SUPPORT_TAG = Pattern.compile("^groupSupport:([a-z0-9]{1,32})$");
    /** A lead roll's tag: {@code groupLead:<group id>} on an action roll. */
    private static final Pattern LEAD_TAG = Pattern.compile("^groupLead:([a-z0-9]{1,32})$");
    private static final String ID_CHARACTERS = "abcdefghijklmnopqrstuvwxyz0123456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private GroupActionRules() {
    }

    /** A new group action ID ({@code [a-z0-9]{12}}). */
    static String newId() {
        StringBuilder id = new StringBuilder();
        for (int i = 0; i < 12; i++) id.append(ID_CHARACTERS.charAt(RANDOM.nextInt(ID_CHARACTERS.length())));
        return id.toString();
    }

    /** A new group action: {@code trait} the requested trait, {@code difficulty} null when unjudged. */
    static ObjectNode newGroup(String trait, Integer difficulty) {
        ObjectNode group = MAPPER.createObjectNode().put("id", newId()).put("createdTs", System.currentTimeMillis()).put("trait", trait);
        group.put("judged", difficulty != null);
        if (difficulty != null) group.put("difficulty", difficulty);
        group.putArray("supporters");
        return group;
    }

    /** The copy of a group action every player sees: without the hidden Difficulty. */
    static ObjectNode publicCopy(JsonNode group) {
        ObjectNode copy = group.deepCopy();
        copy.remove("difficulty");
        return copy;
    }

    static ArrayNode publicCopies(List<ObjectNode> groups) {
        ArrayNode out = MAPPER.createArrayNode();
        for (ObjectNode group : groups) out.add(publicCopy(group));
        return out;
    }

    /** The roll's tags (its comma-separated {@code source}). */
    static List<String> tags(JsonNode roll) {
        return List.of(roll.path("source").asText("").split(","));
    }

    /** The group action a support roll names (a reaction Duality roll), or null. */
    static String supportGroupId(JsonNode roll) {
        return tagged(roll, SUPPORT_TAG, true);
    }

    /** The group action a lead roll names (an action Duality roll), or null. */
    static String leadGroupId(JsonNode roll) {
        return tagged(roll, LEAD_TAG, false);
    }

    private static String tagged(JsonNode roll, Pattern pattern, boolean reaction) {
        List<String> tags = tags(roll);
        if (tags.contains("reaction") != reaction || !"duality".equals(roll.path("kind").asText())) return null;
        for (String tag : tags) {
            Matcher matcher = pattern.matcher(tag);
            if (matcher.matches()) return matcher.group(1);
        }
        return null;
    }

    static boolean isLeader(JsonNode group, String actorId) {
        return actorId.equals(group.path("leader").path("actorId").asText(null));
    }

    static ObjectNode supporter(JsonNode group, String actorId) {
        for (JsonNode supporter : group.path("supporters"))
            if (actorId.equals(supporter.path("actorId").asText())) return (ObjectNode) supporter;
        return null;
    }

    /** A supporter's roll slot from their posted reaction roll: label, total and whether the Duality Dice matched. */
    static ObjectNode rollSlot(JsonNode roll) {
        int hope = roll.path("rolls").path(0).asInt(), fear = roll.path("rolls").path(1).asInt();
        return MAPPER.createObjectNode().put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong())
                .put("label", roll.path("label").asText("")).put("total", roll.path("total").asInt()).put("crit", hope == fear);
    }

    /**
     * Judges a supporter's roll against the hidden Difficulty (a critical always succeeds); an unjudged group action leaves it to
     * the DM, and a result the DM marked stays.
     */
    static void judge(JsonNode group, ObjectNode supporter) {
        if (supporter.path("marked").asBoolean() || !supporter.path("roll").isObject()) return;
        if (!group.path("difficulty").isInt()) {
            supporter.remove("success");
            return;
        }
        JsonNode roll = supporter.path("roll");
        supporter.put("success", roll.path("crit").asBoolean() || roll.path("total").asInt() >= group.path("difficulty").asInt());
    }

    /** The leader's bonus: +1 per succeeded and -1 per failed support roll (open results count nothing). */
    static int modifier(JsonNode group) {
        int modifier = 0;
        for (JsonNode supporter : group.path("supporters"))
            if (supporter.path("success").isBoolean()) modifier += supporter.path("success").asBoolean() ? 1 : -1;
        return modifier;
    }
}
