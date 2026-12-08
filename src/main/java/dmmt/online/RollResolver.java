package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.text.TextCatalog;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.StreamSupport;

/**
 * Resolves the dice of a player's roll request: rolls its expression, splits the result into the breakdown entries of its
 * contributions with their notes, and applies the damage rules the request names (a doubling option, maximum ones, rerolls
 * below a threshold, a weapon's ones rules and exploding dice, Combo Dice and matching dice). Pure apart from the random
 * source; the caller holds the shared lock. Before a rule decides from rolled faces which dice to roll next, it calls
 * {@link PhysicalDice#readingFaces}, where a roll thrown in stages throws the dice rolled so far.
 */
final class RollResolver {
    private static final ObjectMapper MAPPER = SessionService.MAPPER;
    /** An expression or contribution doubled by a doubling option: {@code (<single>)*2}. */
    private static final String DOUBLED = "^\\((.*)\\)\\*2$";

    private final int maxDice;
    private final Random random;

    RollResolver(int maxDice, Random random) {
        this.maxDice = maxDice;
        this.random = random;
    }

    /**
     * {@code doublingEntry}: the index of the breakdown entry a doubling feature's doubled part became (-1: none). The
     * posted roll marks it {@code doubling: true}, which later dice edits read instead of the entry's label. {@code comboEntry}: the
     * index of the Combo Dice entry (-1: none); the posted roll marks it {@code comboDice: true}, which dice edits and
     * removals read instead of its label.
     */
    record ResolvedDice(DiceRoller.Result result, List<DiceRoller.Detail> breakdown, List<ArrayNode> notes, int doublingEntry,
                        int comboEntry) {
        ResolvedDice(DiceRoller.Result result, List<DiceRoller.Detail> breakdown, List<ArrayNode> notes, int comboEntry) {
            this(result, breakdown, notes, -1, comboEntry);
        }
    }

    /**
     * A resolution in progress: the result so far, its breakdown (null while the request has no contributions and no rule
     * added an entry), the notes of each breakdown entry and the Combo Dice entry.
     */
    private static final class Dice {
        DiceRoller.Result result;
        List<DiceRoller.Detail> breakdown;
        final List<ArrayNode> notes = new ArrayList<>();
        DiceRoller.Detail comboMarker;

        Dice(DiceRoller.Result result) {
            this.result = result;
        }

        /** Starts the breakdown as one "Damage" entry of the whole result when there is none. */
        void requireBreakdown() {
            if (breakdown == null) breakdown = new ArrayList<>(List.of(new DiceRoller.Detail("Damage", result.expression(), result.rolls(), result.total())));
        }

        /** Gives every breakdown entry a (possibly empty) notes list. */
        void padNotes() {
            while (notes.size() < breakdown.size()) notes.add(MAPPER.createArrayNode());
        }

        /** Adds extra dice with these faces, summing to {@code extra}, to the result. */
        void addDice(List<Integer> faces, int extra) {
            List<Integer> all = new ArrayList<>(result.rolls());
            all.addAll(faces);
            result = new DiceRoller.Result(result.expression() + "+" + extra, all, result.total() + extra);
        }
    }

    /** Rolls a roll request's dice; an invalid request is refused with {@link IllegalArgumentException}. */
    ResolvedDice resolve(JsonNode msg) {
        JsonNode marker = null;
        if (msg.path("expression").asText().matches(DOUBLED) && msg.path("contributions").isArray())
            for (JsonNode part : msg.path("contributions")) {
                JsonNode found = doublingMarker(part);
                if (found != null && marker == null) marker = found;
            }
        if (marker != null) return resolveDoubled(msg, marker);
        Dice dice = new Dice(DiceRoller.roll(msg.path("expression").asText(""), maxDice, random));
        if (msg.has("damageRules")) applyDamageRules(msg, dice);
        if (msg.has("contributions")) splitContributions(msg, dice);
        String matchingExpression = dice.result.expression();
        JsonNode weaponRules = msg.path("damageRules").path("weaponRules");
        if (weaponRules.has("onesBonus") || weaponRules.has("explode")) PhysicalDice.readingFaces(random);
        int onesBonusDice = weaponRules.has("onesBonus") ? DiceRoller.countOnes(dice.result, maxDice) : 0;
        if (weaponRules.has("explode")) explode(weaponRules, dice);
        if (onesBonusDice > 0) addOnesBonus(weaponRules, onesBonusDice, dice);
        // The matching-dice option's own contribution, found before the Combo Dice move entries.
        DiceRoller.Detail matchingAnchor = msg.path("damageRules").path("matchingDice").asBoolean() && dice.breakdown != null
                ? dice.breakdown.get(anchorIndex(msg, dice.breakdown, "matchingDice")) : null;
        if (msg.path("damageRules").has("comboDie")) addComboDice(msg, dice);
        if (msg.path("damageRules").path("matchingDice").asBoolean()) addMatchingBonus(matchingExpression, matchingAnchor, dice);
        if (dice.breakdown != null) mergeAdjacentEntries(dice);
        int comboEntry = -1;
        if (dice.breakdown != null && dice.comboMarker != null)
            for (int i = 0; i < dice.breakdown.size(); i++) if (dice.breakdown.get(i) == dice.comboMarker) comboEntry = i;
        return new ResolvedDice(dice.result, dice.breakdown, dice.notes, comboEntry);
    }

