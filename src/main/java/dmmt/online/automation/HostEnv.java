package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Evaluation environment of the host subset, mirroring {@code EvalEnv} in evaluate.ts without handles: the acting
 * actor, its sheet queries and the other top-level scope names.
 */
public interface HostEnv {
    /** The acting actor ({@code actor.*}), or null when no actor is available. */
    HostActor actor();

    /**
     * A top-level scope value other than {@code actor} ({@code source}, {@code gm}, {@code params}, {@code results}...),
     * or null when the name is unavailable. Values are normalized with {@link HostValues#normalize} when read, so boxed
     * integers become doubles and unsupported types fail with a {@code value} error.
     */
    Object root(String name);

    SheetQueries queries();

    /** {@code track(name)} (task R2): a handle of the acting actor's core track; the name is already checked. */
    default Object track(String name) {
        HostActor actor = actor();
        return HostValues.ResourceHandle.track(actor == null ? "" : actor.id(), name);
    }

    /**
     * {@code resource(id)} (task R2): a handle of a resource the running source declares or binds. Without a running source
     * no resource is declared, so this fails as evaluate.ts's runtime does for an undeclared one.
     */
    default Object resource(String id) {
        throw new EvaluationException("reference", "Undeclared source resource \"" + id + "\"; pass a resource handle explicitly");
    }

    /** An entity's saved record ({@code entity(ref)} in evaluate.ts, task R2): {@code id}, {@code kind}, {@code name}, {@code stats}. */
    default HostValues.Fields entity(HostValues.EntityHandle ref) {
        throw new EvaluationException("reference", "Entity \"" + ref.id() + "\" no longer exists");
    }

    /** {@code optionTag(id)} (task R2): the roll option tag of the running source, or null where there is none (the host never has one). */
    default String optionTag(String optionId) {
        return null;
    }

    /** An environment with fixed roots, normalized now with {@link HostValues#normalize} (bad roots fail here). */
    static HostEnv of(HostActor actor, SheetQueries queries, Map<String, ?> roots) {
        Map<String, Object> copy = new LinkedHashMap<>();
        roots.forEach((name, value) -> copy.put(name, HostValues.normalize(value, name)));
        return new HostEnv() {
            @Override public HostActor actor() { return actor; }
            @Override public Object root(String name) { return copy.get(name); }
            @Override public SheetQueries queries() { return queries; }
        };
    }

    /**
     * An environment for a saved sheet: the actor read model and queries come from the sheet, {@code character} is the
     * sheet's identity and {@code extra} supplies the remaining roots (an {@code extra} entry wins).
     *
     * <p>Nothing is read or normalized when the environment is built: the actor, the queries and each root are built
     * on first use and memoized, so malformed sheet data or an unsupported {@code extra} value (including null) fails
     * as an {@link EvaluationException} with code {@code value} inside the evaluation that reads it, where the caller
     * reports it as that expression's diagnostic.
     *
     * <p>{@code disabledActors} is required and must be the same set the browser uses for this session: the IDs of
     * disabled actors whose copied (copycat) automation is unavailable ({@code setDisabledCopycatSources} in
     * copycat.ts, fed from the actors marked disabled). Passing an empty set when actors are disabled would let
     * effect-granted features from disabled sources count on the host.
     */
    static HostEnv forSheet(JsonNode sheet, String actorId, HostActor.Stats stats, Set<String> disabledActors,
                            Map<String, ?> extra) {
        Objects.requireNonNull(disabledActors, "disabledActors is required (the session's disabled actor IDs)");
        Set<String> disabled = Set.copyOf(disabledActors);
        Map<String, Object> raw = new LinkedHashMap<>(extra);
        Map<String, Object> normalized = new HashMap<>();
        return new HostEnv() {
            private HostActor actor;
            private SheetQueries queries;

            @Override public HostActor actor() {
                if (actor == null) actor = HostActor.fromSheet(sheet, actorId, stats);
                return actor;
            }

            @Override public Object root(String name) {
                if (normalized.containsKey(name)) return normalized.get(name);
                Object value;
                if (raw.containsKey(name)) value = HostValues.normalize(raw.get(name), name);
                else if (name.equals("character")) value = SheetQueries.characterOf(sheet);
                else return null;
                normalized.put(name, value);
                return value;
            }

            @Override public SheetQueries queries() {
                if (queries == null) queries = SheetQueries.fromSheet(sheet, disabled);
                return queries;
            }
        };
    }
}
