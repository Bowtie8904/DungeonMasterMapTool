package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Runtime values of the host evaluation subset, mirroring {@code RuntimeValue} in evaluate.ts without handles:
 * numbers are {@link Double}, plus {@link Boolean}, {@link String}, immutable {@link List}s, {@link Fields} records and
 * {@link Opt} optionals. The acting actor is the only handle; it is reachable only through its fields.
 */
public final class HostValues {
    private HostValues() { }

    /** A read-only record. Field order is insertion order, like the TypeScript records. */
    public interface Fields {
        boolean has(String key);

        /** The field's value; only called for keys where {@link #has} is true. */
        Object get(String key);

        List<String> keys();
    }

    /** An explicit optional, as returned by {@code first} and {@code at}. */
    public record Opt(boolean present, Object value) {
        public static final Opt ABSENT = new Opt(false, null);

        public static Opt of(Object value) {
            return new Opt(true, value);
        }
    }

    /** The acting actor's identity handle (the {@code actor} root). */
    static final class ActorHandle {
        static final ActorHandle INSTANCE = new ActorHandle();

        private ActorHandle() { }
    }

    /**
     * A resource handle ({@code ResourceHandle} in evaluate.ts, task R2): a core track ({@code kind} {@code track}, target the
     * track name), a shared pool ({@code pool}, target the pool key) or a source-local resource ({@code source}, target
     * {@code <source key>} and {@code resource} the resource ID). Its only field is {@code id}; handles compare by identity.
     */
    public record ResourceHandle(String actor, String kind, String target, String resource) {
        public static ResourceHandle track(String actor, String name) { return new ResourceHandle(actor, "track", name, null); }

        public static ResourceHandle pool(String actor, String key) { return new ResourceHandle(actor, "pool", key, null); }

        public static ResourceHandle local(String actor, String source, String id) { return new ResourceHandle(actor, "source", source, id); }

        /** {@code ResourceHandle.id}: the track name, the pool key or the local resource ID. */
        public String id() { return "source".equals(kind) ? resource : target; }
    }

    /** An entity handle ({@code EntityRef} in evaluate.ts, task R2): the declaring source's instance key and the entity ID. */
    public record EntityHandle(String source, String id) { }

    /** Records built by this class; their field values are already normalized (see {@link #normalize}). */
    private abstract static class Normalized implements Fields { }

    /** An immutable record; values are normalized with {@link #normalize}. */
    public static Fields record(Map<String, ?> values) {
        Map<String, Object> copy = new LinkedHashMap<>();
        values.forEach((key, value) -> copy.put(key, normalize(value, key)));
        Map<String, Object> fields = Collections.unmodifiableMap(copy);
        return new Normalized() {
            @Override public boolean has(String key) { return fields.containsKey(key); }
            @Override public Object get(String key) { return fields.get(key); }
            @Override public List<String> keys() { return List.copyOf(fields.keySet()); }
        };
    }

    /**
     * A record whose fields are computed when read, so unread derived stats are never computed. Each value is
     * normalized with {@link #normalize} when it is read.
     */
    public static Fields lazy(Map<String, ? extends Supplier<?>> getters) {
        Map<String, Supplier<?>> copy = Collections.unmodifiableMap(new LinkedHashMap<>(getters));
        return new Normalized() {
            @Override public boolean has(String key) { return copy.containsKey(key); }
            @Override public Object get(String key) { return normalize(copy.get(key).get(), key); }
            @Override public List<String> keys() { return List.copyOf(copy.keySet()); }
        };
    }

