package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.online.automation.EvaluationException;
import dmmt.online.automation.HostActor;
import dmmt.online.automation.PassiveStatFold;
import dmmt.online.automation.SourceAutomation;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Keeps testing-only privileges out of ordinary browser sheet saves, and computes the host's derived stat totals.
 *
 * <p>Totals add three parts: the sheet's base value, v1 {@code modifiers} (host rules, unchanged since before v2) and
 * the v2 passive {@code modify}/{@code grant} operations of the active v2 sources, folded by {@link PassiveStatFold}
 * at parity with the browser (task P3). Both read each source's stored automation through {@link SourceAutomation}
 * (task P4): v1 modifiers only from v1 sources, v2 rules only from validated v2 sources. A v2 source whose
 * operations cannot be evaluated contributes nothing to the total another v2 modifier reads (as in the browser), but
 * a host total requested by the server fails visibly with the source's problem instead of returning a value that
 * silently leaves it out.
 */
final class CharacterSheetRules {
    private CharacterSheetRules() {
    }

    /** The session's disabled actor IDs: the set the browser passes to {@code setDisabledCopycatSources}. */
    static Set<String> disabledActors(Campaign campaign) {
        Set<String> out = new LinkedHashSet<>();
        for (Campaign.Actor actor : campaign.getActors()) if (actor.isDisabled()) out.add(actor.getId());
        return out;
    }

    /**
     * What a workflow may write to the shared pool {@code key} of {@code sheet} (task N2): see
     * {@link PassiveStatFold#poolWrite}. Expressions read the host's derived totals, as the stat fold does.
     *
     * @throws IllegalArgumentException when no runnable v2 source of the sheet declares or write-binds the key
     */
    static PassiveStatFold.PoolWrite poolWrite(JsonNode sheet, int fear, Set<String> disabledActors, String key, String runningSource) {
        return new Totals(sheet, fear, disabledActors).fold.poolWrite(key, runningSource);
    }

    /**
     * The stat fold of {@code sheet} as it is now, for the effect lifecycle (task G3a, {@link PassiveStatFold#lifecycleCondition}):
     * its conditions read the host's derived totals, as the stat fold does.
     */
    static PassiveStatFold lifecycleFold(JsonNode sheet, int fear, Set<String> disabledActors) {
        return new Totals(sheet, fear, disabledActors).fold;
    }

    /** {@link PassiveStatFold#stateWrite}: a workflow's {@code setState} of its own source's declared v2 state (task N2). */
    static void stateWrite(JsonNode sheet, int fear, Set<String> disabledActors, String sourceKey, String runningSource,
                           String state, boolean clear, JsonNode value) {
        new Totals(sheet, fear, disabledActors).fold.stateWrite(sourceKey, runningSource, state, clear, value);
    }

    static String problem(JsonNode sheet, JsonNode previous, boolean testing, Campaign campaign) {
        return problem(sheet, previous, testing, campaign.getFear(), disabledActors(campaign));
    }

    static String problem(JsonNode sheet, JsonNode previous, boolean testing, int fear, Set<String> disabledActors) {
        if (previous.path("resurrectionVaulted").asBoolean()) {
            if (!sheet.path("resurrectionVaulted").asBoolean()) return "Resurrection is permanently vaulted.";
            for (JsonNode card : sheet.path("loadout"))
                if ("Resurrection".equals(card.path("name").asText())) return "Resurrection is permanently vaulted.";
        }
        JsonNode marker = sheet.get("testingCharacter");
        if ((marker != null && !marker.isBoolean())
                || sheet.path("testingCharacter").asBoolean(false) != testing
                || (!testing && sheet.hasNonNull("testingBuild"))) {
            return "Only the DM can create a testing character. Reload this actor's sheet.";
        }
        if (testing) return null;
        if (!previous.path("className").asText("").isBlank()) {
            for (String field : List.of("className", "subclass", "ancestry", "community")) {
                if (!sheet.path(field).equals(previous.path(field))) {
                    return "Free class and heritage changes require a DM-marked testing character.";
                }
            }
        }
        int multiclasses = 0;
        for (JsonNode level : sheet.path("levelUps")) {
            for (JsonNode advancement : level.path("advancements")) {
                if ("multiclass".equals(advancement.path("type").asText())) {
                    if (++multiclasses > 1 || level.path("level").asInt() < 5) {
                        return "Unrestricted multiclassing requires a DM-marked testing character.";
                    }
                }
            }
        }
        Totals totals = new Totals(sheet, fear, disabledActors);
        double capacity = legacyCapacity(sheet, fear) + totals.fold.total(List.of("loadoutMax"));
        if (sheet.path("loadout").size() <= Math.max(0, capacity)) return null;
        String message = "The loadout exceeds this character's capacity. Only testing characters have unlimited active cards.";
        List<PassiveStatFold.Contribution> problems = totals.fold.problems(List.of("loadoutMax"));
        return problems.isEmpty() ? message : message + " Some capacity bonuses could not be evaluated: " + describe(problems);
    }

