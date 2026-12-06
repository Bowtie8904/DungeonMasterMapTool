package dmmt.ui;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.online.text.TextCatalog;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The DM's read-only view of the running Tag Team Rolls (the map state {@code tagTeams}, docs/AUTOMATION_V2_SCHEMA.md "Tag Team
 * Rolls") as display rows with their shared texts: the heading with the participants' names, each participant's roll or that it is
 * still waiting, which roll was picked and which was not used, the facts after the pick (who picked, Fear added, Hope gained) and the
 * damage rows with their combined total. {@link TagTeamOverlay} draws it; this class has no JavaFX.
 */
public final class TagTeamPanelModel {
    /** Shown instead of a total while a participant has not rolled. */
    static final String NO_TOTAL = "—";

    private TagTeamPanelModel() {
    }

    /** Where a participant's roll stands. */
    public enum SlotState { WAITING, ROLLED, PICKED, UNUSED }

    /**
     * A participant's row: {@code title} their name with the roll's label, {@code outcome} {@code hope}, {@code fear} or {@code crit}
     * (null while waiting) with its text, the success text when the roll had a difficulty ({@code success} null otherwise), the total,
     * and {@code stateText} the picked or not-used mark (null before the pick).
     */
    public record Slot(String title, String note, String outcome, String outcomeText, Boolean success, String successText,
                       String total, SlotState state, String stateText) {
    }

    /** A damaging participant's damage row: their roll, the damage type (null until rolled) and the total or what it waits for. */
    public record DamageRow(String label, String type, String typeText, String value, boolean rolled) {
    }

    /**
     * One running Tag Team Roll: its heading, the participants' rows, the facts (a line each), the damage section heading (null
     * without a damage section), its rows and the combined total line (null until a damage roll is in).
     */
    public record Team(String id, String title, List<Slot> slots, List<String> facts, String damageHeading, List<DamageRow> damage,
                       String damageTotal) {
    }

    /** The teams of the map state {@code tagTeams} (an array; anything else is no team). */
    public static List<Team> teams(JsonNode teams) {
        List<Team> out = new ArrayList<>();
        if (teams == null || !teams.isArray()) return out;
        for (JsonNode team : teams) out.add(team(team));
        return out;
    }

    static Team team(JsonNode team) {
        List<String> names = new ArrayList<>();
        for (JsonNode participant : team.path("participants")) names.add(participant.path("name").asText());
        String title = TextCatalog.sharedText("tagTeam.panel.title", Map.of("names", String.join(TextCatalog.sharedJoin("tagTeam.card.namesJoin"), names)));
        String chosen = team.path("chosen").asText(null);
        List<Slot> slots = new ArrayList<>();
        for (JsonNode participant : team.path("participants")) slots.add(slot(participant, chosen));
        List<DamageRow> damage = new ArrayList<>();
        boolean damageSection = needsDamage(team) || anyDamage(team);
        if (damageSection) for (JsonNode participant : team.path("participants"))
            if (participant.path("roll").path("damaging").asBoolean() || participant.has("damage")) damage.add(damageRow(participant));
        return new Team(team.path("id").asText(), title, slots, facts(team, names, chosen),
                damageSection ? TextCatalog.sharedText("tagTeam.panel.damage") : null, damage,
                anyDamage(team) ? TextCatalog.sharedText("tagTeam.dmPanel.damageTotal", Map.of("total", damageTotal(team),
                        "type", TextCatalog.sharedText("tagTeam.event.type." + damageType(team)))) : null);
    }

    private static Slot slot(JsonNode participant, String chosen) {
        String name = participant.path("name").asText();
        JsonNode roll = participant.path("roll");
        if (!roll.isObject())
            return new Slot(name, TextCatalog.sharedText("tagTeam.panel.waiting"), null, null, null, null, NO_TOTAL, SlotState.WAITING, null);
        String outcome = outcome(roll.path("outcome").asText());
        Boolean success = roll.path("success").isBoolean() ? roll.path("success").asBoolean() : null;
        SlotState state = chosen == null ? SlotState.ROLLED : chosen.equals(participant.path("actorId").asText()) ? SlotState.PICKED : SlotState.UNUSED;
        String stateText = switch (state) {
            case PICKED -> TextCatalog.sharedText("tagTeam.dmPanel.picked");
            case UNUSED -> TextCatalog.sharedText("tagTeam.dmPanel.unused");
            default -> null;
        };
        return new Slot(TextCatalog.sharedText("tagTeam.panel.slotRoll", Map.of("name", name, "label", roll.path("label").asText())), null,
                outcome, TextCatalog.sharedText("roll.outcome." + outcome), success,
                success == null ? null : TextCatalog.sharedText(success ? "tagTeam.card.success" : "tagTeam.card.failure"),
                String.valueOf(roll.path("total").asInt()), state, stateText);
    }

