package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.online.text.TextCatalog;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parses and rolls expressions such as {@code 2d6+3}, {@code d20+1d4-2}, or {@code 4d6kh3+6}. */
public final class DiceRoller {
    public record Result(String expression, List<Integer> rolls, int total) {
    }

    public record Contribution(String label, String expression) {
    }

    public record Detail(String label, String expression, List<Integer> rolls, int total,
                         JsonNode rollSource) {
        public Detail(String label, String expression, List<Integer> rolls, int total) {
            this(label, expression, rolls, total, null);
        }
    }

    private record Keep(int offset, int count, int kept, boolean low) {
        /** Indices of the dice dropped by this keep term. */
        List<Integer> dropped(List<Integer> rolls) {
            List<Integer> indices = new ArrayList<>();
            for (int i = offset; i < offset + count; i++) indices.add(i);
            Comparator<Integer> byValue = Comparator.comparingInt(i -> Math.abs(rolls.get(i)));
            indices.sort(low ? byValue.reversed() : byValue);
            return indices.subList(0, count - kept);
        }
    }

    private record Terms(List<Integer> dice, int modifier, List<Keep> keeps, int multiplier) {
    }

    private static final Pattern TERM = Pattern.compile("([+-]?)(?:(\\d*)d(\\d+)(?:k[hl](\\d+))?|(\\d+))");
    private static final int MAX_SIDES = 1000;

    private DiceRoller() {
    }

    /** @throws IllegalArgumentException when the expression is invalid or exceeds {@code maxDice} dice */
    public static Result roll(String expression, int maxDice, Random random) {
        String cleaned = expression == null ? "" : expression.trim().toLowerCase(Locale.ROOT).replace(" ", "");
        if (cleaned.startsWith("/roll")) {
            cleaned = cleaned.substring(5);
        }
        if (cleaned.isEmpty() || cleaned.length() > 100) {
            throw new IllegalArgumentException("Invalid dice expression");
        }
        Terms terms = terms(cleaned, maxDice);
        List<Integer> rolls = new ArrayList<>();
        for (int die : terms.dice()) {
            int value = Integer.signum(die) * (random.nextInt(Math.abs(die)) + 1);
            rolls.add(value);
        }
        return new Result(cleaned, rolls, total(terms, rolls));
    }

    /** Resolves sheet-provided descriptions using host dice, rejecting a different formula. */
    public static List<Detail> breakdown(Result result, List<Contribution> contributions, int maxDice) {
        Terms expected = terms(result.expression(), maxDice);
        List<Integer> dice = new ArrayList<>();
        List<Keep> keeps = new ArrayList<>();
        List<Detail> details = new ArrayList<>();
        int modifier = 0;
        int index = 0;
        for (Contribution contribution : contributions) {
            Terms part = terms(contribution.expression(), maxDice);
            if (part.multiplier() != expected.multiplier()) {
                throw new IllegalArgumentException("Roll breakdown does not match the damage multiplier");
            }

            for (Keep keep : part.keeps()) {
                keeps.add(new Keep(index + keep.offset(), keep.count(), keep.kept(), keep.low()));
            }
            dice.addAll(part.dice());
            modifier += part.modifier();
            if (index + part.dice().size() > result.rolls().size()) {
                throw new IllegalArgumentException("Roll breakdown does not match the dice expression");
            }
            List<Integer> values = List.copyOf(result.rolls().subList(index, index + part.dice().size()));
            index += values.size();
            details.add(new Detail(contribution.label(), contribution.expression(), values,
                    total(part, values)));
        }
        if (!dice.equals(expected.dice()) || modifier != expected.modifier() || !keeps.equals(expected.keeps())) {
            throw new IllegalArgumentException("Roll breakdown does not match the dice expression");
        }
        return details;
    }

    public static Result maximumOnes(Result result, int maxDice) {
        Terms parsed = terms(result.expression(), maxDice);
        List<Integer> rolls = new ArrayList<>(result.rolls());
        for (int i = 0; i < rolls.size(); i++) {
            if (rolls.get(i) == 1) rolls.set(i, parsed.dice().get(i));
        }

        return new Result(result.expression(), rolls, total(parsed, rolls));
    }

    /** Positive damage dice showing 1 count as {@code value} (Serrated, Self-Correcting). */
    public static Result onesAs(Result result, int value, int maxDice) {
        if (value < 1 || value > MAX_SIDES) throw new IllegalArgumentException("Invalid replacement die value.");
        Terms parsed = terms(result.expression(), maxDice);
        List<Integer> rolls = new ArrayList<>(result.rolls());
        for (int i = 0; i < rolls.size(); i++) {
            if (parsed.dice().get(i) > 0 && rolls.get(i) == 1) rolls.set(i, value);
        }
        return new Result(result.expression(), rolls, total(parsed, rolls));
    }

