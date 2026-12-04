package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SourceAutomation;
import dmmt.online.text.TextCatalog;
import dmmt.online.text.TextTemplates;
import dmmt.service.JsonMappers;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

final class DeathMoves {
    private static final ObjectMapper MAPPER = JsonMappers.MAPPER;
    private DeathMoves() {}

    /**
     * A death-move source: its v1 {@code automation} (or a v2 declaration in v1's shape: {@code {deathMove: {kind, moves,
     * bonus}}}) and, for a v2 declaration whose use the host spends, the source's saved counter ({@code counter}).
     */
    record Source(String key, String name, JsonNode automation, JsonNode entry, Counter counter) {
        Source(String key, String name, JsonNode automation, JsonNode entry) {
            this(key, name, automation, entry, null);
        }
        String kind() { return automation.path("deathMove").path("kind").asText(); }
        boolean applies(String move) {
            for (JsonNode value : automation.path("deathMove").path("moves"))
                if (move.equals(value.asText())) return true;
            return false;
        }

        /**
         * The declaration's text {@code field} ({@code texts}, required by kind: AutomationValidator.DEATH_MOVE_TEXTS),
         * formatted with {@code vars}. Validation guarantees it, so a source without it is a programming error, never a default.
         */
        String text(String field, Map<String, ?> vars) {
            return deathMoveText(automation.path("deathMove"), field, vars);
        }

        String text(String field) {
            return text(field, Map.of());
        }
    }

    /** A death-move declaration's ({@code deathMove {kind, texts}}) required text {@code field}, formatted. */
    static String deathMoveText(JsonNode declaration, String field, Map<String, ?> vars) {
        JsonNode value = declaration.path("texts").path(field);
        if (!value.isTextual() || value.asText().isBlank())
            throw new IllegalStateException("A " + declaration.path("kind").asText("deathMove") + " death move has no texts." + field);
        return TextTemplates.format(value.asText(), vars);
    }

    /**
     * The counter a v2 death-move declaration names, kept in the source's record of the sheet's {@code automationState}
     * ({@code instance} is the source instance key, {@code sourceKind}/{@code sourceName} its record's identity).
     */
    record Counter(String instance, String sourceKind, String sourceName, String id, int max, String per) { }

    /**
     * The death-move source of a row, read from its automation copy: a v2 source's death-move declaration ({@code deathMove {kind, moves?, bonus?, counter?}} in an unconditional passive rule), or null. A v2 copy
     * the host cannot validate is left out (death is never blocked by one source): its problem is added to {@code problems}, which
     * the death-move options show. {@code instance} and {@code sourceKind} identify the source's saved automation state for its
     * counter; a row without an instance ID (a sheet saved before it had one) keeps its use in v1's {@code usage}.
     */
    static Source source(String key, String name, JsonNode copy, JsonNode entry, String category, String instance, String sourceKind,
                         List<String> problems) {
        SourceAutomation automation = SourceAutomation.of(copy);
        // A v1 copy is not read; like an invalid v2 copy it is left out with its problem (death is never blocked).
        if (automation.isLegacy() && automation.raw().has("deathMove")) {
            problems.add(name + " is left out of the death moves: " + SourceAutomation.legacyProblem(name));
            return null;
        }
        if (!automation.isV2() || !declaresDeathMove(automation.raw())) return null;
        SourceAutomation.V2 v2;
        try {
            v2 = automation.v2(category, name);
        } catch (IllegalArgumentException e) {
            problems.add(name + " is left out of the death moves: " + e.getMessage());
            return null;
        }
        for (SourceAutomation.Rule rule : v2.rules("passive")) {
            if (rule.condition() != null) continue;
            for (JsonNode step : rule.steps()) {
                if (!"deathMove".equals(step.path("type").asText()) || !step.has("kind")) continue;
                ObjectNode shaped = MAPPER.createObjectNode();
                ObjectNode deathMove = shaped.putObject("deathMove").put("kind", step.path("kind").asText());
                if (step.has("moves")) deathMove.set("moves", step.get("moves").deepCopy());
                if (step.has("bonus")) deathMove.put("bonus", step.path("bonus").asInt());
                // The declaration's texts (validated above, required by kind).
                if (step.has("texts")) deathMove.set("texts", step.get("texts").deepCopy());
                Counter counter = null;
                if (step.has("counter")) {
                    String id = step.path("counter").asText();
                    for (SourceAutomation.Declaration declaration : v2.declarations().counters())
                        if (declaration.id().equals(id)) {
                            JsonNode declared = declaration.step().node();
                            counter = new Counter(instance == null ? "" : instance, sourceKind, name, id,
                                    declared.path("max").asInt(), declared.path("per").asText());
                        }
                    if (counter == null) {
                        problems.add(name + " is left out of the death moves: its use counter \"" + id + "\" is not declared.");
                        return null;
                    }
                }
                return new Source(key, name, shaped, entry, counter);
            }
        }
        return null;
    }

