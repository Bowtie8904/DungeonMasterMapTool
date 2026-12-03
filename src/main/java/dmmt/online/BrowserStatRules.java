package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.online.automation.HostActor;
import dmmt.online.automation.Js;
import dmmt.online.automation.PassiveStatFold;
import dmmt.online.automation.SourceAutomation;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The browser's derived values on the host (task R2): a port of engine.ts {@code derivedStat}, {@code statTotal},
 * {@code sourceStats}' v1 part ({@code namedSources}, {@code modifierActive}, {@code modifierValue}, {@code evalValue}),
 * {@code traitTotal} and {@code unarmoredBase}, plus the v2 passive fold ({@link PassiveStatFold}) of the same session.
 *
 * <p>{@link CharacterSheetRules} computes every host total through this class: Evasion, Armor Score and the damage
 * thresholds (new in R2), and since R2's v1 fold fix also the trait, Spellcast, Proficiency and loadout totals, which used
 * the host's own divergent v1 rules before.
 *
 * <p>JavaScript coercions of malformed saved values (a string number, {@code null}) follow the browser where it computes a
 * number; where the browser would throw (a non-string truthy {@code value}) the host reads 0. A v1 modifier whose value
 * reads the total it is part of ({@code @armor_score} inside Armor Score) recurses without end in the browser; the host
 * fails it with {@link IllegalArgumentException} instead.
 */
final class BrowserStatRules {
    /** v2 operation stats folded into each v1 stat ({@code V2_STATS} in engine.ts). */
    private static final Map<String, List<String>> V2_STATS = Map.of("hpSlots", List.of("hp"), "stressSlots", List.of("stress"),
            "armorScore", List.of("armorScore", "armor"));
    private static final Pattern AT_VALUE = Pattern.compile("^([+-]?)@([A-Za-z0-9_-]+)$");
    private static final int MAX_DEPTH = 64;

    private final JsonNode sheet;
    private final double fear;
    private final Set<String> disabledActors;
    private final PassiveStatFold fold;
    private int depth;

    BrowserStatRules(JsonNode sheet, double fear, Set<String> disabledActors, PassiveStatFold fold) {
        this.sheet = sheet;
        this.fear = fear;
        this.disabledActors = Set.copyOf(disabledActors);
        this.fold = fold;
    }

    // ---- derived values (derivedStatValue) ----

    double evasion() {
        return number(sheet.get("evasion")) + statTotal("evasion");
    }

    double armorScore() {
        JsonNode armor = activeArmor();
        Unarmored unarmored = unarmoredBase();
        double base = armor != null ? number(armor.get("score")) : unarmored != null ? unarmored.score() : 0;
        return Math.max(0, base + statTotal("armorScore"));
    }

    double majorThreshold() {
        JsonNode armor = activeArmor();
        Unarmored unarmored = unarmoredBase();
        double base = armor != null ? (present(armor.get("major")) ? number(armor.get("major")) : number(armor.get("score")) + 4)
                : unarmored != null ? unarmored.major() : 0;
        return Math.max(0, base + level() + statTotal("thresholds") + statTotal("majorThreshold"));
    }

    double severeThreshold() {
        JsonNode armor = activeArmor();
        Unarmored unarmored = unarmoredBase();
        double base = armor != null ? (present(armor.get("severe")) ? number(armor.get("severe")) : number(armor.get("score")) * 2 + 7)
                : unarmored != null ? unarmored.severe() : 0;
        return Math.max(0, base + (armor != null || unarmored != null ? level() : level() * 2)
                + statTotal("thresholds") + statTotal("severeThreshold"));
    }

    double proficiency() {
        return Math.max(1, number(sheet.path("proficiency").get("on")) + statTotal("proficiency"));
    }

    double loadoutMax() {
        return Math.max(0, 5 + statTotal("loadoutMax"));
    }

    /** {@code traitTotal}: the first trait row of that name's {@code mod} (absent or null: 0) plus its modifiers. */
    double trait(String name) {
        double base = 0;
        for (JsonNode trait : sheet.path("traits"))
            if (name.equals(trait.path("name").asText(null))) {
                JsonNode mod = trait.get("mod");
                base = mod == null || mod.isNull() ? 0 : number(mod);
                break;
            }
        return base + statTotal("trait." + name, "traits");
    }

