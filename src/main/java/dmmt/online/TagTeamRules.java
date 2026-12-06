package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.RuleTexts;
import dmmt.online.automation.SourceAutomation;
import dmmt.online.text.TextCatalog;
import dmmt.service.JsonMappers;

import java.security.SecureRandom;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The pure rules of a Tag Team Roll ({@link TagTeamService}): the participants' effect, the roll tag that links a roll to its team,
 * the roll and damage slots, and the states derived from a team (wire shape, map state key {@code tagTeams}).
 */
final class TagTeamRules {
    private static final ObjectMapper MAPPER = JsonMappers.MAPPER;
    /** The participant effect's roll option; a roll that used it carries {@code option:effect:<effectId>:tag-team}. */
    static final String OPTION = "tag-team";
    /** The participant effect's tag (Tactician's d20 Hope Die reads it with {@code hasEffectTag}). */
    static final String EFFECT_TAG = "tag-team";
    /** The standard way: 3 Hope, one partner, counting against the session limit. */
    static final String STANDARD = "standard";
    static final int STANDARD_HOPE = 3;
    private static final Pattern ROLL_TAG = Pattern.compile("^option:effect:(tagteam-[a-z0-9]+-\\d+):tag-team$");
    /** The roll tags that name a source of the roller by its usage key. */
    private static final List<String> SOURCE_PREFIXES = List.of("feat:", "card:", "item:", "weapon:", "armor:");
    private static final String ID_CHARACTERS = "abcdefghijklmnopqrstuvwxyz0123456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private TagTeamRules() {
    }

    /** A new team ID ({@code [a-z0-9]{12}}). */
    static String newTeamId() {
        StringBuilder id = new StringBuilder();
        for (int i = 0; i < 12; i++) id.append(ID_CHARACTERS.charAt(RANDOM.nextInt(ID_CHARACTERS.length())));
        return id.toString();
    }

    /** The effect ID of participant {@code index} of team {@code teamId}. */
    static String effectId(String teamId, int index) {
        return "tagteam-" + teamId + "-" + index;
    }

    /**
     * The effect a participant holds until their Tag Team roll: one optional before-roll option on their next action roll (never a
     * reaction or damage roll), on by default, that removes the effect when the roll's options commit. {@code ally} names the
     * other participants.
     */
    static ObjectNode effect(String id, String initiatorId, String ally) {
        String source = TextCatalog.sharedText("tagTeam.source");
        ObjectNode effect = MAPPER.createObjectNode().put("id", id).put("key", id)
                .put("name", TextCatalog.sharedText("tagTeam.effect.name", Map.of("ally", ally)))
                .put("kind", "buff").put("stacking", "stack").put("until", "scene").put("source", source)
                .put("sourceActorId", initiatorId);
        effect.putObject("params");
        effect.putArray("tags").add(EFFECT_TAG);
        effect.put("text", TextCatalog.sharedText("tagTeam.effect.text"));
        ObjectNode rule = effect.putObject("automation").putArray("rules").addObject().put("id", OPTION).put("label", source);
        rule.putObject("trigger").put("type", "roll").put("phase", "before").put("on", "action")
                .put("activation", "optional").put("defaultOn", true);
        rule.putObject("condition").put("expr", "!contains(event.roll.tags, \"reaction\") && !contains(event.roll.tags, \"damage\")");
        rule.putObject("presentation").put("mergeRollModifier", true).put("optionId", OPTION);
        ArrayNode steps = rule.putArray("steps");
        steps.addObject().put("type", "rollModifier").put("value", 0);
        steps.addObject().put("type", "removeEffect").put("key", id);
        RuleTexts.fillEffect(effect);
        return effect;
    }

    /** The roll's tags (its comma-separated {@code source}). */
    static List<String> tags(JsonNode roll) {
        return List.of(roll.path("source").asText("").split(","));
    }

    /** The participant effect a roll used (its Tag Team option tag), or null for a roll that is not a Tag Team roll. */
    static String rollEffectId(JsonNode roll) {
        for (String tag : tags(roll)) {
            Matcher matcher = ROLL_TAG.matcher(tag);
            if (matcher.matches()) return matcher.group(1);
        }
        return null;
    }

    static boolean isTagTeamRoll(JsonNode roll) {
        return rollEffectId(roll) != null;
    }

    /**
     * A participant's roll slot from their posted Duality roll: a critical when the dice match, else the roll's outcome (an edit
     * may override it) or the higher die; success against the difficulty when the roll has one (a critical always succeeds);
     * {@code damaging} when the roll deals damage on a success (an attack, or a source whose after-roll rule requests damage).
     */
    static ObjectNode rollSlot(JsonNode roll, boolean damaging) {
        int hope = roll.path("rolls").path(0).asInt(), fear = roll.path("rolls").path(1).asInt();
        String outcome = hope == fear ? "crit" : roll.path("outcome").asText(hope > fear ? "hope" : "fear");
        if (!"hope".equals(outcome) && !"fear".equals(outcome) && !"crit".equals(outcome)) outcome = hope > fear ? "hope" : "fear";
        ObjectNode slot = MAPPER.createObjectNode().put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong())
                .put("label", roll.path("label").asText("")).put("total", roll.path("total").asInt())
                .put("hope", hope).put("fear", fear).put("outcome", outcome);
        if (roll.path("difficulty").isInt()) {
            slot.put("difficulty", roll.path("difficulty").asInt());
            slot.put("success", "crit".equals(outcome) || roll.path("total").asInt() >= roll.path("difficulty").asInt());
        }
        slot.put("damaging", damaging);
        return slot;
    }

    /**
     * The source keys a roll names (its {@code feat:}, {@code card:}, {@code item:}, {@code weapon:} and {@code armor:} tags and the
     * key of a {@code featureAction:<key>:<action>} tag), then the keys its roll source's name would have.
     */
    static Set<String> sourceKeys(JsonNode roll) {
        Set<String> keys = new LinkedHashSet<>();
        for (String tag : tags(roll)) {
            if (tag.startsWith("featureAction:") && tag.lastIndexOf(':') > "featureAction:".length())
                keys.add(tag.substring("featureAction:".length(), tag.lastIndexOf(':')));
            else for (String prefix : SOURCE_PREFIXES) if (tag.startsWith(prefix) && tag.length() > prefix.length()) keys.add(tag);
        }
        String name = roll.path("rollSource").path("name").asText("");
        if (!name.isBlank()) for (String prefix : List.of("card:", "feat:", "item:")) keys.add(prefix + name);
        return keys;
    }

    /**
     * Whether a v2 automation has an after-roll rule for the roller's own roll that reacts to {@code roll} (its {@code on}, as the
     * host matches it for a posted roll) with a {@code requestDamage} step anywhere in its steps.
     */
    static boolean requestsDamageAfter(JsonNode automation, JsonNode roll) {
        for (JsonNode rule : automation.path("rules")) {
            JsonNode trigger = rule.path("trigger");
            if (!"roll".equals(trigger.path("type").asText()) || !"after".equals(trigger.path("phase").asText())) continue;
            String audience = trigger.path("audience").asText("self");
            if ("ally".equals(audience) || "otherPlayer".equals(audience)) continue;
            if (BatchPostedRollOps.rollOn(trigger.path("on").asText(""), roll) && requestsDamage(rule.path("steps"))) return true;
        }
        return false;
    }

    private static boolean requestsDamage(JsonNode steps) {
        if (!steps.isArray()) return false;
        for (JsonNode step : steps) {
            if ("requestDamage".equals(step.path("type").asText())) return true;
            for (JsonNode nested : SourceAutomation.nestedSteps(step)) if (requestsDamage(nested)) return true;
        }
        return false;
    }

    /** A damaging participant's damage slot from their posted damage roll (magic iff tagged {@code magicdamage}). */
    static ObjectNode damageSlot(JsonNode roll) {
        return MAPPER.createObjectNode().put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong())
                .put("total", roll.path("total").asInt()).put("type", tags(roll).contains("magicdamage") ? "magic" : "physical");
    }

    /** The participant of {@code actorId}, or null. */
    static ObjectNode participant(JsonNode team, String actorId) {
        for (JsonNode participant : team.path("participants"))
            if (actorId.equals(participant.path("actorId").asText())) return (ObjectNode) participant;
        return null;
    }

    static boolean anyRolled(JsonNode team) {
        for (JsonNode participant : team.path("participants")) if (participant.has("roll")) return true;
        return false;
    }

    static boolean allRolled(JsonNode team) {
        for (JsonNode participant : team.path("participants")) if (!participant.has("roll")) return false;
        return true;
    }

    /** Whether a participant's roll deals damage on a success. */
    static boolean damaging(JsonNode participant) {
        return participant.path("roll").path("damaging").asBoolean();
    }

    /**
     * A roll was picked, it did not fail, and a participant's roll deals damage: the damaging participants roll damage (or skip it)
     * before the team finishes.
     */
    static boolean needsDamage(JsonNode team) {
        if (!team.has("chosen") || team.path("success").isBoolean() && !team.path("success").asBoolean()) return false;
        for (JsonNode participant : team.path("participants")) if (damaging(participant)) return true;
        return false;
    }

    /** Every damaging participant linked a damage roll or skipped their damage. */
    static boolean damageReady(JsonNode team) {
        for (JsonNode participant : team.path("participants"))
            if (damaging(participant) && !participant.has("damage") && !participant.path("damageSkipped").asBoolean()) return false;
        return true;
    }

    /** Whether any participant linked a damage roll. */
    static boolean anyDamage(JsonNode team) {
        for (JsonNode participant : team.path("participants")) if (participant.has("damage")) return true;
        return false;
    }

    /** The summed damage of the damaging participants' linked damage rolls. */
    static int damageTotal(JsonNode team) {
        int total = 0;
        for (JsonNode participant : team.path("participants")) total += participant.path("damage").path("total").asInt();
        return total;
    }

    /** Whether the picked roll gives Hope (a Hope result or a critical). */
    static boolean givesHope(JsonNode team) {
        String outcome = team.path("outcome").asText("");
        return "hope".equals(outcome) || "crit".equals(outcome);
    }

    /**
     * Splits a way ID ({@code <source instance key>:<step path>}) into its source key and step path, or returns null for the
     * standard way or a malformed ID.
     */
    static String[] wayParts(String wayId) {
        int colon = wayId.lastIndexOf(':');
        if (colon <= 0 || !wayId.startsWith("/", colon + 1)) return null;
        return new String[]{wayId.substring(0, colon), wayId.substring(colon + 1)};
    }
}