    /**
     * A damage roll an option with the doubling flag doubled: resolves the single roll (every contribution halved, the doubling
     * options' own zero contributions and notes dropped) and adds the doubling entry, labelled by the marker, that doubles it.
     */
    private ResolvedDice resolveDoubled(JsonNode msg, JsonNode marker) {
        String label = marker.path("label").asText().strip();
        Set<String> options = new HashSet<>();
        for (JsonNode part : msg.path("contributions"))
            if (part.path("doublingOption").path("options") instanceof ArrayNode list) list.forEach(option -> options.add(option.asText()));
        Predicate<JsonNode> isDoublingLabel = node -> options.contains(node.path("label").asText());
        JsonNode doublingSource = null;
        for (JsonNode part : msg.path("contributions"))
            if (isDoublingLabel.test(part) && part.hasNonNull("rollSource"))
                doublingSource = rollSource(part);
        ObjectNode base = msg.deepCopy();
        base.put("expression", msg.path("expression").asText().replaceFirst(DOUBLED, "$1"));
        ArrayNode contributions = (ArrayNode) base.path("contributions");
        for (int i = contributions.size() - 1; i >= 0; i--) {
            JsonNode part = contributions.get(i);
            String expression = part.path("expression").asText();
            if (!expression.matches(DOUBLED))
                throw new IllegalArgumentException(label + " must double every damage contribution.");
            String single = expression.replaceFirst(DOUBLED, "$1");
            if ("0".equals(single) && isDoublingLabel.test(part)) {
                contributions.remove(i);
                continue;
            }
            ((ObjectNode) part).put("expression", single);
            ((ObjectNode) part).remove("doublingOption");
            if (part.path("notes") instanceof ArrayNode notes)
                for (int j = notes.size() - 1; j >= 0; j--)
                    if (isDoublingLabel.test(notes.get(j))) notes.remove(j);
        }
        ResolvedDice resolved = resolve(base);
        List<DiceRoller.Detail> details = resolved.breakdown() == null
                ? new ArrayList<>(List.of(new DiceRoller.Detail("Damage", resolved.result().expression(),
                resolved.result().rolls(), resolved.result().total()))) : new ArrayList<>(resolved.breakdown());
        details.add(new DiceRoller.Detail(label, String.valueOf(resolved.result().total()), List.of(), resolved.result().total(), doublingSource));
        List<ArrayNode> notes = new ArrayList<>(resolved.notes());
        while (notes.size() < details.size()) notes.add(MAPPER.createArrayNode());
        notes.getLast().addObject().put("label", label).put("impact", TextCatalog.sharedText("damage.note.doubledTotal"));
        return new ResolvedDice(new DiceRoller.Result("(" + resolved.result().expression() + ")*2", resolved.result().rolls(),
                Math.multiplyExact(resolved.result().total(), 2)), details, notes, details.size() - 1, resolved.comboEntry());
    }

