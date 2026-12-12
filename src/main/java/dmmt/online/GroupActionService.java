package dmmt.online;

import dmmt.log.Log;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.text.TextCatalog;
import io.javalin.Javalin;
import io.javalin.http.Context;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Group Action Rolls: the DM's prompt ({@link #start}), the players' lead ({@code POST /api/group-action}: lead, stepDown), the DM's
 * results and end ({@link #mark}, {@link #end}), the linking of the support and lead rolls and the end of every group action with the
 * scene. The open group actions are campaign state ({@link Campaign#getGroupActions}), saved with an action's chat message in one
 * store transaction, published without their Difficulty as the map state key {@code groupActions} and reported in full to the DM's
 * window ({@code Host.groupActionsChanged}).
 *
 * <p>The rolls need no host round trip before the dice: a reaction roll tagged {@code groupSupport:<id>} joins as a support roll, and
 * the leader's action roll tagged {@code groupLead:<id>} (made from the map panel with the requested trait and the supporters' bonus
 * in its breakdown) is the lead roll that ends the group action. Locking: every operation holds the shared lock.
 */
final class GroupActionService extends SessionService {

    GroupActionService(ServerContext session) {
        super(session);
    }

    @Override
    void registerRoutes(Javalin app) {
        app.post("/api/group-action", this::handleAction);
    }

    void handleAction(Context ctx) {
        synchronized (lock) {
            String playerId = players().requirePlayer(ctx);
            if (playerId == null) return;
            String error;
            int status = 400;
            if (ctx.bodyAsBytes().length > config.maxMessageBytes()) {
                json(ctx, 413, errorBody(TextCatalog.sharedText("groupAction.error.request")));
                return;
            }
            try {
                JsonNode request = MAPPER.readTree(ctx.body());
                if (request == null || !request.isObject()) error = TextCatalog.sharedText("groupAction.error.request");
                else {
                    Campaign c = campaign();
                    Campaign.Actor actor = c == null ? null : c.actor(request.path("actorId").asText(""));
                    ObjectNode group = c == null ? null : find(request.path("groupId").asText(""));
                    if (actor == null || !playerId.equals(actor.getOwnerId()) || actor.isDisabled()) {
                        error = TextCatalog.sharedText("groupAction.error.owner");
                        status = 403;
                    } else if (group == null) {
                        error = TextCatalog.sharedText("groupAction.error.gone");
                        status = 409;
                    } else {
                        error = switch (request.path("action").asText("")) {
                            case "lead" -> lead(actor, group);
                            case "stepDown" -> stepDown(actor, group);
                            default -> TextCatalog.sharedText("groupAction.error.request");
                        };
                        status = 409;
                    }
                }
            } catch (JsonProcessingException e) {
                error = TextCatalog.sharedText("groupAction.error.request");
            }
            if (error == null) json(ctx, 200, MAPPER.createObjectNode().put("ok", true));
            else json(ctx, status, errorBody(error));
        }
    }

    // ---- DM ----

    /**
     * Starts a group action and posts its prompt: {@code trait} the trait every roll of it uses (any case), {@code difficulty} the
     * hidden Difficulty (null: the DM judges each support roll). Returns an error message or null.
     */
    String start(String trait, Integer difficulty) {
        synchronized (lock) {
            Campaign c = campaign();
            if (c == null) return "No online session is running.";
            String canonical = trait == null ? null
                    : GroupActionRules.TRAITS.stream().filter(t -> t.equalsIgnoreCase(trait.strip())).findFirst().orElse(null);
            if (canonical == null) return TextCatalog.sharedText("groupAction.error.trait");
            if (difficulty != null && (difficulty < 1 || difficulty > 99)) return TextCatalog.sharedText("groupAction.error.difficulty");
            if (!c.getGroupActions().isEmpty()) return TextCatalog.sharedText("groupAction.error.running");
            ObjectNode group = GroupActionRules.newGroup(canonical, difficulty);
            ObjectNode message = chat().chatMessage("dm", "DM", null, TextCatalog.sharedText("chat.groupActionPrompt", Map.of("trait", canonical)));
            message.putObject("groupActionPrompt").put("id", group.path("id").asText()).put("trait", canonical);
            // The prompt message goes with its group action: once it ends (lead roll, End, the scene's end) it is deleted.
            linkPrompt(group, message);
            return save(List.of(message), withGroup(group), "Could not start the group action");
        }
    }

    /** Ends a group action without a lead roll. Returns an error message or null. */
    String end(String groupId) {
        synchronized (lock) {
            if (campaign() == null) return "No online session is running.";
            ObjectNode group = find(groupId);
            if (group == null) return TextCatalog.sharedText("groupAction.error.gone");
            return save(List.of(), withoutGroup(group), "Could not end the group action");
        }
    }

    /** The DM sets a supporter's result ({@code success} null: back to the Difficulty's judgement). Returns an error message or null. */
    String mark(String groupId, String actorId, Boolean success) {
        synchronized (lock) {
            if (campaign() == null) return "No online session is running.";
            ObjectNode group = find(groupId);
            if (group == null) return TextCatalog.sharedText("groupAction.error.gone");
            ObjectNode supporter = actorId == null ? null : GroupActionRules.supporter(group, actorId);
            if (supporter == null) return TextCatalog.sharedText("groupAction.error.supporter");
            if (success == null) {
                supporter.remove("marked");
                GroupActionRules.judge(group, supporter);
            } else supporter.put("success", success).put("marked", true);
            return save(List.of(), withGroup(group), "Could not set the support result");
        }
    }

    // ---- players ----

    /** The character takes the lead: nobody leads yet and the character did not support. */
    private String lead(Campaign.Actor actor, ObjectNode group) {
        if (GroupActionRules.supporter(group, actor.getId()) != null)
            return TextCatalog.sharedText("groupAction.error.supported", Map.of("name", actor.getName()));
        if (group.path("leader").isObject()) return TextCatalog.sharedText("groupAction.error.leaderTaken");
        group.putObject("leader").put("actorId", actor.getId()).put("name", actor.getName());
        return save(List.of(), withGroup(group), "Could not set the group action's leader");
    }

    /** The leader steps down before their lead roll; the lead is open again. */
    private String stepDown(Campaign.Actor actor, ObjectNode group) {
        if (!GroupActionRules.isLeader(group, actor.getId())) return TextCatalog.sharedText("groupAction.error.notLeader");
        group.remove("leader");
        return save(List.of(), withGroup(group), "Could not step down as the group action's leader");
    }

    // ---- linking rolls ----

    /**
     * Links a just posted roll of {@code playerId}'s character: a support roll of a character that neither supports nor leads yet
     * joins the group action (judged against the hidden Difficulty), and the leader's lead roll ends it. Runs after the roll was
     * posted; a failure to save is logged (the roll stands).
     */
    void afterRoll(String playerId, ObjectNode roll) {
        synchronized (lock) {
            Campaign c = campaign();
            if (c == null || c.getGroupActions().isEmpty()) return;
            Campaign.Actor roller = c.actor(roll.path("actorId").asText(""));
            if (roller == null || !playerId.equals(roller.getOwnerId())) return;
            String leadGroup = GroupActionRules.leadGroupId(roll);
            if (leadGroup != null) {
                ObjectNode group = find(leadGroup);
                if (group != null && GroupActionRules.isLeader(group, roller.getId()))
                    save(List.of(), withoutGroup(group), "Could not end the group action with its lead roll");
                return;
            }
            String supportGroup = GroupActionRules.supportGroupId(roll);
            ObjectNode group = supportGroup == null ? null : find(supportGroup);
            if (group == null || GroupActionRules.supporter(group, roller.getId()) != null || GroupActionRules.isLeader(group, roller.getId()))
                return;
            ObjectNode supporter = ((ArrayNode) group.withArray("supporters")).addObject().put("actorId", roller.getId())
                    .put("name", roller.getName());
            supporter.set("roll", GroupActionRules.rollSlot(roll));
            GroupActionRules.judge(group, supporter);
            save(List.of(), withGroup(group), "Could not link a support roll to its group action");
        }
    }

    /** A roll update of a linked support roll refreshes its slot and judgement. */
    void rollUpdated(ObjectNode roll) {
        synchronized (lock) {
            Campaign c = campaign();
            if (c == null || c.getGroupActions().isEmpty()) return;
            for (ObjectNode original : c.getGroupActions()) {
                ObjectNode group = original.deepCopy();
                boolean changed = false;
                for (JsonNode supporter : group.path("supporters")) {
                    JsonNode slot = supporter.path("roll");
                    if (slot.path("id").asLong(-1) != roll.path("id").asLong() || slot.path("ts").asLong(-1) != roll.path("ts").asLong()) continue;
                    ObjectNode refreshed = GroupActionRules.rollSlot(roll);
                    if (refreshed.equals(slot)) continue;
                    ((ObjectNode) supporter).set("roll", refreshed);
                    GroupActionRules.judge(group, (ObjectNode) supporter);
                    changed = true;
                }
                if (changed) {
                    save(List.of(), withGroup(group), "Could not refresh a group action's support roll");
                    return;
                }
            }
        }
    }

    /** Ends every open group action (a new session or the end of a scene). */
    void clearGroups() {
        synchronized (lock) {
            Campaign c = campaign();
            if (c == null || c.getGroupActions().isEmpty()) return;
            save(List.of(), List.of(), "Could not clear the group actions");
        }
    }

    // ---- saving ----

    /** A copy of the open group action {@code id} (changed copies replace it when saved), or null. */
    private ObjectNode find(String id) {
        for (ObjectNode group : campaign().getGroupActions()) if (id.equals(group.path("id").asText())) return group.deepCopy();
        return null;
    }

    private List<ObjectNode> withGroup(ObjectNode group) {
        List<ObjectNode> next = new ArrayList<>();
        boolean replaced = false;
        for (ObjectNode existing : campaign().getGroupActions()) {
            if (existing.path("id").asText().equals(group.path("id").asText())) {
                next.add(group);
                replaced = true;
            } else next.add(existing.deepCopy());
        }
        if (!replaced) next.add(group);
        return next;
    }

    private List<ObjectNode> withoutGroup(ObjectNode group) {
        List<ObjectNode> next = new ArrayList<>();
        for (ObjectNode existing : campaign().getGroupActions())
            if (!existing.path("id").asText().equals(group.path("id").asText())) next.add(existing.deepCopy());
        return next;
    }

    /**
     * Saves the new chat messages and the open group actions in one store transaction; then publishes the group actions (without
     * their Difficulty) to every map, reports them to the DM and delivers the messages. Returns null, or the save error's message
     * after logging {@code failure}.
     */
    private String save(List<ObjectNode> messages, List<ObjectNode> groups, String failure) {
        Campaign c = campaign();
        try {
            store.saveGroupActions(c.getId(), messages, MAPPER.valueToTree(groups));
        } catch (IOException | RuntimeException e) {
            LOG.warn(failure, e);
            return TextCatalog.sharedText("groupAction.error.save");
        }
        List<ObjectNode> ended = ended(c.getGroupActions(), groups);
        c.setGroupActions(new ArrayList<>(groups));
        ArrayNode published = GroupActionRules.publicCopies(groups);
        maps().patchAllMaps(snapshot -> snapshot.set("groupActions", published.deepCopy()));
        host.groupActionsChanged(MAPPER.valueToTree(groups));
        for (ObjectNode message : messages) chat().deliver(message, null, false);
        for (ObjectNode group : ended) deletePrompt(group);
        return null;
    }
}
