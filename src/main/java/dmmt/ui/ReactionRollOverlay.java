package dmmt.ui;

import dmmt.online.text.TextCatalog;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The DM's live Reaction Roll window below the countdowns at the top right of the map while a campaign is hosted: the hidden Difficulty, each recorded
 * roll's total and result with buttons to set it, and an End button ({@link ReactionRollPanelModel}). Hidden while no reaction roll
 * is open.
 */
public final class ReactionRollOverlay extends VBox {
    /** What the panel's buttons do: set a roll's result ({@code success} null: back to the Difficulty) and end the reaction roll. */
    public interface Actions {
        void mark(String id, String actorId, Boolean success);

        void end(String id);
    }

    private final Actions actions;
    private List<ReactionRollPanelModel.Reaction> shown = List.of();

    public ReactionRollOverlay(Actions actions) {
        super(6);
        this.actions = actions;
        getStyleClass().add("tag-team-overlay");
        setId("reactionRollOverlay");
        setPrefWidth(340);
        setMaxSize(USE_PREF_SIZE, USE_PREF_SIZE);
        setPickOnBounds(false);
        setVisible(false);
        managedProperty().bind(visibleProperty());
    }

    /** Shows {@code reactions} (none: hidden); an unchanged list keeps the current nodes. */
    public void setReactions(List<ReactionRollPanelModel.Reaction> reactions) {
        setVisible(!reactions.isEmpty());
        if (shown.equals(reactions)) return;
        shown = List.copyOf(reactions);
        List<Node> cards = new ArrayList<>();
        for (ReactionRollPanelModel.Reaction reaction : shown) cards.add(card(reaction));
        getChildren().setAll(cards);
    }

    private Node card(ReactionRollPanelModel.Reaction reaction) {
        VBox card = new VBox(5);
        card.getStyleClass().addAll("tag-team-panel", "reaction-roll-panel");
        card.getChildren().add(label(reaction.title(), "tag-team-head"));
        for (String fact : reaction.facts()) card.getChildren().add(label(fact, "tag-team-fact"));
        for (ReactionRollPanelModel.Row row : reaction.rows()) card.getChildren().add(row(reaction.id(), row));
        if (reaction.rows().isEmpty()) card.getChildren().add(label(reaction.noRolls(), "tag-team-fact"));
        card.getChildren().add(button(TextCatalog.sharedText("reactionRoll.dmPanel.end"), () -> actions.end(reaction.id())));
        return card;
    }

    private Node row(String id, ReactionRollPanelModel.Row row) {
        Label title = label(row.title(), "tag-team-slot-title");
        title.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(title, Priority.ALWAYS);
        Label total = label(row.total(), "tag-team-total");
        total.setMinWidth(Region.USE_PREF_SIZE);
        Label result = label(row.resultText(), "tag-team-badge", row.result().name().toLowerCase(Locale.ROOT));
        result.setMinWidth(Region.USE_PREF_SIZE);
        HBox box = new HBox(6, title, total, result);
        if (row.result() != GroupActionPanelModel.Result.SUCCESS)
            box.getChildren().add(button(TextCatalog.sharedText("reactionRoll.dmPanel.markSuccess"), () -> actions.mark(id, row.actorId(), true)));
        if (row.result() != GroupActionPanelModel.Result.FAILURE)
            box.getChildren().add(button(TextCatalog.sharedText("reactionRoll.dmPanel.markFailure"), () -> actions.mark(id, row.actorId(), false)));
        if (row.marked() && row.judged())
            box.getChildren().add(button(TextCatalog.sharedText("reactionRoll.dmPanel.reset"), () -> actions.mark(id, row.actorId(), null)));
        box.setAlignment(Pos.CENTER_LEFT);
        box.getStyleClass().add("tag-team-slot");
        return box;
    }

    private static Button button(String text, Runnable action) {
        Button button = new Button(text);
        button.getStyleClass().add("small");
        button.setMinWidth(Region.USE_PREF_SIZE);
        button.setOnAction(event -> action.run());
        return button;
    }

    private static Label label(String text, String... styles) {
        Label label = new Label(text);
        label.setWrapText(true);
        label.getStyleClass().addAll(styles);
        return label;
    }
}