    // ---- statTotal / sourceStats ----

    /** {@code statTotal(c, ...stats)}: active v1 modifiers of the stats plus the v2 passive fold of the mapped stats. */
    double statTotal(String... stats) {
        if (++depth > MAX_DEPTH) {
            depth = 0;
            throw new IllegalArgumentException("A v1 modifier depends on its own total (" + String.join(", ", stats) + ")");
        }
        try {
            List<String> wanted = List.of(stats);
            double total = 0;
            for (JsonNode modifier : modifiers())
                if (Js.truthy(modifier.get("stat")) && wanted.contains(modifier.path("stat").asText()) && active(modifier))
                    total += value(modifier);
            List<String> v2 = new ArrayList<>();
            for (String stat : stats) v2.addAll(V2_STATS.getOrDefault(stat, List.of(stat)));
            return total + fold.total(v2);
        } finally {
            if (depth > 0) depth--;
        }
    }

    /**
     * The v1 modifiers of {@code namedSources}: armor, active weapons, active features (with trained companion options and
     * effect features of enabled actors), heritage, active cards (the borrowed card of an enabled actor included), items
     * with a quantity above 0, then each effect's own {@code modifiers}. A v2 source contributes no v1 modifiers; an
     * effect's {@code conditionalModifiers} do not count.
     */
    private List<JsonNode> modifiers() {
        List<JsonNode> out = new ArrayList<>();
        JsonNode armor = activeArmor();
        if (armor != null) automationModifiers(armor.get("automation"), out);
        for (JsonNode weapon : activeWeapons()) automationModifiers(weapon.get("automation"), out);
        for (JsonNode feature : activeFeatures()) automationModifiers(feature.get("automation"), out);
        for (JsonNode feature : sheet.path("heritage")) automationModifiers(feature.get("automation"), out);
        for (JsonNode card : activeCards()) automationModifiers(card.get("automation"), out);
        for (JsonNode item : sheet.path("inventory")) if (positive(item.get("qty"))) automationModifiers(item.get("automation"), out);
        for (JsonNode effect : sheet.path("effects")) for (JsonNode modifier : effect.path("modifiers")) out.add(modifier);
        return out;
    }

    private static void automationModifiers(JsonNode automation, List<JsonNode> out) {
        if (!Js.truthy(automation) || SourceAutomation.of(automation).isV2()) return;
        for (String field : List.of("modifiers", "conditionalModifiers"))
            for (JsonNode modifier : automation.path(field)) out.add(modifier);
    }

    // ---- modifierActive / modifierValue / evalValue ----

    private boolean active(JsonNode modifier) {
        JsonNode hopeMin = modifier.get("hopeMin");
        if (hopeMin != null && !(number(sheet.path("hope").get("on")) >= number(hopeMin))) return false;
        if (Js.truthy(modifier.get("requiresArmor")) && activeArmor() == null) return false;
        JsonNode domain = modifier.get("loadoutDomain");
        if (Js.truthy(domain)) {
            String wanted = domain.path("domain").asText("").toLowerCase(Locale.ROOT);
            int count = 0;
            for (JsonNode card : sheet.path("loadout"))
                if (card.path("domain").asText("").toLowerCase(Locale.ROOT).equals(wanted)) count++;
            if (!(count >= number(domain.get("min")))) return false;
        }
        if (Js.truthy(modifier.get("armorFull"))) {
            double slots = number(sheet.path("armorTrack").get("slots"));
            if (!(slots > 0 && number(sheet.path("armorTrack").get("on")) >= slots)) return false;
        }
        JsonNode effect = modifier.get("requiresEffect");
        if (Js.truthy(effect)) {
            boolean found = false;
            for (JsonNode candidate : sheet.path("effects")) found |= Js.deepEqual(candidate.path("name"), effect);
            if (!found) return false;
        }
        return true;
    }