    /** The loadout capacity the save check enforces: {@code max(0, 5 + bonuses)}, as {@code derivedStat(c, 'loadoutMax')}. */
    static double loadoutCapacity(JsonNode sheet, int fear, Set<String> disabledActors) {
        Totals totals = new Totals(sheet, fear, disabledActors);
        double capacity = legacyCapacity(sheet, fear) + totals.fold.total(List.of("loadoutMax"));
        totals.require("loadout capacity", List.of("loadoutMax"));
        return Math.max(0, capacity);
    }

    /** 5 plus the v1 {@code loadoutMax} modifiers, read as the save check always has. */
    private static double legacyCapacity(JsonNode sheet, int fear) {
        double capacity = 5;
        List<JsonNode> sources = new ArrayList<>();
        sources.add(sheet.path("activeArmor").path("automation"));
        for (String field : List.of("activeWeapons", "features", "heritage", "loadout", "inventory")) {
            for (JsonNode entry : sheet.path(field)) {
                if (!"inventory".equals(field) || entry.path("qty").asInt() > 0) sources.add(entry.path("automation"));
            }
        }
        for (JsonNode effect : sheet.path("effects")) sources.add(effect);
        sources.addAll(CopycatCards.borrowedAutomation(sheet));
        for (JsonNode source : sources) {
            SourceAutomation automation = SourceAutomation.of(source);
            if (!automation.isV1()) continue; // v2 blocks are folded by PassiveStatFold; NONE has no modifiers
            for (JsonNode modifier : automation.v1().path("modifiers")) {
                if ("loadoutMax".equals(modifier.path("stat").asText())) {
                    capacity += value(modifier.path("value"), sheet, fear);
                }
            }
        }
        return capacity;
    }

    static int spellcastTotal(JsonNode sheet, Campaign campaign) {
        return spellcastTotal(sheet, campaign.getFear(), disabledActors(campaign));
    }

    static int spellcastTotal(JsonNode sheet, int fear, Set<String> disabledActors) {
        String name = spellcastName(sheet);
        if (name == null) return 0;
        Totals totals = new Totals(sheet, fear, disabledActors);
        int total = totals.traitInt(name);
        totals.require("Spellcast trait total", traitStats(name));
        return total;
    }

    static int proficiencyTotal(JsonNode sheet, Campaign campaign) {
        return proficiencyTotal(sheet, campaign.getFear(), disabledActors(campaign));
    }

    static int proficiencyTotal(JsonNode sheet, int fear, Set<String> disabledActors) {
        Totals totals = new Totals(sheet, fear, disabledActors);
        int total = Math.max(0, totals.proficiencyInt());
        totals.require("Proficiency", List.of("proficiency"));
        return total;
    }

    static int traitTotal(JsonNode sheet, String name, Campaign campaign) {
        return traitTotal(sheet, name, campaign.getFear(), disabledActors(campaign));
    }

    static int traitTotal(JsonNode sheet, String name, int fear, Set<String> disabledActors) {
        Totals totals = new Totals(sheet, fear, disabledActors);
        int total = totals.traitInt(name);
        totals.require(name + " total", traitStats(name));
        return total;
    }

    /**
     * The host totals with v2 sources that cannot be evaluated contributing nothing, as the browser shows them (its
     * problem rows are {@link #statProblems}). Server code uses the checked accessors above, which fail instead.
     */
    record HostTotals(java.util.Map<String, Integer> traits, int spellcast, int proficiency, double loadoutCapacity) { }

    static HostTotals hostTotals(JsonNode sheet, int fear, Set<String> disabledActors) {
        java.util.Map<String, Integer> traits = new java.util.LinkedHashMap<>();
        for (String trait : HostActor.TRAITS) traits.put(trait, new Totals(sheet, fear, disabledActors).traitInt(trait));
        String spellcast = spellcastName(sheet);
        Totals totals = new Totals(sheet, fear, disabledActors);
        return new HostTotals(traits, spellcast == null ? 0 : new Totals(sheet, fear, disabledActors).traitInt(spellcast),
                Math.max(0, new Totals(sheet, fear, disabledActors).proficiencyInt()),
                Math.max(0, legacyCapacity(sheet, fear) + totals.fold.total(List.of("loadoutMax"))));
    }

