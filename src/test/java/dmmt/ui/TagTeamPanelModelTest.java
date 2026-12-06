package dmmt.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dmmt.online.text.TextCatalog;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The DM's Tag Team Roll window model: the map state tagTeams as display rows with their shared texts. */
class TagTeamPanelModelTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode json(String text) throws Exception {
        return MAPPER.readTree(text.replace('\'', '"'));
    }

    private static String slotRoll(String name, String label) {
        return TextCatalog.sharedText("tagTeam.panel.slotRoll", Map.of("name", name, "label", label));
    }

    @Test
    void noTeamsWithoutAnArray() throws Exception {
        assertTrue(TagTeamPanelModel.teams(null).isEmpty());
        assertTrue(TagTeamPanelModel.teams(json("{}")).isEmpty());
        assertTrue(TagTeamPanelModel.teams(json("[]")).isEmpty());
    }

    /** Before the pick: one rolled participant with outcome and success, one waiting, no facts until every roll is in. */
    @Test
    void rollingShowsRollsAndWaitingParticipants() throws Exception {
        TagTeamPanelModel.Team team = TagTeamPanelModel.teams(json("[{'id':'t1','participants':["
                + "{'actorId':'a','name':'Ari','roll':{'label':'Attack','total':14,'outcome':'fear','success':true,'damaging':true}},"
                + "{'actorId':'b','name':'Bex'}]}]")).getFirst();
        assertEquals("t1", team.id());
        assertEquals(TextCatalog.sharedText("tagTeam.panel.title", Map.of("names", "Ari" + TextCatalog.sharedJoin("tagTeam.card.namesJoin") + "Bex")),
                team.title());
        TagTeamPanelModel.Slot ari = team.slots().get(0), bex = team.slots().get(1);
        assertEquals(slotRoll("Ari", "Attack"), ari.title());
        assertEquals("fear", ari.outcome());
        assertEquals(TextCatalog.sharedText("roll.outcome.fear"), ari.outcomeText());
        assertEquals(true, ari.success());
        assertEquals(TextCatalog.sharedText("tagTeam.card.success"), ari.successText());
        assertEquals("14", ari.total());
        assertEquals(TagTeamPanelModel.SlotState.ROLLED, ari.state());
        assertNull(ari.stateText());
        assertEquals("Bex", bex.title());
        assertEquals(TextCatalog.sharedText("tagTeam.panel.waiting"), bex.note());
        assertEquals(TagTeamPanelModel.SlotState.WAITING, bex.state());
        assertEquals(TagTeamPanelModel.NO_TOTAL, bex.total());
        assertTrue(team.facts().isEmpty());
        assertNull(team.damageHeading(), "No damage before the pick");
    }

    /** Every roll in and none picked: the picking line. */
    @Test
    void pickingLine() throws Exception {
        TagTeamPanelModel.Team team = TagTeamPanelModel.teams(json("[{'id':'t1','participants':["
                + "{'actorId':'a','name':'Ari','roll':{'label':'A','total':9,'outcome':'hope'}},"
                + "{'actorId':'b','name':'Bex','roll':{'label':'B','total':7,'outcome':'crit'}}]}]")).getFirst();
        assertEquals(List.of(TextCatalog.sharedText("tagTeam.panel.picking",
                Map.of("names", "Ari" + TextCatalog.sharedJoin("tagTeam.panel.namesJoin") + "Bex"))), team.facts());
        assertNull(team.slots().getFirst().success(), "No difficulty, no success");
    }

    /** After the pick: picked and not used marks, who picked, Fear added, Hope gained, damage rows (rolled, skipped, waiting) and the total. */
    @Test
    void afterThePickShowsTheResultAndTheDamage() throws Exception {
        TagTeamPanelModel.Team team = TagTeamPanelModel.teams(json("[{'id':'t1','chosen':'a','chosenBy':'b','outcome':'hope','success':true,"
                + "'fearAdded':0,'damageType':'magic','participants':["
                + "{'actorId':'a','name':'Ari','hopeClaimed':true,'roll':{'label':'Bolt','total':15,'outcome':'hope','damaging':true},"
                + "'damage':{'total':9,'type':'magic'}},"
                + "{'actorId':'b','name':'Bex','roll':{'label':'Slash','total':11,'outcome':'fear','damaging':true},'damage':{'total':6,'type':'physical'}},"
                + "{'actorId':'c','name':'Cy','roll':{'label':'Shot','total':8,'outcome':'fear','damaging':true},'damageSkipped':true},"
                + "{'actorId':'d','name':'Dee','roll':{'label':'Help','total':5,'outcome':'fear','damaging':false}}]}]")).getFirst();
        assertEquals(TagTeamPanelModel.SlotState.PICKED, team.slots().get(0).state());
        assertEquals(TextCatalog.sharedText("tagTeam.dmPanel.picked"), team.slots().get(0).stateText());
        assertEquals(TagTeamPanelModel.SlotState.UNUSED, team.slots().get(1).state());
        assertEquals(TextCatalog.sharedText("tagTeam.dmPanel.unused"), team.slots().get(1).stateText());
        assertEquals(List.of(TextCatalog.sharedText("tagTeam.panel.chosen", Map.of("name", "Ari", "by", "Bex")),
                TextCatalog.sharedText("tagTeam.panel.hopeClaimed", Map.of("names", "Ari"))), team.facts());
        assertEquals(TextCatalog.sharedText("tagTeam.panel.damage"), team.damageHeading());
        assertEquals(3, team.damage().size(), "Only the damaging participants");
        TagTeamPanelModel.DamageRow ari = team.damage().get(0), cy = team.damage().get(2);
        assertEquals(slotRoll("Ari", "Bolt"), ari.label());
        assertEquals("magic", ari.type());
        assertEquals(TextCatalog.sharedText("tagTeam.event.type.magic"), ari.typeText());
        assertEquals("9", ari.value());
        assertTrue(ari.rolled());
        assertEquals(TextCatalog.sharedText("tagTeam.dmPanel.damageSkipped"), cy.value());
        assertNull(cy.type());
        assertEquals(TextCatalog.sharedText("tagTeam.dmPanel.damageTotal", Map.of("total", 15, "type", TextCatalog.sharedText("tagTeam.event.type.magic"))),
                team.damageTotal());
    }

    /** A picked Fear result adds the Fear line; a damaging participant without damage waits; no total before a damage roll. */
    @Test
    void fearAndWaitingDamage() throws Exception {
        TagTeamPanelModel.Team team = TagTeamPanelModel.teams(json("[{'id':'t1','chosen':'a','chosenBy':'a','outcome':'fear','fearAdded':2,'participants':["
                + "{'actorId':'a','name':'Ari','roll':{'label':'Attack','total':12,'outcome':'fear','damaging':true}},"
                + "{'actorId':'b','name':'Bex','roll':{'label':'B','total':4,'outcome':'hope'}}]}]")).getFirst();
        assertEquals(List.of(TextCatalog.sharedText("tagTeam.panel.chosen", Map.of("name", "Ari", "by", "Ari")),
                TextCatalog.sharedText("tagTeam.panel.fearAdded", Map.of("count", 2))), team.facts());
        assertEquals(TextCatalog.sharedText("tagTeam.dmPanel.damageWaiting"), team.damage().getFirst().value());
        assertNull(team.damageTotal());
    }

    /** A failed pick needs no damage. */
    @Test
    void aFailureHasNoDamageSection() throws Exception {
        TagTeamPanelModel.Team team = TagTeamPanelModel.teams(json("[{'id':'t1','chosen':'a','chosenBy':'a','outcome':'hope','success':false,'participants':["
                + "{'actorId':'a','name':'Ari','roll':{'label':'Attack','total':3,'outcome':'hope','success':false,'damaging':true}}]}]")).getFirst();
        assertNull(team.damageHeading());
        assertTrue(team.damage().isEmpty());
        assertEquals(TextCatalog.sharedText("tagTeam.card.failure"), team.slots().getFirst().successText());
    }
}