    /** Kept positive damage dice showing 1 (Rampage rolls an extra die for each). */
    public static int countOnes(Result result, int maxDice) {
        Terms parsed = terms(result.expression(), maxDice);
        boolean[] kept = new boolean[parsed.dice().size()];
        Arrays.fill(kept, true);
        for (Keep keep : parsed.keeps()) {
            for (int i : keep.dropped(result.rolls())) kept[i] = false;
        }
        int count = 0;
        for (int i = 0; i < kept.length; i++)
            if (kept[i] && parsed.dice().get(i) > 0 && result.rolls().get(i) == 1) count++;
        return count;
    }

    /**
     * Extra dice for every positive die showing its maximum face (Brutal). With {@code repeat}, extra dice
     * showing their maximum roll again (Recursive). Returns the extra faces with their die sizes.
     */
    public static List<int[]> explode(Result result, boolean repeat, int maxDice, Random random) {
        Terms parsed = terms(result.expression(), maxDice);
        List<int[]> extra = new ArrayList<>();
        List<Integer> pending = new ArrayList<>();
        for (int i = 0; i < result.rolls().size(); i++) {
            int sides = parsed.dice().get(i);
            if (sides > 1 && result.rolls().get(i) == sides) pending.add(sides);
        }
        int rolled = result.rolls().size();
        // In waves: every die of a wave is rolled before any of them is read (a thrown roll throws a wave at once).
        while (!pending.isEmpty()) {
            List<int[]> wave = new ArrayList<>();
            for (int sides : pending) {
                if (++rolled > maxDice) throw new IllegalArgumentException(TextCatalog.sharedText("damage.error.extraDiceLimit"));
                wave.add(new int[]{sides, random.nextInt(sides) + 1});
            }
            extra.addAll(wave);
            pending = new ArrayList<>();
            if (!repeat) break;
            PhysicalDice.readingFaces(random);
            for (int[] die : wave) if (die[1] == die[0]) pending.add(die[0]);
        }
        return extra;
    }

    /** Per-die bonus for matching kept faces across the whole roll, not separately per contribution. */
    public static List<Integer> matchingDiceBonuses(Result result, int maxDice) {
        Terms parsed = terms(result.expression(), maxDice);
        boolean[] kept = new boolean[result.rolls().size()];
        Arrays.fill(kept, true);
        for (Keep keep : parsed.keeps()) {
            for (int i : keep.dropped(result.rolls())) kept[i] = false;
        }
        Map<Integer, Integer> counts = new HashMap<>();
        for (int i = 0; i < kept.length; i++) {
            int face = result.rolls().get(i);
            if (kept[i] && face > 0) counts.merge(face, 1, Integer::sum);
        }
        List<Integer> bonuses = new ArrayList<>();
        for (int i = 0; i < kept.length; i++) {
            int face = result.rolls().get(i);
            bonuses.add(kept[i] && face > 0 && counts.getOrDefault(face, 0) > 1
                    ? face * (i < parsed.dice().size() ? parsed.multiplier() : 1) : 0);
        }
        return bonuses;
    }

    public static Result rerollBelow(Result result, int threshold, int maxDice, Random random) {
        if (threshold < 1 || threshold > MAX_SIDES) throw new IllegalArgumentException("Invalid reroll threshold.");
        Terms parsed = terms(result.expression(), maxDice);
        List<Integer> rolls = new ArrayList<>(result.rolls());
        int rolled = rolls.size();
        for (int i = 0; i < rolls.size(); i++) {
            int sides = parsed.dice().get(i);
            if (sides > 0 && rolls.get(i) < threshold) {
                if (++rolled > maxDice) throw new IllegalArgumentException(TextCatalog.sharedText("roll.error.rerollLimit"));
                rolls.set(i, random.nextInt(sides) + 1);
            }
        }
        return new Result(result.expression(), rolls, total(parsed, rolls));
    }

    public static int totalFor(String expression, List<Integer> rolls, int maxDice) {
        Terms parsed = terms(expression, maxDice);
        if (parsed.dice().size() != rolls.size())
            throw new IllegalArgumentException("The damage dice no longer match their formula.");
        return total(parsed, rolls);
    }

    /** Signed sides of each die of the expression, in order (negative for subtracted dice). */
    public static List<Integer> sides(String expression, int maxDice) {
        return List.copyOf(terms(expression, maxDice).dice());
    }

    /** Edits selected damage dice without losing keep-highest or whole-roll multipliers. */
    public static Result editDice(Result result, List<Integer> selected, boolean reroll, int maxDice, Random random) {
        return editDice(result, selected, reroll, maxDice, random, false);
    }

