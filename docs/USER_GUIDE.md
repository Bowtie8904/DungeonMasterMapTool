# User guide

> Tip: every button in the application has a tooltip that names its function and shortcut.

The application interface is English regardless of the system language. Native file and folder dialogs may use the
operating system's language.

## 1. Window layout

- **Left:** the collapsible **map browser** (library and map actions).
- **Centre:** the **map canvas**. A floating **tool chip** at the top names the active tool ("Esc or right-click to exit").
- **Right:** a vertical **icon rail** with one icon per DM controls section: *Tools, Fog of war, Lighting, Weather, Effects, Text, Map building, Player view, Performance*. Click an icon to open that section as an overlay to the left of the rail; click it again to close it, or click another icon to switch. The overlay stays open while you work on the map and nothing is open on startup. Tabs you never use can be hidden in the **Settings** window, which removes their icons from the rail (see [settings reference](SETTINGS.md)).
- **Bottom:** a status bar whose activity message reports saves, imports, loading and errors; a persistent **Player view: Off / Live / Frozen** indicator is separated from the current song by extra spacing and a divider. **Frozen** is bold blue text; if the player window is closed while frozen, it reads **Frozen (window off)**. Use the chart button to toggle optional rendering diagnostics; the panel stays open until toggled off.

## 2. Map library (left sidebar)

The **Maps**, **Tokens** and **Encounter** tabs share the left sidebar with **DM Link** and **Online Play**; only one is open at a time. Only the open tab shows its label and takes the free width; the others show their icon (hover for the name). The sidebar button collapses the sidebar.

### Character tokens

![Token library](images/token-library.png)

In **Tokens**, create a named, colored token, import an image file (PNG, JPEG, GIF, BMP, WebP or TIFF), or paste an image from the clipboard (toolbar or Ctrl+V in the token browser or editor). Ordinary text paste still works in text fields. Choose **Circle** (default) or **Square**; the crop preview changes to match. The editor supports dragging to pan and a slider/mouse wheel to zoom, both on creation and later edits. You can pan to the source image's edges, leaving transparent space outside the image. **Border** is on by default; untick it to remove both the colored border and the added background, keeping transparent artwork transparent. Without an image, a colored character silhouette is used. Default diameter (or square side length) is **1 tile**, adjustable in **0.5-tile steps**.

The **Tokens** tab holds ordinary image-only tokens; adversaries and environments live in the **Encounter** tab, whose segmented selector switches between **Adversaries** and **Environments** (the active section is highlighted). Each kind (images, adversaries, environments) has its own nested folders and shows only its own entries; search matches entry or folder names. Creating, renaming, moving or deleting a folder in one section never changes another. Drag entries/folders to reorganize them. A token library saved before images and adversaries had separate folders is split on first load: each folder goes to the section whose tokens it (or a subfolder) holds, a folder without tokens follows its nearest parent that has some, and a folder tree with no tokens at all appears in both sections, so nothing is lost; delete it from the section where it is not wanted. Right-click a token to edit its image/crop, color or default size, rename, duplicate or delete it. Double-click opens the editor of an image token and the **statblock** of an adversary or environment (their image editor is in the right-click menu).