    /** Checks a damage roll's dice rules and applies maximum ones, rerolls below a threshold and the weapon's ones value. */
    private void applyDamageRules(JsonNode msg, Dice dice) {
        if (!msg.path("damageRules").isObject() || !List.of(msg.path("source").asText("").split(",")).contains("damage")
                || "duality".equals(msg.path("kind").asText()))
            throw new IllegalArgumentException("Brawler dice rules apply only to damage rolls.");
        if (msg.path("damageRules").path("maximumOnes").asBoolean()) dice.result = DiceRoller.maximumOnes(dice.result, maxDice);
        if (msg.path("damageRules").has("rerollBelow")) {
            JsonNode threshold = msg.path("damageRules").path("rerollBelow");
            if (!threshold.isInt()) throw new IllegalArgumentException("Invalid reroll threshold.");
            PhysicalDice.readingFaces(random);
            dice.result = DiceRoller.rerollBelow(dice.result, threshold.asInt(), maxDice, random);
        }
        JsonNode weaponRules = msg.path("damageRules").path("weaponRules");
        if (!weaponRules.isMissingNode() && (!weaponRules.isObject()
                || weaponRules.has("onesAs") && !weaponRules.path("onesAs").isInt()
                || weaponRules.has("onesBonus") && (!weaponRules.path("onesBonus").isInt()
                    || weaponRules.path("onesBonus").asInt() < 2 || weaponRules.path("onesBonus").asInt() > 100)
                || weaponRules.has("explode") && !List.of("once", "repeat").contains(weaponRules.path("explode").asText())
                || weaponRules.path("label").asText().length() > 60))
            throw new IllegalArgumentException("Invalid weapon damage rules.");
        rollSource(weaponRules);
        if (weaponRules.has("onesAs")) dice.result = DiceRoller.onesAs(dice.result, weaponRules.path("onesAs").asInt(), maxDice);
    }

    /** Splits the result into the breakdown entries of the request's contributions, with their notes and the damage rules' notes. */
    private void splitContributions(JsonNode msg, Dice dice) {
        JsonNode sources = msg.path("contributions");
        if (!sources.isArray() || sources.isEmpty() || sources.size() > 64) {
            throw new IllegalArgumentException("Roll contributions must contain 1 to 64 sources");
        }
        List<DiceRoller.Contribution> contributions = new ArrayList<>();
        for (JsonNode source : sources) {
            String name = source.path("label").asText("").strip();
            String expression = source.path("expression").asText("");
            if (name.isEmpty() || name.length() > 120 || expression.length() > 100) {
                throw new IllegalArgumentException("Invalid roll contribution");
            }
            contributions.add(new DiceRoller.Contribution(name, expression));
            rollSource(source);
            dice.notes.add(sourceNotes(source));
        }
        dice.breakdown = DiceRoller.breakdown(dice.result, contributions, maxDice);
        for (int i = 0; i < dice.breakdown.size(); i++) {
            DiceRoller.Detail detail = dice.breakdown.get(i);
            dice.breakdown.set(i, new DiceRoller.Detail(detail.label(), detail.expression(), detail.rolls(),
                    detail.total(), rollSource(sources.get(i))));
        }
        addDamageRuleNotes(msg, dice.notes);
    }

    /** The checked notes of one roll contribution. */
    private static ArrayNode sourceNotes(JsonNode source) {
        ArrayNode notes = MAPPER.createArrayNode();
        if (source.has("notes")) {
            if (!source.path("notes").isArray() || source.path("notes").size() > 64) {
                throw new IllegalArgumentException("Invalid roll source notes");
            }
            for (JsonNode note : source.path("notes")) {
                String noteLabel = note.path("label").asText("").strip();
                String impact = note.path("impact").asText("").strip();
                if (noteLabel.isEmpty() || noteLabel.length() > 120 || impact.isEmpty() || impact.length() > 120) {
                    throw new IllegalArgumentException("Invalid roll source note");
                }
                notes.addObject().put("label", noteLabel).put("impact", impact);
            }
        }
        return notes;
    }

