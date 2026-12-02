package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.PassiveStatFold;
import dmmt.online.automation.SourceAutomation;

import java.util.ArrayList;
import java.util.List;

/**
 * The sheet-derived identity of a roll in chat (automation v2, G2b): the weapon and active domain card the roll was made
 * with, derived by the host from the roller's stored sheet when the roll is posted, as the roller's sheet derives
 * {@code event.roll} (`sheetRollEvent` and `postedRoll` in the browser). Other characters' clients read it to evaluate ally
 * and any after-roll triggers, and the host reads it to check a trigger's {@code scope}. Because the host derives it, it is
 * never taken from a client.
 */
final class RollIdentity {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final java.util.regex.Pattern CARD_TAG = java.util.regex.Pattern.compile("^(?:featureAction:)?card:(?:Copycat/)?([^/:]+)");

    private RollIdentity() { }

    /**
     * {@code {weapon?: {name, range, damageType, own, slot?, source?}, spellCard?: {id, domain}}} for a roll message of the
     * sheet's character. The weapon is the effect replacement weapon or an active weapon named by the roll's {@code weapon}
     * (after a {@code weaponProfile:} alternate; a generated companion or feature weapon there is not own), else the
     * companion's attack; any other named weapon (a feature or spell weapon the browser generates) has no range and the
     * damage type of its tags, and is not own. {@code slot} and {@code source} (the weapon row's instance ID) are set only for
     * an own weapon on a roll without {@code spelldamage}, as `RollMeta.weapon` is. A Copycat borrowed card counts only while
     * its source actor is not in {@code disabledActors} (the session's, `CharacterSheetRules.disabledActors`).
     */
    static ObjectNode derive(JsonNode sheet, JsonNode roll, java.util.Set<String> disabledActors) {
        return derive(sheet, roll, disabledActors, 0);
    }

