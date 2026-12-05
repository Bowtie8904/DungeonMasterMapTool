package dmmt.ui;

import dmmt.fx.Icons;
import dmmt.online.ActorTokenResources;
import dmmt.online.Campaign;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.DoubleProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.SnapshotParameters;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.control.TreeCell;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.DragEvent;
import javafx.scene.input.Dragboard;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import org.kordamp.ikonli.materialdesign2.MaterialDesignB;
import org.kordamp.ikonli.materialdesign2.MaterialDesignD;
import org.kordamp.ikonli.materialdesign2.MaterialDesignF;
import org.kordamp.ikonli.materialdesign2.MaterialDesignM;
import org.kordamp.ikonli.materialdesign2.MaterialDesignS;

import java.util.ArrayList;
import java.util.List;

import static dmmt.ui.PartyDock.*;

/**
 * A row of the party tree: an actor with its portrait, owner, stats and map state, or a folder; it places, opens and
 * selects actors and moves actors and folders by drag and drop.
 */
final class ActorCell extends TreeCell<ActorItem> {
    private final PartyDock dock;
    private final Canvas avatar = new Canvas(AVATAR, AVATAR);
    private final Label name = new Label();
    private final Label disabledTag = tag("DISABLED");
    private final Label testingTag = tag("TESTING");
    private final Circle ownerDot = new Circle(4);
    private final Label ownerName = new Label();
    private final HBox ownerChip = new HBox(4, ownerDot, ownerName);
    private final HBox line1 = new HBox(6, name, disabledTag, testingTag, ownerChip);
    private final HBox line2 = new HBox(5);
    private final VBox text = new VBox(3, line1, line2);
    private final HBox row = new HBox(8, avatar, text);
    private final PartyStatPill hp = new PartyStatPill("party-pill-hp", "HP marked");
    private final PartyStatPill stress = new PartyStatPill("party-pill-stress", "Stress marked");
    private final PartyCounter armor = new PartyCounter(MaterialDesignS.SHIELD_OUTLINE, "Armor slots left", "party-armor");
    private final PartyCounter hope = new PartyCounter(MaterialDesignD.DIAMOND_OUTLINE, "Hope", "party-hope");
    private final Label note = new Label();
    private final HBox hoverActions;
    private final StackPane root;
    private final BooleanProperty actorRow = new SimpleBooleanProperty();
    private final DoubleProperty indent = new SimpleDoubleProperty();

    ActorCell(PartyDock dock) {
        this.dock = dock;
        getStyleClass().add("party-cell");
        layoutRow();
        hoverActions = buildHoverActions();
        root = new StackPane(row, hoverActions);
        StackPane.setAlignment(hoverActions, Pos.TOP_RIGHT);
        root.setMinWidth(0);
        root.prefWidthProperty().bind(widthProperty().subtract(indent));
        root.maxWidthProperty().bind(root.prefWidthProperty());

        setOnDragDetected(this::startDrag);
        setOnDragOver(e -> {
            if (acceptsDrop(e.getDragboard())) e.acceptTransferModes(TransferMode.MOVE);
            e.consume();
        });
        setOnDragEntered(e -> pseudoClassStateChanged(DROP_TARGET,
                getItem() != null && acceptsDrop(e.getDragboard())));
        setOnDragExited(e -> pseudoClassStateChanged(DROP_TARGET, false));
        setOnDragDropped(this::drop);
        setOnMouseClicked(e -> {
            if (e.getButton() != MouseButton.PRIMARY || getItem() == null || getItem().actor() == null) return;
            Campaign campaign = dock.campaigns.get();
            if (campaign != null) dock.actions.selectActorToken(campaign, getItem().actor());
            if (e.getClickCount() == 2) {
                dock.actions.openSheet(campaign, getItem().actor());
                e.consume();
            }
        });
    }

    private void layoutRow() {
        name.getStyleClass().add("party-name");
        name.setMinWidth(0);
        name.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(name, Priority.ALWAYS);
        ownerName.getStyleClass().add("party-owner");
        ownerName.setMaxWidth(84);
        ownerChip.setAlignment(Pos.CENTER_LEFT);
        ownerChip.setMinWidth(Region.USE_PREF_SIZE);
        line1.setAlignment(Pos.CENTER_LEFT);
        line2.setAlignment(Pos.CENTER_LEFT);
        note.getStyleClass().add("party-note");
        text.setMinWidth(0);
        HBox.setHgrow(text, Priority.ALWAYS);
        row.setAlignment(Pos.CENTER_LEFT);
    }

