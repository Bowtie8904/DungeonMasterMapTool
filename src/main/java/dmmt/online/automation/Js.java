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

    /**
     * JavaScript {@code Number(x)} of a saved JSON value (task R2): undefined (absent) is NaN, null and false 0, true 1,
     * strings parsed as {@code Number(string)} does, a one-element array by its element, anything else NaN.
     */
    public static double toNumber(JsonNode value) {
        if (value == null || value.isMissingNode()) return Double.NaN;
        if (value.isNull()) return 0;
        if (value.isNumber()) return value.doubleValue();
        if (value.isBoolean()) return value.booleanValue() ? 1 : 0;
        if (value.isTextual()) return toNumber(value.textValue());
        if (value.isArray()) return value.isEmpty() ? 0 : value.size() == 1 && !value.get(0).isContainerNode() ? toNumber(value.get(0)) : Double.NaN;
        return Double.NaN;
    }

    /** JavaScript {@code Number(string)}: a trimmed decimal, {@code Infinity} or a {@code 0x}/{@code 0o}/{@code 0b} literal; else NaN. */
    public static double toNumber(String text) {
        String trimmed = trim(text);
        if (trimmed.isEmpty()) return 0;
        if (trimmed.matches("[+-]?Infinity")) return trimmed.startsWith("-") ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY;
        try {
            if (trimmed.matches("0[xX][0-9a-fA-F]+")) return new java.math.BigInteger(trimmed.substring(2), 16).doubleValue();
            if (trimmed.matches("0[oO][0-7]+")) return new java.math.BigInteger(trimmed.substring(2), 8).doubleValue();
            if (trimmed.matches("0[bB][01]+")) return new java.math.BigInteger(trimmed.substring(2), 2).doubleValue();
            if (trimmed.matches("[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?")) return Double.parseDouble(trimmed);
        } catch (NumberFormatException ignored) {
            return Double.NaN;
        }
        return Double.NaN;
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

    /**
     * JavaScript's {@code Number.prototype.toString()} for finite doubles (ECMA-262 Number::toString), with
     * {@code "null"} for nonfinite values as {@code JSON.stringify} writes them. The shortest round-trip digits come from
     * {@link Double#toString} (shortest since JDK 19) and are laid out by the ECMAScript rules: plain notation for
     * decimal exponents from -6 to 20, exponent form ({@code 1e+21}, {@code 1e-7}) outside it.
     */
    public static String number(double value) {
        if (!Double.isFinite(value)) return "null";
        if (value == 0) return "0";
        double magnitude = Math.abs(value);
        java.math.BigDecimal decimal = new java.math.BigDecimal(Double.toString(magnitude)).stripTrailingZeros();
        if (decimal.precision() == 2) decimal = oneDigit(magnitude, decimal);
        String digits = decimal.unscaledValue().toString();
        int k = digits.length();
        int n = k - decimal.scale();
        StringBuilder out = new StringBuilder(value < 0 ? "-" : "");
        if (k <= n && n <= 21) {
            out.append(digits).append("0".repeat(n - k));
        } else if (0 < n && n <= 21) {
            out.append(digits, 0, n).append('.').append(digits, n, k);
        } else if (-6 < n && n <= 0) {
            out.append("0.").append("0".repeat(-n)).append(digits);
        } else {
            out.append(digits.charAt(0));
            if (k > 1) out.append('.').append(digits, 1, k);
            out.append('e').append(n - 1 >= 0 ? "+" : "-").append(Math.abs(n - 1));
        }
        return out.toString();
    }

    /**
     * {@link Double#toString} renders at least two significant digits ({@code 4.9E-324}), where ECMAScript takes the
     * shortest round-tripping digits ({@code 5e-324}). Returns the closest one-digit decimal that still round-trips,
     * or {@code twoDigits} when none does.
     */
    private static java.math.BigDecimal oneDigit(double magnitude, java.math.BigDecimal twoDigits) {
        java.math.BigDecimal exact = new java.math.BigDecimal(magnitude);
        java.math.BigDecimal low = twoDigits.setScale(twoDigits.scale() - 1, java.math.RoundingMode.FLOOR);
        java.math.BigDecimal high = low.add(java.math.BigDecimal.ONE.scaleByPowerOfTen(-low.scale()));
        java.math.BigDecimal best = null;
        for (java.math.BigDecimal candidate : List.of(low, high)) {
            if (candidate.signum() == 0 || Double.parseDouble(candidate.toString()) != magnitude) continue;
            if (best == null || candidate.subtract(exact).abs().compareTo(best.subtract(exact).abs()) < 0) best = candidate;
        }
        return best == null ? twoDigits : best.stripTrailingZeros();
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
