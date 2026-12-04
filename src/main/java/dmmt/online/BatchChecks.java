package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Iterator;
import java.util.Map;
import java.util.Set;

import static dmmt.online.AutomationBatch.*;
import static dmmt.online.BatchSources.*;

/**
 * Field checks and sheet lookups shared by the automation batch operations; each rejects the batch with
 * {@link AutomationBatch.Rejection}.
 */
final class BatchChecks {
    private BatchChecks() { }

    static void validateBoundedJson(JsonNode value, int depth, String actorId) {
        if (depth > 32) reject(400, "Effect parameters are nested too deeply.", actorId);
        if (value.isNumber()) {
            if (Math.abs(finiteNumber(value, "effect parameter", actorId)) > 1_000_000)
                reject(400, "Effect parameter numbers must be within +/-1000000.", actorId);
            return;
        }
        if (value.isBoolean()) return;
        if (value.isTextual()) { text(value, "effect parameter", 0, 1024); return; }
        if (value.isArray()) {
            if (value.size() > 1000) reject(400, "Effect parameter arrays may contain at most 1000 items.", actorId);
            for (JsonNode item : value) validateBoundedJson(item, depth + 1, actorId);
            return;
        }
        if (value.isObject()) {
            if (value.size() > 1000) reject(400, "Effect parameter objects may contain at most 1000 entries.", actorId);
            Iterator<Map.Entry<String, JsonNode>> fields = value.fields();
            while (fields.hasNext()) {
                var entry = fields.next();
                if (entry.getKey().length() > 256 || entry.getKey().chars().anyMatch(Character::isISOControl))
                    reject(400, "Invalid effect parameter field.", actorId);
                validateBoundedJson(entry.getValue(), depth + 1, actorId);
            }
            return;
        }
        reject(400, "Effect parameters must contain JSON scalar, array or object values.", actorId);
    }

    static JsonNode rollWrapper(JsonNode value, String actorId) {
        ObjectNode wrapper = object(value, "roll reference");
        closed(wrapper, Set.of("roll"), Set.of("roll"));
        return wrapper.path("roll");
    }

