package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.online.automation.Expressions.Binary;
import dmmt.online.automation.Expressions.Call;
import dmmt.online.automation.Expressions.Conditional;
import dmmt.online.automation.Expressions.ExpressionException;
import dmmt.online.automation.Expressions.Literal;
import dmmt.online.automation.Expressions.Node;
import dmmt.online.automation.Expressions.Reference;
import dmmt.online.automation.Expressions.Unary;
import dmmt.online.automation.HostValues.ActorHandle;
import dmmt.online.automation.HostValues.Fields;
import dmmt.online.automation.HostValues.Opt;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Host evaluator for the v2 expression subset ({@link HostSubset}); a port of {@code evaluate} and
 * {@code evaluateValue} in web/src/automation-v2/evaluate.ts with identical results, error codes and messages for
 * every expression in the subset (asserted by the shared evaluation-conformance.json fixture). An expression outside
 * the subset fails with an {@code unsupported} error before evaluation; nothing evaluates to a default.
 *
 * <p>Numbers are IEEE doubles exactly as in JavaScript: there is no integer type, {@code /} is real division,
 * {@code %} is the remainder with the dividend's sign, nonfinite results and division by zero fail, and the negative
 * zero results of unary minus and {@code ceil} are normalized to zero like the TypeScript code does.
 */
public final class HostEvaluator {
    /** Largest runtime collection ({@code MAX_RUNTIME_ITEMS}). */
    public static final int MAX_RUNTIME_ITEMS = 1000;
    private static final Map<String, Node> PARSED = new ConcurrentHashMap<>();

    private HostEvaluator() { }

    /** Parses an expression; a syntax error becomes an {@code expression} error, as {@code parse()} does. */
    public static Node parse(String text) {
        Node cached = PARSED.get(text);
        if (cached != null) return cached;
        Node node;
        try {
            node = Expressions.parse(text);
        } catch (ExpressionException e) {
            throw new EvaluationException("expression", e.getMessage());
        }
        if (PARSED.size() >= 4096) PARSED.clear();
        PARSED.put(text, node);
        return node;
    }

    /** Parses, checks the subset and evaluates an expression. */
    public static Object evaluate(String text, HostEnv env) {
        return evaluate(parse(text), env);
    }

    /** Checks the subset and evaluates a parsed expression. */
    public static Object evaluate(Node node, HostEnv env) {
        HostSubset.check(node);
        return new Evaluation(env).value(node);
    }

    /**
     * Evaluates an effect lifecycle condition (task G3a: an effect's {@code while}, an end condition's {@code when}, a
     * resource's {@code while}): a boolean or one {@code {expr}} in the lifecycle subset, which also reads the {@code event}
     * root the caller supplies ({@link HostSubset#checkLifecycle}).
     */
    public static boolean evaluateLifecycleCondition(JsonNode value, HostEnv env) {
        if (value.isBoolean()) return value.booleanValue();
        JsonNode text = value.isObject() && value.size() == 1 ? value.get("expr") : null;
        if (text == null || !text.isTextual())
            throw new EvaluationException("expression", "A condition must be a boolean or exactly {\"expr\": \"<text>\"}");
        Node node = parse(text.textValue());
        HostSubset.checkLifecycle(node);
        return bool(new Evaluation(env).value(node), "Condition");
    }

    /**
     * Evaluates catalog step data ({@code evaluateValue} without a declared type): literals are data, {@code {expr}}
     * is an expression and other objects are records. Every expression in the value is checked against the subset
     * before any of it is evaluated, so an out-of-subset expression is reported even when an earlier field would fail.
     */
    public static Object evaluateValue(JsonNode value, HostEnv env) {
        checkValue(value);
        return evaluateChecked(value, env);
    }

    /**
     * Throws {@code unsupported} for the first out-of-subset expression in step data. Expressions that do not parse
     * are left to evaluation, which reports them in evaluation order exactly as evaluate.ts does.
     */
    public static void checkValue(JsonNode value) {
        if (value.isArray()) {
            for (JsonNode item : value) checkValue(item);
        } else if (value.isObject()) {
            JsonNode text = value.get("expr");
            if (text != null && text.isTextual()) {
                Node node;
                try {
                    node = parse(text.textValue());
                } catch (EvaluationException e) {
                    return;
                }
                HostSubset.check(node);
            } else {
                for (String key : Js.keys(value)) checkValue(value.get(key));
            }
        }
    }

