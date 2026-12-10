package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.PassiveStatFold;
import dmmt.online.automation.SourceAutomation;
import dmmt.service.JsonMappers;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The sheet-derived identity of a roll in chat (automation v2): the weapon and active domain card the roll was made
 * with, derived by the host from the roller's stored sheet when the roll is posted, as the roller's sheet derives
 * {@code event.roll} (`sheetRollEvent` and `postedRoll` in the browser). Other characters' clients read it to evaluate ally
 * and any after-roll triggers, and the host reads it to check a trigger's {@code scope}. Because the host derives it, it is
 * never taken from a client.
 */
final class RollIdentity {
    private static final ObjectMapper MAPPER = JsonMappers.MAPPER;
    private static final Pattern CARD_TAG = Pattern.compile("^(?:featureAction:)?card:(?:Copycat/)?([^/:]+)");

    /** The range of a thrown weapon's attack (the browser's `THROWN_RANGE`). */
    static final String THROWN_RANGE = "Very Close";

    private RollIdentity() { }

    /**
     * {@code {weapon?: {name, range, damageType, own, slot?, source?, classifiers?}, spellCard?: {id, domain}}} for a roll message of the
     * sheet's character. The weapon is the effect replacement weapon or an active weapon named by the roll's {@code weapon}
     * (after a {@code weaponProfile:} alternate; a generated companion or feature weapon there is not own; a {@code thrown}
     * roll also finds its throwable weapon among carried weapons and reports Very Close range), else the
     * companion's attack; any other named weapon (a feature or spell weapon the browser generates) has no range and the
     * damage type of its tags, and is not own. {@code slot}, {@code source} (the weapon row's instance ID) and {@code classifiers}
     * (the weapon's or its profile's non-empty classifier list) are set only for an own weapon on a roll without
     * {@code spelldamage}, as `RollMeta.weapon` is. A Copycat borrowed card counts only while
     * its source actor is not in {@code disabledActors} (the session's, `CharacterSheetRules.disabledActors`).
     */
    static ObjectNode derive(JsonNode sheet, JsonNode roll, Set<String> disabledActors) {
        return derive(sheet, roll, disabledActors, 0);
    }

    /** {@link #derive(JsonNode, JsonNode, java.util.Set)} with the GM's Fear, which a v2 weapon profile's expressions may read. */
    static ObjectNode derive(JsonNode sheet, JsonNode roll, Set<String> disabledActors, int fear) {
        ObjectNode out = MAPPER.createObjectNode();
        List<String> tags = List.of(roll.path("source").asText("").split(","));
        String name = roll.path("weapon").asText("");
        if (!name.isBlank()) putWeapon(out, sheet, tags, name, disabledActors, fear);
        if (tags.contains("spellcast") || tags.contains("spelldamage")) putSpellCard(out, sheet, roll, tags, disabledActors);
        return out;
    }

    /** The {@code weapon} identity of a roll naming the weapon {@code name}. */
    private static void putWeapon(ObjectNode out, JsonNode sheet, List<String> tags, String name,
                                  Set<String> disabledActors, int fear) {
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
        // A thrown attack (`thrown` tag) moves its throwable weapon to carried equipment: its damage roll still names it.
        boolean thrown = weapon == null && tags.contains("thrown");
        if (found == null && thrown) for (JsonNode candidate : sheet.path("carriedWeapons"))
            if (name.equals(candidate.path("name").asText()) && candidate.path("throwable").asBoolean(false)) { found = candidate; break; }
        if (thrown && found != null && !found.path("throwable").asBoolean(false)) thrown = false;
        ObjectNode identity = out.putObject("weapon").put("name", name);
        if (found != null) {
            putFoundWeapon(identity, sheet, found, tags, thrown ? null : profile, disabledActors, fear);
            // The SRD throwing rule: a thrown weapon attacks within Very Close range.
            if (thrown) identity.put("range", THROWN_RANGE);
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

    /** The identity of a weapon found on the sheet, with the statistics of the roll's weapon profile ({@code profile}). */
    private static void putFoundWeapon(ObjectNode identity, JsonNode sheet, JsonNode found, List<String> tags, String profile,
                                       Set<String> disabledActors, int fear) {
        String range = found.path("range").asText("");
        String damageType = found.path("damageType").asText("");
        JsonNode classifiers = found.path("classifiers");
        SourceAutomation automation = SourceAutomation.of(found.path("automation"));
        // A v2 weapon's alternate profiles are its passive weaponProfile steps (read on the stored copy, which hydration
        // keeps equal to a v2 catalog copy). A profile whose source cannot run (no instance ID yet, invalid) leaves the base
        // statistics, as the browser does; so does a v1 weapon, whose profiles are not read.
        if (profile != null && automation.isV2() && found.path("instanceId").isTextual()) {
            PassiveStatFold fold = CharacterSheetRules.lifecycleFold(sheet, fear, disabledActors);
            String key = fold.sourceKey(found.get("automation"));
            if (key != null) for (PassiveStatFold.PassiveOperation operation : fold.passiveOperations("weaponProfile",
                    (source, kind) -> source.equals(key))) {
                JsonNode alternate = operation.operation();
                if (!profile.equals(alternate.path("label").asText())) continue;
                range = alternate.path("range").asText(range);
                if (alternate.hasNonNull("damageType")) damageType = alternate.path("damageType").asText();
                // A profile's own classifier list replaces the weapon's (the Gunblade's Melee profile fires no ammunition).
                if (alternate.path("classifiers").isArray()) classifiers = alternate.path("classifiers");
                break;
            }
        }
        // A generated companion or feature weapon reports its range and damage type but is not own (`selectedWeapon`).
        boolean ownWeapon = !List.of("companion", "feature").contains(found.path("generated").asText(""));
        identity.put("range", range).put("damageType", damageType).put("own", ownWeapon);
        if (ownWeapon && !tags.contains("spelldamage")) {
            identity.put("slot", "Secondary".equals(found.path("slot").asText()) ? "secondary" : "primary");
            // The weapon's classifiers (`weapon.classifiers`, after the profile), read by a trigger's `weaponClassifiers`.
            if (classifiers.isArray() && !classifiers.isEmpty()) identity.set("classifiers", classifiers.deepCopy());
            if (found.path("instanceId").isTextual() && !found.path("instanceId").asText().isEmpty())
                identity.put("source", found.path("instanceId").asText());
        }
    }

    /** The {@code spellCard} of a spellcast or spell damage roll: the first named loadout card with a catalog id and domain. */
    private static void putSpellCard(ObjectNode out, JsonNode sheet, JsonNode roll, List<String> tags,
                                     Set<String> disabledActors) {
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
            if (card.path("borrowedCard").path("card").isObject()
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

    /**
     * Whether a roll trigger's {@code weaponClassifiers} (absent: every roll) selects the roll: its identity's weapon carries at
     * least one of them, as `rollMatches` does in runtime.ts.
     */
    static boolean classifiersMatch(JsonNode wanted, JsonNode identity) {
        if (!wanted.isArray()) return true;
        JsonNode have = identity.path("weapon").path("classifiers");
        for (JsonNode id : wanted) for (JsonNode own : have) if (id.asText().equals(own.asText())) return true;
        return false;
    }
}
