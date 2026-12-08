# Catalog entry editor

The entry editor in the DM compendium (`web/src/entry-editor/`). This page describes its design and structure for developers;
GM instructions are in the [user guide](USER_GUIDE.md#19-editing-daggerheart-catalog-entries), the save endpoints and the
catalog format in [DAGGERHEART_DATA.md](DAGGERHEART_DATA.md#saving-entries-in-the-app).

## Goal

A GM with no technical background can open any catalog entry and change its name, numbers, texts and automation:
add, remove and reorder automation behaviours and steps, change their numbers, texts, triggers and conditions,
and use everything the automation v2 format supports. JSON is never shown except in an optional expert view.

The editor is generated from a description of the format written for people, not from the nested JSON tree with raw keys.

## Principles

1. **Behaviours read as sentences.** Each automation rule is a card: *When* (trigger as a sentence with dropdowns),
   *Only if* (conditions as plain-language rows), *Do* (numbered steps), *Chat report* (whether and what it posts to the
   chat, always visible; the plain-words summary ends with a "Chat report:" line), *What players see* (button and chat texts).
2. **Steps are verbs in plain words**, such as "Spend", "Add to the roll" and "Ask the player to pick". Their fields are
   dropdowns, steppers, dice pickers and resource pickers.
3. **Every number has four sources:** a fixed number, "based on…" (a trait, Proficiency, level, an earlier step's
   result, marked HP and similar, each with an optional multiplier and extra), dice, or an expert formula.
4. **Most used first.** The step picker opens on the step types that make up most of the maintained catalog (`spend`,
   `rollModifier`, `applyEffect`, `report`, `change`, `use`/`counter`, `modify`, `consumeItem`, `require`, `branch`,
   `dualityDice`, `removeEffect`). Rare class mechanics sit in their own group. A step that the validator would reject in
   the current behaviour (e.g. `modify` outside an unconditional passive rule) is shown disabled with the reason.
5. **Nothing is lost.** Anything the editor cannot show as plain rows (an unusual formula, an unknown field) is kept
   verbatim, labelled "custom", explained in words where possible and editable in expert view. Every maintained entry
   round-trips unchanged.
6. **Problems are shown on the step, in words, with a fix button.** The game's own validator runs on every change; its
   JSON Pointer diagnostics are mapped to the card and step they belong to.
7. **Every text is explicit.** Every player-visible text is stored in the entry or in the shared `dmmap-daggerheart/texts.json`; nothing falls back to a code default. The editor shows each
   required text field filled in, prefills them for a new behaviour from its name, and on a rename offers to update
   texts that contain the old name.
8. **Try before saving.** "Test it" runs a behaviour on a sample character and shows what the player sees, a chat
   preview and a step-by-step explanation, without touching the session.

## Architecture

### Step descriptions (`web/src/entry-editor/descriptors.ts`)

A table of descriptors, one per trigger kind, roll phase/`on` value, event, condition pattern and step type, each with:
plain name, group, help text, an example from the catalog, field list (field kind: number source, dice, resource
reference, enum with plain labels, text with placeholders, nested step list, effect definition, choice options,
reset period, duration), defaults for a new step, a sentence template for the summary, and where the step is allowed
(the validator's context rules). The form renderer, the step picker, the "In plain words" summary and the disabled
reasons are all generated from this table. A coverage test fails when a step type, trigger or field in
`automation-v2.schema.json` has no descriptor, so new format features cannot silently become uneditable.

Note: the guard test `web/src/legacy-catalog-editor.test.ts` forbids the strings `catalog-editor`, `CatalogEditor`,
`Edit JSON catalogs` and `Save to JSON` in web source. The new modules use the `entry-editor` name.

### Editor model

The editor works on the entry's JSON directly. Each card and field edits a JSON Pointer inside it; unknown keys and
hidden fields (`_editorOriginal`, `_catalogFeatureId`, ids) are carried along untouched. Rule and step ids are
generated for new items and kept for existing ones.

Features and spells (`web/src/entry-editor/parts.ts`): Basics adds, renames, moves and removes the `features[]` of
classes, subclasses, ancestries, communities and transformations, the `spells[]` of grimoires, and the single `feature` of armor
and weapons. A new part starts with an empty name and text that the checks require the GM to write. Characters link a learned
feature by `CatalogFiles.featureId` (its `_catalogFeatureId`, else entry ID, position and name), and saved sheets store it as a
reference the host must find to open the sheet. So a new feature gets its own `_catalogFeatureId` (`randomId()`), and before a saved
feature without one is renamed or moved the editor writes its current identity into `_catalogFeatureId`. Any feature can be
removed after a confirmation that names it; for a saved one it says that characters who have it lose it, with its uses and other
saved state, the next time their sheet loads (one added since the last save: no character has it yet). On load the host drops a
learned row whose entry no longer has its feature (`SheetReferences.resolve` for compact references, `CatalogSheets.refresh` for
rows stored whole) with what is keyed to it (`RemovedFeatures`: `automationState.sources` under its instance key and below,
`usage` under `feat:<name>` and `resources` under `<name>/` when no other row has the name; effects it applied run out), logs
it once and whispers the owner `notice.featureRemoved` once per host run; the stored file converges on the next save. A reference
whose whole catalog entry is gone still refuses the sheet ("restore the catalog entry"). The v2 data migration's
`resolveReferences` does the same. Removing a spell or an equipment feature asks first: characters' copies follow the catalog
unless they were changed by hand.

### Formulas as menus (`web/src/entry-editor/expressions.ts`)

Two-way pattern mapping built on `parseExpression`:
- conditions: critical success, success/failure (with `successKnown`), rolled with Hope/Fear, uses a weapon / this
  weapon, roll tags, `hasEffect`, level/tier comparisons, marked HP, loadout membership, combined with all/any;
- number sources: traits, Proficiency, level, tier, Spellcast trait, earlier results (`results.<as>`), marked tracks,
  with multiplier and extra.
An expression that does not match a pattern exactly stays a custom formula.

### Screens (inside the DM compendium window, `dm-compendium.ts`)

Entry list per category with search and new entry; tabs Basics (per-category fields, reusing `variant-fields.ts`),
Automation and Test it; Save, Save as new…, Discard changes; live card preview using the sheet's own rendering
(`surfaces.ts` `sourceView`).

### Saving

Two actions:
- **Save** overwrites the entry itself, in the catalog it lives in (shipped or DM catalog), as its one file in the
  catalog folder. Its id stays the same, so characters and Customize copies that point to it keep working.
- **Save as new…** asks for a new name (required, unique in the category) and creates a separate entry with a new id
  derived from that name; the original is unchanged. Customize copy uses the same flow.

The host endpoints have a per-entry revision check (409 when someone saved the entry meanwhile), atomic write, a backup of the previous entry
file before every overwrite (restorable), `catalogChanged` broadcast. Only the hosting DM may call it
(`requireDmCompendium`). Save is blocked while the checks report an error (each error has a fix button); warnings
do not block. There are no drafts: an entry with errors cannot be saved, and the checks show a fix for each error.
Characters holding a linked copy of an overwritten entry follow it the way they follow catalog updates.

Endpoints (request shapes: `DAGGERHEART_DATA.md`, "Saving entries in the app"):
- `GET /api/dm/catalog/{category}/entries/{id}` gives `{id, file, revision, entry}` (revision = sha256 of the entry file);
  the editor keeps the revision it opened.
- **Save:** `PUT /api/dm/catalog/{category}/entries/{id}` with `{revision, entry}`; 409 when the file changed since that
  revision, 400 with `diagnostics` (`{entryId, entryName, path, message}`, `path` a JSON Pointer inside the entry, ready to
  map to a card and step) when the validator rejects it. Answers `{id, file, revision, backup}`; the editor continues from
  the new revision.
- **Save as new…:** `POST /api/dm/catalog/{category}/entries` with `{name, entry}`; 400 without a name, 409 when the name
  exists in the category (ignoring case and surrounding spaces). The id is derived from the name (`Torch: Deluxe` ->
  `torch-deluxe`, then the catalog file-name rules, collisions `-2`, ...), the file name appended to `_category.json`'s order.
- Both work for all nine categories, DM-only (`requireDmCompendium`), and broadcast `catalogChanged`. Customize copy
  (`variant-dialog.ts`) uses Save as new.
- **Backups:** every Save that changes the file first writes the replaced bytes to
  `<catalog folder>/.entry-backups/<category>/<file stem>/<UTC time>.json` (newest 20 per entry kept). Restore by copying a
  backup over the entry file.
- **Shipped entries and app updates.** The package ships the catalogs as
  `app\dmmap-daggerheart-shipped` and never contains `app\dmmap-daggerheart`; on the first catalog use of each run the app
  brings its working folder up to the shipped version file by file (`ShippedCatalogs`): files still equal to the shipped
  version last applied (manifest `.shipped-manifest`) are updated, files that differ (the DM's saves, direct edits, or any
  differing file when no manifest exists yet) are kept and reported (log and `.shipped-update-report.txt`), new shipped
  entries are added, and `_category.json` keeps the DM's own entries in the order. A configured folder is never touched.
  This is preferred over a second "DM overrides" folder that wins by id because it keeps one folder where every entry lives: the
  reader, cache, Node tooling, direct edits and Save all keep working on the same files, and Save stays "overwrite the
  entry in the catalog it lives in".

### Test it

Builds a sample character (`daggerheart/testing.ts`) of the chosen class and level, runs the behaviour through the
real runtime (`runRule`, roll and damage dialog previews) in a sandbox, and renders the player's view, a chat preview
and a trace of which conditions passed and what each step did.

The four sample characters (`entry-editor/test-samples.ts`) are editor configuration, not game rules: each names a class,
subclass, ancestry, community, weapon and armor of the shipped catalogs as its starting choice. A name the loaded catalogs do
not have falls back to the first fitting entry (the first class, the first ancestry, the first weapon and armor of the sample's
tier), so a DM's catalog without those entries still gets a sample; the panel's controls change the class, level and weapon.

Behaviours for other characters' rolls (after-roll rules with audience `ally`, `otherPlayer` or `any`) are tried on a
roll of a sample ally: the next sample character, built the same way without the entry. When the entry only reacts to
other characters' rolls, the ally makes the roll in chat; when it reacts to both, "Who rolls" picks the character or
the ally. The ally's roll reaches the sample's sheet as another player's roll (`postedRoll` with the host's
`rollIdentity`), so its buttons show exactly when they would in play, with a note that in play they show on the ally's
roll. Pressing one runs it on the sample (the holder pays and spends uses); a new Hope or Fear shows on the roll card,
as the host sets it in play, and other changes of the roll in chat keep the host note. After every roll the trace says
for each optional after-roll behaviour whether it is offered, or why not: the kind of roll, who rolled, the part of its
condition that does not hold (in the editor's plain words), or no uses left. An ally's roll dialog lists only the ally's options, so
before-roll options for another character's roll are never offered; the tab says so in its notes.

## Catalog files are the source of truth

What the editor saves into `dmmap-daggerheart` is final: nothing regenerates the maintained catalogs. Every shipped file is
checked to validate, to hold v2 automation only and to be in the host's write format
(`web/src/production-data-validity.test.ts`, `ProductionDataValidityTest`), so a save never changes another file.
See [DAGGERHEART_DATA.md](DAGGERHEART_DATA.md#maintaining-the-maintained-catalogs).