    /** Whether a v2 automation has a death-move declaration (a top-level {@code deathMove} with a kind in a passive rule). */
    private static boolean declaresDeathMove(JsonNode automation) {
        for (JsonNode rule : automation.path("rules")) {
            if (!"passive".equals(rule.path("trigger").path("type").asText())) continue;
            for (JsonNode step : rule.path("steps"))
                if ("deathMove".equals(step.path("type").asText()) && step.has("kind")) return true;
        }
        return false;
    }

    /**
     * The uses a v2 death-move source has spent: its saved counter, or, while the source has no v2 record yet (a sheet saved
     * while the source was v1: no record or v1's legacy mirror), v1's {@code usage} entry of the source, which the browser seeds the
     * record's {@code source} counter from on its next sync ({@code seededRecord}).
     */
    private static int used(JsonNode sheet, Source source) {
        Counter counter = source.counter();
        if (counter.instance().isEmpty()) return sheet.path("usage").path(source.key()).path("used").asInt(0);
        JsonNode record = sheet.path("automationState").path("sources").path(counter.instance());
        if (record.isObject() && !record.path("legacy").asBoolean(false))
            return record.path("counters").path(counter.id()).path("used").asInt(0);
        return "source".equals(counter.id()) ? sheet.path("usage").path(source.key()).path("used").asInt(0) : 0;
    }

    /**
     * Spends one use of a v2 death-move source in its saved automation state, as a batch {@code use} operation does. A source
     * without a v2 record yet gets one seeded as the browser seeds it (v1's usage, plus this use).
     */
    private static void spend(ObjectNode sheet, Source source) {
        Counter counter = source.counter();
        int used = used(sheet, source);
        if (counter.instance().isEmpty()) {
            // A row without an instance ID keeps its use where v1 kept it; the browser seeds the v2 record from it once it assigns one.
            sheet.withObject("/usage").putObject(source.key()).put("used", used + 1).put("per", counter.per());
            return;
        }
        JsonNode state = sheet.path("automationState");
        if (state.isObject() && state.path("version").asInt(-1) != 1)
            throw new IllegalArgumentException("The character has no supported automation state. Save the sheet and try again.");
        ObjectNode automationState = state instanceof ObjectNode existing ? existing : sheet.putObject("automationState").put("version", 1);
        ObjectNode sources = automationState.path("sources") instanceof ObjectNode existing ? existing : automationState.putObject("sources");
        ObjectNode record;
        if (sources.path(counter.instance()) instanceof ObjectNode existing && !existing.path("legacy").asBoolean(false)) {
            record = existing;
        } else {
            if (!sources.has(counter.instance()) && sources.size() >= 5000)
                throw new IllegalArgumentException("The character has reached the 5000-source automation-state limit.");
            record = sources.putObject(counter.instance());
            record.putObject("source").put("kind", counter.sourceKind()).put("name", counter.sourceName());
        }
        ObjectNode counters = record.path("counters") instanceof ObjectNode existing ? existing : record.putObject("counters");
        counters.putObject(counter.id()).put("used", used + 1).put("per", counter.per());
    }

    /**
     * Whether a held effect is a Life Ward: v1's {@code lifeWard} flag, or a v2 instance whose automation declares
     * {@code deathMove {kind: "lifeWard"}} in an unconditional passive rule (validated when the batch applied it).
     */
    static boolean isLifeWard(JsonNode effect) {
        return effect.path("lifeWard").asBoolean() || lifeWardDeclaration(effect.path("automation")) != null;
    }

    /** The {@code deathMove {kind: "lifeWard"}} declaration of an automation's unconditional passive rules, or null. */
    static JsonNode lifeWardDeclaration(JsonNode automation) {
        for (JsonNode rule : automation.path("rules")) {
            if (!"passive".equals(rule.path("trigger").path("type").asText()) || rule.has("condition")) continue;
            for (JsonNode step : rule.path("steps"))
                if ("deathMove".equals(step.path("type").asText()) && "lifeWard".equals(step.path("kind").asText())) return step;
        }
        return null;
    }