    /** The locate and sheet buttons shown over an actor row while it is hovered. */
    private HBox buildHoverActions() {
        Button place = Icons.button(MaterialDesignM.MAP_MARKER_RADIUS_OUTLINE, "Locate or place actor", () -> {
            if (getItem() != null && getItem().actor() != null) {
                dock.actions.locateOrPlaceActor(dock.campaigns.get(), getItem().actor());
            }
        });
        Button sheet = Icons.button(MaterialDesignB.BOOK_OPEN_VARIANT, "Open character sheet", () -> {
            if (getItem() != null && getItem().actor() != null) {
                dock.actions.openSheet(dock.campaigns.get(), getItem().actor());
            }
        });
        place.getStyleClass().addAll("party-row-button", "party-row-place");
        sheet.getStyleClass().add("party-row-button");
        HBox actions = new HBox(2, place, sheet);
        actions.setAlignment(Pos.CENTER_RIGHT);
        actions.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        actions.visibleProperty().bind(hoverProperty().and(actorRow));
        return actions;
    }

    /** Drags an actor (onto the map or into a folder) or a folder (into another folder). */
    private void startDrag(MouseEvent e) {
        ActorItem item = getItem();
        if (item == null || dock.campaigns.get() == null) return;
        ClipboardContent content = new ClipboardContent();
        Dragboard board;
        if (item.actor() != null) {
            board = startDragAndDrop(TransferMode.COPY_OR_MOVE);
            content.put(OnlinePlayPanel.ACTOR, item.actor().getId());
            SnapshotParameters params = new SnapshotParameters();
            params.setFill(Color.TRANSPARENT);
            board.setDragView(avatar.snapshot(params, null), AVATAR / 2, AVATAR / 2);
        } else {
            board = startDragAndDrop(TransferMode.MOVE);
            content.put(ACTOR_FOLDER, item.folder());
        }
        board.setContent(content);
        e.consume();
    }

    /** Moves the dropped actor or folder into the folder of this row. */
    private void drop(DragEvent e) {
        boolean done = false;
        if (acceptsDrop(e.getDragboard())) {
            Campaign current = dock.campaigns.get();
            String target = targetFolder();
            Dragboard board = e.getDragboard();
            if (board.hasContent(OnlinePlayPanel.ACTOR)) {
                Campaign.Actor actor = current.actor((String) board.getContent(OnlinePlayPanel.ACTOR));
                if (actor != null) {
                    dock.treeMenu.moveActor(actor, target);
                    done = true;
                }
            } else if (board.hasContent(ACTOR_FOLDER)) {
                String folder = (String) board.getContent(ACTOR_FOLDER);
                dock.treeMenu.moveFolder(folder, OnlinePlayPanel.join(target, new ActorItem(folder, null).name()));
                if (!target.isEmpty()) dock.collapsedFolders.remove(target);
                dock.persist();
                done = true;
            }
        }
        e.setDropCompleted(done);
        e.consume();
    }

    private Label tag(String text) {
        Label label = new Label(text);
        label.getStyleClass().add("party-tag");
        label.managedProperty().bind(label.visibleProperty());
        return label;
    }

    @Override protected double computePrefHeight(double width) {
        ActorItem item = getItem();
        if (isEmpty() || item == null) return super.computePrefHeight(width);
        return item.actor() != null ? ACTOR_ROW : FOLDER_ROW;
    }

    /** Folder a drop on this cell lands in: the folder itself, or the root for actors and empty cells. */
    private String targetFolder() {
        ActorItem item = getItem();
        return item == null ? "" : item.folder();
    }

