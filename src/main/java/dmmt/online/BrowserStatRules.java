package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.online.automation.HostActor;
import dmmt.online.automation.Js;
import dmmt.online.automation.PassiveStatFold;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The browser's derived values on the host (task R2): a port of engine.ts {@code derivedStat}, {@code traitTotal} and
 * {@code unarmoredBase}, with every modifier from the v2 passive fold ({@link PassiveStatFold}) of the same session (task M3:
 * v1 {@code modifiers} are no longer read).
 *
 * <p>{@link CharacterSheetRules} computes every host total through this class: Evasion, Armor Score, the damage thresholds,
 * the trait, Spellcast, Proficiency and loadout totals.
 *
 * <p>JavaScript coercions of malformed saved values (a string number, {@code null}) follow the browser where it computes a
 * number.
 */
final class BrowserStatRules {
    /** v2 operation stats folded into each v1 stat ({@code V2_STATS} in engine.ts). */
    private static final Map<String, List<String>> V2_STATS = Map.of("hpSlots", List.of("hp"), "stressSlots", List.of("stress"),
            "armorScore", List.of("armorScore", "armor"));

    private final JsonNode sheet;
    private final Set<String> disabledActors;
    private final PassiveStatFold fold;

    BrowserStatRules(JsonNode sheet, double fear, Set<String> disabledActors, PassiveStatFold fold) {
        this.sheet = sheet;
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

    // ---- statTotal ----

    /**
     * {@code statTotal(c, ...stats)}: the v2 passive fold of the mapped stats. Task M3: v1 {@code modifiers} are no longer read; a
     * source still in v1 form is a problem of the fold ({@link PassiveStatFold#problems}), so a host total that needs it fails
     * visibly.
     */
    double statTotal(String... stats) {
        List<String> v2 = new ArrayList<>();
        for (String stat : stats) v2.addAll(V2_STATS.getOrDefault(stat, List.of(stat)));
        return fold.total(v2);
    }

    // ---- sheet walks (engine.ts, copycat.ts, companion.ts) ----

    private JsonNode activeArmor() {
        JsonNode armor = sheet.get("activeArmor");
        return Js.truthy(armor) ? armor : null;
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
     * A loadout card's unarmored base (task L2c): a v2 card's {@code unarmoredBase} declaration (a step of an unconditional passive
     * rule, as engine.ts {@code cardUnarmoredBase}). Task M3: a v1 card's {@code unarmoredBase} is no longer read.
     */
    private static JsonNode cardUnarmoredBase(JsonNode automation) {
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

    private double level() {
        return number(sheet.get("level"));
    }

    // ---- JavaScript coercions ----

    /** {@code x !== undefined && x !== null}: the {@code ??} test. */
    private static boolean present(JsonNode value) {
        return value != null && !value.isMissingNode() && !value.isNull();
    }

    /** JavaScript {@code Number(x)} of a saved value ({@link Js#toNumber(JsonNode)}). */
    static double number(JsonNode value) {
        return Js.toNumber(value);
    }
}
