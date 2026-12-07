package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.log.Log;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Writes one INFO line per sheet write that changed something a player cares about: marked HP and Stress, Hope, armor
 * slots, gold, resources and feature uses, items, equipment, domain cards, effects and level, with the character's name,
 * its player's name and who made the change ({@link ActingPerson}). Sheets are compared as stored, before and after.
 */
final class SheetChangeLog implements CampaignStore.SheetChangeListener {
    private static final Log LOG = Log.of(SheetChangeLog.class);

    private final Supplier<Campaign> campaign;

    SheetChangeLog(Supplier<Campaign> campaign) {
        this.campaign = campaign;
    }

    @Override
    public void sheetWritten(String campaignId, String actorId, JsonNode before, JsonNode after) {
        if (!LOG.isInfoEnabled()) return;
        List<String> changes = changes(before, after);
        if (changes.isEmpty()) return;
        String who = ActingPerson.name();
        String character = characterLabel(actorId, after);
        String owner = ownerName(actorId);
        boolean byOwner = owner != null && owner.equals(who);
        LOG.info("{}: {}{}", character, String.join("; ", changes), byOwner ? "" : " (by " + who + ")");
    }

    /** "Aria (Lukas)": the character and its player; the character alone when the DM owns it. */
    private String characterLabel(String actorId, JsonNode sheet) {
        Campaign c = campaign.get();
        Campaign.Actor actor = c == null ? null : c.actor(actorId);
        String name = actor != null ? actor.getName() : sheet.path("name").asText(actorId);
        String owner = ownerName(actorId);
        return owner == null ? name : name + " (" + owner + ")";
    }

    private String ownerName(String actorId) {
        Campaign c = campaign.get();
        Campaign.Actor actor = c == null ? null : c.actor(actorId);
        Campaign.Player player = actor == null || actor.getOwnerId() == null ? null : c.player(actor.getOwnerId());
        return player == null ? null : player.getName();
    }

    /** The changes between two stored sheets, in words; empty when nothing tracked changed (or there is no earlier sheet). */
    static List<String> changes(JsonNode before, JsonNode after) {
        List<String> out = new ArrayList<>();
        if (before == null || before.isMissingNode() || before.isNull()) {
            if (after != null && after.has("name")) out.add("sheet created");
            return out;
        }
        text(out, "renamed", before.path("name"), after.path("name"));
        number(out, "level", before.path("level"), after.path("level"));
        track(out, "HP marked", before.path("hp"), after.path("hp"));
        track(out, "Stress marked", before.path("stress"), after.path("stress"));
        track(out, "Hope", before.path("hope"), after.path("hope"));
        track(out, "Armor slots marked", before.path("armorTrack"), after.path("armorTrack"));
        number(out, "scars", before.path("scars"), after.path("scars"));
        numbers(out, "gold", before.path("gold"), after.path("gold"));
        numbers(out, "resource", before.path("resources"), after.path("resources"));
        numbers(out, "uses of", before.path("usage"), after.path("usage"));
        traits(out, before.path("traits"), after.path("traits"));
        counted(out, "item", before.path("inventory"), after.path("inventory"));
        named(out, "equipped weapon", "unequipped weapon", before.path("activeWeapons"), after.path("activeWeapons"));
        text(out, "armor", before.path("activeArmor").path("name"), after.path("activeArmor").path("name"));
        named(out, "carries", "no longer carries", before.path("carriedWeapons"), after.path("carriedWeapons"));
        named(out, "loadout card added", "loadout card removed", before.path("loadout"), after.path("loadout"));
        named(out, "vault card added", "vault card removed", before.path("vault"), after.path("vault"));
        named(out, "effect added", "effect ended", before.path("effects"), after.path("effects"));
        return out;
    }

    private static void text(List<String> out, String what, JsonNode before, JsonNode after) {
        String a = before.asText(""), b = after.asText("");
        if (!a.equals(b)) out.add(what + " " + (a.isEmpty() ? "(none)" : "'" + a + "'") + " -> "
                + (b.isEmpty() ? "(none)" : "'" + b + "'"));
    }

