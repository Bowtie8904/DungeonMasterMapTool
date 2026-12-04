package dmmt.online.automation;

import dmmt.online.automation.Expressions.Binary;
import dmmt.online.automation.Expressions.Call;
import dmmt.online.automation.Expressions.Conditional;
import dmmt.online.automation.Expressions.Literal;
import dmmt.online.automation.Expressions.Node;
import dmmt.online.automation.Expressions.Reference;
import dmmt.online.automation.Expressions.Unary;

import java.util.List;
import java.util.Set;

/**
 * The host evaluation subset (docs/AUTOMATION_V2_SCHEMA.md, "Host evaluation subset"): the part of the v2 expression
 * language the Online Play host evaluates for rule conditions, passive {@code modify}/{@code grant} values, spend
 * amounts and bounds. Since task R2 it is the whole language except a bare {@code actor} reference (actor handles are
 * only read through their fields): resource and entity handles, {@code event}, {@code candidate} and {@code die} are in
 * it, and a root the host has no value for fails as an unavailable reference, as in evaluate.ts.
 *
 * <p>The check is static and covers the whole expression, including branches that would not be evaluated, so an
 * excluded construct fails before evaluation starts instead of depending on data. Names that are neither in the
 * subset nor excluded here (unknown functions and roots) are left to evaluation, which reports them exactly as
 * evaluate.ts does.
 */
public final class HostSubset {
    private HostSubset() { }

    /**
     * Functions of evaluate.ts the host evaluates. Task R2 added the handle functions ({@code track}, {@code resource},
     * {@code entityStat}) and {@code optionTag}, which fails with evaluate.ts's own error since the host is never a roll owner.
     */
    public static final List<String> FUNCTIONS = List.of("min", "max", "floor", "ceil", "abs", "clamp", "lower",
            "count", "contains", "sum", "anyOf", "allOf", "minOf", "maxOf", "highest", "first", "at", "present", "coalesce",
            "hasFeature", "hasSheetFeature", "hasEffect", "hasCard", "inLoadout", "equipped", "weaponDie", "loadoutCount", "cardCount",
            "track", "resource", "entityStat", "optionTag", "hasPool", "hasEffectTag", "weaponName", "weaponRange",
            "companionAvailable", "companionTraining", "effectState", "effectParam");
    /**
     * Functions of evaluate.ts outside the subset: task I6's ancestry catalog collections, which only the sheet's choices read (the
     * host holds no served-catalog query in its evaluator), and task Z4's {@code rollRecord}, which only the roll owner's after-roll
     * runs read (the host evaluates no posted roll's records).
     */
    public static final List<String> EXCLUDED_FUNCTIONS = List.of("ancestries", "ancestryFeatures", "rollRecord");
    /** Operators of evaluate.ts; all are in the subset. */
    public static final List<String> OPERATORS = List.of("!", "unary -", "unary +", "&&", "||", "==", "!=", "+", "-", "*",
            "/", "%", "<", "<=", ">", ">=", "?:");
    /**
     * Roots a host caller may supply; {@code actor} only with a field path. A root the caller does not supply (for example
     * {@code event} in a passive rule) fails as an unavailable reference, exactly as in evaluate.ts (task R2).
     */
    public static final List<String> ROOTS = List.of("actor", "source", "gm", "character", "params", "resources",
            "state", "modes", "results", "locals", "event", "entities", "candidate", "die");
    /** Roots outside the subset (none since task R2; a bare {@code actor} reference still is). */
    public static final List<String> EXCLUDED_ROOTS = List.of();

    private static final Set<String> EXCLUDED_FUNCTION_SET = Set.copyOf(EXCLUDED_FUNCTIONS);
    private static final Set<String> EXCLUDED_ROOT_SET = Set.copyOf(EXCLUDED_ROOTS);

    /** Throws an {@code unsupported} {@link EvaluationException} at the first excluded construct in source order. */
    public static void check(Node node) {
        check(node, false);
    }

    /**
     * The subset of an effect lifecycle condition (task G3a): as {@link #check(Node)}, but the caller supplies the lifecycle
     * event's data (plain values: numbers, strings, records and arrays) as the {@code event} root.
     */
    public static void checkLifecycle(Node node) {
        check(node, true);
    }

    private static void check(Node node, boolean event) {
        switch (node) {
            case Literal ignored -> { }
            case Reference reference -> {
                String root = reference.path().get(0);
                if (EXCLUDED_ROOT_SET.contains(root) && !(event && root.equals("event"))
                        || root.equals("actor") && reference.path().size() == 1)
                    throw new EvaluationException("unsupported", "Reference \"" + String.join(".", reference.path())
                            + "\" is outside the host evaluation subset", reference.offset());
            }
            case Unary unary -> check(unary.operand(), event);
            case Binary binary -> {
                check(binary.left(), event);
                check(binary.right(), event);
            }
            case Conditional conditional -> {
                check(conditional.condition(), event);
                check(conditional.yes(), event);
                check(conditional.no(), event);
            }
            case Call call -> {
                if (EXCLUDED_FUNCTION_SET.contains(call.name()))
                    throw new EvaluationException("unsupported", "Function \"" + call.name()
                            + "\" is outside the host evaluation subset", call.offset());
                call.args().forEach(argument -> check(argument, event));
            }
        }
    }
}