    /**
     * The notes of the damage rules on the first breakdown entry. They are labelled by the sources the browser names (the
     * damage rules step's label, the reroll option's name); a request without a label gets no note.
     */
    private static void addDamageRuleNotes(JsonNode msg, List<ArrayNode> breakdownNotes) {
        String maximumOnesLabel = noteLabel(msg.path("damageRules").path("maximumOnesLabel"));
        if (msg.path("damageRules").path("maximumOnes").asBoolean() && !breakdownNotes.isEmpty() && maximumOnesLabel != null)
            breakdownNotes.getFirst().addObject().put("label", maximumOnesLabel).put("impact", TextCatalog.sharedText("damage.note.maximumOnes"));
        String rerollBelowLabel = noteLabel(msg.path("damageRules").path("rerollBelowLabel"));
        if (msg.path("damageRules").has("rerollBelow") && !breakdownNotes.isEmpty() && rerollBelowLabel != null)
            breakdownNotes.getFirst().addObject().put("label", rerollBelowLabel).put("impact", TextCatalog.sharedText("damage.note.rerollBelow",
                    Map.of("amount", msg.path("damageRules").path("rerollBelow").asInt())));
        JsonNode onesRule = msg.path("damageRules").path("weaponRules");
        if (onesRule.has("onesAs") && !breakdownNotes.isEmpty())
            breakdownNotes.getFirst().addObject().put("label", onesRule.path("label").asText("").isBlank() ? TextCatalog.sharedText("damage.note.weaponFeature") : onesRule.path("label").asText())
                    .put("impact", TextCatalog.sharedText("damage.note.onesAs", Map.of("amount", onesRule.path("onesAs").asInt())));
    }

    /** A weapon's exploding dice: the extra dice, if any, become their own breakdown entry under the weapon rule's label. */
    private void explode(JsonNode explodeRule, Dice dice) {
        boolean repeat = "repeat".equals(explodeRule.path("explode").asText());
        List<int[]> extraDice = DiceRoller.explode(dice.result, repeat, maxDice, random);
        if (extraDice.isEmpty()) return;
        int extra = extraDice.stream().mapToInt(die -> die[1]).sum();
        // The weapon rule's label the browser sends; an old request without one gets the generic name, not an entry's.
        String label = explodeRule.path("label").asText("").isBlank() ? TextCatalog.sharedText("damage.note.weaponFeature") : explodeRule.path("label").asText();
        dice.requireBreakdown();
        StringBuilder expression = new StringBuilder();
        for (int i = 0; i < extraDice.size(); ) {
            int sides = extraDice.get(i)[0], run = 0;
            while (i < extraDice.size() && extraDice.get(i)[0] == sides) { run++; i++; }
            expression.append(expression.isEmpty() ? "" : "+").append(run).append("d").append(sides);
        }
        List<Integer> faces = extraDice.stream().map(die -> die[1]).toList();
        dice.breakdown.add(new DiceRoller.Detail(TextCatalog.sharedText("roll.breakdown.extraDice", Map.of("label", label)), expression.toString(), faces, extra,
                explodeRule.hasNonNull("rollSource") ? rollSource(explodeRule) : dice.breakdown.getFirst().rollSource()));
        dice.padNotes();
        dice.notes.get(dice.breakdown.size() - 1).addObject().put("label", label)
                .put("impact", TextCatalog.sharedText(repeat ? "damage.note.explodeRepeat" : "damage.note.explodeOnce"));
        dice.addDice(faces, extra);
    }

    /** A weapon's bonus dice for the ones the roll showed, as their own breakdown entry under the weapon rule's label. */
    private void addOnesBonus(JsonNode onesBonusRule, int onesBonusDice, Dice dice) {
        int sides = onesBonusRule.path("onesBonus").asInt();
        if (dice.result.rolls().size() + onesBonusDice > maxDice)
            throw new IllegalArgumentException(TextCatalog.sharedText("damage.error.extraDiceLimit"));
        List<Integer> faces = new ArrayList<>();
        for (int i = 0; i < onesBonusDice; i++) faces.add(random.nextInt(sides) + 1);
        int extra = faces.stream().mapToInt(Integer::intValue).sum();
        String label = onesBonusRule.path("label").asText("").isBlank() ? TextCatalog.sharedText("damage.note.weaponFeature") : onesBonusRule.path("label").asText();
        dice.requireBreakdown();
        dice.breakdown.add(new DiceRoller.Detail(TextCatalog.sharedText("roll.breakdown.extraDice", Map.of("label", label)), onesBonusDice + "d" + sides, faces, extra,
                onesBonusRule.hasNonNull("rollSource") ? rollSource(onesBonusRule) : dice.breakdown.getFirst().rollSource()));
        dice.padNotes();
        dice.notes.get(dice.breakdown.size() - 1).addObject().put("label", label)
                .put("impact", TextCatalog.sharedText("damage.note.onesBonus", Map.of("sides", sides)));
        dice.addDice(faces, extra);
    }

