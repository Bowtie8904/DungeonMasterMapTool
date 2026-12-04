package dmmt.ui;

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
        ContextMenu menu = new ContextMenu();
        if (browser.remote.remoteCatalog != null && browser.remote.remoteConnection == null)
        {
            menu.getItems().add(item("Refresh host library", MaterialDesignR.REFRESH, browser::refresh));
            if (entry != null && entry.isMap())
            {
                var pending = new MenuItem("Host map actions are not integrated yet");
                pending.setDisable(true);
                menu.getItems().add(pending);
            }
            return menu;
        }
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
        java.util.List<Entry> selected = maps;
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
        if (entry.isMultiLevel())
        {
            menu.getItems().addAll(
                    item("Open", MaterialDesignM.MAP_OUTLINE, () -> browser.commands.openMap(target.mapFile())),
                    tags,
                    item("Manage levels…", MaterialDesignL.LAYERS_TRIPLE_OUTLINE, () -> browser.commands.manageLevelsAction(target)),
                    item("Dissolve into separate maps…", MaterialDesignL.LAYERS_OFF_OUTLINE,
                         () -> {
                             if (!browser.remote.dispatchRemote("dissolve", java.util.List.of(target), null))
                                 browser.host.dissolveMultiLevel(target.mapFile());
                         }),
                    new SeparatorMenuItem(),
                    item("Rename…", MaterialDesignR.RENAME_BOX, () -> browser.commands.rename(target)),
                    duplicate,
                    export,
                    new SeparatorMenuItem(),
                    delete);
        }
        else if (entry.isMap())
        {
            menu.getItems().addAll(
                    item("Open", MaterialDesignM.MAP_OUTLINE, () -> browser.commands.openMap(target.mapFile())),
                    tags,
                    new SeparatorMenuItem(),
                    item("Rename…", MaterialDesignR.RENAME_BOX, () -> browser.commands.rename(target)),
                    duplicate,
                    merge,
                    export,
                    new SeparatorMenuItem(),
                    delete);
        }
        else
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
            if (!browser.isRoot(entry))
            {
                menu.getItems().addAll(
                        new SeparatorMenuItem(),
                        item("Rename…", MaterialDesignR.RENAME_BOX, () -> browser.commands.rename(target)),
                        delete);
            }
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
                if (action != duplicate && action != merge && action != tags && action != export
                        && !(action == delete && target.isMap()))
                {
                    action.setDisable(true);
                }
            }
        }
        return menu;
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