    /**
     * The Life Ward declaration with its texts anywhere in a source's automation (the ward effect its action applies),
     * or null: where a ward given before its texts were data finds them (its card's catalog copy).
     */
    static JsonNode lifeWardTexts(JsonNode node) {
        if (node == null) return null;
        if (node.isObject() && "deathMove".equals(node.path("type").asText()) && "lifeWard".equals(node.path("kind").asText())
                && node.path("texts").isObject()) return node;
        for (JsonNode child : node) {
            JsonNode found = lifeWardTexts(child);
            if (found != null) return found;
        }
        return null;
    }

    /** The texts of the first death-move declaration of {@code kind} anywhere in {@code node}, or null. */
    static JsonNode declarationTexts(JsonNode node, String kind) {
        if (node == null) return null;
        if (node.isObject() && "deathMove".equals(node.path("type").asText()) && kind.equals(node.path("kind").asText())
                && node.path("texts").isObject()) return node.get("texts");
        for (JsonNode child : node) {
            JsonNode found = declarationTexts(child, kind);
            if (found != null) return found;
        }
        return null;
    }

    record Result(String title, String consequence, DiceRoller.Result dice,
                  List<DiceRoller.Contribution> contributions, ObjectNode deathResult) {
        Result(String title, String consequence, DiceRoller.Result dice) {
            this(title, consequence, dice, List.of(), null);
        }
    }

    static Result take(ObjectNode sheet, String move, Random random) {
        return take(sheet, MAPPER.createObjectNode().put("move", move), List.of(), random);
    }

    static ObjectNode options(ObjectNode sheet, List<Source> sources) {
        ObjectNode result = MAPPER.createObjectNode();
        ArrayNode options = result.putArray("options");
        for (String move : List.of("blaze", "avoid", "risk"))
            options.addObject().put("move", move).put("label", title(move));
        for (Source source : sources) {
            if (!SOURCE_MOVES.contains(source.kind())) continue;
            // The option's title and dialog description are the declaration's texts (additive field description).
            ObjectNode option = options.addObject().put("move", source.kind()).put("label", source.text("title")).put("key", source.key())
                    .put("description", source.text("description"));
            String reason = blocker(sheet, source);
            if (reason != null) option.put("disabled", reason);
        }
        ArrayNode bonuses = result.putArray("bonuses");
        Set<String> added = new HashSet<>();
        for (Source source : sources) {
            if (!List.of("hopeBonus", "hopeSpend", "mask").contains(source.kind()) || !added.add(source.key())) continue;
            ObjectNode bonus = bonuses.addObject().put("key", source.key()).put("label", source.name()).put("kind", source.kind());
            bonus.set("moves", source.automation().path("deathMove").path("moves"));
            bonus.put("bonus", source.automation().path("deathMove").path("bonus").asInt());
            // The dialog's field label (and the Mask's confirmation box and its refusal) from the declaration.
            if (!"hopeBonus".equals(source.kind())) bonus.put("field", source.text("field"));
            if ("mask".equals(source.kind())) bonus.put("confirm", source.text("confirm")).put("confirmMissing", source.text("confirmMissing"));
            String reason = blocker(sheet, source);
            if (reason != null) bonus.put("disabled", reason);
        }
        result.put("undying", sources.stream().anyMatch(s -> "undying".equals(s.kind())));
        return result;
    }

    /** The options, with the sources left out of them ({@link #source}) as notes the death-move dialog shows. */
    static ObjectNode options(ObjectNode sheet, List<Source> sources, List<String> problems) {
        ObjectNode result = options(sheet, sources);
        if (!problems.isEmpty()) {
            ArrayNode notes = result.putArray("problems");
            problems.forEach(notes::add);
        }
        return result;
    }

    /** The death moves a source declares, titled by its declaration's texts. */
    private static final List<String> SOURCE_MOVES = List.of("spectral", "egg", "battleHardened", "unbreakable");

    private static String title(String move) {
        // The core moves' titles are shared texts (death.title.*); a source move's is its declaration's.
        return switch (move) {
            case "blaze", "avoid", "risk" -> text("death.title." + move);
            default -> throw new IllegalArgumentException(text("death.refuse.choose"));
        };
    }

