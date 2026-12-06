package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.text.TextCatalog;
import dmmt.service.JsonMappers;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The chat messages that document a Tag Team Roll ({@link TagTeamService}): one per start, cancel, pick, damage and end. Each is a
 * persisted chat message from the acting character's owner with {@code actorId} the acting character, a plain shared-text summary
 * ({@code tagTeam.event.<kind>}) and the field {@code tagTeamEvent}: {@code {kind, team, hopeSpent?, fearAdded?, hopeGained?,
 * damageTotal?, damageType?}}, {@code team} being the team as it is at that moment. The browser renders the field as a card.
 */
final class TagTeamEvents {
    private static final ObjectMapper MAPPER = JsonMappers.MAPPER;

    /** An event: who acted, the message text and its {@code tagTeamEvent} record. */
    record Event(String actorId, String text, ObjectNode record) {
    }

    private TagTeamEvents() {
    }

    /** {@code initiator} started the team, spending {@code hopeSpent} Hope. */
    static Event start(JsonNode team) {
        String initiator = team.path("initiatorId").asText();
        return new Event(initiator, TextCatalog.sharedText("tagTeam.event.start", Map.of("name", name(team, initiator), "partners",
                others(team, initiator))), record("start", team).put("hopeSpent", team.path("hopeSpent").asInt()));
    }

    /** {@code actorId} cancelled the team; {@code hopeSpent} is the refunded Hope. */
    static Event cancel(JsonNode team, String actorId) {
        return new Event(actorId, TextCatalog.sharedText("tagTeam.event.cancel", Map.of("name", name(team, actorId), "partners",
                others(team, actorId))), record("cancel", team).put("hopeSpent", team.path("hopeSpent").asInt()));
    }

    /** {@code actorId} picked the roll that applies to everyone; with Fear the GM gained {@code fearAdded} Fear. */
    static Event pick(JsonNode team, String actorId) {
        String chosen = team.path("chosen").asText();
        ObjectNode record = record("pick", team);
        if (team.has("fearAdded")) record.put("fearAdded", team.path("fearAdded").asInt());
        return new Event(actorId, TextCatalog.sharedText("tagTeam.event.pick", Map.of("name", name(team, actorId), "chosen",
                name(team, chosen))), record);
    }

    /**
     * The summed damage of a finished team, finished by {@code actorId}; {@code hopeGained} names the participants whose Hope the
     * finish granted (omitted when none).
     */
    static Event damage(JsonNode team, String actorId, List<String> hopeGained) {
        int total = TagTeamRules.damageTotal(team);
        String type = damageType(team);
        ObjectNode record = record("damage", team).put("damageTotal", total).put("damageType", type);
        if (!hopeGained.isEmpty()) {
            ArrayNode gained = record.putArray("hopeGained");
            hopeGained.forEach(gained::add);
        }
        List<String> names = new ArrayList<>();
        for (JsonNode participant : team.path("participants"))
            if (participant.has("damage")) names.add(participant.path("name").asText());
        return new Event(actorId, TextCatalog.sharedText("tagTeam.event.damage", Map.of("names",
                String.join(TextCatalog.sharedJoin("tagTeam.event.namesJoin"), names), "total", total,
                "type", TextCatalog.sharedText("tagTeam.event.type." + type))), record);
    }

    /** {@code actorId} ended the team after a roll, without a refund. */
    static Event end(JsonNode team, String actorId) {
        return new Event(actorId, TextCatalog.sharedText("tagTeam.event.end", Map.of("name", name(team, actorId))), record("end", team));
    }

    /** The type of the summed damage: the chosen type, else the first linked damage roll's, else physical. */
    static String damageType(JsonNode team) {
        if (team.path("damageType").isTextual()) return team.path("damageType").asText();
        for (JsonNode participant : team.path("participants"))
            if (participant.path("damage").path("type").isTextual()) return participant.path("damage").path("type").asText();
        return "physical";
    }

    private static ObjectNode record(String kind, JsonNode team) {
        ObjectNode record = MAPPER.createObjectNode().put("kind", kind);
        record.set("team", team.deepCopy());
        return record;
    }

    /** The name of the participant {@code actorId}. */
    static String name(JsonNode team, String actorId) {
        ObjectNode participant = TagTeamRules.participant(team, actorId);
        return participant == null ? "" : participant.path("name").asText();
    }

    /** The names of the participants other than {@code actorId}, joined. */
    private static String others(JsonNode team, String actorId) {
        List<String> names = new ArrayList<>();
        for (JsonNode participant : team.path("participants"))
            if (!actorId.equals(participant.path("actorId").asText())) names.add(participant.path("name").asText());
        return String.join(TextCatalog.sharedJoin("tagTeam.event.namesJoin"), names);
    }
}
