package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.CatalogSources;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Refreshes catalog-owned fields, keeping overrides and all mutable character state. */
final class CatalogSheets {
    private CatalogSheets() { }

    static void refresh(ObjectNode sheet, List<ObjectNode> files) {
        refresh(sheet, files, null);
    }

    static void refresh(ObjectNode sheet, List<ObjectNode> files, JsonNode previous) {
        refresh(sheet, files, previous, new ArrayList<>());
    }

    /**
     * {@link #refresh(ObjectNode, List, JsonNode)}; a learned feature whose catalog entry no longer has it leaves the character
     * ({@link RemovedFeatures}) and is added to {@code removed}.
     */
    static void refresh(ObjectNode sheet, List<ObjectNode> files, JsonNode previous, List<RemovedFeatures.Removed> removed) {
        // Rows are matched and renamed by their origins; rows stored without one have it read from their source text.
        FeatureOrigins.fillLegacy(sheet);
        for (ObjectNode file : files) {
            String category = file.path("category").asText();
            switch (category) {
                case "weapons" -> equipment(sheet, file, "activeWeapons", "carriedWeapons");
                case "armor" -> {
                    equipment(sheet, file, "carriedArmor");
                    if (sheet.get("activeArmor") instanceof ObjectNode armor) refreshItem(sheet, armor, file);
                }
                case "items", "consumables" -> {
                    for (JsonNode item : sheet.path("inventory"))
                        // A generated row (a brewed potion) carries its own text and automation, never a catalog copy.
                        if (item instanceof ObjectNode row && !row.path("custom").asBoolean() && !row.has("generated")
                                && "consumables".equals(category) == "consumable".equals(row.path("type").asText()))
                            refreshItem(sheet, row, file);
                }
                case "domain-cards" -> equipment(sheet, file, "loadout", "vault");
                case "classes", "ancestries", "communities", "transformations" -> {
                    for (String list : List.of("features", "heritage")) {
                        Map<ObjectNode, JsonNode> gone = new LinkedHashMap<>();
                        for (JsonNode feature : sheet.path(list))
                            if (feature instanceof ObjectNode row) {
                                JsonNode entry = refreshFeature(sheet, row, file);
                                if (entry != null) gone.put(row, entry);
                            }
                        for (var drop : gone.entrySet()) removed.add(RemovedFeatures.drop(sheet, list, drop.getKey(), drop.getValue()));
                    }
                    if (!"ancestries".equals(category)) syncLearnedBlocks(sheet, file);
                }
                default -> { }
            }
            for (JsonNode entry : file.path("entries")) renameSelections(sheet, category, entry);
        }
        PairedEquipment.synchronize(sheet, previous, files);
    }

    private static void syncLearnedBlocks(ObjectNode sheet, ObjectNode file) {
        String category = file.path("category").asText();
        String list = "classes".equals(category) ? "features" : "heritage";
        if (!sheet.path(list).isArray()) return;
        for (JsonNode entry : file.path("entries")) {
            if (!entry.has("_editorOriginal")) continue;
            ObjectNode learned = null;
            for (JsonNode row : sheet.path(list))
                if (row instanceof ObjectNode object && category.equals(row.path("catalog").path("category").asText())
                        && row.path("catalog").path("id").equals(entry.path("id"))) { learned = object; break; }
            if (learned == null) continue;
            int index = 0;
            for (JsonNode feature : entry.path("features")) {
                String id = CatalogFiles.featureId(entry, feature, "features", index++);
                boolean existedBefore = false;
                for (JsonNode old : entry.path("_editorOriginal").path("features"))
                    existedBefore |= old.path("_catalogFeatureId").asText().equals(id) || old.path("name").equals(feature.path("name"));
                if (existedBefore) continue;
                boolean exists = false;
                for (JsonNode row : sheet.path(list))
                    exists |= entry.path("id").equals(row.path("catalog").path("id"))
                            && (id.equals(row.path("catalog").path("featureId").asText())
                            || row.path("name").equals(feature.path("name")));
                if (exists) continue;
                String source = learned.path("source").asText();
                JsonNode learnedOrigin = FeatureOrigins.of(learned);
                ObjectNode origin = learnedOrigin == null ? null : learnedOrigin.deepCopy();
                boolean hope = "hope".equals(feature.path("type").asText());
                if ("class".equals(entry.path("kind").asText())) {
                    boolean multiclass = "multiclass".equals(FeatureOrigins.kind(learned));
                    if (multiclass && hope) continue;
                    if (!multiclass) {
                        source = hope ? "Hope feature" : "Class feature - " + entry.path("name").asText();
                        origin = FeatureOrigins.origin(hope ? "hope" : "class").put("name", entry.path("name").asText());
                    }
                }
                ObjectNode row = sheet.objectNode().put("source", source);
                if (origin != null) row.set("origin", origin);
                ObjectNode values = sheet.objectNode(); copy(feature, values, "name", "text", "automation");
                copy(feature, row, "name", "text", "automation");
                if (hope) row.put("hope", true).put("cost", 3);
                merge(sheet, row, values, values, category, entry.path("id").asText());
                ((ObjectNode) row.get("catalog")).put("featureId", id);
                sheet.withArray(list).add(row);
            }
        }
    }