    /**
     * A caller-supplied value as a host runtime value: integral boxed numbers ({@link Integer}, {@link Long},
     * {@link Short}, {@link Byte}) become doubles, {@link Map}s with string keys become records, lists are copied with
     * normalized elements, JSON becomes data ({@link #fromJson}) and records from elsewhere are read through a
     * normalizing view. Anything else (null, {@link Float}, {@link java.math.BigDecimal}, arbitrary objects) fails
     * with a {@code value} error naming {@code where}, instead of being coerced or crashing evaluation later.
     */
    public static Object normalize(Object value, String where) {
        if (value instanceof Double || value instanceof Boolean || value instanceof String || value instanceof Normalized
                || value instanceof ActorHandle || value instanceof ResourceHandle || value instanceof EntityHandle) return value;
        if (value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte)
            return ((Number) value).doubleValue();
        if (value instanceof JsonNode json) {
            if (json.isNull() || json.isMissingNode()) throw unsupported(value, where);
            return fromJson(json);
        }
        if (value instanceof Opt opt) return opt.present() ? Opt.of(normalize(opt.value(), where)) : opt;
        if (value instanceof List<?> list) {
            List<Object> items = new ArrayList<>(list.size());
            for (int i = 0; i < list.size(); i++) items.add(normalize(list.get(i), where + "[" + i + "]"));
            return Collections.unmodifiableList(items);
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> fields = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key)) throw new EvaluationException("value", where + ": record keys must be strings");
                fields.put(key, normalize(entry.getValue(), where + "." + key));
            }
            return record(fields);
        }
        if (value instanceof Fields fields) {
            return new Normalized() {
                @Override public boolean has(String key) { return fields.has(key); }
                @Override public Object get(String key) { return normalize(fields.get(key), where + "." + key); }
                @Override public List<String> keys() { return fields.keys(); }
            };
        }
        throw unsupported(value, where);
    }

    private static EvaluationException unsupported(Object value, String where) {
        return new EvaluationException("value", where + ": " + (value == null ? "null" : value.getClass().getName())
                + " is not a host runtime value");
    }

    /** {@code describe()} from evaluate.ts; {@code null} stands for JavaScript {@code undefined}. */
    public static String describe(Object value) {
        if (value == null) return "nothing";
        if (value instanceof Double number) return "number " + numberText(number);
        if (value instanceof Boolean bool) return "boolean " + bool;
        if (value instanceof String text) return "string " + Js.quote(text.length() > 40 ? text.substring(0, 40) + "…" : text);
        if (value instanceof List<?> list) return "array of " + list.size();
        if (value instanceof ActorHandle) return "actor";
        if (value instanceof EntityHandle) return "entity";
        if (value instanceof ResourceHandle) return "resource";
        if (value instanceof Opt opt) return opt.present() ? "present optional " + describe(opt.value()) : "absent optional";
        if (value instanceof Fields) return "object";
        throw new IllegalStateException("Not a host runtime value: " + value.getClass().getName());
    }

    /** JavaScript {@code String(number)}, including nonfinite values. */
    public static String numberText(double value) {
        if (Double.isNaN(value)) return "NaN";
        if (Double.isInfinite(value)) return value > 0 ? "Infinity" : "-Infinity";
        return Js.number(value);
    }

    /**
     * Plain JSON data as runtime values: numbers become doubles, objects become records. JSON null (at any depth) is
     * rejected with a {@code value} error, so a malformed saved value surfaces as an evaluation diagnostic.
     */
    public static Object fromJson(JsonNode node) {
        if (node.isNumber()) return node.doubleValue();
        if (node.isTextual()) return node.textValue();
        if (node.isBoolean()) return node.booleanValue();
        if (node.isArray()) {
            List<Object> items = new ArrayList<>();
            node.forEach(item -> items.add(fromJson(item)));
            return Collections.unmodifiableList(items);
        }
        if (node.isObject()) {
            Map<String, Object> fields = new LinkedHashMap<>();
            for (String key : Js.keys(node)) fields.put(key, fromJson(node.get(key)));
            return record(fields);
        }
        throw new EvaluationException("value", "JSON " + Js.stringify(node) + " is not a runtime value");
    }

    /** {@code toJson()} from evaluate.ts for subset values: optionals become {@code {present, value?}}. */
    public static JsonNode toJson(Object value) {
        JsonNodeFactory json = JsonNodeFactory.instance;
        if (value instanceof Double number) return json.numberNode(number);
        if (value instanceof Boolean bool) return json.booleanNode(bool);
        if (value instanceof String text) return json.textNode(text);
        if (value instanceof List<?> list) {
            ArrayNode out = json.arrayNode();
            list.forEach(item -> out.add(toJson(item)));
            return out;
        }
        if (value instanceof Opt opt) {
            ObjectNode out = json.objectNode().put("present", opt.present());
            if (opt.present()) out.set("value", toJson(opt.value()));
            return out;
        }
        if (value instanceof Fields fields) {
            ObjectNode out = json.objectNode();
            for (String key : fields.keys()) out.set(key, toJson(fields.get(key)));
            return out;
        }
        throw new IllegalStateException("Cannot serialize " + describe(value));
    }
}