    /** The Combo Dice of a combo option, which go to the combo option's own contribution (its `combo` label, the rule's texts.combo). */
    private void addComboDice(JsonNode msg, Dice dice) {
        JsonNode die = msg.path("damageRules").path("comboDie");
        if (!die.isInt()) throw new IllegalArgumentException("Invalid Combo Die.");
        List<Integer> combo = DiceRoller.combo(die.asInt(), maxDice - dice.result.rolls().size(), random);
        int extra = combo.stream().mapToInt(Integer::intValue).sum();
        dice.requireBreakdown();
        List<DiceRoller.Detail> breakdown = dice.breakdown;
        int comboIndex = anchorIndex(msg, breakdown, "combo");
        String comboLabel = msg.path("contributions").path(comboIndex).path("combo").asText("").strip();
        if (comboLabel.isEmpty() || comboLabel.length() > 120) throw new IllegalArgumentException("Invalid Combo Die.");
        DiceRoller.Detail comboDetail = new DiceRoller.Detail(comboLabel,
                combo.size() + "d" + die.asInt(), combo, extra, breakdown.get(comboIndex).rollSource());
        dice.comboMarker = comboDetail;
        ArrayNode comboNotes = MAPPER.createArrayNode();
        // A plain zero contribution becomes the Combo Dice entry; one with its own value stays beside it.
        DiceRoller.Detail anchor = breakdown.get(comboIndex);
        if (anchor.total() == 0 && anchor.rolls().isEmpty() && "0".equals(anchor.expression().strip())) {
            breakdown.remove(comboIndex);
            if (comboIndex < dice.notes.size()) comboNotes = dice.notes.remove(comboIndex);
        }
        dice.padNotes();
        breakdown.add(comboDetail);
        dice.notes.add(comboNotes);
        dice.addDice(combo, extra);
    }

    /**
     * The matching-dice bonus, read from the dice before the extra dice were added ({@code matchingExpression}); the
     * matching-dice option's own contribution ({@code matchingDice: true}) shows the bonus, under its label.
     */
    private void addMatchingBonus(String matchingExpression, DiceRoller.Detail matchingAnchor, Dice dice) {
        DiceRoller.Result result = dice.result;
        List<Integer> bonuses = DiceRoller.matchingDiceBonuses(
                new DiceRoller.Result(matchingExpression, result.rolls(), result.total()), maxDice);
        int extra = bonuses.stream().mapToInt(Integer::intValue).sum();
        dice.requireBreakdown();
        List<DiceRoller.Detail> breakdown = dice.breakdown;
        if (matchingAnchor == null) throw new IllegalArgumentException("Invalid roll contribution");
        int resonanceIndex = -1;
        for (int i = 0; i < breakdown.size(); i++) if (breakdown.get(i) == matchingAnchor) resonanceIndex = i;
        if (resonanceIndex < 0) throw new IllegalArgumentException("Invalid roll contribution");
        DiceRoller.Detail detail = breakdown.get(resonanceIndex);
        // A plain zero contribution shows the bonus; one with its own value adds it.
        boolean plain = detail.total() == 0 && detail.rolls().isEmpty() && "0".equals(detail.expression().strip());
        breakdown.set(resonanceIndex, plain ? new DiceRoller.Detail(detail.label(), String.valueOf(extra), List.of(), extra, detail.rollSource())
                : new DiceRoller.Detail(detail.label(), detail.expression() + "+" + extra, detail.rolls(),
                        Math.addExact(detail.total(), extra), detail.rollSource()));
        while (dice.notes.size() <= resonanceIndex) dice.notes.add(MAPPER.createArrayNode());
        dice.notes.get(resonanceIndex).addObject().put("label", TextCatalog.sharedText("damage.note.matchedLabel"))
                .put("impact", TextCatalog.sharedText("damage.note.matched", Map.of("amount", extra)));
        dice.result = new DiceRoller.Result(result.expression(), result.rolls(), result.total() + extra);
    }

