package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Whether a sheet's saved {@code automationState} is usable, mirroring {@code validateAutomationState} /
 * {@code readAutomationState} in web/src/daggerheart/automation-state.ts. The browser runs no v2 source of a sheet whose
 * saved state is invalid or from a newer version; the host fold does the same.
 */
public final class SavedAutomationState {
    public static final int VERSION = 1;
    public static final int MAX_STATE_ITEMS = 1000;
    public static final int MAX_STATE_SOURCES = 5000;
    public static final int MAX_ENTITY_STATS = 64;
    public static final int MAX_STATE_STRING = 1024;
    public static final int MAX_SOURCE_KEY = 300;

    private static final Pattern LOCAL_ID = Pattern.compile("[A-Za-z0-9_-]{1,128}");
    private static final Pattern INSTANCE_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern STAT_KEY = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,127}");
    private static final Set<String> RESERVED = Set.of("__proto__", "prototype", "constructor");
    private static final Set<String> RESETS = Set.of("rest", "shortRest", "longRest", "scene", "session");
    private static final Set<String> KINDS = Set.of("feature", "heritage", "card", "spell", "borrowed", "weapon", "armor",
            "item", "training", "effect", "effectFeature");
    private static final List<String> RECORD_KEYS = List.of("source", "legacy", "resources", "counters", "state", "entities", "modes");

    private SavedAutomationState() { }

    /** {@code isInstanceId}. */
    public static boolean isInstanceId(JsonNode value) {
        return value != null && value.isTextual() && INSTANCE_ID.matcher(value.textValue()).matches()
                && !RESERVED.contains(value.textValue());
    }

    private static final String[][] ROW_FIELDS = {{"features", "feat"}, {"heritage", "heritage"}, {"loadout", "card"},
            {"vault", "card"}, {"activeWeapons", "weapon"}, {"carriedWeapons", "weapon"}, {"activeArmor", "armor"},
            {"carriedArmor", "armor"}, {"inventory", "item"}};
    private static final Pattern SEQUENCE_ID = Pattern.compile("([a-z]+)-(\\d{1,15})");
    private static final long MAX_SEQUENCE = 1_000_000_000_000_000L;

    private static List<com.fasterxml.jackson.databind.node.ObjectNode> rows(com.fasterxml.jackson.databind.node.ObjectNode sheet) {
        List<com.fasterxml.jackson.databind.node.ObjectNode> out = new java.util.ArrayList<>();
        for (String[] field : ROW_FIELDS) {
            JsonNode value = sheet.get(field[0]);
            if ("activeArmor".equals(field[0])) {
                if (value instanceof com.fasterxml.jackson.databind.node.ObjectNode row) out.add(row);
            } else if (value != null && value.isArray())
                for (JsonNode row : value) if (row instanceof com.fasterxml.jackson.databind.node.ObjectNode object) out.add(object);
        }
        return out;
    }

    private static String prefix(com.fasterxml.jackson.databind.node.ObjectNode sheet, com.fasterxml.jackson.databind.node.ObjectNode row) {
        for (String[] field : ROW_FIELDS) {
            JsonNode value = sheet.get(field[0]);
            if (value == row) return field[1];
            if (value != null && value.isArray()) for (JsonNode item : value) if (item == row) return field[1];
        }
        throw new IllegalStateException("row not on the sheet");
    }

    private static boolean isV2(JsonNode automation) {
        return automation != null && automation.isObject() && automation.has("rules");
    }

    /**
     * Task R3: whether a top-level row holding a v2 source (its own automation or a spell's) has no valid {@code instanceId}
     * yet ({@code hasUnassignedV2Row} in automation-state.ts). Host passive folds skip such a source, so a character saved
     * before its rows had IDs would fail host stat reads once a catalog source it holds is v2.
     */
    public static boolean hasUnassignedV2Row(com.fasterxml.jackson.databind.node.ObjectNode sheet) {
        for (var row : rows(sheet)) {
            if (isInstanceId(row.get("instanceId"))) continue;
            if (holdsV2(row)) return true;
            // A Copycat card's borrowed card is a source of its own, keyed by the Copycat row's ID.
            if (holdsV2(row.path("borrowedCard").path("card"))) return true;
        }
        return false;
    }

    private static boolean holdsV2(JsonNode card) {
        if (isV2(card.get("automation"))) return true;
        for (JsonNode spell : card.path("spells")) if (isV2(spell.get("automation"))) return true;
        return false;
    }

    /**
     * {@code assignInstanceIds} of automation-state.ts (without {@code copyRows}): every top-level row gets a per-sheet
     * {@code instanceId}, invalid or duplicate IDs are replaced (the first occurrence in row order keeps a shared ID), new IDs
     * are {@code <prefix>-<n>} numbered from {@code nextInstanceId} and above every number held by a row or a saved state key.
     * The allocation depends only on the sheet, so the host and every browser assign the same IDs to the same saved sheet.
     */
    public static void assignInstanceIds(com.fasterxml.jackson.databind.node.ObjectNode sheet) {
        Set<String> used = new HashSet<>();
        List<com.fasterxml.jackson.databind.node.ObjectNode> pending = new java.util.ArrayList<>();
        for (var row : rows(sheet)) {
            JsonNode id = row.get("instanceId");
            if (!isInstanceId(id) || used.contains(id.textValue())) pending.add(row);
            else used.add(id.textValue());
        }
        if (pending.isEmpty()) return;
        Set<String> reserved = new HashSet<>(used);
        JsonNode sources = sheet.path("automationState").path("sources");
        if (sheet.path("automationState").isObject() && sources.isObject())
            for (String key : Js.keys(sources)) reserved.add(key.split("/", -1)[0]);
        JsonNode stored = sheet.get("nextInstanceId");
        // Number.isSafeInteger(stored) && 1 <= stored <= 1e15, as in the browser (a JSON 3.0 is an integer there too).
        long next = stored != null && stored.isNumber() && stored.asDouble() == Math.rint(stored.asDouble())
                && stored.asDouble() >= 1 && stored.asDouble() <= MAX_SEQUENCE ? (long) stored.asDouble() : 1;
        for (String id : reserved) next = Math.max(next, sequenceNumber(id) + 1);
        for (var row : pending) {
            String prefix = prefix(sheet, row);
            String id;
            do id = prefix + "-" + next++; while (reserved.contains(id));
            reserved.add(id);
            row.put("instanceId", id);
        }
        sheet.put("nextInstanceId", next);
    }

    private static long sequenceNumber(String id) {
        var match = SEQUENCE_ID.matcher(id);
        if (!match.matches()) return 0;
        for (String[] field : ROW_FIELDS) if (field[1].equals(match.group(1))) return Long.parseLong(match.group(2));
        return 0;
    }

    private static boolean isLocalId(JsonNode value) {
        return value != null && value.isTextual() && LOCAL_ID.matcher(value.textValue()).matches()
                && !RESERVED.contains(value.textValue());
    }

    /**
     * {@code resetAutomationCounters} of automation-state.ts on the host: removes every saved counter whose recorded {@code per}
     * is in {@code periods} (a scene end refreshes {@code scene}, a new session {@code scene} and {@code session}), as the host
     * removes v1 {@code usage} entries of those periods. Legacy mirror records are refreshed too, so they keep matching
     * {@code usage}. Invalid or newer saved state is left unchanged. Returns the number of spent v2 counters refreshed (legacy
     * mirrors are counted through {@code usage}).
     */
    public static int resetCounters(com.fasterxml.jackson.databind.node.ObjectNode sheet, Set<String> periods) {
        return resetCounters(sheet, periods, null);
    }

    /**
     * Task Z2 ({@code refreshUses}): {@link #resetCounters(com.fasterxml.jackson.databind.node.ObjectNode, Set)} except the record
     * of the source {@code keep} (the source that refreshes the others keeps its own counters), when it is not null.
     */
    public static int resetCounters(com.fasterxml.jackson.databind.node.ObjectNode sheet, Set<String> periods, String keep) {
        JsonNode state = sheet.get("automationState");
        if (state == null || !valid(state)) return 0;
        int refreshed = 0;
        for (String key : Js.keys(state.get("sources"))) {
            if (key.equals(keep)) continue;
            JsonNode record = state.get("sources").get(key);
            if (!(record.get("counters") instanceof com.fasterxml.jackson.databind.node.ObjectNode counters)) continue;
            for (String id : Js.keys(counters)) {
                JsonNode counter = counters.get(id);
                if (!periods.contains(counter.path("per").asText())) continue;
                if (counter.path("used").asLong() > 0 && !record.path("legacy").asBoolean()) refreshed++;
                counters.remove(id);
            }
            if (counters.isEmpty()) ((com.fasterxml.jackson.databind.node.ObjectNode) record).remove("counters");
        }
        return refreshed;
    }

    /** True when {@code value} (the saved {@code automationState}, never Java null) passes the browser's validation. */
    public static boolean valid(JsonNode value) {
        if (!closed(value, List.of("version", "sources"), List.of())) return false;
        if (!Js.numberEquals(value.get("version"), VERSION)) return false;
        JsonNode sources = value.get("sources");
        if (!sources.isObject()) return false;
        List<String> keys = Js.keys(sources);
        if (keys.size() > MAX_STATE_SOURCES) return false;
        for (String key : keys) {
            if (key.isEmpty() || key.length() > MAX_SOURCE_KEY || RESERVED.contains(key)) return false;
            if (!source(sources.get(key))) return false;
        }
        return true;
    }

    private static boolean closed(JsonNode value, List<String> required, List<String> optional) {
        if (value == null || !value.isObject()) return false;
        for (String key : Js.keys(value)) if (!required.contains(key) && !optional.contains(key)) return false;
        for (String key : required) if (!value.has(key)) return false;
        return true;
    }

    private static boolean finite(JsonNode value) {
        return value != null && value.isNumber() && Double.isFinite(value.doubleValue());
    }

    private static boolean safeInteger(JsonNode value) {
        if (!finite(value)) return false;
        double number = value.doubleValue();
        return number == Math.rint(number) && Math.abs(number) <= 9007199254740991d;
    }

    private interface Item { boolean ok(JsonNode entry); }

    private static boolean idMap(JsonNode value, Item item) {
        if (value == null || !value.isObject()) return false;
        List<String> keys = Js.keys(value);
        if (keys.size() > MAX_STATE_ITEMS) return false;
        for (String key : keys) {
            if (!LOCAL_ID.matcher(key).matches() || RESERVED.contains(key)) return false;
            if (!item.ok(value.get(key))) return false;
        }
        return true;
    }

    private static String scalarType(JsonNode value) {
        if (finite(value)) return "number";
        if (value != null && value.isBoolean()) return "boolean";
        if (value != null && value.isTextual() && value.textValue().length() <= MAX_STATE_STRING) return "string";
        return null;
    }

    private static boolean stateValue(JsonNode value) {
        if (!value.isArray()) return scalarType(value) != null;
        if (value.size() > MAX_STATE_ITEMS) return false;
        String type = value.size() > 0 ? scalarType(value.get(0)) : null;
        for (JsonNode item : value) {
            String own = scalarType(item);
            if (own == null || !own.equals(type)) return false;
        }
        return true;
    }

    private static boolean source(JsonNode value) {
        if (!closed(value, List.of("source"), RECORD_KEYS.subList(1, RECORD_KEYS.size()))) return false;
        JsonNode source = value.get("source");
        if (!closed(source, List.of("kind", "name"), List.of())) return false;
        if (!source.get("kind").isTextual() || !KINDS.contains(source.get("kind").textValue())) return false;
        if (!source.get("name").isTextual() || source.get("name").textValue().length() > MAX_STATE_STRING) return false;
        if (value.has("legacy") && !(value.get("legacy").isBoolean() && value.get("legacy").booleanValue())) return false;
        if (value.has("resources") && !idMap(value.get("resources"), SavedAutomationState::finite)) return false;
        if (value.has("counters") && !idMap(value.get("counters"), entry -> closed(entry, List.of("used", "per"), List.of())
                && safeInteger(entry.get("used")) && entry.get("used").doubleValue() >= 0
                && entry.get("per").isTextual() && RESETS.contains(entry.get("per").textValue()))) return false;
        if (value.has("state") && !idMap(value.get("state"), SavedAutomationState::stateValue)) return false;
        if (value.has("entities")) {
            JsonNode entities = value.get("entities");
            if (!entities.isArray() || entities.size() > MAX_STATE_ITEMS) return false;
            Set<String> ids = new HashSet<>();
            for (JsonNode entity : entities) {
                if (!closed(entity, List.of("id", "kind", "name", "stats"), List.of())) return false;
                if (!isLocalId(entity.get("id")) || !ids.add(entity.get("id").textValue())) return false;
                if (!isLocalId(entity.get("kind"))) return false;
                JsonNode name = entity.get("name");
                if (!name.isTextual() || Js.trim(name.textValue()).isEmpty() || name.textValue().length() > 240) return false;
                JsonNode stats = entity.get("stats");
                if (!stats.isObject()) return false;
                List<String> keys = Js.keys(stats);
                if (keys.size() > MAX_ENTITY_STATS) return false;
                for (String key : keys)
                    if (!STAT_KEY.matcher(key).matches() || RESERVED.contains(key) || !finite(stats.get(key))) return false;
            }
        }
        return !value.has("modes") || idMap(value.get("modes"), entry -> {
            if (!closed(entry, List.of("mode"), List.of("effect")) || !isLocalId(entry.get("mode"))) return false;
            JsonNode effect = entry.get("effect");
            return effect == null || effect.isTextual() && !effect.textValue().isEmpty() && effect.textValue().length() <= MAX_SOURCE_KEY;
        });
    }
}