    private boolean acceptsDrop(Dragboard board) {
        Campaign current = dock.campaigns.get();
        if (current == null) return false;
        String target = targetFolder();
        if (board.hasContent(OnlinePlayPanel.ACTOR)) {
            Campaign.Actor actor = current.actor((String) board.getContent(OnlinePlayPanel.ACTOR));
            return actor != null && !OnlinePlayPanel.normalize(actor.getFolder()).equals(target);
        }
        if (board.hasContent(ACTOR_FOLDER)) {
            String folder = (String) board.getContent(ACTOR_FOLDER);
            String moved = OnlinePlayPanel.join(target, new ActorItem(folder, null).name());
            return !folder.equals(target) && !target.startsWith(folder + "/")
                    && !OnlinePlayPanel.parentOf(folder).equals(target) && !dock.treeMenu.folderExists(moved);
        }
        return false;
    }

    @Override protected void updateItem(ActorItem item, boolean empty) {
        super.updateItem(item, empty);
        pseudoClassStateChanged(DROP_TARGET, false);
        actorRow.set(false);
        if (empty || item == null) {
            setText(null);
            setGraphic(null);
            setContextMenu(null);
            return;
        }
        if (item.actor() == null) {
            setText(item.name());
            setGraphic(Icons.icon(getTreeItem() != null && getTreeItem().isExpanded()
                    ? MaterialDesignF.FOLDER_OPEN_OUTLINE : MaterialDesignF.FOLDER_OUTLINE));
            setContextMenu(dock.treeMenu.folderMenu(item.folder()));
            return;
        }
        Campaign current = dock.campaigns.get();
        Campaign.Actor actor = item.actor();
        setText(null);
        actorRow.set(true);
        int level = getTreeView() == null || getTreeItem() == null ? 1 : getTreeView().getTreeItemLevel(getTreeItem());
        indent.set(Math.max(0, level - 1) * 10 + 36);

        name.setText(actor.getName());
        int shortcut = dock.shortcutActors.indexOf(actor) + 1;
        Tooltip.install(avatar, new Tooltip(shortcut > 0 && shortcut <= 9
                ? actor.getName() + " · Press " + shortcut + " to locate or place"
                : actor.getName()));
        disabledTag.setVisible(actor.isDisabled());
        testingTag.setVisible(actor.isTestingCharacter());
        Campaign.Player owner = current == null ? null : current.player(actor.getOwnerId());
        ownerName.setText(owner == null ? "Unassigned" : owner.getName());
        ownerChip.getStyleClass().remove("unassigned");
        if (owner == null) ownerChip.getStyleClass().add("unassigned");
        styleOwnerDot(owner);

        boolean placed = !actor.isDisabled() && dock.onMap.contains(actor.getId());
        drawAvatar(actor, placed);
        Tooltip.install(avatar, null);
        row.setOpacity(actor.isDisabled() ? 0.62 : 1);
        fillStats(current, actor, owner);
        setGraphic(root);
        setContextMenu(dock.treeMenu.actorMenu(actor));
    }

    private void styleOwnerDot(Campaign.Player owner) {
        Color color = ActorAvatar.ownerColor(owner);
        boolean online = owner != null && dock.hosting && dock.onlinePlayers.contains(owner.getId());
        ownerDot.setFill(online ? color : Color.TRANSPARENT);
        ownerDot.setStroke(color);
        ownerDot.setStrokeWidth(1.5);
    }

    private void fillStats(Campaign current, Campaign.Actor actor, Campaign.Player owner) {
        ActorTokenResources values = actor.isDisabled() ? null : dock.resources.get(actor.getId());
        if (values != null) {
            hp.set(values.hp(), values.maxHp());
            stress.set(values.stress(), values.maxStress());
            List<Node> nodes = new ArrayList<>(List.of(hp, stress));
            if (values.armor() != null) {
                armor.set(values.armor());
                nodes.add(armor);
            }
            if (values.hope() != null) {
                hope.set(values.hope());
                nodes.add(hope);
            }
            line2.getChildren().setAll(nodes);
            return;
        }
        if (actor.isDisabled()) {
            note.setText("Right-click to enable");
        } else if (current != null && !"daggerheart".equalsIgnoreCase(current.getSystem())) {
            note.setText("");
        } else if (owner == null && !actor.isTestingCharacter()) {
            note.setText("Assign an owner to track resources");
        } else {
            note.setText("No character sheet yet");
        }
        line2.getChildren().setAll(note.getText().isEmpty() ? List.of() : List.of(note));
    }

    private void drawAvatar(Campaign.Actor actor, boolean placed) {
        dock.drawAvatar(avatar, actor, placed);
    }
}
