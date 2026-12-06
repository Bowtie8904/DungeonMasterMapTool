package dmmt.ui;

import dmmt.fx.Icons;
import dmmt.online.Campaign;
import org.kordamp.ikonli.materialdesign2.MaterialDesignA;
import org.kordamp.ikonli.materialdesign2.MaterialDesignB;
import org.kordamp.ikonli.materialdesign2.MaterialDesignD;
import org.kordamp.ikonli.materialdesign2.MaterialDesignF;
import org.kordamp.ikonli.materialdesign2.MaterialDesignI;
import org.kordamp.ikonli.materialdesign2.MaterialDesignM;
import org.kordamp.ikonli.materialdesign2.MaterialDesignP;
import org.kordamp.ikonli.materialdesign2.MaterialDesignR;
import javafx.geometry.Side;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.RadioMenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.ToggleGroup;
import javafx.stage.FileChooser;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

import static dmmt.ui.PartyDock.*;

/**
 * The party tree's context menus and the actor and folder edits they start: add, rename, remove, owner and artwork of
 * an actor; add, rename, move and delete of a folder.
 */
final class ActorTreeMenu {
    private final PartyDock dock;

    ActorTreeMenu(PartyDock dock) {
        this.dock = dock;
    }

    void showMoreMenu() {
        ContextMenu menu = menu(
                OnlinePlayPanel.item("New testing character…", MaterialDesignP.PLUS, () -> addActor("", true)),
                OnlinePlayPanel.item("New folder…", MaterialDesignF.FOLDER_PLUS_OUTLINE, () -> addFolder("")));
        menu.show(dock.more, Side.BOTTOM, 0, 0);
    }

    ContextMenu actorMenu(Campaign.Actor actor) {
        Campaign current = dock.campaigns.get();
        Menu owner = new Menu("Owner");
        owner.setGraphic(Icons.icon(MaterialDesignA.ACCOUNT_CIRCLE_OUTLINE));
        ToggleGroup group = new ToggleGroup();
        RadioMenuItem none = new RadioMenuItem("Unassigned");
        none.setToggleGroup(group);
        none.setSelected(actor.getOwnerId() == null || current.player(actor.getOwnerId()) == null);
        none.setOnAction(e -> setOwner(actor, null));
        owner.getItems().add(none);
        if (!current.getPlayers().isEmpty()) owner.getItems().add(new SeparatorMenuItem());
        for (Campaign.Player player : current.getPlayers()) {
            RadioMenuItem choice = new RadioMenuItem(player.getName());
            choice.setToggleGroup(group);
            choice.setSelected(player.getId().equals(actor.getOwnerId()));
            choice.setOnAction(e -> setOwner(actor, player.getId()));
            owner.getItems().add(choice);
        }
        MenuItem removeArt = OnlinePlayPanel.item("Remove artwork", MaterialDesignI.IMAGE_OFF_OUTLINE, () -> {
            actor.setArtwork(null);
            dock.persist();
        });
        removeArt.setDisable(actor.getArtwork() == null);
        return menu(OnlinePlayPanel.item("Place at view centre", MaterialDesignM.MAP_MARKER_RADIUS_OUTLINE,
                        () -> dock.actions.placeActor(current, actor)),
                OnlinePlayPanel.item("Open character sheet", MaterialDesignB.BOOK_OPEN_VARIANT,
                        () -> dock.actions.openSheet(current, actor)),
                OnlinePlayPanel.item(actor.isDisabled() ? "Enable actor" : "Disable actor",
                        MaterialDesignA.ACCOUNT_CIRCLE_OUTLINE, () -> {
                    actor.setDisabled(!actor.isDisabled());
                    try {
                        dock.controller.campaignEdited(current);
                    } catch (IOException ex) {
                        actor.setDisabled(!actor.isDisabled());
                        Dialogs.error(dock.window(), "Could not save the campaign", ex.getMessage());
                    }
                    dock.changed.run();
                }),
                owner,
                new SeparatorMenuItem(),
                OnlinePlayPanel.item("Change artwork…", MaterialDesignI.IMAGE_PLUS, () -> chooseArtwork(actor)),
                removeArt,
                new SeparatorMenuItem(),
                OnlinePlayPanel.item("Rename…", MaterialDesignR.RENAME_BOX, () -> renameActor(actor)),
                OnlinePlayPanel.item("Remove…", MaterialDesignD.DELETE_OUTLINE, () -> removeActor(actor)));
    }

