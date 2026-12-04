# Daggerheart data format

`dmmap-daggerheart/` is the maintained Daggerheart catalog and source of truth: one folder per category with one JSON
file per entry (see [Catalog layout](#catalog-layout)). Edit these files directly when correcting data or adding entries, or
let the hosting DM save entries from the compendium ([Saving entries in the app](#saving-entries-in-the-app)); there is no
converter or source-export dependency. The folder is configured
with `online.daggerheartDirectory`. The host serves it at `GET /api/compendium` and
`GET /api/compendium/{category}`.

Windows batch and CI app images ship all nine catalog folders as `app\dmmap-daggerheart-shipped`, beside the packaged JAR
and default settings file. The app reads and writes its own copy, `app\dmmap-daggerheart`, which it creates from the shipped
folder on first start and updates from it after an app update without replacing entries the DM changed (see
[Shipped catalogs and app updates](#shipped-catalogs-and-app-updates)). These are editable files, not JAR resources; keep
`app\dmmap-daggerheart` (with your campaigns and settings) when moving the application. Standalone JAR distributions still
need the catalog folder beside their settings file, or an explicit `online.daggerheartDirectory` path.

The host serves each category as one envelope, `{ "format": "dmmap-daggerheart", "version": 2, "category", "label", "entries": [] }`,
assembled from its folder.

### Catalog layout

```
dmmap-daggerheart/
  weapons/
    _category.json        envelope fields and the entry order
    torch.json            one entry, exactly as it appears in "entries"
    broadsword.json
    ...
  classes/
    ...
```

- **`<category>/_category.json`** (optional) holds every envelope field except `entries` (`format`, `version`, `category`,
  `label`, and anything else the envelope holds) plus `order`: the entry file names without `.json`, in the order the
  compendium lists them. Without it, a folder named after one of the nine categories gets `format`, `version` 2, the category
  and its usual label, and its entries in file-name order. Any other folder is a category only if it has `_category.json`.
- **`<category>/<file>.json`** holds one entry object. The host serves the category as the `_category.json` fields followed by
  `entries`: the listed files in `order` (a name listed twice counts once, a name with no file is ignored), then every file not
  listed, by name (case-insensitively, then exactly), so a new or copied file appears at the end. Only `*.json` files count;
  `_category.json`, names starting with `.`, backups (`*.bak`) and temporary files (`*.tmp`) are not entries.
- **File names** come from the entry `id` when the file is created (the split, the tooling; Save as new and Customize copy
  derive the id from the name first, see [Saving entries in the app](#saving-entries-in-the-app)): every character
  other than `A-Z a-z 0-9 _ -` becomes `_`, an empty result is `entry`, at most 100 characters; a Windows device name (`CON`,
  `PRN`, `AUX`, `NUL`, `COM0`-`COM9`, `LPT0`-`LPT9`, any case) or `_category` gets a trailing `_`; a name already taken in
  the folder ignoring case gets `-2`, `-3`, ... (`Torch` next to `torch.json` becomes `Torch-2.json`). Valid entry ids
  (letters, digits, `_`, `-`) therefore name their file directly. The file name is only where the entry lives: the host reads
  the `id` inside the file, so renaming a file, or changing an `id` without renaming it, is fine (update `order` to keep its
  place). The rules are pinned by `src/test/resources/daggerheart/catalog-entry-file-names.json` for both the host and the tools.

**Find, copy and edit one entry.** Open `dmmap-daggerheart/<category>/<id>.json`. To add an entry, copy a similar entry's file
to `<new id>.json` in the same folder, change its `id` and `name` (both must stay unique in the category), and add the new
file name to `order` in `_category.json` where it should be listed (or leave it out: it is then listed at the end). To remove
an entry, delete its file (its name in `order` is then ignored). While hosting, the DM compendium picks up the change within a
few seconds, as it did for the single files.

**How the host reads it.** Each category is read once (on first use after start) and kept in memory. Every later request only
lists the folder (names, sizes and modification times) and rereads the files whose size or time changed; a file changed less
than three seconds before it was read is compared byte for byte on the next requests until it settles, so even an edit that
keeps the size and time is picked up. The host's own writes drop the category from memory. A malformed entry file makes the
category unreadable, as a malformed single file did, with an error naming `<category>/<file>.json` and the line and column.

**Old single files.** A catalog folder written before this layout has `<category>.json` files. The first time the host reads
one, it converts it to `<category>/` (each entry keeps its text, moved to column 0; the folder is written under a hidden
temporary name, read back and compared with the file, then renamed into place) and renames the old file to
`<category>.json.single-file.bak` (kept; delete it once you are happy). A file that cannot be laid out (not valid JSON, no
`entries` list, an entry without a text `id`, or two entries with the same `id`) is not converted: it is served as a single
file as before, the host logs why, and Customize copy refuses to write to it until it is fixed. **If both a folder and a single
file exist, the folder wins:** the single file is never read and the host logs once that it is ignored (move it aside). To
convert a folder without starting the app, run `npm run catalogs:split -- "<catalog folder>"` in `web` (same conversion and
backup; `--no-backup` for a folder under version control). The maintained catalogs were converted with
`npm run catalogs:split -- --no-backup`.

Automation is stored in the automation v2 format (`rules` with triggers, conditions and steps; see [automation](#automation-rules)
below). The [automation v2 contract](AUTOMATION_V2.md) explains the design and the
[schema reference](AUTOMATION_V2_SCHEMA.md) defines the JSON Schema, validator, runtime and the version-1 converter.
Catalogs written for earlier versions (`"version": 1`, with `actions`, `rollOptions`, `modifiers`, `uses`... instead of `rules`)
are converted when they load; automation that cannot be converted exactly runs nowhere and reports a visible diagnostic
(see [old catalogs and saved data](#old-version-1-catalogs-and-saved-data)).

| File | Notable entry fields |
|---|---|
| armor | `tier`, `armor {score, major, severe}`, `feature`, `automation`, `starter` |
| weapons | `weapon {slot, trait, range, damage {dice, bonus, type}, burden}`, `feature`, `automation`, `starter` |
| domain-cards | `cardType`, `domain`, `level`, `recall`, `text`, `automation`; grimoires also `spells[] {name, text, automation}` |
| classes | `kind` class/subclass, `domains`, `features[]`; classes: `startingHp`, `startingEvasion`; subclasses: `parent`, `stage`, `spellcastTrait` |
| ancestries, communities, transformations | `features[]` |
| consumables, items | `rarity`, `text`, `automation` |

`starter: true` (weapons, armor) marks the basic gear the Character Mancer offers.

Items can declare `pairedWeapon: "<weapon entry id>"`; the weapon declares the reciprocal
`pairedItem: "<item entry id>"`. Each owned item quantity unit has one weapon in active/carried
equipment. Loads repair legacy inventory; additions, quantity changes, deletion and transfers keep
both surfaces synchronized without duplicating stock. Custom inventory is excluded.
A weapon grants light to actor tokens while equipped with a passive rule holding one `tokenLight` step. Maintained Torch:

```json
{ "rules": [
  { "id": "token-light", "trigger": { "type": "passive" },
    "steps": [ { "type": "tokenLight", "preset": "torch", "rangeTiles": 6, "brightness": 1, "flicker": 0.22,
      "flickerSpeed": 1.4, "color": "#FFB35C", "castsShadows": true, "revealMode": "WHILE_LIT" } ] }
] }
```

`rangeTiles` is the **radius** in grid tiles (0.5–1000), not pixels or diameter.
`color` is `#RRGGBB`; `brightness` and `flicker` are 0–1; `flicker: 0` disables flicker;
`flickerSpeed` is 0.05–20 (1 = normal). `castsShadows` controls wall blocking.
`revealMode` is `WHILE_LIT` (temporary fog reveal), `PERSISTENT` (retained exploration), or
`NONE` (no fog reveal). Invalid settings are rejected with an error.
Every field is optional; omitted fields and legacy entries without this group keep the settings
torch preset defaults. Explicit catalog values are independent of the **Add light** preset.
Catalog edits refresh linked weapons when their sheets are loaded/saved; after a direct file edit,
reload the character sheet and save an equipment change to update existing map tokens.
If multiple light-granting weapons are equipped, the first in `activeWeapons` supplies the light.

The DM can override the effective light from a token's **Light** submenu (**Character light**
when the token also has a manually attached light). This stores a full `equipmentLightSettings`
override on the campaign actor, not on the player-owned weapon or sheet. Its radius is in tiles;
all tokens for that character use the same values even on maps with different grid scales.
The override survives restarts, sheet saves, and unequip/re-equip; it does not grant a light
while the character has no light-granting weapon equipped. **Reset character light** removes
the override and restores the equipped weapon's saved light values. Manual token lights remain independent.

The derived `equipmentLight` is separate from a token's manual `light`, follows its center, and is
saved with the map and included in effective lights. These optional additive fields preserve
existing Online Play and DM Link compatibility versions; older hosts ignore the new settings.

Class-guide keepsakes are matched to `items.json` by name (case-insensitive; curly and straight apostrophes
are equivalent). Items includes the SRD 2 keepsakes for every guided class, including Assassin, Brawler,
Warlock and Witch; keep those names when editing so Mancer and Demiplane grants stay catalog-backed.
The Mancer's suggested equipment uses catalog entries by name, except Brawler's Strike, which comes from
the class feature's `generatedWeapon` step and requires no other active weapons.

## Item artwork

Catalog entries accept optional `image` metadata:

```json
{ "id": "example", "name": "Example", "image": "/item-icons/lorc/standing-potion.svg" }
```

Choose an existing bundled icon from `web\public\item-icons\<author>\<name>.svg`.
Catalog validation checks the path and bundled resource; remove the field or leave it empty for no artwork.
Only `/item-icons/<author>/<name>.svg` paths with lowercase letters, digits and hyphens are accepted:
no external URLs, filesystem paths, SVG markup or traversal. To bundle additional icons, copy the
selected SVGs into that public folder, update its attribution, and run `mvn process-resources` (it rebuilds `web`).
Icons are served locally and work offline in both embedded desktop views and player browsers.

Every maintained armor, weapon, item and consumable has an explicitly selected icon. Related weapon
tiers and potion families share silhouettes; poisons and distinct item/equipment subcategories use
different artwork. Icons appear beside names in Equipment, Loot, compendium rows/details and shared/transfer
chat cards, including native desktop chat. Existing catalog-linked
characters refresh artwork without resetting quantities or mechanics; custom items remain independent.
Image-less inventory items, including imports and previously saved items, use a type-based default in
Loot and browser shared/transfer cards without changing their saved data. Invalid explicit artwork remains
an error indicator rather than silently falling back.
Creation, imports and transfers preserve artwork. Artwork is additive presentation metadata, ignored
when matching transfer stock, so legacy offers remain usable and compatibility versions are unchanged.

Selected icons are from [game-icons.net](https://game-icons.net), licensed under
[Creative Commons Attribution 3.0](https://creativecommons.org/licenses/by/3.0/).
Contributor credits and the supplied license accompany the bundled icons in
`web\public\item-icons`; the complete source collection is not bundled.

Sheet edit mode stores one persistent **Manual override** effect (`source: "manual:armor-slots"`,
including legacy Armor-only effects). Armor uses a normal `armorScore` modifier (after the
[v2 data migration](#migrating-your-data-to-v2), a v2 effect instance with a passive `modify` of `armorScore`; sheet edit
mode edits either form in place). Optional `manualChanges`
records signed accumulated changes keyed by `hp`, `stress`, `proficiency`, `evasion`, and `trait.<Name>`.
These changes are already applied to the sheet's base fields/tracks: never apply them again as passive
modifiers. The metadata enables combined display and reversal on removal; returning all adjustments to
zero removes the effect. It appears in the sheet Effects tab, not the map overlay. Older hosts retain the
authoritative base values and existing Armor modifier; no compatibility-version change is required.

## Editing catalogs, compendium copies and live catalog links

Edit the entry files directly with a text editor (see [Catalog layout](#catalog-layout)), or save entries from the DM
compendium (below). While hosting, the DM compendium checks the catalog revision every few seconds and reloads after a
direct edit. Keep each entry's `id` stable: sheets saved since an entry was added link it by ID (older unlinked copies match
its exact name), so changing an ID detaches existing copies.

In the DM compendium, the copy button on armor, weapons, consumables and items rows opens a flat
customize-copy dialog (name, descriptions, numbers, dice) and saves the copy as a new entry (Save as new, below) with
`variantOf: <base id>`; the name is required and must be unique in the category, and the id is derived from it.
Effect names it creates get a " (New name)" suffix (hidden in the UI) so its buffs stack separately from the base item's.
It is a snapshot of the base. `GET /api/dm/catalog/{category}` serves those four catalogs to the dialog (the combined
envelope and its revision, as before).
The automation v2 conversion of existing copies, `POST /api/dm/catalog/{category}/convert` (task Q2,
described under "Old (version-1) catalogs and saved data" below), rewrites only the `automation` of `variantOf` copies and keeps a backup.
Player cookies and character-sheet DM grants cannot authorize any of these; they require the loopback DM-compendium capability.

The compendium and customize-copy dialog explicitly theme all input types, text areas, dropdowns and placeholders,
including disabled fields, with contrasting light text on dark backgrounds in both browsers and the embedded DM view.

### Saving entries in the app

Task CE3 (the host side of the entry editor, `docs/CATALOG_EDITOR.md`). Only the hosting DM can save (the loopback
DM-compendium capability); any category can be saved.

| Request | Body | Answer |
|---|---|---|
| `GET /api/dm/catalog/{category}/entries/{id}` | none | `{id, file, revision, entry}`: the entry as its file holds it; `file` is `<category>/<stem>.json`, `revision` the sha256 of that file's bytes |
| `PUT /api/dm/catalog/{category}/entries/{id}` (Save) | `{revision, entry}` | `{id, file, revision, backup}` |
| `POST /api/dm/catalog/{category}/entries` (Save as new) | `{name, entry}` | `{id, file, revision}` |

- **Save** replaces the entry in place, in its own file: same id (an `entry.id` other than `{id}` is refused, 400) and same
  file name. `revision` must be the file's revision the edit started from; if the file changed since (another save, a direct
  edit) the save is refused with 409 and nothing is written. Saving a text identical to the file writes nothing.
- **Save as new** creates a separate entry. `name` is required (trimmed, at most 100 characters; 400 otherwise) and must be
  unique in the category ignoring case (409 otherwise). The id and file name are derived from the name: lower case, accents
  dropped, every run of other characters one `-` (`Torch: Deluxe` becomes `torch-deluxe`), then the file-name rules of
  [Catalog layout](#catalog-layout) (`entry` when empty, a Windows device name gets `_`, an id or file name already taken
  ignoring case gets `-2`, `-3`, ...). An `id` in the request is replaced. A `variantOf` must name an existing entry. The new
  file name is appended to `order` in `_category.json` (an atomic replace that rechecks that file first), then the entry file
  is created atomically; an existing file is never replaced.
- **Validation.** Both run the host's catalog validator on the category with the new entry before writing (the checks of
  [Catalog validation](#catalog-validation), including the automation v2 validator). An entry with errors is not saved: 400
  with `error` (one line per problem) and `diagnostics`, a list of `{entryId, entryName, path, message}` where `path` is a
  JSON Pointer inside the entry (for example `/automation/rules/0/steps/0/type`).
- **Writes** are atomic and durable: the new text is staged beside the file and flushed, the file is re-read and its revision
  rechecked right before the atomic move. Each save drops the category from the host's cache and broadcasts
  `catalogChanged`, so compendiums reload and open sheets request current rules; characters holding a linked copy of a
  saved entry follow it exactly as they follow a catalog update ([Live catalog links](#live-catalog-links)).
- **Backups.** Before every Save that changes the file, the file's previous bytes are written (and flushed) to
  `<catalog folder>/.entry-backups/<category>/<file name without .json>/<UTC time>.json`, for example
  `.entry-backups/weapons/broadsword/20261203T183405.636Z.json`; the answer names it in `backup`. The newest 20 backups of
  each entry are kept; older ones are deleted after a successful save. The folder starts with `.`, so it is never read as a
  category, and the packaging never ships it. **To restore** an entry, copy one of its backups over
  `<category>/<file>.json` (the app may keep running: the host picks up the direct edit like any other; reload open sheets).
  Save as new writes no backup (it never replaces a file).

### How the entry editor maps onto the format

The entry editor of the DM compendium (`web/src/entry-editor/`, plan in `CATALOG_EDITOR.md`, GM instructions in the
[user guide](USER_GUIDE.md#19-editing-daggerheart-catalog-entries)) edits the entry's JSON directly and sends it through the
endpoints above. It does not have a format of its own.

- **Descriptors.** Everything the editor shows about the format comes from one table, `descriptors.ts`: for each trigger kind,
  roll phase, event, step type and field it holds the plain name, help text, the kind of control (number source, dice picker,
  resource picker, dropdown, text, nested steps, effect box...), the defaults of a new step, the sentence of "In plain words" and
  the rule kinds the step may run in (the validator's context rules). A test walks `automation-v2.schema.json` and fails when a
  trigger, step type or field has no descriptor, so a new format feature cannot silently become uneditable. A step type or field
  the descriptors do not know is kept as it is, shown as a step the editor cannot show, and edited in the expert view.
- **Edits are pointer writes.** Each control reads and writes one JSON Pointer inside the entry. A write replaces only that value:
  an existing key keeps its place in its object, a new key goes last, and unknown keys, ids and everything not touched stay as
  they were loaded, with the same key order. Rule and step ids of new items are generated; existing ones are kept. A new
  behaviour starts with its required player texts filled in from the entry's name (see [Shared texts](#shared-texts-textsjson)),
  and a new step with the descriptor's defaults, so the text is in the entry's JSON and not in code.
- **Formulas as patterns, or custom.** A condition or number is shown as plain controls only when it matches a known pattern
  (a trait, Proficiency, level or tier, an earlier result `results.<as>`, a marked track, "the roll is with Hope", `hasEffect`,
  all/any of conditions, with an optional multiplier, `+`/`-` and rounding for numbers) **and** the pattern builds back exactly the
  text it was read from, parentheses and spacing included. Any other formula is a **custom formula**: it is shown in words
  where possible, kept verbatim, and never rewritten unless the GM edits that field.
- **Per-entry files, revision, backups.** Opening an entry is `GET .../entries/{id}`, whose `revision` (the sha256 of the entry
  file) the editor keeps; **Save** is `PUT` with it (409 when the file changed since), and the editor continues from the
  revision in the answer. Every Save that changes the file first copies the old bytes to
  `<catalog folder>/.entry-backups/<category>/<file stem>/<UTC time>.json` (newest 20 kept). **Save as new** is `POST` with the
  new name and writes no backup. The editor sends the whole working entry and only when its own checks (the browser's
  copy of the automation validator) find no error; the host validates again and answers 400 with `diagnostics`, which
  the editor shows on the step the JSON Pointer names.
- **What the file looks like after a Save.** The host writes the entry in its own layout, in the style of the file it
  replaces: the same line break (CRLF or LF) and indentation unit, `"key": value`, one array item or key per line, `[]` and
  `{}` for empty containers, a final line break. An entry laid out by hand with short objects or arrays on one line is
  therefore re-laid out over more lines, with the same content and key order; every maintained file is already in this
  layout (`shipped-catalogs.test.ts` and `ShippedCatalogFilesTest` keep it so). The hidden `_editorOriginal` snapshot
  (the entry's earlier version, which relinks sheets still using an old name or old values) is taken from the file, not
  from the editor: a save keeps an existing snapshot as it is (ten maintained weapon and armor entries carry one), and a
  save that renames an entry without one records the entry as it was before, so characters still carrying the old name
  follow the rename. Every maintained entry is written back byte for byte; the tests
  `round-trip.test.ts` (load, draw every screen, save: deep-equal and key-order-equal), `round-trip-bytes.test.ts` (the
  host's write format applied to the saved entry equals the file) and `scripted-edits.test.ts` (an edit of each common step
  type changes only its own JSON Pointer and validates) pin this.

### Shipped catalogs and app updates

The Windows package does not contain the folder the app writes to. It ships the maintained catalogs as
`app\dmmap-daggerheart-shipped` (replaced by every update, never written by the app). When `online.daggerheartDirectory` is
empty and that folder exists beside the settings file, the first catalog use in each run brings the working folder
`app\dmmap-daggerheart` up to the shipped version, file by file, against the shipped version last applied there (recorded in
`app\dmmap-daggerheart\.shipped-manifest`):

- On first start the working folder is created as a copy of the shipped catalogs.
- A file still identical to the shipped version last applied takes the new shipped version.
- A file that differs from it (an entry the DM saved, a direct edit) is **kept**; so is any differing file when no manifest
  exists yet (a folder from a package before this layout, whose differences may be your edits). Kept files are logged and
  listed in `app\dmmap-daggerheart\.shipped-update-report.txt`. To take the shipped version of a listed file instead, copy
  it from `app\dmmap-daggerheart-shipped` over yours.
- A new shipped entry is added, unless another entry file in that category already uses its id (then it is listed as kept).
  A shipped entry the DM deleted is not brought back. Entries the DM created (Save as new, Customize copy) stay, and stay
  in the order: `_category.json` takes the new shipped `order` followed by the folder's own extra entries, and keeps the
  DM's envelope fields (such as the label) when they were changed.
- When the setting names a folder, the app uses that folder as it is and never changes it from the shipped catalogs (copy
  or merge shipped changes into it yourself, as before).
- If the working folder cannot be created (a read-only installation folder), the app reads the shipped folder instead;
  saving entries then fails with "Check that the Daggerheart data folder is writable". Install the app in a writable folder
  (as for settings and campaigns) or point `online.daggerheartDirectory` at a writable copy.

Why this design: before task CE3 the package contained `app\dmmap-daggerheart` itself, so extracting an update over an
installation silently replaced every shipped entry the DM had changed, and a fresh extraction lost them. Keeping one working
folder (instead of a second folder of DM overrides that wins by id) keeps a single place where every entry lives, so direct
file edits, the host's reader and cache, the Node tooling and the editor's Save all work on the same files.

### Shared texts (`texts.json`)

Task TX2a. Player-visible phrasing that is not specific to one entry (cost and blocked phrases, report line templates,
host-built chat lines) lives in one file at the root of the catalog folder, `dmmap-daggerheart/texts.json`, so searching for a
shown text finds the JSON that holds it. Entry-specific texts stay in the entry (`texts` on a rule). `texts` is therefore not a
category name, and `texts.json` is never read as a catalog.

```json
{
 "format": "dmmap-daggerheart-texts",
 "version": 1,
 "texts": {
  "report.spent": "spent {cost}",
  "track.armor.one": "Armor Slot",
  "track.armor.many": "Armor Slots",
  "cost.join": ", "
 }
}
```

(The keys above illustrate the format; the shipped file holds exactly the keys the code reads. Task TX2c moved the shared phrasing there: track nouns, costs and joins, blocked reasons, option notes, counter texts, the generated report lines, damage report lines, rest, death, help, roll edit and chat card texts, read by the browser and the host from the same keys. Task TX4 moved the character sheet's dialog and page texts there too: the damage, rest, roll, death, scars, Help an Ally, Beastform, Hope-distribution and Demiplane import dialogs, the companion and effects pages, the automation widgets, the roll card chrome in chat, the v2 sheet's failure notices and a few host errors, under `dialog.*`, `damageDialog.*`, `restDialog.*`, `rollDialog.*`, `companion.page.*`, `effects.*`, `widgets.*`, `v2sheet.*`, `chat.roll.*` and similar keys.)

- **Keys** are flat dotted names (`report.spent`), not nested objects.
- A **template** key holds one text with `{placeholder}`s, filled like entry texts: `{{` and `}}` are literal braces, and each key
  allows only the placeholders the code passes for it.
- A **plural** key `k` is stored as two keys, `k.one` (used for exactly 1) and `k.many` (every other count, including 0).
- A **join** key holds a separator used verbatim (`", "`, `" or "`); it may be empty and has no placeholders.
- Every key the code reads must be present and no other key may be. Templates other than joins must not be blank.
- Some keys are only the converter's defaults (task TX3b): `blocked.notEnoughAvailable`, `blocked.noDiceToRemove`,
  `blocked.notEnoughDice` and `blocked.entityLimit` are what a converted v1 step's required `unavailable` is filled with; at run
  time the step's own text is shown. Changing them changes only what later conversions write.
- A few keys name entries because the message is not tied to one entry the code can read at that point, e.g. the roll dialog's
  `rollDialog.blocked.oneCombo` ("Choose only one Combo Strike cost") and its update-the-host notices.

The code's key list (kind and allowed placeholders per key) is `TEXT_KEYS` in `web/src/daggerheart/text-catalog.ts` and
`TextCatalog.KEYS` on the host; both must equal the shared fixture `src/test/resources/daggerheart/texts-keys.json`
(`text-catalog.test.ts`, `TextCatalogTest`), and `texts-validation-cases.json` pins identical validation messages and lookups on
both sides. Adding a key means adding it to the fixture, both key lists and `texts.json` together.

Loading: the host reads `<catalog folder>/texts.json` once when hosting starts and uses that snapshot for the whole session
(its own phrases and `GET /api/texts`, so the host and every page agree; an edit or another folder counts from the next start); an
unreadable or invalid file (or a missing, unknown or malformed key) stops hosting with an error naming the file and every
problem. Task TX2c (user decision 2026-12-04): a catalog folder without `texts.json`, including a folder named by
`online.daggerheartDirectory` in Settings, gets a copy of the shipped file when hosting starts (logged); an existing file is never
replaced. Hosting without any catalog folder still starts, without catalogs and with the shipped texts (the application carries a
copy of the shipped file, `/daggerheart/texts.json` on its classpath). There is no fallback wording in code. The browser loads the
same file from `GET /api/texts` (players, the DM's compendium and DM-opened sheets, and the DM chat page; ETag and `no-cache`
like the catalogs) once when a page connects, before it shows anything (`installHostTexts`, retried with the connection's backoff after a failure), so no roll waits for it; tests and the
command-line tools install the shipped file (`text-catalog-node.ts`). The shipped file updates like an entry file (see "Shipped
catalogs and app updates"): an unchanged copy takes the new version, an edited one is kept and listed.

### Catalog validation

The host loads catalog files directly and never rewrites them (the DM's saves and Customize copies, the conversion of an old
single file to its folder, the shipped-catalog update and the one-time migration are the only exceptions, described here). A file that is not valid JSON, a category
larger than 8 MB, or an old single file that lacks an `entries` list cannot be used: sheet loads, saves and catalog-backed feature actions fail with an error naming the file and, for
JSON syntax, its line and column. Fix the file and reload. Other validation problems do not block loading; the host logs
`Catalog validation warning:` with the category (`items.json`), entry index, ID, name and field path; the entry's file is
`<category>/<id>.json`. Saving an entry in the app (and Customize copy) rejects the same problems
before writing. To check every maintained catalog, run `mvn "-Dtest=CatalogFilesTest" test` from the project root.

Validation requires the envelope fields above, entry IDs of 1-128 letters, digits, underscores or hyphens, unique IDs,
and names unique within a category (subclass stages may share a name). It also checks each category's required statistics,
bundled `image` paths, `tokenLight` settings, and each v2 automation source (rule, trigger and step shapes, IDs and expressions;
see [Validation and errors](#validation-and-errors)).

### Live catalog links

Entry saves in the app (Save, Save as new, Customize copy) emit an additive `catalogChanged` notification. Browser/DM compendiums reload their caches;
open sheets flush pending player edits and request current rules. Direct file edits do not send this notification;
reload open sheets to apply them. The host also resolves rules on sheet reads,
saves and authoritative feature actions, so closed/offline sheets use current JSON after reopening/restarting.
Sheet reads project the latest rules without rewriting character files. On the next save, unchanged
catalog-backed class/heritage features and domain-card text, automation and grimoire spells are stored as
references instead of duplicate content; sheet JSON is pretty-printed. Equipment and custom or overridden
fields remain stored normally. The host resolves these storage-only references before sending full sheets
to clients or using their rules. If a referenced entry or learned feature is missing, restore the catalog
entry before opening the sheet; keep the catalogs with campaign backups. Older application versions cannot
read the compact on-disk representation, although existing clients continue to receive full sheets.
This is not a character rebuild: tracks, resource values, quantities, spent-use counters, choices, advancements
and notes remain intact. Class starting values and `automation.creation` grants are not reapplied.

Optional sheet `catalog: {category, id, values, featureId?}` links retain the last catalog-owned field values.
Only unchanged catalog-owned values are replaced, preserving manual overrides. Legacy sheets match exact
equipment/card names or learned feature names and sources. Custom inventory is excluded. Some maintained entries
still carry internal fields written by the removed in-app editor: an `_editorOriginal` entry snapshot that refreshes
legacy copies and resolves renames (the entry editor's Save keeps it, and records one when it renames an entry that
has none), and hidden `_catalogFeatureId` feature/spell identities. They are still honored;
do not edit them by hand, and keep each `_catalogFeatureId` with its feature when moving it. A feature without one is
identified by its entry ID, list position and name, so renaming or reordering it detaches learned copies on existing
sheets; edit text and automation in place and add new features at the end of the list. Entry renames keep linked
counters; fields such as `requiresFeature` that explicitly reference a feature name still need their exact references updated.

No new setting or rail tool is introduced: hide/open access remains `online.compendium`, including the local API.
The optional notification and sheet metadata are backward-compatible; neither Online Play nor DM Link compatibility
versions change. Older clients can continue reading catalog files and saved sheets.

## Automation (`rules`)

Every automation block in the maintained catalogs is in the automation v2 format: a `rules` array whose rules say *when*
(`trigger`, `condition`) and *what* (ordered `steps`, with `on` events and named step results), attached to a *source*
(a class, subclass, ancestry, community, feature, domain card, grimoire spell, weapon, armor, item, consumable, transformation
or an effect it applies). Each catalog file is an envelope with `"version": 2`:

```json
{
  "format": "dmmap-daggerheart",
  "version": 2,
  "category": "items",
  "label": "Items",
  "entries": [
    {
      "id": "lucky-coin",
      "name": "Lucky Coin",
      "text": "Gain +1 Evasion while you carry it.",
      "automation": {
        "rules": [
          { "id": "evasion", "trigger": { "type": "passive" },
            "steps": [ { "type": "modify", "stat": "evasion", "value": 1 } ] }
        ]
      }
    }
  ]
}
```

The [automation v2 contract](AUTOMATION_V2.md) explains the design and the
[schema reference](AUTOMATION_V2_SCHEMA.md) is the normative reference for every trigger, step, effect, expression and
validation error; this document does not repeat it.

### Maintaining the maintained catalogs

**The catalog files are the source of truth** (user decision 2026-12-04). The shipped catalogs were converted once from the old
version-1 files (task R3); since then every entry, its v2 automation included, is edited like any other catalog content, normally
in the catalog editor ([CATALOG_EDITOR.md](CATALOG_EDITOR.md)), which saves straight into the entry's file. Nothing regenerates or
overwrites them: the retired `npm run automation:rewrite-catalogs` script and its `--check` are gone.

The v1 originals of the converted sources stay in `src/test/resources/daggerheart/automation-v2/catalog-v1-sources.json` as a
frozen test fixture only (keyed by category file name such as `classes.json`, entry ID and the source's `_catalogFeatureId` or
name). The v1 and v1/v2 parity tests restore them (`web/src/automation-v2/v1-archive.ts`, `src/test/java/dmmt/online/V1Catalogs.java`),
and the converter's regression test checks that converting each still gives its recorded v2 block
(`catalog-v1-conversions.json`, `web/src/automation-v2/v1-archive.test.ts`; after an intended converter change, rewrite it with
`V1_CONVERSIONS_OUT=1 npx vitest run src/automation-v2/v1-archive.test.ts`). The converter itself (`convert-v1.ts`) is kept only
for old v1 data: `npm run automation:migrate-data`, the browser's on-load conversion of stored copies and Customize copies, and
the loader's conversion mode.

Every shipped file must stay valid, v2 only and in the format the host writes, so an editor save never changes another file.
`web/src/automation-v2/shipped-catalogs.test.ts` (browser validators, `npm test`) and `ShippedCatalogFilesTest` (host loading and
validation, and the host's own writer, `mvn test`) check that. A file edited by hand must keep that layout: one value per line,
`"key": value`, `[]` and `{}` for empty containers, the file's indentation unit and line break, and a final line break.


### Writing an entry

A v2 automation block is `{ "rules": [...], "notes"?, "texts"?, "presentation"? }`. It must not contain any version-1 key
(`modifiers`, `actions`, `rollOptions`, `uses`, `resources`...): a block with `rules` plus such a field fails validation. Each rule is
`{ "id", "trigger", "condition"?, "label"?, "description"?, "texts"?, "presentation"?, "steps": [...] }`:

- `id` is unique within the block and identifies the rule's saved counters and claims; keep it stable once players
  have used the entry.
- `trigger` says when the rule runs: `{ "type": "passive" }` (declarations and reversible modifiers while the source is
  active), `{ "type": "action", "timing"?, "visibility"? }` (a sheet or chat button; needs a `label`),
  `{ "type": "roll", "phase": "before" | "after", "on", ... }` (roll-dialog options and after-roll chat buttons), and
  the event triggers listed in the schema reference.
- `condition` is a boolean or `{ "expr": "..." }` in the safe expression language (no JavaScript).
- `steps` run in order; a step can publish a result (`"as": "name"`) that later steps read as `results.name`.
- **Required texts.** Every text the app shows of a rule is set in the rule; nothing falls back to the rule's label or the
  entry's name, and an entry missing one fails validation (code `texts`). What a rule must set depends on its trigger:
  every rule except a passive rule, a passive roll modifier and a roll reward bonus needs a `label`; a sheet action
  `texts.button` and (unless `presentation.noReport`) `texts.reportTitle`, plus `texts.chatButton` when the chat offers it
  (`visibility` `chat`/`both`, `offer: "allyDamage"`); a downtime/rest action or rest-event rule `texts.button`; a rule
  that requests or reposts a roll `texts.roll`; a before-roll option `texts.name` and `texts.option`, plus `texts.applied`
  when it adds a roll modifier or outgoing damage; a passive roll modifier `texts.applied`; an after-roll rule
  `texts.chatButton` and (unless `noReport`) `texts.reportTitle`; a claim `texts.chatButton` and `texts.reportTitle`; a
  `damage.before` rule `texts.name` and `texts.option`; a watch or `rest.reported` rule `texts.reportTitle`. Write the
  text players should see, literally (the entry's own name rather than `{source}`), e.g. `"reportTitle": "Ranger - Hold
  Them Off"`. An entry-level `texts.reportTitle` is not read. The full table is in AUTOMATION_V2_SCHEMA.md, "Required texts
  (TX2b)"; converting a v1 entry (`npm run automation:migrate-data`, the loader's conversion mode) writes them for you.

  Required texts per rule kind (task TX3b adds `doubled`, `combo` and the step texts):

  | Rule kind | Required |
  |---|---|
  | passive rule, roll reward bonus | nothing |
  | passive roll modifier (automatic before-roll rule of only `rollModifier` steps, no `presentation`) | `texts.applied` |
  | sheet action (timing `action`) | `label`; `texts.button` unless chat-only or hidden; `texts.chatButton` when the chat offers it; `texts.reportTitle` unless `noReport` |
  | downtime/rest action, rest-event rule (`rest.started`/`move`/`completed`/`ended`) | `label`, `texts.button` |
  | any rule that requests, posts or reposts a roll | also `texts.roll` |
  | before-roll option (optional or required) | `label`, `texts.name`, `texts.option`; `texts.applied` with a `rollModifier` or `outgoingDamage`; `texts.doubled` when its `outgoingDamage` doubles (`multiplier: 2`); `texts.combo` when it starts a combo (`combo: true`) |
  | after-roll rule | `label`, `texts.chatButton`; `texts.reportTitle` unless `noReport` |
  | claim | `label`, `texts.chatButton`, `texts.reportTitle` |
  | `damage.before` (mitigation option) | `label`, `texts.name`, `texts.option` |
  | `rest.reported` | `label`, `texts.reportTitle` |
  | watch | `label`, `texts.reportTitle` |
  | other event rules | `label` |

  Steps with a text of their own (task TX3b, code `texts`, "This step requires <field>: ..."): a `requestAmount` that is not
  `inline`, a `repostRoll`, a `requestChatRoll` with `minimumCount` and a `summonEntities` need `unavailable` (the reason the
  rule cannot run, e.g. `"Stress to transfer: not enough available"`, `"Your Entity limit is reached"`); a `damageRules` step with
  a dice rule needs `label` (its line in the damage breakdown, e.g. `"Greatsword"`); a `bindPool` with `display` or
  `actor: "source"` needs `label` (the bound pool's name). Task TX3c: a death-move declaration needs the `texts` its kind shows
  (e.g. Spectral Form's `title`, `description`, `result`, `blocked`, `effectName`, `effectText` and `ended`; Blessed's `field`,
  `wrongMove`, `notEnough`), and a `companion` declaration `texts.weaponFeature`, `texts.weaponText` and `texts.command`; the
  full table is in AUTOMATION_V2_SCHEMA.md, "Entry texts out of code (TX3c)". An effect can declare a `partyGrant {effect,
  dismiss}` (the Elemental Aura: Earth bonus): every party character holds a copy while the effect is held.

  **Doubling.** A damage roll doubles only for an option whose `outgoingDamage` has `multiplier: 2` (its explicit doubling flag;
  in the shipped catalogs Smite, Invoke Torment and First Strike, whose cards double the damage). Its `texts.doubled` labels the
  doubling entry of the breakdown (`"Smite"`). An option that adds dice (Sigil of Retribution's d8s) has no multiplier and never
  doubles. Nothing is decided by a feature's name any more. A combo option's `texts.combo` labels its Combo Dice
  (`"Combo Strike rolls"`).

Common building blocks, taken from maintained entries:

```json
{ "rules": [
  { "id": "modifiers-0", "trigger": { "type": "passive" },
    "steps": [ { "type": "modify", "stat": "evasion", "value": 1 } ] }
] }
```

A once-per-long-rest action that costs 3 Stress and applies a buff (Full Surge):

```json
{ "rules": [
  { "id": "limits", "trigger": { "type": "passive" },
    "steps": [ { "type": "counter", "id": "source", "max": 1, "per": "longRest" } ] },
  { "id": "action-use", "label": "Full Surge", "trigger": { "type": "action" },
    "steps": [
      { "type": "spend", "resource": { "track": "stress" }, "amount": 3 },
      { "type": "use", "counter": "source" },
      { "type": "applyEffect", "effect": { "key": "Full Surge", "name": "Full Surge", "kind": "buff", "duration": "rest",
        "stacking": "replaceKey", "text": "Full Surge",
        "automation": { "rules": [ { "id": "modifiers-0", "trigger": { "type": "passive" },
          "steps": [ { "type": "modify", "stat": "traits", "value": 2 } ] } ] } } }
    ] }
] }
```

A token resource that the character keeps in its `resources` pool (Boomberry Jam declares
`{ "type": "resource", "id": "jam_portions", "initial": 5, "max": 5, "pool": "jam_portions" }` in a passive rule and
its actions `spend` `{ "resource": "jam_portions" }`); dice are `{ "count", "sides", "bonus"? }` objects
(`{ "type": "roll", "dice": { "count": 1, "sides": 4 }, "as": "heal" }`), read back as `results.heal.total`.

An effect with `"group": "<id>"` replaces the holder's other effects of that group when it is applied (DM-managed effects
stay): `{ "key": "Channeling: Fire", ..., "stacking": "replaceKey", "group": "channel" }`. A player
choice that is made once and kept (Elementalist) is an optional enum state shown as a set-once choice field:
`{ "type": "state", "id": "element", "valueType": { "enum": ["Air", "Fire"] }, "optional": true }` in a passive rule and
`"presentation": { "stateFields": [{ "state": "element", "label": "Element", "once": true }] }`. The creation wizard asks
for the state `element` (the saved character's `element`) from a foundation feature that declares it.

An effect that grants the whole party another effect while it lasts (Circle of Power, Moonbeam) carries
`"linked": { "to": "party", "effect": { ...an effect... } }`: the host gives every saved player character of the campaign
that is not disabled, the holder included, one copy, ends every copy with the granting effect and does not give a copy
again to a character who removed theirs. With `"to": "itemHolder"` and `"item": { "name": "Rune Ward", "note": "...",
"image": "/item-icons/lorc/rune-stone.svg" }` (Enchanted Talisman, Lifeblood Talisman, Rune Ward) the host instead creates
that item once on the holder; it moves only by an inventory transfer, whoever holds it has the copy, and it goes with the
granting effect. A granted (or applied) effect spends the pool of the character who applied it through
`{ "type": "bindPool", "id": "sprites", "pool": "sprites", "access": "write", "actor": "source", "label": "Forest Sprites tokens" }`
in a passive rule: the holder sees a copy of that pool the host keeps current, and the host takes every spend of it off
the applying character's pool. An effect that ends when the character who applied it takes Severe damage
(Patron's Mantle) has the end
`{ "event": "damage.after", "actor": "source", "when": { "expr": "event.damage.severity >= 3" } }`; an end on the applying
actor reads only `event.damage.severity`.

A way to Help an Ally is an action rule ending in `{ "type": "helpAlly", "die": 10 }` (`"spellcastOnly": true` for a
Spellcast action only) after its cost and uses; its button opens the core Help an Ally dialog, which picks the ally, and the
host gives the ally a one-use help effect whose die rolls beside their own advantage die (only the highest counts). Passive
rules can raise the help this character gives (`{ "type": "helpDie", "die": 8 }`, gated by the rule's condition, Runic
Adrenaline: `actor.tracks.hp.marked >= 1`), offer the ally the helper's Experiences (`{ "type": "helpExperiences" }`,
Tactician) or give both characters Evasion once per counter use (`{ "type": "helpEvasion", "amount": 1, "counter": "source" }`,
Love Guard; the armor's own help action marks its use `"deferred": true`, since the Evasion spends it).

A change of the character's ancestry (Shapeshifter's Change Shape) is an action rule, and with `"timing": "downtime"` a downtime
move, that chooses from the served ancestry catalog and ends in `replaceAncestry`: a `choose` with
`"optionsFrom": { "collection": { "expr": "ancestries()" }, "item": "a", "id": { "expr": "locals.a" }, "label": { "expr": "locals.a" } }`,
a `choose` of `ancestryFeatures(coalesce(first(results.ancestry), ""))` (the features a character may keep of that ancestry) and
`{ "type": "replaceAncestry", "ancestry": { "expr": "coalesce(first(results.ancestry), \"\")" }, "feature": { "expr": "coalesce(first(results.feature), \"\")" } }`.
The character then keeps only that feature of the new ancestry (its heritage rows, HP/Stress/Evasion creation grants and the effects
of the features it lost change as they do at creation). `character.ancestry` and `character.ancestryFeature` (absent while every
feature is kept) read the current choice (Only Skin Deep offers the other features of `character.ancestry`). The rest dialog asks a
downtime move's choices before the rest.

A rest rule can act on other characters (Armorer, Recovery): `selectTargets` (`"all": true` for every other character with a
sheet, or one prompt the rest dialog asks while the choice is on), then a `forEach` over `results.<as>` whose `change` of a core
track or `applyEffect` carries `"target": { "expr": "locals.<item>" }`; the host applies those changes to the other characters'
saved sheets with the rest. A `rest.started` choice can cast an action of its source before the rest with `restConfig`
`"cast": "<action rule ID>"` (Safe Haven); an effect may carry its own passive `restConfig` (`extraMoves`, `longMovesInShort`).
A rule on the event `rest.reported` (`"activation": "optional"`) is offered on each die of a posted short-rest report and rerolls it
with `{ "type": "rerollRestDie", "keep": "higher" }` (Oasis). `{ "type": "refreshUses", "through": "long" }` in an action refreshes the
character's other rest-limited uses (Cockerel Claw Tea). `{ "type": "restoreUse", "prompt": "..." }` in an action or after-roll rule
lets the player restore one spent limited use (rest, scene or session) of the character or of another character, as the host lists
them in Online Play (Invigoration, after its Hope dice roll shows a 6).

An incoming-damage mitigation option is a `damage.before` rule; the Take damage dialog reads its steps as declarations and
resolves the damage itself (Brigandine Armor's Lined: "Mark a Stress to negate Minor damage"):

```json
{ "id": "mitigation-lined", "label": "Lined", "trigger": { "type": "event", "event": "damage.before", "activation": "optional" },
  "texts": { "name": "Lined", "option": "Negate Minor damage" },
  "steps": [
    { "type": "spend", "resource": { "track": "stress" }, "amount": 1 },
    { "type": "damageGate", "gate": "severity", "severity": ["minor"] },
    { "type": "adjustDamage", "operation": "negate" }
  ] }
```

`activation` `optional` is a ticked row (`automatic` applies by itself); `require` steps block the row with their message,
`use` steps spend a counter, `spend` steps are paid when the damage is applied (`event.damage.markedHp` is the HP it marks),
`damageGate` limits when the option counts and `adjustDamage` changes the damage, thresholds, Armor Slots or HP. The stages and
every operation are in the [schema reference](AUTOMATION_V2_SCHEMA.md#incoming-damage-and-mitigation-l1).

A rule `condition` such as `hasEffect("Retracted")` lists the option only while the effect is held. `damageDice` rolls mitigation
dice (their total reduces the damage, or with `success` each hit scales the rule's `severity`, `hp` and `saveArmor`), and steps
after the declarations are applied once the damage is: `applyEffect`, `removeEffect`, `change` (gaining a pool), `roll` and
`report` lines on the damage report (Harrowbone Armor's Resilient, the Werewolf's Wolf Form, Lightning Scarab; see
[Stored rolls and effect-coupled mitigation](AUTOMATION_V2_SCHEMA.md#stored-rolls-and-effect-coupled-mitigation-l2a)).

The full step, trigger, effect and expression reference, with every field's meaning and the validation errors, is the
[schema reference](AUTOMATION_V2_SCHEMA.md).

### Validation and errors

The browser and the host validate each v2 source on its own. An invalid source fails only itself: the compendium
logs the file, entry ID, name and JSON Pointer of the problem, the sheet shows "Invalid v2 automation: ..." on the
affected row and refuses to run it, and every other entry keeps working. A v2 block in a version-1 envelope cannot call
catalog templates.

### Old (version-1) catalogs and saved data

Catalogs written for earlier versions (a copy of an old `dmmap-daggerheart` folder, third-party or homebrew files, an
envelope with `"version": 1`) and saved characters that hold version-1 automation (`modifiers`, `actions`, `rollOptions`,
`uses`, `resources` and so on) still load, but there is no version-1 interpreter any more. Version-1 automation is converted
to v2 by the same conservative converter that produced the maintained catalogs
(`web/src/automation-v2/convert-v1.ts`, described in the [schema reference](AUTOMATION_V2_SCHEMA.md#stored-copies-q1)):

- **Catalog files: once, with the data migration.** The host runs only the catalog's own copy of an entry, so a version-1
  entry in the DM's catalog files runs nowhere, on the host or in the browser, until the DM converts the files once with
  the [data migration](#migrating-your-data-to-v2). The browser does not convert catalog entries on load. The host logs, when it
  loads such a file, which entries are affected and the exact command to run; the browser logs each entry with the code
  `v1-source` ("Version-1 automation in the DM's catalog; it does not run on the host or in the browser. The DM converts it once
  with npm run automation:migrate-data ...").
- **Whole entries only.** An entry becomes v2 only when every automation source of it (its own, its `features[]` and its
  `spells[]`) converts.
- **Nothing is approximated.** Automation the converter cannot convert exactly, or that is ambiguous, is kept
  verbatim and **runs nowhere**. The diagnostic is visible: the browser logs the file, entry ID, name and JSON Pointer with the code
  `v1-source` and the reason, the sheet row shows "Its automation is in the retired version-1 format and could not be
  converted to v2, so its actions are unavailable. Re-add it from the compendium, or have the DM convert the data once (npm run
  automation:migrate-data).", and the host reports "<name> still uses version-1 automation, which this host no longer runs.
  Convert it to automation v2 (npm run automation:migrate-data, or edit its catalog entry)." when an action of it is attempted.
  The entry's text, stats and every other entry keep working.
- **Version-2 files stay strict.** A `"version": 2` file may contain only v2 sources; a version-1 source in it fails with
  `v1-source` and does not run.
- **Sheet rows.** Rows that follow a catalog entry take the catalog's v2 copy on load. Rows no catalog names (custom
  sheet cards, Customize copies, a card from a removed catalog) are converted in the browser when the sheet loads, as a
  whole (a grimoire with all its spells), and saved. Saved state carries over: spent uses become the v2 source's counters,
  character pools (`resources`) keep their values and active effects keep running with their counters.
- **Host.** The host converts DM effects saved before the current DM dialog and the Customize copies below, and takes the
  catalog's v2 copy for sheet rows that follow one. It does not convert anything else on its own: use the data migration
  below for saved characters and the DM's catalog files.
- **Customized copies.** When the DM opens the compendium, each version-1 Customize-copy entry (`variantOf`) whose
  automation converts as a whole is rewritten as v2 in its entry file, once (`POST /api/dm/catalog/{category}/convert`); each
  entry file is replaced on its own, atomically, after rechecking that file. Two backups are kept beside each converted entry
  file: `<id>.json.v1-original.bak` holds the file as it was before its first conversion (rename it back to `<id>.json` to
  restore it), and `<id>.json.v1-copies.bak` lists the old automation of every conversion of that copy. (Catalogs converted
  before the folder layout keep their `<category>.json.v1-*.bak` backups beside the folder.) A copy that cannot convert keeps its old text and does not run its automation. Maintained entries
  are never touched.
- **Hand-edited equipment.** An equipment row whose automation was edited by hand and differs from the catalog entry it is
  linked to keeps its own copy; if that copy is still version 1 and does not convert, it does not run. Remove the row and add
  the catalog item again.

### Migrating your data to v2

Converting saved version-1 data is a one-time job, done with a command, so that old characters and your own catalog
files carry v2 automation instead of relying on conversion at every load. It is also the way to convert what the host does
not convert by itself (stored effects, rows no catalog names). Run it once after updating, with the app closed. It needs
Node.js and the project's `web` folder (run `npm ci` there once).

1. **Close the app** (a running host writes sheets while you migrate). If a campaign was open when the app last stopped,
   open it once and close the app again: the migration refuses a campaign with an unfinished sheet transaction.
2. **Dry run.** From `web`, run
   `npm run automation:migrate-data -- "<data folder>" --dry-run`, where `<data folder>` is the folder of the settings
   file, which holds `dmmap-campaigns` and `dmmap-daggerheart`. If you set `online.campaignsDirectory` or
   `online.daggerheartDirectory`, add `--campaigns "<folder>"` and `--catalogs "<folder>"`. Nothing is written. The report
   lists, per character and catalog file, everything that would change and everything that cannot convert, with the reason
   and whether each character verifies.
3. **Migrate.** Run the same command without `--dry-run`. It writes only after every check passed.
4. **Check.** Open each character once and look at it. Run the command again: it must say `Nothing to change.`

What it converts, through the same converter as everything else:

- **Characters** (`dmmap-campaigns/<campaign>/sheets/<actor>.json`): rows no catalog names; rows linked to or named by a
  catalog entry that is v2, when the row's copy is unchanged or converts to exactly the catalog's copy (they take the
  catalog copy, as the host does on load); and stored effects: DM effects, the Vitality effect, the sheet edit mode's
  **Manual override** (its recorded changes stay, its Armor adjustment becomes a v2 modifier) and every other applied
  effect, with where it came from (`sourceActorId`, and `sourceKey` mapped to the applying row's instance ID). Uses,
  pools, counters, effect IDs and `automationState` are not edited; the next load reads them into the converted sources.
- **The DM's catalog files** (`dmmap-daggerheart`): each version-1 Customize copy (`variantOf`) that converts as a whole,
  exactly as the DM compendium does when it opens, and every other version-1 entry (your homebrew and third-party entries, and
  outdated copies of maintained entries) that converts as a whole entry. Only those entries' `automation` texts change: in a
  category folder only those entries' files are backed up and written (an old single file the host has not converted yet is
  handled as one file). An entry the converter cannot convert is left as it is and listed with the converter's reasons.

**Verification.** Before writing, the command loads every character as the browser does, as stored (with the catalogs as
they were) and converted (with the converted catalogs), and compares the traits, Evasion, Armor Score, damage thresholds,
HP/Stress/Hope/Armor slots and totals, Proficiency, loadout size, every source's uses, resources and state, every
effect's lifetime, DM uses and counter value, and the character pools. It does not compare roll-time effects (what a rule
adds to a roll, the effects a source applies when used). A character that differs is left unchanged and named in the report
with the differences. If a character cannot be loaded, if no characters are found, if a campaign folder has sheets but no
`campaign.json`, if a catalog file to change repeats an entry id, or if the catalog changes alone would change a character,
nothing is written at all.

**Backups and restore.** Before it changes anything, the command copies every file it will change into
`<data folder>/automation-v2-migration-backups/automation-v2-<UTC time>/` (choose another folder with `--backups`),
with a `manifest.json` and the report (`report.txt`). It also refuses to write a file that changed since it read it. To
undo the migration, close the app and run `npm run automation:migrate-data -- --restore "<that backup folder>"`. It puts
every file back as it was (it first checks the backup files against the manifest and refuses if one was altered). If a write
fails during the migration (for example the app still has a file open), the error names the backup folder and this restore
command. A file changed since the migration (for example by playing) is skipped and named; add `--force` to overwrite it
with the backup anyway. You can also copy a file back from the backup folder by hand: the manifest lists the original path
of every backup. `--force` on a migration writes a character whose verification differed.

**What the report can name, and what to do.** A line that says a source "stays v1" means it was left unchanged and, until it
is converted, does not run.

| Report line | What to do |
|---|---|
| `NOT CONVERTED ... cannot convert` | A row, effect or Customize copy uses version-1 automation the converter cannot convert exactly. Rewrite it by hand in v2 (see [Writing an entry](#writing-an-entry)), re-add the item from the compendium, or remove it. |
| `Applied by "...", which is still v1` / `The v1 source "..." names this effect` | An effect tied to a v1 source stays with it. It converts once that source is converted, or ends at its duration. |
| `does not identify exactly one source with a v2 instance key` | An effect whose source character or row is gone, appears more than once (same name) or has no instance ID yet (open the character once in the app). Fix that, or remove the effect, or leave it to end at its duration. |
| `Equipment override of a v2 catalog entry` | Equipment whose mechanics were edited by hand. Remove it and add the catalog item again. |
| `Linked to ..., which the catalogs no longer hold` | Restore the catalog entry (or remove the row), then rerun. |
| `Outdated copy of a maintained entry converted` | Your `dmmap-daggerheart` file is older than the shipped one; the entry was converted. Replacing the file with the shipped one (keep your Customize copies, which are appended at its end) also picks up later catalog changes. |
| `Your own entry (homebrew or external) stays v1 ... cannot convert` | The converter cannot convert that entry exactly (the diagnostics under it say why). Rewrite it as v2 by hand (see [Writing an entry](#writing-an-entry)) or remove it. Until then it does not run. |
| `VERIFICATION` | Nothing was written for that character. Keep the report and the character file for a bug report; the character keeps loading as before. |


## Feature mechanics reference

Class, subclass, domain, ancestry, weapon, armor and item mechanics are all expressed with the v2 rules and steps
described above. The behavior of each area (resources and pools, stances, companions, summons, forms, mitigation,
posted-roll changes, host-linked workflows and so on) is documented in the [schema reference](AUTOMATION_V2_SCHEMA.md),
and every automation field of the maintained catalogs is traced to its v2 step in the
[inventory](AUTOMATION_V2_INVENTORY.md). The maintained catalogs remain the source of truth for individual entries.
The optional `hello` capabilities the host advertises to browser clients (for example `weaponAutomation` or
`druidAutomation`) gate the newer host workflows; each one is listed in [Online Play](ONLINE_PLAY.md#host-capabilities-hello).

## Saved automation state

Saved sheets carry an opaque per-sheet `instanceId` on top-level feature, heritage, card, weapon, armor and
inventory rows, and an `automationState` object with source-namespaced resources, counters, state values, entities
and modes. Both are assigned and refreshed automatically when a sheet is loaded or saved; catalog entries never
contain them. An `instanceId` is never reused, so a reacquired item or card starts with fresh state; shared offers,
transfers and stacking ignore it. A v2 source owns its `automationState` record. Sheets saved before automation v2
keep their older fields (`usage`, `resources`, `knownStances`, `element`, effect counters and so on); a source's
record is seeded once from them when the source first runs as v2 (character pools stay in `resources`). If saved
`automationState` is invalid or from a newer app version, the sheet shows a load warning and keeps it unchanged.
HP, Stress, Hope and Armor stay ordinary sheet tracks. The format and the mapping from the older fields are in
[`AUTOMATION_V2_SCHEMA.md`](AUTOMATION_V2_SCHEMA.md#persisted-automation-state).

## Maintenance and validation

Maintain entries and automation directly in the entry files of `dmmap-daggerheart/<category>/`; do not infer conditional rules from prose.
Keep ids unique within each category and keep the envelope at `"version": 2` with only v2 automation sources (a v1 source in
a version-2 file fails with diagnostic code `v1-source` and does not run). Every v2 source must validate against the
[schema reference](AUTOMATION_V2_SCHEMA.md); run `npm test` in `web` (the catalog and coverage tests load every
maintained entry) and `mvn "-Dtest=CatalogFilesTest" test` after a catalog change. The catalog is application content, not
campaign/user data. Changing a catalog's automation or text is not a remote/online compatibility-version change, and no
application setting is involved.

The browser regression fixture `web\checks\automation-runtime.html` runs with the existing Vite dev server
(`npm run dev` in `web`, then open `/checks/automation-runtime.html`). It checks cancel/disconnected-send behavior,
combined costs and independent limits, Powerful capability gating, the Patron Die upgrade and editable Favor UI.
