package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.protocol.ServerMessage;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The host-linked copies of the party members that every player's sheet sees (name, vitals, the uses a restoring source
 * can give back), built from the store when the first player joins and refreshed from each saved sheet.
 *
 * <p>Locking: {@link #linkedCopies}, {@link #linkedCampaignId} and {@link #linkedRestorers} are guarded by the shared lock.
 */
final class LinkedActorCopies extends SessionService {
    /**
     * The host-linked copies of the campaign's party members by actor ID, kept in memory while clients are connected
     * (built from the store when the first client joins) and updated from each saved sheet.
     * Guarded by the shared lock (sheetChanged and the linked-actor helpers it and onConnect call).
     */
    private final Map<String, ObjectNode> linkedCopies = new LinkedHashMap<>();

    // Guarded by the shared lock, with linkedCopies.
    private String linkedCampaignId;

    /**
     * The party members whose sheet holds a source with a {@code restoreUse} step (they see every copy's spent uses).
     * Guarded by the shared lock, with linkedCopies.
     */
    private final Set<String> linkedRestorers = new HashSet<>();

    /** The most spent limited uses a host-linked copy lists. */
    static final int MAX_LINKED_SPENT_USES = 200;
    static final String LINKED_ACTORS_KEY = "linkedActors";

    LinkedActorCopies(ServerContext session) {
        super(session);
    }

    private boolean linkedMember(Campaign.Actor actor) {
        return !actor.isDisabled() && actor.getOwnerId() != null && campaign().player(actor.getOwnerId()) != null;
    }

    /** The host-linked copy of an active party member from its sheet (the store's when {@code sheet} is null), or null. */
    private ObjectNode linkedActor(Campaign.Actor actor, JsonNode sheet) {
        if (!linkedMember(actor)) return null;
        try {
            if (sheet == null) {
                String stored = store.loadSheet(campaign().getId(), actor.getId());
                if (stored == null) return null;
                sheet = MAPPER.readTree(stored);
            }
            // A sheet without character data (one an effect started, selectTargets "anyActor") gets no copy, so the sheet knows
            // the character by identity only and offers it to anyActor alone, not as a party or allActors member.
            if (!LinkedActors.hasCharacter(sheet)) return null;
            ObjectNode copy = LinkedActors.snapshot(actor.getId(), actor.getName(), sheet);
            // The character's spent limited uses (restoreUse). They go only to the
            // character's own player and to players of a character that can restore a use (linkedActorsMessage).
            copy.set("spentUses", linkedSpentUses(sheet));
            if (holdsRestoreUse(sheet)) linkedRestorers.add(actor.getId());
            else linkedRestorers.remove(actor.getId());
            return copy;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Whether a sheet holds a source that declares a {@code restoreUse} step: in its own automation, or in the catalog
     * automation of one of its domain cards (a stored sheet may keep a catalog card's automation as a reference).
     */
    private boolean holdsRestoreUse(JsonNode sheet) {
        if (sheet.toString().contains("\"restoreUse\"")) return true;
        for (String field : List.of("loadout", "vault"))
            for (JsonNode card : sheet.path(field)) {
                String name = card.path("name").asText("");
                if (name.isBlank()) continue;
                try {
                    if (sheets().catalogAutomation("card:" + name, name, MAPPER.nullNode()).toString().contains("\"restoreUse\"")) return true;
                } catch (IllegalArgumentException e) {
                    // An unreadable catalog grants nothing here.
                    LOG.debug("Linked copies: could not read the catalog automation of card {}: {}", name, e.getMessage());
                }
            }
        return false;
    }

    /**
     * The spent limited uses of a sheet as Invigoration lists them (`splendorLimitedFeature`: the v2 counters of a rest,
     * scene or session period, with the source's name, the uses spent and their maximum), without the text. A use of a DM-managed
     * effect is left out, so no player learns that effect's name. Entries of the legacy {@code usage} map are not listed.
     */
    private ArrayNode linkedSpentUses(JsonNode sheet) {
        ArrayNode out = MAPPER.createArrayNode();
        if (!(sheet instanceof ObjectNode node)) return out;
        for (String key : SplendorActions.v2CounterKeys(sheet)) {
            if (out.size() >= MAX_LINKED_SPENT_USES) break;
            if (SplendorActions.dmManagedUse(sheet, key)) continue;
            ObjectNode feature;
            try {
                feature = batches().splendorLimitedFeature(node, key);
            } catch (RuntimeException e) {
                // A use the listing cannot read (a malformed saved entry) is left out; the copy of the rest of the sheet still goes out.
                continue;
            }
            if (feature == null) continue;
            feature.remove("text");
            out.add(feature);
        }
        return out;
    }

    /** The current copies, rebuilt from the store when the campaign changed or no client held them. */
    private Map<String, ObjectNode> linkedCopies() {
        if (!campaign().getId().equals(linkedCampaignId)) {
            linkedCopies.clear();
            linkedRestorers.clear();
            // A copy of the actor list: the desktop host edits the campaign's actors on its own thread.
            for (Campaign.Actor actor : campaign().getActors().toArray(Campaign.Actor[]::new)) {
                ObjectNode copy = linkedActor(actor, null);
                if (copy != null) linkedCopies.put(actor.getId(), copy);
            }
            linkedCampaignId = campaign().getId();
        }
        return linkedCopies;
    }

    /**
     * After a change of an actor's sheet every client gets the full set of copies under one outbox key, so a newer set
     * replaces one still queued and a burst of saves queues one message per connection. Runs under the server lock, as the set a
     * joining client gets (onConnect), so no older copy can follow a newer one.
     */
    void broadcastLinkedActor(Campaign.Actor actor, JsonNode saved) {
        if (channels().clients.isEmpty()) {
            linkedCampaignId = null;
            return;
        }
        Map<String, ObjectNode> copies = linkedCopies();
        ObjectNode copy = linkedActor(actor, saved);
        if (copy == null) {
            copies.remove(actor.getId());
            linkedRestorers.remove(actor.getId());
        } else copies.put(actor.getId(), copy);
        Map<String, String> messages = new HashMap<>();
        for (OnlineClient client : channels().clients.values())
            channels().sendLatestTo(client.ctx, LINKED_ACTORS_KEY, messages.computeIfAbsent(client.playerId, this::linkedActorsMessage));
    }

    /**
     * The full set of host-linked copies (on joining and after each sheet change) for the player {@code playerId}. A
     * copy's spent uses are kept for the character's own player and, when the player has a character that can restore a use
     * ({@code restoreUse}), for every copy; otherwise they are left out.
     */
    String linkedActorsMessage(String playerId) {
        Map<String, ObjectNode> copies = linkedCopies();
        Set<String> own = new HashSet<>();
        for (Campaign.Actor actor : campaign().getActors().toArray(Campaign.Actor[]::new))
            if (playerId != null && playerId.equals(actor.getOwnerId())) own.add(actor.getId());
        boolean restorer = own.stream().anyMatch(linkedRestorers::contains);
        List<ObjectNode> list = new ArrayList<>();
        copies.forEach((id, copy) -> {
            if (restorer || own.contains(id) || !copy.has("spentUses")) list.add(copy);
            else {
                ObjectNode hidden = copy.deepCopy();
                hidden.remove("spentUses");
                list.add(hidden);
            }
        });
        return messageJson(new ServerMessage.LinkedActors(true, list, List.of()));
    }
}
