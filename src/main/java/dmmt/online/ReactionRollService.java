package dmmt.online;

import dmmt.log.Log;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.text.TextCatalog;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reaction Rolls the DM asks for ({@code /reaction <trait> [difficulty]}, an adversary's reaction prompt): the prompt
 * ({@link #start}), the players' reaction rolls it records, the DM's results and end ({@link #mark}, {@link #end}) and the end of
 * every reaction roll with the scene. The open reaction roll is campaign state ({@link Campaign#getReactionRolls}, at most one: a
 * new prompt replaces it), saved with its chat message in one store transaction, published without its Difficulty as the map state
 * key {@code reactionRolls} and reported in full to the DM's window ({@code Host.reactionRollsChanged}).
 *
 * <p>A reaction roll: {@code {id, createdTs, trait, judged, difficulty?, prompt?: {id, ts}, rolls: [{actorId, name, roll, success?, marked?}]}}
 * ({@code prompt}: its chat message, deleted from every chat when the reaction roll ends). The
 * rolls need no host round trip before the dice: a reaction Duality roll tagged {@code reactionPrompt:<id>} of a character that
 * has not rolled for it yet is recorded and judged against the hidden Difficulty (a critical always succeeds). Locking: every
 * operation holds the shared lock.
 */
final class ReactionRollService extends SessionService {
    /** A recorded roll's tag: {@code reactionPrompt:<reaction roll id>} on a reaction roll. */
    private static final Pattern TAG = Pattern.compile("^reactionPrompt:([a-z0-9]{1,32})$");

    ReactionRollService(ServerContext session) {
        super(session);
    }

    // ---- rules ----

    /** A new reaction roll: {@code trait} the requested trait, {@code difficulty} null when the DM judges each roll. */
    static ObjectNode newReaction(String trait, Integer difficulty) {
        ObjectNode reaction = MAPPER.createObjectNode().put("id", GroupActionRules.newId()).put("createdTs", System.currentTimeMillis())
                .put("trait", trait).put("judged", difficulty != null);
        if (difficulty != null) reaction.put("difficulty", difficulty);
        reaction.putArray("rolls");
        return reaction;
    }

    /** The reaction roll a posted roll names (a reaction Duality roll tagged {@code reactionPrompt:<id>}), or null. */
    static String promptId(JsonNode roll) {
        List<String> tags = GroupActionRules.tags(roll);
        if (!tags.contains("reaction") || !"duality".equals(roll.path("kind").asText())) return null;
        for (String tag : tags) {
            Matcher matcher = TAG.matcher(tag);
            if (matcher.matches()) return matcher.group(1);
        }
        return null;
    }

    /** The recorded roll of {@code actorId}, or null. */
    static ObjectNode entry(JsonNode reaction, String actorId) {
        for (JsonNode entry : reaction.path("rolls")) if (actorId.equals(entry.path("actorId").asText())) return (ObjectNode) entry;
        return null;
    }

    // ---- DM ----

    /**
     * Posts a reaction roll prompt and records the rolls made for it: {@code trait} any case, {@code difficulty} the hidden
     * Difficulty (null: the DM judges each roll). A running reaction roll ends. Returns an error message or null.
     */
    String start(String trait, Integer difficulty) {
        synchronized (lock) {
            Campaign c = campaign();
            if (c == null) return "No online session is running.";
            String canonical = trait == null ? null
                    : GroupActionRules.TRAITS.stream().filter(t -> t.equalsIgnoreCase(trait.strip())).findFirst().orElse(null);
            if (canonical == null) return TextCatalog.sharedText("reactionRoll.error.trait");
            if (difficulty != null && (difficulty < 1 || difficulty > 99)) return TextCatalog.sharedText("reactionRoll.error.difficulty");
            ObjectNode reaction = newReaction(canonical, difficulty);
            ObjectNode message = chat().chatMessage("dm", "DM", null, TextCatalog.sharedText("chat.reactionPrompt", Map.of("trait", canonical)));
            message.putObject("reactionPrompt").put("id", reaction.path("id").asText()).put("trait", canonical);
            // The prompt message goes with its reaction roll: once it ends (End, a new prompt, the scene's end) it is deleted.
            linkPrompt(reaction, message);
            return save(List.of(message), List.of(reaction), "Could not start the reaction roll");
        }
    }

    /** Ends a reaction roll: its prompt records no more rolls. Returns an error message or null. */
    String end(String id) {
        synchronized (lock) {
            if (campaign() == null) return "No online session is running.";
            if (find(id) == null) return TextCatalog.sharedText("reactionRoll.error.gone");
            return save(List.of(), List.of(), "Could not end the reaction roll");
        }
    }

    /** The DM sets a roll's result ({@code success} null: back to the Difficulty's judgement). Returns an error message or null. */
    String mark(String id, String actorId, Boolean success) {
        synchronized (lock) {
            if (campaign() == null) return "No online session is running.";
            ObjectNode reaction = find(id);
            if (reaction == null) return TextCatalog.sharedText("reactionRoll.error.gone");
            ObjectNode entry = actorId == null ? null : entry(reaction, actorId);
            if (entry == null) return TextCatalog.sharedText("reactionRoll.error.roller");
            if (success == null) {
                entry.remove("marked");
                GroupActionRules.judge(reaction, entry);
            } else entry.put("success", success).put("marked", true);
            return save(List.of(), List.of(reaction), "Could not set the reaction roll result");
        }
    }

    // ---- linking rolls ----

    /**
     * Records a just posted reaction roll of {@code playerId}'s character for the open reaction roll it names, once per character.
     * Runs after the roll was posted; a failure to save is logged (the roll stands).
     */
    void afterRoll(String playerId, ObjectNode roll) {
        synchronized (lock) {
            Campaign c = campaign();
            if (c == null || c.getReactionRolls().isEmpty()) return;
            String id = promptId(roll);
            ObjectNode reaction = id == null ? null : find(id);
            Campaign.Actor roller = c.actor(roll.path("actorId").asText(""));
            if (reaction == null || roller == null || !playerId.equals(roller.getOwnerId()) || entry(reaction, roller.getId()) != null) return;
            ObjectNode entry = ((ArrayNode) reaction.withArray("rolls")).addObject().put("actorId", roller.getId()).put("name", roller.getName());
            entry.set("roll", GroupActionRules.rollSlot(roll));
            GroupActionRules.judge(reaction, entry);
            save(List.of(), List.of(reaction), "Could not record a reaction roll");
        }
    }

    /** A roll update of a recorded roll refreshes its slot and judgement. */
    void rollUpdated(ObjectNode roll) {
        synchronized (lock) {
            Campaign c = campaign();
            if (c == null || c.getReactionRolls().isEmpty()) return;
            ObjectNode reaction = c.getReactionRolls().getFirst().deepCopy();
            boolean changed = false;
            for (JsonNode entry : reaction.path("rolls")) {
                JsonNode slot = entry.path("roll");
                if (slot.path("id").asLong(-1) != roll.path("id").asLong() || slot.path("ts").asLong(-1) != roll.path("ts").asLong()) continue;
                ObjectNode refreshed = GroupActionRules.rollSlot(roll);
                if (refreshed.equals(slot)) continue;
                ((ObjectNode) entry).set("roll", refreshed);
                GroupActionRules.judge(reaction, (ObjectNode) entry);
                changed = true;
            }
            if (changed) save(List.of(), List.of(reaction), "Could not refresh a reaction roll");
        }
    }

    /** Ends the open reaction roll (a new session or the end of a scene). */
    void clear() {
        synchronized (lock) {
            Campaign c = campaign();
            if (c == null || c.getReactionRolls().isEmpty()) return;
            save(List.of(), List.of(), "Could not clear the reaction rolls");
        }
    }

    // ---- saving ----

    /** A copy of the open reaction roll {@code id} (a changed copy replaces it when saved), or null. */
    private ObjectNode find(String id) {
        for (ObjectNode reaction : campaign().getReactionRolls()) if (reaction.path("id").asText().equals(id)) return reaction.deepCopy();
        return null;
    }

    /**
     * Saves the new chat messages and the open reaction rolls in one store transaction; then publishes them (without their
     * Difficulty) to every map, reports them to the DM and delivers the messages. Returns null, or the save error's message after
     * logging {@code failure}.
     */
    private String save(List<ObjectNode> messages, List<ObjectNode> reactions, String failure) {
        Campaign c = campaign();
        try {
            store.saveReactionRolls(c.getId(), messages, MAPPER.valueToTree(reactions));
        } catch (IOException | RuntimeException e) {
            LOG.warn(failure, e);
            return TextCatalog.sharedText("reactionRoll.error.save");
        }
        List<ObjectNode> ended = ended(c.getReactionRolls(), reactions);
        c.setReactionRolls(new ArrayList<>(reactions));
        ArrayNode published = GroupActionRules.publicCopies(reactions);
        maps().patchAllMaps(snapshot -> snapshot.set("reactionRolls", published.deepCopy()));
        host.reactionRollsChanged(MAPPER.valueToTree(reactions));
        for (ObjectNode message : messages) chat().deliver(message, null, false);
        for (ObjectNode reaction : ended) deletePrompt(reaction);
        return null;
    }
}
