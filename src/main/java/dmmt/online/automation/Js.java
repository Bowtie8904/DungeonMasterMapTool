package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * JSON helpers that reproduce the JavaScript semantics the TypeScript validator relies on: property enumeration
 * order, {@code JSON.stringify} output, JSON Pointer escaping and number equality. Shared diagnostics must match
 * byte for byte, so these rules are spelled out here rather than left to Jackson's defaults.
 */
public final class Js {
    private Js() { }

    /** RFC 6901 child pointer, as {@code pointer()} in diagnostics.ts. */
    public static String pointer(String path, String key) {
        return path + "/" + key.replace("~", "~0").replace("/", "~1");
    }

    public static String pointer(String path, int index) {
        return path + "/" + index;
    }

    /**
     * Own property names in JavaScript enumeration order: canonical array-index keys ascending, then the other keys
     * in insertion order.
     */
    public static List<String> keys(JsonNode object) {
        List<String> indices = new ArrayList<>();
        List<String> others = new ArrayList<>();
        for (Iterator<String> names = object.fieldNames(); names.hasNext(); ) {
            String name = names.next();
            (isArrayIndex(name) ? indices : others).add(name);
        }
        indices.sort((a, b) -> Long.compare(Long.parseLong(a), Long.parseLong(b)));
        indices.addAll(others);
        return indices;
    }

    private static boolean isArrayIndex(String key) {
        if (key.isEmpty() || key.length() > 10) return false;
        if (key.length() > 1 && key.charAt(0) == '0') return false;
        for (int i = 0; i < key.length(); i++) if (key.charAt(i) < '0' || key.charAt(i) > '9') return false;
        return Long.parseLong(key) < 4294967295L;
    }

    /** JavaScript {@code typeof value === 'number'} for a parsed JSON value. */
    public static boolean isNumber(JsonNode node) {
        return node != null && node.isNumber();
    }

    public static boolean isInteger(JsonNode node) {
        if (!isNumber(node)) return false;
        if (node.isIntegralNumber()) return true;
        double value = node.doubleValue();
        return Double.isFinite(value) && value % 1 == 0;
    }

    /** JavaScript {@code ===} between a JSON number and a literal. */
    public static boolean numberEquals(JsonNode node, double value) {
        return isNumber(node) && node.doubleValue() == value;
    }

    /** JavaScript truthiness of an optional JSON field; absent and JSON null are both falsy. */
    public static boolean truthy(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) return false;
        if (node.isBoolean()) return node.booleanValue();
        if (node.isNumber()) return node.doubleValue() != 0 && !Double.isNaN(node.doubleValue());
        if (node.isTextual()) return !node.textValue().isEmpty();
        return true;
    }

    /** {@code value !== undefined} for an object field. */
    public static boolean has(JsonNode object, String field) {
        return object != null && object.isObject() && object.has(field);
    }

    /** Deep equality with JavaScript number semantics (1 and 1.0 are equal). */
    public static boolean deepEqual(JsonNode a, JsonNode b) {
        if (a.isNumber() && b.isNumber()) return a.doubleValue() == b.doubleValue();
        if (a.getNodeType() != b.getNodeType()) return false;
        if (a.isArray()) {
            if (a.size() != b.size()) return false;
            for (int i = 0; i < a.size(); i++) if (!deepEqual(a.get(i), b.get(i))) return false;
            return true;
        }
        if (a.isObject()) {
            if (a.size() != b.size()) return false;
            for (Iterator<String> names = a.fieldNames(); names.hasNext(); ) {
                String name = names.next();
                if (!b.has(name) || !deepEqual(a.get(name), b.get(name))) return false;
            }
            return true;
        }
        return a.equals(b);
    }

    /** {@code JSON.stringify(value)} without indentation. */
    public static String stringify(JsonNode node) {
        StringBuilder out = new StringBuilder();
        write(node, out);
        return out.toString();
    }

    private static void write(JsonNode node, StringBuilder out) {
        if (node == null || node.isMissingNode()) {
            out.append("undefined");
        } else if (node.isNull()) {
            out.append("null");
        } else if (node.isBoolean()) {
            out.append(node.booleanValue());
        } else if (node.isNumber()) {
            out.append(number(node.doubleValue()));
        } else if (node.isTextual()) {
            out.append(quote(node.textValue()));
        } else if (node.isArray()) {
            out.append('[');
            for (int i = 0; i < node.size(); i++) {
                if (i > 0) out.append(',');
                write(node.get(i), out);
            }
            out.append(']');
        } else {
            out.append('{');
            boolean first = true;
            for (String key : keys(node)) {
                if (!first) out.append(',');
                first = false;
                out.append(quote(key)).append(':');
                write(node.get(key), out);
            }
            out.append('}');
        }
    }

    /** JavaScript's default number-to-string conversion for finite doubles. */
    public static String number(double value) {
        if (!Double.isFinite(value)) return "null";
        if (value == 0) return "0";
        if (value % 1 == 0 && Math.abs(value) < 1e21) return Long.toString((long) value);
        String text = Double.toString(value);
        int exponent = text.indexOf('E');
        if (exponent < 0) return text;
        String mantissa = text.substring(0, exponent);
        if (mantissa.endsWith(".0")) mantissa = mantissa.substring(0, mantissa.length() - 2);
        String power = text.substring(exponent + 1);
        int magnitude = Integer.parseInt(power);
        if (magnitude >= -6 && magnitude < 21) return java.math.BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
        return mantissa + "e" + (magnitude > 0 ? "+" : "") + magnitude;
    }

    /** {@code JSON.stringify(string)}, including escapes for control characters and lone surrogates. */
    public static String quote(String text) {
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    boolean lone = Character.isHighSurrogate(c)
                            ? i + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(i + 1))
                            : Character.isLowSurrogate(c) && (i == 0 || !Character.isHighSurrogate(text.charAt(i - 1)));
                    if (c < 0x20 || lone) out.append(String.format("\\u%04x", (int) c));
                    else out.append(c);
                }
            }
        }
        return out.append('"').toString();
    }

    /** JavaScript {@code /\s/}: WhiteSpace and LineTerminator code units. */
    public static boolean isSpace(char c) {
        return c == '\t' || c == '\n' || c == 0x0b || c == '\f' || c == '\r' || c == ' ' || c == 0xa0 || c == 0x1680
                || c >= 0x2000 && c <= 0x200a || c == 0x2028 || c == 0x2029 || c == 0x202f || c == 0x205f || c == 0x3000
                || c == 0xfeff;
    }

    /** {@code String.prototype.trim}. */
    public static String trim(String text) {
        int start = 0;
        int end = text.length();
        while (start < end && isSpace(text.charAt(start))) start++;
        while (end > start && isSpace(text.charAt(end - 1))) end--;
        return text.substring(start, end);
    }
}
