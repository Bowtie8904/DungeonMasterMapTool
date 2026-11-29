package dmmt.remote;

import dmmt.model.DmProject;
import dmmt.online.Campaign;
import dmmt.service.JsonMappers;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RemoteActorLightsTest {
    @Test
    void olderHostsRejectTheOptionalDomainWithoutChangingCompatibilityOrApplyingAnEdit() {
        var host = new RemoteOperations(Runnable::run);
        var baseline = host.exchange(new RemoteOperations.Query(null, null, null, null), () -> {}).join();
        var command = new RemoteOperations.Command(baseline.sessionId(), UUID.randomUUID(), 1,
                "actorLights", "update", JsonMappers.create().createObjectNode());
        var result = host.exchange(new RemoteOperations.Query(command, null, null, null), () -> {}).join();
        assertEquals(RemoteOperations.Status.FAILED, result.status());
        assertEquals("Host operation domain is unavailable.", result.error());
        assertEquals(2, result.nextSequence());
    }

    @Test
    void forwardsEditsAndResetsButRejectsChangedMapsInvalidValuesAndHostFailures() {
        UUID context = UUID.randomUUID();
        var mapper = JsonMappers.create();
        var before = new Campaign.ActorLightSettings(6, "#FFB35C", 1, true, true,
                DmProject.RevealMode.WHILE_LIT, 0.22, 1.4);
        var after = new Campaign.ActorLightSettings(12, "#A8C8FF", 0.4, false, false,
                DmProject.RevealMode.NONE, 0, 1.4);
        var calls = new AtomicInteger();
        var endpoint = new RemoteActorLights(() -> context, (id, expected, settings) -> {
            assertEquals("equipment-torch-token", id);
            assertEquals(before, expected);
            assertTrue(settings == null || settings.equals(after));
            calls.incrementAndGet();
        });
        var payload = mapper.createObjectNode().put("context", context.toString()).put("lightId", "equipment-torch-token");
        payload.set("before", mapper.valueToTree(before));
        payload.set("after", mapper.valueToTree(after));
        assertTrue(endpoint.execute("update", payload).join().path("updated").asBoolean());
        payload.putNull("after");
        assertTrue(endpoint.execute("update", payload).join().path("updated").asBoolean());
        assertEquals(2, calls.get());
        payload.put("context", UUID.randomUUID().toString());
        assertThrows(CompletionException.class, () -> endpoint.execute("update", payload).join());
        payload.put("context", context.toString());
        payload.set("after", mapper.valueToTree(after));
        ((com.fasterxml.jackson.databind.node.ObjectNode) payload.get("after")).put("rangeTiles", -1);
        assertThrows(CompletionException.class, () -> endpoint.execute("update", payload).join());
        assertThrows(CompletionException.class, () -> endpoint.execute("unknown", payload).join());
        assertEquals(2, calls.get());
        payload.set("after", mapper.valueToTree(after));
        var failing = new RemoteActorLights(() -> context, (id, expected, settings) -> { throw new IOException("Disk unavailable."); });
        assertEquals("Disk unavailable.", assertThrows(CompletionException.class,
                () -> failing.execute("update", payload).join()).getCause().getMessage());
    }
}
