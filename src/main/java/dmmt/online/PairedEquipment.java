package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;

/** Keeps the item count and its catalog-linked weapon units in agreement. */
final class PairedEquipment {
    private PairedEquipment() { }

    static void synchronize(ObjectNode sheet, JsonNode previous, List<ObjectNode> files) {
        JsonNode items = file(files, "items"), weapons = file(files, "weapons");
        for (JsonNode item : items.path("entries")) {
            if (!item.hasNonNull("pairedWeapon")) continue;
            JsonNode weapon = null;
            for (JsonNode entry : weapons.path("entries"))
                if (entry.path("id").equals(item.path("pairedWeapon")) && entry.path("pairedItem").equals(item.path("id"))) {
                    weapon = entry; break;
                }
            if (weapon == null || !weapon.path("weapon").isObject())
                throw new IllegalArgumentException("Missing paired weapon for " + item.path("name").asText() + ". Restore its compendium entry.");
            int count = itemCount(sheet, item), held = weaponCount(sheet, weapon);
            int target = previous != null && count != itemCount(previous, item) ? count
                    : previous != null && held != weaponCount(previous, weapon) ? held : Math.max(count, held);
            int left = count - target;
            for (ObjectNode row : rows(sheet, "inventory")) {
                if (!matches(row, item, "items") || row.path("custom").asBoolean()) continue;
                row.set("pairedWeapon", item.get("pairedWeapon"));
                int take = Math.min(Math.max(0, left), Math.max(0, row.path("qty").asInt()));
                if (take > 0) {
                    row.put("qty", row.path("qty").asInt() - take); left -= take;
                    if (row.path("qty").asInt() == 0) remove(sheet, "inventory", row);
                }
            }
            if (count < target) {
                ObjectNode row = rows(sheet, "inventory").stream()
                        .filter(candidate -> !candidate.path("custom").asBoolean() && matches(candidate, item, "items")).findFirst().orElse(null);
                if (row == null) {
                    row = CatalogSheets.values(sheet, item, "items").put("type", "gear").put("qty", 0);
                    sheet.withArray("inventory").add(row);
                }
                row.put("qty", Math.max(0, row.path("qty").asInt()) + target - count);
            }
            left = held - target;
            for (String field : List.of("carriedWeapons", "activeWeapons")) {
                for (ObjectNode row : rows(sheet, field)) {
                    if (!matches(row, weapon, "weapons") || row.has("generated")) continue;
                    row.set("pairedItem", weapon.get("pairedItem"));
                    // The v1 keys belong only in a v1 row: a v2 row keeps its own rules (a top-level key would invalidate it).
                    if (!dmmt.online.automation.SourceAutomation.of(row.path("automation")).isV2()) {
                        if (dmmt.online.automation.SourceAutomation.of(weapon.path("automation")).isV2()) {
                            // Task G3g: a v2 catalog weapon carries its own rules (the tokenLight rule included), never the v1 keys.
                            if (carriesOnlyCatalogLight(row.path("automation"), weapon.path("automation")))
                                row.set("automation", weapon.path("automation").deepCopy());
                        } else
                            for (String key : List.of("tokenLight", "tokenLightSettings"))
                                if (weapon.path("automation").has(key) && !row.path("automation").has(key))
                                    row.withObject("/automation").set(key, weapon.path("automation").get(key).deepCopy());
                    }
                    if (left > 0) { remove(sheet, field, row); left--; }
                }
            }
            for (int index = held; index < target; index++)
                sheet.withArray("carriedWeapons").add(CatalogSheets.values(sheet, weapon, "weapons"));
        }
    }

    /**
     * Whether a sheet weapon's v1 automation holds nothing the v2 catalog automation does not already say, so replacing it loses
     * no data: it is absent or empty, or holds only the v1 light keys that the catalog's {@code tokenLight} step repeats (an
     * explicit override that differs from the step stays, as v1 kept it). Mirrors {@code carriesOnlyCatalogLight} in compendium.ts.
     */
    private static boolean carriesOnlyCatalogLight(JsonNode row, JsonNode catalog) {
        if (!row.isObject() || row.isEmpty()) return true;
        for (var names = row.fieldNames(); names.hasNext(); ) {
            String name = names.next();
            if (!name.equals("tokenLight") && !name.equals("tokenLightSettings")) return false;
        }
        JsonNode light = null;
        for (JsonNode rule : catalog.path("rules")) {
            if (!"passive".equals(rule.path("trigger").path("type").asText())) continue;
            for (JsonNode step : rule.path("steps")) if (light == null && "tokenLight".equals(step.path("type").asText())) light = step;
        }
        if (light == null) return false;
        if (row.has("tokenLight") && !row.path("tokenLight").equals(light.path("preset"))) return false;
        for (var settings = row.path("tokenLightSettings").fields(); settings.hasNext(); ) {
            var setting = settings.next();
            JsonNode expected = light.path(setting.getKey());
            boolean same = setting.getValue().isNumber() && expected.isNumber()
                    ? setting.getValue().decimalValue().compareTo(expected.decimalValue()) == 0 : setting.getValue().equals(expected);
            if (!same) return false;
        }
        return true;
    }

    private static JsonNode file(List<ObjectNode> files, String category) {
        return files.stream().filter(file -> category.equals(file.path("category").asText())).findFirst()
                .orElse(com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode());
    }

    private static boolean matches(JsonNode row, JsonNode entry, String category) {
        JsonNode link = row.path("catalog");
        return link.has("id") ? category.equals(link.path("category").asText()) && link.path("id").equals(entry.path("id"))
                : row.path("name").equals(entry.path("name")) || row.path("name").equals(entry.path("_editorOriginal").path("name"));
    }

    private static int itemCount(JsonNode sheet, JsonNode entry) {
        int count = 0;
        for (JsonNode row : sheet.path("inventory"))
            if (!row.path("custom").asBoolean() && matches(row, entry, "items")) count += Math.max(0, row.path("qty").asInt());
        return count;
    }

    private static int weaponCount(JsonNode sheet, JsonNode entry) {
        int count = 0;
        for (String field : List.of("activeWeapons", "carriedWeapons"))
            for (JsonNode row : sheet.path(field))
                if (!row.has("generated") && matches(row, entry, "weapons")) count++;
        return count;
    }

    private static List<ObjectNode> rows(JsonNode sheet, String field) {
        List<ObjectNode> rows = new ArrayList<>();
        for (JsonNode row : sheet.path(field)) if (row instanceof ObjectNode object) rows.add(object);
        return rows;
    }

    private static void remove(ObjectNode sheet, String field, ObjectNode row) {
        ArrayNode list = sheet.withArray(field);
        for (int index = 0; index < list.size(); index++) if (list.get(index) == row) { list.remove(index); return; }
    }
}