    /** v2 sources that could not be evaluated for these stats (v2 stat names), as the browser's {@code statProblems}. */
    static List<PassiveStatFold.Contribution> statProblems(JsonNode sheet, int fear, Set<String> disabledActors, List<String> stats) {
        return new Totals(sheet, fear, disabledActors).fold.problems(stats);
    }

    /**
     * The v2 passive contribution to these stats (v2 stat names) on the host fold, for stats the host has no total of (Evasion);
     * task F4's generated-weapon gate is tested through it.
     */
    static double v2StatContribution(JsonNode sheet, int fear, Set<String> disabledActors, List<String> stats) {
        return new Totals(sheet, fear, disabledActors).fold.total(stats);
    }

    /**
     * The browser's derived values of the sheet (Evasion, Armor Score, thresholds; task R2), computed with the browser's v1
     * rules and this session's v2 fold. These are the values {@code actor.stats} reads for them in v2 expressions.
     */
    static BrowserStatRules browserRules(JsonNode sheet, int fear, Set<String> disabledActors) {
        return new Totals(sheet, fear, disabledActors).browserRules();
    }

    private static List<String> traitStats(String name) {
        return List.of("trait." + name, "traits");
    }

    private static String spellcastName(JsonNode sheet) {
        for (JsonNode trait : sheet.path("traits"))
            if (trait.path("spellcast").asBoolean()) return trait.path("name").asText();
        return null;
    }

    private static String describe(List<PassiveStatFold.Contribution> problems) {
        List<String> parts = new ArrayList<>();
        for (PassiveStatFold.Contribution problem : problems) parts.add(problem.label() + ": " + problem.problem());
        return String.join("; ", parts);
    }

    /**
     * One derived-value computation over an unchanged sheet: the v1 host totals plus one {@link PassiveStatFold}
     * session, which reads {@code actor.stats} back through this object lazily (cycles are detected by the fold).
     */
    private static final class Totals implements HostActor.Stats {
        final JsonNode sheet;
        final int fear;
        final Set<String> disabledActors;
        final PassiveStatFold fold;

        Totals(JsonNode sheet, int fear, Set<String> disabledActors) {
            this.sheet = sheet;
            this.fear = fear;
            this.disabledActors = disabledActors;
            this.fold = new PassiveStatFold(sheet, fear, disabledActors, this);
        }

        /** Throws when a v2 source of these stats could not be evaluated, so the host never uses a partial total. */
        void require(String what, List<String> stats) {
            List<PassiveStatFold.Contribution> problems = fold.problems(stats);
            if (!problems.isEmpty())
                throw new IllegalArgumentException(what + " cannot be computed on the host: " + describe(problems));
        }

        /** The host's trait total: 0 without a trait row of that name, else the truncated sum. */
        int traitInt(String name) {
            for (JsonNode trait : sheet.path("traits"))
                if (name.equals(trait.path("name").asText()))
                    return (int) (trait.path("mod").asDouble() + legacy("trait." + name) + fold.total(traitStats(name)));
            return 0;
        }

        int proficiencyInt() {
            return (int) (sheet.path("proficiency").path("on").asDouble() + legacy("proficiency") + fold.total(List.of("proficiency")));
        }

        // ---- actor.stats for v2 expressions (browser derived values) ----

        @Override public double proficiency() {
            return Math.max(1, sheet.path("proficiency").path("on").asDouble() + legacy("proficiency") + fold.total(List.of("proficiency")));
        }

        @Override public double spellcast() {
            String name = spellcastName(sheet);
            return name == null || name.isEmpty() ? 0 : trait(name);
        }

        @Override public double trait(String name) {
            double base = 0;
            for (JsonNode trait : sheet.path("traits"))
                if (name.equals(trait.path("name").asText())) { base = trait.path("mod").asDouble(); break; }
            return base + legacy("trait." + name) + fold.total(traitStats(name));
        }

        // Task R2: Evasion, Armor Score and the thresholds are computed on the host as the browser computes them
        // (BrowserStatRules), so a v2 modifier that reads them works on the host. A v1 modifier that reads its own total fails
        // with IllegalArgumentException; it surfaces as an evaluation problem of the v2 source that read the stat.
        @Override public double evasion() { return browser(rules -> rules.evasion()); }
        @Override public double armorScore() { return browser(rules -> rules.armorScore()); }
        @Override public double majorThreshold() { return browser(rules -> rules.majorThreshold()); }
        @Override public double severeThreshold() { return browser(rules -> rules.severeThreshold()); }

        private BrowserStatRules browserRules;

        BrowserStatRules browserRules() {
            if (browserRules == null) browserRules = new BrowserStatRules(sheet, fear, disabledActors, fold);
            return browserRules;
        }