    /** Merges adjacent breakdown entries with the same label and roll source, and their notes. */
    private static void mergeAdjacentEntries(Dice dice) {
        List<DiceRoller.Detail> breakdown = dice.breakdown;
        List<ArrayNode> breakdownNotes = dice.notes;
        dice.padNotes();
        for (int i = breakdown.size() - 1; i > 0; i--) {
            DiceRoller.Detail previous = breakdown.get(i - 1), current = breakdown.get(i);
            if (!previous.label().equals(current.label())
                    || !Objects.equals(previous.rollSource(), current.rollSource())) continue;
            List<Integer> faces = new ArrayList<>(previous.rolls());
            faces.addAll(current.rolls());
            String expression = previous.expression() + (current.expression().startsWith("-") ? "" : "+")
                    + current.expression().replaceFirst("^\\+", "");
            breakdown.set(i - 1, new DiceRoller.Detail(previous.label(), expression, faces,
                    Math.addExact(previous.total(), current.total()), previous.rollSource()));
            breakdown.remove(i);
            breakdownNotes.get(i - 1).addAll(breakdownNotes.get(i));
            breakdownNotes.remove(i);
        }
    }

    /**
     * The doubling marker of a client roll contribution ({@code doublingOption: {label, options}}): the browser sets it on every
     * contribution of a damage roll an option with the explicit doubling flag ({@code outgoingDamage multiplier: 2}) doubled, with
     * the doubling entry's label (the rule's {@code texts.doubled}) and the applied labels of the doubling options. Null when the
     * contribution has none; an invalid one is refused.
     */
    private static JsonNode doublingMarker(JsonNode part) {
        JsonNode marker = part.path("doublingOption");
        if (marker.isMissingNode() || marker.isNull()) return null;
        String label = marker.path("label").asText("").strip();
        if (!marker.isObject() || !marker.path("label").isTextual() || label.isEmpty() || label.length() > 120
                || !marker.path("options").isArray() || marker.path("options").size() > 64
                || !StreamSupport.stream(marker.path("options").spliterator(), false).allMatch(JsonNode::isTextual))
            throw new IllegalArgumentException("Invalid roll contribution");
        return marker;
    }

    /**
     * The breakdown index of the contribution a damage rule's extra dice go to: the first contribution carrying the
     * marker {@code field} (a combo option's {@code combo} label, a matching-dice option's {@code matchingDice: true}), whatever its
     * value (the option may add a modifier too).
     */
    private static int anchorIndex(JsonNode msg, List<DiceRoller.Detail> breakdown, String field) {
        JsonNode parts = msg.path("contributions");
        for (int i = 0; i < parts.size() && i < breakdown.size(); i++) {
            JsonNode marker = parts.get(i).path(field);
            if (marker.isMissingNode() || marker.isNull() || marker.isBoolean() && !marker.asBoolean()) continue;
            return i;
        }
        throw new IllegalArgumentException("combo".equals(field) ? "Invalid Combo Die." : "Invalid roll contribution");
    }

    /** A breakdown note label a damage request names (as a roll source note's label: 1 to 120 characters), or null. */
    private static String noteLabel(JsonNode value) {
        if (value.isMissingNode() || value.isNull()) return null;
        String label = value.isTextual() ? value.asText().strip() : "";
        if (label.isEmpty() || label.length() > 120) throw new IllegalArgumentException("Invalid roll source note");
        return label;
    }

    /** The checked roll source description of a roll or contribution ({@code rollSource}: name, text, source), or null. */
    static ObjectNode rollSource(JsonNode msg) {
        // The host's own roll breakdown writes an absent source as null, which a repeat of that roll sends back.
        if (!msg.hasNonNull("rollSource")) return null;
        JsonNode source = msg.path("rollSource");
        if (!source.isObject()) throw new IllegalArgumentException("Invalid roll source description");
        ObjectNode out = MAPPER.createObjectNode();
        for (String field : new String[]{"name", "text", "source"}) {
            JsonNode value = source.path(field);
            int limit = "text".equals(field) ? 16_000 : 240;
            if (!value.isTextual() || value.asText().length() > limit
                    || ("name".equals(field) && value.asText().isBlank())) {
                throw new IllegalArgumentException("Invalid roll source " + field + " (maximum " + limit + " characters)");
            }
            out.put(field, value.asText());
        }
        return out;
    }
}
