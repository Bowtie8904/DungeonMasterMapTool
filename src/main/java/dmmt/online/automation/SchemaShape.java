package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import dmmt.service.JsonMappers;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Structural check against the shared Draft 2020-12 schema ({@code daggerheart/automation-v2.schema.json}).
 *
 * <p>The TypeScript validator uses Ajv with {@code allErrors}; its diagnostics are the Ajv errors in evaluation
 * order, minus {@code if}/{@code anyOf}/{@code oneOf} summaries, capped at 25. To report the same paths and reasons,
 * this interpreter supports exactly the keywords the shared schema uses and evaluates them in Ajv's order: the type
 * check, then untyped keywords ({@code $ref}, {@code const}, {@code enum}, {@code not}, {@code anyOf}, {@code oneOf},
 * {@code allOf}, {@code if}), then number, string, array and object keywords. An unsupported keyword is a programming
 * error, not something to skip.</p>
 */
final class SchemaShape {
    static final String RESOURCE = "/daggerheart/automation-v2.schema.json";
    private static final Set<String> KNOWN = Set.of("$schema", "$id", "title", "description", "$defs", "type", "$ref",
            "const", "enum", "not", "anyOf", "oneOf", "allOf", "if", "then", "else", "maximum", "minimum", "maxLength",
            "minLength", "pattern", "maxItems", "minItems", "uniqueItems", "items", "maxProperties", "minProperties",
            "required", "propertyNames", "additionalProperties", "properties");
    private static final List<String> NUMBER = List.of("maximum", "minimum");
    private static final List<String> STRING = List.of("maxLength", "minLength", "pattern");
    private static final List<String> ARRAY = List.of("maxItems", "minItems", "uniqueItems", "items");
    private static final List<String> OBJECT = List.of("maxProperties", "minProperties", "required", "propertyNames",
            "additionalProperties", "properties");
    private static final SchemaShape SHARED = load();

    private final JsonNode root;
    private final Map<String, Pattern> patterns = new ConcurrentHashMap<>();

    /** One Ajv error: instance path, keyword, message and the parameter the TypeScript mapping reads. */
    record Error(String path, String keyword, String message, String parameter) { }

    private SchemaShape(JsonNode root) {
        this.root = root;
        verify(root);
    }

    static SchemaShape shared() {
        return SHARED;
    }

