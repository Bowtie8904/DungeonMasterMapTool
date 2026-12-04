package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Map;
import java.util.Set;

import static dmmt.online.AutomationBatch.*;
import static dmmt.online.BatchChecks.*;

/**
 * Batch operations on temporary entities and modes.
 */
final class BatchEntityOps {
    private BatchEntityOps() { }

    private static void applyEntityOp(JsonNode op, String type, Map<String, ObjectNode> sheets,
                                      Map<String, SourceMeta> metadata, Set<String> changed, String actorId) {
        switch (type) {
            case "createEntity" -> {
                closed(op, Set.of("type", "source", "id", "kind", "name", "stats"),
                        Set.of("type", "source", "id", "kind", "name", "stats"));
                String key = sourceKey(op, metadata, actorId);
                ObjectNode record = sourceRecord(sheetForSource(sheets, key, actorId), key, metadata, actorId);
                String id = localId(op.path("id"), "entity id", actorId);
                String kind = localId(op.path("kind"), "entity kind", actorId);
                String name = text(op.path("name"), "entity name", 1, 240);
                ObjectNode stats = stats(op.path("stats"), actorId);
                ArrayNode entities = array(record, "entities");
                if (entities.size() >= 1000 || findEntity(entities, id) >= 0)
                    reject(400, "The entity collection is full or the entity ID already exists.", actorId);
                ObjectNode entity = MAPPER.createObjectNode().put("id", id).put("kind", kind).put("name", name);
                entity.set("stats", stats);
                entities.add(entity);
                changed.add(actorId);
            }
            case "updateEntity" -> {
                closed(op, Set.of("type", "source", "id", "operation", "stats"),
                        Set.of("type", "source", "id", "operation", "stats"));
                String key = sourceKey(op, metadata, actorId);
                ObjectNode record = sourceRecord(sheetForSource(sheets, key, actorId), key, metadata, actorId);
                String id = localId(op.path("id"), "entity id", actorId);
                ArrayNode entities = array(record, "entities");
                int index = findEntity(entities, id);
                if (index < 0) reject(409, "The entity was removed while this workflow was running.", actorId);
                // The runtime stages the entity's complete post-update stats, so each value is bounds-checked here.
                ObjectNode result = stats(op.path("stats"), actorId);
                ObjectNode entity = (ObjectNode) entities.get(index);
                String operation = oneOf(op.path("operation"), "entity operation", Set.of("set", "add"), actorId);
                JsonNode existing = entity.path("stats");
                if (!existing.isMissingNode() && !existing.isObject())
                    reject(400, "The saved entity stats are invalid.", actorId);
                existing.fieldNames().forEachRemaining(name -> {
                    if (!result.has(name))
                        reject(409, "The entity's stats changed while this workflow was running. Reopen the action and try again.", actorId);
                });
                if (operation.equals("add") && result.size() != existing.size())
                    reject(400, "Cannot add to an undeclared entity stat.", actorId);
                entity.set("stats", result);
                changed.add(actorId);
            }
            case "removeEntity" -> {
                closed(op, Set.of("type", "source", "id"), Set.of("type", "source", "id"));
                String key = sourceKey(op, metadata, actorId);
                ObjectNode record = sourceRecord(sheetForSource(sheets, key, actorId), key, metadata, actorId);
                ArrayNode entities = array(record, "entities");
                int index = findEntity(entities, localId(op.path("id"), "entity id", actorId));
                if (index < 0) reject(409, "The entity was removed while this workflow was running.", actorId);
                entities.remove(index);
                changed.add(actorId);
            }
            case "setMode" -> {
                closed(op, Set.of("type", "source", "group", "mode", "effect"),
                        Set.of("type", "source", "group", "mode", "effect"));
                String key = sourceKey(op, metadata, actorId);
                ObjectNode record = sourceRecord(sheetForSource(sheets, key, actorId), key, metadata, actorId);
                String group = localId(op.path("group"), "mode group", actorId);
                ObjectNode modes = map(record, "modes", actorId);
                ObjectNode mode = MAPPER.createObjectNode().put("mode", localId(op.path("mode"), "mode", actorId));
                String effectId = text(op.path("effect"), "mode effect", 1, 300);
                if (findEffect(array(sheets.get(actorId), "effects"), effectId) < 0)
                    reject(400, "The mode references an effect that was not applied by this batch.", actorId);
                mode.put("effect", effectId);
                putBounded(modes, group, mode, actorId, "mode");
                changed.add(actorId);
            }
            case "clearMode" -> {
                closed(op, Set.of("type", "source", "group"), Set.of("type", "source", "group"));
                String key = sourceKey(op, metadata, actorId);
                ObjectNode record = sourceRecord(sheetForSource(sheets, key, actorId), key, metadata, actorId);
                map(record, "modes", actorId).remove(localId(op.path("group"), "mode group", actorId));
                changed.add(actorId);
            }
            default -> reject(400, "Unsupported entity operation.", actorId);
        }
    }

    static void entity(JsonNode op, String type, BatchOpContext c) {
        applyEntityOp(op, type, c.sheets, c.sourceMetadata, c.changed, c.actorId);
    }
}
