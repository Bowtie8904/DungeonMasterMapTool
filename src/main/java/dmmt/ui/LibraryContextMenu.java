package dmmt.ui;

import dmmt.fx.Icons;
import dmmt.service.MapLibraryService.Entry;
import org.kordamp.ikonli.Ikon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignD;
import org.kordamp.ikonli.materialdesign2.MaterialDesignF;
import org.kordamp.ikonli.materialdesign2.MaterialDesignL;
import org.kordamp.ikonli.materialdesign2.MaterialDesignM;
import org.kordamp.ikonli.materialdesign2.MaterialDesignR;
import org.kordamp.ikonli.materialdesign2.MaterialDesignT;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;

import static dmmt.ui.MapBrowser.*;

/**
 * The context menu of the library tree: the actions for the clicked map, folder or empty space, local or remote.
 */
final class LibraryContextMenu {
    private final MapBrowser browser;

    LibraryContextMenu(MapBrowser browser) {
        this.browser = browser;
    }

    ContextMenu buildMenu(Entry entry)
    {
        if (browser.remote.remoteCatalog != null && browser.remote.remoteConnection == null)
        {
            return readOnlyHostMenu(entry);
        }
        ContextMenu menu = new ContextMenu();
        if (entry == null)
        {
            entry = browser.tree.getRoot().getValue();
        }
        Entry target = entry;
        java.util.List<Entry> maps = browser.selectedMaps();
        if (maps.isEmpty() && browser.tree.getSelectionModel().getSelectedItems().size() <= 1 && entry.isMap())
        {
            maps = java.util.List.of(entry);
        }
        SelectionItems items = selectionItems(target, maps);
        if (entry.isMultiLevel())
        {
            addMultiLevelItems(menu, target, items);
        }
        else if (entry.isMap())
        {
            menu.getItems().addAll(
                    item("Open", MaterialDesignM.MAP_OUTLINE, () -> browser.commands.openMap(target.mapFile())),
                    items.tags(),
                    new SeparatorMenuItem(),
                    item("Rename…", MaterialDesignR.RENAME_BOX, () -> browser.commands.rename(target)),
                    items.duplicate(),
                    items.merge(),
                    items.export(),
                    new SeparatorMenuItem(),
                    items.delete());
        }
        else
        {
            addFolderItems(menu, target, items.delete());
        }
        if (browser.remote.remoteCatalog == null && entry.isMap() && browser.apiUrlProvider != null && browser.apiUrlOptionsVisible)
        {
            menu.getItems().add(item("Copy API URL", MaterialDesignC.CONTENT_COPY,
                                     () -> browser.copyApiUrl(target.mapFile())));
        }
        if (browser.tree.getSelectionModel().getSelectedItems().size() > 1)
        {
            for (MenuItem action : menu.getItems())
            {
                if (action != items.duplicate() && action != items.merge() && action != items.tags() && action != items.export()
                        && !(action == items.delete() && target.isMap()))
                {
                    action.setDisable(true);
                }
            }
        }
        return menu;
    }

    /** The host library shown without an editor connection only offers a refresh. */
    private ContextMenu readOnlyHostMenu(Entry entry)
    {
        ContextMenu menu = new ContextMenu();
        menu.getItems().add(item("Refresh host library", MaterialDesignR.REFRESH, browser::refresh));
        if (entry != null && entry.isMap())
        {
            var pending = new MenuItem("Host map actions are not integrated yet");
            pending.setDisable(true);
            menu.getItems().add(pending);
        }
        return menu;
    }

    /** The menu items that act on the selected maps; they stay enabled when several rows are selected. */
    private record SelectionItems(MenuItem duplicate, MenuItem delete, MenuItem merge, MenuItem tags, MenuItem export)
    {
    }

