package dmmt.app;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.app.editor.EditorHistory;
import dmmt.app.editor.EditorState;
import dmmt.model.DmProject;
import dmmt.model.FogMask;
import dmmt.online.Campaign;
import dmmt.online.OnlineSessionController;
import dmmt.service.JsonMappers;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import javafx.application.Platform;

/**
 * Changing a character's equipped light. The light belongs to the character in the online campaign, so a change
 * applies to every token of that character and is one undo step that also restores the fog the light revealed on the
 * players' maps. A DM Link client sends the change to the host instead.
 * <p>Runs on the JavaFX application thread.
 */
final class CharacterLights {
    private final EditorState state;
    private final EditorHistory history;
    private final StatusReporter reporter;
    private final LightEditing lightEditing;
    private final Host host;

    /** What character lights need from DM Link and Online Play. */
    interface Host {
        /** This editor is a DM Link client working on the host's map. */
        boolean remoteReplica();

        /** The DM Link client may edit now: the host confirmed the map and no edit gesture is under way. */
        boolean remoteEditsAllowed();

        /** The host map context the DM Link client works on. */
        UUID remoteContextId();

        /** Sends an operation to the DM Link host. */
        CompletableFuture<JsonNode> remoteCommand(String domain, String action, JsonNode payload);

        void reportRemoteError(IOException error);

        /** The Online Play session controller, or null before Online Play was opened. */
        OnlineSessionController onlineController();

        /** The players' maps kept aside while the DM edits another map. */
        Collection<OnlineMapCoordinator.ParkedOnlineMap> onlinePlayerMaps();

        /** The parked players' map entry that holds {@code players}, or null. */
        OnlineMapCoordinator.ParkedOnlineMap parkedOnlineMap(DmProject players);
    }

    CharacterLights(EditingContext context, LightEditing lightEditing, Host host) {
        this.state = context.state();
        this.history = context.history();
        this.reporter = context.reporter();
        this.lightEditing = lightEditing;
        this.host = host;
    }

    void setCharacterLight(String lightId, Campaign.ActorLightSettings settings, String label) throws IOException {
        var token = lightEditing.equipmentLightToken(lightId);
        if (token == null) throw new IllegalArgumentException("This token no longer has an equipped character light.");
        if (host.remoteReplica()) {
            if (!host.remoteEditsAllowed())
                throw new IOException("Wait for host confirmation and finish the current edit before changing character lights.");
            var mapper = JsonMappers.create();
            var payload = mapper.createObjectNode().put("context", host.remoteContextId().toString())
                    .put("lightId", lightId);
            payload.set("before", mapper.valueToTree(Campaign.ActorLightSettings.from(token.getEquipmentLight(),
                    state.getProject().getMap().getGrid().getPixelsPerCell())));
            payload.set("after", mapper.valueToTree(settings));
            host.remoteCommand("actorLights", "update", payload).whenComplete((reply, failure) -> Platform.runLater(() -> {
                if (failure != null) host.reportRemoteError(new IOException("Could not change character light.", failure));
                else reporter.status(label + ".");
            }));
            return;
        }
        OnlineSessionController online = host.onlineController();
        if (online == null) throw new IllegalArgumentException("Open Online Play before editing character lights.");
        String campaignId = token.getCampaignId(), actorId = token.getActorId();
        var previous = online.actorLightSettings(campaignId, actorId);
        List<DmProject> players = new ArrayList<>();
        List<FogMask.Snapshot> playerBefore = new ArrayList<>();
        for (OnlineMapCoordinator.ParkedOnlineMap entry : host.onlinePlayerMaps()) {
            DmProject parked = entry.map.project();
            if (parked == state.getProject() || parked.getFog().getMask() == null) continue;
            players.add(parked);
            playerBefore.add(parked.getFog().getMask().snapshot());
        }
        List<FogMask.Snapshot> playerAfter = new ArrayList<>();
        try {
            history.executeWithFog(label, () -> {
                applyCharacterLight(campaignId, actorId, settings);
                if (playerAfter.isEmpty()) {
                    for (DmProject parked : players) playerAfter.add(parked.getFog().getMask().snapshot());
                } else {
                    for (int i = 0; i < players.size(); i++) restorePlayerFog(players.get(i), playerAfter.get(i));
                }
            }, () -> {
                applyCharacterLight(campaignId, actorId, previous);
                for (int i = 0; i < players.size(); i++) restorePlayerFog(players.get(i), playerBefore.get(i));
            });
        } catch (UncheckedIOException ex) {
            throw ex.getCause();
        }
        reporter.status(label + ". Applies to every token for this character.");
    }

    private void restorePlayerFog(DmProject players, FogMask.Snapshot snapshot) {
        players.getFog().getMask().restore(snapshot);
        OnlineMapCoordinator.ParkedOnlineMap parked = host.parkedOnlineMap(players);
        if (parked != null) parked.lighting.markPersistentRevealsApplied(players);
    }

    private void applyCharacterLight(String campaignId, String actorId, Campaign.ActorLightSettings settings) {
        try {
            host.onlineController().setActorLightSettings(campaignId, actorId, settings);
        } catch (IOException | IllegalArgumentException ex) {
            throw new UncheckedIOException(ex instanceof IOException io ? io : new IOException(ex.getMessage(), ex));
        }
    }
}
