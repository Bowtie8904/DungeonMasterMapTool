package dmmt.ui;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.online.text.TextCatalog;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The DM's view of the open Reaction Roll (the host's reaction rolls with their hidden Difficulty, docs/ONLINE_PLAY.md "Reaction
 * Rolls") as display rows with their shared texts: the heading facts (the Difficulty or that the DM judges, the trait) and each
 * recorded roll with its result. {@link ReactionRollOverlay} draws it; this class has no JavaFX.
 */
public final class ReactionRollPanelModel {
    private ReactionRollPanelModel() {
    }

    /**
     * A recorded roll's row: the character's name and roll label ({@code title}), the total, the result with its text, and whether
     * the DM set it ({@code marked}; only then can it go back to the Difficulty's judgement, {@code judged}).
     */
    public record Row(String actorId, String title, String total, GroupActionPanelModel.Result result, String resultText,
                      boolean marked, boolean judged) {
    }

    /** One open reaction roll: {@code title} its heading, {@code facts} a line each, the rows ({@code noRolls} while there are none). */
    public record Reaction(String id, String title, List<String> facts, List<Row> rows, String noRolls) {
    }

    /** The reaction rolls of the host's list (an array; anything else is none). */
    public static List<Reaction> reactions(JsonNode reactions) {
        List<Reaction> out = new ArrayList<>();
        if (reactions == null || !reactions.isArray()) return out;
        for (JsonNode reaction : reactions) out.add(reaction(reaction));
        return out;
    }

    static Reaction reaction(JsonNode reaction) {
        boolean judged = reaction.path("difficulty").isInt();
        List<String> facts = List.of(judged
                        ? TextCatalog.sharedText("reactionRoll.dmPanel.difficulty", Map.of("difficulty", reaction.path("difficulty").asInt()))
                        : TextCatalog.sharedText("reactionRoll.dmPanel.noDifficulty"),
                TextCatalog.sharedText("reactionRoll.panel.trait", Map.of("trait", reaction.path("trait").asText())));
        List<Row> rows = new ArrayList<>();
        for (JsonNode entry : reaction.path("rolls")) {
            JsonNode roll = entry.path("roll");
            GroupActionPanelModel.Result result = !entry.path("success").isBoolean() ? GroupActionPanelModel.Result.OPEN
                    : entry.path("success").asBoolean() ? GroupActionPanelModel.Result.SUCCESS : GroupActionPanelModel.Result.FAILURE;
            String resultText = TextCatalog.sharedText(switch (result) {
                case SUCCESS -> "reactionRoll.panel.success";
                case FAILURE -> "reactionRoll.panel.failure";
                case OPEN -> "reactionRoll.dmPanel.open";
            });
            rows.add(new Row(entry.path("actorId").asText(), TextCatalog.sharedText("reactionRoll.panel.roll",
                    Map.of("name", entry.path("name").asText(), "label", roll.path("label").asText())),
                    String.valueOf(roll.path("total").asInt()), result, resultText, entry.path("marked").asBoolean(), judged));
        }
        return new Reaction(reaction.path("id").asText(), TextCatalog.sharedText("reactionRoll.panel.title"), facts, rows,
                TextCatalog.sharedText("reactionRoll.panel.noRolls"));
    }
}