    private static void number(List<String> out, String what, JsonNode before, JsonNode after) {
        if (!before.isNumber() && !after.isNumber()) return;
        double a = before.asDouble(0), b = after.asDouble(0);
        if (a != b) out.add(what + " " + format(a) + " -> " + format(b) + " (" + (b > a ? "+" : "") + format(b - a) + ")");
    }

    /** A slot track: the marked count, with the slot count when that changed too. */
    private static void track(List<String> out, String what, JsonNode before, JsonNode after) {
        number(out, what, before.path("on"), after.path("on"));
        if (before.path("slots").asInt(0) != after.path("slots").asInt(0))
            out.add(what.replace(" marked", "") + " slots " + before.path("slots").asInt(0) + " -> " + after.path("slots").asInt(0));
    }

    /** A number, or an object of numbers (gold in handfuls and bags, resources, uses), compared field by field. */
    private static void numbers(List<String> out, String what, JsonNode before, JsonNode after) {
        if (before.isNumber() || after.isNumber()) {
            number(out, what, before, after);
            return;
        }
        Set<String> keys = new LinkedHashSet<>();
        before.fieldNames().forEachRemaining(keys::add);
        after.fieldNames().forEachRemaining(keys::add);
        for (String key : keys) {
            JsonNode a = before.path(key), b = after.path(key);
            if (a.isNumber() || b.isNumber()) number(out, what + " " + key, a, b);
            else if (a.isObject() || b.isObject()) numbers(out, what + " " + key, a, b);
        }
    }

    private static void traits(List<String> out, JsonNode before, JsonNode after) {
        Map<String, Boolean> was = new LinkedHashMap<>();
        for (JsonNode trait : before) was.put(trait.path("name").asText(), trait.path("marked").asBoolean());
        for (JsonNode trait : after) {
            Boolean marked = was.get(trait.path("name").asText());
            if (marked != null && marked != trait.path("marked").asBoolean())
                out.add("trait " + trait.path("name").asText() + (marked ? " unmarked" : " marked"));
        }
    }

    /** Items by name with their quantities (a row without {@code qty} counts 1). */
    private static void counted(List<String> out, String what, JsonNode before, JsonNode after) {
        Map<String, Integer> a = quantities(before), b = quantities(after);
        Set<String> names = new LinkedHashSet<>(a.keySet());
        names.addAll(b.keySet());
        for (String name : names) {
            int was = a.getOrDefault(name, 0), now = b.getOrDefault(name, 0);
            if (was == now) continue;
            if (was == 0) out.add(what + " added '" + name + "'" + (now == 1 ? "" : " x" + now));
            else if (now == 0) out.add(what + " removed '" + name + "'" + (was == 1 ? "" : " x" + was));
            else out.add(what + " '" + name + "' " + was + " -> " + now);
        }
    }

    private static Map<String, Integer> quantities(JsonNode rows) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (JsonNode row : rows) out.merge(row.path("name").asText("?"), row.path("qty").asInt(1), Integer::sum);
        return out;
    }

    /** Rows by name: names that appear, and names that are gone. */
    private static void named(List<String> out, String added, String removed, JsonNode before, JsonNode after) {
        List<String> a = names(before), b = names(after);
        List<String> gone = new ArrayList<>(a), come = new ArrayList<>(b);
        for (String name : b) gone.remove(name);
        for (String name : a) come.remove(name);
        for (String name : come) out.add(added + " '" + name + "'");
        for (String name : gone) out.add(removed + " '" + name + "'");
    }

    private static List<String> names(JsonNode rows) {
        List<String> out = new ArrayList<>();
        for (Iterator<JsonNode> it = rows.elements(); it.hasNext(); ) {
            JsonNode row = it.next();
            String name = row.isTextual() ? row.asText() : row.path("name").asText("");
            if (!name.isEmpty()) out.add(name);
        }
        return out;
    }

    private static String format(double value) {
        return value == Math.rint(value) ? String.valueOf((long) value) : String.valueOf(value);
    }

}