    private SelectionItems selectionItems(Entry target, java.util.List<Entry> selected)
    {
        MenuItem duplicate = item("Duplicate", MaterialDesignC.CONTENT_COPY, () -> browser.commands.copyMaps(selected));
        MenuItem delete = danger(item("Delete…", MaterialDesignD.DELETE_OUTLINE, () -> {
            if (target.isMap())
            {
                browser.commands.deleteMaps(selected);
            }
            else
            {
                browser.commands.delete(target);
            }
        }));
        duplicate.setDisable(selected.isEmpty());
        delete.setDisable(target.isMap() && selected.isEmpty());
        MenuItem merge = item("Combine into multilevel map", MaterialDesignL.LAYERS_PLUS,
                              () -> {
                                  if (!browser.remote.dispatchRemote("merge", selected, null))
                                      browser.host.mergeIntoMultiLevelMap(selected);
                              });
        merge.setDisable(selected.size() < 2 || selected.stream().anyMatch(Entry::isMultiLevel));
        MenuItem tags = item(selected.size() > 1 ? "Add tags…" : "Manage tags…",
                             MaterialDesignT.TAG_MULTIPLE_OUTLINE, () -> {
                    if (browser.remote.remoteConnection != null)
                        browser.remote.remoteTags(selected);
                    else
                        browser.host.manageTags(selected);
                });
        tags.setDisable(selected.isEmpty());
        MenuItem export = item(selected.size() > 1 ? "Export " + selected.size() + " maps…" : "Export…",
                               MaterialDesignF.FILE_EXPORT_OUTLINE, () -> browser.commands.exportAction(selected));
        export.setDisable(selected.isEmpty());
        return new SelectionItems(duplicate, delete, merge, tags, export);
    }

    private void addMultiLevelItems(ContextMenu menu, Entry target, SelectionItems items)
    {
        menu.getItems().addAll(
                item("Open", MaterialDesignM.MAP_OUTLINE, () -> browser.commands.openMap(target.mapFile())),
                items.tags(),
                item("Manage levels…", MaterialDesignL.LAYERS_TRIPLE_OUTLINE, () -> browser.commands.manageLevelsAction(target)),
                item("Dissolve into separate maps…", MaterialDesignL.LAYERS_OFF_OUTLINE,
                     () -> {
                         if (!browser.remote.dispatchRemote("dissolve", java.util.List.of(target), null))
                             browser.host.dissolveMultiLevel(target.mapFile());
                     }),
                new SeparatorMenuItem(),
                item("Rename…", MaterialDesignR.RENAME_BOX, () -> browser.commands.rename(target)),
                items.duplicate(),
                items.export(),
                new SeparatorMenuItem(),
                items.delete());
    }

    private void addFolderItems(ContextMenu menu, Entry target, MenuItem delete)
    {
        menu.getItems().addAll(
                item("New map here…", MaterialDesignM.MAP_PLUS, () -> {
                    if (!browser.remote.dispatchRemote("new", java.util.List.of(), target.path()))
                        browser.host.newMapIn(target.path());
                }),
                item("Import maps here…", MaterialDesignF.FILE_IMPORT_OUTLINE, () -> browser.commands.importAction("import", target.path())),
                item("Import folder here…", MaterialDesignF.FOLDER_DOWNLOAD_OUTLINE,
                     () -> browser.commands.importAction("importFolder", target.path())),
                item("Import multilevel map here…", MaterialDesignL.LAYERS_PLUS,
                     () -> browser.commands.importAction("importMultiLevel", target.path())),
                item("New folder…", MaterialDesignF.FOLDER_PLUS_OUTLINE, () -> browser.commands.createFolder(target.path())));
        if (!browser.isRoot(target))
        {
            menu.getItems().addAll(
                    new SeparatorMenuItem(),
                    item("Rename…", MaterialDesignR.RENAME_BOX, () -> browser.commands.rename(target)),
                    delete);
        }
    }

    static MenuItem item(String text, Ikon ikon, Runnable action)
    {
        MenuItem item = new MenuItem(text, Icons.icon(ikon));
        item.setOnAction(event -> action.run());
        return item;
    }

    static MenuItem danger(MenuItem item)
    {
        item.getStyleClass().add("danger");
        return item;
    }
}
