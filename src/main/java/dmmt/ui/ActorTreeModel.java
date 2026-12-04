package dmmt.ui;

import dmmt.online.Campaign;
import javafx.scene.control.TreeItem;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

import static dmmt.ui.PartyDock.ACTOR_ROW;
import static dmmt.ui.PartyDock.ActorItem;
import static dmmt.ui.PartyDock.FOLDER_ROW;

/** Folder structure, search matching and row heights of the party tree. */
final class ActorTreeModel {
    private ActorTreeModel() {
    }

    /**
     * The campaign's folders with their parents, sorted case-insensitively, and the folders that only hold hidden
     * disabled actors: those would look empty, so they are hidden with their actors.
     */
    record Folders(TreeSet<String> all, Set<String> hidden) {
    }

    static Folders folders(Campaign campaign, List<Campaign.Actor> all, List<Campaign.Actor> listed) {
        TreeSet<String> folders = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        TreeSet<String> foldersWithActors = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        TreeSet<String> foldersWithListed = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        if (campaign != null) {
            for (String f : campaign.getActorFolders()) addWithParents(folders, OnlinePlayPanel.normalize(f));
            for (Campaign.Actor a : all) {
                addWithParents(folders, OnlinePlayPanel.normalize(a.getFolder()));
                addWithParents(foldersWithActors, OnlinePlayPanel.normalize(a.getFolder()));
            }
            for (Campaign.Actor a : listed) addWithParents(foldersWithListed, OnlinePlayPanel.normalize(a.getFolder()));
        }
        folders.remove("");
        Set<String> hiddenFolders = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (String folder : folders) {
            if (foldersWithActors.contains(folder) && !foldersWithListed.contains(folder)) hiddenFolders.add(folder);
        }
        return new Folders(folders, hiddenFolders);
    }

    /** Whether the folder or one of its parents is hidden. */
    static boolean hidden(String folder, Set<String> hiddenFolders) {
        for (String f = folder; !f.isEmpty(); f = OnlinePlayPanel.parentOf(f)) {
            if (hiddenFolders.contains(f)) return true;
        }
        return false;
    }

    /** Height of the visible rows below {@code parent}. */
    static double rowsHeight(TreeItem<ActorItem> parent) {
        double height = 0;
        for (TreeItem<ActorItem> child : parent.getChildren()) {
            height += child.getValue().actor() != null ? ACTOR_ROW : FOLDER_ROW;
            if (child.isExpanded()) height += rowsHeight(child);
        }
        return height;
    }

    /** Whether the actor's name or its owner's name contains the lower-case {@code query}. */
    static boolean matches(Campaign campaign, Campaign.Actor actor, String query) {
        if (actor.getName() != null && actor.getName().toLowerCase(Locale.ROOT).contains(query)) return true;
        Campaign.Player owner = campaign.player(actor.getOwnerId());
        return owner != null && owner.getName().toLowerCase(Locale.ROOT).contains(query);
    }

    /** Removes folders without actors below them; returns whether {@code item} still has children. */
    static boolean prune(TreeItem<ActorItem> item) {
        item.getChildren().removeIf(child -> child.getValue().actor() == null && !prune(child));
        return !item.getChildren().isEmpty();
    }

    /** A key that identifies a tree row across rebuilds. */
    static String key(ActorItem item) {
        return item.actor() != null ? "a:" + item.actor().getId() : "f:" + item.folder();
    }

    private static void addWithParents(Set<String> folders, String folder) {
        while (!folder.isEmpty()) {
            folders.add(folder);
            folder = OnlinePlayPanel.parentOf(folder);
        }
    }

    static void collectNames(TreeItem<ActorItem> parent, List<String> names) {
        if (parent == null) return;
        for (TreeItem<ActorItem> child : parent.getChildren()) {
            if (child.getValue().actor() != null) names.add(child.getValue().actor().getName());
            collectNames(child, names);
        }
    }

    static void collectFolders(TreeItem<ActorItem> parent, List<String> folders) {
        if (parent == null) return;
        for (TreeItem<ActorItem> child : parent.getChildren()) {
            if (child.getValue().actor() == null && !child.getValue().folder().isEmpty()) {
                folders.add(child.getValue().folder());
            }
            collectFolders(child, folders);
        }
    }
}
