package dmmt.online;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** The published actors carry their owning player's colour, which the character pickers show for offline players too. */
class ActorOwnerColorTest {
    @Test
    void publishesTheOwningPlayersColourWithTheActor() {
        var campaign = Campaign.builder().id("campaign").build();
        campaign.getPlayers().add(Campaign.Player.builder().id("p1").name("Rowan").color("#80d8ff").build());
        campaign.getPlayers().add(Campaign.Player.builder().id("p2").name("Sage").build());
        var builder = new OnlineStateBuilder(path -> null);

        var owned = builder.actorNode(Campaign.Actor.builder().id("a1").name("Aria").ownerId("p1").build(), campaign, null);
        assertEquals("#80d8ff", owned.path("ownerColor").asText());

        var uncoloured = builder.actorNode(Campaign.Actor.builder().id("a2").name("Bo").ownerId("p2").build(), campaign, null);
        var npc = builder.actorNode(Campaign.Actor.builder().id("a3").name("Wisp").build(), campaign, null);
        assertFalse(uncoloured.has("ownerColor"));
        assertFalse(npc.has("ownerColor"));
    }
}
