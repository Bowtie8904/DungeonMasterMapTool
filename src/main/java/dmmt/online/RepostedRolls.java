package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Multi-target dice (task H1, the automation v2 {@code repostRoll} step): a roll in chat posted again as a new roll without some
 * of its dice, as v1's Deathrun reused its first weapon damage roll for each further target. No die is rolled: the new roll
 * keeps every other face, entry, tag and identity of the roll it copies. Used by {@link AutomationBatch}; the browser chooses
 * the dice (client-trusted, like every roll operation of a batch).
 */
final class RepostedRolls {
    private RepostedRolls() { }

    /** A signed dice term ({@code +2d8}, {@code 3d6kh2}) or a constant. */
    private static final Pattern TERM = Pattern.compile("([+-]?)(?:(\\d*)d(\\d+)(?:(k[hl])(\\d+))?|(\\d+))", Pattern.CASE_INSENSITIVE);
    private static final Pattern DOUBLED = Pattern.compile("^\\((.*)\\)\\*2$");

    /**
     * The new roll message: a copy of {@code roll} without the dice at {@code positions}. A position below the number of faces
     * is an index into {@code rolls}; position {@code faces + k} is the k-th die a feature maximized in an option-tagged entry
     * ({@code maximized}, in breakdown order), which counts as a kept die at its maximum. Each removed die must count toward the
     * total (a kept die of a dice term that is added, not a Combo Strike die or a Help Ally pool). An entry that loses a die keeps
     * only its remaining kept dice, as plain dice per term ({@code 4d8kh3} without one kept die is {@code 2d8}), and its other
     * constants, as v1's Deathrun rebuilt its weapon pool. The total loses the removed faces (twice for a doubled entry, and a
     * feature's dice-less doubling entry shrinks with them, as v1). The copy has no id, time, claims, reward or outcome;
     * {@code label} (if given) replaces its label and {@code consequence} (if given, {@code {result}} replaced by the new total) is
     * its feature line under {@code sourceName}.
     */
    static ObjectNode repost(ObjectNode roll, List<Integer> positions, String label, String consequence, String sourceName, int maxDice) {
        if ("duality".equals(roll.path("kind").asText()))
            throw new IllegalArgumentException("A roll with Duality dice cannot be posted again without some of its dice.");
        JsonNode faces = roll.path("rolls");
        int maximizedDice = maximizedCount(roll);
        Set<Integer> removed = new HashSet<>();
        for (int position : positions)
            if (position < 0 || position >= faces.size() + maximizedDice || !removed.add(position))
                throw new IllegalArgumentException("Choose distinct dice of the roll in chat.");
        if (removed.isEmpty()) throw new IllegalArgumentException("Choose dice of the roll in chat.");
        ObjectNode copy = roll.deepCopy();
        ArrayNode breakdown = copy.withArray("breakdown");
        ArrayNode allFaces = copy.putArray("rolls");
        String expression = roll.path("expression").asText();
        int delta = 0;
        int offset = 0, extra = faces.size();
        for (JsonNode raw : breakdown) {
            ObjectNode entry = (ObjectNode) raw;
            JsonNode entryFaces = entry.path("rolls");
            List<Integer> local = new ArrayList<>();
            for (int i = 0; i < entryFaces.size(); i++) if (removed.contains(offset + i)) local.add(i);
            List<Integer> maximized = maximized(entry);
            List<Integer> lostMaximized = new ArrayList<>();
            for (int k = 0; k < maximized.size(); k++) if (removed.contains(extra + k)) lostMaximized.add(k);
            extra += maximized.size();
            if (local.isEmpty() && lostMaximized.isEmpty()) {
                entryFaces.forEach(allFaces::add);
                offset += entryFaces.size();
                continue;
            }
            if (entry.path("label").asText().startsWith("Combo Strike")) throw new IllegalArgumentException("Combo Dice cannot be removed.");
            if (entry.has("dropped")) throw new IllegalArgumentException("Help Ally dice cannot be removed.");
            String before = entry.path("expression").asText();
            List<Integer> lostSides = new ArrayList<>();
            for (int k : lostMaximized) lostSides.add(maximized.get(k));
            Removal removal = remove(before, entryFaces, local, lostSides);
            int previous = DiceRoller.totalFor(before, toList(entryFaces), maxDice);
            int next = DiceRoller.totalFor(removal.expression(), removal.faces(), maxDice);
            delta = Math.addExact(delta, next - previous);
            entry.put("total", Math.addExact(entry.path("total").asInt(), next - previous));
            entry.put("expression", removal.expression());
            ArrayNode kept = entry.putArray("rolls");
            removal.faces().forEach(kept::add);
            removal.faces().forEach(allFaces::add);
            if (!lostMaximized.isEmpty()) {
                List<Integer> left = new ArrayList<>(maximized);
                for (int k = lostMaximized.size() - 1; k >= 0; k--) left.remove((int) lostMaximized.get(k));
                if (left.isEmpty()) entry.remove("maximized");
                else left.forEach(entry.putArray("maximized")::add);
            }
            String search = unwrapped(before), replacement = unwrapped(removal.expression());
            int at = expression.indexOf(search);
            if (at < 0) throw new IllegalArgumentException("The roll in chat no longer matches its dice.");
            expression = expression.substring(0, at) + replacement + expression.substring(at + search.length());
            offset += entryFaces.size();
        }
        for (int i = offset; i < faces.size(); i++) {
            if (removed.contains(i)) throw new IllegalArgumentException("That die does not belong to an entry of the roll in chat.");
            allFaces.add(faces.get(i));
        }
        delta = PostedRollEdits.doubleIntoDoublingEntry(copy, delta);
        int total = Math.addExact(roll.path("total").asInt(), delta);
        copy.put("total", total).put("expression", expression);
        for (String field : List.of("id", "ts", "featureUses", "rewardClaimed", "outcome", "ref", "featureRoll", "deathrun"))
            copy.remove(field);
        if (label != null) copy.put("label", label);
        if (consequence != null)
            copy.putObject("featureRoll").put("name", sourceName).put("result", total)
                    .put("consequence", TextTemplates.format(consequence, java.util.Map.of("result", total)));
        return copy;
    }

