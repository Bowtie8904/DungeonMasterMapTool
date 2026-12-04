package dmmt.online.automation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dmmt.service.JsonMappers;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static dmmt.online.automation.ValueType.*;

/**
 * Parser and static type checker for v2 expressions; a line-by-line port of web/src/automation-v2/expression.ts.
 * It parses data only and never evaluates it. Error texts and columns match the TypeScript implementation.
 */
public final class Expressions {
    private static final ObjectMapper MAPPER = JsonMappers.MAPPER;
    private static final Pattern STRING_TOKEN = Pattern.compile("\"(?:[^\"\\\\\\u0000-\\u001f]|\\\\(?:[\"\\\\/bfnrt]|u[0-9a-fA-F]{4}))*\"");
    private static final Pattern NUMBER_TOKEN = Pattern.compile("(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?");
    private static final Pattern NAME_TOKEN = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Pattern SYMBOL_TOKEN = Pattern.compile("&&|\\|\\||==|!=|<=|>=|[+\\-*/%<>!?:().,\\[\\]]");
    private static final Map<String, Integer> PRECEDENCE = Map.ofEntries(Map.entry("||", 1), Map.entry("&&", 2),
            Map.entry("==", 3), Map.entry("!=", 3), Map.entry("<", 4), Map.entry("<=", 4), Map.entry(">", 4),
            Map.entry(">=", 4), Map.entry("+", 5), Map.entry("-", 5), Map.entry("*", 6), Map.entry("/", 6), Map.entry("%", 6));
    private static final Set<String> RESERVED = Set.of("__proto__", "prototype", "constructor");
    /** Task I6: bounds of the ancestry catalog collections ({@code ancestries()}, {@code ancestryFeatures(name)}). */
    static final int MAX_ANCESTRIES = 1000;
    static final int MAX_ANCESTRY_FEATURES = 64;

    private Expressions() { }

    /** An invalid expression; the message carries the 1-based column. */
    public static final class ExpressionException extends RuntimeException {
        ExpressionException(String message, int offset) {
            super(message + " (column " + (offset + 1) + ")");
        }
    }

    public sealed interface Node {
        int offset();
    }

    public record Literal(Object value, int offset) implements Node { }

    public record Reference(List<String> path, int offset) implements Node { }

    public record Call(String name, List<Node> args, int offset) implements Node { }

    public record Unary(String operator, Node operand, int offset) implements Node { }

    public record Binary(String operator, Node left, Node right, int offset) implements Node { }

    public record Conditional(Node condition, Node yes, Node no, int offset) implements Node { }

    private enum Kind { NUMBER, STRING, NAME, SYMBOL, END }

    private record Token(Kind kind, String text, int offset) { }

    private static List<Token> tokenize(String text) {
        if (text.length() > 4096) throw new ExpressionException("Expression exceeds 4096 characters", 4096);
        List<Token> tokens = new ArrayList<>();
        int offset = 0;
        while (offset < text.length()) {
            if (Js.isSpace(text.charAt(offset))) { offset++; continue; }
            Kind kind;
            String value;
            if (text.charAt(offset) == '"') {
                Matcher match = STRING_TOKEN.matcher(text).region(offset, text.length());
                if (!match.lookingAt()) throw new ExpressionException("Expected a JSON-quoted string", offset);
                kind = Kind.STRING;
                value = match.group();
            } else {
                Matcher number = NUMBER_TOKEN.matcher(text).region(offset, text.length());
                Matcher name = NAME_TOKEN.matcher(text).region(offset, text.length());
                Matcher symbol = SYMBOL_TOKEN.matcher(text).region(offset, text.length());
                if (number.lookingAt()) { kind = Kind.NUMBER; value = number.group(); }
                else if (name.lookingAt()) { kind = Kind.NAME; value = name.group(); }
                else if (symbol.lookingAt()) { kind = Kind.SYMBOL; value = symbol.group(); }
                else throw new ExpressionException("Unexpected character " + Js.quote(String.valueOf(text.charAt(offset))), offset);
            }
            tokens.add(new Token(kind, value, offset));
            if (tokens.size() > 1024) throw new ExpressionException("Expression exceeds 1024 tokens", offset);
            offset += value.length();
        }
        tokens.add(new Token(Kind.END, "", offset));
        return tokens;
    }

