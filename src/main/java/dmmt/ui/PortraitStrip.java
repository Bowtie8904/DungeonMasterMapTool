package dmmt.ui;

import dmmt.online.ActorTokenResources;
import dmmt.online.Campaign;
import org.kordamp.ikonli.materialdesign2.MaterialDesignD;
import org.kordamp.ikonli.materialdesign2.MaterialDesignS;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.SnapshotParameters;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.Dragboard;
import javafx.scene.input.MouseButton;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.ArcType;
import javafx.scene.shape.Circle;
import javafx.util.Duration;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;

import static dmmt.ui.PartyDock.*;

/**
 * The closed party dock's strip of portraits: one per listed actor with its HP ring, owner presence dot, shortcut
 * number and DOWN tag, a hover card with the actor's stats, and the clicks, context menu and drag that act on the actor.
 */
final class PortraitStrip {
    private final PartyDock dock;

    PortraitStrip(PartyDock dock) {
        this.dock = dock;
    }

    void rebuildStrip() {
        dock.portraits.getChildren().clear();
        Campaign campaign = dock.campaigns.get();
        if (campaign != null) {
            List<Campaign.Actor> listed = dock.shortcutActors;
            // While a search narrows the list the strip is hidden behind the panel; it always shows the full party.
            if (!dock.search.getText().isBlank()) {
                listed = campaign.getActors().stream().filter(a -> dock.showDisabled.get() || !a.isDisabled())
                        .sorted(Comparator.comparing(a -> Objects.requireNonNullElse(a.getName(), ""),
                                String.CASE_INSENSITIVE_ORDER))
                        .toList();
            }
            for (int i = 0; i < listed.size(); i++) {
                dock.portraits.getChildren().add(createPortrait(campaign, listed.get(i), i + 1));
            }
        }
        dock.portraitScroll.setVisible(!dock.portraits.getChildren().isEmpty());
    }

    Node createPortrait(Campaign campaign, Campaign.Actor actor, int shortcut) {
        boolean placed = !actor.isDisabled() && dock.onMap.contains(actor.getId());
        ActorTokenResources values = actor.isDisabled() ? null : dock.resources.get(actor.getId());
        Canvas portrait = new Canvas(STRIP_AVATAR, STRIP_AVATAR);
        dock.drawAvatar(portrait, actor, placed);
        Canvas hpRing = new Canvas(STRIP_RING, STRIP_RING);
        drawHpRing(hpRing, values);
        StackPane avatar = new StackPane(hpRing, portrait);
        avatar.getStyleClass().add("party-portrait");
        avatar.setMinSize(STRIP_RING, STRIP_RING);
        avatar.setPrefSize(STRIP_RING, STRIP_RING);
        avatar.setMaxSize(STRIP_RING, STRIP_RING);

        Campaign.Player owner = campaign.player(actor.getOwnerId());
        Circle ownerDot = new Circle(4);
        Color ownerColor = ActorAvatar.ownerColor(owner);
        boolean online = owner != null && dock.hosting && dock.onlinePlayers.contains(owner.getId());
        ownerDot.setFill(online ? ownerColor : Color.TRANSPARENT);
        ownerDot.setStroke(ownerColor);
        ownerDot.setStrokeWidth(1.5);
        ownerDot.setMouseTransparent(true);
        StackPane.setAlignment(ownerDot, Pos.TOP_RIGHT);
        StackPane.setMargin(ownerDot, new javafx.geometry.Insets(2, 2, 0, 0));
        avatar.getChildren().add(ownerDot);

        if (shortcut <= 9) {
            Label key = new Label(String.valueOf(shortcut));
            key.getStyleClass().add("party-portrait-key");
            key.setMouseTransparent(true);
            StackPane.setAlignment(key, Pos.BOTTOM_LEFT);
            avatar.getChildren().add(key);
        }
        boolean down = values != null && values.maxHp() > 0 && values.hp() >= values.maxHp();
        if (down) {
            Label tag = new Label("DOWN");
            tag.getStyleClass().add("party-portrait-down");
            tag.setMouseTransparent(true);
            StackPane.setAlignment(tag, Pos.BOTTOM_CENTER);
            avatar.getChildren().add(tag);
            portrait.setOpacity(0.55);
        }
        avatar.setOpacity(actor.isDisabled() ? 0.62 : 1);

        Tooltip tooltip = new Tooltip();
        tooltip.setGraphic(portraitCard(owner, online, actor, values, placed, shortcut));
        tooltip.setShowDelay(Duration.millis(250));
        tooltip.getStyleClass().add("party-portrait-tooltip");
        Tooltip.install(avatar, tooltip);
        avatar.setAccessibleText(actor.getName() + ", " + (owner == null ? "Unassigned" : owner.getName())
                + (shortcut <= 9 ? ", shortcut " + shortcut : ""));
        avatar.setOnContextMenuRequested(event -> {
            dock.treeMenu.actorMenu(actor).show(avatar, event.getScreenX(), event.getScreenY());
            event.consume();
        });
        avatar.setOnMouseClicked(event -> {
            if (event.getButton() != MouseButton.PRIMARY) return;
            dock.actions.selectActorToken(campaign, actor);
            if (event.getClickCount() == 2) dock.actions.openSheet(campaign, actor);
            event.consume();
        });
        avatar.setOnDragDetected(event -> {
            ClipboardContent content = new ClipboardContent();
            content.put(OnlinePlayPanel.ACTOR, actor.getId());
            Dragboard board = avatar.startDragAndDrop(TransferMode.COPY_OR_MOVE);
            board.setContent(content);
            SnapshotParameters params = new SnapshotParameters();
            params.setFill(Color.TRANSPARENT);
            board.setDragView(portrait.snapshot(params, null), STRIP_AVATAR / 2, STRIP_AVATAR / 2);
            event.consume();
        });
        return avatar;
    }