    private static void renameSelections(ObjectNode sheet, String category, JsonNode entry) {
        String old = entry.path("_editorOriginal").path("name").asText();
        String name = entry.path("name").asText();
        if (old.isBlank() || old.equals(name)) return;
        String fullOld = old, fullName = name;
        List<String> fields = switch (category) {
            case "classes" -> "subclass".equals(entry.path("kind").asText()) ? List.of("subclass") : List.of("className");
            case "ancestries" -> List.of("ancestry", "ancestry2");
            case "communities" -> List.of("community");
            case "transformations" -> List.of("transformation");
            case "weapons" -> List.of("primary", "secondary");
            case "armor" -> List.of("armor");
            default -> List.of();
        };
        if ("classes".equals(category) && "subclass".equals(entry.path("kind").asText())) {
            old = old.replaceFirst("^[^:]+:\\s*", "");
            name = name.replaceFirst("^[^:]+:\\s*", "");
        }
        renameFields(sheet, fields, old, name);
        if (sheet.path("mancer").get("choices") instanceof ObjectNode choices) {
            renameFields(choices, fields, fullOld, fullName);
            renameFields(choices, fields, old, name);
        }
        for (JsonNode level : sheet.path("levelUps"))
            for (JsonNode advancement : level.path("advancements"))
                if (advancement.get("multiclass") instanceof ObjectNode multi) {
                    renameFields(multi, fields, fullOld, fullName);
                    renameFields(multi, fields, old, name);
                }
        if (sheet.get("testingBuild") instanceof ObjectNode build) {
            renameFields(build, fields, fullOld, fullName);
            renameFields(build, fields, old, name);
        }
        for (String list : List.of("features", "heritage"))
            for (JsonNode feature : sheet.path(list))
                if (feature instanceof ObjectNode row && category.equals(row.path("catalog").path("category").asText())
                        && row.path("catalog").path("id").equals(entry.path("id"))
                        && FeatureOrigins.of(row) instanceof ObjectNode origin) {
                    // The renamed entry's name goes into the row's origin, and the shown source is worded again from it.
                    boolean subclass = "subclass".equals(entry.path("kind").asText());
                    switch (origin.path("kind").asText()) {
                        case "multiclass" -> {
                            if (subclass) origin.put("subclass", name).put("stage", entry.path("stage").asText());
                            else {
                                origin.put("name", name);
                                origin.remove(List.of("subclass", "stage"));
                            }
                        }
                        default -> origin.put("name", name);
                    }
                    String source = FeatureOrigins.sourceText(origin);
                    if (source != null) row.put("source", source);
                }
    }

    private static void renameFields(ObjectNode object, List<String> fields, String old, String name) {
        for (String field : fields) {
            if (object.path(field).asText().equals(old)) object.put(field, name);
            else if ("ancestry".equals(field) && object.path(field).isTextual()) {
                String[] names = object.path(field).asText().split(" / ");
                for (int i = 0; i < names.length; i++) if (names[i].equals(old)) names[i] = name;
                object.put(field, String.join(" / ", names));
            }
        }
    }

