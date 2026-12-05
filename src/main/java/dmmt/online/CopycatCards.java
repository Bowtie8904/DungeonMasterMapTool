package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Card borrowing (Copycat). A card borrows other cards when its automation has a {@code borrowCard} step, and only such a row
 * keeps a {@code borrowedCard}. The embedded card is host-owned and its automation is always rebuilt from the catalog. Its keys
 * use the fixed {@code Copycat/<card>} namespace.
 */
final class CopycatCards {
    private CopycatCards() {}

    static JsonNode activeCard(JsonNode sheet, String name) {
        for (JsonNode card : sheet.path("loadout"))
            if (name.equals(card.path("name").asText())) return card;
        return null;
    }

    /** The card's {@code borrowCard} step (the validator allows it only directly in an action rule), or null. */
    static JsonNode borrowStep(JsonNode card) {
        for (JsonNode rule : card.path("automation").path("rules")) {
            if (!"action".equals(rule.path("trigger").path("type").asText())) continue;
            for (JsonNode step : rule.path("steps")) if ("borrowCard".equals(step.path("type").asText())) return step;
        }
        return null;
    }

    /** Whether the card borrows other cards: its automation has a {@code borrowCard} step. */
    static boolean borrows(JsonNode card) {
        return borrowStep(card) != null;
    }

    /** The first loadout card that borrows other cards, or null. */
    static JsonNode activeBorrower(JsonNode sheet) {
        for (JsonNode card : sheet.path("loadout")) if (borrows(card)) return card;
        return null;
    }

    /** The first loadout card that holds a borrowed card, or null. */
    static JsonNode activeBorrowing(JsonNode sheet) {
        for (JsonNode card : sheet.path("loadout")) if (card.path("borrowedCard").isObject()) return card;
        return null;
    }

    static boolean rested(JsonNode current, JsonNode previous) {
        return current.path("longRestRevision").asLong() > previous.path("longRestRevision").asLong()
                || current.path("shortRestsInRow").asInt() > previous.path("shortRestsInRow").asInt();
    }

    static ObjectNode prepare(JsonNode catalog, JsonNode borrower) {
        ObjectNode card = catalog.deepCopy();
        card.remove(List.of("borrowedCard", "catalog"));
        String type = catalog.path("cardType").asText(catalog.path("type").asText("ability"));
        card.put("type", type.substring(0, 1).toUpperCase(Locale.ROOT) + type.substring(1).toLowerCase(Locale.ROOT));
        for (JsonNode trait : borrower.path("traits"))
            if (trait.path("spellcast").asBoolean()) { card.put("spellcast", trait.path("name").asText()); break; }
        String prefix = "Copycat/" + card.path("name").asText();
        Map<String, String> replacements = new LinkedHashMap<>();
        replacements.put("card:" + card.path("name").asText(), "card:" + prefix);
        for (JsonNode spell : card.path("spells")) {
            replacements.put("card:" + spell.path("name").asText(), "card:" + prefix + "/" + spell.path("name").asText());
            replacements.put("card:" + card.path("name").asText() + "/" + spell.path("name").asText(), "card:" + prefix + "/" + spell.path("name").asText());
        }
        discover(card.path("automation"), prefix, replacements);
        for (JsonNode spell : card.path("spells")) discover(spell.path("automation"), prefix, replacements);
        if (card.has("automation")) card.set("automation", rewrite(card.get("automation"), replacements, prefix));
        for (JsonNode spell : card.path("spells"))
            if (spell instanceof ObjectNode object && object.has("automation"))
                object.set("automation", rewrite(object.get("automation"), replacements, prefix));
        return card;
    }

    /**
     * The group of a borrowed card's effect: a {@code group} is an ID, so it cannot hold the "/" of the borrowed prefix; it becomes
     * {@code Copycat_<card>_<group>} (characters other than letters, digits, "_" and "-" replaced by "_", at most 128).
     * Applied to the effect's own field only: a v2 group is not replaced wherever the same text occurs.
     */
    static String borrowedGroup(String prefix, String group) {
        String id = (prefix + "_" + group).replaceAll("[^A-Za-z0-9_-]", "_");
        return id.length() <= 128 ? id : id.substring(0, 128);
    }

    /**
     * The borrowed card's effect names (browser copycat.ts {@code prepareBorrowedCard}). Its resources and pools need no renaming:
     * a borrowed source runs scoped by its pool scope, so its resource and pool IDs stay as the catalog declares them.
     */
    private static void discover(JsonNode value, String prefix, Map<String, String> replacements) {
        if (value.isObject()) {
            JsonNode effect = value.path("effect");
            if (effect.has("name")) replacements.put(effect.path("name").asText(), prefix + ": " + effect.path("name").asText());
        }
        for (JsonNode child : value) discover(child, prefix, replacements);
    }

    private static JsonNode rewrite(JsonNode value, Map<String, String> replacements, String prefix) {
        if (value.isTextual()) {
            String text = value.asText();
            // A roll selector ("source:<selector>") names the source tag, which takes the borrowed prefix.
            if (text.startsWith("source:"))
                return TextNode.valueOf("source:" + rewrite(TextNode.valueOf(text.substring("source:".length())), replacements, prefix).asText());
            for (var replacement : replacements.entrySet())
                if (replacement.getKey().startsWith("card:"))
                    for (String kind : List.of("featureAction", "option"))
                        if (text.startsWith(kind + ":" + replacement.getKey() + ":"))
                            return TextNode.valueOf(text.replace(kind + ":" + replacement.getKey() + ":", kind + ":" + replacement.getValue() + ":"));
            return TextNode.valueOf(replacements.getOrDefault(text, text));
        }
        if (value instanceof ObjectNode object) {
            ObjectNode out = object.objectNode();
            object.fields().forEachRemaining(field -> out.set(replacements.getOrDefault(field.getKey(), field.getKey()), rewrite(field.getValue(), replacements, prefix)));
            if (object.path("effect") instanceof ObjectNode source && source.path("group").isTextual()
                    && out.path("effect") instanceof ObjectNode copy)
                copy.put("group", borrowedGroup(prefix, source.path("group").asText()));
            return out;
        }
        if (value instanceof ArrayNode array) {
            ArrayNode out = array.arrayNode();
            array.forEach(child -> out.add(rewrite(child, replacements, prefix)));
            return out;
        }
        return value;
    }

