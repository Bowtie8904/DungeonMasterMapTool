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
     * or null when the name is unavailable. Values must be host runtime values ({@link HostValues}).
     */
    Object root(String name);

    SheetQueries queries();

    /** An environment with fixed roots. */
    static HostEnv of(HostActor actor, SheetQueries queries, Map<String, ?> roots) {
        Map<String, Object> copy = new LinkedHashMap<>(roots);
        return new HostEnv() {
            @Override public HostActor actor() { return actor; }
            @Override public Object root(String name) { return copy.get(name); }
            @Override public SheetQueries queries() { return queries; }
        };
    }

    /**
     * An environment for a saved sheet: the actor read model and queries come from the sheet, {@code character} is the
     * sheet's identity and {@code extra} supplies the remaining roots (an {@code extra} entry wins).
     */
    static HostEnv forSheet(JsonNode sheet, String actorId, HostActor.Stats stats, Set<String> disabledActors,
                            Map<String, ?> extra) {
        Map<String, Object> roots = new LinkedHashMap<>();
        roots.put("character", SheetQueries.characterOf(sheet));
        roots.putAll(extra);
        return of(HostActor.fromSheet(sheet, actorId, stats), SheetQueries.fromSheet(sheet, disabledActors), roots);
    }
}