    private static void equipment(ObjectNode sheet, ObjectNode file, String... lists) {
        for (String list : lists)
            for (JsonNode row : sheet.path(list))
                if (row instanceof ObjectNode item && !item.has("generated")) refreshItem(sheet, item, file);
    }

    private static boolean matches(ObjectNode row, JsonNode entry, String category) {
        JsonNode link = row.path("catalog");
        if (link.has("id"))
            return category.equals(link.path("category").asText()) && link.path("id").equals(entry.path("id"));
        return row.path("name").equals(entry.path("name"))
                || row.path("name").equals(entry.path("_editorOriginal").path("name"));
    }

    private static void refreshItem(ObjectNode sheet, ObjectNode row, ObjectNode file) {
        for (JsonNode entry : file.path("entries")) {
            String category = file.path("category").asText();
            if (!matches(row, entry, category)) continue;
            ObjectNode values = values(sheet, entry, category);
            JsonNode original = entry.path("_editorOriginal");
            ObjectNode baseline = values(sheet, original.isObject() ? original : entry, category);
            merge(sheet, row, values, baseline, category, entry.path("id").asText());
            return;
        }
    }

    static ObjectNode values(ObjectNode sheet, JsonNode entry, String category) {
        ObjectNode values = sheet.objectNode();
        copy(entry, values, "name", "automation", "image");
        switch (category) {
            case "armor" -> {
                copy(entry.path("armor"), values, "score", "major", "severe");
                copy(entry, values, "tier", "feature");
            }
            case "weapons" -> {
                copy(entry, values, "pairedItem");
                JsonNode weapon = entry.path("weapon");
                values.put("slot", "secondary".equals(weapon.path("slot").asText()) ? "Secondary" : "Primary");
                values.put("damageType", "magic".equals(weapon.path("damage").path("type").asText()) ? "magic" : "phys");
                copy(weapon, values, "trait", "range");
                int bonus = weapon.path("damage").path("bonus").asInt();
                values.put("damage", weapon.path("damage").path("dice").asText()
                        + (bonus == 0 ? "" : bonus > 0 ? "+" + bonus : String.valueOf(bonus)));
                values.put("hands", weapon.path("burden").asText().toLowerCase(Locale.ROOT).contains("two") ? 2 : 1);
                if (weapon.path("throwable").asBoolean(false)) values.put("throwable", true);
        if (!weapon.path("classifiers").isEmpty()) values.set("classifiers", weapon.get("classifiers").deepCopy());
                copy(entry, values, "tier", "feature");
            }
            case "items", "consumables" -> {
                copy(entry, values, "pairedWeapon");
                if (entry.has("text")) values.set("note", entry.get("text").deepCopy());
            }
            case "domain-cards" -> {
                copy(entry, values, "level", "domain", "text", "recall", "spells");
                if (entry.has("cardType")) values.set("type", entry.get("cardType"));
            }
            default -> { }
        }
        return values;
    }

