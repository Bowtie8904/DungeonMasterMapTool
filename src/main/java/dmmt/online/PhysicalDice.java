package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.online.dice.DiceTable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.function.Function;

/**
 * Which rolls the physical dice tray throws, and resolving them with the faces the tray showed.
 *
 * <p>A roll is thrown when every die its resolution rolls is a tray die ({@link DiceTable#TRAY_SIDES}), it rolls at most
 * {@link DiceTable#MAX_THROW_DICE} and its resolution cannot roll more dice depending on what the dice show (rerolls,
 * exploding dice, bonus dice for ones, Combo Dice). The dice are found by resolving the roll without effect
 * ({@link RollResolver} and {@link DiceRoller} are pure apart from their random source) with a recording random source
 * that shows every die's lowest and then its highest face: both runs must roll the same dice. The real resolution later
 * replays the reported faces through {@link FixedFaces} in the same order.
 */
final class PhysicalDice {
    /** A thrown roll's dice in the order the resolution rolls them, with each die's role ({@code hope}, {@code fear}, {@code other}). */
    record Plan(List<Integer> sides, List<String> roles) {
    }

    private PhysicalDice() {
    }

    /** The plan of a player's roll request (already validated by resolving it), or null when it is rolled instantly. */
    static Plan playerPlan(JsonNode msg, int maxDice) {
        JsonNode rules = msg.path("damageRules");
        JsonNode weapon = rules.path("weaponRules");
        if (rules.has("rerollBelow") || rules.has("comboDie") || weapon.has("explode") || weapon.has("onesBonus")) return null;
        Dry dry = dryRun(random -> new RollResolver(maxDice, random).resolve(msg).result().expression());
        if (dry == null) return null;
        boolean duality = "duality".equals(msg.path("kind").asText("")) && dry.expression.matches(DiceService.DUALITY_EXPRESSION);
        List<String> roles = new ArrayList<>();
        for (int i = 0; i < dry.sides.size(); i++) roles.add(duality && i == 0 ? "hope" : duality && i == 1 ? "fear" : "other");
        return new Plan(dry.sides, roles);
    }

    /** The plan of a DM roll's expression, or null when it is rolled instantly. */
    static Plan dmPlan(String expression, int maxDice) {
        Dry dry = dryRun(random -> DiceRoller.roll(expression, maxDice, random).expression());
        return dry == null ? null : new Plan(dry.sides, Collections.nCopies(dry.sides.size(), "other"));
    }

    private record Dry(List<Integer> sides, String expression) {
    }

    private static Dry dryRun(Function<Random, String> resolve) {
        Recording low = new Recording(false), high = new Recording(true);
        String expression;
        try {
            expression = resolve.apply(low);
            resolve.apply(high);
        } catch (RuntimeException e) {
            return null;
        }
        if (low.bounds.isEmpty() || low.bounds.size() > DiceTable.MAX_THROW_DICE || !low.bounds.equals(high.bounds)
                || !DiceTable.TRAY_SIDES.containsAll(low.bounds)) return null;
        return new Dry(List.copyOf(low.bounds), expression);
    }

    /** Records each die a resolution rolls and shows its lowest (or highest) face. */
    private static final class Recording extends Random {
        final List<Integer> bounds = new ArrayList<>();
        private final boolean highest;

        Recording(boolean highest) {
            this.highest = highest;
        }

        @Override
        public int nextInt(int bound) {
            if (bounds.size() > DiceTable.MAX_THROW_DICE) throw new IllegalStateException("Too many dice for the tray.");
            bounds.add(bound);
            return highest ? bound - 1 : 0;
        }

        @Override
        protected int next(int bits) {
            throw new IllegalStateException("A roll resolution may only roll dice.");
        }
    }

    /** Shows the faces the tray reported, die by die; a resolution that rolls other dice fails. */
    static final class FixedFaces extends Random {
        private final List<Integer> sides;
        private final List<Integer> faces;
        private int next;

        FixedFaces(List<Integer> sides, List<Integer> faces) {
            this.sides = List.copyOf(sides);
            this.faces = List.copyOf(faces);
        }

        @Override
        public int nextInt(int bound) {
            if (next >= faces.size() || sides.get(next) != bound)
                throw new IllegalStateException("The thrown dice do not match the roll.");
            return faces.get(next++) - 1;
        }

        @Override
        protected int next(int bits) {
            throw new IllegalStateException("A roll resolution may only roll dice.");
        }
    }
}