    /** The maximized dice of an option-tagged entry (task H1), as the browser lists them in {@code event.roll.dice}. */
    private static List<Integer> maximized(JsonNode entry) {
        List<Integer> out = new ArrayList<>();
        if (!entry.path("option").isTextual()) return out;
        for (JsonNode sides : entry.path("maximized"))
            if (sides.isInt() && sides.asInt() >= 2 && sides.asInt() <= 1000) out.add(sides.asInt());
        return out;
    }

    /** How many maximized dice the roll's option-tagged entries hold; they are addressed after its faces. */
    static int maximizedCount(JsonNode roll) {
        int count = 0;
        for (JsonNode entry : roll.path("breakdown")) count += maximized(entry).size();
        return count;
    }

    private record Removal(String expression, List<Integer> faces) { }

    /**
     * One entry's expression and faces without the faces at {@code local} (indexes into the entry's faces) and one constant per
     * removed maximized die ({@code lostSides}): every added dice term keeps only its remaining kept dice, as plain dice.
     */
    private static Removal remove(String expression, JsonNode faces, List<Integer> local, List<Integer> lostSides) {
        Matcher doubled = DOUBLED.matcher(expression.replace(" ", ""));
        boolean wrapped = doubled.matches();
        String body = wrapped ? doubled.group(1) : expression.replace(" ", "");
        Matcher term = TERM.matcher(body);
        int position = 0, face = 0;
        List<String[]> terms = new ArrayList<>();
        List<Integer> kept = new ArrayList<>();
        Set<Integer> removing = new HashSet<>(local);
        while (position < body.length()) {
            if (!term.find(position) || term.start() != position)
                throw new IllegalArgumentException("The roll in chat cannot be posted again without dice.");
            position = term.end();
            String sign = term.group(1);
            if (term.group(3) == null) {
                terms.add(new String[] {sign, term.group(6)});
                continue;
            }
            int count = term.group(2).isEmpty() ? 1 : Integer.parseInt(term.group(2));
            List<Integer> indexes = new ArrayList<>();
            for (int i = 0; i < count; i++) indexes.add(face + i);
            face += count;
            if (indexes.getLast() >= faces.size()) throw new IllegalArgumentException("The roll in chat no longer matches its dice.");
            if ("-".equals(sign)) {
                if (indexes.stream().anyMatch(removing::contains)) throw new IllegalArgumentException("A subtracted die cannot be removed.");
                terms.add(new String[] {sign, term.group(0).substring(1)});
                indexes.forEach(i -> kept.add(faces.get(i).asInt()));
                continue;
            }
            Set<Integer> counted = keptIndexes(indexes, faces, term.group(4), term.group(5));
            for (int i : indexes) if (removing.contains(i) && !counted.contains(i))
                throw new IllegalArgumentException("Only dice that count toward the roll can be removed.");
            List<Integer> remaining = new ArrayList<>();
            for (int i : indexes) if (counted.contains(i) && !removing.contains(i)) remaining.add(faces.get(i).asInt());
            if (!remaining.isEmpty()) terms.add(new String[] {sign, remaining.size() + "d" + term.group(3)});
            kept.addAll(remaining);
        }
        if (face != faces.size()) throw new IllegalArgumentException("The roll in chat no longer matches its dice.");
        for (int sides : lostSides) {
            int at = -1;
            for (int t = terms.size() - 1; t >= 0 && at < 0; t--)
                if (!"-".equals(terms.get(t)[0]) && terms.get(t)[1].equals(String.valueOf(sides))) at = t;
            if (at < 0) throw new IllegalArgumentException("The roll in chat no longer matches its maximized dice.");
            terms.remove(at);
        }
        StringBuilder out = new StringBuilder();
        for (String[] item : terms) append(out, item[0], item[1]);
        if (out.isEmpty()) throw new IllegalArgumentException("An entry of the roll in chat cannot lose all of its dice.");
        String result = out.toString();
        return new Removal(wrapped ? "(" + result + ")*2" : result, kept);
    }