    static boolean clear(ObjectNode sheet, ObjectNode copycat) {
        JsonNode borrowed = copycat.path("borrowedCard");
        if (!borrowed.isObject()) return false;
        String prefix = "Copycat/" + borrowed.path("card").path("name").asText();
        String key = "card:" + prefix;
        if (sheet.path("effects") instanceof ArrayNode effects) {
            for (int i = effects.size() - 1; i >= 0; i--) {
                JsonNode effect = effects.get(i);
                if (effect.path("name").asText().startsWith(prefix + ": ")
                        || effect.path("source").asText().startsWith(prefix)
                        || effect.path("sourceKey").asText().startsWith(key)
                        || borrowedV2Key(copycat, effect.path("sourceKey").asText())) effects.remove(i);
            }
        }
        if (sheet.path("resources") instanceof ObjectNode resources) {
            List<String> keys = new ArrayList<>();
            resources.fieldNames().forEachRemaining(id -> { if (id.startsWith(prefix + "/")) keys.add(id); });
            resources.remove(keys);
        }
        if (sheet.path("usage") instanceof ObjectNode usage) {
            List<String> keys = new ArrayList<>();
            usage.fieldNames().forEachRemaining(id -> { if (id.equals(key) || id.startsWith(key + "/") || id.startsWith(key + ":")) keys.add(id); });
            usage.remove(keys);
        }
        // A borrowed card (and its spells) keeps its saved state under `<card instanceId>/borrowed[/...]`.
        if (sheet.path("automationState").path("sources") instanceof ObjectNode sources) {
            List<String> keys = new ArrayList<>();
            sources.fieldNames().forEachRemaining(id -> { if (borrowedV2Key(copycat, id)) keys.add(id); });
            sources.remove(keys);
        }
        copycat.remove("borrowedCard");
        sheet.put("compendiumRevision", sheet.path("compendiumRevision").asLong() + 1);
        return true;
    }

    /** Whether {@code key} is the v2 source key of {@code copycat}'s borrowed card or of one of its spells. */
    static boolean borrowedV2Key(JsonNode copycat, String key) {
        String id = copycat.path("instanceId").asText("");
        return !id.isEmpty() && (key.equals(id + "/borrowed") || key.startsWith(id + "/borrowed/"));
    }

    static void preserveSave(ObjectNode saved, JsonNode previous) {
        for (String location : List.of("loadout", "vault"))
            for (JsonNode entry : saved.path(location)) {
                if (!(entry instanceof ObjectNode card)) continue;
                card.remove("borrowedCard");
                if (!borrows(card)) continue;
                String name = card.path("name").asText();
                JsonNode original = null;
                for (String priorLocation : List.of("loadout", "vault"))
                    for (JsonNode prior : previous.path(priorLocation))
                        if (name.equals(prior.path("name").asText())) original = prior;
                if (original != null && original.path("borrowedCard").isObject()) {
                    card.set("borrowedCard", original.path("borrowedCard").deepCopy());
                    // A copied card keeps its Banish difficulty in its saved automation state (state.banishDifficulty), so
                    // the saved borrowedCard stays as the host has it; the client cannot edit the copied card.
                    if (rested(saved, previous)) clear(saved, card);
                }
            }
    }

    static void synchronize(Map<String, ObjectNode> party, Map<String, ObjectNode> previousParty) {
        for (var entry : party.entrySet()) {
            ObjectNode sheet = entry.getValue();
            for (String location : List.of("loadout", "vault"))
                for (JsonNode node : sheet.path(location)) {
                    if (!(node instanceof ObjectNode card) || !card.path("borrowedCard").isObject()) continue;
                    JsonNode source = party.get(card.path("borrowedCard").path("sourceActorId").asText());
                    if (rested(sheet, previousParty.getOrDefault(entry.getKey(), sheet))
                            || source == null || activeCard(source, card.path("borrowedCard").path("card").path("name").asText()) == null)
                        clear(sheet, card);
                }
        }
        for (ObjectNode sheet : party.values()) {
            if (!(sheet.path("effects") instanceof ArrayNode effects)) continue;
            for (int i = effects.size() - 1; i >= 0; i--) {
                JsonNode effect = effects.get(i);
                String key = effect.path("sourceKey").asText();
                if (!key.startsWith("card:Copycat/")) continue;
                JsonNode caster = party.get(effect.path("sourceActorId").asText());
                JsonNode copycat = caster == null ? null : activeBorrowing(caster);
                String activeKey = copycat == null ? ""
                        : "card:Copycat/" + copycat.path("borrowedCard").path("card").path("name").asText();
                if (activeKey.isEmpty() || !(key.equals(activeKey) || key.startsWith(activeKey + "/"))) effects.remove(i);
            }
        }
    }

    static List<JsonNode> borrowedAutomation(JsonNode sheet) {
        List<JsonNode> out = new ArrayList<>();
        JsonNode copycat = activeBorrowing(sheet);
        if (copycat != null)
            out.add(copycat.path("borrowedCard").path("card").path("automation"));
        return out;
    }
}