    private static String jsonString(String token) {
        try {
            return MAPPER.readValue(token, String.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Tokenizer accepted an invalid JSON string", e);
        }
    }

    public static Node parse(String text) {
        return new Parser(tokenize(text)).parse();
    }

    private static final class Parser {
        private final List<Token> tokens;
        private int index;
        private int depth;

        Parser(List<Token> tokens) { this.tokens = tokens; }

        private Token peek() { return tokens.get(index); }

        private Token take() { return tokens.get(index++); }

        private boolean accept(String text) {
            if (!peek().text().equals(text)) return false;
            take();
            return true;
        }

        private void expect(String text) {
            if (!accept(text)) throw new ExpressionException("Expected \"" + text + "\"", peek().offset());
        }

        Node parse() {
            Node result = expression(0);
            if (peek().kind() != Kind.END) throw new ExpressionException("Unexpected token \"" + peek().text() + "\"", peek().offset());
            return result;
        }

        private Node primary() {
            Token token = take();
            if (token.kind() == Kind.NUMBER) {
                double value = Double.parseDouble(token.text());
                if (!Double.isFinite(value)) throw new ExpressionException("Number must be finite", token.offset());
                return new Literal(value, token.offset());
            }
            if (token.kind() == Kind.STRING) return new Literal(jsonString(token.text()), token.offset());
            if (token.text().equals("true") || token.text().equals("false"))
                return new Literal(token.text().equals("true"), token.offset());
            if (token.text().equals("(")) {
                Node node = expression(0);
                expect(")");
                return node;
            }
            if (token.kind() != Kind.NAME) throw new ExpressionException("Expected a value or reference", token.offset());
            if (RESERVED.contains(token.text())) throw new ExpressionException("Reserved reference name", token.offset());
            if (accept("(")) {
                List<Node> args = new ArrayList<>();
                if (!accept(")")) {
                    do { args.add(expression(0)); } while (accept(","));
                    expect(")");
                }
                return new Call(token.text(), args, token.offset());
            }
            List<String> path = new ArrayList<>(List.of(token.text()));
            while (peek().text().equals(".") || peek().text().equals("[")) {
                boolean bracket = take().text().equals("[");
                Token part = take();
                if (part.kind() != (bracket ? Kind.STRING : Kind.NAME))
                    throw new ExpressionException(bracket ? "Map keys must be literal JSON strings" : "Expected a field name", part.offset());
                String key = bracket ? jsonString(part.text()) : part.text();
                if (RESERVED.contains(key)) throw new ExpressionException("Reserved reference name", part.offset());
                path.add(key);
                if (bracket) expect("]");
            }
            return new Reference(List.copyOf(path), token.offset());
        }

        private Node expression(int minimum) {
            if (++depth > 64) throw new ExpressionException("Expression nesting exceeds 64", peek().offset());
            Node left;
            if (List.of("!", "-", "+").contains(peek().text())) {
                Token token = take();
                left = new Unary(token.text(), expression(7), token.offset());
            } else left = primary();
            while (PRECEDENCE.containsKey(peek().text()) && PRECEDENCE.get(peek().text()) >= minimum) {
                Token token = take();
                left = new Binary(token.text(), left, expression(PRECEDENCE.get(token.text()) + 1), token.offset());
            }
            if (minimum == 0 && accept("?")) {
                Node yes = expression(0);
                expect(":");
                left = new Conditional(left, yes, expression(0), left.offset());
            }
            depth--;
            return left;
        }
    }

    private static final ObjectType TRAITS = object("Agility", NUMBER, "Strength", NUMBER, "Finesse", NUMBER,
            "Instinct", NUMBER, "Presence", NUMBER, "Knowledge", NUMBER);
    private static final ObjectType MARKED_TRACK = object("marked", NUMBER, "max", NUMBER, "available", NUMBER);

    public static ObjectType rollContext() {
        return object("kind", STRING, "tags", new ArrayType(STRING, 1000), "weapon", BOOLEAN, "magic", BOOLEAN,
                "weaponName", STRING, "weaponRange", STRING, "ownWeapon", BOOLEAN, "damageSource", STRING,
                "spellCard", STRING, "spellDomain", STRING, "attackOutcome", STRING);
    }

    public static ObjectType rollDie() {
        // resource and index: task I4b (the pool whose dice a contribution rolled; the die's position in its roll's dice).
        return object("face", NUMBER, "sides", NUMBER, "kept", BOOLEAN, "source", STRING, "pool", STRING, "option", STRING,
                "resource", STRING, "index", NUMBER);
    }

    private static ObjectType rollResult() {
        ObjectType type = rollContext();
        type.fields().putAll(object("total", NUMBER, "hasDuality", BOOLEAN, "hope", NUMBER, "fear", NUMBER,
                "critical", BOOLEAN, "outcome", STRING, "successKnown", BOOLEAN, "success", BOOLEAN, "difficulty", NUMBER,
                "dice", new ArrayType(rollDie(), 1000), "faces", new ArrayType(NUMBER, 1000)).fields());
        return type;
    }

    private static final Map<String, ValueType> SHAPES = Map.of(
            "actor", object("id", STRING, "name", STRING, "level", NUMBER, "tier", NUMBER, "hasSpellcast", BOOLEAN,
                    "base", object("proficiency", NUMBER, "spellcast", NUMBER, "traits", TRAITS),
                    "stats", object("proficiency", NUMBER, "spellcast", NUMBER, "evasion", NUMBER, "armorScore", NUMBER,
                            "majorThreshold", NUMBER, "severeThreshold", NUMBER, "traits", TRAITS),
                    "tracks", object("hp", MARKED_TRACK, "stress", MARKED_TRACK, "armor", MARKED_TRACK,
                            "hope", object("current", NUMBER, "max", NUMBER), "scars", MARKED_TRACK, "permanentHp", MARKED_TRACK,
                            "gold", object("current", NUMBER), "companionStress", MARKED_TRACK),
                    // Task K7: the keys of the effects the actor holds (a v1 effect's name).
                    "effectKeys", new ArrayType(STRING, 1000)),
            "roll", rollResult(),
            "entity", object("id", STRING, "kind", STRING, "name", STRING),
            "effect", object("id", STRING, "key", STRING),
            "resource", object("id", STRING));
    private static final Map<String, String> EQUIPMENT = Map.of("weapons", "weapons", "armor", "armor", "items", "items");

    /** Entity stat names of the source (null inside templates) and optional catalog ID sets. */
    public record Env(Set<String> stats, Map<String, List<String>> catalogs) { }

    private static ValueType join(ValueType a, ValueType b) {
        if (isAssignable(a, b)) return b;
        if (isAssignable(b, a)) return a;
        return null;
    }

    public static ValueType type(Node node, Map<String, ValueType> scope, Env env) {
        return new Checker(scope, env).typeOf(node);
    }

    private record Checker(Map<String, ValueType> scope, Env env) {
        private ExpressionException error(Node node, String reason) {
            return new ExpressionException(reason, node.offset());
        }

        private void check(Node child, ValueType expected) {
            ValueType actual = typeOf(child);
            if (!isAssignable(actual, expected))
                throw new ExpressionException("Expected " + name(expected) + ", got " + name(actual), child.offset());
        }

        ValueType typeOf(Node node) {
            return switch (node) {
                case Literal literal -> literal.value() instanceof String ? STRING
                        : literal.value() instanceof Boolean ? BOOLEAN : NUMBER;
                case Reference reference -> reference(reference);
                case Unary unary -> {
                    boolean not = unary.operator().equals("!");
                    check(unary.operand(), not ? BOOLEAN : NUMBER);
                    yield not ? BOOLEAN : NUMBER;
                }
                case Binary binary -> binary(binary);
                case Conditional conditional -> {
                    check(conditional.condition(), BOOLEAN);
                    ValueType joined = join(typeOf(conditional.yes()), typeOf(conditional.no()));
                    if (joined == null) throw error(node, "Conditional branches must have the same type");
                    yield joined;
                }
                case Call call -> call(call);
            };
        }

        private ValueType reference(Reference node) {
            ValueType type = new ObjectType(new LinkedHashMap<>(scope));
            for (String key : node.path()) {
                if (type instanceof Scalar scalar && SHAPES.containsKey(scalar.name())) type = SHAPES.get(scalar.name());
                if (!(type instanceof ObjectType object) || !object.fields().containsKey(key))
                    throw error(node, "Unknown or unavailable reference \"" + String.join(".", node.path()) + "\"");
                type = object.fields().get(key);
            }
            return type;
        }

        private ValueType binary(Binary node) {
            String operator = node.operator();
            if (operator.equals("&&") || operator.equals("||")) {
                check(node.left(), BOOLEAN);
                check(node.right(), BOOLEAN);
                return BOOLEAN;
            }
            if (operator.equals("==") || operator.equals("!=")) {
                ValueType left = scalarOf(typeOf(node.left()));
                if (!(left instanceof Scalar)) throw error(node, "Equality requires scalar values or identity handles");
                check(node.right(), left);
                return BOOLEAN;
            }
            check(node.left(), NUMBER);
            check(node.right(), NUMBER);
            if ((operator.equals("/") || operator.equals("%")) && node.right() instanceof Literal literal
                    && literal.value() instanceof Double value && value == 0)
                throw error(node, "Division by zero");
            return List.of("<", "<=", ">", ">=").contains(operator) ? BOOLEAN : NUMBER;
        }

        private void arity(Call node, int minimum, int maximum) {
            if (node.args().size() < minimum || node.args().size() > maximum)
                throw error(node, node.name() + " expects " + (minimum == maximum ? String.valueOf(minimum) : minimum + "-" + maximum) + " arguments");
        }

        private String literal(Call node, int index) {
            if (!(node.args().get(index) instanceof Literal literal) || !(literal.value() instanceof String value))
                throw error(node, node.name() + " requires a literal key");
            return value;
        }

        private ArrayType array(Call node, int index) {
            if (!(typeOf(node.args().get(index)) instanceof ArrayType type)) throw error(node, node.name() + " requires a bounded array");
            return type;
        }

        private void known(Call node, String category, int index) {
            List<String> ids = env.catalogs() == null ? null : env.catalogs().get(category);
            if (ids != null && node.args().get(index) instanceof Literal literal && literal.value() instanceof String value && !ids.contains(value))
                throw error(node, "Unknown " + category + " ID \"" + value + "\"");
        }

        private ValueType call(Call node) {
            String name = node.name();
            switch (name) {
                case "min", "max", "floor", "ceil", "abs", "clamp" -> {
                    if (name.equals("min") || name.equals("max")) arity(node, 2, 16);
                    else arity(node, name.equals("clamp") ? 3 : 1, name.equals("clamp") ? 3 : 1);
                    node.args().forEach(arg -> check(arg, NUMBER));
                    return NUMBER;
                }
                case "lower" -> {
                    arity(node, 1, 1);
                    check(node.args().get(0), STRING);
                    return STRING;
                }
                case "ancestries" -> {
                    // Task I6: the names of the served ancestry catalog's entries, in catalog order.
                    arity(node, 0, 0);
                    return new ArrayType(STRING, MAX_ANCESTRIES);
                }
                case "ancestryFeatures" -> {
                    // Task I6: the features of an ancestry a character may keep (a mixed "A / B": A's first and B's second), by name.
                    arity(node, 1, 1);
                    check(node.args().get(0), STRING);
                    return new ArrayType(STRING, MAX_ANCESTRY_FEATURES);
                }
                case "optionTag" -> {
                    // The option: roll tag of one of the source's own before-roll options, by its option ID (task G2e).
                    arity(node, 1, 1);
                    if (!literal(node, 0).matches("[A-Za-z0-9_-]{1,128}")) throw error(node, "optionTag requires a literal option ID");
                    return STRING;
                }
                case "weaponDie" -> {
                    arity(node, 1, 1);
                    String slot = literal(node, 0);
                    if (!slot.equals("primary") && !slot.equals("secondary"))
                        throw error(node, "weaponDie requires \"primary\" or \"secondary\", not \"" + slot + "\"");
                    return NUMBER;
                }
                case "weaponName", "weaponRange" -> {
                    // Task I7: the name or range text of the active weapon in the slot, absent while the slot is empty.
                    arity(node, 1, 1);
                    String slot = literal(node, 0);
                    if (!slot.equals("primary") && !slot.equals("secondary"))
                        throw error(node, name + " requires \"primary\" or \"secondary\", not \"" + slot + "\"");
                    return new OptionalType(STRING);
                }
                case "hasEffectTag" -> {
                    // Task I7: whether the actor holds an effect carrying the tag (Effect.tags).
                    arity(node, 1, 1);
                    check(node.args().get(0), STRING);
                    return BOOLEAN;
                }
                case "effectState" -> {
                    // Task K9: the number state of the first effect of the key the actor holds, absent without one.
                    arity(node, 2, 2);
                    check(node.args().get(0), STRING);
                    if (!literal(node, 1).matches("[A-Za-z0-9_-]{1,128}")) throw error(node, "effectState requires a literal state ID");
                    return new OptionalType(NUMBER);
                }
                case "companionAvailable" -> {
                    // Task J2: whether the character's companion can act (declared, created, available, an unmarked Stress slot).
                    arity(node, 0, 0);
                    return BOOLEAN;
                }
                case "companionTraining" -> {
                    // Task J2: how many times the companion was trained in the option with this ID.
                    arity(node, 1, 1);
                    check(node.args().get(0), STRING);
                    return NUMBER;
                }
                case "hasEffect" -> {
                    arity(node, 1, 2);
                    check(node.args().get(0), STRING);
                    if (node.args().size() > 1) check(node.args().get(1), BOOLEAN);
                    return BOOLEAN;
                }
                case "hasFeature", "hasSheetFeature", "hasPool", "loadoutCount", "cardCount" -> {
                    arity(node, 1, 1);
                    check(node.args().get(0), STRING);
                    return name.startsWith("has") ? BOOLEAN : NUMBER;
                }
                case "hasCard", "inLoadout" -> {
                    arity(node, 1, 1);
                    check(node.args().get(0), STRING);
                    known(node, "domain-cards", 0);
                    return BOOLEAN;
                }
                case "equipped" -> {
                    arity(node, 1, 2);
                    String kind = literal(node, 0);
                    if (!EQUIPMENT.containsKey(kind))
                        throw error(node, "equipped requires \"weapons\", \"armor\" or \"items\", not \"" + kind + "\"");
                    if (node.args().size() == 2) {
                        check(node.args().get(1), STRING);
                        known(node, EQUIPMENT.get(kind), 1);
                    }
                    return BOOLEAN;
                }
                case "track", "resource" -> {
                    arity(node, 1, 1);
                    String key = literal(node, 0);
                    if (name.equals("track")) {
                        if (!List.of("hp", "stress", "hope", "armor", "scars", "permanentHp", "gold", "companionStress").contains(key)) throw error(node, "Unknown core track \"" + key + "\"");
                    } else if (!(scope.get("resources") instanceof ObjectType resources) || !resources.fields().containsKey(key)) {
                        throw error(node, "Undeclared source resource \"" + key + "\"");
                    }
                    return RESOURCE;
                }
                case "count", "contains" -> {
                    arity(node, name.equals("count") ? 1 : 2, name.equals("count") ? 1 : 2);
                    ArrayType items = array(node, 0);
                    if (name.equals("contains")) check(node.args().get(1), items.element());
                    return name.equals("count") ? NUMBER : BOOLEAN;
                }
                case "sum", "anyOf", "allOf" -> {
                    arity(node, 1, 1);
                    ArrayType items = array(node, 0);
                    ValueType element = name.equals("sum") ? NUMBER : BOOLEAN;
                    if (items.maxItems() > 0 && !isAssignable(items.element(), element))
                        throw error(node, name + " requires an array of " + ValueType.name(element) + " values");
                    return element;
                }
                case "minOf", "maxOf" -> {
                    arity(node, 2, 2);
                    ArrayType items = array(node, 0);
                    if (items.maxItems() > 0 && !isAssignable(items.element(), NUMBER))
                        throw error(node, name + " requires an array of number values");
                    check(node.args().get(1), NUMBER);
                    return NUMBER;
                }
                case "highest" -> {
                    // Task Z3: the n largest numbers of the array, largest first (expression.ts).
                    arity(node, 2, 2);
                    ArrayType items = array(node, 0);
                    if (items.maxItems() > 0 && !isAssignable(items.element(), NUMBER))
                        throw error(node, "highest requires an array of number values");
                    check(node.args().get(1), NUMBER);
                    return new ArrayType(NUMBER, items.maxItems());
                }
                case "first", "at" -> {
                    arity(node, name.equals("first") ? 1 : 2, name.equals("first") ? 1 : 2);
                    ArrayType items = array(node, 0);
                    if (name.equals("at")) check(node.args().get(1), NUMBER);
                    return new OptionalType(items.element());
                }
                case "present" -> {
                    arity(node, 1, 1);
                    if (!(typeOf(node.args().get(0)) instanceof OptionalType)) throw error(node, "present requires an optional value");
                    return BOOLEAN;
                }
                case "coalesce" -> {
                    arity(node, 2, 2);
                    if (!(typeOf(node.args().get(0)) instanceof OptionalType optional)) throw error(node, "coalesce requires an optional value");
                    check(node.args().get(1), optional.inner());
                    return optional.inner();
                }
                case "rollRecord" -> {
                    // Task Z4: a number a requested roll carries by name (requestRoll.record), 0 when the roll carries none.
                    arity(node, 2, 2);
                    check(node.args().get(0), ROLL);
                    if (!literal(node, 1).matches("[A-Za-z_][A-Za-z0-9_]{0,63}")) throw error(node, "rollRecord requires a literal record name");
                    return NUMBER;
                }
                case "effectParam" -> {
                    // Task L3: a saved binding (params) of the first held effect with the key, or the default of the same scalar type.
                    arity(node, 3, 3);
                    check(node.args().get(0), STRING);
                    if (!literal(node, 1).matches("[A-Za-z_][A-Za-z0-9_]{0,63}")) throw error(node, "effectParam requires a literal parameter name");
                    ValueType type = scalarOf(typeOf(node.args().get(2)));
                    if (!type.equals(NUMBER) && !type.equals(STRING) && !type.equals(BOOLEAN))
                        throw error(node, "effectParam requires a number, string or boolean default");
                    return type;
                }
                case "entityStat" -> {
                    arity(node, 2, 2);
                    check(node.args().get(0), ENTITY);
                    String stat = literal(node, 1);
                    if (env.stats() != null && !env.stats().contains(stat))
                        throw error(node, "No createEntity step of this source declares the stat \"" + stat + "\"");
                    return NUMBER;
                }
                default -> throw error(node, "Function \"" + name + "\" is not allowed");
            }
        }
    }
}
