package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SavedAutomationState;

import java.util.ArrayList;
import java.util.List;

/**
 * A learned class or heritage feature whose catalog entry no longer has it (the GM removed it in the entry editor, see
 * docs/CATALOG_EDITOR.md): the character loses the feature row and what is saved for it, and otherwise opens normally. What is
 * keyed to the row goes with it: its v2 saved state ({@code automationState.sources} under its instance key and the keys below it,
 * such as a companion's trained options) and, when no other feature or heritage row of the same name is left, its uses
 * ({@code usage} under {@code feat:<name>}) and v1 pools ({@code resources} under {@code <name>/}). Effects it already applied keep
 * their own durations, as when a feature is removed by hand.
 */
final class RemovedFeatures {
    private RemovedFeatures() { }

    /** What a character lost: the catalog link and the names a player recognises. */
    record Removed(String category, String entryId, String entryName, String feature, String featureId) {
        /** A key naming this removal on one character, for reporting it once. */
        String key() {
            return category + "/" + entryId + "/" + featureId + "/" + feature;
        }
    }

    /** Removes {@code row} from the sheet list {@code list} with its state; {@code entry} is its catalog entry (may be null). */
    static Removed drop(ObjectNode sheet, String list, ObjectNode row, JsonNode entry) {
        JsonNode link = row.path("catalog");
        String name = row.path("name").asText();
        Removed removed = new Removed(link.path("category").asText(), link.path("id").asText(),
                entry == null ? "" : entry.path("name").asText(), name,
                link.has("featureId") ? link.path("featureId").asText() : link.path("feature").asText());
        if (sheet.get(list) instanceof ArrayNode rows)
            for (int i = rows.size() - 1; i >= 0; i--) if (rows.get(i) == row) rows.remove(i);
        JsonNode instance = row.get("instanceId");
        if (SavedAutomationState.isInstanceId(instance)
                && sheet.path("automationState").path("sources") instanceof ObjectNode sources) {
            String key = instance.textValue();
            List<String> keys = new ArrayList<>();
            sources.fieldNames().forEachRemaining(id -> { if (id.equals(key) || id.startsWith(key + "/")) keys.add(id); });
            sources.remove(keys);
        }
        if (!name.isEmpty() && !named(sheet, name)) {
            String usageKey = "feat:" + name;
            if (sheet.get("usage") instanceof ObjectNode usage) {
                List<String> keys = new ArrayList<>();
                usage.fieldNames().forEachRemaining(id -> {
                    if (id.equals(usageKey) || id.startsWith(usageKey + ":") || id.startsWith(usageKey + "/")) keys.add(id);
                });
                usage.remove(keys);
            }
            if (sheet.get("resources") instanceof ObjectNode resources) {
                List<String> keys = new ArrayList<>();
                resources.fieldNames().forEachRemaining(id -> { if (id.startsWith(name + "/")) keys.add(id); });
                resources.remove(keys);
            }
        }
        return removed;
    }

    /** Whether a feature or heritage row still on the sheet has this name (it keeps the uses saved under it). */
    private static boolean named(ObjectNode sheet, String name) {
        for (String list : List.of("features", "heritage"))
            for (JsonNode row : sheet.path(list)) if (name.equals(row.path("name").asText())) return true;
        return false;
    }
}
