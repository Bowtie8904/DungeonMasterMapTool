package dmmt.ui;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.online.text.TextCatalog;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The DM's view of the running Group Action Rolls (the host's group actions with their hidden Difficulty, docs/ONLINE_PLAY.md
 * "Group Action Rolls") as display rows with their shared texts: the heading facts (Difficulty or that the DM judges, the suggested
 * trait), the leader, each supporter's roll with its result, and the lead roll's bonus. {@link GroupActionOverlay} draws it; this
 * class has no JavaFX.
 */
public final class GroupActionPanelModel {
    private GroupActionPanelModel() {
    }

    /** A supporter's result: judged, marked by the DM, or still open (no Difficulty and not marked). */
    public enum Result { SUCCESS, FAILURE, OPEN }

    /**
     * A supporter's row: their name and roll label ({@code title}), the roll's total, the result with its text, and whether the DM
     * set it ({@code marked}; only then can it go back to the Difficulty's judgement, {@code judged}).
     */
    public record Support(String actorId, String title, String total, Result result, String resultText, boolean marked, boolean judged) {
    }

    /**
     * One running group action: {@code title} its heading, {@code facts} a line each (the Difficulty, the trait), {@code lead} the
     * leader's line, the supporters' rows ({@code noSupport} the line shown while there are none) and {@code bonus} the lead roll's
     * bonus line.
     */
    public record Group(String id, String title, List<String> facts, String lead, List<Support> supports, String noSupport, String bonus) {
    }

    /** The group actions of the host's list (an array; anything else is none). */
    public static List<Group> groups(JsonNode groups) {
        List<Group> out = new ArrayList<>();
        if (groups == null || !groups.isArray()) return out;
        for (JsonNode group : groups) out.add(group(group));
        return out;
    }

    static Group group(JsonNode group) {
        List<String> facts = new ArrayList<>();
        boolean judged = group.path("difficulty").isInt();
        facts.add(judged ? TextCatalog.sharedText("groupAction.dmPanel.difficulty", Map.of("difficulty", group.path("difficulty").asInt()))
                : TextCatalog.sharedText("groupAction.dmPanel.noDifficulty"));
        if (group.path("trait").isTextual())
            facts.add(TextCatalog.sharedText("groupAction.panel.trait", Map.of("trait", group.path("trait").asText())));
        List<Support> supports = new ArrayList<>();
        int modifier = 0;
        for (JsonNode participant : group.path("supporters")) {
            String name = participant.path("name").asText();
            JsonNode roll = participant.path("roll");
            Result result = !participant.path("success").isBoolean() ? Result.OPEN
                    : participant.path("success").asBoolean() ? Result.SUCCESS : Result.FAILURE;
            if (result == Result.SUCCESS) modifier++;
            if (result == Result.FAILURE) modifier--;
            String resultText = TextCatalog.sharedText(switch (result) {
                case SUCCESS -> "groupAction.panel.success";
                case FAILURE -> "groupAction.panel.failure";
                case OPEN -> "groupAction.dmPanel.open";
            });
            supports.add(new Support(participant.path("actorId").asText(),
                    TextCatalog.sharedText("groupAction.dmPanel.supportRoll", Map.of("name", name, "label", roll.path("label").asText())),
                    String.valueOf(roll.path("total").asInt()), result, resultText, participant.path("marked").asBoolean(), judged));
        }
        String lead = group.path("leader").isObject()
                ? TextCatalog.sharedText("groupAction.dmPanel.lead", Map.of("name", group.path("leader").path("name").asText()))
                : TextCatalog.sharedText("groupAction.panel.noLeader");
        return new Group(group.path("id").asText(), TextCatalog.sharedText("groupAction.panel.title"), facts, lead, supports,
                TextCatalog.sharedText("groupAction.panel.noSupport"), TextCatalog.sharedText("groupAction.panel.bonus", Map.of("modifier", (modifier >= 0 ? "+" : "") + modifier)));
    }
}