        private double browser(java.util.function.ToDoubleFunction<BrowserStatRules> stat) {
            try {
                return stat.applyAsDouble(browserRules());
            } catch (IllegalArgumentException error) {
                throw new EvaluationException("value", error.getMessage());
            }
        }

        /** Sum of the v1 modifiers of a stat, read exactly as before v2 (v2 blocks have no v1 modifiers). */
        private double legacy(String stat) {
            List<JsonNode> sources = new ArrayList<>();
            sources.add(sheet.path("activeArmor").path("automation"));
            JsonNode replacementWeapon = null;
            for (JsonNode effect : sheet.path("effects"))
                if (effect.path("weapon").isObject()) { replacementWeapon = effect.path("weapon"); break; }
            if (replacementWeapon != null) sources.add(replacementWeapon.path("automation"));
            else for (JsonNode weapon : sheet.path("activeWeapons")) sources.add(weapon.path("automation"));
            for (String field : List.of("features", "heritage", "loadout", "inventory")) {
                for (JsonNode entry : sheet.path(field))
                    if (!"inventory".equals(field) || entry.path("qty").asInt() > 0) sources.add(entry.path("automation"));
            }
            for (JsonNode effect : sheet.path("effects")) {
                sources.add(effect);
                for (JsonNode feature : effect.path("features")) sources.add(feature.path("automation"));
            }
            double total = 0;
            sources.addAll(CopycatCards.borrowedAutomation(sheet));
            List<JsonNode> modifiers = new ArrayList<>();
            for (JsonNode source : sources) {
                SourceAutomation automation = SourceAutomation.of(source);
                if (!automation.isV1()) continue;
                for (JsonNode modifier : automation.v1().path("modifiers")) modifiers.add(modifier);
                for (JsonNode modifier : automation.v1().path("conditionalModifiers")) modifiers.add(modifier);
            }
            for (JsonNode modifier : modifiers) {
                if (!stat.equals(modifier.path("stat").asText())
                        && !(stat.startsWith("trait.") && "traits".equals(modifier.path("stat").asText()))) continue;
                if (modifier.has("requiresEffect") && !hasEffect(modifier.path("requiresEffect").asText())) continue;
                JsonNode required = modifier.path("loadoutDomain");
                if (required.isObject()) {
                    int count = 0;
                    for (JsonNode card : sheet.path("loadout"))
                        if (card.path("domain").asText().equalsIgnoreCase(required.path("domain").asText())) count++;
                    if (count < required.path("min").asInt()) continue;
                }
                double amount = modifier.has("traitValue") ? traitInt(modifier.path("traitValue").asText())
                        : value(modifier.path("value"), sheet, fear);
                if (modifier.path("divisor").asDouble() > 0) {
                    amount /= modifier.path("divisor").asDouble();
                    amount = "up".equals(modifier.path("round").asText()) ? Math.ceil(amount) : Math.floor(amount);
                }
                total += amount;
            }
            return total;
        }

        /** {@code DruidEffects.hasEffect}, which takes an ObjectNode. */
        private boolean hasEffect(String name) {
            for (JsonNode effect : sheet.path("effects"))
                if (name.equals(effect.path("name").asText())) return true;
            return false;
        }
    }

    private static double value(JsonNode value, JsonNode sheet, int fear) {
        if (value.isNumber()) return value.asDouble();
        String expression = value.asText("").trim().toLowerCase(Locale.ROOT);
        int sign = expression.startsWith("-") ? -1 : 1;
        String key = expression.replaceFirst("^[+-]?@", "");
        if (!expression.matches("[+-]?@\\w+")) {
            try {
                double numeric = Double.parseDouble(expression);
                return Double.isFinite(numeric) ? numeric : 0;
            } catch (NumberFormatException ignored) {
                return 0; // Same unsupported-value semantics as the browser's evalValue.
            }
        }
        int level = sheet.path("level").asInt();
        double amount = switch (key) {
            case "level" -> level;
            case "tier" -> level <= 1 ? 1 : level <= 4 ? 2 : level <= 7 ? 3 : 4;
            case "proficiency" -> sheet.path("proficiency").path("on").asInt();
            case "fear" -> fear;
            default -> 0;
        };
        for (JsonNode trait : sheet.path("traits")) {
            if (key.equals(trait.path("name").asText("").toLowerCase(Locale.ROOT))
                    || ("spellcast".equals(key) && trait.path("spellcast").asBoolean())) {
                amount = trait.path("mod").asDouble();
                break;
            }
        }
        if (key.startsWith("cards_")) {
            for (String field : List.of("loadout", "vault")) {
                for (JsonNode card : sheet.path(field)) {
                    if (key.substring(6).equals(card.path("domain").asText("").toLowerCase(Locale.ROOT))) amount++;
                }
            }
        }
        return sign * amount;
    }
}