    private double value(JsonNode modifier) {
        JsonNode divisorHp = modifier.get("markedHpDivisor");
        if (Js.truthy(divisorHp) && number(divisorHp) > 0) return Math.floor(number(sheet.path("hp").get("on")) / number(divisorHp));
        if (modifier.has("markedHpMultiplier")) return number(sheet.path("hp").get("on")) * number(modifier.get("markedHpMultiplier"));
        if (modifier.has("markedStressMultiplier"))
            return number(sheet.path("stress").get("on")) * number(modifier.get("markedStressMultiplier"));
        double value = Js.truthy(modifier.get("traitValue")) ? trait(modifier.get("traitValue").asText()) : evalValue(modifier.get("value"));
        JsonNode divisor = modifier.get("divisor");
        double scaled = value;
        if (Js.truthy(divisor)) {
            double quotient = value / number(divisor);
            scaled = "up".equals(modifier.path("round").asText(null)) ? Math.ceil(quotient) : Math.floor(quotient);
        }
        double max = present(modifier.get("max")) ? number(modifier.get("max")) : Double.POSITIVE_INFINITY;
        double min = present(modifier.get("min")) ? number(modifier.get("min")) : Double.NEGATIVE_INFINITY;
        return Math.min(max, Math.max(min, scaled));
    }

    /** {@code evalValue}: a number, a {@code [+-]@key} value or a numeric string; anything else is 0. */
    double evalValue(JsonNode value) {
        if (value == null || value.isMissingNode()) return 0;
        if (value.isNumber()) return value.doubleValue();
        if (!Js.truthy(value) || !value.isTextual()) return 0;
        Matcher match = AT_VALUE.matcher(Js.trim(value.textValue()));
        if (!match.matches()) {
            double number = jsNumber(value.textValue());
            return Double.isNaN(number) || number == 0 ? 0 : number;
        }
        double sign = "-".equals(match.group(1)) ? -1 : 1;
        String raw = match.group(2);
        String key = raw.toLowerCase(Locale.ROOT);
        double n;
        if (key.equals("tier")) n = HostActor.tierOf(level());
        else if (key.equals("fear")) n = fear;
        else if (key.equals("hope")) n = number(sheet.path("hope").get("on"));
        else if (key.startsWith("cards_")) {
            n = 0;
            for (String field : List.of("loadout", "vault"))
                for (JsonNode card : sheet.path(field))
                    if (card.path("domain").asText("").toLowerCase(Locale.ROOT).equals(key.substring(6))) n++;
        } else if (key.equals("level")) n = level();
        else if (key.equals("proficiency")) n = number(sheet.path("proficiency").get("on"));
        else if (key.equals("armor_available"))
            n = Math.max(0, number(sheet.path("armorTrack").get("slots")) - number(sheet.path("armorTrack").get("on")));
        else if (key.equals("armor_score")) n = armorScore();
        else if (key.equals("spellcast")) {
            JsonNode trait = spellcastTrait();
            n = trait == null || !present(trait.get("mod")) ? 0 : number(trait.get("mod"));
        } else if (key.equals("total_spellcast")) {
            JsonNode trait = spellcastTrait();
            n = trait == null ? 0 : trait(trait.path("name").asText());
        } else if (key.equals("total_proficiency")) n = proficiency();
        else if (key.startsWith("total_")) {
            JsonNode trait = traitByLowerName(key.substring(6));
            n = trait == null ? 0 : trait(trait.path("name").asText());
        } else {
            JsonNode trait = traitByLowerName(key);
            if (trait != null) n = number(trait.get("mod"));
            else {
                JsonNode resources = sheet.path("resources");
                JsonNode stored = resources.get(raw);
                if (!present(stored)) {
                    stored = null;
                    for (String id : resources.isObject() ? Js.keys(resources) : List.<String>of())
                        if (id.toLowerCase(Locale.ROOT).equals(key)) { stored = resources.get(id); break; }
                }
                n = present(stored) ? number(stored) : 0;
            }
        }
        return sign * n;
    }

    // ---- sheet walks (engine.ts, copycat.ts, companion.ts) ----

    private JsonNode activeArmor() {
        JsonNode armor = sheet.get("activeArmor");
        return Js.truthy(armor) ? armor : null;
    }

    /** {@code activeWeapons}: the first effect replacement weapon, else the active weapons. */
    private List<JsonNode> activeWeapons() {
        for (JsonNode effect : sheet.path("effects")) if (Js.truthy(effect.get("weapon"))) return List.of(effect.get("weapon"));
        List<JsonNode> out = new ArrayList<>();
        sheet.path("activeWeapons").forEach(out::add);
        return out;
    }