    public static Result editDice(Result result, List<Integer> selected, boolean reroll, int maxDice, Random random, boolean anyDie) {
        Terms parsed = terms(result.expression(), maxDice);
        if (parsed.dice().size() != result.rolls().size())
            throw new IllegalArgumentException("The damage dice no longer match their formula.");
        if (selected.isEmpty() || !reroll && selected.size() != 1
                || new HashSet<>(selected).size() != selected.size())
            throw new IllegalArgumentException("Choose " + (reroll ? "one or more distinct dice." : "exactly one die."));
        List<Integer> values = new ArrayList<>(result.rolls());
        for (int index : selected) {
            if (index < 0 || index >= values.size() || parsed.dice().get(index) == 0 || !anyDie && parsed.dice().get(index) < 0)
                throw new IllegalArgumentException("Choose a positive damage die.");
            int sides = parsed.dice().get(index);
            values.set(index, reroll ? (random.nextInt(Math.abs(sides)) + 1) * Integer.signum(sides) : Math.multiplyExact(values.get(index), 2));
        }
        return new Result(result.expression(), values, total(parsed, values));
    }

    public static List<Integer> combo(int sides, int maxDice, Random random) {
        if (!List.of(4, 6, 8, 10, 12).contains(sides)) throw new IllegalArgumentException("Invalid Combo Die.");
        List<Integer> faces = new ArrayList<>();
        int previous = 0;
        while (true) {
            if (faces.size() >= maxDice) throw new IllegalArgumentException(TextCatalog.sharedText("roll.blocked.comboDiceLimit"));
            int face = random.nextInt(sides) + 1;
            faces.add(face);
            if (faces.size() > 1) PhysicalDice.readingFaces(random);
            if (face < previous) return faces;
            previous = face;
        }
    }

    private static int total(Terms terms, List<Integer> rolls) {
        int total = terms.modifier() + rolls.stream().mapToInt(Integer::intValue).sum();
        for (Keep keep : terms.keeps()) {
            List<Integer> values = rolls.subList(keep.offset(), keep.offset() + keep.count());
            int sign = Integer.signum(values.getFirst());
            int discarded = keep.dropped(rolls).stream().mapToInt(i -> Math.abs(rolls.get(i))).sum();
            total -= sign * discarded;
        }
        return total * terms.multiplier();
    }

    /** The number of dice an expression rolls (before any rule rolls more); invalid expressions fail like {@link #roll}. */
    static int diceCount(String expression, int maxDice) {
        return terms(expression, maxDice).dice().size();
    }

    private static Terms terms(String expression, int maxDice) {
        expression = expression == null ? "" : expression.trim().toLowerCase(Locale.ROOT).replace(" ", "");
        if (expression.isEmpty() || expression.length() > 100) {
            throw new IllegalArgumentException("Invalid dice expression");
        }
        int multiplier = 1;
        if (expression.startsWith("(") && expression.endsWith(")*2")) {
            expression = expression.substring(1, expression.length() - 3);
            multiplier = 2;
        }
        Matcher matcher = TERM.matcher(expression);
        int position = 0;
        int total = 0;
        int dice = 0;
        List<Integer> sidesList = new ArrayList<>();
        List<Keep> keeps = new ArrayList<>();
        boolean first = true;
        while (position < expression.length()) {
            if (!matcher.find(position) || matcher.start() != position) {
                throw new IllegalArgumentException("Invalid dice expression");
            }
            String sign = matcher.group(1);
            if (!first && sign.isEmpty()) {
                throw new IllegalArgumentException("Invalid dice expression");
            }
            int factor = "-".equals(sign) ? -1 : 1;
            if (matcher.group(3) != null) {
                int count = matcher.group(2).isEmpty() ? 1 : parse(matcher.group(2));
                int sides = parse(matcher.group(3));
                int kept = matcher.group(4) == null ? count : parse(matcher.group(4));
                if (count < 1 || sides < 1 || sides > MAX_SIDES || kept < 0 || kept > count) {
                    throw new IllegalArgumentException("Invalid dice expression");
                }
                dice += count;
                if (dice > maxDice) {
                    throw new IllegalArgumentException("At most " + maxDice + " dice per roll");
                }
                if (kept < count) {
                    keeps.add(new Keep(sidesList.size(), count, kept, matcher.group(0).contains("kl")));
                }
                for (int i = 0; i < count; i++) {
                    sidesList.add(factor * sides);
                }
            } else {
                total += factor * parse(matcher.group(5));
            }
            first = false;
            position = matcher.end();
        }
        if (first) throw new IllegalArgumentException("Invalid dice expression");
        return new Terms(sidesList, total, keeps, multiplier);
    }

    private static int parse(String digits) {
        if (digits.length() > 6) {
            throw new IllegalArgumentException("Number too large");
        }
        return Integer.parseInt(digits);
    }
}
