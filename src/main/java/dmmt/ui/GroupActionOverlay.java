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
 * The DM's live Group Action Roll window below the countdowns at the top right of the map while a campaign is hosted: the hidden Difficulty, the
 * leader, each supporter's roll total and result with buttons to set it, the lead roll's bonus and an End button
 * ({@link GroupActionPanelModel}). Hidden while no group action runs.
 */
public final class GroupActionOverlay extends VBox {
    /** What the panel's buttons do: set a supporter's result ({@code success} null: back to the Difficulty) and end a group action. */
    public interface Actions {
        void mark(String groupId, String actorId, Boolean success);

        void end(String groupId);
    }

    private final Actions actions;
    private List<GroupActionPanelModel.Group> shown = List.of();

    public GroupActionOverlay(Actions actions) {
        super(6);
        this.actions = actions;
        getStyleClass().add("tag-team-overlay");
        setId("groupActionOverlay");
        setPrefWidth(340);
        setMaxSize(USE_PREF_SIZE, USE_PREF_SIZE);
        setPickOnBounds(false);
        setVisible(false);
        managedProperty().bind(visibleProperty());
    }

    /** Shows {@code groups} (none: hidden); an unchanged list keeps the current nodes. */
    public void setGroups(List<GroupActionPanelModel.Group> groups) {
        setVisible(!groups.isEmpty());
        if (shown.equals(groups)) return;
        shown = List.copyOf(groups);
        List<Node> cards = new ArrayList<>();
        for (GroupActionPanelModel.Group group : shown) cards.add(card(group));
        getChildren().setAll(cards);
    }

    private Node card(GroupActionPanelModel.Group group) {
        VBox card = new VBox(5);
        card.getStyleClass().addAll("tag-team-panel", "group-action-panel");
        card.getChildren().add(label(group.title(), "tag-team-head"));
        for (String fact : group.facts()) card.getChildren().add(label(fact, "tag-team-fact"));
        card.getChildren().add(label(group.lead(), "tag-team-slot-title"));
        for (GroupActionPanelModel.Support support : group.supports()) card.getChildren().add(support(group.id(), support));
        if (group.supports().isEmpty()) card.getChildren().add(label(group.noSupport(), "tag-team-fact"));
        card.getChildren().add(label(group.bonus(), "tag-team-damage-total"));
        Button end = new Button(TextCatalog.sharedText("groupAction.dmPanel.end"));
        end.getStyleClass().add("small");
        end.setOnAction(event -> actions.end(group.id()));
        card.getChildren().add(end);
        return card;
    }

    private Node support(String groupId, GroupActionPanelModel.Support support) {
        Label title = label(support.title(), "tag-team-slot-title");
        title.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(title, Priority.ALWAYS);
        Label total = label(support.total(), "tag-team-total");
        total.setMinWidth(Region.USE_PREF_SIZE);
        Label result = label(support.resultText(), "tag-team-badge", support.result().name().toLowerCase(Locale.ROOT));
        result.setMinWidth(Region.USE_PREF_SIZE);
        HBox row = new HBox(6, title, total, result);
        if (support.result() != GroupActionPanelModel.Result.SUCCESS)
            row.getChildren().add(button(TextCatalog.sharedText("groupAction.dmPanel.markSuccess"), () -> actions.mark(groupId, support.actorId(), true)));
        if (support.result() != GroupActionPanelModel.Result.FAILURE)
            row.getChildren().add(button(TextCatalog.sharedText("groupAction.dmPanel.markFailure"), () -> actions.mark(groupId, support.actorId(), false)));
        if (support.marked() && support.judged())
            row.getChildren().add(button(TextCatalog.sharedText("groupAction.dmPanel.reset"), () -> actions.mark(groupId, support.actorId(), null)));
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("tag-team-slot");
        return row;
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
