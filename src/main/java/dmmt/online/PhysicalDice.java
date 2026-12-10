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
 * {@link DiceTable#MAX_THROW_DICE} and its resolution cannot roll more dice depending on what the dice show. The dice are
 * found by resolving the roll without effect ({@link RollResolver} and {@link DiceRoller} are pure apart from their random
 * source) with a recording random source that shows every die's lowest and then its highest face: both runs must roll the
 * same dice. The real resolution later replays the reported faces through {@link FixedFaces} in the same order.
 *
 * <p>A player's roll whose resolution can roll more dice depending on what the dice show ({@link #conditional}: rerolls,
 * exploding dice, bonus dice for ones, Combo Dice) is thrown in stages ({@link #stage}): the resolution runs with the faces
 * thrown so far and rolls every further die with a placeholder face; when it is about to read faces to decide which dice
 * to roll next ({@link #readingFaces}) while placeholder dice are open, those are the next throw. The dice shown are the
 * dice counted: no face is ever chosen for the roller.
 */
final class PhysicalDice {
    /**
     * A thrown roll's dice in the order the resolution rolls them, with each die's role ({@code hope}, {@code fear},
     * {@code other}). {@code faces}: per die, the texts a dice preset prints on its sides instead of the numbers (null for
     * the whole plan, or for a die, when it prints numbers).
     */
    record Plan(List<Integer> sides, List<String> roles, List<List<String>> faces) {
        Plan(List<Integer> sides, List<String> roles) {
            this(sides, roles, null);
        }

        /** This plan with each die printing {@code faces} (one list per die, in order; ignored unless one per die). */
        Plan withFaces(List<List<String>> faces) {
            if (faces == null || faces.size() != sides.size()) return new Plan(sides, roles, null);
            return new Plan(sides, roles, java.util.Collections.unmodifiableList(new java.util.ArrayList<>(faces)));
        }

        /** The texts die {@code index} prints, or null for numbers (or a size that does not match the die). */
        List<String> facesOf(int index) {
            List<String> die = faces == null || index >= faces.size() ? null : faces.get(index);
            return die == null || die.size() != sides.get(index) ? null : die;
        }
    }

    private PhysicalDice() {
    }

    /**
     * A d100 is thrown as at the table: two d10s, a tens die printed 00, 10 .. 90 and a units die printed 0 .. 9, read
     * together (00 and 0 make 100). Every other die is thrown as it is.
     */
    static final int PERCENTILE = 100;
    static final List<String> TENS_FACES = List.of("10", "20", "30", "40", "50", "60", "70", "80", "90", "00");
    static final List<String> UNITS_FACES = List.of("1", "2", "3", "4", "5", "6", "7", "8", "9", "0");

    /** True when every die can be thrown on the tray (a d100 as its two d10s) and the tray dice are not too many. */
    static boolean throwable(List<Integer> sides) {
        if (sides.isEmpty() || trayCount(sides) > DiceTable.MAX_THROW_DICE) return false;
        for (int side : sides) if (side != PERCENTILE && !DiceTable.TRAY_SIDES.contains(side)) return false;
        return true;
    }

    /** How many dice lie on the tray for these dice (a d100 is two). */
    static int trayCount(List<Integer> sides) {
        int count = 0;
        for (int side : sides) count += side == PERCENTILE ? 2 : 1;
        return count;
    }

    /**
     * A plan's dice as they lie on the tray: each d100 becomes its tens and units d10 (in that order, with the d100's role).
     * {@code origin} holds, per tray die, the index of the plan die it belongs to.
     */
    record Tray(Plan plan, List<Integer> origin) {
        /** The plan's faces from the faces the tray dice showed (null stays null: the host rolls). */
        List<Integer> faces(List<Integer> trayFaces, List<Integer> planSides) {
            if (trayFaces == null) return null;
            List<Integer> faces = new ArrayList<>(planSides.size());
            for (int i = 0; i < trayFaces.size(); i++) {
                if (planSides.get(origin.get(i)) != PERCENTILE) {
                    faces.add(trayFaces.get(i));
                    continue;
                }
                int tens = trayFaces.get(i) % 10, units = trayFaces.get(++i) % 10;
                int value = tens * 10 + units;
                faces.add(value == 0 ? PERCENTILE : value);
            }
            return faces;
        }
    }

    /** The dice of {@code plan} as thrown on the tray ({@link Tray}). */
    static Tray onTray(Plan plan) {
        List<Integer> sides = new ArrayList<>();
        List<String> roles = new ArrayList<>();
        List<List<String>> faces = new ArrayList<>();
        List<Integer> origin = new ArrayList<>();
        for (int i = 0; i < plan.sides().size(); i++) {
            String role = plan.roles().get(i);
            if (plan.sides().get(i) == PERCENTILE) {
                sides.add(10);
                sides.add(10);
                roles.add(role);
                roles.add(role);
                faces.add(TENS_FACES);
                faces.add(UNITS_FACES);
                origin.add(i);
                origin.add(i);
            } else {
                sides.add(plan.sides().get(i));
                roles.add(role);
                faces.add(plan.facesOf(i));
                origin.add(i);
            }
        }
        return new Tray(new Plan(List.copyOf(sides), List.copyOf(roles)).withFaces(faces), List.copyOf(origin));
    }

    /** The plan of a player's roll request (already validated by resolving it), or null when it is rolled instantly. */
    static Plan playerPlan(JsonNode msg, int maxDice) {
        if (conditional(msg)) return null;
        Dry dry = dryRun(random -> new RollResolver(maxDice, random).resolve(msg).result().expression());
        if (dry == null) return null;
        boolean duality = "duality".equals(msg.path("kind").asText("")) && dry.expression.matches(DiceService.DUALITY_EXPRESSION);
        List<String> roles = new ArrayList<>();
        for (int i = 0; i < dry.sides.size(); i++) roles.add(duality && i == 0 ? "hope" : duality && i == 1 ? "fear" : "other");
        return new Plan(dry.sides, roles);
    }

    /** True when the roll request's resolution can roll more dice depending on what earlier dice show: it is thrown in stages. */
    static boolean conditional(JsonNode msg) {
        JsonNode rules = msg.path("damageRules");
        JsonNode weapon = rules.path("weaponRules");
        return rules.has("rerollBelow") || rules.has("comboDie") || weapon.has("explode") || weapon.has("onesBonus");
    }

    /** A stage of a roll thrown in stages: its resolution once every die it rolls was thrown, else the dice to throw next. */
    record Stage(RollResolver.ResolvedDice resolved, List<Integer> next) {
    }

    /**
     * Resolves a roll request with the faces thrown so far ({@code sides} and {@code faces}, in rolling order; empty before
     * the first throw). Faces that do not fit the roll fail with {@link IllegalStateException}, an invalid request with
     * {@link IllegalArgumentException}.
     */
    static Stage stage(JsonNode msg, int maxDice, List<Integer> sides, List<Integer> faces) {
        Staged random = new Staged(sides, faces);
        RollResolver.ResolvedDice resolved;
        try {
            resolved = new RollResolver(maxDice, random).resolve(msg);
        } catch (MoreDice more) {
            return new Stage(null, more.sides);
        }
        if (!random.open.isEmpty()) return new Stage(null, List.copyOf(random.open));
        if (random.next < random.faces.size()) throw new IllegalStateException("The thrown dice do not match the roll.");
        return new Stage(resolved, List.of());
    }

    /**
     * A resolution is about to read the faces it rolled to decide which dice to roll next. Resolved in stages
     * ({@link #stage}), the dice that still show a placeholder are thrown first; any other random source rolls on.
     */
    static void readingFaces(Random random) {
        if (random instanceof Staged staged && !staged.open.isEmpty()) throw new MoreDice(List.copyOf(staged.open));
    }

    /** Stops a staged resolution: these dice must be thrown before it can go on. */
    private static final class MoreDice extends RuntimeException {
        final List<Integer> sides;

        MoreDice(List<Integer> sides) {
            super(null, null, false, false);
            this.sides = sides;
        }
    }

    /** Shows the faces thrown so far, die by die, then the lowest face of every further die, which stays open. */
    private static final class Staged extends Random {
        private final List<Integer> sides;
        private final List<Integer> faces;
        private final List<Integer> open = new ArrayList<>();
        private int next;

        Staged(List<Integer> sides, List<Integer> faces) {
            this.sides = List.copyOf(sides);
            this.faces = List.copyOf(faces);
        }

        @Override
        public int nextInt(int bound) {
            if (next < faces.size()) {
                if (sides.get(next) != bound) throw new IllegalStateException("The thrown dice do not match the roll.");
                return faces.get(next++) - 1;
            }
            open.add(bound);
            return 0;
        }

        @Override
        protected int next(int bits) {
            throw new IllegalStateException("A roll resolution may only roll dice.");
        }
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
        if (!low.bounds.equals(high.bounds) || !throwable(low.bounds)) return null;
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

    /**
     * The dice a host action rolls, found by running it without effect ({@code dryRun} must change nothing it keeps) with a
     * random source that records each die and shows its lowest face. Not limited to tray dice: {@link DiceThrowService#throwDice}
     * rolls dice it cannot throw at once.
     */
    static List<Integer> sides(java.util.function.Consumer<Random> dryRun) {
        Sides sides = new Sides();
        dryRun.accept(sides);
        return List.copyOf(sides.bounds);
    }

    /** Records each die a dry run rolls and shows its lowest face. */
    private static final class Sides extends Random {
        final List<Integer> bounds = new ArrayList<>();

        @Override
        public int nextInt(int bound) {
            bounds.add(bound);
            return 0;
        }

        @Override
        protected int next(int bits) {
            throw new IllegalStateException("A host action may only roll dice.");
        }
    }

    /**
     * Hands out the faces of a host action's thrown dice, die by die. The action runs again after the dice stopped; when the
     * state it reads changed meanwhile and it rolls other dice than were thrown, those and the rest come from {@code host}.
     */
    static final class Thrown extends Random {
        private final List<Integer> sides;
        private final List<Integer> faces;
        private final Random host;
        private int next;
        private boolean diverged;

        Thrown(List<Integer> sides, List<Integer> faces, Random host) {
            this.sides = List.copyOf(sides);
            this.faces = List.copyOf(faces);
            this.host = host;
        }

        @Override
        public int nextInt(int bound) {
            if (!diverged && next < faces.size() && sides.get(next) == bound) return faces.get(next++) - 1;
            diverged = true;
            return host.nextInt(bound);
        }

        @Override
        protected int next(int bits) {
            throw new IllegalStateException("A host action may only roll dice.");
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