    /** {@link #derive(JsonNode, JsonNode, java.util.Set)} with the GM's Fear, which a v2 weapon profile's expressions may read. */
    static ObjectNode derive(JsonNode sheet, JsonNode roll, java.util.Set<String> disabledActors, int fear) {
        ObjectNode out = MAPPER.createObjectNode();
        List<String> tags = List.of(roll.path("source").asText("").split(","));
        String name = roll.path("weapon").asText("");
        if (!name.isBlank()) {
            String profile = null;
            for (String tag : tags) if (tag.startsWith("weaponProfile:")) profile = tag.substring("weaponProfile:".length());
            JsonNode weapon = null;
            for (JsonNode effect : sheet.path("effects"))
                if (effect.path("weapon").isObject()) { weapon = effect.path("weapon"); break; }
            List<JsonNode> own = new ArrayList<>();
            if (weapon != null) own.add(weapon);
            else sheet.path("activeWeapons").forEach(own::add);
            JsonNode found = null;
            for (JsonNode candidate : own) if (name.equals(candidate.path("name").asText())) { found = candidate; break; }
            ObjectNode identity = out.putObject("weapon").put("name", name);
            if (found != null) {
                String range = found.path("range").asText("");
                String damageType = found.path("damageType").asText("");
                SourceAutomation automation = SourceAutomation.of(found.path("automation"));
                if (profile != null && automation.isV1())
                    for (JsonNode alternate : automation.v1().path("alternateProfiles"))
                        if (profile.equals(alternate.path("label").asText())) {
                            range = alternate.path("range").asText(range);
                            if (alternate.hasNonNull("damageType")) damageType = alternate.path("damageType").asText();
                            break;
                        }
                // Task R2: a v2 weapon's alternate profiles are its passive weaponProfile steps (read on the stored copy, which
                // hydration keeps equal to a v2 catalog copy). A profile whose source cannot run (no instance ID yet, invalid)
                // leaves the base statistics, as the browser does.
                if (profile != null && automation.isV2() && found.path("instanceId").isTextual()) {
                    PassiveStatFold fold = CharacterSheetRules.lifecycleFold(sheet, fear, disabledActors);
                    String key = fold.sourceKey(found.get("automation"));
                    if (key != null) for (PassiveStatFold.PassiveOperation operation : fold.passiveOperations("weaponProfile",
                            (source, kind) -> source.equals(key))) {
                        JsonNode alternate = operation.operation();
                        if (!profile.equals(alternate.path("label").asText())) continue;
                        range = alternate.path("range").asText(range);
                        if (alternate.hasNonNull("damageType")) damageType = alternate.path("damageType").asText();
                        break;
                    }
                }
                // A generated companion or feature weapon reports its range and damage type but is not own (`selectedWeapon`).
                boolean ownWeapon = !List.of("companion", "feature").contains(found.path("generated").asText(""));
                identity.put("range", range).put("damageType", damageType).put("own", ownWeapon);
                if (ownWeapon && !tags.contains("spelldamage")) {
                    identity.put("slot", "Secondary".equals(found.path("slot").asText()) ? "secondary" : "primary");
                    if (found.path("instanceId").isTextual() && !found.path("instanceId").asText().isEmpty())
                        identity.put("source", found.path("instanceId").asText());
                }
            } else {
                JsonNode companion = sheet.path("companion");
                boolean pet = companion.isObject() && name.equals(companion.path("name").asText() + ": " + companion.path("attack").asText());
                // Otherwise a feature or spell weapon the browser generates (`featureWeapon` in view.ts): no range, and the damage
                // type its damage tags carry.
                identity.put("range", pet ? companion.path("range").asText("") : "")
                        .put("damageType", pet ? companion.path("damageType").asText("") : tags.contains("magicdamage") ? "magic" : "phys")
                        .put("own", false);
            }
        }
        if (tags.contains("spellcast") || tags.contains("spelldamage")) {
            List<String> names = new ArrayList<>();
            for (String tag : tags) {
                var matcher = CARD_TAG.matcher(tag);
                if (matcher.find()) names.add(matcher.group(1));
            }
            String sourceName = roll.path("rollSource").path("name").asText("");
            if (!sourceName.isEmpty()) names.add(sourceName);
            List<JsonNode> cards = new ArrayList<>();
            for (JsonNode card : sheet.path("loadout")) {
                cards.add(card);
                // A borrowed card counts only while its source actor is enabled (`copiedCardAvailable`).
                if ("Copycat".equals(card.path("name").asText()) && card.path("borrowedCard").path("card").isObject()
                        && !disabledActors.contains(card.path("borrowedCard").path("sourceActorId").asText()))
                    cards.add(card.path("borrowedCard").path("card"));
            }
            for (String wanted : names) {
                JsonNode card = null;
                for (JsonNode candidate : cards) if (wanted.equals(candidate.path("name").asText())) { card = candidate; break; }
                if (card == null) for (JsonNode candidate : cards)
                    for (JsonNode spell : candidate.path("spells"))
                        if (card == null && wanted.equals(spell.path("name").asText())) card = candidate;
                String id = card == null ? "" : card.path("catalog").path("id").asText("");
                String domain = card == null ? "" : card.path("domain").asText("");
                if (!id.isEmpty() && !domain.isEmpty()) {
                    out.putObject("spellCard").put("id", id).put("domain", domain);
                    break;
                }
            }
        }
        return out;
    }

    /**
     * Whether an after-roll trigger's {@code scope} selects the roll for the source {@code sourceKey} of {@code holderId},
     * as `rollMatches` does in runtime.ts from the roll's meta weapon.
     */
    static boolean scopeMatches(String scope, JsonNode identity, String holderId, String rollerId, String sourceKey) {
        JsonNode weapon = identity.path("weapon");
        String slot = weapon.path("slot").asText("");
        return switch (scope) {
            case "any" -> true;
            case "anyWeapon" -> !slot.isEmpty();
            case "primaryWeapon" -> "primary".equals(slot);
            case "secondaryWeapon" -> "secondary".equals(slot);
            case "sourceWeapon" -> !slot.isEmpty() && holderId.equals(rollerId)
                    && sourceKey.equals(weapon.path("source").asText(null));
            default -> false;
        };
    }
}
