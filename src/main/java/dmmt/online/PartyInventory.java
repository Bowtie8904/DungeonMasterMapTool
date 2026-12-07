package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;

/**
 * The campaign's shared party inventory: a sheet-shaped record ({@code gold, inventory, carriedWeapons, carriedArmor,
 * transferClaims, revision}) stored under the reserved id {@link #ID} beside the actor sheets. No actor ever has that id
 * ({@link Campaign#actor(String)} never returns one for it). Its rows have the shapes of a character sheet's rows, so
 * {@link ChatCards} moves units between it and the sheets; every row is capped at {@link #ROW_CAP}.
 */
final class PartyInventory {
    private PartyInventory() { }

    /** The reserved sheet id of the party inventory. */
    static final String ID = "party-inventory";
    /** The most units of one row (an item stack, or copies of one weapon or armor). */
    static final int ROW_CAP = 99;
    static final List<String> LISTS = List.of("inventory", "carriedWeapons", "carriedArmor");

    static boolean is(String id) {
        return ID.equals(id);
    }

    static ObjectNode empty() {
        return normalize(JsonNodeFactory.instance.objectNode());
    }

    /** Fills missing parts (gold 0, empty lists, no claims, revision 0); keeps everything else. */
    static ObjectNode normalize(ObjectNode party) {
        if (!party.path("gold").canConvertToInt() || party.path("gold").asInt() < 0) party.put("gold", Math.max(0, party.path("gold").asInt(0)));
        for (String list : LISTS) if (!party.path(list).isArray()) party.putArray(list);
        if (!party.path("transferClaims").isObject()) party.putObject("transferClaims");
        if (!party.path("revision").canConvertToLong()) party.put("revision", 0L);
        return party;
    }

    static long revision(JsonNode party) {
        return party.path("revision").asLong(0);
    }

    /** What clients read: {@code {revision, gold, inventory, carriedWeapons, carriedArmor}}. */
    static ObjectNode state(JsonNode party) {
        ObjectNode state = JsonNodeFactory.instance.objectNode().put("revision", revision(party)).put("gold", party.path("gold").asInt(0));
        for (String list : LISTS) state.set(list, party.path(list).deepCopy());
        return state;
    }

    /**
     * Applies a client's whole-state save ({@code {revision, gold, inventory, carriedWeapons, carriedArmor}}) to a copy of
     * {@code stored}, keeping its transfer claims and revision. Shapes and bounds only: a whole gold amount, lists of named
     * rows, whole item quantities from 0 to {@link #ROW_CAP}.
     */
    static ObjectNode applyEdit(ObjectNode stored, JsonNode request) {
        if (request == null || !request.isObject() || !request.path("revision").canConvertToLong() || !request.path("revision").isIntegralNumber())
            throw new IllegalArgumentException("Invalid party inventory save.");
        JsonNode gold = request.get("gold");
        if (gold == null || !gold.isIntegralNumber() || !gold.canConvertToInt() || gold.asInt() < 0)
            throw new IllegalArgumentException("Party gold must be a whole amount of at least 0.");
        ObjectNode next = stored.deepCopy();
        next.put("gold", gold.asInt());
        for (String list : LISTS) {
            JsonNode rows = request.get(list);
            if (rows == null || !rows.isArray()) throw new IllegalArgumentException("Party " + list + " must be a list.");
            for (JsonNode row : rows) {
                if (!row.isObject() || !row.path("name").isTextual() || row.path("name").asText().isBlank())
                    throw new IllegalArgumentException("Every party " + list + " row needs a name.");
                if ("inventory".equals(list)) {
                    JsonNode qty = row.get("qty");
                    if (qty == null || !qty.isIntegralNumber() || qty.asLong() < 0 || qty.asLong() > ROW_CAP)
                        throw new IllegalArgumentException("Party item quantities are whole numbers from 0 to " + ROW_CAP + ".");
                }
            }
            next.set(list, rows.deepCopy());
        }
        return next;
    }
}