    /** Refreshes a feature or heritage row; returns its catalog entry when that entry no longer has the row's feature. */
    private static JsonNode refreshFeature(ObjectNode sheet, ObjectNode row, ObjectNode file) {
        String category = file.path("category").asText();
        for (JsonNode entry : file.path("entries")) {
            JsonNode original = entry.has("_editorOriginal") ? entry.get("_editorOriginal") : entry;
            JsonNode link = row.path("catalog");
            boolean linked = category.equals(link.path("category").asText()) && link.path("id").equals(entry.path("id"));
            // An unlinked row is a candidate of the entry its origin names (never read from its shown source).
            JsonNode origin = FeatureOrigins.of(row);
            String kind = origin == null ? "" : origin.path("kind").asText();
            String oldName = original.path("name").asText();
            Set<String> names = new HashSet<>(List.of(oldName, entry.path("name").asText()));
            boolean candidate = switch (category) {
                case "ancestries" -> kind.equals("ancestry") && names.contains(origin.path("name").asText());
                case "communities" -> kind.equals("community") && names.contains(origin.path("name").asText());
                case "transformations" -> kind.equals("transformation") && names.contains(origin.path("name").asText());
                default -> false;
            };
            if ("classes".equals(category)) {
                if ("subclass".equals(entry.path("kind").asText())) {
                    String shortName = oldName.replaceFirst("^[^:]+:\\s*", "");
                    String rowSubclass = kind.equals("multiclass") ? origin.path("subclass").asText() : kind.equals("subclass") ? origin.path("name").asText() : "";
                    candidate = !rowSubclass.isEmpty() && rowSubclass.equals(shortName) && origin.path("stage").asText().equals(entry.path("stage").asText());
                } else candidate = (kind.equals("class") || kind.equals("multiclass") && !origin.has("subclass")) && names.contains(origin.path("name").asText())
                        || kind.equals("hope") && (origin.has("name") ? names.contains(origin.path("name").asText()) : sheet.path("className").asText().equals(oldName));
            }
            if (!linked && (link.has("id") || !candidate)) continue;
            if (row.path("name").equals(entry.path("name")) || row.path("name").equals(original.path("name"))) {
                ObjectNode values = row.objectNode(); copy(entry, values, "name", "text", "automation");
                ObjectNode baseline = row.objectNode(); copy(original, baseline, "name", "text", "automation");
                merge(sheet, row, values, baseline, category, entry.path("id").asText());
                return null;
            }
            int index = 0;
            for (JsonNode feature : entry.path("features")) {
                JsonNode old = original.path("features").path(index++);
                for (JsonNode candidateFeature : original.path("features"))
                    if (feature.has("_catalogFeatureId") && candidateFeature.path("_catalogFeatureId").equals(feature.path("_catalogFeatureId")))
                        old = candidateFeature;
                JsonNode linkedOriginal = original.path("features").path(link.path("feature").asInt(-1));
                boolean selected = linked && link.has("featureId")
                        ? link.path("featureId").asText().equals(CatalogFiles.featureId(entry, feature, "features", index - 1))
                        : linked && link.has("feature") ? linkedOriginal.has("_catalogFeatureId")
                            ? linkedOriginal.path("_catalogFeatureId").equals(feature.path("_catalogFeatureId"))
                            : link.path("feature").asInt(-1) == index - 1
                        : row.path("name").equals(feature.path("name")) || row.path("name").equals(old.path("name"));
                if (!selected) continue;
                ObjectNode values = row.objectNode(); copy(feature, values, "name", "text", "automation");
                ObjectNode baseline = row.objectNode(); copy(old.isObject() ? old : feature, baseline, "name", "text", "automation");
                merge(sheet, row, values, baseline, category, entry.path("id").asText());
                ((ObjectNode) row.get("catalog")).put("featureId", CatalogFiles.featureId(entry, feature, "features", index - 1));
                return null;
            }
            // The GM removed this learned feature from its entry: the character loses it with its saved state.
            if (linked && (link.has("featureId") || link.has("feature"))) return entry;
        }
        return null;
    }

    /** Catalog categories whose rules are shared content that saved rows follow on every load (persist.ts refresh). */
    private static final Set<String> SHARED_CONTENT = Set.of("classes", "ancestries", "communities",
            "transformations", "domain-cards");

