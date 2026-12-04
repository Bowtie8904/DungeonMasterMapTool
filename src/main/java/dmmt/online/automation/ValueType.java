package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Static value types of the v2 expression and parameter language; mirrors {@code ValueType} in schema.ts. */
public sealed interface ValueType {
    ValueType NUMBER = new Scalar("number");
    ValueType BOOLEAN = new Scalar("boolean");
    ValueType STRING = new Scalar("string");
    ValueType ACTOR = new Scalar("actor");
    ValueType ROLL = new Scalar("roll");
    ValueType ENTITY = new Scalar("entity");
    ValueType EFFECT = new Scalar("effect");
    ValueType RESOURCE = new Scalar("resource");

    /** {@code number}, {@code boolean}, {@code string} or a handle type. */
    record Scalar(String name) implements ValueType { }

    record ArrayType(ValueType element, double maxItems) implements ValueType { }

    /** Exact object shape. The field map is mutable because validation scopes bind results into it. */
    record ObjectType(Map<String, ValueType> fields) implements ValueType {
        public ObjectType() { this(new LinkedHashMap<>()); }
    }

    record EnumType(List<String> values) implements ValueType { }

    record OptionalType(ValueType inner) implements ValueType { }

    record DefinitionType(String kind) implements ValueType { }

    record CatalogType(String category) implements ValueType { }

    static ObjectType object(Object... namesAndTypes) {
        ObjectType type = new ObjectType();
        for (int i = 0; i < namesAndTypes.length; i += 2) type.fields().put((String) namesAndTypes[i], (ValueType) namesAndTypes[i + 1]);
        return type;
    }

    /** Reads a schema-valid {@code ValueType} JSON value. */
    static ValueType parse(JsonNode node) {
        if (node.isTextual()) return new Scalar(node.textValue());
        if (node.has("array")) return new ArrayType(parse(node.get("array")), node.get("maxItems").doubleValue());
        if (node.has("object")) {
            ObjectType type = new ObjectType();
            for (String key : Js.keys(node.get("object"))) type.fields().put(key, parse(node.get("object").get(key)));
            return type;
        }
        if (node.has("enum")) {
            List<String> values = new ArrayList<>();
            node.get("enum").forEach(value -> values.add(value.textValue()));
            return new EnumType(List.copyOf(values));
        }
        if (node.has("optional")) return new OptionalType(parse(node.get("optional")));
        if (node.has("definition")) return new DefinitionType(node.get("definition").textValue());
        return new CatalogType(node.get("catalog").textValue());
    }

    static Map<String, ValueType> parameters(JsonNode node) {
        Map<String, ValueType> parameters = new LinkedHashMap<>();
        if (node != null && node.isObject()) for (String key : Js.keys(node)) parameters.put(key, parse(node.get(key)));
        return parameters;
    }

    /** Deep copy, so that a forked scope can bind names without leaking them to its parent. */
    static ValueType copy(ValueType type) {
        if (type instanceof ObjectType object) {
            ObjectType copy = new ObjectType();
            object.fields().forEach((key, value) -> copy.fields().put(key, copy(value)));
            return copy;
        }
        return type;
    }

    /** Enumerations and catalog references behave as strings wherever a plain string is expected. */
    static ValueType scalarOf(ValueType type) {
        return type instanceof EnumType || type instanceof CatalogType ? STRING : type;
    }

    static boolean isAssignable(ValueType actual, ValueType expected) {
        if (expected instanceof OptionalType optional)
            return isAssignable(actual instanceof OptionalType inner ? inner.inner() : actual, optional.inner());
        if (actual instanceof OptionalType) return false;
        if (expected instanceof DefinitionType definition)
            return actual instanceof DefinitionType other && other.kind().equals(definition.kind());
        if (expected instanceof EnumType enumeration)
            return actual instanceof EnumType other && enumeration.values().containsAll(other.values());
        if (expected instanceof CatalogType catalog)
            return actual instanceof CatalogType other && other.category().equals(catalog.category());
        actual = scalarOf(actual);
        if (actual instanceof Scalar || expected instanceof Scalar) return actual.equals(expected);
        if (actual instanceof ArrayType array && expected instanceof ArrayType target)
            return array.maxItems() <= target.maxItems() && (array.maxItems() == 0 || isAssignable(array.element(), target.element()));
        if (actual instanceof ObjectType object && expected instanceof ObjectType target) {
            if (object.fields().size() != target.fields().size()) return false;
            for (Map.Entry<String, ValueType> field : object.fields().entrySet())
                if (!target.fields().containsKey(field.getKey()) || !isAssignable(field.getValue(), target.fields().get(field.getKey())))
                    return false;
            return true;
        }
        return false;
    }

    static String name(ValueType type) {
        return switch (type) {
            case Scalar scalar -> scalar.name();
            case ArrayType array -> "array<" + name(array.element()) + "> (at most " + Js.number(array.maxItems()) + ")";
            case EnumType enumeration -> "one of " + quoteAll(enumeration.values());
            case OptionalType optional -> "optional " + name(optional.inner());
            case DefinitionType definition -> definition.kind() + " definition";
            case CatalogType catalog -> catalog.category() + " catalog ID";
            case ObjectType ignored -> "object";
        };
    }

    static String quoteAll(List<String> values) {
        StringBuilder out = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) out.append(i == 0 ? "" : ",").append(Js.quote(values.get(i)));
        return out.append(']').toString();
    }
}