    /** {@code activeFeatures}: features, trained companion options, then the features of effects from enabled actors. */
    private List<JsonNode> activeFeatures() {
        List<JsonNode> out = new ArrayList<>();
        sheet.path("features").forEach(out::add);
        // Task J2: the companion rules of the first feature declaring them, v1 or v2.
        JsonNode rules = dmmt.online.automation.CompanionDeclarations.rules(sheet);
        JsonNode companion = sheet.get("companion");
        if (rules != null && Js.truthy(companion))
            for (JsonNode option : rules.path("options"))
                for (JsonNode training : companion.path("training"))
                    if (Js.deepEqual(training.path("id"), option.path("id"))) { out.add(option); break; }
        for (JsonNode effect : sheet.path("effects")) {
            JsonNode source = effect.get("sourceActorId");
            if (Js.truthy(source) && disabledActors.contains(source.asText())) continue;
            out.addAll(PassiveStatFold.flatMapped(effect.get("features")));
        }
        return out;
    }

    /** {@code activeCards}: the loadout, with Copycat's borrowed card after it while its source actor is enabled. */
    private List<JsonNode> activeCards() {
        List<JsonNode> out = new ArrayList<>();
        for (JsonNode card : sheet.path("loadout")) {
            out.add(card);
            JsonNode borrowed = card.get("borrowedCard");
            if ("Copycat".equals(card.path("name").asText(null)) && Js.truthy(borrowed)
                    && !disabledActors.contains(borrowed.path("sourceActorId").asText("")))
                out.add(borrowed.path("card"));
        }
        return out;
    }

    private record Unarmored(double score, double major, double severe) { }

    /**
     * A loadout card's unarmored base: v1 {@code unarmoredBase}, or (task L2c) a v2 card's {@code unarmoredBase} declaration (a step
     * of an unconditional passive rule, as engine.ts {@code cardUnarmoredBase}).
     */
    private static JsonNode cardUnarmoredBase(JsonNode automation) {
        if (!automation.has("rules")) return automation.get("unarmoredBase");
        for (JsonNode rule : automation.path("rules")) {
            if (!"passive".equals(rule.path("trigger").path("type").asText()) || rule.has("condition")) continue;
            for (JsonNode step : rule.path("steps")) if ("unarmoredBase".equals(step.path("type").asText())) return step;
        }
        return null;
    }

    /** {@code unarmoredBase}: without armor, the first active card's {@code unarmoredBase} for the character's tier. */
    private Unarmored unarmoredBase() {
        if (activeArmor() != null) return null;
        for (JsonNode card : activeCards()) {
            JsonNode base = cardUnarmoredBase(card.path("automation"));
            if (!Js.truthy(base)) continue;
            JsonNode thresholds = base.path("thresholdsByTier").get(Js.number(HostActor.tierOf(level())));
            if (!Js.truthy(thresholds)) return null;
            return new Unarmored(number(base.get("score")) + trait(base.path("trait").asText()),
                    number(thresholds.get(0)), number(thresholds.get(1)));
        }
        return null;
    }

    private JsonNode spellcastTrait() {
        for (JsonNode trait : sheet.path("traits")) if (Js.truthy(trait.get("spellcast"))) return trait;
        return null;
    }

    private JsonNode traitByLowerName(String key) {
        for (JsonNode trait : sheet.path("traits"))
            if (trait.path("name").asText("").toLowerCase(Locale.ROOT).equals(key)) return trait;
        return null;
    }

    private double level() {
        return number(sheet.get("level"));
    }

    // ---- JavaScript coercions ----

    /** {@code x !== undefined && x !== null}: the {@code ??} test. */
    private static boolean present(JsonNode value) {
        return value != null && !value.isMissingNode() && !value.isNull();
    }

    /** {@code x > 0} with JavaScript's coercion (a numeric string counts by its number). */
    static boolean positive(JsonNode value) {
        return number(value) > 0;
    }

    /** JavaScript {@code Number(x)} of a saved value ({@link Js#toNumber(JsonNode)}). */
    static double number(JsonNode value) {
        return Js.toNumber(value);
    }

    private static double jsNumber(String text) {
        return Js.toNumber(text);
    }
}
