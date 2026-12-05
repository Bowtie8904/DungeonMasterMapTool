package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.testkit.Json;

/**
 * Test helper: automation batch requests in the shape the browser's commit sends ({@code version}, {@code actorId},
 * {@code label}, {@code rule}, {@code source}, {@code sources}, {@code operations}), and the sheets they apply to.
 */
final class BatchRequests {
    private BatchRequests() {
    }

    /** A request of {@code actor} running {@code rule} of the source {@code key} (named {@code name}, of {@code kind}). */
    static ObjectNode request(String actor, String key, String name, String kind, String rule) {
        ObjectNode request = Json.obj().put("version", 1).put("actorId", actor).put("label", name).put("rule", rule);
        request.putObject("source").put("key", key).put("name", name);
        source(request, key, name, kind);
        request.putArray("operations");
        return request;
    }

    /** Declares another source of the acting character in the request's sources. */
    static ObjectNode source(ObjectNode request, String key, String name, String kind) {
        request.withObject("/sources").putObject(key).putNull("expected").put("kind", kind).put("name", name);
        return request;
    }

    /** Appends an operation of {@code type}. */
    static ObjectNode op(ObjectNode request, String type) {
        return request.withArray("operations").addObject().put("type", type);
    }

    /** A {@code change} of a core track of {@code actor}: {@code clear} lowers, any other operation raises the marked value. */
    static ObjectNode change(ObjectNode request, String actor, String track, String operation, int requested, int amount, int before) {
        ObjectNode change = op(request, "change").put("operation", operation).put("requested", requested).put("amount", amount)
                .put("before", before).put("after", "clear".equals(operation) ? before - amount : before + amount);
        change.putObject("resource").putObject("resource").put("actor", actor).put("track", track);
        return change;
    }

    /** A {@code spend} of a core track ({@code track}) of {@code actor}: marks Stress or spends Hope. */
    static ObjectNode spendTrack(ObjectNode request, String actor, String track, int amount, int before) {
        int after = "hope".equals(track) ? before - amount : before + amount;
        ObjectNode spend = op(request, "spend").put("amount", amount).put("before", before).put("after", after);
        spend.putObject("resource").putObject("resource").put("actor", actor).put("track", track);
        return spend;
    }

    /** A {@code spend} of a shared pool of {@code actor}. */
    static ObjectNode spendPool(ObjectNode request, String actor, String pool, int amount, int before) {
        ObjectNode spend = op(request, "spend").put("amount", amount).put("before", before).put("after", before - amount);
        spend.putObject("resource").putObject("resource").put("actor", actor).put("pool", pool);
        return spend;
    }

    /** A {@code use} of a source's counter. */
    static ObjectNode use(ObjectNode request, String key, String counter, int used, int max, String per) {
        return op(request, "use").put("source", key).put("counter", counter).put("used", used).put("max", max).put("per", per);
    }

    /** A {@code report} line of a source. */
    static ObjectNode report(ObjectNode request, String key, String text) {
        return op(request, "report").put("source", key).put("text", text);
    }

    /** An {@code applyEffect} of {@code effect} on {@code holder}, by the source {@code key}. */
    static ObjectNode applyEffect(ObjectNode request, String holder, String id, String key, JsonNode effect) {
        ObjectNode apply = op(request, "applyEffect").put("holder", holder).put("id", id).put("source", key);
        apply.set("effect", effect.deepCopy());
        apply.putObject("params");
        return apply;
    }

    /** A plain {@code roll} of dice with {@code sides} sides and the given faces, rolled by {@code source}. */
    static ObjectNode plainRoll(ObjectNode request, String source, int sides, int... faces) {
        ObjectNode roll = Json.obj("""
                {'kind':'plain','tags':[],'weapon':false,'magic':false,'weaponName':'','weaponRange':'','ownWeapon':false,'damageSource':'',
                 'spellCard':'','spellDomain':'','attackOutcome':'','hasDuality':false,'hope':0,'fear':0,'critical':false,'outcome':'',
                 'successKnown':false,'success':false,'difficulty':0}""");
        ArrayNode dice = roll.putArray("dice");
        int total = 0;
        for (int face : faces) {
            dice.addObject().put("face", face).put("sides", sides).put("kept", true).put("source", source).put("pool", "dice");
            total += face;
        }
        roll.put("total", total);
        ObjectNode op = op(request, "roll");
        op.putObject("roll").set("roll", roll);
        return op;
    }

    /** A character with 6 HP and Stress slots, 6 Hope slots and 3 Armor slots, the given marked values and no effects. */
    static ObjectNode character(String name, int level, int hp, int stress, int hope) {
        ObjectNode sheet = Json.obj().put("name", name).put("level", level);
        sheet.putObject("hp").put("slots", 6).put("total", 12).put("on", hp);
        sheet.putObject("stress").put("slots", 6).put("total", 12).put("on", stress);
        sheet.putObject("hope").put("slots", 6).put("total", 6).put("on", hope);
        sheet.putObject("armorTrack").put("slots", 3).put("total", 12).put("on", 0);
        sheet.put("permanentHp", 0);
        sheet.putArray("effects");
        return sheet;
    }

    /** A sheet row of a test catalog entry (its name, automation and the instance ID {@code key}). */
    static ObjectNode row(JsonNode entry, String key) {
        ObjectNode row = Json.obj().put("name", entry.path("name").asText());
        if (entry.has("automation")) row.set("automation", entry.path("automation").deepCopy());
        return row.put("instanceId", key);
    }
}