    private static Object evaluateChecked(JsonNode value, HostEnv env) {
        if (value.isNumber()) {
            double number = value.doubleValue();
            if (!Double.isFinite(number)) throw new EvaluationException("number", "Numbers must be finite");
            return number;
        }
        if (value.isTextual()) return value.textValue();
        if (value.isBoolean()) return value.booleanValue();
        if (value.isArray()) {
            if (value.size() > MAX_RUNTIME_ITEMS)
                throw new EvaluationException("limit", "Collection has " + value.size() + " items; at most " + MAX_RUNTIME_ITEMS + " are allowed");
            List<Object> items = new ArrayList<>();
            for (JsonNode item : value) items.add(evaluateChecked(item, env));
            return Collections.unmodifiableList(items);
        }
        if (!value.isObject()) throw new EvaluationException("value", "Malformed value " + Js.stringify(value));
        if (value.has("expr")) {
            JsonNode text = value.get("expr");
            if (!text.isTextual() || value.size() != 1)
                throw new EvaluationException("expression", "An expression must be exactly {\"expr\": \"<text>\"}");
            return evaluate(text.textValue(), env);
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        for (String key : Js.keys(value)) fields.put(key, evaluateChecked(value.get(key), env));
        return HostValues.record(fields);
    }

    /** A required finite number, for host callers that read a numeric result ({@code adapt(value, 'number')}). */
    public static double number(Object value, String where) {
        if (value instanceof Double number && Double.isFinite(number)) return number;
        throw new EvaluationException("type", where + ": expected a finite number, got " + HostValues.describe(value));
    }

    /** A required boolean, for host callers that read a condition ({@code adapt(value, 'boolean')}). */
    public static boolean bool(Object value, String where) {
        if (value instanceof Boolean bool) return bool;
        throw new EvaluationException("type", where + ": expected a boolean, got " + HostValues.describe(value));
    }

    /** {@code equal()} in evaluate.ts for subset values: scalars only. */
    static boolean equal(Object left, Object right) {
        if (left instanceof Double || left instanceof String || left instanceof Boolean) {
            if (right == null || right.getClass() != left.getClass())
                throw new EvaluationException("type", "Cannot compare " + HostValues.describe(left) + " with " + HostValues.describe(right));
            return left instanceof Double l ? l.doubleValue() == (Double) right : left.equals(right);
        }
        if (left instanceof ActorHandle)
            throw new EvaluationException("unsupported", "Comparing actor handles is outside the host evaluation subset");
        // Task R2: resource and entity handles compare by identity, as in evaluate.ts.
        if (left instanceof HostValues.ResourceHandle resource) {
            if (!(right instanceof HostValues.ResourceHandle other)) throw mismatch(left, right);
            return resource.equals(other);
        }
        if (left instanceof HostValues.EntityHandle entity) {
            if (!(right instanceof HostValues.EntityHandle other)) throw mismatch(left, right);
            return entity.equals(other);
        }
        throw new EvaluationException("type", "Equality requires scalar values or identity handles, not " + HostValues.describe(left));
    }

    private static EvaluationException mismatch(Object left, Object right) {
        return new EvaluationException("type", "Cannot compare " + HostValues.describe(left) + " with " + HostValues.describe(right));
    }

    /** Core track names ({@code TRACKS} in schema.ts). */
    private static final java.util.Set<String> TRACKS = java.util.Set.of("hp", "stress", "hope", "armor", "scars", "permanentHp", "gold",
            "companionStress");

    private record Evaluation(HostEnv env) {
        private static EvaluationException fail(String code, String message, Node at) {
            return new EvaluationException(code, message, at.offset());
        }

        private double number(Node child) {
            Object result = value(child);
            if (result instanceof Double number && Double.isFinite(number)) return number;
            throw fail("type", "Expected a finite number, got " + HostValues.describe(result), child);
        }

        private boolean bool(Node child) {
            Object result = value(child);
            if (result instanceof Boolean bool) return bool;
            throw fail("type", "Expected a boolean, got " + HostValues.describe(result), child);
        }

        private String string(Node child) {
            Object result = value(child);
            if (result instanceof String text) return text;
            throw fail("type", "Expected a string, got " + HostValues.describe(result), child);
        }

        private List<?> array(Node child) {
            Object result = value(child);
            if (!(result instanceof List<?> items)) throw fail("type", "Expected an array, got " + HostValues.describe(result), child);
            if (items.size() > MAX_RUNTIME_ITEMS)
                throw fail("limit", "Collection has " + items.size() + " items; at most " + MAX_RUNTIME_ITEMS + " are allowed", child);
            return items;
        }

        private Opt optional(Node child) {
            Object result = value(child);
            if (result instanceof Opt opt) return opt;
            throw fail("type", "Expected an optional value, got " + HostValues.describe(result), child);
        }

        private static double finite(double result, Node at) {
            if (Double.isFinite(result)) return result;
            throw fail("number", "Calculation produced a nonfinite number", at);
        }

        private static double[] numbers(List<?> items, Node at) {
            double[] out = new double[items.size()];
            for (int i = 0; i < out.length; i++) {
                if (!(items.get(i) instanceof Double number) || !Double.isFinite(number))
                    throw fail("type", "Element " + i + " must be a number, got " + HostValues.describe(items.get(i)), at);
                out[i] = number;
            }
            return out;
        }

        private static boolean[] booleans(List<?> items, Node at) {
            boolean[] out = new boolean[items.size()];
            for (int i = 0; i < out.length; i++) {
                if (!(items.get(i) instanceof Boolean bool))
                    throw fail("type", "Element " + i + " must be a boolean, got " + HostValues.describe(items.get(i)), at);
                out[i] = bool;
            }
            return out;
        }

        private static void arity(Call node, int minimum, int maximum) {
            if (node.args().size() < minimum || node.args().size() > maximum)
                throw fail("arity", node.name() + " expects " + (minimum == maximum ? String.valueOf(minimum) : minimum + "-" + maximum)
                        + " arguments", node);
        }

        private Fields fieldsOf(Object value) {
            if (value instanceof Fields fields) return fields;
            if (value instanceof ActorHandle) return env.actor().fields();
            if (value instanceof HostValues.ResourceHandle resource) return HostValues.record(Map.of("id", resource.id()));
            if (value instanceof HostValues.EntityHandle entity) {
                Fields saved = env.entity(entity);
                Map<String, Object> out = new LinkedHashMap<>();
                for (String key : List.of("id", "kind", "name")) out.put(key, saved.get(key));
                return HostValues.record(out);
            }
            return null;
        }

        Object value(Node node) {
            return switch (node) {
                case Literal literal -> literal.value();
                case Reference reference -> reference(reference);
                case Unary unary -> switch (unary.operator()) {
                    case "!" -> !bool(unary.operand());
                    case "-" -> {
                        double result = finite(-number(unary.operand()), node);
                        yield result == 0 ? 0.0 : result;
                    }
                    case "+" -> number(unary.operand());
                    default -> throw fail("operator", "Unsupported operator \"" + unary.operator() + "\"", node);
                };
                case Binary binary -> binary(binary);
                case Conditional conditional -> bool(conditional.condition()) ? value(conditional.yes()) : value(conditional.no());
                case Call call -> call(call);
            };
        }

        private Object reference(Reference node) {
            String root = node.path().get(0);
            Object current = root.equals("actor") ? (env.actor() == null ? null : ActorHandle.INSTANCE) : env.root(root);
            if (current != null) current = HostValues.normalize(current, root);
            String name = String.join(".", node.path());
            if (current == null) throw fail("reference", "Unknown or unavailable reference \"" + name + "\"", node);
            for (String key : node.path().subList(1, node.path().size())) {
                Fields fields = fieldsOf(current);
                if (fields == null || !fields.has(key)) throw fail("reference", "Unknown or unavailable reference \"" + name + "\"", node);
                current = fields.get(key);
            }
            return current;
        }

        private Object binary(Binary node) {
            String operator = node.operator();
            if (operator.equals("&&")) return bool(node.left()) && bool(node.right());
            if (operator.equals("||")) return bool(node.left()) || bool(node.right());
            if (operator.equals("==") || operator.equals("!=")) {
                boolean result = equal(value(node.left()), value(node.right()));
                return operator.equals("==") == result;
            }
            double left = number(node.left());
            double right = number(node.right());
            return switch (operator) {
                case "+" -> finite(left + right, node);
                case "-" -> finite(left - right, node);
                case "*" -> finite(left * right, node);
                case "/", "%" -> {
                    if (right == 0) throw fail("number", "Division by zero", node.right());
                    yield finite(operator.equals("/") ? left / right : left % right, node);
                }
                case "<" -> left < right;
                case "<=" -> left <= right;
                case ">" -> left > right;
                case ">=" -> left >= right;
                default -> throw fail("operator", "Unsupported operator \"" + operator + "\"", node);
            };
        }

        private Object call(Call node) {
            List<Node> args = node.args();
            SheetQueries queries = env.queries();
            switch (node.name()) {
                case "min", "max" -> {
                    arity(node, 2, 16);
                    double result = number(args.get(0));
                    for (Node arg : args.subList(1, args.size()))
                        result = node.name().equals("min") ? Math.min(result, number(arg)) : Math.max(result, number(arg));
                    return result;
                }
                case "floor" -> {
                    arity(node, 1, 1);
                    return Math.floor(number(args.get(0)));
                }
                case "ceil" -> {
                    arity(node, 1, 1);
                    double result = Math.ceil(number(args.get(0)));
                    return result == 0 ? 0.0 : result;
                }
                case "abs" -> {
                    arity(node, 1, 1);
                    return Math.abs(number(args.get(0)));
                }
                case "lower" -> {
                    arity(node, 1, 1);
                    return string(args.get(0)).toLowerCase(Locale.ROOT);
                }
                case "clamp" -> {
                    arity(node, 3, 3);
                    double subject = number(args.get(0));
                    double low = number(args.get(1));
                    double high = number(args.get(2));
                    if (low > high)
                        throw fail("range", "clamp range is invalid: minimum " + HostValues.numberText(low) + " exceeds maximum "
                                + HostValues.numberText(high), node);
                    return Math.min(high, Math.max(low, subject));
                }
                case "hasFeature" -> {
                    arity(node, 1, 1);
                    return queries.hasFeature(string(args.get(0)));
                }
                case "hasSheetFeature" -> {
                    arity(node, 1, 1);
                    return queries.hasSheetFeature(string(args.get(0)));
                }
                case "hasEffect" -> {
                    arity(node, 1, 2);
                    return queries.hasEffect(string(args.get(0)), args.size() > 1 ? bool(args.get(1)) : true);
                }
                case "hasCard" -> {
                    arity(node, 1, 1);
                    return queries.hasCard(string(args.get(0)));
                }
                case "inLoadout" -> {
                    arity(node, 1, 1);
                    return queries.inLoadout(string(args.get(0)));
                }
                case "loadoutCount" -> {
                    arity(node, 1, 1);
                    return queries.loadoutCount(string(args.get(0)));
                }
                case "hasPool" -> {
                    arity(node, 1, 1);
                    return queries.hasPool(string(args.get(0)));
                }
                case "weaponDie" -> {
                    arity(node, 1, 1);
                    String slot = string(args.get(0));
                    if (!slot.equals("primary") && !slot.equals("secondary"))
                        throw fail("value", "weaponDie requires \"primary\" or \"secondary\", not \"" + slot + "\"", args.get(0));
                    return queries.weaponDie(slot);
                }
                case "weaponName", "weaponRange" -> {
                    // Task I7: the active weapon's name or range text, absent while the slot is empty.
                    arity(node, 1, 1);
                    String slot = string(args.get(0));
                    if (!slot.equals("primary") && !slot.equals("secondary"))
                        throw fail("value", node.name() + " requires \"primary\" or \"secondary\", not \"" + slot + "\"", args.get(0));
                    String found = node.name().equals("weaponName") ? queries.weaponName(slot) : queries.weaponRange(slot);
                    return found == null ? Opt.ABSENT : Opt.of(found);
                }
                case "hasEffectTag" -> {
                    arity(node, 1, 1);
                    return queries.hasEffectTag(string(args.get(0)));
                }
                case "effectState" -> {
                    // Task K9: the number state of the first effect of the key the actor holds, absent without one.
                    arity(node, 2, 2);
                    Double found = queries.effectState(string(args.get(0)), string(args.get(1)));
                    return found == null ? Opt.ABSENT : Opt.of(found);
                }
                case "companionAvailable" -> {
                    arity(node, 0, 0);
                    return queries.companionAvailable();
                }
                case "companionTraining" -> {
                    arity(node, 1, 1);
                    return queries.companionTraining(string(args.get(0)));
                }
                case "effectParam" -> {
                    // Task L3: the held effect's saved binding when it has the default's type, else the default.
                    arity(node, 3, 3);
                    String key = string(args.get(0));
                    String name = string(args.get(1));
                    Object fallback = value(args.get(2));
                    if (!(fallback instanceof Double || fallback instanceof String || fallback instanceof Boolean))
                        throw fail("value", "effectParam requires a number, string or boolean default", args.get(2));
                    Object held = queries.effectParam(key, name);
                    return held != null && held.getClass() == fallback.getClass() ? held : fallback;
                }
                case "cardCount" -> {
                    arity(node, 1, 1);
                    return queries.cardCount(string(args.get(0)));
                }
                case "equipped" -> {
                    arity(node, 1, 2);
                    String kind = string(args.get(0));
                    if (!kind.equals("weapons") && !kind.equals("armor") && !kind.equals("items"))
                        throw fail("value", "equipped requires \"weapons\", \"armor\" or \"items\", not \"" + kind + "\"", args.get(0));
                    return queries.equipped(kind, args.size() < 2 ? null : string(args.get(1)));
                }
                case "count" -> {
                    arity(node, 1, 1);
                    return (double) array(args.get(0)).size();
                }
                case "contains" -> {
                    arity(node, 2, 2);
                    List<?> items = array(args.get(0));
                    Object needle = value(args.get(1));
                    for (Object item : items) if (equal(item, needle)) return true;
                    return false;
                }
                case "sum" -> {
                    arity(node, 1, 1);
                    double total = 0;
                    for (double item : numbers(array(args.get(0)), args.get(0))) total += item;
                    return finite(total, node);
                }
                case "anyOf", "allOf" -> {
                    arity(node, 1, 1);
                    boolean any = node.name().equals("anyOf");
                    for (boolean item : booleans(array(args.get(0)), args.get(0))) if (item == any) return any;
                    return !any;
                }
                case "minOf", "maxOf" -> {
                    arity(node, 2, 2);
                    double[] items = numbers(array(args.get(0)), args.get(0));
                    double fallback = number(args.get(1));
                    if (items.length == 0) return fallback;
                    double result = items[0];
                    for (double item : items) result = node.name().equals("minOf") ? Math.min(result, item) : Math.max(result, item);
                    return result;
                }
                case "highest" -> {
                    // Task Z3: the n largest numbers, largest first; a stable sort keeps equal numbers in their order (evaluate.ts).
                    arity(node, 2, 2);
                    double[] items = numbers(array(args.get(0)), args.get(0));
                    double count = number(args.get(1));
                    if (count % 1 != 0 || count < 0)
                        throw fail("range", "Count must be a nonnegative integer, got " + HostValues.numberText(count), args.get(1));
                    List<Double> sorted = new java.util.ArrayList<>();
                    for (double item : items) sorted.add(item);
                    sorted.sort((a, b) -> b < a ? -1 : b > a ? 1 : 0);
                    return List.copyOf(sorted.subList(0, (int) Math.min(sorted.size(), count)));
                }
                case "first" -> {
                    arity(node, 1, 1);
                    List<?> items = array(args.get(0));
                    return items.isEmpty() ? Opt.ABSENT : Opt.of(items.get(0));
                }
                case "at" -> {
                    arity(node, 2, 2);
                    List<?> items = array(args.get(0));
                    double index = number(args.get(1));
                    if (index % 1 != 0 || index < 0)
                        throw fail("range", "Index must be a nonnegative integer, got " + HostValues.numberText(index), args.get(1));
                    return index < items.size() ? Opt.of(items.get((int) index)) : Opt.ABSENT;
                }
                case "present" -> {
                    arity(node, 1, 1);
                    return optional(args.get(0)).present();
                }
                case "coalesce" -> {
                    arity(node, 2, 2);
                    Opt item = optional(args.get(0));
                    return item.present() ? item.value() : value(args.get(1));
                }
                // Task R2: handle functions, as evaluate.ts evaluates them in a sheet runtime.
                case "track" -> {
                    arity(node, 1, 1);
                    String key = string(args.get(0));
                    if (!TRACKS.contains(key)) throw fail("value", "Unknown core track \"" + key + "\"", args.get(0));
                    return env.track(key);
                }
                case "resource" -> {
                    arity(node, 1, 1);
                    return env.resource(string(args.get(0)));
                }
                case "entityStat" -> {
                    arity(node, 2, 2);
                    Object entity = value(args.get(0));
                    if (!(entity instanceof HostValues.EntityHandle handle))
                        throw fail("type", "Expected an entity, got " + HostValues.describe(entity), args.get(0));
                    String key = string(args.get(1));
                    Fields saved = env.entity(handle);
                    Fields stats = saved.has("stats") && saved.get("stats") instanceof Fields record ? record : null;
                    if (stats == null || !stats.has(key))
                        throw fail("reference", "Entity \"" + handle.id() + "\" has no stat \"" + key + "\"", args.get(1));
                    return stats.get(key);
                }
                case "optionTag" -> {
                    arity(node, 1, 1);
                    String tag = env.optionTag(string(args.get(0)));
                    if (tag == null) throw fail("reference", "This source has no roll option tag here", args.get(0));
                    return tag;
                }
                default -> throw fail("function", "Function \"" + node.name() + "\" is not allowed", node);
            }
        }
    }
}
