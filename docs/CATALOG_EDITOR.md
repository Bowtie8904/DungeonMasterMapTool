# Catalog entry editor (plan)

Status: planned, approved by the user on 2026-12-03. Implementation starts after task C1 (one file per catalog entry) is merged.
Mockup: [Catalog Editor Mockup](https://claude.ai/artifact/DVv87WhR9Mtes8D5SW9Vef) (five screens: Basics, Automation, Add a step,
Only if… and checks, Test it). Subtasks and status: the "Catalog editor" table in `AUTOMATION_V2_EXECUTION.md`.

## Goal

A GM with no technical background can open any catalog entry and change its name, numbers, texts and automation:
add, remove and reorder automation behaviours and steps, change their numbers, texts, triggers and conditions,
and use everything the automation v2 format supports. JSON is never shown except in an optional expert view.

The previous editor (removed in task E, `git show 2f1b639c^:web/src/catalog-editor.ts`) failed because it exposed the
nested JSON tree with raw keys. This editor is generated from a description of the format written for people.

## Principles

1. **Behaviours read as sentences.** Each automation rule is a card: *When* (trigger as a sentence with dropdowns),
   *Only if* (conditions as plain-language rows), *Do* (numbered steps), *What players see* (button and chat texts).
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
7. **Every text is explicit.** After task TX (ledger "Explicit texts") every player-visible text is stored in the entry
   or in the shared `dmmap-daggerheart/texts.json`; nothing falls back to a code default. The editor shows each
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

### Saving (user decision 2026-12-03)

Two actions:
- **Save** overwrites the entry itself, in the catalog it lives in (shipped or DM catalog), as its one file in the
  C1 layout. Its id stays the same, so characters and Customize copies that point to it keep working.
- **Save as new…** asks for a new name (required, unique in the category) and creates a separate entry with a new id
  derived from that name; the original is unchanged. This replaces Customize copy's append-only flow.

A new host endpoint replaces today's append-only rule ("Existing catalog entries cannot be edited in the app"):
per-entry revision check (409 when someone saved the entry meanwhile), atomic write, a backup of the previous entry
file before every overwrite (restorable), `catalogChanged` broadcast. Only the hosting DM may call it
(`requireDmCompendium`). Save is blocked while the checks report an error (each error has a fix button); warnings
do not block. Characters holding a linked copy of an overwritten entry follow it the way they follow catalog updates
today.

### Test it

Builds a sample character (`daggerheart/testing.ts`) of the chosen class and level, runs the behaviour through the
real runtime (`runRule`, roll and damage dialog previews) in a sandbox, and renders the player's view, a chat preview
and a trace of which conditions passed and what each step did.

## Subtasks

| ID | Scope | Depends | Model |
|---|---|---|---|
| CE1 | Descriptors for every trigger, event, step type and field, plus the coverage test against the JSON Schema and the plain-words summary generator. | TX3 | Opus |
| CE2 | Formula patterns for conditions and number sources, two-way, with a test that every maintained expression either maps exactly back to itself or stays a custom formula. | CE1 | Opus |
| CE3 | Host: per-entry overwrite and save-as-new endpoint (revision 409, atomic write, backup before overwrite, unique name and id, broadcast, DM-only), replacing the append-only rule; Customize copy becomes Save as new. | C1 | Opus |
| CE4 | Editor screens: entry list, Basics, Automation (cards, steps, picker, number sources, conditions, texts), checks mapped from validator diagnostics, expert view; in the DM compendium. | CE1, CE2, CE3 | Opus |
| CE5 | Test it: sample characters, sandboxed runtime run, player view, chat preview and trace. | CE4 | Opus |
| CE6 | Round-trip guarantee: every maintained entry loads into the editor and saves back deep-equal; a scripted edit of each common step type validates. Docs (USER_GUIDE, DAGGERHEART_DATA, ONLINE_PLAY). | CE4 | Sonnet |
| CE7 | Usability pass with the user and a non-technical GM; wording and layout fixes. | CE5, CE6 | user + Opus |

CE1 waits for the explicit-texts task (TX1–TX3); CE3 can start right after C1 and run in parallel; CE2 follows CE1;
CE4 needs all three.

## Decisions

- Save overwrites the existing entry; Save as new requires a new name (user, 2026-12-03).
- Only the hosting DM can edit (assumed; the DM compendium is already DM-only).
- An entry with errors cannot be saved (no drafts): with in-place overwrite a draft would need a second copy of every
  entry, and the checks show a fix for each error.
- To check in CE3: how shipped catalog files reach an installation and whether an app update replaces them. If it
  does, an overwritten shipped entry must survive the update (e.g. the update skips entries whose file differs from
  the previous shipped version and reports them).