    ContextMenu folderMenu(String folder) {
        return menu(OnlinePlayPanel.item("New actor here…", MaterialDesignP.PLUS, () -> addActor(folder)),
                OnlinePlayPanel.item("New testing character here…", MaterialDesignP.PLUS, () -> addActor(folder, true)),
                OnlinePlayPanel.item("New folder…", MaterialDesignF.FOLDER_PLUS_OUTLINE, () -> addFolder(folder)),
                new SeparatorMenuItem(),
                OnlinePlayPanel.item("Rename…", MaterialDesignR.RENAME_BOX, () -> renameFolder(folder)),
                OnlinePlayPanel.item("Delete folder…", MaterialDesignD.DELETE_OUTLINE, () -> deleteFolder(folder)));
    }

    static Function<String, String> required(String what) {
        return name -> name == null || name.isBlank() ? "Enter " + what + "." : null;
    }

    void addActor(String folder) {
        addActor(folder, false);
    }

    void addActor(String folder, boolean testing) {
        Campaign current = dock.campaigns.get();
        if (current == null) return;
        Dialogs.askText(dock.window(), testing ? "New testing character" : "New actor",
                testing ? "Testing only: unrestricted character, never a normal actor"
                        : folder.isEmpty() ? "Add an actor" : "Add an actor to " + folder,
                MaterialDesignP.PLUS, "Add actor", "", required("a name")).ifPresent(name -> {
            Campaign.Actor actor = Campaign.Actor.builder().name(name).testingCharacter(testing)
                    .folder(folder.isEmpty() ? null : folder).build();
            current.getActors().add(actor);
            if (!folder.isEmpty()) dock.collapsedFolders.remove(folder);
            dock.persist();
            dock.select(dock.tree.getRoot(), "a:" + actor.getId()).ifPresent(item -> dock.tree.scrollTo(dock.tree.getRow(item)));
        });
    }

    void renameActor(Campaign.Actor actor) {
        Campaign current = dock.campaigns.get();
        Dialogs.askText(dock.window(), "Rename actor", "Rename " + actor.getName(), MaterialDesignR.RENAME_BOX,
                "Rename", actor.getName(), required("a name")).ifPresent(name -> {
            try {
                dock.controller.renameActor(current, actor, name);
            } catch (IOException | IllegalArgumentException ex) {
                Dialogs.error(dock.window(), "Could not rename the actor", ex.getMessage());
            }
            dock.changed.run();
        });
    }

    void removeActor(Campaign.Actor actor) {
        if (!Dialogs.confirmDanger(dock.window(), "Remove actor", "Remove " + actor.getName() + "?",
                "Tokens of this actor stay on maps but show as an unknown actor.", "Remove")) {
            return;
        }
        dock.campaigns.get().getActors().remove(actor);
        dock.persist();
    }

    void setOwner(Campaign.Actor actor, String playerId) {
        actor.setOwnerId(playerId);
        dock.persist();
    }

    void chooseArtwork(Campaign.Actor actor) {
        Campaign current = dock.campaigns.get();
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Artwork for " + actor.getName());
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Images", "*.png", "*.jpg", "*.jpeg", "*.gif"));
        java.io.File file = chooser.showOpenDialog(dock.window());
        if (file == null) return;
        var store = dock.controller.store();
        // Decoding and downsizing a large image takes a while; the dock waits with a busy card instead of freezing.
        BusyWork.run(dock.window(), "Actor artwork", "Preparing " + file.getName() + "...",
                progress -> store.storeArtwork(current.getId(), Files.readAllBytes(file.toPath())),
                hash -> {
                    if (dock.campaigns.get() != current || !current.getActors().contains(actor)) return;
                    actor.setArtwork(hash);
                    dock.persist();
                },
                ex -> Dialogs.error(dock.window(), "Could not use this image", ex.getMessage()));
    }

    Function<String, String> folderNameProblem(String parent, String except) {
        return name -> {
            if (name == null || name.isBlank()) return "Enter a folder name.";
            if (name.contains("/") || name.contains("\\")) return "Folder names cannot contain slashes.";
            String path = OnlinePlayPanel.join(parent, name.trim());
            return !path.equalsIgnoreCase(except) && folderExists(path) ? "This folder already exists." : null;
        };
    }