    private static SchemaShape load() {
        try (InputStream in = SchemaShape.class.getResourceAsStream(RESOURCE)) {
            if (in == null) throw new IllegalStateException("Missing classpath resource " + RESOURCE);
            return new SchemaShape(JsonMappers.MAPPER.readTree(in));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void verify(JsonNode schema) {
        if (schema.isArray()) schema.forEach(SchemaShape::verify);
        if (!schema.isObject()) return;
        for (String key : Js.keys(schema)) {
            if (!KNOWN.contains(key)) throw new IllegalStateException("Unsupported automation schema keyword " + key);
            JsonNode value = schema.get(key);
            if (key.equals("pattern")) Pattern.compile(javaRegex(value.textValue()));
            if (key.equals("$defs") || key.equals("properties")) value.forEach(SchemaShape::verify);
            else if (!key.equals("const") && !key.equals("enum")) verify(value);
        }
    }

    /**
     * Diagnostics for {@code value} against the whole schema, or one {@code $defs} entry when {@code definition} is
     * set. Empty does not imply valid: use {@link #valid} or {@link #validRoot} for that.
     */
    List<Diagnostic> diagnostics(String definition, JsonNode value, String prefix) {
        JsonNode schema = definition == null ? root : root.path("$defs").path(definition);
        if (schema.isMissingNode()) throw new IllegalArgumentException("Unknown schema definition " + definition);
        List<Error> errors = new ArrayList<>();
        check(schema, value, "", errors);
        List<Diagnostic> diagnostics = new ArrayList<>();
        for (Error error : errors) {
            if (List.of("if", "anyOf", "oneOf").contains(error.keyword())) continue;
            if (diagnostics.size() == 25) break;
            String path = prefix + error.path();
            String message = error.message();
            switch (error.keyword()) {
                case "additionalProperties" -> { path = Js.pointer(path, error.parameter()); message = "Unknown field"; }
                case "required" -> { path = Js.pointer(path, error.parameter()); message = "Required field is missing"; }
                case "enum" -> message = "Expected one of " + error.parameter();
                case "const" -> message = "Expected " + error.parameter();
                default -> { }
            }
            diagnostics.add(new Diagnostic(path, "schema", message));
        }
        return diagnostics;
    }

    /** Whole-schema validity; Ajv can fail with only filtered summary errors, which then yields no diagnostic. */
    boolean validRoot(JsonNode value) {
        List<Error> errors = new ArrayList<>();
        check(root, value, "", errors);
        return errors.isEmpty();
    }

    boolean valid(String definition, JsonNode value) {
        List<Error> errors = new ArrayList<>();
        check(root.path("$defs").path(definition), value, "", errors);
        return errors.isEmpty();
    }

    private static List<String> types(JsonNode schema) {
        JsonNode type = schema.get("type");
        List<String> types = new ArrayList<>();
        if (type == null) return types;
        if (type.isArray()) type.forEach(t -> types.add(t.textValue()));
        else types.add(type.textValue());
        return types;
    }

    private static boolean hasAny(JsonNode schema, List<String> keywords) {
        for (String keyword : keywords) if (schema.has(keyword)) return true;
        return false;
    }

    private static List<String> group(String type) {
        return switch (type) {
            case "number" -> NUMBER;
            case "string" -> STRING;
            case "array" -> ARRAY;
            case "object" -> OBJECT;
            default -> List.of();
        };
    }

    private static boolean is(JsonNode data, String type) {
        return switch (type) {
            case "number" -> data.isNumber();
            case "integer" -> Js.isInteger(data);
            case "string" -> data.isTextual();
            case "boolean" -> data.isBoolean();
            case "array" -> data.isArray();
            case "object" -> data.isObject();
            case "null" -> data.isNull();
            default -> throw new IllegalStateException("Unsupported schema type " + type);
        };
    }

    private JsonNode resolve(String ref) {
        if (!ref.startsWith("#/$defs/")) throw new IllegalStateException("Unsupported schema reference " + ref);
        JsonNode target = root.path("$defs").path(ref.substring("#/$defs/".length()));
        if (target.isMissingNode()) throw new IllegalStateException("Unknown schema reference " + ref);
        return target;
    }

    private Pattern pattern(String source) {
        return patterns.computeIfAbsent(source, text -> Pattern.compile(javaRegex(text)));
    }

    /** ECMAScript {@code \s}: WhiteSpace and LineTerminator, as {@link Js#isSpace}, as a class body. */
    static final String JS_SPACE = "\\t\\n\\x{0B}\\f\\r \\x{A0}\\x{1680}\\x{2000}-\\x{200A}\\x{2028}\\x{2029}\\x{202F}\\x{205F}\\x{3000}\\x{FEFF}";
    /** ECMAScript {@code .} without the s flag excludes exactly these LineTerminators. */
    private static final String JS_DOT = "[^\\n\\r\\x{2028}\\x{2029}]";

    /**
     * Translates an ECMAScript pattern (Ajv compiles schema patterns with the {@code u} flag) into a Java pattern with
     * the same matches. Java's {@code \s}, {@code .}, {@code $}, {@code \d}/{@code \w} under flags, and nested
     * {@code [}/{@code &&} in classes all differ from JavaScript, so every construct is rewritten explicitly. A
     * construct without a verified translation throws instead of being passed through.
     */
    static String javaRegex(String js) {
        StringBuilder out = new StringBuilder();
        boolean inClass = false;
        // 0: the last token was an atom; 1: a quantifier; 2: a lazy quantifier ("*?"). JavaScript rejects anything that
        // repeats a quantifier, while Java reads "*+" as possessive, so a second quantifier must fail here.
        int quantified = 0;
        for (int i = 0; i < js.length(); i++) {
            char c = js.charAt(i);
            if (c == '\\') {
                if (i + 1 >= js.length()) throw unsupported(js, "a trailing backslash");
                char e = js.charAt(++i);
                switch (e) {
                    case 's' -> out.append(inClass ? JS_SPACE : "[" + JS_SPACE + "]");
                    case 'd' -> out.append(inClass ? "0-9" : "[0-9]");
                    case 'w' -> out.append(inClass ? "A-Za-z0-9_" : "[A-Za-z0-9_]");
                    case 'S', 'D', 'W' -> {
                        if (inClass) throw unsupported(js, "\\" + e + " inside a character class");
                        out.append(e == 'S' ? "[^" + JS_SPACE + "]" : e == 'D' ? "[^0-9]" : "[^A-Za-z0-9_]");
                    }
                    case 't', 'n', 'r', 'f', 'v' -> out.append(e == 'v' ? "\\x{0B}" : "\\" + e);
                    default -> {
                        if (Character.isLetterOrDigit(e)) throw unsupported(js, "\\" + e);
                        out.append('\\').append(e);
                    }
                }
                quantified = 0;
            } else if (inClass) {
                if (c == ']') inClass = false;
                // Java treats a nested "[" as a union and "&&" as an intersection; JavaScript treats both literally.
                if (c == '[' || c == '&') out.append('\\');
                out.append(c);
            } else if (c == '*' || c == '+' || c == '?' || c == '{') {
                if (quantified == 1 && c == '?') {
                    quantified = 2;
                    out.append(c);
                    continue;
                }
                if (quantified != 0) throw unsupported(js, "a repeated or possessive quantifier");
                if (c == '{') {
                    Matcher bound = Pattern.compile("\\{[0-9]+(,[0-9]*)?}").matcher(js).region(i, js.length());
                    if (!bound.lookingAt()) throw unsupported(js, "a lone \"{\"");
                    out.append(bound.group());
                    i = bound.end() - 1;
                } else {
                    out.append(c);
                }
                quantified = 1;
            } else {
                switch (c) {
                    case '[' -> {
                        inClass = true;
                        out.append(c);
                        if (i + 1 < js.length() && js.charAt(i + 1) == '^') out.append(js.charAt(++i));
                        if (i + 1 < js.length() && js.charAt(i + 1) == ']') throw unsupported(js, "an empty class");
                    }
                    case '(' -> {
                        // Only non-capturing groups and lookaheads; inline flags and other "(?" forms differ or are invalid.
                        if (i + 1 < js.length() && js.charAt(i + 1) == '?') {
                            char kind = i + 2 < js.length() ? js.charAt(i + 2) : ' ';
                            if (kind != ':' && kind != '=' && kind != '!') throw unsupported(js, "the group \"(?" + kind + "\"");
                            out.append("(?").append(kind);
                            i += 2;
                        } else {
                            out.append(c);
                        }
                    }
                    case '}' -> throw unsupported(js, "a lone \"}\"");
                    case '.' -> out.append(JS_DOT);
                    // Without the m flag, "$" is end of input only; Java's "$" also matches before a final line break.
                    case '$' -> out.append("\\z");
                    default -> out.append(c);
                }
                quantified = 0;
            }
        }
        if (inClass) throw unsupported(js, "an unterminated class");
        return out.toString();
    }

    private static IllegalStateException unsupported(String pattern, String construct) {
        return new IllegalStateException("Unsupported automation schema pattern construct " + construct + " in " + pattern);
    }

    private static String limit(JsonNode schema, String keyword) {
        return Js.number(schema.get(keyword).doubleValue());
    }

    /** Appends Ajv-equivalent errors and returns whether {@code data} is valid. */
    private boolean check(JsonNode schema, JsonNode data, String path, List<Error> errors) {
        int start = errors.size();
        if (schema.isBoolean()) {
            if (!schema.booleanValue()) errors.add(new Error(path, "false schema", "boolean schema is false", null));
            return errors.size() == start;
        }
        List<String> types = types(schema);
        boolean checkTypes = !types.isEmpty() && !(types.size() == 1 && hasAny(schema, group(types.get(0))));
        String typeMessage = "must be " + String.join(",", types);
        if (checkTypes && types.stream().noneMatch(type -> is(data, type)))
            errors.add(new Error(path, "type", typeMessage, null));

        if (schema.has("$ref")) check(resolve(schema.get("$ref").textValue()), data, path, errors);
        if (schema.has("const") && !Js.deepEqual(schema.get("const"), data))
            errors.add(new Error(path, "const", "must be equal to constant", Js.stringify(schema.get("const"))));
        if (schema.has("enum")) {
            boolean found = false;
            for (JsonNode option : schema.get("enum")) found |= Js.deepEqual(option, data);
            if (!found) errors.add(new Error(path, "enum", "must be equal to one of the allowed values", Js.stringify(schema.get("enum"))));
        }
        if (schema.has("not") && check(schema.get("not"), data, path, new ArrayList<>()))
            errors.add(new Error(path, "not", "must NOT be valid", null));
        if (schema.has("anyOf")) {
            int before = errors.size();
            boolean any = false;
            for (JsonNode branch : schema.get("anyOf")) {
                if (check(branch, data, path, errors)) { any = true; break; }
            }
            if (any) truncate(errors, before);
            else errors.add(new Error(path, "anyOf", "must match a schema in anyOf", null));
        }
        if (schema.has("oneOf")) {
            int before = errors.size();
            int passing = 0;
            for (JsonNode branch : schema.get("oneOf")) if (check(branch, data, path, errors)) passing++;
            if (passing == 1) truncate(errors, before);
            else errors.add(new Error(path, "oneOf", "must match exactly one schema in oneOf", null));
        }
        if (schema.has("allOf")) for (JsonNode branch : schema.get("allOf")) check(branch, data, path, errors);
        if (schema.has("if") && (schema.has("then") || schema.has("else"))) {
            String branch = check(schema.get("if"), data, path, new ArrayList<>()) ? "then" : "else";
            if (schema.has(branch) && !check(schema.get(branch), data, path, errors))
                errors.add(new Error(path, "if", "must match \"" + branch + "\" schema", null));
        }

        for (String type : List.of("number", "string", "array", "object")) {
            if (!hasAny(schema, group(type))) continue;
            if (is(data, type)) {
                switch (type) {
                    case "number" -> numberKeywords(schema, data, path, errors);
                    case "string" -> stringKeywords(schema, data, path, errors);
                    case "array" -> arrayKeywords(schema, data, path, errors);
                    default -> objectKeywords(schema, data, path, errors);
                }
            } else if (types.size() == 1 && types.get(0).equals(type) && !checkTypes) {
                errors.add(new Error(path, "type", typeMessage, null));
            }
        }
        return errors.size() == start;
    }

    private static void truncate(List<Error> errors, int size) {
        while (errors.size() > size) errors.removeLast();
    }

    private static void numberKeywords(JsonNode schema, JsonNode data, String path, List<Error> errors) {
        double value = data.doubleValue();
        if (schema.has("maximum") && !(value <= schema.get("maximum").doubleValue()))
            errors.add(new Error(path, "maximum", "must be <= " + limit(schema, "maximum"), null));
        if (schema.has("minimum") && !(value >= schema.get("minimum").doubleValue()))
            errors.add(new Error(path, "minimum", "must be >= " + limit(schema, "minimum"), null));
    }

    private void stringKeywords(JsonNode schema, JsonNode data, String path, List<Error> errors) {
        String text = data.textValue();
        int length = text.codePointCount(0, text.length());
        if (schema.has("maxLength") && length > schema.get("maxLength").intValue())
            errors.add(new Error(path, "maxLength", "must NOT have more than " + limit(schema, "maxLength") + " characters", null));
        if (schema.has("minLength") && length < schema.get("minLength").intValue())
            errors.add(new Error(path, "minLength", "must NOT have fewer than " + limit(schema, "minLength") + " characters", null));
        if (schema.has("pattern") && !pattern(schema.get("pattern").textValue()).matcher(text).find())
            errors.add(new Error(path, "pattern", "must match pattern \"" + schema.get("pattern").textValue() + "\"", null));
    }

    private void arrayKeywords(JsonNode schema, JsonNode data, String path, List<Error> errors) {
        if (schema.has("maxItems") && data.size() > schema.get("maxItems").intValue())
            errors.add(new Error(path, "maxItems", "must NOT have more than " + limit(schema, "maxItems") + " items", null));
        if (schema.has("minItems") && data.size() < schema.get("minItems").intValue())
            errors.add(new Error(path, "minItems", "must NOT have fewer than " + limit(schema, "minItems") + " items", null));
        if (schema.has("uniqueItems") && schema.get("uniqueItems").booleanValue()) {
            // Ajv's generic loop: the last item first, compared against each earlier item from the nearest back.
            outer:
            for (int i = data.size() - 1; i > 0; i--) {
                for (int j = i - 1; j >= 0; j--) {
                    if (Js.deepEqual(data.get(i), data.get(j))) {
                        errors.add(new Error(path, "uniqueItems",
                                "must NOT have duplicate items (items ## " + j + " and " + i + " are identical)", null));
                        break outer;
                    }
                }
            }
        }
        if (schema.has("items")) for (int i = 0; i < data.size(); i++) check(schema.get("items"), data.get(i), Js.pointer(path, i), errors);
    }

    private void objectKeywords(JsonNode schema, JsonNode data, String path, List<Error> errors) {
        if (schema.has("maxProperties") && data.size() > schema.get("maxProperties").intValue())
            errors.add(new Error(path, "maxProperties", "must NOT have more than " + limit(schema, "maxProperties") + " properties", null));
        if (schema.has("minProperties") && data.size() < schema.get("minProperties").intValue())
            errors.add(new Error(path, "minProperties", "must NOT have fewer than " + limit(schema, "minProperties") + " properties", null));
        if (schema.has("required"))
            for (JsonNode name : schema.get("required"))
                if (!data.has(name.textValue())) errors.add(new Error(path, "required", "must have required property", name.textValue()));
        List<String> keys = Js.keys(data);
        if (schema.has("propertyNames")) {
            for (String key : keys) {
                if (!check(schema.get("propertyNames"), TextNode.valueOf(key), path, errors))
                    errors.add(new Error(path, "propertyNames", "property name must be valid", key));
            }
        }
        JsonNode properties = schema.path("properties");
        if (schema.has("additionalProperties")) {
            JsonNode additional = schema.get("additionalProperties");
            if (!(additional.isBoolean() && additional.booleanValue())) {
                Set<String> declared = new HashSet<>();
                properties.fieldNames().forEachRemaining(declared::add);
                for (String key : keys) {
                    if (declared.contains(key)) continue;
                    if (additional.isBoolean()) errors.add(new Error(path, "additionalProperties", "must NOT have additional properties", key));
                    else check(additional, data.get(key), Js.pointer(path, key), errors);
                }
            }
        }
        for (String key : Js.keys(properties))
            if (data.has(key)) check(properties.get(key), data.get(key), Js.pointer(path, key), errors);
    }
}