    static ObjectNode stats(JsonNode value, String actorId) {
        ObjectNode stats = object(value, "entity stats");
        if (stats.size() > 64) reject(400, "An entity holds at most 64 stats.", actorId);
        Iterator<Map.Entry<String, JsonNode>> fields = stats.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            if (!entry.getKey().matches("[A-Za-z_][A-Za-z0-9_]{0,127}") || Set.of("__proto__", "prototype", "constructor").contains(entry.getKey()))
                reject(400, "Invalid entity stat name.", actorId);
            finiteNumber(entry.getValue(), "entity stat", actorId);
            if (Math.abs(entry.getValue().asDouble()) > 1_000_000)
                reject(400, "Entity stat values must be within +/-1000000.", actorId);
        }
        return (ObjectNode) stats.deepCopy();
    }

    static void validateStateValue(JsonNode value, String field, String actorId) {
        if (value.isNumber()) { finiteNumber(value, field, actorId); return; }
        if (value.isBoolean()) return;
        if (value.isTextual()) { text(value, field, 0, 1024); return; }
        if (!value.isArray() || value.size() > 1000) reject(400, field + " must be a scalar or an array of at most 1000 values.", actorId);
        String type = null;
        for (JsonNode item : value) {
            String next = item.isNumber() ? "number" : item.isBoolean() ? "boolean" : item.isTextual() ? "string" : "";
            if (next.isEmpty() || type != null && !type.equals(next)) reject(400, field + " array values must have one scalar type.", actorId);
            type = next;
            validateStateValue(item, field, actorId);
        }
    }

    static ObjectNode sourceRecord(ObjectNode sheet, String key, Map<String, SourceMeta> metadata, String actorId) {
        SourceMeta meta = metadata.get(key);
        if (meta == null) reject(400, "The operation references a source missing from the batch snapshot.", actorId);
        JsonNode state = sheet.path("automationState");
        ObjectNode automationState;
        if (!state.isObject()) {
            automationState = MAPPER.createObjectNode().put("version", 1);
            automationState.putObject("sources");
            sheet.set("automationState", automationState);
        } else {
            if (state.path("version").asInt(-1) != 1)
                reject(400, "The character has no supported automation state. Save the sheet and try again.", actorId);
            automationState = (ObjectNode) state;
        }
        if (!automationState.path("sources").isObject()) automationState.set("sources", MAPPER.createObjectNode());
        ObjectNode sources = (ObjectNode) automationState.path("sources");
        JsonNode value = sources.path(key);
        if (!value.isObject()) {
            if (sources.size() >= 5000) reject(400, "The character has reached the 5000-source automation-state limit.", actorId);
            ObjectNode created = MAPPER.createObjectNode();
            created.putObject("source").put("kind", meta.kind()).put("name", meta.name());
            sources.set(key, created);
            return created;
        }
        if (value.path("legacy").asBoolean(false)) reject(400, "Legacy automation state cannot be written by a v2 workflow.", actorId);
        if (!meta.kind().equals(value.path("source").path("kind").asText())
                || !meta.name().equals(value.path("source").path("name").asText()))
            reject(400, "The automation source identity changed. Save the sheet and try again.", actorId);
        return (ObjectNode) value;
    }

    static ObjectNode map(ObjectNode parent, String key, String actorId) {
        JsonNode value = parent.path(key);
        if (value.isObject()) return (ObjectNode) value;
        if (!value.isMissingNode()) reject(400, "The saved automation " + key + " map is invalid.", actorId);
        ObjectNode result = MAPPER.createObjectNode();
        parent.set(key, result);
        return result;
    }

    static ArrayNode array(ObjectNode parent, String key) {
        JsonNode value = parent.path(key);
        if (value.isArray()) return (ArrayNode) value;
        if (!value.isMissingNode()) reject(400, "The saved automation " + key + " list is invalid.", null);
        ArrayNode result = MAPPER.createArrayNode();
        parent.set(key, result);
        return result;
    }

    static ObjectNode sheetForSource(Map<String, ObjectNode> sheets, String key, String actorId) {
        ObjectNode sheet = sheets.get(actorId);
        if (sheet == null) reject(400, "The acting character sheet is unavailable.", actorId);
        String root = key.split("/", 2)[0];
        String kind = key.startsWith("effect:") ? (key.contains("/feature:") ? "effectFeature" : "effect")
                : key.contains("/spell:") ? "spell" : key.endsWith("/borrowed") ? "borrowed"
                : key.contains("/training:") ? "training" : key.contains("/feature:") ? "effectFeature" : rowKind(sheet, root);
        SourceMeta meta = null;
        if (key.startsWith("effect:")) {
            String effectId = key.substring("effect:".length()).split("/", 2)[0];
            for (JsonNode effect : sheet.path("effects"))
                if (effectId.equals(effect.path("id").asText())) { meta = new SourceMeta(kind, effect.path("name").asText()); break; }
        } else {
            ObjectNode row = findRow(sheet, root);
            if (row != null) meta = new SourceMeta(kind, row.path("name").asText());
        }
        validateSourceOwnerForDeclaration(sheet, key, kind, meta == null ? "" : meta.name(), actorId, false, (card, spell) -> false);
        return sheet;
    }

    static ObjectNode targetSheet(Map<String, ObjectNode> sheets, String actorId, String sourceActorId) {
        ObjectNode sheet = sheets.get(actorId);
        if (sheet == null) reject(403, "The target character is unavailable or not permitted for this action.", sourceActorId);
        return sheet;
    }

    static String ownerActor(Map<String, ObjectNode> sheets, ObjectNode sheet) {
        for (var entry : sheets.entrySet()) if (entry.getValue() == sheet) return entry.getKey();
        return "";
    }

    static void checkAfter(JsonNode after, double expected, String what, String actorId) {
        if (Double.compare(finiteNumber(after, what + " after", actorId), expected) != 0)
            reject(400, "The staged " + what + " result is inconsistent with its operation.", actorId);
    }

    static void checkAfter(JsonNode after, int expected, String what, String actorId) {
        if (boundedInt(after, what + " after", 0, 1000000, actorId) != expected)
            reject(400, "The staged " + what + " result is inconsistent with its operation.", actorId);
    }

    static ObjectNode object(JsonNode value, String field) {
        if (!value.isObject()) reject(400, field + " must be an object.", null);
        return (ObjectNode) value;
    }

    static void closed(JsonNode value, Set<String> allowed, Set<String> required) {
        if (!value.isObject()) reject(400, "Request values must be objects.", null);
        value.fieldNames().forEachRemaining(field -> {
            if (!allowed.contains(field)) reject(400, "Unsupported field \"" + field + "\" in automation batch.", null);
        });
        for (String field : required) if (!value.has(field))
            reject(400, "Automation batch is missing required field \"" + field + "\".", null);
    }

    static String text(JsonNode value, String field, int min, int max) {
        if (!value.isTextual() || value.asText().length() < min || value.asText().length() > max)
            reject(400, field + " must be a string of " + min + "-" + max + " characters.", null);
        return value.asText();
    }

    static int integer(JsonNode value, String field) {
        if (!value.isIntegralNumber() || !value.canConvertToInt()) reject(400, field + " must be an integer.", null);
        return value.intValue();
    }

    static int boundedInt(JsonNode value, String field, int min, int max, String actorId) {
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < min || value.intValue() > max)
            reject(400, field + " must be a whole number from " + min + " to " + max + ".", actorId);
        return value.intValue();
    }

    static double finiteNumber(JsonNode value, String field, String actorId) {
        if (!value.isNumber() || !Double.isFinite(value.doubleValue()))
            reject(400, field + " must be a finite number.", actorId);
        return value.doubleValue();
    }

    static String oneOf(JsonNode value, String field, Set<String> allowed, String actorId) {
        String text = text(value, field, 1, 80);
        if (!allowed.contains(text)) reject(400, "Unsupported " + field + " \"" + text + "\".", actorId);
        return text;
    }

    static String localId(JsonNode value, String field, String actorId) {
        String id = text(value, field, 1, 128);
        if (!id.matches("[A-Za-z0-9_-]{1,128}") || Set.of("__proto__", "prototype", "constructor").contains(id))
            reject(400, "Invalid " + field + ".", actorId);
        return id;
    }

    static int findEffect(ArrayNode effects, String id) {
        for (int i = 0; i < effects.size(); i++) if (id.equals(effects.get(i).path("id").asText())) return i;
        return -1;
    }

    static int findEntity(ArrayNode entities, String id) {
        for (int i = 0; i < entities.size(); i++) if (id.equals(entities.get(i).path("id").asText())) return i;
        return -1;
    }

    static boolean isWhole(double value) { return Double.isFinite(value) && value == Math.rint(value); }

    static String sourceKey(JsonNode op, Map<String, SourceMeta> metadata, String actorId) {
        String key = text(op.path("source"), "source key", 1, 300);
        if (!metadata.containsKey(key))
            reject(400, "The operation references a source missing from the batch snapshot.", actorId);
        return key;
    }

    static void putBounded(ObjectNode object, String key, JsonNode value, String actorId, String label) {
        if (!object.has(key) && object.size() >= 1000)
            reject(400, "A source holds at most 1000 " + label + " entries.", actorId);
        object.set(key, value);
    }

    static void reject(int status, String message, String actorId) {
        throw new Rejection(status, message, actorId);
    }
}