    boolean folderExists(String path) {
        Campaign current = dock.campaigns.get();
        return current.getActorFolders().stream().anyMatch(f -> OnlinePlayPanel.normalize(f).equalsIgnoreCase(path))
                || current.getActors().stream().anyMatch(a -> {
                    String f = OnlinePlayPanel.normalize(a.getFolder());
                    return f.equalsIgnoreCase(path)
                            || f.toLowerCase(Locale.ROOT).startsWith(path.toLowerCase(Locale.ROOT) + "/");
                });
    }

    void addFolder(String parent) {
        Campaign current = dock.campaigns.get();
        if (current == null) return;
        Dialogs.askText(dock.window(), "New folder", parent.isEmpty() ? "Create a folder" : "Create a folder in " + parent,
                MaterialDesignF.FOLDER_PLUS_OUTLINE, "Create", "", folderNameProblem(parent, null)).ifPresent(name -> {
            current.getActorFolders().add(OnlinePlayPanel.join(parent, name));
            if (!parent.isEmpty()) dock.collapsedFolders.remove(parent);
            dock.persist();
        });
    }

    void renameFolder(String folder) {
        String parent = OnlinePlayPanel.parentOf(folder);
        String name = new ActorItem(folder, null).name();
        Dialogs.askText(dock.window(), "Rename folder", "Rename " + name, MaterialDesignR.RENAME_BOX, "Rename", name,
                folderNameProblem(parent, folder)).ifPresent(newName -> {
            moveFolder(folder, OnlinePlayPanel.join(parent, newName));
            dock.persist();
        });
    }

    void deleteFolder(String folder) {
        Campaign current = dock.campaigns.get();
        String parent = OnlinePlayPanel.parentOf(folder);
        if (!Dialogs.confirmDanger(dock.window(), "Delete folder", "Delete folder " + new ActorItem(folder, null).name() + "?",
                "Its actors and sub-folders move to " + (parent.isEmpty() ? "the top level" : parent) + ".", "Delete")) {
            return;
        }
        String prefix = folder + "/";
        current.getActorFolders().removeIf(f -> OnlinePlayPanel.normalize(f).equals(folder));
        for (int i = 0; i < current.getActorFolders().size(); i++) {
            String f = OnlinePlayPanel.normalize(current.getActorFolders().get(i));
            if (f.startsWith(prefix)) {
                current.getActorFolders().set(i, OnlinePlayPanel.join(parent, f.substring(prefix.length())));
            }
        }
        for (Campaign.Actor actor : current.getActors()) {
            String f = OnlinePlayPanel.normalize(actor.getFolder());
            if (f.equals(folder)) actor.setFolder(parent.isEmpty() ? null : parent);
            else if (f.startsWith(prefix)) actor.setFolder(OnlinePlayPanel.join(parent, f.substring(prefix.length())));
        }
        dock.persist();
    }

    /** Moves (renames) a folder with its sub-folders and actors. */
    void moveFolder(String from, String to) {
        Campaign current = dock.campaigns.get();
        if (from.equals(to)) return;
        String prefix = from + "/";
        List<String> folders = new ArrayList<>();
        for (String f : current.getActorFolders()) {
            String n = OnlinePlayPanel.normalize(f);
            folders.add(n.equals(from) ? to : n.startsWith(prefix) ? to + "/" + n.substring(prefix.length()) : n);
        }
        if (folders.stream().noneMatch(to::equals)) folders.add(to);
        current.setActorFolders(new ArrayList<>(new LinkedHashSet<>(folders)));
        for (Campaign.Actor actor : current.getActors()) {
            String f = OnlinePlayPanel.normalize(actor.getFolder());
            if (f.equals(from)) actor.setFolder(to);
            else if (f.startsWith(prefix)) actor.setFolder(to + "/" + f.substring(prefix.length()));
        }
        if (dock.collapsedFolders.remove(from)) dock.collapsedFolders.add(to);
    }

    void moveActor(Campaign.Actor actor, String folder) {
        if (OnlinePlayPanel.normalize(actor.getFolder()).equals(folder)) return;
        actor.setFolder(folder.isEmpty() ? null : folder);
        if (!folder.isEmpty()) dock.collapsedFolders.remove(folder);
        dock.persist();
    }

    static ContextMenu menu(MenuItem... items) {
        return new ContextMenu(items);
    }
}