    private static String text(String key) {
        return TextCatalog.sharedText(key);
    }

    private static String text(String key, Map<String, ?> vars) {
        return TextCatalog.sharedText(key, vars);
    }

    private static String blocker(ObjectNode sheet, Source source) {
        JsonNode uses = source.automation().path("uses");
        if (uses.isObject() && sheet.path("usage").path(source.key()).path("used").asInt() >= uses.path("max").asInt(1))
            return TextTemplates.noUsesLeft(uses.path("per").asText());
        // A v2 source's use is its saved counter.
        if (source.counter() != null && used(sheet, source) >= source.counter().max())
            return TextTemplates.noUsesLeft(source.counter().per());
        if (List.of("hopeSpend", "battleHardened").contains(source.kind()) && SheetTrack.HOPE.marked(sheet) < 1)
            return TextTemplates.notEnoughTrack("hope");
        if ("mask".equals(source.kind()) && sheet.path("resources").path("death-mask").asInt() < 1)
            return source.text("blocked");
        if ("spectral".equals(source.kind()) && sheet.path("spectralBlocked").asBoolean())
            return source.text("blocked");
        if (List.of("spectral", "battleHardened", "unbreakable").contains(source.kind()) && recoverableHp(sheet) == 0)
            return text("death.blocked.allPermanent");
        return null;
    }

    private static void use(ObjectNode sheet, Source source) {
        String reason = blocker(sheet, source);
        if (reason != null) throw new IllegalArgumentException(reason);
        if (source.counter() != null) {
            spend(sheet, source);
            return;
        }
        JsonNode uses = source.automation().path("uses");
        if (!uses.isObject()) return;
        ObjectNode counter = sheet.withObject("/usage").withObjectProperty(source.key());
        counter.put("used", counter.path("used").asInt() + 1).put("per", uses.path("per").asText());
    }