    /** Picking (every roll in, none picked); after the pick who picked it, the Fear the GM gained and who gained Hope. */
    private static List<String> facts(JsonNode team, List<String> names, String chosen) {
        List<String> facts = new ArrayList<>();
        String namesJoin = TextCatalog.sharedJoin("tagTeam.panel.namesJoin");
        if (chosen == null) {
            boolean allRolled = !team.path("participants").isEmpty();
            for (JsonNode participant : team.path("participants")) allRolled &= participant.path("roll").isObject();
            if (allRolled) facts.add(TextCatalog.sharedText("tagTeam.panel.picking", Map.of("names", String.join(namesJoin, names))));
            return facts;
        }
        facts.add(TextCatalog.sharedText("tagTeam.panel.chosen", Map.of("name", name(team, chosen),
                "by", name(team, team.path("chosenBy").asText("")))));
        if (team.path("fearAdded").asInt(0) > 0)
            facts.add(TextCatalog.sharedText("tagTeam.panel.fearAdded", Map.of("count", team.path("fearAdded").asInt())));
        String outcome = team.path("outcome").asText("");
        List<String> claimed = new ArrayList<>();
        for (JsonNode participant : team.path("participants"))
            if (participant.path("hopeClaimed").asBoolean()) claimed.add(participant.path("name").asText());
        if (("hope".equals(outcome) || "crit".equals(outcome)) && !claimed.isEmpty())
            facts.add(TextCatalog.sharedText("tagTeam.panel.hopeClaimed", Map.of("names", String.join(namesJoin, claimed))));
        return facts;
    }

    private static DamageRow damageRow(JsonNode participant) {
        String label = TextCatalog.sharedText("tagTeam.panel.slotRoll", Map.of("name", participant.path("name").asText(),
                "label", participant.path("roll").path("label").asText()));
        JsonNode damage = participant.path("damage");
        if (damage.isObject()) {
            String type = "magic".equals(damage.path("type").asText()) ? "magic" : "physical";
            return new DamageRow(label, type, TextCatalog.sharedText("tagTeam.event.type." + type), String.valueOf(damage.path("total").asInt()), true);
        }
        return new DamageRow(label, null, null, TextCatalog.sharedText(participant.path("damageSkipped").asBoolean()
                ? "tagTeam.dmPanel.damageSkipped" : "tagTeam.dmPanel.damageWaiting"), false);
    }

    private static String outcome(String outcome) {
        return "crit".equals(outcome) || "fear".equals(outcome) ? outcome : "hope";
    }

    private static String name(JsonNode team, String actorId) {
        for (JsonNode participant : team.path("participants"))
            if (actorId.equals(participant.path("actorId").asText())) return participant.path("name").asText();
        return "";
    }

    /** A roll was picked, it did not fail, and a participant's roll deals damage (as TagTeamRules.needsDamage). */
    private static boolean needsDamage(JsonNode team) {
        if (!team.has("chosen") || team.path("success").isBoolean() && !team.path("success").asBoolean()) return false;
        for (JsonNode participant : team.path("participants")) if (participant.path("roll").path("damaging").asBoolean()) return true;
        return false;
    }

    private static boolean anyDamage(JsonNode team) {
        for (JsonNode participant : team.path("participants")) if (participant.has("damage")) return true;
        return false;
    }

    private static int damageTotal(JsonNode team) {
        int total = 0;
        for (JsonNode participant : team.path("participants")) total += participant.path("damage").path("total").asInt();
        return total;
    }

    /** The chosen damage type, else the first damage roll's, else physical. */
    private static String damageType(JsonNode team) {
        String type = team.path("damageType").asText("");
        if (type.isEmpty()) for (JsonNode participant : team.path("participants"))
            if (type.isEmpty() && participant.path("damage").path("type").isTextual()) type = participant.path("damage").path("type").asText();
        return "magic".equals(type) ? "magic" : "physical";
    }
}
