package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.service.JsonMappers;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Changes to a roll that is already in chat (a "posted roll"), applied by the host to its own copy of the roll message.
 * The v1 roll triggers of {@code OnlineSessionServer} and the posted-roll operations of a v2 automation batch both use
 * these methods, so the two paths change a roll identically. Every method mutates the roll it is given and appends
 * report lines; the caller persists and broadcasts the roll.
 *
 * <p>Kept and dropped dice are derived from each breakdown entry's expression (its keep-highest or keep-lowest term) and
 * the current faces, so an edit can change which dice are kept, exactly as {@link DiceRoller#totalFor} recomputes a
 * term's total. The one stored exception is Help Ally's pool of single advantage dice: {@link HelpAllyRules#refreshPool}
 * keeps only the highest, records {@code dropped} on the other entries and zeroes their totals, and callers run it again
 * after an edit, as v1 does.
 */
final class PostedRollEdits {
    private static final ObjectMapper MAPPER = JsonMappers.MAPPER;

    private PostedRollEdits() { }

    /** Sides of the Hope (index 0) or Fear (index 1) die, read from the roll expression like the chat card does. */
    static int dualitySides(JsonNode roll, int index) {
        String expression = roll.path("expression").asText();
        return index == 0 ? expression.startsWith("1d20+") ? 20 : 12
                : expression.matches("^1d(?:12|20)\\+1d20.*") ? 20 : 12;
    }

    static boolean isDuality(JsonNode roll) {
        return "duality".equals(roll.path("kind").asText()) && roll.path("rolls").size() >= 2;
    }

    private static void requireDuality(JsonNode roll, String message) {
        if (!isDuality(roll)) throw new IllegalArgumentException(message);
    }

    /**
     * A damage roll a feature doubled carries the doubling as a dice-less breakdown entry worth the doubled part (the host
     * creates it in {@code resolveDice}). After dice edits that change the dice total by {@code delta}, that entry grows by
     * {@code delta} and the roll total by twice it; returns the change of the roll total. This is v1's check, moved here
     * unchanged so v1 and v2 edits share it. Task TX2a: the host marks the entry {@code doubling: true} when it creates it; rolls
     * posted before that are recognised by the entry's label ({@link #isDoublingEntry}).
     */
    /** Task TX2a: the breakdown entry flag of a doubling feature's doubled part (machine marker; its label is display text). */
    static final String DOUBLING_ENTRY = "doubling";
    /** The labels of doubling entries in rolls posted before the {@link #DOUBLING_ENTRY} flag (stored chat history). */
    static final List<String> LEGACY_DOUBLING_LABELS = List.of("Smite", "Invoke Torment", "First Strike");

    /** Task TX3b: the breakdown entry flag of a damage roll's Combo Dice (machine marker; its label is the rule's texts.combo). */
    static final String COMBO_ENTRY = "comboDice";
    /**
     * Task TX3b: the roll-level flag of a roll the host posted with marked breakdown entries ({@link #COMBO_ENTRY}): in such a roll
     * an entry without the flag is not Combo Dice, whatever its label.
     */
    static final String MARKED_ENTRIES = "markedEntries";
    /** The label prefix of Combo Dice entries in rolls posted before {@link #MARKED_ENTRIES} (stored chat history only). */
    static final String LEGACY_COMBO_LABEL_PREFIX = "Combo Strike";

    /**
     * Task TX3b: whether a breakdown entry of {@code roll} holds Combo Dice: its flag in a roll with marked entries; in an older roll
     * (stored chat history) the label prefix it had.
     */
    static boolean isComboEntry(JsonNode roll, JsonNode entry) {
        if (roll.path(MARKED_ENTRIES).asBoolean(false)) return entry.path(COMBO_ENTRY).asBoolean(false);
        return entry.path("label").asText().startsWith(LEGACY_COMBO_LABEL_PREFIX);
    }

    /** Whether a breakdown entry is a doubling feature's dice-less doubled part: the flag, or the label of older rolls. */
    static boolean isDoublingEntry(JsonNode entry) {
        return entry.path("rolls").isEmpty() && (entry.path(DOUBLING_ENTRY).asBoolean(false)
                || LEGACY_DOUBLING_LABELS.contains(entry.path("label").asText()));
    }

    static int doubleIntoDoublingEntry(ObjectNode roll, int delta) {
        for (JsonNode raw : roll.withArray("breakdown"))
            if (isDoublingEntry(raw) && raw instanceof ObjectNode smite) {
                int bonus = Math.addExact(smite.path("total").asInt(), delta);
                smite.put("total", bonus).put("expression", String.valueOf(bonus));
                return Math.multiplyExact(delta, 2);
            }
        return delta;
    }

    /** Sets the outcome from the Duality dice: none on matching dice (a critical), else the higher die. */
    static void refreshOutcome(ObjectNode roll) {
        int hope = roll.path("rolls").path(0).asInt(), fear = roll.path("rolls").path(1).asInt();
        if (hope == fear) roll.remove("outcome");
        else roll.put("outcome", hope > fear ? "hope" : "fear");
    }

    /** Swaps the Hope and Fear dice; the total is unchanged. Matching dice cannot be swapped. */
    static void swapDuality(ObjectNode roll, List<String> report) {
        requireDuality(roll, "This feature requires a Duality roll.");
        ArrayNode dice = roll.withArray("rolls");
        JsonNode hope = dice.get(0);
        JsonNode fear = dice.get(1);
        if (hope.asInt() == fear.asInt())
            throw new IllegalArgumentException("Swapping matching Hope and Fear dice has no effect.");
        dice.set(0, fear);
        dice.set(1, hope);
        roll.put("outcome", fear.asInt() > hope.asInt() ? "hope" : "fear");
        int index = 0;
        for (JsonNode detail : roll.path("breakdown")) {
            if (!(detail instanceof ObjectNode part)) continue;
            ArrayNode values = part.withArray("rolls");
            int before = 0, after = 0;
            for (int i = 0; i < values.size(); i++, index++) {
                before += values.get(i).asInt();
                if (index < 2) values.set(i, dice.get(index));
                after += values.get(i).asInt();
            }
            part.put("total", part.path("total").asInt() + after - before);
        }
        report.add(TextCatalog.sharedText("roll.edit.swapped"));
    }

    /** Rerolls the Hope or Fear die; the total and outcome follow the new face. */
    static void rerollDualityDie(ObjectNode roll, String die, String label, int maxDice, Random random, List<String> report) {
        if (!"duality".equals(roll.path("kind").asText()) || !List.of("hope", "fear").contains(die))
            throw new IllegalArgumentException("Choose a Hope or Fear die from a Duality roll.");
        int target = "hope".equals(die) ? 0 : 1;
        ArrayNode values = roll.withArray("rolls");
        if (values.size() < 2) throw new IllegalArgumentException("The original Duality dice are unavailable.");
        int previous = values.get(target).asInt();
        int replacement = DiceRoller.roll("1d" + dualitySides(roll, target), maxDice, random).total();
        int delta = replacement - previous;
        values.set(target, MAPPER.getNodeFactory().numberNode(replacement));
        roll.put("total", Math.addExact(roll.path("total").asInt(), delta));
        int offset = 0;
        for (JsonNode raw : roll.path("breakdown")) {
            if (!(raw instanceof ObjectNode detail)) continue;
            ArrayNode dice = detail.withArray("rolls");
            if (target >= offset && target < offset + dice.size()) {
                dice.set(target - offset, MAPPER.getNodeFactory().numberNode(replacement));
                detail.put("total", detail.path("total").asInt() + delta);
                detail.withArray("notes").addObject().put("label", label)
                        .put("impact", TextCatalog.sharedText("roll.note.rerolledDuality", Map.of("die", die, "before", previous, "after", replacement)));
            }
            offset += dice.size();
        }
        refreshOutcome(roll);
        report.add(TextCatalog.sharedText("roll.edit.rerolledDuality", Map.of("die", die, "before", previous, "after", replacement,
                "result", roll.path("total").asInt())));
    }

    /**
     * Rolls one extra Hope or Fear die (the size of that Duality die) and keeps the higher of it and the rolled die; the total and
     * outcome follow. v1's host does this for a host-owned roll option with {@code extraHopeDie} when it posts the roll, and a v2
     * after-roll {@code dualityDice extraDie} (task G2e) does it to the posted roll.
     */
    static void extraDualityDie(ObjectNode roll, String die, String label, int maxDice, Random random, List<String> report) {
        if (!List.of("hope", "fear").contains(die)) throw new IllegalArgumentException("Choose the Hope or Fear die.");
        requireDuality(roll, "An extra " + ("hope".equals(die) ? "Hope" : "Fear") + " die needs a Duality roll.");
        String name = TextCatalog.sharedText("hope".equals(die) ? "roll.die.hope" : "roll.die.fear");
        int target = "hope".equals(die) ? 0 : 1;
        ArrayNode values = roll.withArray("rolls");
        int previous = values.get(target).asInt();
        int extra = DiceRoller.roll("1d" + dualitySides(roll, target), maxDice, random).total();
        Map<String, Object> vars = Map.of("label", label, "die", name, "extra", extra, "before", previous);
        if (extra <= previous) {
            report.add(TextCatalog.sharedText("roll.edit.extraDieKept", vars));
            return;
        }
        int delta = extra - previous;
        values.set(target, MAPPER.getNodeFactory().numberNode(extra));
        roll.put("total", Math.addExact(roll.path("total").asInt(), delta));
        int offset = 0;
        for (JsonNode raw : roll.path("breakdown")) {
            if (!(raw instanceof ObjectNode detail)) continue;
            ArrayNode dice = detail.withArray("rolls");
            if (target >= offset && target < offset + dice.size()) {
                dice.set(target - offset, MAPPER.getNodeFactory().numberNode(extra));
                detail.put("total", detail.path("total").asInt() + delta);
                detail.withArray("notes").addObject().put("label", label)
                        .put("impact", TextCatalog.sharedText("roll.note.extraDieReplaced", vars));
                break;
            }
            offset += dice.size();
        }
        refreshOutcome(roll);
        report.add(TextCatalog.sharedText("roll.edit.extraDieReplaced", vars));
    }

    /** Adds {@code value} (1-100) to the Hope or Fear die, and to the total. */
    static void dualityDieBonus(ObjectNode roll, String die, int value, String label, List<String> report) {
        if (!"duality".equals(roll.path("kind").asText()) || !List.of("hope", "fear").contains(die) || value <= 0 || value > 100)
            throw new IllegalArgumentException("Invalid Duality die bonus.");
        ArrayNode dice = roll.withArray("rolls");
        if (dice.size() < 2) throw new IllegalArgumentException("The original Duality dice are unavailable.");
        if (!roll.has("originalDualityDice"))
            roll.set("originalDualityDice", MAPPER.createArrayNode().add(dice.get(0)).add(dice.get(1)));
        if (!roll.path("breakdown").isArray() || roll.path("breakdown").isEmpty()) {
            ArrayNode details = roll.putArray("breakdown");
            details.addObject().put("label", TextCatalog.sharedText("roll.breakdown.hopeDie")).put("expression", "1d" + dualitySides(roll, 0))
                    .put("total", dice.get(0).asInt()).putArray("rolls").add(dice.get(0));
            details.addObject().put("label", TextCatalog.sharedText("roll.breakdown.fearDie")).put("expression", "1d" + dualitySides(roll, 1))
                    .put("total", dice.get(1).asInt()).putArray("rolls").add(dice.get(1));
            ObjectNode other = details.addObject().put("label", TextCatalog.sharedText("roll.breakdown.other")).put("expression", "")
                    .put("total", roll.path("total").asInt() - dice.get(0).asInt() - dice.get(1).asInt());
            ArrayNode otherDice = other.putArray("rolls");
            for (int i = 2; i < dice.size(); i++) otherDice.add(dice.get(i));
        }
        int target = "hope".equals(die) ? 0 : 1;
        int oldValue = dice.get(target).asInt();
        dice.set(target, MAPPER.getNodeFactory().numberNode(Math.addExact(oldValue, value)));
        roll.put("total", Math.addExact(roll.path("total").asInt(), value));
        roll.put("expression", roll.path("expression").asText() + "+" + value);
        refreshOutcome(roll);
        int index = 0;
        for (JsonNode detail : roll.path("breakdown")) {
            if (!(detail instanceof ObjectNode part)) continue;
            ArrayNode values = part.withArray("rolls");
            for (int i = 0; i < values.size(); i++, index++) {
                if (index == target) {
                    values.set(i, dice.get(target));
                    part.put("total", Math.addExact(part.path("total").asInt(), value));
                    part.withArray("notes").addObject().put("label", label)
                            .put("impact", TextCatalog.sharedText("roll.note.dieBonus", Map.of("amount", value, "die", die, "before", oldValue)));
                }
            }
        }
        report.add(TextCatalog.sharedText("roll.edit.dieBonus", Map.of("amount", value, "die", die, "before", oldValue)));
    }

    /** Changes a noncritical Duality outcome to Hope or Fear; the dice and total stay. */
    static void setOutcome(ObjectNode roll, String outcome, List<String> report) {
        if (!"hope".equals(outcome) && !"fear".equals(outcome))
            throw new IllegalArgumentException("Invalid outcome conversion.");
        requireDuality(roll, "This feature requires a Duality roll.");
        if (roll.path("rolls").path(0).asInt() == roll.path("rolls").path(1).asInt())
            throw new IllegalArgumentException("The original roll cannot be changed to that outcome.");
        roll.put("outcome", outcome);
        report.add(TextCatalog.sharedText("hope".equals(outcome) ? "roll.edit.outcome.hope" : "roll.edit.outcome.fear"));
    }

    /** Rolls {@code dice} and adds them to the roll as a new breakdown entry named {@code label}. */
    static void addDice(ObjectNode roll, String dice, String label, int maxDice, Random random, List<String> report) {
        DiceRoller.Result extra = DiceRoller.roll(dice, maxDice, random);
        if (roll.path("rolls").size() + extra.rolls().size() > maxDice)
            throw new IllegalArgumentException(TextCatalog.sharedText("roll.error.addDiceLimit"));
        roll.put("total", Math.addExact(roll.path("total").asInt(), extra.total()));
        roll.put("expression", roll.path("expression").asText() + "+" + extra.expression());
        for (int die : extra.rolls()) roll.withArray("rolls").add(die);
        ObjectNode detail = roll.withArray("breakdown").addObject()
                .put("label", label).put("expression", extra.expression()).put("total", extra.total());
        detail.set("rolls", MAPPER.valueToTree(extra.rolls()));
        report.add(extra.rolls().isEmpty() ? TextCatalog.sharedText("roll.edit.addedValue", Map.of("amount", extra.total()))
                : TextCatalog.sharedText("roll.edit.addedDice", Map.of("dice", extra.expression(), "result", extra.total())));
    }

    /**
     * Edits the selected dice of the roll by their index in {@code rolls}: {@code reroll} rolls a new face, {@code double}
     * doubles the face and {@code set} replaces it by {@code values} (in selection order). Each breakdown entry keeps its
     * non-dice adjustments; its kept dice follow from its expression. Returns the change of the dice total, which the caller
     * adds to the roll total. Report lines name each die by its 1-based position.
     *
     * @param editable  whether the dice of a breakdown entry may be edited
     * @param anyDie    whether negative (subtracted) dice may be edited, as v1's luck charm allows
     */
    static int editDice(ObjectNode roll, List<Integer> selected, String operation, List<Integer> values, String label,
                        boolean anyDie, int maxDice, Random random, List<String> report,
                        Predicate<JsonNode> editable) {
        if (!Set.of("reroll", "double", "set").contains(operation))
            throw new IllegalArgumentException("Dice of a posted roll can be rerolled, doubled or set.");
        Set<Integer> chosen = new LinkedHashSet<>(selected);
        if (chosen.isEmpty() || chosen.size() != selected.size() || selected.size() > maxDice)
            throw new IllegalArgumentException("Select distinct dice of this roll.");
        if ("set".equals(operation) && values.size() != selected.size())
            throw new IllegalArgumentException("Give one value for each selected die.");
        Map<Integer, Integer> replacements = new HashMap<>();
        for (int i = 0; i < selected.size(); i++) {
            int index = selected.get(i);
            if (index < 0 || index >= roll.path("rolls").size())
                throw new IllegalArgumentException("Select distinct dice of this roll.");
            if ("set".equals(operation)) replacements.put(index, values.get(i));
        }
        ArrayNode details = roll.withArray("breakdown");
        if (details.isEmpty()) {
            ObjectNode detail = details.addObject().put("label", TextCatalog.sharedText("roll.breakdown.damage")).put("expression", roll.path("expression").asText())
                    .put("total", roll.path("total").asInt());
            detail.set("rolls", roll.path("rolls").deepCopy());
        }
        // Task TX2c: texts.json roll.edit.die.<operation> and roll.note.dice.<operation>.
        String verb = switch (operation) {
            case "reroll" -> "rerolled";
            case "double" -> "doubled";
            default -> "set";
        };
        int offset = 0, delta = 0, changed = 0;
        for (JsonNode raw : details) {
            if (!(raw instanceof ObjectNode detail)) throw new IllegalArgumentException("Invalid damage breakdown.");
            List<Integer> faces = new ArrayList<>();
            for (JsonNode value : detail.path("rolls")) faces.add(value.asInt());
            List<Integer> local = new ArrayList<>();
            for (int i = 0; i < faces.size(); i++) if (chosen.contains(offset + i)) local.add(i);
            if (!local.isEmpty()) {
                if (!editable.test(detail)) throw new IllegalArgumentException("Combo Dice cannot be modified.");
                DiceRoller.Result before = new DiceRoller.Result(detail.path("expression").asText(), faces, detail.path("total").asInt());
                DiceRoller.Result after;
                if ("set".equals(operation)) {
                    List<Integer> next = new ArrayList<>(faces);
                    List<Integer> sides = DiceRoller.sides(before.expression(), maxDice);
                    if (sides.size() != faces.size()) throw new IllegalArgumentException("The damage dice no longer match their formula.");
                    for (int i : local) {
                        int face = replacements.get(offset + i);
                        if (sides.get(i) == 0 || !anyDie && sides.get(i) < 0) throw new IllegalArgumentException("Choose a positive damage die.");
                        if (face < 1 || face > Math.abs(sides.get(i)))
                            throw new IllegalArgumentException("A set die must show a face of that die.");
                        next.set(i, face * Integer.signum(sides.get(i)));
                    }
                    after = new DiceRoller.Result(before.expression(), next, DiceRoller.totalFor(before.expression(), next, maxDice));
                } else after = DiceRoller.editDice(before, local, "reroll".equals(operation), maxDice, random, anyDie);
                for (int i : local) report.add(TextCatalog.sharedText("roll.edit.die." + verb, Map.of("index", offset + i + 1,
                        "before", faces.get(i), "after", after.rolls().get(i))));
                // Preserve non-dice adjustments already recorded on this contribution.
                int originalFormulaTotal = DiceRoller.totalFor(before.expression(), before.rolls(), maxDice);
                int difference = after.total() - originalFormulaTotal;
                delta = Math.addExact(delta, difference);
                detail.put("total", Math.addExact(before.total(), difference));
                detail.set("rolls", MAPPER.valueToTree(after.rolls()));
                detail.withArray("notes").addObject().put("label", label)
                        .put("impact", TextCatalog.sharedText("roll.note.dice." + verb, Map.of("before", faces, "after", after.rolls())));
                for (int i = 0; i < faces.size(); i++)
                    roll.withArray("rolls").set(offset + i, MAPPER.getNodeFactory().numberNode(after.rolls().get(i)));
                changed += local.size();
            }
            offset += faces.size();
        }
        if (changed != chosen.size()) throw new IllegalArgumentException("Some selected dice are no longer available.");
        return delta;
    }
}