    /** Hover card of a strip portrait: the details the panel rows show. */
    Node portraitCard(Campaign.Player owner, boolean online, Campaign.Actor actor, ActorTokenResources values,
                      boolean placed, int shortcut) {
        Label name = new Label(actor.getName());
        name.getStyleClass().add("party-name");
        Label who = new Label(owner == null ? "Unassigned"
                : owner.getName() + (dock.hosting ? online ? " · online" : " · offline" : ""));
        who.getStyleClass().add("party-owner");
        if (owner == null) who.getStyleClass().add("unassigned");
        HBox title = new HBox(8, name, who);
        title.setAlignment(Pos.BASELINE_LEFT);
        VBox card = new VBox(5, title);
        if (values != null) {
            PartyStatPill hp = new PartyStatPill("party-pill-hp", "HP marked");
            hp.set(values.hp(), values.maxHp());
            PartyStatPill stress = new PartyStatPill("party-pill-stress", "Stress marked");
            stress.set(values.stress(), values.maxStress());
            HBox stats = new HBox(5, hp, stress);
            stats.setAlignment(Pos.CENTER_LEFT);
            if (values.armor() != null) {
                PartyCounter armor = new PartyCounter(MaterialDesignS.SHIELD_OUTLINE, "Armor slots left", "party-armor");
                armor.set(values.armor());
                stats.getChildren().add(armor);
            }
            if (values.hope() != null) {
                PartyCounter hope = new PartyCounter(MaterialDesignD.DIAMOND_OUTLINE, "Hope", "party-hope");
                hope.set(values.hope());
                stats.getChildren().add(hope);
            }
            card.getChildren().add(stats);
        }
        String state = actor.isDisabled() ? "Disabled" : placed ? "On this map" : "Not on this map";
        String key = shortcut <= 9 ? " · Press " + shortcut + " to " + (placed ? "locate" : "place") : "";
        Label hint = new Label(state + key + " · Double-click for the sheet");
        hint.getStyleClass().add("party-note");
        card.getChildren().add(hint);
        card.getStyleClass().add("party-portrait-card");
        return card;
    }

    void drawHpRing(Canvas canvas, ActorTokenResources values) {
        GraphicsContext gc = canvas.getGraphicsContext2D();
        double size = canvas.getWidth();
        double inset = 2;
        double diameter = size - inset * 2;
        gc.clearRect(0, 0, size, size);
        gc.setLineWidth(3);
        gc.setStroke(Color.web("#454a52"));
        gc.strokeOval(inset, inset, diameter, diameter);
        if (values != null && values.maxHp() > 0) {
            double remaining = Math.max(0, values.maxHp() - values.hp());
            gc.setStroke(remaining * 3 <= values.maxHp() ? Color.web("#e0a040") : Color.web("#67c587"));
            gc.strokeArc(inset, inset, diameter, diameter, 90, -360 * remaining / values.maxHp(), ArcType.OPEN);
        }
    }
}
