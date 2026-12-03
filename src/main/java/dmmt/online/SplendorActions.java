package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class SplendorActions {
    private SplendorActions() {}

    static int heal(ObjectNode sheet, String resource, int amount) {
        ObjectNode track = (ObjectNode) sheet.path(resource);
        int before = track.path("on").asInt();
        int floor = "hp".equals(resource) ? DeathMoves.hpHealingFloor(sheet) : 0;
        track.put("on", Math.max(floor, before - amount));
        return before - track.path("on").asInt();
    }

    static boolean critical(JsonNode roll) {
        return roll != null && roll.path("rolls").path(0).asInt() > 0
                && roll.path("rolls").path(0).equals(roll.path("rolls").path(1));
    }

    static boolean hopeful(JsonNode roll) {
        return critical(roll) || roll != null && roll.path("rolls").path(0).asInt() > roll.path("rolls").path(1).asInt();
    }

    static Map<String, Integer> allocations(JsonNode input, String caster, Map<String, ObjectNode> eligible, int capacity) {
        if (!input.isArray()) throw new IllegalArgumentException("Choose healing allocations.");
        Map<String, Integer> result = new LinkedHashMap<>();
        int total = 0;
        for (JsonNode entry : input) {
            String id = entry.path("actorId").asText();
            JsonNode amount = entry.path("amount");
            if (id.equals(caster) || !eligible.containsKey(id) || !amount.isInt() || amount.asInt() < 0
                    || result.containsKey(id) || amount.asInt() > DeathMoves.recoverableHp(eligible.get(id)))
                throw new IllegalArgumentException("Healing must target wounded allies and cannot exceed their recoverable HP.");
            total = Math.addExact(total, amount.asInt());
            if (total > capacity) throw new IllegalArgumentException("Not enough unmarked Stress for this healing.");
            result.put(id, amount.asInt());
        }
        if (total < 1) throw new IllegalArgumentException("Allocate at least one HP of healing.");
        return result;
    }

    static ObjectNode zoneEffect(ObjectNode sheet, String caster, String activation, int value) {
        ObjectNode effect = sheet.objectNode().put("id", "zone-" + UUID.randomUUID())
                .put("name", "Zone of Protection").put("kind", "buff").put("until", "manual")
                .put("sourceActorId", caster).put("sourceKey", "card:Zone of Protection")
                .put("protectionZone", true).put("activationId", activation)
                .put("requiresSourceEffect", "Zone of Protection source")
                .put("text", "Reduce damage by the shared Protection value; each use increases it.");
        effect.putArray("mitigation").addObject().put("id", "protection").put("label", "Zone of Protection")
                .put("reduce", value).put("defaultOn", true).put("protectionZone", true);
        return effect;
    }

    static void preserveSave(ObjectNode saved, ObjectNode previous) {
        if (saved.path("longRestRevision").asLong() <= previous.path("longRestRevision").asLong()) {
            for (JsonNode effect : previous.path("effects")) {
                if (!effect.path("healingHands").asBoolean()) continue;
                ArrayNode effects = saved.withArray("effects");
                for (int i = effects.size() - 1; i >= 0; i--)
                    if (effects.path(i).path("id").equals(effect.path("id"))) effects.remove(i);
                effects.add(effect.deepCopy());
            }
        }
        // v1's Resurrection marks the sheet (resurrectionVaulted) and keeps its permanently vaulted cards; a v2 locked card move
        // (moveCard {permanent, locked}, task K8's converted Resurrection) marks only the card (vaultLocked), which stays vaulted alike.
        // Other permanently vaulted cards (a v2 Vitality) are not guarded here, as v1 did not guard them here.
        boolean flagged = previous.path("resurrectionVaulted").asBoolean();
        if (flagged) saved.put("resurrectionVaulted", true);
        else saved.remove("resurrectionVaulted");
        for (JsonNode card : previous.path("vault")) {
            boolean locked = card.path("vaultLocked").asBoolean();
            if (!locked && !(flagged && (card.path("permanentlyVaulted").asBoolean() || "Resurrection".equals(card.path("name").asText()))))
                continue;
            String name = card.path("name").asText();
            ObjectNode permanent = card.deepCopy();
            permanent.put("permanentlyVaulted", true);
            // A save that still keeps a locked card locked in the vault is left as it is (its vault order and refreshed card data included).
            boolean inLoadout = false, kept = false;
            for (JsonNode row : saved.path("loadout")) inLoadout |= name.equals(row.path("name").asText());
            for (JsonNode row : saved.path("vault"))
                kept |= name.equals(row.path("name").asText()) && row.path("permanentlyVaulted").asBoolean() && row.path("vaultLocked").asBoolean();
            if (!flagged && kept && !inLoadout) continue;
            ArrayNode loadout = saved.withArray("loadout"), vault = saved.withArray("vault");
            for (int i = loadout.size() - 1; i >= 0; i--)
                if (name.equals(loadout.path(i).path("name").asText())) loadout.remove(i);
            for (int i = vault.size() - 1; i >= 0; i--)
                if (name.equals(vault.path(i).path("name").asText())) vault.remove(i);
            vault.add(permanent);
        }
    }

    static void vaultResurrection(ObjectNode sheet) {
        vaultResurrection(sheet, "card:Resurrection");
    }

    static void vaultResurrection(ObjectNode sheet, String key) {
        ArrayNode cards = sheet.withArray("loadout");
        String source = key.startsWith("card:Copycat/") ? "Copycat" : "Resurrection";
        for (int i = cards.size() - 1; i >= 0; i--)
            if (source.equals(cards.path(i).path("name").asText())) {
                ObjectNode card = (ObjectNode) cards.remove(i);
                card.put("permanentlyVaulted", true);
                sheet.withArray("vault").add(card);
            }
        sheet.put("resurrectionVaulted", true);
        sheet.put("compendiumRevision", sheet.path("compendiumRevision").asLong() + 1);
    }

    /** Task K7: the key prefix of a v2 counter Invigoration lists and restores ({@code v2:<source instance key>/<counter>}). */
    static final String V2_COUNTER = "v2:";
    private static final List<String> RESTORABLE = List.of("rest", "shortRest", "longRest", "scene", "session");

    /**
     * Task K7 (the R2 carried item, Splendor's listing of v2 use counters): the spent counters of the sheet's v2 sources that reset with
     * a rest, scene or session, as v1's {@code usage} entries are listed, keyed {@code v2:<source>/<counter>}.
     */
    static List<String> v2CounterKeys(JsonNode sheet) {
        List<String> keys = new java.util.ArrayList<>();
        sheet.path("automationState").path("sources").fields().forEachRemaining(source -> source.getValue().path("counters").fields()
                .forEachRemaining(counter -> {
                    if (counter.getValue().path("used").asInt() >= 1 && RESTORABLE.contains(counter.getValue().path("per").asText()))
                        keys.add(V2_COUNTER + source.getKey() + "/" + counter.getKey());
                }));
        return keys;
    }

    /** The saved v2 counter a {@code v2:} key names, or null. */
    private static ObjectNode v2Counter(JsonNode sheet, String key) {
        if (!key.startsWith(V2_COUNTER) || key.lastIndexOf('/') <= V2_COUNTER.length()) return null;
        String source = key.substring(V2_COUNTER.length(), key.lastIndexOf('/'));
        String counter = key.substring(key.lastIndexOf('/') + 1);
        return sheet.path("automationState").path("sources").path(source).path("counters").path(counter) instanceof ObjectNode node ? node : null;
    }

    /**
     * Task K7: Invigoration's listing of a spent v2 counter: the source's name (as its saved record names it) and the text of its sheet
     * row, the uses spent and their maximum (the counter's literal maximum, else the uses spent), or null when it has no spent use.
     */
    static ObjectNode v2LimitedFeature(ObjectNode sheet, String key) {
        ObjectNode counter = v2Counter(sheet, key);
        if (counter == null || counter.path("used").asInt() < 1 || !RESTORABLE.contains(counter.path("per").asText())) return null;
        String source = key.substring(V2_COUNTER.length(), key.lastIndexOf('/'));
        String id = key.substring(key.lastIndexOf('/') + 1);
        JsonNode record = sheet.path("automationState").path("sources").path(source);
        ObjectNode row = AutomationBatch.findRow(sheet, source.split("/", 2)[0]);
        int max = counter.path("used").asInt();
        if (row != null) for (JsonNode rule : row.path("automation").path("rules"))
            for (JsonNode step : rule.path("steps"))
                if ("counter".equals(step.path("type").asText()) && id.equals(step.path("id").asText()) && step.path("max").isInt())
                    max = Math.max(max, step.path("max").asInt());
        return sheet.objectNode().put("key", key).put("name", record.path("source").path("name").asText(row == null ? id : row.path("name").asText(id)))
                .put("text", row == null ? "" : row.path("text").asText("")).put("used", counter.path("used").asInt())
                .put("max", max).put("per", counter.path("per").asText());
    }

    /** Task Z5: whether a limited use (a v1 usage key or a {@code v2:} counter key) belongs to a DM-managed effect of the sheet. */
    static boolean dmManagedUse(JsonNode sheet, String key) {
        String source = key.startsWith(V2_COUNTER) ? key.substring(V2_COUNTER.length()) : key;
        if (!source.startsWith("effect:")) return false;
        String rest = source.substring("effect:".length());
        int end = rest.length();
        for (char stop : new char[] {':', '/'}) if (rest.indexOf(stop) >= 0) end = Math.min(end, rest.indexOf(stop));
        String id = rest.substring(0, end);
        for (JsonNode effect : sheet.path("effects"))
            if (id.equals(effect.path("id").asText()) && effect.path("dmManaged").asBoolean()) return true;
        return false;
    }

    /**
     * Task Z5: the uses spent of the limited use {@code key} (a v1 {@code usage} key or a {@code v2:} counter key, as the listing
     * names it) on the sheet, or 0 when it has none.
     */
    static int spentUses(JsonNode sheet, String key) {
        ObjectNode counter = v2Counter(sheet, key);
        if (counter != null) return Math.max(0, counter.path("used").asInt());
        return key.startsWith(V2_COUNTER) ? 0 : Math.max(0, sheet.path("usage").path(key).path("used").asInt());
    }

    static void restore(ObjectNode sheet, String key) {
        ObjectNode counter = v2Counter(sheet, key);
        if (counter != null) {
            if (counter.path("used").asInt() < 1 || !RESTORABLE.contains(counter.path("per").asText()))
                throw new IllegalArgumentException("That limited feature has no spent use to restore.");
            counter.put("used", counter.path("used").asInt() - 1);
            return;
        }
        if (!(sheet.path("usage").path(key) instanceof ObjectNode usage) || usage.path("used").asInt() < 1
                || !List.of("rest", "longRest", "shortRest", "session", "scene").contains(usage.path("per").asText()))
            throw new IllegalArgumentException("That limited feature has no spent use to restore.");
        usage.put("used", usage.path("used").asInt() - 1);
    }
}
