package dmmt.remote;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.online.Campaign;
import dmmt.service.JsonMappers;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/** Optional host-owned character light edits; campaign data never becomes a replica-owned map field. */
public final class RemoteActorLights implements RemoteOperations.Endpoint {
    @FunctionalInterface
    public interface Editor {
        void set(String lightId, Campaign.ActorLightSettings expected, Campaign.ActorLightSettings settings) throws IOException;
    }

    private final Supplier<UUID> context;
    private final Editor editor;

    public RemoteActorLights(Supplier<UUID> context, Editor editor) {
        this.context = context;
        this.editor = editor;
    }

    @Override
    public CompletableFuture<JsonNode> query(String action, JsonNode payload) {
        return CompletableFuture.failedFuture(new IOException("Use the token's published character light values."));
    }

    @Override
    public CompletableFuture<JsonNode> execute(String action, JsonNode payload) {
        try {
            if (!"update".equals(action)) throw new IOException("Unknown character light operation.");
            if (payload == null || !payload.isObject()
                    || !context.get().toString().equals(payload.path("context").asText()))
                throw new IOException("The host map changed; reopen the token menu.");
            String id = payload.path("lightId").asText();
            if (id.isBlank() || !payload.path("before").isObject() || !payload.has("after"))
                throw new IOException("Invalid character light edit.");
            var mapper = JsonMappers.create();
            var before = mapper.treeToValue(payload.get("before"), Campaign.ActorLightSettings.class);
            var after = payload.get("after").isNull() ? null
                    : mapper.treeToValue(payload.get("after"), Campaign.ActorLightSettings.class);
            editor.set(id, before, after);
            return CompletableFuture.completedFuture(mapper.createObjectNode().put("updated", true));
        } catch (IOException | IllegalArgumentException ex) {
            return CompletableFuture.failedFuture(ex);
        }
    }
}