    private static void append(StringBuilder out, String sign, String term) {
        if (out.isEmpty()) out.append("-".equals(sign) ? "-" : "").append(term);
        else out.append("-".equals(sign) ? "-" : "+").append(term);
    }

    /**
     * The dice of a term that count: all, or the highest/lowest {@code keep}; a tie keeps the earlier die, as the browser's
     * {@code keptRolls} reads the roll ({@code event.roll.dice[].kept}).
     */
    private static Set<Integer> keptIndexes(List<Integer> indexes, JsonNode faces, String rule, String keep) {
        if (rule == null) return new HashSet<>(indexes);
        List<Integer> order = new ArrayList<>(indexes);
        Comparator<Integer> byFace = Comparator.comparingInt(i -> Math.abs(faces.get(i).asInt()));
        order.sort(("kl".equalsIgnoreCase(rule) ? byFace : byFace.reversed()).thenComparing(Comparator.naturalOrder()));
        return new HashSet<>(order.subList(0, Math.min(Integer.parseInt(keep), order.size())));
    }

    private static String unwrapped(String expression) {
        Matcher doubled = DOUBLED.matcher(expression);
        return doubled.matches() ? doubled.group(1) : expression;
    }

    private static List<Integer> toList(JsonNode faces) {
        List<Integer> out = new ArrayList<>();
        faces.forEach(face -> out.add(face.asInt()));
        return out;
    }
}