    static Result take(ObjectNode sheet, JsonNode request, List<Source> sources, Random random) {
        String move = request.path("move").asText();
        int hp = requireDeathMoveAllowed(sheet, move);
        int blessed = integer(request, "blessedHope", 0);
        boolean mask = request.path("mask").asBoolean();
        if (request.has("mask") && !request.path("mask").isBoolean())
            throw new IllegalArgumentException("Invalid Mask selection.");
        if ((blessed != 0 || mask) && !List.of("risk", "avoid").contains(move))
            throw new IllegalArgumentException(text("death.refuse.bonusMoves"));
        // Blessed is the character's Hope-spend bonus; its refusals are its declaration's texts.
        Source hopeSpend = blessed > 0 ? sources.stream().filter(s -> "hopeSpend".equals(s.kind())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException(text("death.refuse.bonusUnavailable"))) : null;
        if (hopeSpend != null && !"risk".equals(move))
            throw new IllegalArgumentException(hopeSpend.text("wrongMove"));
        if ("blaze".equals(move))
            return new Result(title("blaze"), text("death.text.blaze"), null);
        if (!List.of("risk", "avoid").contains(move)) {
            Source source = sources.stream().filter(s -> move.equals(s.kind())).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(text("death.refuse.unavailable")));
            use(sheet, source);
            return takeSourceMove(sheet, move, source, random);
        }
        List<DiceRoller.Contribution> contributions = new ArrayList<>();
        contributions.add(new DiceRoller.Contribution(text("roll.breakdown.hopeDie"), "1d12"));
        if ("risk".equals(move)) contributions.add(new DiceRoller.Contribution(text("roll.breakdown.fearDie"), "1d12"));
        int bonus = 0;
        Set<String> applied = new HashSet<>();
        for (Source source : sources) {
            if (!"hopeBonus".equals(source.kind()) || !source.applies(move) || !applied.add(source.key())) continue;
            int amount = source.automation().path("deathMove").path("bonus").asInt();
            bonus += amount;
            contributions.add(new DiceRoller.Contribution(source.name(), String.valueOf(amount)));
        }
        if (blessed > 0) {
            Source source = sources.stream().filter(s -> "hopeSpend".equals(s.kind()) && s.applies(move)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(hopeSpend.text("wrongMove")));
            if (blessed > SheetTrack.HOPE.marked(sheet))
                throw new IllegalArgumentException(source.text("notEnough"));
            use(sheet, source);
            ((ObjectNode) sheet.path("hope")).put("on", SheetTrack.HOPE.marked(sheet) - blessed);
            bonus += blessed;
            contributions.add(new DiceRoller.Contribution(text("death.contribution.hopeSpent", Map.of("source", source.name())), String.valueOf(blessed)));
        }
        if (mask) {
            Source source = sources.stream().filter(s -> "mask".equals(s.kind()) && s.applies(move)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(text("death.refuse.bonusUnavailable")));
            if (!request.path("wearingMask").asBoolean())
                throw new IllegalArgumentException(source.text("confirmMissing"));
            use(sheet, source);
            ObjectNode resources = sheet.withObject("/resources");
            resources.put("death-mask", resources.path("death-mask").asInt() - 1);
            int amount = source.automation().path("deathMove").path("bonus").asInt(1);
            bonus += amount;
            contributions.add(new DiceRoller.Contribution(text("death.contribution.token", Map.of("source", source.name())), String.valueOf(amount)));
        }
        DiceRoller.Result dice = DiceRoller.roll("avoid".equals(move) ? "1d12" : "2d12", 2, random);
        if (bonus != 0) dice = new DiceRoller.Result(dice.expression() + (bonus > 0 ? "+" : "") + bonus, dice.rolls(), dice.total() + bonus);
        if ("risk".equals(move)) return riskItAll(dice, bonus, contributions, sources);
        return avoidDeath(sheet, dice, hp, contributions);
    }

    /** Refuses a death move the character cannot take now; returns the marked HP (all of them). */
    private static int requireDeathMoveAllowed(ObjectNode sheet, String move) {
        if (!List.of("blaze", "avoid", "risk", "spectral", "egg", "battleHardened", "unbreakable").contains(move))
            throw new IllegalArgumentException(text("death.refuse.choose"));
        int hp = SheetTrack.HP.marked(sheet);
        int slots = SheetTrack.HP.slots(sheet);
        if (slots <= 0 || hp != slots)
            throw new IllegalArgumentException(text("death.refuse.allMarked"));
        if (sheet.path("permanentHp").asInt() >= slots)
            throw new IllegalArgumentException(text("death.blocked.crossed"));
        if (sheet.path("pendingDeathRoll").isObject())
            throw new IllegalArgumentException(text("death.refuse.pendingRisk"));
        for (JsonNode effect : sheet.path("effects"))
            if (effect.has("unconsciousHp"))
                throw new IllegalArgumentException(text("death.refuse.unconscious"));
        return hp;
    }

    /** Takes a death move a source declares, after its use was spent. */
    private static Result takeSourceMove(ObjectNode sheet, String move, Source source, Random random) {
        // Titles, results, refusals and Spectral Form's effect are the declaration's texts.
        String title = source.text("title");
        if ("spectral".equals(move)) {
            clearHp(sheet, 1);
            ObjectNode effect = sheet.withArray("effects").addObject();
            effect.put("id", "death-spectral").put("name", source.text("effectName")).put("kind", "buff")
                    .put("source", source.name()).put("until", "manual").put("phaseMovement", true)
                    .put("spectralHp", SheetTrack.HP.marked(sheet))
                    .put("text", source.text("effectText"));
            return new Result(title, source.text("result"), null);
        }
        if ("egg".equals(move)) {
            if (!(source.entry() instanceof ObjectNode item) || item.path("qty").asInt() < 1)
                throw new IllegalArgumentException(source.text("blocked"));
            item.put("qty", item.path("qty").asInt() - 1);
            String narrative = source.text("narrative");
            sheet.put("deathNarrative", sheet.path("deathNarrative").asText("").isBlank() ? narrative
                    : sheet.path("deathNarrative").asText() + "\n" + narrative);
            sheet.put("inventoryRevision", sheet.path("inventoryRevision").asLong() + 1);
            return new Result(title, source.text("result", Map.of("narrative", narrative)), null);
        }
        if ("battleHardened".equals(move)) {
            ObjectNode hope = (ObjectNode) sheet.path("hope");
            hope.put("on", hope.path("on").asInt() - 1);
            int cleared = clearHp(sheet, 1);
            return new Result(title, source.text("result", Map.of("amount", cleared)), null);
        }
        DiceRoller.Result roll = DiceRoller.roll("1d6", 1, random);
        int cleared = clearHp(sheet, roll.total());
        ArrayNode loadout = sheet.withArray("loadout");
        for (int i = 0; i < loadout.size(); i++) {
            if (loadout.get(i) == source.entry()) {
                sheet.withArray("vault").add(loadout.remove(i));
                sheet.put("compendiumRevision", sheet.path("compendiumRevision").asLong() + 1);
                sheet.put("inventoryRevision", sheet.path("inventoryRevision").asLong() + 1);
                return new Result(title, source.text("result", Map.of("amount", cleared)), roll,
                        List.of(new DiceRoller.Contribution(source.text("contribution"), "1d6")), null);
            }
        }
        throw new IllegalArgumentException(source.text("blocked"));
    }

    /** The result of a Risk It All roll, with the recovery the character claims afterwards. */
    private static Result riskItAll(DiceRoller.Result dice, int bonus, List<DiceRoller.Contribution> contributions,
                                    List<Source> sources) {
        int hope = dice.rolls().get(0);
        int fear = dice.rolls().get(1);
        int adjusted = hope + bonus;
        String outcome = hope == fear ? "crit" : adjusted >= fear ? "hope" : "fear";
        String result = hope == fear ? text("death.risk.crit")
                : adjusted >= fear ? text("death.risk.hope", Map.of("amount", adjusted))
                : text("death.risk.fear");
        ObjectNode recovery = MAPPER.createObjectNode().put("outcome", outcome).put("hope", hope).put("fear", fear)
                .put("adjustedHope", adjusted).put("bonus", bonus).put("budget", adjusted).put("claimed", false)
                .put("undying", "fear".equals(outcome) && sources.stream().anyMatch(s -> "undying".equals(s.kind())));
        // The alternative recovery's texts the chat card and the recovery dialog show, from its declaration
        // (the description a template of {before} and {after}, the permanent HP the browser fills in).
        sources.stream().filter(s -> "undying".equals(s.kind())).findFirst().ifPresent(undying -> recovery.putObject("undyingTexts")
                .put("title", undying.text("title")).put("confirm", undying.text("confirm"))
                .put("description", undying.automation().path("deathMove").path("texts").path("description").asText()));
        return new Result(title("risk"), result, dice, contributions, recovery);
    }

    /** Avoid Death: the character falls unconscious and may gain a scar. */
    private static Result avoidDeath(ObjectNode sheet, DiceRoller.Result dice, int hp,
                                     List<DiceRoller.Contribution> contributions) {
        ObjectNode effect = sheet.withArray("effects").addObject();
        effect.put("id", "death-unconscious").put("name", text("death.unconscious.name")).put("kind", "debuff")
                .put("source", title("avoid")).put("until", "longRest").put("blocksMovement", true)
                .put("unconsciousHp", hp)
                .put("text", text("death.unconscious.text"));
        effect.putArray("modifiers");
        boolean scar = dice.total() <= sheet.path("level").asInt(1);
        if (scar) sheet.put("scars", Math.min(hopeTotal(sheet), sheet.path("scars").asInt() + 1));
        sync(sheet);
        return new Result(title("avoid"), text(scar ? "death.avoid.scar" : "death.avoid.noScar", Map.of("amount", dice.total())),
                dice, contributions, null);
    }

    static int integer(JsonNode request, String field, int fallback) {
        JsonNode value = request.path(field);
        if (value.isMissingNode()) return fallback;
        if (!value.isInt() || value.asInt() < 0) throw new IllegalArgumentException("Choose a nonnegative whole number for " + field + ".");
        return value.asInt();
    }

    static int recoverableHp(JsonNode sheet) {
        return Math.max(0, SheetTrack.HP.marked(sheet) - hpHealingFloor(sheet));
    }

    static int hpHealingFloor(JsonNode sheet) {
        int floor = sheet.path("permanentHp").asInt();
        for (JsonNode effect : sheet.path("effects")) floor += Math.max(0, effect.path("lockedHp").asInt());
        return Math.min(SheetTrack.HP.slots(sheet), floor);
    }

    static int clearHp(ObjectNode sheet, int amount) {
        ObjectNode hp = (ObjectNode) sheet.path("hp");
        int cleared = Math.min(Math.max(0, amount), recoverableHp(sheet));
        hp.put("on", hp.path("on").asInt() - cleared);
        return cleared;
    }

    /**
     * Applies the recovery of a Risk It All roll; {@code undying} is the character's Won't Stay Dead source (null without one), whose
     * declaration words its conversion.
     */
    static void recover(ObjectNode sheet, ObjectNode roll, JsonNode request, Source undying) {
        if (!"risk".equals(roll.path("deathMove").asText()) || !(roll.path("deathResult") instanceof ObjectNode result))
            throw new IllegalArgumentException(text("death.refuse.notRisk"));
        if (result.path("claimed").asBoolean())
            throw new IllegalArgumentException(text("death.refuse.claimed"));
        if (request.path("undying").asBoolean()) {
            if (undying == null) throw new IllegalArgumentException(text("death.refuse.unavailable"));
            if (!"fear".equals(result.path("outcome").asText()) || result.path("converted").asBoolean()
                    || !result.path("undying").asBoolean())
                throw new IllegalArgumentException(undying.text("unavailable"));
            int permanent = sheet.path("permanentHp").asInt() + 1;
            int slots = SheetTrack.HP.slots(sheet);
            if (slots <= 0 || permanent > slots) throw new IllegalArgumentException("All HP are already permanent.");
            sheet.put("permanentHp", permanent);
            result.put("converted", true).put("undying", false);
            if (permanent == slots) {
                result.put("claimed", true);
                roll.withObject("/featureRoll").put("consequence", undying.text("resultLast"));
                sheet.remove("pendingDeathRoll");
            } else {
                result.put("outcome", "hope");
                roll.put("outcome", "hope");
                roll.withObject("/featureRoll").put("consequence", undying.text("result", Map.of("amount", result.path("budget").asInt())));
            }
            sync(sheet);
            return;
        }
        if ("fear".equals(result.path("outcome").asText()))
            throw new IllegalArgumentException(text("death.refuse.failedRisk"));
        int hp = integer(request, "hp", 0);
        int stress = integer(request, "stress", 0);
        if ("crit".equals(result.path("outcome").asText())) {
            hp = recoverableHp(sheet);
            stress = SheetTrack.STRESS.marked(sheet);
        } else if ((long) hp + stress > result.path("budget").asInt()) {
            throw new IllegalArgumentException(text("death.refuse.overBudget"));
        }
        if (hp > recoverableHp(sheet) || stress > SheetTrack.STRESS.marked(sheet))
            throw new IllegalArgumentException(text("death.refuse.overRecoverable"));
        clearHp(sheet, hp);
        if (sheet.path("stress") instanceof ObjectNode track) track.put("on", track.path("on").asInt() - stress);
        result.put("claimed", true);
        sheet.remove("pendingDeathRoll");
        String applied = text("death.recovery.applied", Map.of("hp", hp, "stress", stress));
        // A converted roll's recovery line names the conversion as its source declares (the plain line without one).
        roll.withObject("/featureRoll").put("consequence", result.path("converted").asBoolean() && undying != null
                ? undying.text("applied", Map.of("recovery", applied)) : applied);
        sync(sheet);
    }

    static int hopeTotal(JsonNode sheet) {
        return Math.max(0, sheet.path("hope").path("total").asInt(6));
    }

    static void sync(ObjectNode sheet) {
        if (sheet.path("hp") instanceof ObjectNode hp)
            hp.put("on", Math.max(hpHealingFloor(sheet), hp.path("on").asInt()));
        if (sheet.has("scars") && sheet.path("hope") instanceof ObjectNode hope) {
            int slots = Math.max(0, hopeTotal(sheet) - sheet.path("scars").asInt());
            hope.put("slots", slots);
            hope.put("on", Math.min(hope.path("on").asInt(), slots));
        }
        if (sheet.path("effects") instanceof ArrayNode effects) {
            for (int i = effects.size() - 1; i >= 0; i--) {
                JsonNode effect = effects.get(i);
                int on = SheetTrack.HP.marked(sheet);
                if (effect.has("spectralHp") && (on < effect.path("spectralHp").asInt()
                        || on >= SheetTrack.HP.slots(sheet))) {
                    if (on >= SheetTrack.HP.slots(sheet)) sheet.put("spectralBlocked", true);
                    effects.remove(i);
                } else if (effect.has("unconsciousHp") && on < effect.path("unconsciousHp").asInt())
                    effects.remove(i);
            }
        }
        if (SheetTrack.HP.marked(sheet) < SheetTrack.HP.slots(sheet))
            sheet.put("spectralBlocked", false);
    }
}
