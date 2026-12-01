package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.Map;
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
     * <p>{@code disabledActors} is required and must be the same set the browser uses for this session: the IDs of
     * disabled actors whose copied (copycat) automation is unavailable ({@code setDisabledCopycatSources} in
     * copycat.ts, fed from the actors marked disabled). Passing an empty set when actors are disabled would let
     * effect-granted features from disabled sources count on the host.
     */
    static HostEnv forSheet(JsonNode sheet, String actorId, HostActor.Stats stats, Set<String> disabledActors,
                            Map<String, ?> extra) {
        Map<String, Object> roots = new LinkedHashMap<>();
        roots.put("character", SheetQueries.characterOf(sheet));
        roots.putAll(extra);
        return of(HostActor.fromSheet(sheet, actorId, stats), SheetQueries.fromSheet(sheet, disabledActors), roots);
    }
}