    private static void merge(ObjectNode sheet, ObjectNode row, ObjectNode values, ObjectNode legacy, String category, String id) {
        String oldName = row.path("name").asText();
        JsonNode previous = row.path("catalog").path("values");
        // A feature, heritage or card row never linked before has no recorded catalog values; its baseline is the
        // current entry. If the entry's automation has since switched version (a maintained source rewritten as v2), the
        // stored copy is the earlier catalog copy, not an override: these rows follow the compendium (as the browser's
        // refresh does), so they take the catalog copy instead of staying v1 for good. Equipment rows keep the mixed-version rule
        // (an unlinked differing copy is a GM override and is kept whole).
        boolean firstLink = !previous.isObject() && SHARED_CONTENT.contains(category);
        if (!previous.isObject()) previous = legacy;
        var keys = new LinkedHashSet<String>();
        previous.fieldNames().forEachRemaining(keys::add);
        values.fieldNames().forEachRemaining(keys::add);
        for (String key : keys) {
            // Names are identities used by rules/actions; the stable link keeps renames attached. Mixed versions: when
            // the automation's version (v1 or v2) differs between the row, the previous catalog values and the new ones, an
            // unchanged row takes the catalog's as usual, but an overridden row is kept whole: merging v1 overrides field by
            // field into a v2 block (or the reverse) would make a hybrid that is neither version (such rows are kept).
            boolean versionSwitch = "automation".equals(key) && row.has(key) && (CatalogSources.isV2(row.get(key)) != CatalogSources.isV2(values.get(key))
                    || CatalogSources.isV2(previous.get(key)) != CatalogSources.isV2(values.get(key)));
            if (versionSwitch && firstLink) {
                if (values.has(key)) row.set(key, values.get(key).deepCopy());
                else row.remove(key);
                continue;
            }
            if (versionSwitch && !Objects.equals(row.get(key), previous.get(key))) continue;
            if ("name".equals(key) || "image".equals(key) && !row.has(key) || Objects.equals(row.get(key), previous.get(key))) {
                if (values.has(key)) row.set(key, values.get(key).deepCopy());
                else row.remove(key);
            } else if (row.get(key) instanceof ObjectNode nested && previous.get(key) instanceof ObjectNode old
                    && values.get(key) instanceof ObjectNode next) {
                mergeFields(nested, old, next);
            }
        }
        ObjectNode link = row.objectNode().put("category", category).put("id", id);
        link.set("values", values.deepCopy());
        row.set("catalog", link);
        String name = row.path("name").asText();
        if (!oldName.equals(name)) {
            String kind = switch (category) {
                case "armor" -> "armor";
                case "weapons" -> "weapon";
                case "items", "consumables" -> "item";
                case "domain-cards" -> "card";
                default -> "feat";
            };
            String oldKey = kind + ":" + oldName, newKey = kind + ":" + name;
            if (sheet.get("usage") instanceof ObjectNode usage) {
                var usageKeys = new ArrayList<String>(); usage.fieldNames().forEachRemaining(usageKeys::add);
                for (String key : usageKeys)
                    if (key.equals(oldKey) || key.startsWith(oldKey + ":")) {
                        String target = newKey + key.substring(oldKey.length());
                        if (!usage.has(target)) usage.set(target, usage.get(key));
                        else if (usage.get(target) instanceof ObjectNode counter)
                            counter.put("used", Math.max(counter.path("used").asInt(), usage.path(key).path("used").asInt()));
                        usage.remove(key);
                    }
                    for (JsonNode effect : sheet.path("effects"))
                        if (effect instanceof ObjectNode object) {
                            String source = effect.path("source").asText();
                            if (source.equals(oldName) || source.startsWith(oldName + " - "))
                                object.put("source", name + source.substring(oldName.length()));
                            String sourceKey = effect.path("sourceKey").asText();
                            if (sourceKey.equals(oldKey) || sourceKey.startsWith(oldKey + ":"))
                                object.put("sourceKey", newKey + sourceKey.substring(oldKey.length()));
                        }
            }
        }
    }

    private static void copy(JsonNode from, ObjectNode to, String... keys) {
        for (String key : keys) if (from.has(key)) to.set(key, from.get(key).deepCopy());
    }

    private static void mergeFields(ObjectNode object, ObjectNode previous, ObjectNode next) {
        var fields = new LinkedHashSet<String>();
        previous.fieldNames().forEachRemaining(fields::add);
        next.fieldNames().forEachRemaining(fields::add);
        for (String field : fields) {
            if (Objects.equals(object.get(field), previous.get(field))) {
                if (next.has(field)) object.set(field, next.get(field).deepCopy());
                else object.remove(field);
            } else if (object.get(field) instanceof ObjectNode child && previous.get(field) instanceof ObjectNode old
                    && next.get(field) instanceof ObjectNode updated) mergeFields(child, old, updated);
        }
    }
}
