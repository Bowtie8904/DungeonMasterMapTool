package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.protocol.ServerMessage;
import dmmt.online.text.TextCatalog;
import dmmt.service.JsonMappers;
import io.javalin.Javalin;
import io.javalin.http.Context;
import dmmt.log.Log;

/**
 * Base of the services an {@link OnlineSessionServer} is made of: the shared collaborators of the {@link ServerContext},
 * the other services, and the JSON reply helpers of the HTTP handlers. State a service guards with {@link #lock} is named
 * in that service's javadoc.
 */
abstract class SessionService {
    static final ObjectMapper MAPPER = JsonMappers.MAPPER;
    /** Named after the concrete service, so each service's lines show their own source. */
    final Log LOG = Log.of(getClass());

    final ServerContext session;
    /** The server's shared monitor ({@link ServerContext#lock}). */
    final Object lock;
    final OnlineSessionServer.Config config;
    final CampaignStore store;
    final CampaignNotes notes;
    final AssetRegistry assets;
    final OnlineSessionServer.Host host;
    final HostCatalog hostCatalog;

    SessionService(ServerContext session) {
        this.session = session;
        this.lock = session.lock;
        this.config = session.config;
        this.store = session.store;
        this.notes = session.notes;
        this.assets = session.assets;
        this.host = session.host;
        this.hostCatalog = session.hostCatalog;
    }

    final Campaign campaign() {
        return session.campaign();
    }

    final TextCatalog texts() {
        return session.texts();
    }

    final OnlineSessionServer server() {
        return session.server;
    }

    final ClientChannels channels() {
        return session.channels;
    }

    final PlayerSessions players() {
        return session.players;
    }

    final MapPublisher maps() {
        return session.maps;
    }

    final ChatService chat() {
        return session.chat;
    }

    /**
     * Deletes the prompt chat message an ended map panel (reaction roll, group action) names as {@code prompt: {id, ts}} from every
     * chat; a failure is logged (the panel still ends). Panels saved before they named their prompt keep it.
     */
    final void deletePrompt(JsonNode panel) {
        JsonNode prompt = panel.path("prompt");
        if (!prompt.has("id") || !prompt.has("ts")) return;
        String error = chat().dmDeleteMessage(prompt.path("id").asLong(), prompt.path("ts").asLong());
        if (error != null) LOG.warn("Could not delete the prompt of {}: {}", panel.path("id").asText(), error);
    }

    /** Records {@code message} as the prompt of {@code panel} (see {@link #deletePrompt}). */
    static void linkPrompt(ObjectNode panel, ObjectNode message) {
        panel.putObject("prompt").put("id", message.path("id").asLong()).put("ts", message.path("ts").asLong());
    }

    /** The panels of {@code before} that {@code after} no longer has (by id). */
    static java.util.List<ObjectNode> ended(java.util.List<ObjectNode> before, java.util.List<ObjectNode> after) {
        return before.stream()
                .filter(old -> after.stream().noneMatch(p -> p.path("id").asText().equals(old.path("id").asText()))).toList();
    }

    final DiceService dice() {
        return session.dice;
    }

    final DiceThrowService diceThrows() {
        return session.diceThrows;
    }

    final SheetStore sheets() {
        return session.sheets;
    }

    final SheetCommits commits() {
        return session.commits;
    }

    final LinkedActorCopies linked() {
        return session.linked;
    }

    final SheetService sheetApi() {
        return session.sheetApi;
    }

    final DeathMoveService deaths() {
        return session.deaths;
    }

    final CardSharingService cards() {
        return session.cards;
    }

    final PartyInventoryService party() {
        return session.party;
    }

    final DicePresetService dicePresets() {
        return session.presets;
    }

    final ItemLinkService itemLinks() {
        return session.itemLinks;
    }

    final PotionService potions() {
        return session.potions;
    }

    final FeatureSteps steps() {
        return session.steps;
    }

    final RestService rest() {
        return session.rest;
    }

    final FeatureClaims claims() {
        return session.claims;
    }

    final SceneService scenes() {
        return session.scenes;
    }

    final FeatureService features() {
        return session.features;
    }

    final TagTeamService tagTeams() {
        return session.tagTeams;
    }

    final GroupActionService groupActions() {
        return session.groupActions;
    }

    final ReactionRollService reactionRolls() {
        return session.reactionRolls;
    }

    final AutomationBatchEndpoint batches() {
        return session.batches;
    }

    final CatalogEndpoints catalog() {
        return session.catalog;
    }

    final HandoutAssetEndpoints files() {
        return session.files;
    }

    final GameSocket socket() {
        return session.socket;
    }

    /** Registers this service's HTTP and WebSocket routes; called once when hosting starts. */
    void registerRoutes(Javalin app) {
    }

    static void json(Context ctx, int status, JsonNode body) {
        ctx.status(status).contentType("application/json").result(body.toString());
    }

    /** The socket text of a server message. */
    static String messageJson(ServerMessage message) {
        try {
            return MAPPER.writeValueAsString(message);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("Could not write a " + message.type() + " message", e);
        }
    }

    /** A server message as a JSON tree, for a message that is extended, stored or handed to the desktop host. */
    static ObjectNode messageTree(ServerMessage message) {
        return MAPPER.valueToTree(message);
    }

    static ObjectNode errorBody(String message) {
        return MAPPER.createObjectNode().put("error", message);
    }
}
