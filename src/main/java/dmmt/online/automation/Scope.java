package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static dmmt.online.automation.CatalogValidationException.reject;
import static dmmt.online.automation.StepTree.text;
import static dmmt.online.automation.StepTree.type;
import static dmmt.online.automation.ValueType.*;

/**
 * The expression scope a rule's values are checked in: the source's declarations, the trigger's {@code event} and the
 * bindings earlier steps add. Mirrors web/src/automation-v2/validate/scope.ts.
 */
final class Scope {
    private Scope() { }

    record Binding(String pool, String access) { }

    /** A source's declarations: resources, pool bindings, counters, state, entity kinds and mode groups. */
    static final class Declarations {
        /** Local resource IDs: declared resources and pool bindings. */
        final Set<String> resources = new LinkedHashSet<>();
        /** Pool bindings by local ID. */
        final Map<String, Binding> bindings = new LinkedHashMap<>();
        /** Pools this source shares through its own resources. */
        final Set<String> pools = new LinkedHashSet<>();
        final Set<String> counters = new LinkedHashSet<>();
        final Map<String, ValueType> states = new LinkedHashMap<>();
        final Map<String, Set<String>> entities = new LinkedHashMap<>();
        final Set<String> modes = new LinkedHashSet<>();
    }

    /**
     * Where values are checked. {@code inventory} is null inside templates, where it is unknown; {@code stats} are the stat
     * names every createEntity step of the source declares and {@code rules} the source's rules, for references to another
     * rule of the same source; both are null inside templates.
     */
    record Context(Map<String, ValueType> scope, Declarations declared, JsonNode trigger, Boolean inventory, Set<String> stats,
                   List<JsonNode> rules) {
        Context withScope(Map<String, ValueType> scope) {
            return new Context(scope, declared, trigger, inventory, stats, rules);
        }

        Context with(String name, ValueType type) {
            Map<String, ValueType> next = new LinkedHashMap<>(scope);
            next.put(name, type);
            return withScope(next);
        }

        Context fork() {
            Map<String, ValueType> next = new LinkedHashMap<>();
            scope.forEach((key, value) -> next.put(key, ValueType.copy(value)));
            return withScope(next);
        }
    }

    /** Where a step stands: directly in a rule ({@code topLevel}) or nested, and its position among its sibling steps. */
    record StepPlace(boolean topLevel, List<JsonNode> siblings, int index) { }

    /** The marked HP, Stress and Armor Slots and the Hope as the rest started. */
    private static ObjectType restStart() {
        return object("hp", NUMBER, "stress", NUMBER, "armor", NUMBER, "hope", NUMBER);
    }

    static ValueType eventScope(String event) {
        return switch (event) {
            // Every rest event also reads the character as the rest started (`event.rest.start`).
            case "rest.started", "rest.completed", "rest.ended" -> object("rest", object("kind", STRING, "start", restStart()));
            case "rest.move" -> object("rest", object("kind", STRING, "move", STRING, "ally", BOOLEAN, "start", restStart()));
            // A die of a posted rest report (its position on the report, dice text and value).
            case "rest.reported" -> object("rest", object("kind", STRING, "die", object("index", NUMBER, "expression", STRING, "value", NUMBER)));
            // A mitigation's consequences also read the HP the damage would have marked without the option.
            case "damage.before" -> object("damage", object("amount", NUMBER, "severity", NUMBER, "markedHp", NUMBER, "type", STRING,
                    "markedHpWithout", NUMBER));
            // After the damage, also the Armor Slots the damage and its costs marked.
            case "damage.after" -> object("damage", object("amount", NUMBER, "severity", NUMBER, "markedHp", NUMBER, "type", STRING,
                    "armorMarked", NUMBER));
            case "damage.dealt" -> object("damage", object("amount", NUMBER, "type", STRING));
            // Damage application versus any other saved sheet change, with the Stress that change marked.
            case "hp.marked" -> object("marked", object("count", NUMBER, "damage", BOOLEAN, "stress", NUMBER));
            case "action.used" -> object("action", object("source", STRING));
            case "attack.made" -> object("roll", ROLL);
            case "effect.applied", "effect.removed" -> object("effect", object("key", STRING, "kind", STRING));
            // Why the effect expired: "duration" (a rest, scene or session ended it) or "lifecycle" (an end or while).
            case "effect.expired" -> object("effect", object("key", STRING, "kind", STRING, "cause", STRING));
            // Entities a summonEntities step added to one of the source's entity pools.
            case "entities.summoned" -> object("entities", object("resource", STRING, "count", NUMBER));
            // The Armor Slots an Armor clear asked for and the ones it cleared.
            case "armor.cleared" -> object("armor", object("requested", NUMBER, "cleared", NUMBER));
            default -> null;
        };
    }

    static Map<String, ValueType> scopeFor(Declarations declared, Map<String, ValueType> parameters, JsonNode trigger) {
        Map<String, ValueType> scope = new LinkedHashMap<>();
        scope.put("actor", ACTOR);
        scope.put("source", object("id", STRING, "name", STRING, "category", STRING));
        scope.put("gm", object("fear", NUMBER));
        ObjectType resources = new ObjectType();
        declared.resources.forEach(id -> resources.fields().put(id, NUMBER));
        scope.put("resources", resources);
        ObjectType state = new ObjectType();
        state.fields().putAll(declared.states);
        scope.put("state", state);
        ObjectType entities = new ObjectType();
        declared.entities.keySet().forEach(kind -> entities.fields().put(kind, new ArrayType(ENTITY, 1000)));
        scope.put("entities", entities);
        ObjectType modes = new ObjectType();
        declared.modes.forEach(group -> modes.fields().put(group, STRING));
        scope.put("modes", modes);
        scope.put("character", object("class", STRING, "subclass", STRING, "ancestries", new ArrayType(STRING, 2), "community", STRING,
                "ancestry", STRING, "ancestryFeature", new OptionalType(STRING)));
        ObjectType params = new ObjectType();
        parameters.forEach((key, value) -> params.fields().put(key, ValueType.copy(value)));
        scope.put("params", params);
        scope.put("results", new ObjectType());
        scope.put("locals", new ObjectType());
        if (trigger != null && "roll".equals(type(trigger)))
            scope.put("event", object("roll", "before".equals(text(trigger, "phase")) ? Expressions.rollContext() : ROLL));
        // A claim rule reads the inviting character as event.claim.source.
        if (trigger != null && "claim".equals(type(trigger))) scope.put("event", object("claim", object("source", ACTOR)));
        if (trigger != null && "event".equals(type(trigger))) {
            ValueType event = eventScope(text(trigger, "event"));
            if (event != null) scope.put("event", event);
        }
        return scope;
    }

    /** Adds {@code root.name} (a step's {@code as} result or a loop's local) to the context's scope. */
    static void bind(String name, ValueType type, String path, Context context, String root) {
        if (!(context.scope().get(root) instanceof ObjectType values)) throw reject(path, "scope", "Invalid " + root + " scope");
        if (values.fields().containsKey(name)) throw reject(path, "duplicate", "Binding \"" + root + "." + name + "\" already exists");
        values.fields().put(name, type);
    }
}
