package dmmt.ui;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The DM's live Tag Team Roll window below the countdowns at the top right of the map while a campaign is hosted: the same information the players'
 * Tag Team Roll panel shows (web/src/app/tag-team-overlay.ts), read-only, one card per running Tag Team Roll ({@link TagTeamPanelModel}).
 * Hidden while no Tag Team Roll runs.
 */
public final class TagTeamOverlay extends VBox {
    private List<TagTeamPanelModel.Team> shown = List.of();

    public TagTeamOverlay() {
        super(6);
        getStyleClass().add("tag-team-overlay");
        setId("tagTeamOverlay");
        setPrefWidth(340);
        setMaxSize(USE_PREF_SIZE, USE_PREF_SIZE);
        setPickOnBounds(false);
        setMouseTransparent(true);
        setVisible(false);
        managedProperty().bind(visibleProperty());
    }

    /** Shows {@code teams} (none: hidden); an unchanged list keeps the current nodes. */
    public void setTeams(List<TagTeamPanelModel.Team> teams) {
        setVisible(!teams.isEmpty());
        if (shown.equals(teams)) return;
        shown = List.copyOf(teams);
        List<Node> cards = new ArrayList<>();
        for (TagTeamPanelModel.Team team : shown) cards.add(card(team));
        getChildren().setAll(cards);
    }

    private static Node card(TagTeamPanelModel.Team team) {
        VBox card = new VBox(5);
        card.getStyleClass().add("tag-team-panel");
        card.getChildren().add(label(team.title(), "tag-team-head"));
        for (TagTeamPanelModel.Slot slot : team.slots()) card.getChildren().add(slot(slot));
        for (String fact : team.facts()) card.getChildren().add(label(fact, "tag-team-fact"));
        if (team.damageHeading() != null) {
            card.getChildren().add(label(team.damageHeading(), "tag-team-section"));
            for (TagTeamPanelModel.DamageRow row : team.damage()) card.getChildren().add(damageRow(row));
            if (team.damageTotal() != null) card.getChildren().add(label(team.damageTotal(), "tag-team-damage-total"));
        }
        return card;
    }

    private static Node slot(TagTeamPanelModel.Slot slot) {
        VBox middle = new VBox(2, label(slot.title(), "tag-team-slot-title"));
        HBox.setHgrow(middle, Priority.ALWAYS);
        middle.setMinWidth(0);
        middle.setMaxWidth(Double.MAX_VALUE);
        if (slot.note() != null) middle.getChildren().add(label(slot.note(), "tag-team-fact"));
        HBox badges = new HBox(4);
        if (slot.outcome() != null) badges.getChildren().add(label(slot.outcomeText(), "tag-team-badge", slot.outcome()));
        if (slot.success() != null)
            badges.getChildren().add(label(slot.successText(), "tag-team-badge", slot.success() ? "success" : "failure"));
        if (slot.stateText() != null)
            badges.getChildren().add(label(slot.stateText(), "tag-team-badge", slot.state() == TagTeamPanelModel.SlotState.PICKED ? "picked" : "unused"));
        if (!badges.getChildren().isEmpty()) middle.getChildren().add(badges);
        Label total = label(slot.total(), "tag-team-total");
        total.setMinWidth(Region.USE_PREF_SIZE);
        HBox row = new HBox(8, middle, total);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().addAll("tag-team-slot", slot.state().name().toLowerCase(Locale.ROOT));
        return row;
    }

    private static Node damageRow(TagTeamPanelModel.DamageRow row) {
        Label name = label(row.label(), "tag-team-damage-label");
        name.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(name, Priority.ALWAYS);
        HBox line = new HBox(6, name);
        if (row.type() != null) line.getChildren().add(label(row.typeText(), "tag-team-badge", row.type()));
        Label value = label(row.value(), row.rolled() ? "tag-team-damage-value" : "tag-team-fact");
        value.setMinWidth(Region.USE_PREF_SIZE);
        line.getChildren().add(value);
        line.setAlignment(Pos.CENTER_LEFT);
        line.getStyleClass().add("tag-team-damage-row");
        return line;
    }

    private static Label label(String text, String... styles) {
        Label label = new Label(text);
        label.setWrapText(true);
        label.getStyleClass().addAll(styles);
        return label;
    }
}