**Adversary library:** copy a `daggerheart-companion/adversary` export from Daggerheart Companion, open **Encounter → Adversaries**, and click **Import clipboard** (or press **Ctrl+V** in the list). The standard token editor lets you customize the imported artwork, crop, name, color, shape, border and size before saving. Imports start red and use the export's artwork when available; adversaries cannot be created from scratch. Imported artwork supports the same formats as the token editor (PNG, JPEG, GIF, BMP, WebP and TIFF; only the first frame of an animation is used), also when pasted directly onto the map. Templates persist in `dmmap-tokens`, independently of any campaign. Drag an adversary onto **any map**, even without Online Play, to place a hidden token with its full statblock and fresh HP/Stress/token tracks. Double-click the placed token to open its combat statblock. Each placed adversary gets a **marker color** that only the DM sees: a short colored arc on the top left of the token's rim. The 14 colors (Red, Blue, Yellow, Green, Magenta, Cyan, Orange, Purple, Lime, Pink, Teal, Brown, White, Lavender) are unique on a map while they last; after that a color is only unique among adversaries of the same kind. The color stays with the token until it is deleted, defeated adversaries included, and shows as a dot in the party dock's **On this map** list and in the statblock window's heading (its name in the window title). Right-click the token and choose **Marker color** to change it. Maps saved before marker colors give their adversaries one when they are opened. In Online Play the DM chat's **Apply damage** button on a player's damage roll picks adversaries by these colors (see [DM chat](DM_CHAT.md#apply-damage)). Each placement owns an independent copy: changing or deleting a library template does not alter existing adversaries. Double-clicking a library adversary opens its statblock too: rolls, reaction prompts, links and countdowns work, while HP, Stress, tokens and **Defeated** stay disabled until the adversary is placed on a map. In DM Link the list and edits belong to the host.

**Environment library:** copy a `daggerheart-companion/environment` export, open **Encounter → Environments**, and click **Import clipboard** (or press **Ctrl+V** in the list). The environment is saved straight into the selected folder, with the export's artwork when it has one (shown as a rounded square; without artwork the terrain icon). Change the artwork later with **Edit image...** in the right-click menu; environments cannot be created from scratch. Double-click (or **Open statblock**) shows the full statblock with the artwork, description, impulses, potential adversaries (names of adversaries in your library are links to their statblocks), Difficulty, the tokens and the features. The export's encounter state (tokens, note) is not imported.

**The map's environment:** every map can have one environment, seen only by the DM. Like a placed adversary, it is saved in the map itself (shared by all levels of a multilevel map), so it stays attached when the map is opened in another campaign, without Online Play, in DM Link or after a `.dmmpack` export. The map keeps its own copy of the statblock; edits to the library entry reach the copy when the map is opened, and a deleted library entry leaves the copy alone. Drag an environment from the library onto the map, choose **Make active on this map** in its right-click menu, or use the environment pill next to the level switcher (top left of the map): it shows the name and Difficulty, clicking it opens or closes a compact statblock below it (name, Difficulty, tokens and features, without the artwork and background text; its open icon shows the full statblock), and its swap button picks another environment or **None** (with no environment, clicking the pill picks one too). The library marks the open map's environment with a pin. Changing the environment starts its tokens at 0; changes and token counts are undoable. Hide the pill with `encounter.mapEnvironment` in Settings.

**Statblock buttons:** in adversary and environment statblocks, dice are roll buttons (damage dice post a damage card with **Take damage**), "*Trait* Reaction Roll" prompts the players with the statblock's Difficulty, the speech-bubble button links the feature in the chat, and **Countdown (n)** (also "Progress Countdown (n)" and similar) is a green button that starts a campaign countdown named after the feature at n. They need a hosted Online Play session.

Select a placed token and drag the **round rotation handle above it** to rotate freely around its center, without angle snapping. You can also **scroll over the selected token** to rotate smoothly; scrolling elsewhere still zooms the map. Ctrl and Alt + wheel keep their usual functions. Rotation is undoable and saved per placed token, including through copy/paste and map export; library edits do not change it. Only the artwork rotates: DM name tags and visibility badges stay upright. Rotation handles never appear in player output.

Drag a token onto the DM map to place it **hidden from players**. Drag to move with **half-grid snapping**, or hold **Shift** to move freely. Resize with the bottom-right selection handle or the right-click **Resize** action. While dragging the resize handle, a small DM-only label at the token's center shows its current **diameter or square side length in tiles**, not its radius (for example, **2.5 tiles**). The label disappears when resizing ends. The map context menu toggles player visibility and an optional **DM-only name tag** (off by default), or removes the instance. Tokens support Ctrl-click, marquee selection, group movement, arrow nudging, Delete/Backspace, copy/paste and undo/redo like other map elements. Names are never shown to players.

**Token lights:** right-click a placed token and choose **Add light (torch)** to attach a light to that token instance only (it is not part of the library token). The token menu then shows a **Light** submenu with the same options as a map light (Light on, Fog reveal, Range, Brightness, Flicker, Color, Blocked by walls); switch the light off instead of removing it. The light follows the token when it moves or rotates, and is undoable, copied, saved and exported with the token.

**Character torches:** Torch is available in both the Items and Weapons compendiums. Each torch in Loot has a matching carried weapon in Equipment, including on existing characters. Use **Equip** in Loot or Equipment to wield it as a one-handed Secondary, Presence, Melee, physical d4 weapon; normal weapon-burden rules apply. The Loot action becomes **Unequip** while it is active. Its **Light** feature automatically gives all of that character's actor tokens the configured torch light while equipped, following movement and ending on unequip. Change the `tokenLight` step of the Torch weapon (`dmmap-daggerheart/weapons/torch.json`, or **Edit entries** in the DM compendium) to adjust its radius (initially 6 tiles), color, brightness, flicker, wall blocking or fog reveal; see [Daggerheart data](DAGGERHEART_DATA.md) for values and reload instructions. This does not replace a manually attached token light. Each Loot quantity unit has its own weapon: deleting or transferring one weapon removes/transfers one torch, and deleting a Loot stack removes its matching weapons.

**Effects on tokens:** some effects change the character's tokens while they last. Lit items such as the Glowmoss Mushroom or Warding Candle give the token light (when several lights apply, the one that reaches farthest is used). The Growing and Shrinking Potions draw the token at double or half size. A token with the **Hidden** condition (from the Invisibility card, the Invisibility Potion or the Elusive Amulet, or set by the DM on any token, adversaries included) is not shown on the map of any player who doesn't control it; its own players and the DM see it faded, like a token the DM has hidden from players. While the Soulweave Cloak makes a character Incorporeal, its player can move the token through walls and closed doors.

**Character automation:** Class, card, item and effect automation comes from the Daggerheart catalog files. Automation in the retired version-1 format does not run; its sheet row shows a notice. See [Online Play](ONLINE_PLAY.md#character-automation-and-older-data).

**DM character-light edits:** right-click a token with an equipped torch and open **Light** to use the same controls as a manually attached light. The submenus show its current radius, brightness, color and flicker values. Edits apply to **every token for that character across maps**, survive restarts and unequip/re-equip, and do not modify the player's inventory or a manually attached light. If both lights exist, **Light** edits the manual light and **Character light** edits the equipped one; **Add additional light (torch)** adds a separate manual light. **Reset character light** removes the character override and restores the equipped weapon's saved light values. These edits and resets support Undo/Redo. Hide the character menu with `online.characterLightControls` in Settings; lights keep working.

Player-visible actor tokens temporarily clear fog within their sight range, blocked by walls and closed doors, even without a torch. Set **Actor token fog sight range** in **Settings > Fog and lighting** (default 40 tiles, range 1–100); larger ranges can slow wall-dense maps. This sight does not create light: dark areas remain dark. The shared player view combines all visible actor tokens' sight; online players use sight from their own controlled actor tokens. Sight alone does not permanently reveal fog or add explored memory.

Token artwork is affected by map lighting and fog. Hidden tokens use the same crossed-out-eye badge as hidden text boxes; DM name tags and badges remain above lighting.

Character-token borders match normal DM token thickness (5.5% of the diameter) in both the preview and saved artwork.

**Character tokens:** enable **Edit mode** and click the portrait on a character sheet, or use **Customize token** in the player's Actors list. Choose an image or use **Paste image** / **Ctrl+V**, drag to pan, and use the slider or mouse wheel to zoom. Character tokens always have a circular border; choose its color (initially your assigned account color) and size (initially 1 tile, in half-tile increments). **Save token** replaces the sheet portrait and both player/DM actor-list images, and updates the actor's linked map tokens, including when revisiting maps. Position, rotation, conditions and visibility are preserved. Actor tokens are placed with the DM name tag off; when enabled, it follows the character's current name after renames. The source image and crop remain editable. If browser clipboard permissions are unavailable, use Ctrl+V. Disabled actors are read-only for players; the DM can still edit their sheets.

Maps store their own instances and PNG artwork in `assets\tokens`, referenced by relative paths in the project file. For image-only tokens, library image, shape, border, name and color edits update linked maps without changing placed sizes, positions, rotation or visibility; adversary placements instead keep their independent definitions. Deleting a library token permanently removes its library metadata and any PNGs no longer used by another library token; placed tokens remain intact using the map's own copy. Unopened maps keep their last-saved appearance until opened. Exported `.dmmpack` files include current linked artwork while the token remains in the library, or the map's saved artwork after deletion; importing on another computer restores them without adding them to its token browser. The token library is stored in `dmmap-tokens` beside the settings file, with PNG originals/crops in `images` and metadata in `tokens.json`; keep the whole folder when backing up the reusable library. Token artwork is loaded on demand into a cache of 32 MiB of pixel data, and moving tokens does not redraw the map background. Open maps, undo history and a frozen player view keep their token artwork even if the library entry is deleted meanwhile.

**Settings > DM controls tabs > Tokens** and **Encounter** hide those tabs or their individual actions without removing data. The local API exposes `tokens.browser`, `tokens.create`, `tokens.import`, `tokens.paste`, `tokens.folder`, `tokens.refresh`, `encounter.browser`, `encounter.adversaries`, `encounter.environments`, `encounter.adversaries.import`, `encounter.environments.import`, `encounter.folder`, `encounter.refresh`, `encounter.mapEnvironment.statblock` and `encounter.mapEnvironment.change` through normal control discovery; creation/import actions open the same editor on the DM computer.

### Map browser

![Map browser](images/map-browser.png)

The library is the app-managed `dmmap-projects` folder shown as a tree, like a file browser.

- **Folders** group maps (campaign, cities, wilderness, ...). They can be nested, expanded and collapsed.
- Each map is shown by **name only**, with a **thumbnail** (hover for a larger preview). Thumbnails show only the map images (never fog, lights or effects) at the current rotation.
- The currently open map is highlighted, and its name is shown at the top.
- **Toolbar:** New map, Import dd2vtt, Import folder, Import multilevel map, Save, Auto-save toggle (with interval), New folder, Refresh, Rotate left, Rotate right.
- **Search bar:** case-insensitive live filter on map names, tags and folder names. The search is split into words, and **every word** must match part of the map name or a tag; words may match different fields. For example, `tav haven` finds a map named `Haven` tagged `tavern`. A matching map is shown with its parent folders, a matching folder with its content. `Esc` or the clear button restores the tree.
- **Open a map:** double-click or press `Enter`. The current map is auto-saved first.
- **Recent maps:** the list below the tree shows the maps you opened last (most recent first, size set by `ui.recentMaps.max`). Double-click one to open it again. The **Previous map** arrow beside the heading opens the last other map; press again to switch back. It auto-saves the current map and respects player freeze, and is disabled when no previous map is available. For Stream Deck, choose **DM Control > Maps > Previous map** (`maps.previous`).
- **Move:** drag & drop maps or folders onto a folder (or onto empty space for the library root). Hovering a collapsed folder while dragging expands it. Folders dropped onto a map go to that map's folder. With several entries selected, dragging any of them moves **all selected entries** (entries inside a selected folder travel with it); entries that cannot be moved (name taken, folder into itself) are skipped and listed afterwards.
- **Merge by drag & drop:** drop a map **onto another map** to build a multilevel map. The target turns green and shows what happens: map onto map → *Create a multilevel map*; map onto a multilevel map (or a multilevel map onto a map) → *Add to the multilevel map*; multilevel map onto a multilevel map → *Merge the levels into this map* (the map you drop onto keeps its name and shared settings, the dragged one gives up its levels and disappears). The level dialog opens first so you can set the order. Dragging **several selected maps** onto a map adds all of them in one go; if multilevel maps are involved, the target keeps its name and settings when it is a multilevel map, otherwise the first dragged multilevel map does.
- **Select several maps** with `Ctrl+click` / `Shift+click` to duplicate, delete or drag them all at once. Ordinary and multilevel maps can be selected together. Right-clicking a selected map preserves the selection; right-clicking an unselected entry selects only that entry.
- **Context menu on a map:** Open, Manage tags, Rename, Duplicate, Make multilevel map, Delete. **On a multilevel map:** Open, Manage tags, Manage levels, Dissolve into separate maps, Rename, Duplicate, Delete. With multiple maps selected, **Add tags**, **Duplicate** and **Delete** apply to every selected map; **Make multilevel map** is enabled only for two or more ordinary maps and merges the entire selection. It is disabled for a single map or selections containing multilevel maps. All other menu actions are disabled during multi-selection. Mixed map/folder selections disable all menu actions. **On a folder** (or empty space): New map here, Import map here, Import folder here, Import multilevel map here, New folder, Rename, Delete.
- **Keyboard:** `F2` rename and `Enter` open require a single selection. `Delete` deletes all selected maps with one confirmation listing them; deleting a single folder states how many maps it contains.
- **Duplicate** creates `Name (Copy)`, `Name (Copy 2)`, ...
- **Rename** renames the package folder and file on disk. Names cannot be empty, contain `<>:"/\|?*`, be reserved Windows names, or duplicate a name in the same folder.
- Leaving an unsaved new map asks **Save / Discard / Cancel**.

Thumbnails are rebuilt only when a map's images change or the thumbnail is missing; fog, light, text and camera edits
do not rebuild them. Moving or renaming a map on the same drive keeps its large-image cache; copies and moves to
another drive may rebuild it once.

On disk each map is a package: `<folder>/<Map Name>/<Map Name>.dmmap` plus `assets`, `imports` and `thumbnail.png` (hidden in the tree). A multilevel map is a package `<folder>/<Map Name>/<Map Name>.dmlevels` with one ordinary map package per level below `levels/` (also hidden in the tree).

**Exporting and importing maps**

Select one or several maps in the map browser, right-click and choose **Export...**. All selected maps are written into a single `.dmmpack` file (including multilevel maps, with their assets). To bring them back, right-click a folder, choose **Import maps here...** and pick the `.dmmpack` file, just like a `.dd2vtt` or `.uvtt` file. **Import folder here...** also finds `.dmmpack` files in the chosen folder and its sub-folders, and all file types can be mixed in one import. Imported maps get new names (`Name (2)`) if the name is already taken.

**Map tags**

Right-click a map and choose **Manage tags...**. Type a tag and click **Add** (or press `Enter`); remove a tag with its small cross button. Tag names are trimmed, stored and displayed in **UPPERCASE**, including older tags and suggestions, and cannot appear twice on the same map, regardless of capitalization. The tag input also displays uppercase as you type. Suggestions come from tags already used in the library: typing `tav` displays `TAV` and suggests `TAVERN`, without autocompleting the name. An overlay below the field shows up to **five suggestions**, all visible without scrolling: navigate with **Up/Down** and accept with **Enter**, or click a row to fill the field, then add it. **Escape** dismisses suggestions. **Apply** saves the edits; **Cancel** discards them.

Select several maps and choose **Add tags...** to add the same tags to all of them without removing any existing tags. A multilevel map shows the unique tags of all its levels together; adding or removing a tag affects **every level**. Original per-level tags stay with their maps when combined, and dissolving or moving a level out retains its original tags plus later whole-map changes. Tags cannot be edited per level in Manage levels.

Suggestions are ranked by how closely they fit your input: exact matches first, then tags starting with the text, then tags containing it elsewhere. Earlier matches and fewer extra characters rank higher, with alphabetical order breaking ties. Only the five best matches are shown.

Imports automatically inherit known tags whose full name appears in the source filename, case-insensitively: if `tavern` is already used, importing `haven small criminal tavern.dd2vtt` adds it. This applies to single, batch and multilevel imports.

**Settings > Import > Auto tags** (`import.autoTags`) supplies additional filename-matching tags even in an empty library. Edit the comma-separated list and press Enter or leave the field to save it. It starts with `TAVERN, INN, DUNGEON, CAVE, FOREST, CASTLE, VILLAGE, TOWN, CITY, SEWER, TEMPLE, CRYPT, RUINS, CAMP, BRIDGE, HARBOR, SHOP, RIVER, SWAMP`; tags are trimmed, uppercased and deduplicated. Changes affect future imports only, without a restart. Clear the list to keep only existing-library tag inheritance, or use the reset button to restore the examples.

## 3. Creating and importing maps

![Import dialog](images/import-location-dialog.png)

**Import a dd2vtt/uvtt map**

1. Click **Import dd2vtt** (or right-click a folder → *Import map here*).
2. Pick the file in the system file chooser. The last used directory is remembered.
3. A location dialog shows the library folder tree only. Choose or create a folder and confirm the map name (pre-filled from the file).
4. The map image, walls, lights, doors, windows and grid are converted and copied into the library. The original file is no longer used.

Enclosed rooms are automatically given DM-only labels **Room 01**, **Room 02**, etc., using the same boundaries as
Reveal room. Outside areas (regions touching the map's outer bounds) and regions that cannot fit a complete grid-square-sized
square inside their detected interior are skipped, without gaps in numbering. This excludes thin L-shaped gaps even when
their overall bounding box is wide and high. This applies to single, batch,
folder and multilevel imports; numbering starts anew on each imported map/level. Labels use the configured room-label
style, stay centred while edited and can be renamed, moved or deleted normally. Turn off **Auto label rooms**
(`import.autoLabelRooms`) in Settings to disable this for future imports; existing maps are not relabelled.

**Batch import**

- Imports share background work with audio preparation. **Work mode** (`work.mode`, Settings > Storage and caches)
  chooses between `session` (lighter, for play) and `preparation` (more audio work in parallel before a session).
- Select several files in the chooser, or use **Import folder…** to import every `.dd2vtt`/`.uvtt` found in a folder and its sub-folders. **Import folder…** re-creates the folder's sub-folder structure in the library (a sub-folder only appears once a suitable map is found in it; empty sub-folders are skipped). A plain multi-file selection always imports flat into the target folder.
- The location dialog asks only for the target folder. Maps are named after their files; duplicates get a suffix (`Name (2)`).
- Files in the same folder that look like the **levels of one building** are imported automatically as **one multilevel map** (unless you set `import.autoMergeMultiLevel=false`, see [settings](SETTINGS.md#importautomergemultilevel); then every file becomes its own map), ordered by level number:
  - names that differ only by a level number, optionally followed by a room name: `haus_00 … haus_03`, `Inn 1`, `Inn 2`, `tower_upper_02_barracks … tower_upper_10` (levels are named `Level 02 – barracks` etc.); the number may also be in parentheses, `kings castle (1) … kings castle (3)` — the pattern left by renaming several files to the same name at once;
  - a file without a number becomes the lowest level only when its entire name matches the prefix before the level number (case-insensitive; underscores read as spaces). For example, `schilftritt_tor.dd2vtt` joins `schilftritt_tor_00.dd2vtt` and `schilftritt_tor_01.dd2vtt`, but `schilftritt.dd2vtt` stays separate. It would join `schilftritt_00.dd2vtt` and `schilftritt_01.dd2vtt`. The multilevel map is named after the matching base file.
  - Series with a repeated number (`Market 1 day`, `Market 1 night`) and merely similar names (`Goblin Cave`, `Goblin Camp`) stay separate maps — merge them afterwards if needed.
- Import runs in the background with progress in the status bar (`Importing 3/12: name...`). The open map is not switched. Failed maps are removed again, the batch continues, and a final dialog lists failures.

**Duplicate detection**

- Whenever you pick dd2vtt/uvtt files to import (single file, multi-file/folder batch import, or the files chosen for a multilevel map's levels), the app checks each file's name against the **original file name** stored in every map already in the library - never the map's current library name, since maps can be renamed after import. For multilevel maps, every level is checked individually.
- If any files match, by default (`import.duplicateBehavior = ask`) a dialog lists only those duplicates, each with its own checkbox (all ticked by default). Use **Select all** / **Select none** to toggle every row at once, then choose **Cancel** (abort the whole import), **Don't import duplicates** (skip every listed duplicate), or **Import selected** (import only the ticked ones). Files that are not duplicates are always imported and never shown in the dialog.
- Set `import.duplicateBehavior` to `always` or `never` (see [settings](SETTINGS.md#importduplicatebehavior)) to always import duplicates, or always skip them, without being asked.
- Maps without a stored original file name are never flagged as duplicates.

**Create a custom map**

1. Click **New map**.
2. Drag & drop images (png/jpg/webp) onto the canvas, or use **Add image** in the *Map building* section.
3. Position and scale layers, then draw walls if you want line-of-sight lighting (see [Map building](#11-map-building)).
4. Click **Save** and choose a folder and name in the location dialog.
5. This tool has no capability of maintaining map object assets. It is meant to be used with map images created via some other tool. You will not be able to start with a blank canvas and create a full map in this tool.

### Multilevel maps (buildings with several floors)

Dungeon Alchemist can export every floor of a multi-story building as its own dd2vtt file. A **multilevel map** keeps all those floors together: the library shows it as **one map** (with a layers badge; the tooltip shows the number of levels and a preview of the level opened last), and you switch floors while playing.

**Create one**

- **Import:** click **Import multilevel map** in the library toolbar (or right-click a folder → *Import multilevel map here*) and select all level files at once. The level dialog lists them **lowest level at the top**, sorted by file name and with suggested level names (e.g. `haus_00 … haus_03` → *Level 00 … Level 03*). Reorder, rename, remove or add levels, click **Next**, then pick the folder and name (pre-filled with the part all file names share).
- **Batch import:** files numbered like levels are grouped automatically (see *Batch import* above).
- **Merge existing maps:** select two or more ordinary maps in the library (`Ctrl+click` / `Shift+click`) and right-click → *Make multilevel map…*. This menu action is disabled for a single selected map. Alternatively, drag a map (or several selected maps) onto another map. The maps are **moved** into the new multilevel map and no longer appear on their own; their fog, lights, effects and cameras are kept. File names do not have to match — set the order in the dialog.

**Switch levels**

- For multilevel maps with two or more levels, a small switcher appears at the top left of the map: a dropdown to jump to any level (lowest at the top; hovering an entry shows a preview of that level), then **▼** one level down and **▲** one level up, the position (`2 / 4`) and a pencil button to manage the levels.
- `Page Up` / `Page Down` go one level up / down.
- The open level is saved before switching; only the open level is kept in memory.
- Saving remembers the open level; reopening the map returns to it. A map opened for the first time starts on the lowest level.

Neighbouring floors are prepared in the background, so switching to them is quick; this never changes the cameras or
a frozen player view.

**What is per level and what is shared**

- **Per level:** map rotation, fog of war, camera positions and the player view zoom, image layers, walls, doors/windows, lights, effects and text boxes. Rotating one level does not rotate the others.
- **Shared by all levels** (changing it on any level changes it for all): time of day, ambient brightness, weather, image layer lock, fog on/off, DM view zoom, player zoom offset, text layer visibility and the last used text settings.

**Manage levels** (right-click the multilevel map → *Manage levels…*, or the pencil in the switcher)

- **Insert** levels anywhere: new entries are added below the selected level, from dd2vtt files, from existing library maps (moved in) or as an empty level.
- **Reorder** by dragging levels in the list (or `Alt+↑` / `Alt+↓`).
- **Right-click a level** to rename it (`F2` or double-click), delete it (`Delete`), or **move it out as a separate map**. Moving out asks for the map name, pre-filled with the level's original file/map name (or `<multilevel map> <level>`); the map is placed next to the multilevel map and keeps the shared settings it had. *Keep in the multilevel map* undoes this before you click **Apply**.
- **Apply** summarizes what happens (deleted levels, levels moved out) and asks for confirmation.
- A multilevel map left with **one level** becomes an ordinary map with the same name. Removing the **last** level asks for confirmation and deletes the whole multilevel map.
- **Dissolve** (right-click the multilevel map → *Dissolve into separate maps…*) turns every level into a separate map next to it; nothing is deleted.
- If the open level is removed, the nearest remaining level is opened (preferring the level below).
- Renaming, duplicating, moving and deleting the whole multilevel map work like for any other map in the library.

## 4. Navigating the map

- **Zoom:** mouse wheel, centred on the cursor.
- **Pan:** right-drag (or drag with a suitable tool).
- **Rotate the whole map** in 90° steps with the rotate buttons in the sidebar. Image layers, walls, fog, lights, effects, text boxes and both cameras rotate consistently and the rotation is saved.
- **Player viewport rectangle:** when the player window is open, the DM view shows a window-like rectangle (cyan border with a "Player view" title bar) representing what the players see. Drag it by its title bar with the Select tool. Hold the cursor near or beyond an unobstructed map edge to pan the DM view continuously, even with a stationary cursor or outside the DM window; the grabbed point stays under the cursor. Speed increases toward the edge (default 40-pixel zone, up to 600 logical pixels/second) and stays capped beyond it, with controlled diagonal movement at corners. Scrolling pauses over control overlays, and stops on release, cancellation, focus loss, map/level changes or player-window closure. The whole drag is one undo step; while frozen, only the staged viewport moves. Neither zoom nor map rotation changes. Enabled by default; disable or tune it in **Settings > Player screen** (`player.viewportEdgeScroll.*`).

Large images (> 4096 px) are rendered at full resolution through an on-disk tile pyramid built in the background the first time a map is opened.

## 5. Player view (second screen)

![Player view section](images/player-view-section.png)

Controls are in the *Player view* section.

- **Player window** toggle: opens a borderless fullscreen window on the chosen monitor. Use the **screen selector** to pick the exact monitor.
- **Independent windows:** minimizing the DM window leaves the player view visible. Neither window is always on top, so you can switch to a browser or another application normally. The player view has its own taskbar entry; closing the DM window still closes both views and exits the app.
- **Windows taskbar:** Player View has its own taskbar group and icon (a cyan monitor with an eye), separate from the DM window even when taskbar buttons are combined, and Windows Peek does not fade the player screen out. No Windows settings are needed. If this Windows integration fails, the status bar shows a warning. The icon file is kept in `%LOCALAPPDATA%\DungeonMasterMapTool\window-icons` (fallback: `~\.dmmt\window-icons`).
- **1-inch calibration:** enter the physical **screen diagonal** of the player monitor (stored per screen) and the **tile size in inches** (default 1). The zoom is derived automatically so each grid tile measures that size. The **1 in test square** toggle shows a square on the player screen so you can verify it with a ruler.
- **Show grid** (grid icon on the second row): toggles grid lines over the player map, below lighting, effects and fog. The adjacent **grid opacity** slider sets line opacity from 0-100% (default 8%, `ui.gridOpacity`, shared with the DM background grid). Visibility is off by default and remembered across maps and restarts (`player.showGrid`). Works while frozen without changing DM grid visibility. Grid lines already baked into the map image cannot be hidden.
- **Freeze:** snapshots the *entire* project (map, fog, lights, effects, camera) for the players. You can switch maps or edit freely while they keep seeing the old state. You can still move the player viewport; on **unfreeze** the player view adopts the current map and the staged rectangle.
- **Subtle scene transitions:** live map/level switches use a short, eased 0.4-second crossfade, with no sliding, zooming or black flash to distract from play or move the map beneath miniatures. Unfreezing crossfades only when the map, player viewport or player-facing content changed; freezing and unfreezing without changes (or moving only the DM camera) stays seamless. Normal live panning/zooming remains immediate, and handouts are not affected.
- The player view never shows DM helpers: wall guides, door state lines, badges, viewport handles, selection outlines or text-box editing.
- **Handout** button: see [Handouts](#13-handouts).

## 6. Fog of war

![Fog of war section](images/fog-section.png)

The *Fog of war* section:

- **Fog on/off** toggle: hides or shows fog without losing what is revealed. Fog tools only work while fog is on.
- **Reveal brush / Hide brush:** paint fog away or back. The shared brush size slider defaults to 0.2–8 tiles and a circular preview follows the cursor. **Alt + mouse wheel** over the map changes size by 0.1 tiles per notch.
- **Reveal area / Hide area:** drag a rectangle (dashed preview).
- **Reveal room:** one click floods the room under the cursor, bounded by walls and doors/windows (regardless of whether they are open). **Shift+click** hides the room instead. A hover preview outlines the region before you click, so you see immediately if it is not enclosed. The highlight is green for reveal (amber if unenclosed) and turns red while Shift is held to hide, even without moving the cursor; releasing Shift restores the reveal color. The tool stays armed for several rooms in a row.
- **Reveal all / Hide all.**
- **Fog sharpness** slider: fog cells per tile (5–30, default 10). Applies to all projects; existing masks are resampled.

Rendering: the DM sees fog semi-transparent, so hidden content stays faintly readable. Players see fully opaque fog except revealed or lit regions. Fog covers effects, text boxes and the laser pointer's target area, but never erases map pixels.

## 7. Lighting

![Lighting section](images/lighting-section.png)

The *Lighting* section controls lights and ambience.

**Lights**

- **Add light** and **Remove light** are one-shot tools: arm the tool, then click the map (place / remove the clicked light). The tool returns to Select afterwards. `Esc` cancels.
- **Presets** (place with one click): Candle (2 tiles), Torch (8), Lantern (12), Campfire (16), Magic light (12). Ranges are in tiles and scale with the grid.
- Select one or more lights, then use **Alt + mouse wheel** over the map to change each radius independently by **1 tile per notch** (minimum 1 tile per light, no upper cap). Mixed selections change only lights. A temporary DM-only radius label follows the cursor. Each notch is one undo step for all changed lights, including fog reveals; neither camera moves. Ignored during dragging/drawing; Ctrl + wheel still zooms the player view.
- Drag lights with the Select tool. **Right-click** a light for its menu:
  - *Light on* (off lights cast nothing and reveal nothing),
  - **Fog reveal mode:** *Keep revealed* (the lit area stays revealed), *Only while lit* (default for DM-added lights), *Don't reveal* (default for imported lamps),
  - **Range** (1–12 tiles),
  - **Flicker:** Off / Candle / Torch / Strong torch / Slow pulse (imported lights default to Torch),
  - **Colour** preset,
  - **Blocked by walls**,
  - **Remove**.
- Light is blocked by walls and closed doors; open doors let light through.
- **Online players** see each map light as a small see-through dot where their fog is uncovered (the same warm colour for every light: filled when on, a dark dot with a warm rim when off) and click it to switch the light on or off; they cannot move lights. Lights carried by tokens or equipment have no dot. The switch is undoable for the DM. Players hide the dots with **L** or **Settings > Display > Show lights**.
- Overlapping lights (and glowing effects, see [Effects](#9-effects-aoe-shapes-and-textures)) brighten the area together and blend their colours by how much each contributes, instead of only the brightest light showing.
- **Light tint** slider: strength of the light colour over lit areas (0–30 %, saved per map).
- Online Play uses the DM view's light-tint strength and falloff. Overlapping lights blend colours without stacking extra tint; outdoor lights lose their tint and bright cores outside Night, while indoor lights remain active when indoor darkness is enabled. Player ambient darkness stays at its normal strength.
- **Bright core** slider: adds a small, additive hot spot right at each light's own position that brightens the map art underneath (not a flat overlay), similar to the bright centers baked into some hand-painted map lights (0–50 %, default 15 %, saved per map).

**Time of day**

- Four buttons: **Day, Dawn, Dusk, Night**. Day means no outdoor darkness. Enclosed rooms stay at **Night** darkness and tint, using this map's Night ambient-brightness setting, even during Day/Dawn/Dusk. The DM view shows darkness at reduced strength so the map stays readable.
- Rooms use the same wall/door/window boundaries as Reveal room, regardless of portal state. Indoor lights illuminate and flicker normally (subject to the flicker toggle and Performance mode); outdoor lights are visually off except at Night. Their saved on/off state and fog-reveal modes are unchanged.
- During Day/Dawn/Dusk, sunlight enters from **open exterior windows and doors**. Closed windows and doors block it. Each source fans only through its own opening, so closing one exterior door does not change sunlight through a nearby door. Sunlight stays bright through the inner 30% of its reach, then fades gently over a reach of eight tiles or eight opening widths (whichever is larger). Only openings connected to the outside create sunlight; open interior doors/windows can transmit it. Sunlight never reveals fog.
- A neighbouring room at least **one map tile away** from an exterior opening does not block its incoming sunlight. A closer wall can block it, and walls inside the receiving room still cast shadows. This clearance is independent of the opening's length, so long doors do not place their sunlight source inside distant buildings.
- In **Settings > Lights**, `lighting.indoorDarkness` switches daytime indoor darkness off (rooms then follow outdoor ambient lighting), and `lighting.daylightThroughOpenings` independently switches off sunlight calculations through openings, including indoor lightning transmission. Both default to on and apply live. Performance mode temporarily treats both as off; Night lighting and fog reveal are unchanged.
- In **Settings > Time of day**, adjust or reset each preset's darkness and tint. Existing saved values are kept when defaults change; reset an entry to use its new default. See the [time-of-day defaults](SETTINGS.md#time-of-day).
- **Ambient brightness** slider (−50 % to +100 %): adjusts the darkness of the current preset for this map only. Double-click resets; disabled at Day.
- The Dawn/Dusk/Night darkening and colour tint blend with the map using a multiply blend instead of a flat colour painted over everything, so the map's own texture and contrast stay visible underneath instead of washing toward one flat colour.

### Weather

![Weather section](images/weather-section.png)

The *Weather* section sets the ambient weather of the current map, shown to the DM and players above the map and below fog and text. The slider beside the weather type sets its intensity (for thunderstorms, the amount of rain). **Weather indoors** allows the selected weather inside enclosed rooms; it is saved per weather type and applies to all maps. **Lightning interval** sets the seconds between lightning strikes, independent of rain intensity. Double-click a slider to reset it.

## 8. Doors and windows

Imported doors and windows, and those drawn with the Map building tools, are interactive objects.

- **On import**, `.dd2vtt` files don't say which portals are doors. When the file marks some portals closed and others open (Dungeon Alchemist does this), closed ones become doors and open ones become windows. Windows here include see-through barriers such as fences and low walls. An open portal that is the only way into an enclosed room becomes an open door. When the file marks every portal the same way, the room layout decides instead: a portal between two rooms, the only portal of a room, or one with no room on either side is a door, and a portal from a room to the outside is a window. Imported windows start open; doors keep the state from the file. Use right-click > Door / Window to correct any portal.

- Each has a round **icon badge** in the DM view (open/closed glyph, green when open and red when closed by default for both doors and windows) above the fog. Door and window colours are configured separately.
- With the Select tool, **click the badge or the door line** to open or close it. Hovering highlights it.
- State affects line of sight and lighting immediately, is undoable and is saved with the map.
- Online players click a door's or window's badge to open or close it unless it is locked. **Settings > Display > Show doors / Show windows** hides those badges for that player.
- With Select, **right-click a badge or line** to change its type to **Door** or **Window**, or choose **Delete** to replace it with an ordinary wall. Type changes preserve position, length and open/closed state; both changes and deletion are undoable.

## 9. Effects (AOE shapes and textures)

![Effects section](images/effects-section.png)

Draw areas of effect that both DM and players see (below fog, above map and lighting).

**Tools**

- **Circle:** drag from the centre outward. **Box:** drag corner to corner. **Draw:** freehand stroke whose thickness is the brush size. **Pen:** thin freehand line in the selected colour. **Line:** straight line with the brush size as thickness.
- A live size label (in tiles, DM only) shows while dragging, e.g. radius `2.5` or `3 x 2`.

**Style**

- **Colour** and **opacity** (10–100 %) apply to new shapes and to the selected shape.
- **Texture** dropdown: Flat colour, Smoke, Fire, Water, Lava, Acid/slime, Ice/frost, Lightning, Arcane runes, Darkness/void, Mist/fog, Blood, Spider web, Holy light, Grease/oil, Sand/dust storm, Wind gusts, Radiation/aura, Poison/toxic gas, Swamp/mud/bog, Rubble/debris, Thorns/brambles, Force/shield, Necrotic/shadow rot, Entropy/portal. Textures are procedurally generated, animated and tinted with the effect colour; picking a texture loads its default colour and opacity, which you can change (orange water looks like lava, green like acid). Arcane uses a compact field of varied angular glyphs that stays legible in small shapes, not a large circular diagram.
- **Border** toggle outlines a textured shape.
- **Arcane movement:** the rune field wanders smoothly with irregular changes in direction and speed, rather than scrolling along a fixed path.
- **Layer** toggle: an effect is either above the tokens (smoke, gas, magic; not affected by light or darkness) or below them on the floor (water, lava, ice, blood, webs, rubble and similar; darkened and lit like the map). Picking a texture sets its default; it can be changed per effect. Effects without a saved layer use the texture default. Browser players see the same layering.
- **Light emission** (bulb) toggle: the effect glows and lights up dark maps (fire, lava, lightning, arcane, holy light, radiation, portal and force by default). It can be switched on or off for any effect afterwards, whatever the texture default.
- **Animations** toggle (per map): freezes all textures to a static frame to save performance.
- **Players see:** hides a shape from the player view (shown dashed and dimmed with a crossed-out eye for the DM). Right-click any shape with Select for a *Visible to players* menu item.
- **Brush size** slider for Draw, Line and the fog brush. **Alt + mouse wheel** over the map adjusts this same size by 0.1 tiles per notch within the configured limits, updating both sliders and the preview immediately. A small DM-only size label follows the cursor and disappears after 0.9 seconds. Neither camera moves, and no content or undo history changes. Adjustments are ignored during a stroke; Circle and Box remain drag-sized and Pen remains fixed-width.

**Editing**

- Select tool: click to select, drag to move, drag the **bottom-right handle** to resize/stretch. `Delete` or the Delete button removes a shape; **Clear all** removes every shape.
- Everything is undoable and rotates with the map.

## 10. Text boxes

![Text section](images/text-section.png)

- **Text** tool: click-drag to draw a box (a plain click creates an auto-sized one) and start typing. Click a box with the Text tool, or double-click it with Select, to edit. `Esc`, clicking outside or switching tools finishes editing.
- Text wraps to the box width, is centred and clipped at the edge. **Auto-size** boxes grow and shrink with the text (maximum width 12 cells); manually resizing turns auto-size off. The *Auto-size* toggle switches it per box.
- **Font size** and **text colour** apply to newly typed text or to the selected text (or all text when a box is selected but not edited).
- The insertion caret matches the active text colour, so it stays visible on dark text boxes and room labels.
- **Background** and **border** colours (transparent by default, opacity supported, "no fill" / "no border" buttons). Corners are rounded.
- Select tool: click to select, drag to move, use the 8 handles to resize, `Delete` removes.
- **Text layer** toggle shows/hides all text in DM and player views. Text boxes are drawn below fog.
- Last-used settings are remembered per map (with a global fallback).
- `Ctrl+C` / `Ctrl+V` copy and paste a box, including into another map.
- **Room labels** created from Map building use the same text editing, styling, movement, resize, deletion and copy/paste controls. They are always DM-only: there is no crossed-out eye badge or *Visible to players* option, and the Text section's *Players see* control cannot publish them.
- New room labels use their own subtle default style: 30px light text on a translucent dark background, without a border. Configure font size and colours in **Settings** by searching for **room label**; current Text options do not affect new labels. Each label can still be styled individually with the Text controls.
- A new label stays **centred on its room** as you type, delete text or change its size, including during in-place editing. Dragging or nudging it manually (also in a group) disables automatic centring for that label. Undoing the move restores it. Centring persists when saved and rotated; pasted labels are manually placed and no longer anchored to the source room.

## 11. Map building

![Map building section](images/map-building-section.png)

- **Add image** (or drag & drop): adds an image layer, which starts unlocked so you can position it.
- **Move and resize** layers with drag handles. **Snap layers** snaps in half-tile steps. `Delete`/`Backspace` removes the selected layer. Per-layer rotation is not supported; use whole-map rotation.
- **Lock image layer** toggle: while locked, layers cannot be selected, moved, resized or deleted. It is locked by default for imported dd2vtt maps and unlocked for new custom maps, and is saved per map. A banner on the canvas warns while layers are unlocked and offers a **Lock** button.
- **Wall tools:** *Wall* draws connected segments by clicking: the first click places a point, and each following click adds a wall from the previous point. A DM-only preview follows the cursor. Points snap to half tiles; hold `Shift` for free placement of a point. Each segment is an individual saved wall and undo step; repeated points are ignored. `Esc` or right-click ends the chain and returns to Select without removing completed walls. Changing tools, arming Ping, undo/redo or switching maps/levels clears the pending point; right-drag panning and zooming preserve it. *Erase wall* removes walls, doors and windows, including imported ones. Erasing a door or window replaces it with an ordinary wall of the same length, so the room stays closed; erase that wall too if you want an opening. Hover highlights the exact segment or portal the next click will delete. Creation and deletion update lighting and room boundaries.
- **Draw door / Draw window:** hover over an existing wall to see a yellow preview of a door/window exactly one tile long at the cursor (edges snap to half tiles; on a wall shorter than one tile it matches the wall's length); click to place it there. The wall underneath is split so no wall runs through the new door/window, all as one undo step. You can still drag from one endpoint to the other for a door/window of any length, with the same half-tile snap (`Shift` for free placement, which also turns off the wall suggestion). The result behaves like an imported door or window, including opening/closing, lighting and room boundaries. Creation is undoable and saved with the map.
- **Room label:** hover to see a **blue room highlight**, then click to place an auto-sized name box and start typing. Preview and placement use the same wall, door and window boundaries as Reveal room, regardless of their open state, to find an interior position. Outside areas (those touching the map's outer bounds) place the label at your clicked cursor position, not the region's centre, so you can name several small parts of one large outside area. The label stays centred on that clicked point while typing. This works with fog disabled; Shift does not change the blue preview, and neither preview nor placement changes the reveal mask. Labels stay DM-only, persist with the map and can be edited or moved like [text boxes](#10-text-boxes).
- **Wall layer** toggle: shows or hides walls in red together with door/window lines and badges (DM only, session-only). Choosing a wall, door or window drawing tool shows it again.
- These tools can be hidden individually in **Settings > DM controls tabs > Map building** and armed through the local API (`building.drawWall`, `building.drawDoor`, `building.drawWindow`, `building.roomLabel`).
- **Multi-selection (Select tool):** drag a rectangle on empty space to select lights, text boxes, effects and unlocked image layers (the rectangle turns green while it would select something). `Ctrl+click` adds or removes items. Drag any member to move the group, `Delete` removes it, all as one undo step. Doors and windows are not part of groups.

## 12. Ping and laser pointer

- **Ping** (`P`, crosshair button in the Tools row): click the map to flash an animated marker that fades out, in both DM and player views.
- **Laser pointer:** hold the **middle mouse button** to show a red dot with a short fading trail at the cursor. It works with every tool without changing it, is drawn above fog, and is shown to players only when they are viewing the current map (not while frozen or showing a handout).

## 13. Handouts

![Handout window](images/handout-window.png)

Show images such as NPC portraits or letters to your players.

1. Click **Handout** in the *Player view* section. A separate DM-side window opens (one instance).
2. Press **Ctrl+V** in that window or click **Paste**. Accepted: image data (browser "Copy image", Snipping Tool) and copied image files (png/jpg/webp/gif/bmp). Every paste **adds** an image.
3. All images appear together in an **auto-fitted grid** that maximises the covered area while keeping aspect ratios.
4. **Rotate left/right** in 90° steps so the handout faces the intended player around the table. Rotation applies to the whole arrangement.
5. Click an image to select it, then press `Delete` or use the right-click **Delete** or **Delete selected**. **Clear all** removes everything. The selection highlight is never shown to players.
6. Switch on **Show to players**. The player screen then shows only the handout on black. Switch it off and the player view returns to the live or frozen map. It is disabled without images or an open player window.

Enable **Mirror for opposite side** using the opposing vertical arrows icon toggle beside the rotation buttons to show two copies facing opposite sides of the table, with one rotated 180 degrees (text is not reflected). The layout is recalculated to fit each half, rather than shrinking the full-screen arrangement. At 0/180 degrees the copies occupy the top and bottom halves; rotate to 90/270 degrees for left and right halves. Both copies show the same images, including when showing only a selection. The DM preview stays unrotated and selectable. Mirroring is off by default and is not saved.

Closing the handout window stops showing it but keeps the images for reopening during the same application session. Reopening leaves **Show to players** off and clears the selection; use **Delete** or **Remove all images** to remove retained images. The current handout is session-only and is not kept after exiting the application.

**Recent handouts:** the **Recent** list on the right of the handout window keeps every image you paste (whether you showed it or deleted it), newest first, and survives restarts. **Double-click** a recent image (or right-click → **Add to handout**) to add it to the current handout; it moves to the top of the list instead of being added again. Pasting an identical image also just moves it to the top. Right-click → **Remove from recent handouts** deletes it from the list, so you can keep a permanent set of recurring handouts and drop one-off images. Images are stored as PNGs in the `dmmap-handouts` folder next to `dmmt-settings.ini`; the oldest are removed beyond `handout.recentMax` (default 100, `0` turns the list off; see [settings](SETTINGS.md)).

## 14. Saving, auto-save and undo/redo

- `Ctrl+S` or the **Save** button saves the project as `.dmmap`. It stores image layers, walls, doors/windows states, fog mask, lights, time of day and ambient brightness, effects, text boxes and cameras.
- **Auto-save** is on by default for maps that already exist on disk: every 2 minutes (1, 2, 5 or 10 selectable) when there are changes, plus when the window loses focus or on close. It runs in the background and is postponed during a drag. The status bar shows "Auto-saved HH:mm". New, never-saved maps are not auto-saved.
- **Undo `Ctrl+Z` / Redo `Ctrl+Y`** covers layer moves, rotation, lights (add, remove, move, settings), doors and windows, fog edits, effects, text boxes, walls, time of day and ambient brightness. Undo history is per session. Both views update immediately.
- The status bar names the undone/redone action. A fading cyan outline marks affected content in the current DM viewport for about one second: resulting bounds after moving/resizing, restored objects, former locations of removed objects, or the changed door/window. Fog feedback follows the affected region's outline. Global changes without a local target show only the status message. Feedback never moves the camera or changes selection; the next undo/redo replaces it, and map/level changes clear it. It is not saved or shown in thumbnails or live/frozen player output.
- Saved projects stay loadable even when the original import files are gone.

## 15. Performance

![Performance section](images/performance-section.png)

- The map redraws only what changed, and the frame rate drops automatically when nothing moves (see the `render.*` settings). Ordinary mouse hovering does not raise the frame rate; dragging, painting, panning, the laser and moving tool previews use Target FPS.
- Moving weather, pointers and tool previews do not force the rest of the map (lighting, fog, effects, text) to redraw, in the DM view or the player window. None of this lowers resolution or changes your settings.
- Click the **chart diagnostics** button in the status bar to view actual/limit FPS, average and worst frame time, heap usage and the slowest render parts (hover for the detailed breakdown). Timings measure the application thread's elapsed time, not JavaFX render-thread or GPU time. An actual FPS close to the displayed limit can be intentional throttling rather than a hardware bottleneck.
- **Performance mode** toggle (bottom-left): a temporary override for weaker machines. It lowers light-map resolution, caps each light map at 5,000 pixels (`performance.lightMapMaxPixels`, or the normal budget if lower), disables daytime indoor darkness and daylight through openings, slows texture animation, disables flicker, uses coarser tiles and merges fog cells, without touching your data or other settings. Switching it off restores your configured values. How much it reduces is configurable with the `performance.*` settings (see [settings](SETTINGS.md#performance-mode)).
- The **Animations** toggle in the Effects section disables texture animation per map.

## 16. Settings and external controls

See the [settings reference](SETTINGS.md), [local control API](API.md), and [Stream Deck plugin guide](../streamdeck-plugin/README.md).

## 17. Keyboard and mouse reference

| Input | Action |
|-------|--------|
| `Esc` | Cancel the active tool / return to Select / clear selection |
| Right-click (no drag) | Same as `Esc` while a tool is active; opens context menus in Select |
| Right-drag | Pan |
| Mouse wheel | Zoom around the cursor |
| `Ctrl` + mouse wheel | Zoom the player view (also takes precedence when `Alt` is held) |
| `Alt` + mouse wheel (map canvas only) | Adjust each selected light's radius by 1 tile, or fog brush / Draw / Line size by 0.1 tiles; ignored during the respective drag/stroke. Other tools do nothing, without zooming |
| Middle mouse (hold) | Laser pointer |
| `L` | Turn the laser tool on / off |
| `P` | Ping tool |
| `Ctrl+S` | Save |
| `Page Up` / `Page Down` | One level up / down (multilevel maps) |
| `Ctrl+Z` / `Ctrl+Y` | Undo / Redo |
| `M` | Open / close the audio overlay |
| `G` | Open / close the party list (while it is shown) |
| `D` | Apply damage to adversaries on the map, the selected ones preselected (while hosting with adversaries on the map) |
| `Ctrl+C` / `Ctrl+V` | Copy / paste the selected tokens, lights, effects and text boxes (in the handout window: paste image) |
| `Delete` / `Backspace` | Delete selected layer, light, text box or effect |
| `Ctrl+click` | Add or remove an item from the selection |
| Arrow keys (focused map canvas only) | Nudge selected movable objects by 0.1 grid tile in the displayed direction, ignoring mouse snapping |
| `Shift` + arrow keys (focused map canvas only) | Nudge by 1 grid tile |
| `Shift+click` (Reveal room) | Hide the room |
| `Shift` (wall tool) | Free wall placement without snap |
| `Enter` / `F2` / `Delete` (map browser) | Open / rename / delete |

Arrow-key nudges move lights, effects, text boxes and unlocked image layers together without changing selection or the active tool. Holding arrows repeats; a continuous gesture is one undo step (including persistent fog reveals), ending when all arrows are released, focus leaves the canvas or selection changes. Locked images, walls and doors/windows do not move. Nudging is disabled during mouse drags, drawing and geometry editing; arrows in text editors, controls, the map library and dialogs retain their normal behaviour. Both views update immediately, except that a frozen player view remains frozen.

---

## 18. Ambient audio

The tool plays background music and layered sound effects at the table without leaving the map. Audio is not part
of the DM controls sidebar: a small transport group sits at the **bottom right of the status bar** (previous,
play/pause, next, an **Audio** button and a **Library** button). **Audio** or the `M` key opens the audio overlay on
top of the map; **Library** opens the audio library window directly. Audio is optional: with `audio.enabled` off,
the status-bar group, the overlay and everything audio-related stay unloaded.

The **current music track name** appears to the left of the transport buttons. Long names scroll, pausing briefly
at each end; hover to see the full name. The name stays visible while paused and clears when music is stopped.

Audio playback is independent of maps: switching maps never changes the running music or sound effects.

### The library

Open the library window with the status-bar **Library** button or the library button in the overlay.

- **Import** `.mp3` and `.wav` files, one by one or a whole folder. Every import is copied into the library folder
  (`audio.folder`, `dmmap-audio` next to the settings file by default), so moving or deleting the original breaks
  nothing. Tracks can be renamed, deleted and moved freely.
- **Folders become categories.** A folder import walks all subfolders, and each music file lands in a category named
  after its direct parent folder: `Music/Combat`, `Music/Tavern` and `Music/Travel` become three categories, and
  `Music/Fantasy/Boss/track.mp3` goes to `Boss`. Existing categories match regardless of case; new ones use the
  folder's spelling. Files directly in the picked folder get the category selected in the window, and imports into
  the sound effects view ignore folder names.
- **Checked by content.** A file named `.mp3` that does not contain MP3 audio (a damaged download, or a file from
  another audio tool's encrypted library folder) is rejected with an explanation. Always import the original audio
  files.
- **Preparation.** After copying, each track is analyzed in the background. You can rename, categorise and style it
  meanwhile, but it cannot play, join a playlist, open a preview or be cut or loudness-edited until preparation
  succeeds. The import panel shows ready, active, waiting, failed and cancelled counts and a progress row for each
  active file (the percentage covers its current step). The **Preparation** column shows each track's progress or
  status and hides when every track in view is ready. **Cancel unfinished imports** stops outstanding work without
  removing ready tracks; **Retry failed / cancelled** retries both. A track's context menu offers **Prepare next** and
  **Retry preparation**. Closing the window leaves the queue running; quitting the app stops it, and unfinished
  preparations resume on the next launch. Failed tracks stay visible and retryable.

**Music categories and sound effects.** Audio is either **music**, sorted into categories such as *Adventure*,
*Combat* or *Tavern*, or a **sound effect** such as wind, rain or birds. The **Music categories** list fills the left
of the window, with the single **Sound effects** entry below it. Create, rename and delete categories, and **drag
tracks between categories, onto the Sound effects entry or off it** to turn them into sound effects or back into
music; a right-click switches a single track too. Deleting a category moves its files to *Uncategorised*. Categories
and sound effects each get a colour and an icon (**Choose colour...**, **Choose icon...** in the right-click menu).
The icon picker searches the complete Material Design icon set plus illustrated mountain and cave icons, and its
suggestions favour wilderness and nature.

**Looping or play once.** Sound effects loop by default; a small repeat icon marks them. Right-click one or more
effects and uncheck **Looping** to make them momentary trigger buttons: every click or API call starts a fresh play
(plays can overlap), they never stay selected, and they start and stop without fades (the effect fade setting only
applies to loops). They share the effects pause/stop, volumes, mute and simultaneous-play limit. The choice is saved
per effect, not per map. Changing it while an effect plays keeps its position: turning looping off lets the current
play finish once, and turning it on applies to future triggers.

**Hiding entries from the overlay.** Right-click a category or sound effect and choose **Hide in overlay** to keep it
out of the overlay without deleting it, for example a *Christmas* category you need once a year. Hidden entries are
greyed out in the library, still play and keep their API endpoint; **Show in overlay** brings them back.
*Uncategorised* is hidden by default, and a category without music stays out of the overlay until it has a track.

### Consistent loudness

Every import and every new clip is matched toward **-23 LUFS** (perceived loudness) with one fixed gain, so
dynamics stay intact without volume pumping. Automatic boost is limited to **+24 dB** and a **-1 dBFS** sample-peak
ceiling, so a very dynamic recording may stay quieter than the target; silence is not amplified. This matches each
file; it does not limit the combined mix of many effects. A track without a loudness analysis keeps its level until
you choose **Analyze file** or apply a manual override.

To set a track's level yourself, select it and use the **Loudness** toolbar button or right-click **Loudness...**. The
dialog shows the measured loudness, the automatic recommendation and the saved gain. **Apply override** saves your
gain (-60 to +24 dB) in place of the automatic one; **Use automatic** restores the recommendation. Above the
peak-safe headroom, a **peak limiter** keeps peaks below -1 dBFS instead of clipping, which can reduce dynamics on
strong boosts; returning to automatic restores the unlimited version. The **Gain** column shows whether a level is
automatic or manual, and **Preview** opens the waveform player. The master, music and effects sliders still control
the overall mix.

A boost may need a prepared playback copy. It is made in the background with a progress indicator, and playing
music, effects and previews switch to it at their current position. Originals stay unchanged and are used for
lossless cutting. Prepared copies are PCM WAV files that use extra disk space (also for MP3 imports):
`*.playback.wav` and `*.peak-safe.wav` in `files/playback/`, `*.limited.wav` in `files/limited/` under the audio
folder, while originals and cut clips sit directly in `files/`. Deleting an entry removes its original and prepared
copies. Per-file gains are saved in `library.json`, not in settings or maps.

### Cutting long recordings

Select a long file and choose **Cut clips** to open the waveform window.

- **Listening.** Click anywhere to play from there; `Space` plays and pauses, the mouse wheel pans and `Ctrl` + wheel
  zooms. Playback starts at the playhead. With **Loop** on (the default), the selection repeats, or the visible part
  of the waveform when nothing is selected, also across the end of the file; with Loop off, playback stops at the
  selection or file end. Loops use the effects crossfade (`audio.effectLoopCrossfadeSeconds`) so you can audition a
  smooth ambience seam; the clips written are unchanged.
- **Manual clips.** Drag across the waveform to select a song, fine-tune start and end in the time fields, and
  **Create clip** writes exactly that range to the library as a new file, named as entered.
- **Detect** proposes songs without tuning. It looks for quiet gaps measured against the recording's own loudness,
  so quiet and loud mixes both split, and it also catches songs joined by very short fades. In recordings without
  silence it finds **changes of character** between stretches, and a recording that loops one piece is proposed only
  once, from the start of the loop. The status line reports the threshold used. Adjust it with the `audio.cut.*`
  settings: `audio.cut.autoThreshold = false` uses the fixed `audio.cut.silenceDb`, `audio.cut.changeSensitivity`
  and `audio.cut.changeWindowSeconds` tune change detection, and `audio.cut.detectChanges = false` and
  `audio.cut.detectLoops = false` turn those parts off.
- **Detected tracks.** Ctrl-click and Shift-click select several; selected tracks are highlighted in the waveform.
  **Merge selected** joins them into one track from the earliest start to the latest end. **Delete selected** (or
  `Delete`/`Backspace` in the list) removes proposals without touching the audio. **Create selected** exports the
  selection, **Create all** every remaining proposal.
- **Adjusting borders.** Select one track and drag either bright border of its range in the waveform (the cursor
  becomes a resize arrow); only that border moves. Hold `Shift` while pressing to start a new selection instead.
  `audio.cut.edgeGrabPixels` sets the grab area. The **From/to** fields (with milliseconds) and **Update bounds** do
  the same by typing.
- **Names.** **Clip name** is the base for batch exports: `Forest` produces `Forest 01`, `Forest 02` and so on. If the
  library already has numbered tracks with that base, numbering continues after the highest one (after `Combat 12`
  comes `Combat 13`). A blank base uses the source name.

Cutting is lossless (MP3 frame by frame, WAV sample by sample) and runs in the background; the progress bar reports
"Creating clip 3 of 17" and finishes with the number of clips added.

### Playing

Press `M` or the **Audio** button to open the overlay; close it the same way, with `Escape`, or by clicking the dimmed
background. Music categories form a ring on the left and sound effects on the right. Each entry is a round button with
its icon in its own colour (the name is in the tooltip), and active buttons glow. Hidden and empty categories are left
out; crowded libraries grow onto further circles.

- **Music.** Click a category to play it and again to stop. Its tracks play shuffled by default (`audio.shuffle`) and
  crossfade into each other (`audio.musicCrossfadeSeconds`, default 4 seconds, 0 = hard cut). To start at a particular
  song, right-click it in the library and choose **Play**. The centre of the left ring holds previous, play/pause,
  next and stop, plus the running category, the current track and its time.
- **Loop current song** (beside the music transport) repeats the current song, crossfading into its own beginning,
  instead of advancing. Previous/next and choosing another category or song still work, and the new song then loops.
  It is off at every start and not saved.
- **Sound effects.** Switch on any number, up to `audio.maxEffects` (default 32). Looping effects fade in and out
  (`audio.effectFadeSeconds`) and overlap their repetitions with a crossfade (`audio.effectLoopCrossfadeSeconds`,
  default 0.5 seconds, at most half the clip, 0 = none) that hides restart gaps in rain and wind. Blends update
  `audio.effectLoopUpdateFps` times per second (default 30). The pause and stop buttons in the centre of the right
  ring control all effects and list what is running.
- **Volumes.** Below the rings sit the master, music and effect volumes and the speaker button, which fades everything
  out and back in.

The status-bar play/pause pauses and resumes the music and every running effect together. Like the music play/pause
in the overlay, it only resumes what is selected: it never reselects a stopped category or effect, and with nothing
selected it does nothing.

Playback is also reachable from the [local control API](API.md#audio-controls), with **one endpoint per category,
music file and sound effect** addressed by library id (`/api/controls/audio/category/<id>`,
`/api/controls/audio/track/<id>`, `/api/controls/audio/effect/<id>`), so renaming never breaks a configured button.
`audio.musicLoop` toggles Loop current song. `GET /api/controls` lists every endpoint with its current name.

---

## 19. Editing Daggerheart catalog entries

The hosting DM can change any entry of the Daggerheart catalogs (a domain card, a weapon, a class, an ancestry...) without
touching JSON: its name and card text, its numbers, and what it does in the game. The format behind it is described in
[Daggerheart data](DAGGERHEART_DATA.md#how-the-entry-editor-maps-onto-the-format).

**Opening the editor.** In the DM compendium press **Edit entries**; **Back to the compendium** returns. On the left pick a
category, find an entry with the search box (or press **+ New entry** and give it a name), and click it. If you leave an entry
that has unsaved changes, the editor asks first. An entry you are editing and have not saved shows "unsaved" in the list.

**Basics.** The entry's name, its card text (**B**, **I** and **List** format it) and the fields of its category (level and
domain for a domain card; damage, trait and range for a weapon; thresholds for armor; and so on). Under **More** are the
picture and the id. The id is created from the name and stays the same when you rename the entry, so characters that hold
the entry keep it. A live preview shows the card as players see it.

**Features and spells.** A class, subclass, ancestry, community or transformation lists its features, and a grimoire its
spells: add, rename, move (up and down) and remove them here. Renaming or moving a feature is safe: characters keep it. Removing
one asks first and names it. Characters who have a saved feature you remove lose it the next time their sheet loads, together
with its uses and anything else saved for it, and their player gets a note in chat. (A character only fails to open when the
whole entry it comes from is gone.)

**Linked item and weapon.** An item can come with a weapon (a Torch is both a piece of gear and something to swing):
pick it in the item's **Linked weapon** list, or the item in the weapon's **Linked item** list. Each one a character owns then
also gives them the weapon to equip. The two entries must point at each other, so when you save, the editor also updates the
other side: the newly linked entry points back, the one linked before lets go, and an item that had that weapon loses it (a
weapon goes with one item only). The status line lists each change. If one of those updates fails, your entry is still saved;
press **Try again**. A link that points at a missing entry, or at one that does not point back, shows a warning in the checks
with **Clear the link** or **Link it back**. **Save as new** on a linked entry leaves the link with the original; pick one
for the copy if it needs one. Consumables cannot be linked.

**Automation.** An entry does things through *behaviours*, and each one reads like a sentence:

- **WHEN** it happens: a button the player presses, a bonus that is always on, an option in a roll window or a button after a
  roll, something that happens (a rest, taking damage), something that becomes true, or something another character claims.
  It reads as a sentence with dropdowns in it, such as "Before [you make] [an attack roll] [with this weapon], it is [a choice
  the player may take] (ticked at first)"; rare settings wait under **More settings**.
- **ONLY IF** a condition holds (optional). **+ Add a condition** adds rows such as "the roll is with Hope" or "your tier is at
  least 2"; **All of these** / **Any of these** says how rows combine. Anything the rows cannot say can be written as a formula
  (**Write a formula...**).
- **DO** the steps, from top to bottom. **+ Add a step** opens the step picker: the most used steps first, a search box, and
  the rare class mechanics in their own group. A step that does not fit this kind of behaviour is greyed out with the reason.
  Open a step with **Edit** to change its settings; **Remove step** deletes it.

Each behaviour can be moved up or down, duplicated or deleted, and **+ Add a behaviour** offers the kinds above with an
example each. **In plain words** at the bottom of a behaviour is written automatically from its steps, so you can check that
it says what the card says. It ends with a **Chat report:** line saying whether the behaviour posts a card to the chat, under
which title and with what on it. An entry with features or spells (a class, for example) has a **Behaviours of** picker for the
entry itself and for each feature or spell.

**Chat report.** Below **DO**, every behaviour that can post a card to the chat has a **CHAT REPORT** section:

- **Post a chat report when it is used?** offers **Yes, listing what it did**, **Yes, only what it spends and its "Tell the
  table" lines** (nothing is posted when there is nothing to say), or **No chat report**. Buttons after a roll, claims and
  things that happen at a rest always post one; the section says so.
- **Report title** is the card's heading. Switching a report back on fills in the usual title when there is none.
- **Report lines** replace the automatic list of what it did; leave them empty to keep that list, or write `{effects}` on a line
  to put it back among your own lines. The cost line always comes first.
- **Follow-up action** and **Claims on the report** add another action or claims for other characters to the report.
- When the behaviour asks for a roll, the section notes that the roll gets its own roll card and also shows on the report. Pick
  **No chat report** when you only want the roll card. Use **Test it** to see the cards.

**Numbers.** Wherever a step needs a number you choose **A fixed number**, **Based on...** (a trait, Proficiency, your level
or tier, an earlier step's result, marked Hit Points and similar, with an optional "times" and "plus"), or **Expert formula**
(some fields also offer **Depends on...**, one number or another by a condition, when the entry already uses one). Dice have
their own picker (how many, which size, plus a bonus). A formula the editor cannot show as plain choices is marked
**Custom** and kept exactly as it is, so editing the rest of the entry never changes it; change it in the expert view.

**What players see.** Every behaviour has its own texts: the button on the sheet and in the chat, the title of the roll, the
title of the chat report, and similar. Every one that applies must be filled in; the game does not make up a text for you.
A new behaviour has them filled in from the entry's name, and a text that is missing is marked "required". Words in
`{curly braces}` are filled in by the game (`{source}` is the entry's name, `{amount}` a number, and so on; the hint under
the field names the ones that work there). Write `{{` or `}}` for a brace you want to show. When you rename a behaviour the
editor offers to change the texts that still contain its old name. A behaviour that offers a button on a chat card (after a
roll, a follow-up, a claim, a reaction to an ally's damage, a rest reroll) also has **Chat button style**: **Automatic** (the
usual style, named in brackets), **Primary**, **Secondary** or **Tertiary**. A picked style always wins; on a roll card the button
also moves to that style's group (primary with the result, secondary with the features, tertiary with the other buttons).

**Button menus.** An entry with several sheet buttons that are variants of one thing can show them as one button that opens a
menu. Under the entry's **Display**, add a **Button menu** with an internal name, a **Label** (the button's text) and a
**Style**; then, under each behaviour's **Display**, pick that menu in **In button menu**. Each behaviour keeps its own button
text, which becomes its line in the menu; one that cannot be used now stays in the menu, greyed out, with the reason. A
behaviour that is not in a menu can pick its **Sheet button style** (primary, secondary or tertiary) there too.

**Checks.** The panel on the right runs the game's own checks on every change. Errors (red) block **Save** and **Save as
new...**; each says in words where the problem is, with **Show me** or **Go to the step** and, when possible, **Fix it**.
Warnings (amber) do not block.

**Test it.** Tries the entry on a pretend character before you save, always with what you see in the editor (unsaved
changes included). Nothing is saved, sent to the chat or shown to players. Pick one of the ready-made sample characters (one
per tier) and, if you like, its class, level, Hope, marked Stress, Hit Points and Armor Slots, the GM's Fear and its weapon;
the entry is put where it belongs (a card in the loadout, a weapon equipped, an item in the inventory, or the class, ancestry
or community the character is built with). The middle shows what the player sees: the entry's buttons, uses and resources
(a button that cannot be used says why), the numbers it changes on the sheet (before → after), and a roll of your choice
(an attack, weapon damage, a Spellcast roll...) with the entry's options to tick and, after rolling, its buttons on the roll
in chat. Pressing a button or **Roll to chat** runs the game's own automation and shows the chat card it would post. **Roll
as** fixes the dice ("4 6") so a result can be repeated; questions to the player get the first answer, or ask you each time.
What a try spends stays spent until you press **Start over** or change the character. **Step by step** explains what
happened: the condition, the questions, the dice, each change with its numbers, or where and why it stopped (with **Go to the
step**). What only happens during play (things that run when you rest or take damage, claims from the chat, changes the host
makes to a roll in chat) is listed with a note instead of being tried. While the checks show an error, the tab only offers
**Go to the problem**.

**Expert view.** The **Expert view** switch shows the formulas, internal names and technical messages, and adds a **JSON** tab
with the entry exactly as it is stored. Edit it and press **Apply**; the editor refuses JSON that is not valid, changes the id,
or that the game would not accept. Typed JSON counts as unsaved until you apply or reset it.

**Save and Save as new.**

- **Save** changes the entry itself, in the catalog it lives in. Its id stays, so characters and copies that point to it keep
  working. The previous version of the entry file is kept as a backup before it is replaced (see below). If someone else
  changed the same entry since you opened it (another window, or a direct edit of the file) nothing is saved; the editor says
  so and offers **Reload the entry** (your changes are lost) or **Keep editing**, where you can still use Save as new.
- **Save as new...** asks for a new name and makes a separate entry from what you see, leaving the original as it was. The name
  is required and must not be used by another entry of the category (capitals and spaces around it do not count). The id is
  made from the name (`Torch: Deluxe` becomes `torch-deluxe`).
- **Discard changes** goes back to the saved entry.

**Where the files are.** Each entry is one file, `<category>/<id>.json`, in the Daggerheart data folder: `dmmap-daggerheart`
beside the settings file, or the folder set in `online.daggerheartDirectory` ([settings](SETTINGS.md#onlinedaggerheartdirectory)).
Backups of replaced entries are in `.entry-backups/<category>/<file name>/` in the same folder, one file per Save named by its
UTC time, the newest 20 per entry. To undo a Save, copy a backup over the entry's file. Saving rewrites the file in the
host's own layout (one value per line), so a hand-formatted entry looks different afterwards with the same content. Players
see a saved change as described in [Online Play](ONLINE_PLAY.md#editing-entries-while-hosting).
